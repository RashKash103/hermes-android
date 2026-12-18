package main

import (
	"bytes"
	"path/filepath"
	"strings"
	"testing"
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
