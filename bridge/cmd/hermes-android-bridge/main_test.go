package main

import (
	"bytes"
	"context"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/config"

	"filippo.io/age"

	"github.com/RashKash103/hermes-android/bridge/internal/keys"
)

func TestCLI(t *testing.T) {
	db := filepath.Join(t.TempDir(), "bridge.db")
	env := map[string]string{"HERMES_BRIDGE_DB": db, "HERMES_BRIDGE_PUBLIC_URL": "https://hermes.vpn.example"}
	getenv := func(k string) string { return env[k] }
	runOK := func(args ...string) string {
		t.Helper()
		var out bytes.Buffer
		if err := run(args, &out, getenv); err != nil {
			t.Fatalf("%v: %v", args, err)
		}
		return out.String()
	}

	if got := runOK("version"); strings.TrimSpace(got) != "dev" {
		t.Fatalf("version %q", got)
	}
	out := runOK("pair")
	if !strings.Contains(out, "Code:") || !strings.Contains(out, "█") || !strings.Contains(out, "https://hermes.vpn.example") || !strings.Contains(out, "Link:   hermesbridge://pair?") {
		t.Fatalf("pair output:\n%s", out)
	}
	if out := runOK("devices"); !strings.HasPrefix(out, "ID") {
		t.Fatalf("devices: %q", out)
	}
	if out := runOK("audit", "5"); !strings.HasPrefix(out, "TIME") {
		t.Fatalf("audit: %q", out)
	}
	var sink bytes.Buffer
	if err := run([]string{"revoke", "dev_nope"}, &sink, getenv); err == nil {
		t.Fatal("revoking an unknown device succeeded")
	}
	if err := run([]string{"bogus"}, &sink, getenv); err == nil {
		t.Fatal("unknown command accepted")
	}
	delete(env, "HERMES_BRIDGE_PUBLIC_URL")
	if err := run([]string{"pair"}, &sink, getenv); err == nil {
		t.Fatal("pair without public URL succeeded")
	}
}

// A bridge exposed with its sign-in forgotten doesn't start open (security audit, finding 10).
func TestServeNeedsAnExplicitSignIn(t *testing.T) {
	env := map[string]string{"HERMES_BRIDGE_DB": filepath.Join(t.TempDir(), "bridge.db"), "HERMES_BRIDGE_LISTEN": "127.0.0.1:0"}
	var out bytes.Buffer
	err := run([]string{"serve"}, &out, func(k string) string { return env[k] })
	if err == nil || !strings.Contains(err.Error(), "HERMES_BRIDGE_AUTH") {
		t.Fatalf("got %v", err)
	}
}

// With no gateway to reach, the bridge still listens and says why on /healthz rather than
// holding its port shut (or exiting): it can share a pod with Hermes's Webapp.
func TestServeListensBeforeTheGatewayAnswers(t *testing.T) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := l.Addr().String()
	l.Close()
	dir := t.TempDir()
	env := map[string]string{
		"HERMES_BRIDGE_DB":     filepath.Join(dir, "bridge.db"),
		"HERMES_BRIDGE_LISTEN": addr,
		"HERMES_BRIDGE_AUTH":   "none",
		"HERMES_HOME":          dir,
	}
	cfg, err := config.FromEnv(func(k string) string { return env[k] })
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- serve(ctx, cfg) }()

	var resp *http.Response
	for range 50 {
		if resp, err = http.Get("http://" + addr + "/healthz"); err == nil {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if err != nil {
		t.Fatalf("not listening: %v", err)
	}
	b, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != http.StatusServiceUnavailable || !strings.Contains(string(b), `"gateway":"unavailable"`) {
		t.Fatalf("healthz: %d %s", resp.StatusCode, b)
	}
	cancel()
	select {
	case err := <-done:
		if err != nil {
			t.Fatalf("serve: %v", err)
		}
	case <-time.After(15 * time.Second):
		t.Fatal("serve didn't stop")
	}
}

// decrypt-keys needs no configuration, and leaves a file only its owner can read.
func TestDecryptKeys(t *testing.T) {
	id, err := age.GenerateHybridIdentity()
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	in := filepath.Join(dir, "in")
	if err := os.Mkdir(in, 0o700); err != nil {
		t.Fatal(err)
	}
	ct, err := keys.Encrypt(id.Recipient(), "sk-1")
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(in, "secrets..MCP_A_API_KEY.age"), []byte(ct), 0o600); err != nil {
		t.Fatal(err)
	}
	idFile, out := filepath.Join(dir, "id"), filepath.Join(dir, "env")
	if err := os.WriteFile(idFile, []byte(id.String()), 0o600); err != nil {
		t.Fatal(err)
	}
	var sink strings.Builder
	if err := run([]string{"decrypt-keys", "--identity", idFile, "--out", out, in}, &sink, func(string) string { return "" }); err != nil {
		t.Fatal(err)
	}
	b, err := os.ReadFile(out)
	if err != nil || string(b) != "export MCP_A_API_KEY='sk-1'\n" {
		t.Fatalf("%q %v", b, err)
	}
	if st, _ := os.Stat(out); st.Mode().Perm() != 0o600 {
		t.Fatalf("mode %v", st.Mode())
	}
	if err := run([]string{"decrypt-keys", in}, &sink, func(string) string { return "" }); err == nil {
		t.Fatal("missing flags accepted")
	}
}
