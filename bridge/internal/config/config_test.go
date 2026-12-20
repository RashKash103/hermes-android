package config

import (
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/userauth"
)

func env(m map[string]string) func(string) string { return func(k string) string { return m[k] } }

func TestDefaults(t *testing.T) {
	c, err := FromEnv(env(nil))
	if err != nil {
		t.Fatal(err)
	}
	if c.Listen != ":8080" || c.ControlSocket != "/opt/data/gateway.sock" || c.PairingTTL != 5*time.Minute ||
		c.UnifiedPushEnabled() || c.LogFormat != "json" || c.InstallerPlugin != "" {
		t.Fatalf("%+v", c)
	}
}

func TestOverrides(t *testing.T) {
	c, err := FromEnv(env(map[string]string{
		"HERMES_HOME":               "/data",
		"HERMES_BRIDGE_PUBLIC_URL":  "https://hermes.vpn.example/",
		"UNIFIEDPUSH_ALLOWED_HOSTS": " ntfy.example , ntfy2.example",
		"HERMES_BRIDGE_PAIRING_TTL": "2m",
		"HERMES_BRIDGE_INSTALLER":   "plugin:config-repo",
	}))
	if err != nil {
		t.Fatal(err)
	}
	if c.ControlSocket != "/data/gateway.sock" || c.PublicURL != "https://hermes.vpn.example" || c.PairingTTL != 2*time.Minute ||
		c.InstallerPlugin != "config-repo" {
		t.Fatalf("%+v", c)
	}
	if got := c.UnifiedPushAllowList(); len(got) != 2 || got[1] != "ntfy2.example" {
		t.Fatalf("hosts %v", got)
	}
	c, _ = FromEnv(env(map[string]string{"UNIFIEDPUSH_ALLOWED_HOSTS": "*"}))
	if !c.UnifiedPushEnabled() || c.UnifiedPushAllowList() != nil {
		t.Fatal("* should allow any host")
	}
}

func TestInvalid(t *testing.T) {
	for name, m := range map[string]map[string]string{
		"ttl":        {"HERMES_BRIDGE_PAIRING_TTL": "2h"},
		"ttl syntax": {"HERMES_BRIDGE_PAIRING_TTL": "soon"},
		"url":        {"HERMES_BRIDGE_PUBLIC_URL": "hermes.example"},
		"log":        {"HERMES_BRIDGE_LOG_FORMAT": "xml"},
		"auth":       {"HERMES_BRIDGE_AUTH": "saml"},
		"oidc":       {"HERMES_BRIDGE_AUTH": "oidc", "HERMES_BRIDGE_OIDC_ISSUER": "https://idp.example"},
		"token":      {"HERMES_BRIDGE_AUTH": "token"},
		"basic":      {"HERMES_BRIDGE_AUTH": "basic"},
		"installer":  {"HERMES_BRIDGE_INSTALLER": "git"},
		"plugin id":  {"HERMES_BRIDGE_INSTALLER": "plugin:../evil"},
		"no plugin":  {"HERMES_BRIDGE_INSTALLER": "plugin:"},
	} {
		if _, err := FromEnv(env(m)); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
}

func TestPairingURI(t *testing.T) {
	got := PairingURI("https://hermes.vpn.example", "ABCDE-FGHJK", userauth.Method{Type: "none"})
	u, err := url.Parse(got)
	if err != nil {
		t.Fatal(err)
	}
	q := u.Query()
	if u.Scheme != "hermesbridge" || u.Host != "pair" || q.Get("v") != "1" || q.Get("url") != "https://hermes.vpn.example" || q.Get("code") != "ABCDE-FGHJK" {
		t.Fatalf("%s", got)
	}
}

func TestPairingURIWithSignIn(t *testing.T) {
	c, err := FromEnv(env(map[string]string{
		"HERMES_BRIDGE_AUTH": "oidc", "HERMES_BRIDGE_OIDC_ISSUER": "https://auth.example/application/o/hermes/",
		"HERMES_BRIDGE_OIDC_CLIENT_ID": "hermes-android",
	}))
	if err != nil {
		t.Fatal(err)
	}
	m, err := c.AuthMethod()
	if err != nil {
		t.Fatal(err)
	}
	u, _ := url.Parse(PairingURI("https://bridge.example", "ABCDE-FGHJK", m))
	q := u.Query()
	if q.Get("auth") != "oidc" || q.Get("issuer") != "https://auth.example/application/o/hermes" ||
		q.Get("client_id") != "hermes-android" || q.Get("scopes") != "openid profile offline_access" || q.Get("bearer") != "id_token" {
		t.Fatalf("%s", u)
	}
	u, _ = url.Parse(PairingURI("https://bridge.example", "ABCDE-FGHJK", userauth.Method{Type: "token"}))
	if q := u.Query(); q.Get("auth") != "token" || q.Has("issuer") {
		t.Fatalf("%s", u)
	}
}

func TestUserAuthFiles(t *testing.T) {
	dir := t.TempDir()
	tok := filepath.Join(dir, "token")
	_ = os.WriteFile(tok, []byte(strings.Repeat("x", 40)+"\n"), 0o600)
	c, err := FromEnv(env(map[string]string{"HERMES_BRIDGE_AUTH": "token", "HERMES_BRIDGE_TOKEN_FILE": tok}))
	if err != nil {
		t.Fatal(err)
	}
	if ua, err := c.UserAuth(nil); err != nil || ua.Method().Type != "token" {
		t.Fatalf("%v %v", ua, err)
	}
	c, _ = FromEnv(env(map[string]string{"HERMES_BRIDGE_AUTH": "basic", "HERMES_BRIDGE_HTPASSWD_FILE": filepath.Join(dir, "missing")}))
	if _, err := c.UserAuth(nil); err == nil {
		t.Fatal("missing htpasswd accepted")
	}
	c, _ = FromEnv(env(nil))
	if ua, _ := c.UserAuth(nil); ua.Method().Type != "none" {
		t.Fatal(ua.Method())
	}
}
