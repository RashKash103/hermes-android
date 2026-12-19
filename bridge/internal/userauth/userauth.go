// Package userauth checks the user credential that sits in front of the bridge: an OpenID
// Connect token, a shared token, or a username and password. It mirrors the sign-in methods of
// the Hermes web app (plugins/dashboard_auth: self_hosted, session_token, basic), so a bridge
// exposed through the same reverse proxy can ask for the same credential.
//
// It is a second factor next to the device signature, not a replacement: every bridge request is
// still signed with the phone's Keystore key. The credential travels in the Authorization header,
// which the device signature does not use, so an edge proxy doing forward auth can check it too.
package userauth

import (
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
	"golang.org/x/crypto/bcrypt"
)

// Method types, as the app sees them.
const (
	TypeNone  = "none"
	TypeOIDC  = "oidc"
	TypeToken = "token"
	TypeBasic = "basic"
)

// Method describes what the app must present. It is public: GET /v1/auth returns it and the
// pairing code carries it, so it must hold nothing secret.
type Method struct {
	Type string `json:"type"`
	// OIDC only.
	Issuer   string   `json:"issuer,omitempty"`
	ClientID string   `json:"client_id,omitempty"`
	Scopes   []string `json:"scopes,omitempty"`
	// Bearer says which token the app sends: "id_token" (default; its audience is always the
	// client ID) or "access_token".
	Bearer string `json:"bearer,omitempty"`
}

// Errors from Check. Each means 401.
var (
	ErrMissing = errors.New("sign-in required")
	ErrInvalid = errors.New("sign-in not accepted")
)

// Checker checks one request's Authorization header and returns the user it names.
type Checker interface {
	Method() Method
	Check(r *http.Request) (subject string, err error)
}

// None accepts every request. It is the default, for a bridge reachable only over a VPN.
type None struct{}

func (None) Method() Method                      { return Method{Type: TypeNone} }
func (None) Check(*http.Request) (string, error) { return "", nil }

// Token accepts one shared bearer token. Only its SHA-256 is kept.
type Token struct{ sum [32]byte }

// NewToken returns a Checker for token, which must be at least 32 characters.
func NewToken(token string) (*Token, error) {
	token = strings.TrimSpace(token)
	if len(token) < 32 {
		return nil, errors.New("the bridge token must be at least 32 characters")
	}
	return &Token{sum: sha256.Sum256([]byte(token))}, nil
}

func (*Token) Method() Method { return Method{Type: TypeToken} }

func (t *Token) Check(r *http.Request) (string, error) {
	got, ok := bearer(r)
	if !ok {
		return "", ErrMissing
	}
	sum := sha256.Sum256([]byte(got))
	if subtle.ConstantTimeCompare(sum[:], t.sum[:]) != 1 {
		return "", ErrInvalid
	}
	return "token", nil
}

var bcryptSlots = make(chan struct{}, 2)

// Basic accepts one username and bcrypt password hash, as one htpasswd line ("user:$2y$...").
type Basic struct {
	user string
	hash []byte
}

// NewBasic parses an htpasswd line. Only bcrypt hashes are accepted.
func NewBasic(line string) (*Basic, error) {
	user, hash, ok := strings.Cut(strings.TrimSpace(line), ":")
	if !ok || user == "" {
		return nil, errors.New(`the htpasswd line must look like "user:$2y$..."`)
	}
	if _, err := bcrypt.Cost([]byte(hash)); err != nil {
		return nil, fmt.Errorf("only bcrypt htpasswd hashes are supported (htpasswd -B): %w", err)
	}
	return &Basic{user: user, hash: []byte(hash)}, nil
}

func (*Basic) Method() Method { return Method{Type: TypeBasic} }

