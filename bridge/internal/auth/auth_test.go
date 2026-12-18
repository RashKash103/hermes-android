package auth

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/x509"
	"encoding/json"
	"flag"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/store"
)

var updateVectors = flag.Bool("update-vectors", false, "regenerate contract/examples/signing/vectors.json")

func mustKey(t *testing.T) *ecdsa.PrivateKey {
	t.Helper()
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	return k
}

func mustEncode(t *testing.T, pub *ecdsa.PublicKey) string {
	t.Helper()
	s, err := EncodePublicKey(pub)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func TestStringToSign(t *testing.T) {
	got := StringToSign("post", "/v1/requests/r1/respond?x=1", "1766059200", "bm9uY2Vub25jZW5vbmNl", []byte("abc"))
	want := "hermes-v1\nPOST\n/v1/requests/r1/respond?x=1\n1766059200\nbm9uY2Vub25jZW5vbmNl\n" +
		"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // SHA-256("abc")
	if got != want {
		t.Fatalf("got %q\nwant %q", got, want)
	}
	empty := StringToSign("GET", "/v1/inbox", "1", "n", nil)
	if !strings.HasSuffix(empty, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855") {
		t.Errorf("empty body hash wrong: %q", empty)
	}
}

func TestParsePublicKeyRejectsOtherKeys(t *testing.T) {
	if _, err := ParsePublicKey("!!!"); err == nil {
		t.Error("accepted non-base64")
	}
	if _, err := ParsePublicKey(b64.EncodeToString([]byte("garbage"))); err == nil {
		t.Error("accepted garbage DER")
	}
	p384, _ := ecdsa.GenerateKey(elliptic.P384(), rand.Reader)
	der, _ := x509.MarshalPKIXPublicKey(&p384.PublicKey)
	if _, err := ParsePublicKey(b64.EncodeToString(der)); err == nil {
		t.Error("accepted P-384")
	}
	rsaKey, _ := rsa.GenerateKey(rand.Reader, 1024)
	der, _ = x509.MarshalPKIXPublicKey(&rsaKey.PublicKey)
	if _, err := ParsePublicKey(b64.EncodeToString(der)); err == nil {
		t.Error("accepted RSA")
	}
	k := mustKey(t)
	got, err := ParsePublicKey(mustEncode(t, &k.PublicKey))
	if err != nil || !got.Equal(&k.PublicKey) {
		t.Fatalf("round trip failed: %v", err)
	}
}

func TestCheckFreshness(t *testing.T) {
	now := time.Unix(1_766_059_200, 0)
	nonce := b64.EncodeToString(make([]byte, 16))
	base := SignedRequest{DeviceID: "d", Key: KeyDevice, Timestamp: strconv.FormatInt(now.Unix(), 10), Nonce: nonce, Signature: "s"}
	if err := base.CheckFreshness(now); err != nil {
		t.Fatalf("valid: %v", err)
	}
	cases := map[string]func(*SignedRequest){
		"missing device": func(s *SignedRequest) { s.DeviceID = "" },
		"bad key kind":   func(s *SignedRequest) { s.Key = "admin" },
		"old":            func(s *SignedRequest) { s.Timestamp = strconv.FormatInt(now.Unix()-121, 10) },
		"future":         func(s *SignedRequest) { s.Timestamp = strconv.FormatInt(now.Unix()+121, 10) },
		"not a number":   func(s *SignedRequest) { s.Timestamp = "yesterday" },
		"short nonce":    func(s *SignedRequest) { s.Nonce = b64.EncodeToString(make([]byte, 15)) },
		"long nonce":     func(s *SignedRequest) { s.Nonce = b64.EncodeToString(make([]byte, 65)) },
		"padded nonce":   func(s *SignedRequest) { s.Nonce = nonce + "==" },
	}
	for name, mutate := range cases {
		t.Run(name, func(t *testing.T) {
			s := base
			mutate(&s)
			if err := s.CheckFreshness(now); err == nil {
				t.Fatal("accepted")
			}
		})
	}
	edge := base
	edge.Timestamp = strconv.FormatInt(now.Unix()-120, 10)
	if err := edge.CheckFreshness(now); err != nil {
		t.Fatalf("120 s skew should pass: %v", err)
	}
}

type harness struct {
	store    *store.Store
	verifier *Verifier
	device   *store.Device
	devKey   *ecdsa.PrivateKey
	apprKey  *ecdsa.PrivateKey
	now      time.Time
	server   *httptest.Server
}

func newHarness(t *testing.T) *harness {
	t.Helper()
	ctx := context.Background()
	s, err := store.Open(ctx, ":memory:")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = s.Close() })
	h := &harness{store: s, devKey: mustKey(t), apprKey: mustKey(t), now: time.Unix(1_766_059_200, 0)}
	s.SetClock(func() time.Time { return h.now })
	code, _ := s.NewPairingCode(ctx, time.Minute)
	h.device, err = s.RedeemPairingCode(ctx, code, "phone", mustEncode(t, &h.devKey.PublicKey), mustEncode(t, &h.apprKey.PublicKey), "")
	if err != nil {
		t.Fatal(err)
	}
	h.verifier = &Verifier{Store: s, Now: func() time.Time { return h.now }}
	h.server = httptest.NewServer(h.verifier.Middleware(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		id, ok := FromContext(r.Context())
		if !ok {
			t.Error("no identity in context")
		}
		body, _ := io.ReadAll(r.Body)
		_ = json.NewEncoder(w).Encode(map[string]string{"device": id.Device.ID, "key": string(id.Key), "body": string(body)})
	})))
	t.Cleanup(h.server.Close)
	return h
}

