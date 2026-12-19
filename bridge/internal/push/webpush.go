package push

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/hkdf"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"
)

// WebPushKeys are a UnifiedPush registration's message keys (RFC 8291): the app's P-256 public
// key, uncompressed, and its 16-byte auth secret, both base64url as the connector gives them.
type WebPushKeys struct {
	P256DH string `json:"p256dh"`
	Auth   string `json:"auth"`
}

// UnifiedPushTarget is what the store keeps for a UnifiedPush device: the endpoint, and the keys
// that encrypt for it when the app sent them. The distributor's server then sees only ciphertext.
type UnifiedPushTarget struct {
	Endpoint string `json:"endpoint"`
	WebPushKeys
}

// Encode gives the stored form: the bare endpoint without keys, JSON with them.
func (t UnifiedPushTarget) Encode() string {
	if t.P256DH == "" {
		return t.Endpoint
	}
	b, _ := json.Marshal(t)
	return string(b)
}

// ParseUnifiedPushTarget reads the stored form.
func ParseUnifiedPushTarget(s string) (UnifiedPushTarget, error) {
	if !strings.HasPrefix(s, "{") {
		return UnifiedPushTarget{Endpoint: s}, nil
	}
	var t UnifiedPushTarget
	err := json.Unmarshal([]byte(s), &t)
	return t, err
}

// Validate checks the keys decode to a P-256 point and a 16-byte secret.
func (k WebPushKeys) Validate() error {
	_, _, err := k.decode()
	return err
}

func (k WebPushKeys) decode() (*ecdh.PublicKey, []byte, error) {
	pub, err := base64.RawURLEncoding.DecodeString(strings.TrimRight(k.P256DH, "="))
	if err != nil {
		return nil, nil, fmt.Errorf("p256dh: %w", err)
	}
	key, err := ecdh.P256().NewPublicKey(pub)
	if err != nil {
		return nil, nil, fmt.Errorf("p256dh: %w", err)
	}
	auth, err := base64.RawURLEncoding.DecodeString(strings.TrimRight(k.Auth, "="))
	if err != nil || len(auth) != 16 {
		return nil, nil, errors.New("auth must be 16 bytes, base64url")
	}
	return key, auth, nil
}

// uncompressedP256Len is the length of an uncompressed P-256 point, the sender key in the header.
const uncompressedP256Len = 65

// recordSize is the aes128gcm record size the body declares. One record holds any payload here.
const recordSize = 4096

// EncryptWebPush encrypts plaintext for k as one aes128gcm record (RFC 8188, keyed by RFC 8291).
// random supplies the sender's one-time key and the salt.
func EncryptWebPush(plaintext []byte, k WebPushKeys, random io.Reader) ([]byte, error) {
	uaPublic, authSecret, err := k.decode()
	if err != nil {
		return nil, err
	}
	if random == nil {
		random = rand.Reader
	}
	asPrivate, err := ecdh.P256().GenerateKey(random)
	if err != nil {
		return nil, err
	}
	salt := make([]byte, 16)
	if _, err := io.ReadFull(random, salt); err != nil {
		return nil, err
	}
	return sealWebPush(plaintext, uaPublic, authSecret, asPrivate, salt)
}

func sealWebPush(plaintext []byte, uaPublic *ecdh.PublicKey, authSecret []byte, asPrivate *ecdh.PrivateKey, salt []byte) ([]byte, error) {
	// One record: the plaintext, the last-record delimiter 0x02, and the 16-byte tag must fit.
	if len(plaintext)+1+16 > recordSize {
		return nil, errors.New("payload too large for one record")
	}
	shared, err := asPrivate.ECDH(uaPublic)
	if err != nil {
		return nil, err
	}
	asPublic := asPrivate.PublicKey().Bytes()
	keyInfo := append(append([]byte("WebPush: info\x00"), uaPublic.Bytes()...), asPublic...)
	ikm, err := hkdf.Key(sha256.New, shared, authSecret, string(keyInfo), 32)
	if err != nil {
		return nil, err
	}
	prk, err := hkdf.Extract(sha256.New, ikm, salt)
	if err != nil {
		return nil, err
	}
	cek, err := hkdf.Expand(sha256.New, prk, "Content-Encoding: aes128gcm\x00", 16)
	if err != nil {
		return nil, err
	}
	nonce, err := hkdf.Expand(sha256.New, prk, "Content-Encoding: nonce\x00", 12)
	if err != nil {
		return nil, err
	}
	block, err := aes.NewCipher(cek)
	if err != nil {
		return nil, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	header := make([]byte, 0, 16+4+1+len(asPublic))
	header = append(header, salt...)
	header = binary.BigEndian.AppendUint32(header, recordSize)
	header = append(header, uncompressedP256Len) // the key id: asPublic, an uncompressed P-256 point
	header = append(header, asPublic...)
	record := append(append([]byte{}, plaintext...), 0x02)
	return gcm.Seal(header, nonce, record, nil), nil
}
