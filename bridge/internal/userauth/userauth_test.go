package userauth

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/go-jose/go-jose/v4"
	"github.com/go-jose/go-jose/v4/jwt"
	"golang.org/x/crypto/bcrypt"
)

type issuer struct {
	srv *httptest.Server
	key *ecdsa.PrivateKey
	// suffix follows the server URL in the issuer it advertises ("/" for Authentik's style).
	suffix string
}

func newIssuer(t *testing.T) *issuer { return newIssuerNamed(t, "") }

func newIssuerNamed(t *testing.T, suffix string) *issuer {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	is := &issuer{key: key, suffix: suffix}
	mux := http.NewServeMux()
	mux.HandleFunc("/.well-known/openid-configuration", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{
			"issuer": is.srv.URL + is.suffix, "jwks_uri": is.srv.URL + "/jwks",
			"authorization_endpoint": is.srv.URL + "/authorize", "token_endpoint": is.srv.URL + "/token",
			"id_token_signing_alg_values_supported": []string{"ES256"},
		})
	})
	mux.HandleFunc("/jwks", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(jose.JSONWebKeySet{Keys: []jose.JSONWebKey{{Key: &key.PublicKey, KeyID: "k1", Algorithm: "ES256", Use: "sig"}}})
	})
	is.srv = httptest.NewTLSServer(mux)
	t.Cleanup(is.srv.Close)
	return is
}

func (is *issuer) token(t *testing.T, iss, aud, sub string, exp time.Time) string {
	t.Helper()
	signer, err := jose.NewSigner(jose.SigningKey{Algorithm: jose.ES256, Key: is.key}, (&jose.SignerOptions{}).WithType("JWT").WithHeader("kid", "k1"))
	if err != nil {
		t.Fatal(err)
	}
	raw, err := jwt.Signed(signer).Claims(jwt.Claims{
		Issuer: iss, Audience: jwt.Audience{aud}, Subject: sub,
		IssuedAt: jwt.NewNumericDate(time.Now().Add(-time.Minute)), Expiry: jwt.NewNumericDate(exp),
	}).Serialize()
	if err != nil {
		t.Fatal(err)
	}
	return raw
}

func serve(c Checker, header string) (*httptest.ResponseRecorder, string) {
	var subject string
	h := Middleware(c, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { subject = Subject(r.Context()) }))
	req := httptest.NewRequest("GET", "/v1/ws", nil)
	if header != "" {
		req.Header.Set("Authorization", header)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec, subject
}

func TestOIDC(t *testing.T) {
	is := newIssuer(t)
	c, err := NewOIDC(is.srv.URL, "hermes-android", nil, "", is.srv.Client())
	if err != nil {
		t.Fatal(err)
	}
	if m := c.Method(); m.Bearer != "id_token" || len(m.Scopes) != 3 || m.Scopes[2] != "offline_access" {
		t.Fatalf("method = %+v", m)
	}
	hour := time.Now().Add(time.Hour)
	rec, sub := serve(c, "Bearer "+is.token(t, is.srv.URL, "hermes-android", "user-1", hour))
	if rec.Code != 200 || sub != "oidc:user-1" {
		t.Fatalf("valid token: %d %q %s", rec.Code, sub, rec.Body)
	}
	for name, tok := range map[string]string{
		"wrong audience": is.token(t, is.srv.URL, "someone-else", "user-1", hour),
		"wrong issuer":   is.token(t, "https://evil.example", "hermes-android", "user-1", hour),
		"expired":        is.token(t, is.srv.URL, "hermes-android", "user-1", time.Now().Add(-time.Hour)),
		"garbage":        "not.a.jwt",
	} {
		rec, _ := serve(c, "Bearer "+tok)
		if rec.Code != 401 || !strings.Contains(rec.Body.String(), "sign_in_rejected") {
			t.Errorf("%s: %d %s", name, rec.Code, rec.Body)
		}
	}
	rec, _ = serve(c, "")
	if rec.Code != 401 || rec.Header().Get("WWW-Authenticate") != "Bearer" || !strings.Contains(rec.Body.String(), "sign_in_required") {
		t.Fatalf("missing: %d %v %s", rec.Code, rec.Header(), rec.Body)
	}
}

func TestOIDCIssuerDown(t *testing.T) {
	is := newIssuer(t)
	url := is.srv.URL
	client := is.srv.Client()
	is.srv.Close()
	c, _ := NewOIDC(url, "hermes-android", nil, "", client)
	rec, _ := serve(c, "Bearer x.y.z")
	if rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("%d %s", rec.Code, rec.Body)
	}
}

func TestOIDCConfig(t *testing.T) {
	if _, err := NewOIDC("http://idp.example", "c", nil, "", nil); err == nil {
		t.Error("http issuer accepted")
	}
	if _, err := NewOIDC("https://idp.example", "", nil, "", nil); err == nil {
		t.Error("empty client ID accepted")
	}
	if _, err := NewOIDC("https://idp.example", "c", nil, "refresh_token", nil); err == nil {
		t.Error("bad bearer kind accepted")
	}
	c, err := NewOIDC("https://idp.example/application/o/hermes/", "c", []string{"openid"}, "access_token", nil)
	if err != nil || c.Method().Issuer != "https://idp.example/application/o/hermes" || c.Method().Bearer != "access_token" {
		t.Fatalf("%+v %v", c, err)
	}
}