func (h *harness) signer(key KeyKind) Signer {
	priv := h.devKey
	if key == KeyApproval {
		priv = h.apprKey
	}
	return Signer{DeviceID: h.device.ID, Key: key, Private: priv, Now: func() time.Time { return h.now }}
}

func (h *harness) do(t *testing.T, method, path string, body string, hdr http.Header) (int, map[string]string) {
	t.Helper()
	req, _ := http.NewRequest(method, h.server.URL+path, strings.NewReader(body))
	for k, v := range hdr {
		req.Header[k] = v
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var out map[string]string
	_ = json.NewDecoder(resp.Body).Decode(&out)
	return resp.StatusCode, out
}

func TestMiddlewareAcceptsValidSignatures(t *testing.T) {
	h := newHarness(t)
	for _, key := range []KeyKind{KeyDevice, KeyApproval} {
		hdr, _ := h.signer(key).Sign("POST", "/v1/x?a=b", []byte(`{"n":1}`))
		code, out := h.do(t, "POST", "/v1/x?a=b", `{"n":1}`, hdr)
		if code != 200 || out["key"] != string(key) || out["device"] != h.device.ID || out["body"] != `{"n":1}` {
			t.Fatalf("%s: code %d out %v", key, code, out)
		}
	}
}

func TestMiddlewareRejections(t *testing.T) {
	h := newHarness(t)
	sign := func(key KeyKind, method, path, body string) http.Header {
		hdr, err := h.signer(key).Sign(method, path, []byte(body))
		if err != nil {
			t.Fatal(err)
		}
		return hdr
	}
	cases := []struct {
		name   string
		method string
		path   string
		body   string
		hdr    func() http.Header
		status int
	}{
		{"no headers", "GET", "/v1/inbox", "", func() http.Header { return http.Header{} }, 401},
		{"tampered body", "POST", "/v1/x", `{"n":2}`, func() http.Header { return sign(KeyDevice, "POST", "/v1/x", `{"n":1}`) }, 401},
		{"tampered path", "GET", "/v1/y", "", func() http.Header { return sign(KeyDevice, "GET", "/v1/x", "") }, 401},
		{"tampered query", "GET", "/v1/x?a=2", "", func() http.Header { return sign(KeyDevice, "GET", "/v1/x?a=1", "") }, 401},
		{"tampered method", "DELETE", "/v1/x", "", func() http.Header { return sign(KeyDevice, "GET", "/v1/x", "") }, 401},
		{"wrong key claimed", "GET", "/v1/x", "", func() http.Header {
			hdr := sign(KeyDevice, "GET", "/v1/x", "")
			hdr.Set(HeaderKey, string(KeyApproval))
			return hdr
		}, 401},
		{"unknown device", "GET", "/v1/x", "", func() http.Header {
			hdr := sign(KeyDevice, "GET", "/v1/x", "")
			hdr.Set(HeaderDevice, "dev_nope")
			return hdr
		}, 401},
		{"garbage signature", "GET", "/v1/x", "", func() http.Header {
			hdr := sign(KeyDevice, "GET", "/v1/x", "")
			hdr.Set(HeaderSignature, "AAAA")
			return hdr
		}, 401},
		{"body too large", "POST", "/v1/x", strings.Repeat("a", MaxSignedBody+1), func() http.Header {
			return sign(KeyDevice, "POST", "/v1/x", strings.Repeat("a", MaxSignedBody+1))
		}, 413},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			code, _ := h.do(t, c.method, c.path, c.body, c.hdr())
			if code != c.status {
				t.Fatalf("status %d, want %d", code, c.status)
			}
		})
	}
}

func TestMiddlewareRejectsReplay(t *testing.T) {
	h := newHarness(t)
	hdr, _ := h.signer(KeyDevice).Sign("GET", "/v1/inbox", nil)
	if code, _ := h.do(t, "GET", "/v1/inbox", "", hdr); code != 200 {
		t.Fatalf("first: %d", code)
	}
	if code, _ := h.do(t, "GET", "/v1/inbox", "", hdr); code != 401 {
		t.Fatalf("replay: %d", code)
	}
}

func TestMiddlewareRejectsRevokedDevice(t *testing.T) {
	h := newHarness(t)
	if err := h.store.RevokeDevice(context.Background(), h.device.ID); err != nil {
		t.Fatal(err)
	}
	hdr, _ := h.signer(KeyDevice).Sign("GET", "/v1/inbox", nil)
	if code, _ := h.do(t, "GET", "/v1/inbox", "", hdr); code != 401 {
		t.Fatalf("revoked device accepted: %d", code)
	}
}

