package api_test

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"testing"

	"filippo.io/age"
	"filippo.io/age/armor"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/installer"
)

func get(t *testing.T, d *device, path string) string {
	t.Helper()
	res, body := d.do("GET", path, nil)
	if res.StatusCode != http.StatusOK {
		t.Fatalf("%s: %d %s", path, res.StatusCode, body)
	}
	return string(body)
}

// Installs: approval key only, carried out by Hermes by default, audited with how they went.
func TestInstallThroughHermes(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	add := map[string]any{"kind": "mcp", "action": "add", "name": "weather", "url": "https://weather.example/mcp"}

	if res, body := d.do("POST", "/v1/hermes/install", add); res.StatusCode != http.StatusForbidden {
		t.Fatalf("device key: %d %s", res.StatusCode, body)
	}
	res, body := d.doApproval("POST", "/v1/hermes/install", add)
	var got installer.Result
	_ = json.Unmarshal(body, &got)
	if res.StatusCode != http.StatusOK || got.Status != installer.StatusApplied || e.fake.MCPReloads() != 1 {
		t.Fatalf("add: %d %s, reloads %d", res.StatusCode, body, e.fake.MCPReloads())
	}
	// Adding it twice: Hermes refuses, and says why.
	if res, body := d.doApproval("POST", "/v1/hermes/install", add); res.StatusCode != http.StatusConflict || !strings.Contains(string(body), "already exists") {
		t.Fatalf("add twice: %d %s", res.StatusCode, body)
	}
	for _, step := range []map[string]any{
		{"kind": "mcp", "action": "add", "name": "files", "command": "npx", "args": []string{"-y", "@modelcontextprotocol/server-filesystem", "/opt/data/notes"}},
		{"kind": "mcp", "action": "remove", "name": "weather"},
		{"kind": "plugin", "action": "add", "name": "recipes", "source": "someone/recipes", "ref": "v1.2.0"},
		{"kind": "plugin", "action": "disable", "name": "recipes"},
		{"kind": "plugin", "action": "enable", "name": "disk-cleanup"},
		{"kind": "plugin", "action": "remove", "name": "recipes"},
		// Two bundled plugins are named deepinfra: a switch names one by its key.
		{"kind": "plugin", "action": "enable", "name": "image-gen/deepinfra"},
	} {
		if res, body := d.doApproval("POST", "/v1/hermes/install", step); res.StatusCode != http.StatusOK {
			t.Fatalf("%v: %d %s", step, res.StatusCode, body)
		}
	}
	servers := get(t, d, "/v1/hermes/installer")
	if !strings.Contains(servers, `"installer":"hermes"`) || !strings.Contains(servers, `"mcp_toggle":false`) {
		t.Fatalf("installer: %s", servers)
	}
	// Hermes can't switch an MCP server off; and malformed requests never reach it.
	if res, body := d.doApproval("POST", "/v1/hermes/install", map[string]any{"kind": "mcp", "action": "disable", "name": "github"}); res.StatusCode != http.StatusConflict {
		t.Fatalf("mcp disable: %d %s", res.StatusCode, body)
	}
	for _, bad := range []map[string]any{
		{"kind": "mcp", "action": "add", "name": "x"},
		{"kind": "mcp", "action": "add", "name": "x", "url": "https://a.example", "command": "npx"},
		{"kind": "mcp", "action": "add", "name": "x", "url": "file:///etc/passwd"},
		{"kind": "mcp", "action": "add", "name": "../x", "url": "https://a.example"},
		{"kind": "mcp", "action": "add", "name": "x", "url": "https://a.example", "bearer_token": "secret"},
		{"kind": "plugin", "action": "add", "name": "x", "source": "--upload-pack=evil"},
		{"kind": "plugin", "action": "add", "name": "x", "source": "-c/x"},
		{"kind": "plugin", "action": "add", "name": "x", "source": "a/b", "ref": "-x"},
		{"kind": "plugin", "action": "remove", "name": "x", "source": "a/b"},
		{"kind": "plugin", "action": "remove", "name": "image-gen/deepinfra"},
		{"kind": "mcp", "action": "remove", "name": "a/b"},
		{"kind": "plugin", "action": "disable", "name": "a/b/c"},
		{"kind": "plugin", "action": "disable", "name": "../deepinfra"},
		{"kind": "skill", "action": "add", "name": "x"},
		{"kind": "plugin", "action": "upgrade", "name": "x"},
	} {
		if res, body := d.doApproval("POST", "/v1/hermes/install", bad); res.StatusCode != http.StatusBadRequest {
			t.Fatalf("%v: %d %s", bad, res.StatusCode, body)
		}
	}

	log, err := e.store.AuditLog(context.Background(), 20)
	if err != nil {
		t.Fatal(err)
	}
	var audit []string
	for _, a := range log {
		audit = append(audit, a.Action+" "+strings.SplitN(a.Detail, ":", 2)[0])
	}
	// The phone can read the same log, as its own entries.
	if res, body := d.do("GET", "/v1/audit", nil); res.StatusCode != http.StatusOK || !strings.Contains(string(body), `"action":"hermes.install.mcp.add"`) ||
		!strings.Contains(string(body), `"this_device":true`) || !strings.Contains(string(body), `"device":"phone"`) {
		t.Fatalf("audit: %d %s", res.StatusCode, body)
	}
	other := e.pair("tablet")
	if _, body := other.do("GET", "/v1/audit", nil); !strings.Contains(string(body), `"this_device":false`) {
		t.Fatalf("another phone of the same user: %s", body)
	}
	want := "hermes.install.mcp.disable failed|hermes.install.plugin.enable applied|hermes.install.plugin.remove applied|hermes.install.plugin.enable applied|" +
		"hermes.install.plugin.disable applied|hermes.install.plugin.add applied|hermes.install.mcp.remove applied|" +
		"hermes.install.mcp.add applied|hermes.install.mcp.add failed|hermes.install.mcp.add applied"
	if strings.Join(audit, "|") != want {
		t.Fatalf("audit:\n%s\nwant\n%s", strings.Join(audit, "|"), want)
	}
}

