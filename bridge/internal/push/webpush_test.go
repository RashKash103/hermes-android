package push_test

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/hkdf"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"flag"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"testing"

	"github.com/RashKash103/hermes-android/bridge/internal/push"
)

var update = flag.Bool("update", false, "rewrite contract/webpush-vector.json")

const vectorPath = "../../../contract/webpush-vector.json"

// vector is a fixed message the app's tests decrypt with the connector's own WebPush code, so the
// two sides are checked against each other, not each against itself.
type vector struct {
	Comment    string `json:"comment"`
	UAPrivate  string `json:"ua_private"`
	UAPublic   string `json:"ua_public"`
	AuthSecret string `json:"auth_secret"`
	Plaintext  string `json:"plaintext"`
	Body       string `json:"body"`
}

var b64 = base64.RawURLEncoding

// open decrypts one aes128gcm record the way RFC 8291 describes the receiver's side.
func open(t *testing.T, body []byte, ua *ecdh.PrivateKey, authSecret []byte) []byte {
	t.Helper()
	salt, rs, idlen := body[:16], binary.BigEndian.Uint32(body[16:20]), int(body[20])
	if rs != 4096 || idlen != 65 {
		t.Fatalf("header rs=%d idlen=%d", rs, idlen)
	}
	asPublic, err := ecdh.P256().NewPublicKey(body[21 : 21+idlen])
	if err != nil {
		t.Fatal(err)
	}
	shared, err := ua.ECDH(asPublic)
	if err != nil {
		t.Fatal(err)
	}
	info := append(append([]byte("WebPush: info\x00"), ua.PublicKey().Bytes()...), asPublic.Bytes()...)
	ikm, _ := hkdf.Key(sha256.New, shared, authSecret, string(info), 32)
	prk, _ := hkdf.Extract(sha256.New, ikm, salt)
	cek, _ := hkdf.Expand(sha256.New, prk, "Content-Encoding: aes128gcm\x00", 16)
	nonce, _ := hkdf.Expand(sha256.New, prk, "Content-Encoding: nonce\x00", 12)
	block, _ := aes.NewCipher(cek)
	gcm, _ := cipher.NewGCM(block)
	plain, err := gcm.Open(nil, nonce, body[21+idlen:], nil)
	if err != nil {
		t.Fatalf("open: %v", err)
	}
	if plain[len(plain)-1] != 0x02 {
		t.Fatalf("delimiter %x", plain[len(plain)-1])
	}
	return plain[:len(plain)-1]
}

func keysFor(t *testing.T, ua *ecdh.PrivateKey, auth []byte) push.WebPushKeys {
	t.Helper()
	return push.WebPushKeys{P256DH: b64.EncodeToString(ua.PublicKey().Bytes()), Auth: b64.EncodeToString(auth)}
}

func TestEncryptWebPushRoundTrip(t *testing.T) {
	ua, _ := ecdh.P256().GenerateKey(nil)
	auth := bytes.Repeat([]byte{7}, 16)
	plain := []byte(`{"v":1,"kind":"approval","id":"prompt:p1","request_id":"p1"}`)
	body, err := push.EncryptWebPush(plain, keysFor(t, ua, auth), nil)
	if err != nil {
		t.Fatal(err)
	}
	if got := open(t, body, ua, auth); !bytes.Equal(got, plain) {
		t.Fatalf("got %s", got)
	}
	// A fresh key and salt each time.
	again, _ := push.EncryptWebPush(plain, keysFor(t, ua, auth), nil)
	if bytes.Equal(body[:16], again[:16]) || bytes.Equal(body[21:86], again[21:86]) {
		t.Fatal("salt or sender key reused")
	}
}

func TestWebPushKeysAreChecked(t *testing.T) {
	ua, _ := ecdh.P256().GenerateKey(nil)
	good := keysFor(t, ua, bytes.Repeat([]byte{1}, 16))
	if err := good.Validate(); err != nil {
		t.Fatal(err)
	}
	for _, bad := range []push.WebPushKeys{
		{P256DH: "not-base64!", Auth: good.Auth},
		{P256DH: b64.EncodeToString([]byte("short")), Auth: good.Auth},
		{P256DH: good.P256DH, Auth: b64.EncodeToString([]byte("fifteen bytes!!"))},
	} {
		if bad.Validate() == nil {
			t.Fatalf("accepted %+v", bad)
		}
	}
	// Padded base64 from other encoders is accepted too.
	if err := (push.WebPushKeys{P256DH: good.P256DH + "=", Auth: good.Auth + "=="}).Validate(); err != nil {
		t.Fatal(err)
	}
}