func TestToken(t *testing.T) {
	if _, err := NewToken("short"); err == nil {
		t.Fatal("short token accepted")
	}
	secret := strings.Repeat("s3cr3t-", 6)
	c, err := NewToken(secret + "\n")
	if err != nil {
		t.Fatal(err)
	}
	if rec, sub := serve(c, "Bearer "+secret); rec.Code != 200 || sub != "token" {
		t.Fatalf("%d %q", rec.Code, sub)
	}
	if rec, _ := serve(c, "Bearer "+secret+"x"); rec.Code != 401 {
		t.Fatal(rec.Code)
	}
	if rec, _ := serve(c, "Basic "+secret); rec.Code != 401 {
		t.Fatal("wrong scheme accepted")
	}
}

func TestBasic(t *testing.T) {
	hash, _ := bcrypt.GenerateFromPassword([]byte("hunter2"), bcrypt.MinCost)
	if _, err := NewBasic("rony:{SHA}abc"); err == nil {
		t.Fatal("non-bcrypt accepted")
	}
	if _, err := NewBasic("no-colon"); err == nil {
		t.Fatal("bad line accepted")
	}
	c, err := NewBasic("rony:" + string(hash))
	if err != nil {
		t.Fatal(err)
	}
	basic := func(u, p string) string {
		r := httptest.NewRequest("GET", "/", nil)
		r.SetBasicAuth(u, p)
		return r.Header.Get("Authorization")
	}
	if rec, sub := serve(c, basic("rony", "hunter2")); rec.Code != 200 || sub != "basic:rony" {
		t.Fatalf("%d %q", rec.Code, sub)
	}
	for _, h := range []string{basic("rony", "nope"), basic("eve", "hunter2"), ""} {
		rec, _ := serve(c, h)
		if rec.Code != 401 || !strings.HasPrefix(rec.Header().Get("WWW-Authenticate"), "Basic") {
			t.Fatalf("%q: %d %v", h, rec.Code, rec.Header())
		}
	}
}

func TestNone(t *testing.T) {
	if rec, sub := serve(None{}, ""); rec.Code != 200 || sub != "" {
		t.Fatal(rec.Code, sub)
	}
	if !errors.Is(ErrMissing, ErrMissing) {
		t.Fatal()
	}
}

type expiringChecker struct{ until time.Time }

func (expiringChecker) Method() Method                      { return Method{Type: TypeOIDC} }
func (expiringChecker) Check(*http.Request) (string, error) { return "oidc:me", nil }
func (c expiringChecker) CheckUntil(*http.Request) (string, time.Time, error) {
	return "oidc:me", c.until, nil
}

func TestMiddlewarePassesTheSignInsExpiry(t *testing.T) {
	until := time.Now().Add(time.Hour).Truncate(time.Second)
	var got time.Time
	h := Middleware(expiringChecker{until}, http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		got = Expiry(r.Context())
	}))
	h.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("GET", "/", nil))
	if !got.Equal(until) {
		t.Fatalf("expiry %v", got)
	}
}

// An issuer that ends in "/", as Authentik's do, works as configured (security audit, docs).
func TestOIDCIssuerWithATrailingSlash(t *testing.T) {
	is := newIssuerNamed(t, "/")
	c, err := NewOIDC(is.srv.URL+"/", "hermes-android", nil, "", is.srv.Client())
	if err != nil {
		t.Fatal(err)
	}
	rec, sub := serve(c, "Bearer "+is.token(t, is.srv.URL+"/", "hermes-android", "user-1", time.Now().Add(time.Hour)))
	if rec.Code != 200 || sub != "oidc:user-1" {
		t.Fatalf("%d %q %s", rec.Code, sub, rec.Body)
	}
}

// With HERMES_BRIDGE_OIDC_SUBJECTS, other users of the issuer are refused (finding 6).
func TestOIDCSubjectAllowList(t *testing.T) {
	is := newIssuer(t)
	c, err := NewOIDC(is.srv.URL, "hermes-android", nil, "", is.srv.Client())
	if err != nil {
		t.Fatal(err)
	}
	c.Subjects = map[string]bool{"user-1": true}
	hour := time.Now().Add(time.Hour)
	if rec, _ := serve(c, "Bearer "+is.token(t, is.srv.URL, "hermes-android", "user-1", hour)); rec.Code != 200 {
		t.Fatalf("listed: %d", rec.Code)
	}
	if rec, _ := serve(c, "Bearer "+is.token(t, is.srv.URL, "hermes-android", "user-2", hour)); rec.Code != 401 {
		t.Fatalf("unlisted: %d", rec.Code)
	}
}
