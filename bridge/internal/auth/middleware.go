package auth

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/store"
	"github.com/RashKash103/hermes-android/bridge/internal/userauth"
)

// MaxSignedBody is the default cap on the body the verifier buffers to hash.
const MaxSignedBody = 1 << 20

// DeviceStore is the subset of store.Store the verifier needs.
type DeviceStore interface {
	Device(ctx context.Context, id string) (*store.Device, error)
	UseNonce(ctx context.Context, deviceID, nonce string, ttl time.Duration) error
	TouchDevice(ctx context.Context, id string) error
}

// Verifier authenticates signed requests.
type Verifier struct {
	Store DeviceStore
	Now   func() time.Time
	Log   *slog.Logger
	// MaxBody overrides MaxSignedBody, for routes such as uploads.
	MaxBody int64
}

type ctxKey struct{}

// Identity is the authenticated caller.
type Identity struct {
	Device *store.Device
	Key    KeyKind
}

// FromContext returns the identity the middleware attached, if any.
func FromContext(ctx context.Context) (Identity, bool) {
	id, ok := ctx.Value(ctxKey{}).(Identity)
	return id, ok
}

// WithIdentity attaches an identity to ctx. Exposed for handler tests.
func WithIdentity(ctx context.Context, id Identity) context.Context {
	return context.WithValue(ctx, ctxKey{}, id)
}

// Authenticate verifies r and returns the caller. The request body is read
// (up to MaxSignedBody) and replaced so handlers can read it again.
func (v *Verifier) Authenticate(r *http.Request) (Identity, error) {
	sr := SignedRequest{
		DeviceID:  r.Header.Get(HeaderDevice),
		Key:       KeyKind(r.Header.Get(HeaderKey)),
		Timestamp: r.Header.Get(HeaderTimestamp),
		Nonce:     r.Header.Get(HeaderNonce),
		Signature: r.Header.Get(HeaderSignature),
	}
	now := time.Now
	if v.Now != nil {
		now = v.Now
	}
	if err := sr.CheckFreshness(now()); err != nil {
		return Identity{}, err
	}
	// The device first: an unknown one costs no body read (security audit, finding 10).
	dev, err := v.Store.Device(r.Context(), sr.DeviceID)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return Identity{}, ErrBadSignature
		}
		return Identity{}, err
	}
	var body []byte
	if r.Body != nil {
		var err error
		limit := int64(MaxSignedBody)
		if v.MaxBody > 0 {
			limit = v.MaxBody
		}
		body, err = io.ReadAll(io.LimitReader(r.Body, limit+1))
		if err != nil {
			return Identity{}, err
		}
		if int64(len(body)) > limit {
			return Identity{}, errBodyTooLarge
		}
		r.Body = io.NopCloser(bytes.NewReader(body))
	}
	encoded := dev.DeviceKey
	if sr.Key == KeyApproval {
		encoded = dev.ApprovalKey
	}
	pub, err := ParsePublicKey(encoded)
	if err != nil {
		return Identity{}, ErrBadSignature
	}
	if err := sr.VerifySignature(pub, r.Method, r.URL.RequestURI(), body); err != nil {
		return Identity{}, err
	}
	// A device paired by a signed-in user answers only to that user. The pin applies only while
	// the bridge asks for a sign-in, so turning sign-in off does not lock out paired phones.
	if subject := userauth.Subject(r.Context()); subject != "" && dev.AuthSubject != "" && subject != dev.AuthSubject {
		return Identity{}, ErrWrongUser
	}
	// Record the nonce only after the signature verifies, so unauthenticated
	// callers cannot fill the table.
	if err := v.Store.UseNonce(r.Context(), dev.ID, sr.Nonce, 2*MaxClockSkew); err != nil {
		if errors.Is(err, store.ErrConflict) {
			return Identity{}, ErrBadNonce
		}
		return Identity{}, err
	}
	_ = v.Store.TouchDevice(r.Context(), dev.ID)
	return Identity{Device: dev, Key: sr.Key}, nil
}

var errBodyTooLarge = errors.New("request body too large")

// Middleware rejects unauthenticated requests with 401.
func (v *Verifier) Middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		id, err := v.Authenticate(r)
		if err != nil {
			status := http.StatusUnauthorized
			msg := err.Error()
			switch {
			case errors.Is(err, errBodyTooLarge):
				status = http.StatusRequestEntityTooLarge
			case errors.Is(err, ErrMissingHeaders), errors.Is(err, ErrBadTimestamp),
				errors.Is(err, ErrBadNonce), errors.Is(err, ErrBadSignature), errors.Is(err, ErrWrongUser):
			default:
				if v.Log != nil {
					v.Log.Error("authenticate", "err", err)
				}
				status = http.StatusInternalServerError
				msg = "internal error"
			}
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(status)
			_ = json.NewEncoder(w).Encode(map[string]string{"error": "unauthorized", "message": msg})
			return
		}
		next.ServeHTTP(w, r.WithContext(WithIdentity(r.Context(), id)))
	})
}
