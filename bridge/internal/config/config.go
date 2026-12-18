// Package config reads the bridge's configuration from the environment.
package config

import (
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"
)

// Config is the bridge configuration.
type Config struct {
	// Listen is the HTTP listen address. HERMES_BRIDGE_LISTEN, default ":8080".
	Listen string
	// DBPath is the SQLite file. HERMES_BRIDGE_DB, default /var/lib/hermes-bridge/bridge.db.
	DBPath string
	// HermesHome is the Hermes data directory shared with the gateway. HERMES_HOME, default /opt/data.
	HermesHome string
	// ControlSocket overrides $HERMES_HOME/gateway.sock. HERMES_CONTROL_SOCKET.
	ControlSocket string
	// PublicURL is the URL the app uses to reach the bridge, put in pairing codes.
	// HERMES_BRIDGE_PUBLIC_URL, required for `pair`.
	PublicURL string
	// PairingTTL is how long a pairing code is valid. HERMES_BRIDGE_PAIRING_TTL, default 5m.
	PairingTTL time.Duration
	// FCMServiceAccountFile enables FCM. FCM_SERVICE_ACCOUNT_FILE.
	FCMServiceAccountFile string
	// UnifiedPushHosts enables UnifiedPush and restricts endpoints to these hosts.
	// UNIFIEDPUSH_ALLOWED_HOSTS, comma separated. "*" allows any host.
	UnifiedPushHosts []string
	// LogFormat is "json" or "text". HERMES_BRIDGE_LOG_FORMAT, default json.
	LogFormat string
	// MainKey pins the Hermes session key of the Main thread, for setups with more than one
	// Matrix DM. HERMES_BRIDGE_MAIN_KEY, default: the only Matrix DM.
	MainKey string
}

// FromEnv reads the configuration. getenv is usually os.Getenv.
func FromEnv(getenv func(string) string) (*Config, error) {
	get := func(key, def string) string {
		if v := strings.TrimSpace(getenv(key)); v != "" {
			return v
		}
		return def
	}
	c := &Config{
		Listen:                get("HERMES_BRIDGE_LISTEN", ":8080"),
		DBPath:                get("HERMES_BRIDGE_DB", "/var/lib/hermes-bridge/bridge.db"),
		HermesHome:            get("HERMES_HOME", "/opt/data"),
		ControlSocket:         get("HERMES_CONTROL_SOCKET", ""),
		PublicURL:             strings.TrimRight(get("HERMES_BRIDGE_PUBLIC_URL", ""), "/"),
		FCMServiceAccountFile: get("FCM_SERVICE_ACCOUNT_FILE", ""),
		LogFormat:             get("HERMES_BRIDGE_LOG_FORMAT", "json"),
		MainKey:               get("HERMES_BRIDGE_MAIN_KEY", ""),
	}
	if c.ControlSocket == "" {
		c.ControlSocket = filepath.Join(c.HermesHome, "gateway.sock")
	}
	ttl, err := time.ParseDuration(get("HERMES_BRIDGE_PAIRING_TTL", "5m"))
	if err != nil || ttl <= 0 || ttl > time.Hour {
		return nil, fmt.Errorf("HERMES_BRIDGE_PAIRING_TTL must be a duration up to 1h")
	}
	c.PairingTTL = ttl
	for h := range strings.SplitSeq(get("UNIFIEDPUSH_ALLOWED_HOSTS", ""), ",") {
		if h = strings.TrimSpace(h); h != "" {
			c.UnifiedPushHosts = append(c.UnifiedPushHosts, h)
		}
	}
	if c.PublicURL != "" {
		u, err := url.Parse(c.PublicURL)
		if err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.Host == "" {
			return nil, errors.New("HERMES_BRIDGE_PUBLIC_URL must be an absolute http(s) URL")
		}
	}
	if c.LogFormat != "json" && c.LogFormat != "text" {
		return nil, errors.New("HERMES_BRIDGE_LOG_FORMAT must be json or text")
	}
	return c, nil
}

// UnifiedPushEnabled reports whether any UnifiedPush host is configured.
func (c *Config) UnifiedPushEnabled() bool { return len(c.UnifiedPushHosts) > 0 }

// UnifiedPushAllowList returns the host allow list; nil means any host.
func (c *Config) UnifiedPushAllowList() []string {
	if slices.Contains(c.UnifiedPushHosts, "*") {
		return nil
	}
	return c.UnifiedPushHosts
}

// PairingURI builds the payload of the pairing QR code.
func PairingURI(publicURL, code string) string {
	q := url.Values{}
	q.Set("v", "1")
	q.Set("url", publicURL)
	q.Set("code", code)
	return "hermesbridge://pair?" + q.Encode()
}

// UseEnv is a convenience for os.Getenv.
func UseEnv() (*Config, error) { return FromEnv(os.Getenv) }
