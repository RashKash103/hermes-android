package config

import (
	"net/url"
	"testing"
	"time"
)

func env(m map[string]string) func(string) string { return func(k string) string { return m[k] } }

func TestDefaults(t *testing.T) {
	c, err := FromEnv(env(nil))
	if err != nil {
		t.Fatal(err)
	}
	if c.Listen != ":8080" || c.ControlSocket != "/opt/data/gateway.sock" || c.PairingTTL != 5*time.Minute ||
		c.UnifiedPushEnabled() || c.LogFormat != "json" {
		t.Fatalf("%+v", c)
	}
}

func TestOverrides(t *testing.T) {
	c, err := FromEnv(env(map[string]string{
		"HERMES_HOME":               "/data",
		"HERMES_BRIDGE_PUBLIC_URL":  "https://hermes.vpn.example/",
		"UNIFIEDPUSH_ALLOWED_HOSTS": " ntfy.example , ntfy2.example",
		"HERMES_BRIDGE_PAIRING_TTL": "2m",
	}))
	if err != nil {
		t.Fatal(err)
	}
	if c.ControlSocket != "/data/gateway.sock" || c.PublicURL != "https://hermes.vpn.example" || c.PairingTTL != 2*time.Minute {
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
	} {
		if _, err := FromEnv(env(m)); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
}

func TestPairingURI(t *testing.T) {
	got := PairingURI("https://hermes.vpn.example", "ABCDE-FGHJK")
	u, err := url.Parse(got)
	if err != nil {
		t.Fatal(err)
	}
	q := u.Query()
	if u.Scheme != "hermesbridge" || u.Host != "pair" || q.Get("v") != "1" || q.Get("url") != "https://hermes.vpn.example" || q.Get("code") != "ABCDE-FGHJK" {
		t.Fatalf("%s", got)
	}
}