func (b *Basic) Check(r *http.Request) (string, error) {
	user, pass, ok := r.BasicAuth()
	if !ok {
		return "", ErrMissing
	}
	// Always run bcrypt, so a wrong username takes as long as a wrong password; at most two at
	// once, so a flood of guesses can't take every CPU of a small container.
	bcryptSlots <- struct{}{}
	passErr := bcrypt.CompareHashAndPassword(b.hash, []byte(pass))
	<-bcryptSlots
	if subtle.ConstantTimeCompare([]byte(user), []byte(b.user)) != 1 || passErr != nil {
		return "", ErrInvalid
	}
	return "basic:" + user, nil
}

// OIDC accepts a JWT from one issuer, with the client ID as its audience. The issuer's keys are
// discovered from {issuer}/.well-known/openid-configuration on first use and cached.
type OIDC struct {
	method Method
	client *http.Client
	// issuer is the issuer exactly as configured: go-oidc compares it with the discovered one
	// byte for byte, and some providers' (Authentik's) end in "/".
	issuer string
	// Subjects, if set, are the only users who may sign in (HERMES_BRIDGE_OIDC_SUBJECTS): an
	// identity provider's application often admits everyone in the directory.
	Subjects map[string]bool

	mu       sync.Mutex
	verifier *oidc.IDTokenVerifier
}

// NewOIDC returns a Checker for issuer and clientID. client may be nil.
func NewOIDC(issuer, clientID string, scopes []string, bearerKind string, client *http.Client) (*OIDC, error) {
	exact := strings.TrimSpace(issuer)
	issuer = strings.TrimRight(exact, "/")
	if !strings.HasPrefix(issuer, "https://") {
		return nil, errors.New("the OIDC issuer must be an https URL")
	}
	if clientID == "" {
		return nil, errors.New("the OIDC client ID is required")
	}
	if len(scopes) == 0 {
		scopes = []string{"openid", "profile", "offline_access"}
	}
	switch bearerKind {
	case "":
		bearerKind = "id_token"
	case "id_token", "access_token":
	default:
		return nil, fmt.Errorf("unknown OIDC bearer %q: use id_token or access_token", bearerKind)
	}
	if client == nil {
		client = http.DefaultClient
	}
	return &OIDC{
		method: Method{Type: TypeOIDC, Issuer: issuer, ClientID: clientID, Scopes: scopes, Bearer: bearerKind},
		client: client,
		issuer: exact,
	}, nil
}

func (o *OIDC) Method() Method { return o.method }

func (o *OIDC) tokenVerifier(ctx context.Context) (*oidc.IDTokenVerifier, error) {
	o.mu.Lock()
	defer o.mu.Unlock()
	if o.verifier != nil {
		return o.verifier, nil
	}
	provider, err := oidc.NewProvider(oidc.ClientContext(ctx, o.client), o.issuer)
	if err != nil {
		return nil, fmt.Errorf("discover %s: %w", o.method.Issuer, err)
	}
	// Keys are fetched with the client but not tied to this request's lifetime.
	var meta struct {
		JWKS string   `json:"jwks_uri"`
		Algs []string `json:"id_token_signing_alg_values_supported"`
	}
	if err := provider.Claims(&meta); err != nil || meta.JWKS == "" {
		return nil, fmt.Errorf("discover %s: no jwks_uri", o.method.Issuer)
	}
	// The issuer's advertised algorithms, minus "none"; go-oidc alone allows only RS256.
	algs := []string{}
	for _, a := range meta.Algs {
		if a != "" && a != "none" {
			algs = append(algs, a)
		}
	}
	if len(algs) == 0 {
		algs = []string{oidc.RS256, oidc.ES256}
	}
	// Keys are fetched with the client but not tied to this request's lifetime.
	keys := oidc.NewRemoteKeySet(oidc.ClientContext(context.WithoutCancel(ctx), o.client), meta.JWKS)
	o.verifier = oidc.NewVerifier(o.issuer, keys, &oidc.Config{ClientID: o.method.ClientID, SupportedSigningAlgs: algs})
	return o.verifier, nil
}

