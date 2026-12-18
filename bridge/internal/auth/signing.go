// Package auth verifies device request signatures and handles pairing.
//
// The scheme is specified in contract/bridge-api.yaml ("Request signing").
package auth

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"
)

// Header names used by the signing scheme.
const (
	HeaderDevice    = "Hermes-Device"
	HeaderKey       = "Hermes-Key"
	HeaderTimestamp = "Hermes-Timestamp"
	HeaderNonce     = "Hermes-Nonce"
	HeaderSignature = "Hermes-Signature"
)

// KeyKind names which of a device's two keys signed a request.
type KeyKind string

const (
	KeyDevice   KeyKind = "device"
	KeyApproval KeyKind = "approval"
)

// MaxClockSkew is how far a request timestamp may be from the bridge clock.
const MaxClockSkew = 120 * time.Second

var b64 = base64.RawURLEncoding

// StringToSign builds the exact string a device signs for a request.
func StringToSign(method, pathAndQuery, timestamp, nonce string, body []byte) string {
	sum := sha256.Sum256(body)
	return strings.Join([]string{
		"hermes-v1",
		strings.ToUpper(method),
		pathAndQuery,
		timestamp,
		nonce,
		hex.EncodeToString(sum[:]),
	}, "\n")
}

// ParsePublicKey decodes a base64url SubjectPublicKeyInfo and requires ECDSA P-256.
func ParsePublicKey(encoded string) (*ecdsa.PublicKey, error) {
	der, err := b64.DecodeString(encoded)
	if err != nil {
		return nil, fmt.Errorf("public key is not base64url: %w", err)
	}
	pub, err := x509.ParsePKIXPublicKey(der)
	if err != nil {
		return nil, fmt.Errorf("public key is not SubjectPublicKeyInfo: %w", err)
	}
	ec, ok := pub.(*ecdsa.PublicKey)
	if !ok || ec.Curve != elliptic.P256() {
		return nil, errors.New("public key must be ECDSA P-256")
	}
	return ec, nil
}

// EncodePublicKey is the inverse of ParsePublicKey.
func EncodePublicKey(pub *ecdsa.PublicKey) (string, error) {
	der, err := x509.MarshalPKIXPublicKey(pub)
	if err != nil {
		return "", err
	}
	return b64.EncodeToString(der), nil
}

// Errors returned by Verify. They are safe to show to the client.
var (
	ErrMissingHeaders = errors.New("missing signature headers")
	ErrBadTimestamp   = errors.New("timestamp outside allowed window")
	ErrBadNonce       = errors.New("nonce must be 16 to 64 random bytes, base64url")
	ErrBadSignature   = errors.New("signature does not verify")
	// ErrWrongUser means the device was paired by another signed-in user.
	ErrWrongUser = errors.New("this phone was paired by another user")
)

// SignedRequest is the signature material extracted from a request.
type SignedRequest struct {
	DeviceID  string
	Key       KeyKind
	Timestamp string
	Nonce     string
	Signature string
}

// CheckFreshness validates the timestamp window and nonce format.
func (s SignedRequest) CheckFreshness(now time.Time) error {
	if s.DeviceID == "" || s.Timestamp == "" || s.Nonce == "" || s.Signature == "" {
		return ErrMissingHeaders
	}
	if s.Key != KeyDevice && s.Key != KeyApproval {
		return ErrMissingHeaders
	}
	ts, err := strconv.ParseInt(s.Timestamp, 10, 64)
	if err != nil {
		return ErrBadTimestamp
	}
	skew := now.Sub(time.Unix(ts, 0))
	if skew > MaxClockSkew || skew < -MaxClockSkew {
		return ErrBadTimestamp
	}
	raw, err := b64.DecodeString(s.Nonce)
	if err != nil || len(raw) < 16 || len(raw) > 64 {
		return ErrBadNonce
	}
	return nil
}

// VerifySignature checks the signature against pub for the given request parts.
func (s SignedRequest) VerifySignature(pub *ecdsa.PublicKey, method, pathAndQuery string, body []byte) error {
	sig, err := b64.DecodeString(s.Signature)
	if err != nil {
		return ErrBadSignature
	}
	digest := sha256.Sum256([]byte(StringToSign(method, pathAndQuery, s.Timestamp, s.Nonce, body)))
	if !ecdsa.VerifyASN1(pub, digest[:], sig) {
		return ErrBadSignature
	}
	return nil
}
