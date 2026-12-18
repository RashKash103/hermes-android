package auth

import (
	"crypto/ecdsa"
	"crypto/rand"
	"crypto/sha256"
	"net/http"
	"strconv"
	"time"
)

// Signer signs requests the way the Android app does. The bridge itself never
// signs; this exists for tests, the fake client and debugging tools.
type Signer struct {
	DeviceID string
	Key      KeyKind
	Private  *ecdsa.PrivateKey
	Now      func() time.Time
}

// Sign returns the signature headers for a request.
func (s Signer) Sign(method, pathAndQuery string, body []byte) (http.Header, error) {
	nonce := make([]byte, 16)
	if _, err := rand.Read(nonce); err != nil {
		return nil, err
	}
	now := time.Now
	if s.Now != nil {
		now = s.Now
	}
	return s.SignWith(method, pathAndQuery, body, strconv.FormatInt(now().Unix(), 10), b64.EncodeToString(nonce))
}

// SignWith signs with a caller-chosen timestamp and nonce.
func (s Signer) SignWith(method, pathAndQuery string, body []byte, timestamp, nonce string) (http.Header, error) {
	digest := sha256.Sum256([]byte(StringToSign(method, pathAndQuery, timestamp, nonce, body)))
	sig, err := ecdsa.SignASN1(rand.Reader, s.Private, digest[:])
	if err != nil {
		return nil, err
	}
	key := s.Key
	if key == "" {
		key = KeyDevice
	}
	h := http.Header{}
	h.Set(HeaderDevice, s.DeviceID)
	h.Set(HeaderKey, string(key))
	h.Set(HeaderTimestamp, timestamp)
	h.Set(HeaderNonce, nonce)
	h.Set(HeaderSignature, b64.EncodeToString(sig))
	return h, nil
}