// ErrUnavailable means the issuer could not be reached to fetch its keys.
var ErrUnavailable = errors.New("the sign-in provider is unreachable")

func (o *OIDC) Check(r *http.Request) (string, error) {
	subject, _, err := o.CheckUntil(r)
	return subject, err
}

// CheckUntil is Check, and also when the token expires.
func (o *OIDC) CheckUntil(r *http.Request) (string, time.Time, error) {
	raw, ok := bearer(r)
	if !ok {
		return "", time.Time{}, ErrMissing
	}
	v, err := o.tokenVerifier(r.Context())
	if err != nil {
		return "", time.Time{}, fmt.Errorf("%w: %w", ErrUnavailable, err)
	}
	tok, err := v.Verify(r.Context(), raw)
	if err != nil {
		return "", time.Time{}, fmt.Errorf("%w: %w", ErrInvalid, err)
	}
	if tok.Subject == "" {
		return "", time.Time{}, ErrInvalid
	}
	if len(o.Subjects) > 0 && !o.Subjects[tok.Subject] {
		slog.Warn("sign-in refused: subject not in HERMES_BRIDGE_OIDC_SUBJECTS", "subject", tok.Subject)
		return "", time.Time{}, ErrInvalid
	}
	return "oidc:" + tok.Subject, tok.Expiry, nil
}

// expiring is a Checker whose sign-in runs out: a socket opened with it closes then.
type expiring interface {
	CheckUntil(r *http.Request) (subject string, expiry time.Time, err error)
}

func bearer(r *http.Request) (string, bool) {
	h := r.Header.Get("Authorization")
	scheme, tok, ok := strings.Cut(h, " ")
	if !ok || !strings.EqualFold(scheme, "Bearer") || strings.TrimSpace(tok) == "" {
		return "", false
	}
	return strings.TrimSpace(tok), true
}

type subjectKey struct{}

type expiryKey struct{}

// Expiry is when the request's sign-in runs out, or zero when it doesn't.
func Expiry(ctx context.Context) time.Time {
	t, _ := ctx.Value(expiryKey{}).(time.Time)
	return t
}

// WithExpiry is for tests.
func WithExpiry(ctx context.Context, t time.Time) context.Context {
	return context.WithValue(ctx, expiryKey{}, t)
}

// Subject returns the user Middleware found, or "" when the bridge asks for no sign-in.
func Subject(ctx context.Context) string {
	s, _ := ctx.Value(subjectKey{}).(string)
	return s
}

// WithSubject is for tests.
func WithSubject(ctx context.Context, subject string) context.Context {
	return context.WithValue(ctx, subjectKey{}, subject)
}

// Middleware rejects requests whose credential does not check, with 401 and
// WWW-Authenticate naming the scheme, and records the subject for the handlers.
func Middleware(c Checker, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var subject string
		var expiry time.Time
		var err error
		if e, ok := c.(expiring); ok {
			subject, expiry, err = e.CheckUntil(r)
		} else {
			subject, err = c.Check(r)
		}
		if err != nil {
			status, code := http.StatusUnauthorized, "sign_in_required"
			switch {
			case errors.Is(err, ErrUnavailable):
				status, code = http.StatusServiceUnavailable, "sign_in_unavailable"
			case errors.Is(err, ErrInvalid):
				code = "sign_in_rejected"
			}
			if status == http.StatusUnauthorized {
				scheme := "Bearer"
				if c.Method().Type == TypeBasic {
					scheme = `Basic realm="hermes-android-bridge"`
				}
				w.Header().Set("WWW-Authenticate", scheme)
			}
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(status)
			_ = json.NewEncoder(w).Encode(map[string]string{"error": code})
			return
		}
		ctx := WithSubject(r.Context(), subject)
		if !expiry.IsZero() {
			ctx = context.WithValue(ctx, expiryKey{}, expiry)
		}
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}
