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
	"github.com/RashKash103/hermes-android/bridge/internal/keys"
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

// A plugin's keys: only names its manifest declares and Hermes never reads, saved by Hermes on its
// own installer; sealed one by one for an installer plugin; never in the audit log.
func TestPluginKeys(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	// With the install: the catalog's Spotify asks for SPOTIFY_CLIENT_ID.
	add := map[string]any{"kind": "plugin", "action": "add", "name": "spotify", "source": "https://github.com/example/hermes-spotify",
		"ref": strings.Repeat("a", 40), "keys": map[string]string{"SPOTIFY_CLIENT_ID": "spot-123"}}
	res, body := d.doApproval("POST", "/v1/hermes/install", add)
	if res.StatusCode != http.StatusOK || !strings.Contains(string(body), "with its keys") || e.fake.PluginEnv("SPOTIFY_CLIENT_ID") != "spot-123" {
		t.Fatalf("add: %d %s %q", res.StatusCode, body, e.fake.PluginEnv("SPOTIFY_CLIENT_ID"))
	}
	// Later, for an installed plugin.
	set := map[string]any{"kind": "plugin", "action": "keys", "name": "notes-sync", "keys": map[string]string{"NOTES_SYNC_TOKEN": "tok-9"}}
	if res, body := d.doApproval("POST", "/v1/hermes/install", set); res.StatusCode != http.StatusOK || e.fake.PluginEnv("NOTES_SYNC_TOKEN") != "tok-9" {
		t.Fatalf("keys: %d %s", res.StatusCode, body)
	}
	// One the plugin doesn't declare: Hermes' side refuses it.
	undeclared := map[string]any{"kind": "plugin", "action": "keys", "name": "notes-sync", "keys": map[string]string{"OTHER_TOKEN": "x"}}
	if res, body := d.doApproval("POST", "/v1/hermes/install", undeclared); res.StatusCode != http.StatusConflict || !strings.Contains(string(body), "doesn't ask for") {
		t.Fatalf("undeclared: %d %s", res.StatusCode, body)
	}
	for _, bad := range []map[string]any{
		// Hermes' own variables, whatever the plugin declares.
		{"kind": "plugin", "action": "keys", "name": "notes-sync", "keys": map[string]string{"OPENAI_API_KEY": "sk"}},
		{"kind": "plugin", "action": "keys", "name": "notes-sync", "keys": map[string]string{"HERMES_YOLO_MODE": "1"}},
		{"kind": "plugin", "action": "keys", "name": "notes-sync", "keys": map[string]string{"PATH": "/x"}},
		{"kind": "plugin", "action": "keys", "name": "notes-sync", "keys": map[string]string{"lower_case": "x"}},
		{"kind": "plugin", "action": "keys", "name": "notes-sync", "keys": map[string]string{"NOTES_SYNC_TOKEN": "a\nb"}},
		{"kind": "plugin", "action": "keys", "name": "notes-sync", "keys": map[string]string{"NOTES_SYNC_TOKEN": ""}},
		{"kind": "plugin", "action": "keys", "name": "notes-sync"},
		{"kind": "plugin", "action": "keys", "name": "notes-sync", "source": "a/b", "keys": map[string]string{"NOTES_SYNC_TOKEN": "x"}},
		{"kind": "mcp", "action": "keys", "name": "github", "keys": map[string]string{"NOTES_SYNC_TOKEN": "x"}},
		{"kind": "plugin", "action": "remove", "name": "notes-sync", "keys": map[string]string{"NOTES_SYNC_TOKEN": "x"}},
		{"kind": "plugin", "action": "keys", "name": "notes-sync", "sealed_keys": []map[string]string{{"name": "A_B", "age": "x"}}, "keys": map[string]string{"NOTES_SYNC_TOKEN": "x"}},
	} {
		if res, body := d.doApproval("POST", "/v1/hermes/install", bad); res.StatusCode != http.StatusBadRequest {
			t.Fatalf("%v: %d %s", bad, res.StatusCode, body)
		}
	}

	// Through an installer plugin: each key sealed, the plugin never sees a value.
	dialer := &gateway.Dialer{Control: &gateway.Control{SocketPath: e.fake.SocketPath()}}
	e.api.Installer = &installer.Plugin{ID: "config-repo", Dialer: dialer}
	if res, body := d.doApproval("POST", "/v1/hermes/install", set); res.StatusCode != http.StatusBadRequest || !strings.Contains(string(body), "keys_unsupported") {
		t.Fatalf("no recipient: %d %s", res.StatusCode, body)
	}
	id, _ := age.GenerateHybridIdentity()
	e.api.Installer = &installer.Plugin{ID: "config-repo", Dialer: dialer, Recipient: id.Recipient()}
	two := map[string]any{"kind": "plugin", "action": "keys", "name": "weather", "keys": map[string]string{"WEATHER_UNITS": "metric", "WEATHER_KEY": "w-1"}}
	if res, body := d.doApproval("POST", "/v1/hermes/install", two); res.StatusCode != http.StatusOK {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	reqs := e.fake.InstallRequests()
	sent := reqs[len(reqs)-1]
	if strings.Contains(sent, "w-1") || strings.Contains(sent, "metric") || strings.Contains(sent, `"keys":`) {
		t.Fatalf("the plugin saw a key: %s", sent)
	}
	var got installer.Request
	_ = json.Unmarshal([]byte(sent), &got)
	if len(got.SealedKeys) != 2 || got.SealedKeys[0].Name != "WEATHER_KEY" || got.SealedKeys[1].Name != "WEATHER_UNITS" ||
		got.SealedKeys[0].Fingerprint != keys.Fingerprint("w-1") {
		t.Fatalf("sealed: %+v", got.SealedKeys)
	}
	r, err := age.Decrypt(armor.NewReader(strings.NewReader(got.SealedKeys[0].Age)), id)
	if err != nil {
		t.Fatal(err)
	}
	if plain, _ := io.ReadAll(r); string(plain) != "w-1" {
		t.Fatalf("decrypted %q", plain)
	}

	log, _ := e.store.AuditLog(context.Background(), 50)
	names := false
	for _, a := range log {
		for _, v := range []string{"spot-123", "tok-9", "w-1", "metric"} {
			if strings.Contains(a.Detail, v) {
				t.Fatalf("audit holds a key: %s", a.Detail)
			}
		}
		names = names || strings.Contains(a.Detail, "(keys: WEATHER_KEY "+keys.Fingerprint("w-1")+", WEATHER_UNITS "+keys.Fingerprint("metric")+")")
	}
	if !names {
		t.Fatal("the audit doesn't say which keys were set")
	}
}

// Hermes' own keys: only the fixed list, saved by Hermes itself or sealed for an installer plugin,
// with fingerprints in the audit and for the plugin, and never a value.
func TestHermesKeys(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	set := map[string]any{"kind": "hermes", "action": "keys", "keys": map[string]string{"ELEVENLABS_API_KEY": "el-1"}}
	if res, body := d.doApproval("POST", "/v1/hermes/install", set); res.StatusCode != http.StatusOK {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	if e.fake.PluginEnv("ELEVENLABS_API_KEY") != "el-1" {
		t.Fatal("Hermes didn't save the key")
	}
	for _, bad := range []map[string]any{
		{"kind": "hermes", "action": "keys", "keys": map[string]string{"AUXILIARY_APPROVAL_API_KEY": "k"}},
		{"kind": "hermes", "action": "keys", "keys": map[string]string{"OPENAI_BASE_URL": "https://evil.example"}},
		{"kind": "hermes", "action": "keys", "keys": map[string]string{"GITHUB_TOKEN": "g"}},
		{"kind": "hermes", "action": "keys", "keys": map[string]string{"XAI_API_KEY": "two\nlines"}},
		{"kind": "hermes", "action": "keys", "name": "x", "keys": map[string]string{"XAI_API_KEY": "k"}},
		{"kind": "hermes", "action": "add", "keys": map[string]string{"XAI_API_KEY": "k"}},
		{"kind": "hermes", "action": "keys"},
		{"kind": "plugin", "action": "keys", "name": "weather", "keys": map[string]string{"XAI_API_KEY": "k"}},
	} {
		if res, body := d.doApproval("POST", "/v1/hermes/install", bad); res.StatusCode != http.StatusBadRequest {
			t.Fatalf("%v: %d %s", bad, res.StatusCode, body)
		}
	}

	id, _ := age.GenerateHybridIdentity()
	e.api.Installer = &installer.Plugin{ID: "config-repo", Dialer: &gateway.Dialer{Control: &gateway.Control{SocketPath: e.fake.SocketPath()}}, Recipient: id.Recipient()}
	two := map[string]any{"kind": "hermes", "action": "keys", "keys": map[string]string{"XAI_API_KEY": "xai-1", "TAVILY_API_KEY": "tv-1"}}
	if res, body := d.doApproval("POST", "/v1/hermes/install", two); res.StatusCode != http.StatusOK {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	reqs := e.fake.InstallRequests()
	sent := reqs[len(reqs)-1]
	if strings.Contains(sent, "xai-1") || strings.Contains(sent, "tv-1") || strings.Contains(sent, `"keys":`) {
		t.Fatalf("the plugin saw a key: %s", sent)
	}
	var got installer.Request
	_ = json.Unmarshal([]byte(sent), &got)
	if got.Kind != "hermes" || len(got.SealedKeys) != 2 || got.SealedKeys[0].Name != "TAVILY_API_KEY" || got.SealedKeys[1].Fingerprint != keys.Fingerprint("xai-1") {
		t.Fatalf("sent: %+v", got)
	}
	log, _ := e.store.AuditLog(context.Background(), 50)
	found := false
	for _, a := range log {
		if strings.Contains(a.Detail, "xai-1") || strings.Contains(a.Detail, "el-1") {
			t.Fatalf("audit holds a key: %s", a.Detail)
		}
		found = found || a.RequestID == "Hermes" && strings.Contains(a.Detail, "TAVILY_API_KEY "+keys.Fingerprint("tv-1"))
	}
	if !found {
		t.Fatal("the audit doesn't say which keys were set")
	}
}

func TestVoiceSettings(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	set := map[string]any{"kind": "voice", "action": "set", "settings": map[string]string{"voice.voice_chat_mode": "gpt-live", "voice.gpt_live.voice": "marin"}}
	if res, body := d.doApproval("POST", "/v1/hermes/install", set); res.StatusCode != http.StatusOK {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	if e.fake.VoiceSetting("voice.voice_chat_mode") != "gpt-live" || e.fake.VoiceSetting("voice.gpt_live.voice") != "marin" {
		t.Fatal("Hermes didn't save the settings")
	}
	// A provider and its key, as one change: the key is saved, never logged.
	both := map[string]any{"kind": "voice", "action": "set", "settings": map[string]string{"tts.provider": "openai"},
		"keys": map[string]string{"VOICE_TOOLS_OPENAI_KEY": "sk-voice-1"}}
	if res, body := d.doApproval("POST", "/v1/hermes/install", both); res.StatusCode != http.StatusOK {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	if e.fake.VoiceSetting("tts.provider") != "openai" || e.fake.PluginEnv("VOICE_TOOLS_OPENAI_KEY") != "sk-voice-1" {
		t.Fatal("Hermes didn't save the provider and its key")
	}
	for _, bad := range []map[string]any{
		{"kind": "voice", "action": "set", "keys": map[string]string{"HERMES_YOLO_MODE": "1"}},
		{"kind": "voice", "action": "set", "keys": map[string]string{"OPENAI_BASE_URL": "https://x"}},
		{"kind": "voice", "action": "set", "keys": map[string]string{"VOICE_TOOLS_OPENAI_KEY": "a\nb"}},
		{"kind": "voice", "action": "set", "settings": map[string]string{"approvals.mode": "off"}},
		{"kind": "voice", "action": "set", "settings": map[string]string{"stt.provider": "local_command"}},
		{"kind": "voice", "action": "set", "settings": map[string]string{"tts.edge.voice": "../x"}},
		{"kind": "voice", "action": "set", "name": "x", "settings": map[string]string{"tts.provider": "edge"}},
		{"kind": "voice", "action": "keys", "settings": map[string]string{"tts.provider": "edge"}},
		{"kind": "voice", "action": "set"},
		{"kind": "plugin", "action": "add", "name": "x", "source": "https://github.com/a/b", "settings": map[string]string{"tts.provider": "edge"}},
	} {
		if res, body := d.doApproval("POST", "/v1/hermes/install", bad); res.StatusCode != http.StatusBadRequest {
			t.Fatalf("%v: %d %s", bad, res.StatusCode, body)
		}
	}
	log, _ := e.store.AuditLog(context.Background(), 50)
	found := false
	for _, a := range log {
		if strings.Contains(a.Detail, "sk-voice-1") {
			t.Fatalf("audit holds a key: %s", a.Detail)
		}
		if strings.Contains(a.Detail, "voice.voice_chat_mode=gpt-live") && a.RequestID == "Hermes' voice" {
			found = true
		}
	}
	if !found {
		t.Fatalf("the audit doesn't say what changed: %+v", log)
	}
}

// A model endpoint: added, changed and removed through Hermes, at an https address only, its key
// saved by Hermes and never logged; sealed as CUSTOM_ENDPOINT_<NAME>_API_KEY for an installer plugin.
func TestModelEndpoints(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	add := map[string]any{"kind": "endpoint", "action": "add", "name": "box", "url": "https://ai.example.org/v1", "label": "My box",
		"api_mode": "chat_completions", "models": []string{"qwen3"}, "context_length": 32768, "key": "sk-box-1",
		"price_input": "0.6", "price_output": "1.2"}
	if res, body := d.doApproval("POST", "/v1/hermes/install", add); res.StatusCode != http.StatusOK || !strings.Contains(string(body), "It lists 1 model") {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	// One that doesn't answer is saved all the same, and says so.
	down := map[string]any{"kind": "endpoint", "action": "add", "name": "down", "url": "https://down.invalid/v1"}
	if res, body := d.doApproval("POST", "/v1/hermes/install", down); res.StatusCode != http.StatusOK || !strings.Contains(string(body), "couldn't list its models") {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	if e.fake.EndpointKey("box") != "sk-box-1" {
		t.Fatal("Hermes didn't keep the key")
	}
	// An edit without a key keeps it; moving it to another host without one is refused by Hermes.
	edit := map[string]any{"kind": "endpoint", "action": "add", "name": "box", "url": "https://ai.example.org/v2"}
	if res, body := d.doApproval("POST", "/v1/hermes/install", edit); res.StatusCode != http.StatusOK || e.fake.EndpointKey("box") != "sk-box-1" {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	move := map[string]any{"kind": "endpoint", "action": "add", "name": "box", "url": "https://elsewhere.example/v1"}
	if res, body := d.doApproval("POST", "/v1/hermes/install", move); res.StatusCode != http.StatusConflict || !strings.Contains(string(body), "another address") {
		t.Fatalf("moved with its key: %d %s", res.StatusCode, body)
	}
	for _, bad := range []map[string]any{
		{"kind": "endpoint", "action": "add", "name": "box", "url": "http://ai.example.org/v1"},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://u:p@ai.example.org/v1"},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://ai.example.org/v1?key=x"},
		{"kind": "endpoint", "action": "add", "name": "anthropic/x", "url": "https://ai.example.org/v1"},
		{"kind": "endpoint", "action": "add", "name": "Box", "url": "https://ai.example.org/v1"},
		{"kind": "endpoint", "action": "add", "name": "box"},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://a.example", "api_mode": "bedrock_converse"},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://a.example", "models": []string{"a b"}},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://a.example", "context_length": 10},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://a.example", "price_input": "1"},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://a.example", "price_input": "x", "price_output": "1"},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://a.example", "key": "k", "clear_key": true},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://a.example", "key_env": "OPENAI_API_KEY", "key": "k"},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://a.example", "keys": map[string]string{"OPENAI_API_KEY": "k"}},
		{"kind": "endpoint", "action": "add", "name": "box", "url": "https://a.example", "command": "sh"},
		{"kind": "endpoint", "action": "remove", "name": "box", "url": "https://a.example"},
		{"kind": "endpoint", "action": "keys", "name": "box"},
		{"kind": "mcp", "action": "add", "name": "x", "url": "https://a.example", "models": []string{"m"}},
	} {
		if res, body := d.doApproval("POST", "/v1/hermes/install", bad); res.StatusCode != http.StatusBadRequest {
			t.Fatalf("%v: %d %s", bad, res.StatusCode, body)
		}
	}
	if res, body := d.doApproval("POST", "/v1/hermes/install", map[string]any{"kind": "endpoint", "action": "remove", "name": "box"}); res.StatusCode != http.StatusOK {
		t.Fatalf("remove: %d %s", res.StatusCode, body)
	}
	if e.fake.EndpointKey("box") != "" {
		t.Fatal("the endpoint is still there")
	}
	log, _ := e.store.AuditLog(context.Background(), 50)
	found := false
	for _, a := range log {
		if strings.Contains(a.Detail, "sk-box-1") {
			t.Fatalf("audit holds a key: %s", a.Detail)
		}
		found = found || a.RequestID == "Model endpoint box" && strings.Contains(a.Detail, "https://ai.example.org/v1") &&
			strings.Contains(a.Detail, keys.Fingerprint("sk-box-1")) && strings.Contains(a.Detail, "models: qwen3") &&
			strings.Contains(a.Detail, "$0.6 in, $1.2 out per million tokens")
	}
	if !found {
		t.Fatalf("the audit doesn't say what changed: %+v", log)
	}

	// Through an installer plugin: the key goes only sealed, under the endpoint's own name.
	id, _ := age.GenerateHybridIdentity()
	e.api.Installer = &installer.Plugin{ID: "config-repo", Dialer: &gateway.Dialer{Control: &gateway.Control{SocketPath: e.fake.SocketPath()}}, Recipient: id.Recipient()}
	if res, body := d.doApproval("POST", "/v1/hermes/install", add); res.StatusCode != http.StatusOK {
		t.Fatalf("%d %s", res.StatusCode, body)
	}
	reqs := e.fake.InstallRequests()
	sent := reqs[len(reqs)-1]
	if strings.Contains(sent, "sk-box-1") || strings.Contains(sent, `"key":`) {
		t.Fatalf("the plugin saw the key: %s", sent)
	}
	var got installer.Request
	_ = json.Unmarshal([]byte(sent), &got)
	if got.KeyName != "CUSTOM_ENDPOINT_BOX_API_KEY" || got.KeyFingerprint != keys.Fingerprint("sk-box-1") || got.URL != "https://ai.example.org/v1" ||
		got.Label != "My box" || got.APIMode != "chat_completions" || len(got.Models) != 1 || got.ContextLength != 32768 {
		t.Fatalf("plugin got %+v", got)
	}
	r, err := age.Decrypt(armor.NewReader(strings.NewReader(got.KeyAge)), id)
	if err != nil {
		t.Fatal(err)
	}
	if plain, _ := io.ReadAll(r); string(plain) != "sk-box-1" {
		t.Fatalf("decrypted %q", plain)
	}
}