func TestStoredTargetForms(t *testing.T) {
	plain := push.UnifiedPushTarget{Endpoint: "https://ntfy.example/up1"}
	if plain.Encode() != "https://ntfy.example/up1" {
		t.Fatal(plain.Encode())
	}
	withKeys := push.UnifiedPushTarget{Endpoint: "https://ntfy.example/up1", WebPushKeys: push.WebPushKeys{P256DH: "a", Auth: "b"}}
	back, err := push.ParseUnifiedPushTarget(withKeys.Encode())
	if err != nil || back != withKeys {
		t.Fatalf("%+v %v", back, err)
	}
}

// The sender posts ciphertext with the aes128gcm header when the app gave keys.
func TestUnifiedPushSendsEncrypted(t *testing.T) {
	ua, _ := ecdh.P256().GenerateKey(nil)
	auth := bytes.Repeat([]byte{9}, 16)
	var got []byte
	var header http.Header
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		got, _ = io.ReadAll(r.Body)
		header = r.Header
		w.WriteHeader(http.StatusCreated)
	}))
	defer srv.Close()
	host, _ := url.Parse(srv.URL)
	up := &push.UnifiedPush{AllowedHosts: []string{host.Hostname()}, AllowHTTP: true}
	target := push.UnifiedPushTarget{Endpoint: srv.URL + "/up", WebPushKeys: keysFor(t, ua, auth)}.Encode()
	p := push.Payload{V: 1, Kind: push.KindApproval, ID: "prompt:p1", RequestID: "p1", SessionID: "s1"}
	if err := up.Send(context.Background(), target, p); err != nil {
		t.Fatal(err)
	}
	if header.Get("Content-Encoding") != "aes128gcm" || bytes.Contains(got, []byte("p1")) {
		t.Fatalf("headers %v body %q", header, got)
	}
	var back push.Payload
	if err := json.Unmarshal(open(t, got, ua, auth), &back); err != nil || back != p {
		t.Fatalf("%+v %v", back, err)
	}
}

// Writes or checks the vector the app decrypts (go test ./internal/push -run Vector -update).
func TestVector(t *testing.T) {
	if *update {
		ua, _ := ecdh.P256().GenerateKey(nil)
		auth := bytes.Repeat([]byte{0x42}, 16)
		plain := `{"v":1,"kind":"approval","id":"prompt:p1","request_id":"p1","session_id":"s1"}`
		body, err := push.EncryptWebPush([]byte(plain), keysFor(t, ua, auth), nil)
		if err != nil {
			t.Fatal(err)
		}
		v := vector{
			Comment:   "A test key, not a secret. Written by bridge/internal/push TestVector -update; decrypted by the app's tests.",
			UAPrivate: b64.EncodeToString(ua.Bytes()), UAPublic: b64.EncodeToString(ua.PublicKey().Bytes()),
			AuthSecret: b64.EncodeToString(auth), Plaintext: plain, Body: b64.EncodeToString(body),
		}
		out, _ := json.MarshalIndent(v, "", "  ")
		if err := os.WriteFile(vectorPath, append(out, '\n'), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	raw, err := os.ReadFile(vectorPath)
	if err != nil {
		t.Fatal(err)
	}
	var v vector
	if err := json.Unmarshal(raw, &v); err != nil {
		t.Fatal(err)
	}
	priv, _ := b64.DecodeString(v.UAPrivate)
	ua, err := ecdh.P256().NewPrivateKey(priv)
	if err != nil {
		t.Fatal(err)
	}
	auth, _ := b64.DecodeString(v.AuthSecret)
	body, _ := b64.DecodeString(v.Body)
	if got := open(t, body, ua, auth); string(got) != v.Plaintext {
		t.Fatalf("vector: %s", got)
	}
}