// With an installer plugin configured, the bridge hands the request over as is and passes on
// the pull request it opened.
func TestInstallThroughAPlugin(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	e.api.Installer = &installer.Plugin{ID: "config-repo", Dialer: &gateway.Dialer{Control: &gateway.Control{SocketPath: e.fake.SocketPath()}}}
	res, body := d.doApproval("POST", "/v1/hermes/install", map[string]any{"kind": "mcp", "action": "add", "name": "weather", "url": "https://weather.example/mcp"})
	var got installer.Result
	_ = json.Unmarshal(body, &got)
	if res.StatusCode != http.StatusOK || got.Status != installer.StatusProposed || got.URL != "https://git.example/config/pull/7" {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	if reqs := e.fake.InstallRequests(); len(reqs) != 1 || reqs[0] != `{"kind":"mcp","action":"add","name":"weather","url":"https://weather.example/mcp"}` {
		t.Fatalf("plugin got %v", reqs)
	}
	if e.fake.MCPReloads() != 0 {
		t.Fatal("a proposal changed Hermes")
	}
	if _, body := d.do("GET", "/v1/hermes/installer", nil); !strings.Contains(string(body), `"installer":"plugin:config-repo"`) {
		t.Fatalf("installer: %s", body)
	}
}

// A key: Hermes' own installer hands it to Hermes, which keeps it; an installer plugin gets it only
// encrypted to the configured public key; and the audit log never holds it.
func TestInstallWithAKey(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	http1 := map[string]any{"kind": "mcp", "action": "add", "name": "weather", "url": "https://weather.example/mcp", "key": "sk-weather"}
	if res, body := d.doApproval("POST", "/v1/hermes/install", http1); res.StatusCode != http.StatusOK {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	stdio := map[string]any{"kind": "mcp", "action": "add", "name": "gh", "command": "npx", "args": []string{"-y", "gh-mcp@1.0.0"}, "key": "ghp_x", "key_env": "GITHUB_TOKEN"}
	if res, body := d.doApproval("POST", "/v1/hermes/install", stdio); res.StatusCode != http.StatusOK {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	if e.fake.MCPKey("weather") != "sk-weather" || e.fake.MCPKey("gh") != "GITHUB_TOKEN=ghp_x" {
		t.Fatalf("keys: %q %q", e.fake.MCPKey("weather"), e.fake.MCPKey("gh"))
	}
	for _, bad := range []map[string]any{
		{"kind": "plugin", "action": "add", "name": "x", "source": "a/b", "key": "k"},
		{"kind": "mcp", "action": "remove", "name": "weather", "key": "k"},
		{"kind": "mcp", "action": "add", "name": "x", "url": "https://a.example", "key": "k", "key_env": "TOKEN"},
		{"kind": "mcp", "action": "add", "name": "x", "url": "https://a.example", "key": "a\nb"},
		{"kind": "mcp", "action": "add", "name": "x", "url": "https://a.example", "key_age": "x"},
	} {
		if res, body := d.doApproval("POST", "/v1/hermes/install", bad); res.StatusCode != http.StatusBadRequest {
			t.Fatalf("%v: %d %s", bad, res.StatusCode, body)
		}
	}

	// Through a plugin with no public key: refused before anything is sent.
	dialer := &gateway.Dialer{Control: &gateway.Control{SocketPath: e.fake.SocketPath()}}
	e.api.Installer = &installer.Plugin{ID: "config-repo", Dialer: dialer}
	if res, body := d.doApproval("POST", "/v1/hermes/install", http1); res.StatusCode != http.StatusBadRequest || !strings.Contains(string(body), "keys_unsupported") {
		t.Fatalf("no recipient: %d %s", res.StatusCode, body)
	}
	id, _ := age.GenerateHybridIdentity()
	e.api.Installer = &installer.Plugin{ID: "config-repo", Dialer: dialer, Recipient: id.Recipient()}
	if _, body := d.do("GET", "/v1/hermes/installer", nil); !strings.Contains(string(body), `"keys":true`) {
		t.Fatalf("installer: %s", body)
	}
	if res, body := d.doApproval("POST", "/v1/hermes/install", http1); res.StatusCode != http.StatusOK {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	reqs := e.fake.InstallRequests()
	sent := reqs[len(reqs)-1]
	if strings.Contains(sent, "sk-weather") || strings.Contains(sent, `"key":`) {
		t.Fatalf("the plugin saw the key: %s", sent)
	}
	var got installer.Request
	_ = json.Unmarshal([]byte(sent), &got)
	r, err := age.Decrypt(armor.NewReader(strings.NewReader(got.KeyAge)), id)
	if err != nil || got.KeyName != "MCP_WEATHER_API_KEY" {
		t.Fatalf("%v %+v", err, got)
	}
	if plain, _ := io.ReadAll(r); string(plain) != "sk-weather" {
		t.Fatalf("decrypted %q", plain)
	}

	log, _ := e.store.AuditLog(context.Background(), 20)
	for _, a := range log {
		if strings.Contains(a.Detail, "sk-weather") || strings.Contains(a.Detail, "ghp_x") {
			t.Fatalf("audit holds a key: %s", a.Detail)
		}
	}
}
