package keys

import (
	"bytes"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"filippo.io/age"
)

func TestEnvName(t *testing.T) {
	for in, want := range map[string]string{"weather": "MCP_WEATHER_API_KEY", "my-files.v2": "MCP_MY_FILES_V2_API_KEY", "GitHub": "MCP_GITHUB_API_KEY"} {
		if got := EnvName(in); got != want || !ValidName(got) {
			t.Errorf("%s: %s", in, got)
		}
	}
}

func TestRoundTripThroughADirectory(t *testing.T) {
	id, err := age.GenerateHybridIdentity()
	if err != nil {
		t.Fatal(err)
	}
	r, err := ParseRecipient(id.Recipient().String())
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	keyDir := filepath.Join(dir, "keys")
	if err := os.Mkdir(keyDir, 0o700); err != nil {
		t.Fatal(err)
	}
	write := func(name, value string) {
		t.Helper()
		ct, err := Encrypt(r, value)
		if err != nil {
			t.Fatal(err)
		}
		if len(value) > 8 && strings.Contains(ct, value) { // short values can turn up in base64 by chance
			t.Fatal("ciphertext holds the value")
		}
		if err := os.WriteFile(filepath.Join(keyDir, name), []byte(ct), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	write("secrets..MCP_WEATHER_API_KEY.age", `sk-it's "quoted" $HOME`)
	write("MCP_FILES_API_KEY.age", "abc")
	write("secrets..PATH.age", "/evil")          // not an allowed prefix
	write("secrets..mcp_lower.age", "x")         // not a variable name
	write("secrets..MCP_X_API_KEY.age.bak", "x") // not .age
	// A plugin's keys: taken only with pluginKey, and only under names it allows.
	write("secrets..plugins..spotify..SPOTIFY_CLIENT_ID.age", "spot")
	write("secrets..plugins..spotify..OPENAI_API_KEY.age", "sk-model")
	write("secrets..plugins..PATH.age", "/evil") // not in a plugin's folder
	other, _ := age.GenerateHybridIdentity()
	ct, _ := Encrypt(other.Recipient(), "for someone else")
	_ = os.WriteFile(filepath.Join(keyDir, "MCP_OTHER_API_KEY.age"), []byte(ct), 0o600)
	idFile := filepath.Join(dir, "identity")
	if err := os.WriteFile(idFile, []byte(id.String()+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	var out, errs bytes.Buffer
	n, err := DecryptDir(idFile, keyDir, []string{"MCP_"}, nil, &out, &errs)
	if err != nil || n != 2 || strings.Contains(out.String(), "SPOTIFY") {
		t.Fatalf("%d %v\n%s", n, err, errs.String())
	}
	var plugins, perrs bytes.Buffer
	allow := func(name string) error {
		if name == "OPENAI_API_KEY" || name == "PATH" {
			return errors.New("Hermes' own")
		}
		return nil
	}
	if n, err := DecryptDir(idFile, keyDir, []string{"MCP_"}, allow, &plugins, &perrs); err != nil || n != 3 {
		t.Fatalf("with plugin keys: %d %v\n%s", n, err, perrs.String())
	}
	if !strings.Contains(plugins.String(), "export SPOTIFY_CLIENT_ID='spot'") || strings.Contains(plugins.String(), "sk-model") ||
		strings.Contains(plugins.String(), "/evil") || !strings.Contains(perrs.String(), "OPENAI_API_KEY.age") {
		t.Fatalf("plugin keys: %s\n%s", plugins.String(), perrs.String())
	}
	if !strings.Contains(errs.String(), "PATH.age") || !strings.Contains(errs.String(), "MCP_OTHER_API_KEY.age") {
		t.Fatalf("skips: %s", errs.String())
	}
	// A shell sourcing the file sees the exact values.
	envFile := filepath.Join(dir, "env")
	if err := os.WriteFile(envFile, out.Bytes(), 0o600); err != nil {
		t.Fatal(err)
	}
	got, err := exec.Command("sh", "-c", `. "$1"; printf '%s|%s' "$MCP_WEATHER_API_KEY" "$MCP_FILES_API_KEY"`, "sh", envFile).Output()
	if err != nil {
		t.Fatal(err)
	}
	if string(got) != `sk-it's "quoted" $HOME|abc` {
		t.Fatalf("%q", got)
	}
}

func TestLimits(t *testing.T) {
	id, _ := age.GenerateHybridIdentity()
	if _, err := Encrypt(id.Recipient(), ""); err == nil {
		t.Fatal("empty key encrypted")
	}
	if _, err := Encrypt(id.Recipient(), strings.Repeat("x", MaxValue+1)); err == nil {
		t.Fatal("long key encrypted")
	}
	if _, err := ParseRecipient("ssh-ed25519 AAAA"); err == nil {
		t.Fatal("not an age key")
	}
}