func TestMiddlewareRejectsStaleRequest(t *testing.T) {
	h := newHarness(t)
	hdr, _ := h.signer(KeyDevice).Sign("GET", "/v1/inbox", nil)
	h.now = h.now.Add(3 * time.Minute)
	if code, _ := h.do(t, "GET", "/v1/inbox", "", hdr); code != 401 {
		t.Fatalf("stale request accepted: %d", code)
	}
}

func TestMiddlewareUploadLimitOverride(t *testing.T) {
	h := newHarness(t)
	h.verifier.MaxBody = 2 << 20
	body := strings.Repeat("a", MaxSignedBody+10)
	hdr, _ := h.signer(KeyDevice).Sign("POST", "/v1/uploads", []byte(body))
	if code, out := h.do(t, "POST", "/v1/uploads", body, hdr); code != 200 || len(out["body"]) != len(body) {
		t.Fatalf("status %d", code)
	}
}

// Vector is one cross-language signing test case, shared with the Android tests.
type Vector struct {
	Name         string `json:"name"`
	PublicKey    string `json:"public_key"`
	PrivateKey   string `json:"private_key_pkcs8"`
	Method       string `json:"method"`
	PathAndQuery string `json:"path_and_query"`
	Timestamp    string `json:"timestamp"`
	Nonce        string `json:"nonce"`
	Body         string `json:"body"`
	StringToSign string `json:"string_to_sign"`
	Signature    string `json:"signature"`
}

const vectorsPath = "../../../contract/examples/signing/vectors.json"

// TestSigningVectors checks the shared vectors verify. Run with -update-vectors
// to regenerate them (only needed if the scheme changes).
func TestSigningVectors(t *testing.T) {
	if *updateVectors {
		writeVectors(t)
	}
	raw, err := os.ReadFile(vectorsPath)
	if err != nil {
		t.Fatalf("read vectors (run with -update-vectors to create): %v", err)
	}
	var vectors []Vector
	if err := json.Unmarshal(raw, &vectors); err != nil {
		t.Fatal(err)
	}
	if len(vectors) < 3 {
		t.Fatalf("only %d vectors", len(vectors))
	}
	for _, v := range vectors {
		t.Run(v.Name, func(t *testing.T) {
			sts := StringToSign(v.Method, v.PathAndQuery, v.Timestamp, v.Nonce, []byte(v.Body))
			if sts != v.StringToSign {
				t.Fatalf("string to sign mismatch:\n got %q\nwant %q", sts, v.StringToSign)
			}
			pub, err := ParsePublicKey(v.PublicKey)
			if err != nil {
				t.Fatal(err)
			}
			sr := SignedRequest{Timestamp: v.Timestamp, Nonce: v.Nonce, Signature: v.Signature}
			if err := sr.VerifySignature(pub, v.Method, v.PathAndQuery, []byte(v.Body)); err != nil {
				t.Fatal(err)
			}
		})
	}
}

func writeVectors(t *testing.T) {
	t.Helper()
	priv := mustKey(t)
	pkcs8, _ := x509.MarshalPKCS8PrivateKey(priv)
	pub := mustEncode(t, &priv.PublicKey)
	s := Signer{DeviceID: "dev_vector", Private: priv}
	inputs := []Vector{
		{Name: "get-no-body", Method: "GET", PathAndQuery: "/v1/inbox", Body: ""},
		{Name: "post-json", Method: "POST", PathAndQuery: "/v1/requests/req_9b21/respond", Body: `{"result":{"choice":"approve"}}`},
		{Name: "query-and-unicode", Method: "PUT", PathAndQuery: "/v1/devices/dev_vector/push?x=1&y=%20z", Body: `{"transport":"unifiedpush","endpoint":"https://ntfy.example/upAbc?é"}`},
		{Name: "websocket-upgrade", Method: "GET", PathAndQuery: "/v1/ws", Body: ""},
	}
	for i := range inputs {
		v := &inputs[i]
		v.PublicKey = pub
		v.PrivateKey = b64.EncodeToString(pkcs8)
		v.Timestamp = strconv.Itoa(1_766_059_200 + i)
		v.Nonce = b64.EncodeToString([]byte("vector-nonce-" + strconv.Itoa(i) + "-padding"))
		v.StringToSign = StringToSign(v.Method, v.PathAndQuery, v.Timestamp, v.Nonce, []byte(v.Body))
		hdr, err := s.SignWith(v.Method, v.PathAndQuery, []byte(v.Body), v.Timestamp, v.Nonce)
		if err != nil {
			t.Fatal(err)
		}
		v.Signature = hdr.Get(HeaderSignature)
	}
	out, _ := json.MarshalIndent(inputs, "", "  ")
	if err := os.MkdirAll(filepath.Dir(vectorsPath), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(vectorsPath, append(out, '\n'), 0o644); err != nil {
		t.Fatal(err)
	}
}
