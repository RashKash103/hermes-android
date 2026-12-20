// Package config reads the bridge's configuration from the environment.
package config

import (
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/userauth"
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
	// UNIFIEDPUSH_ALLOWED_HOSTS, comma separated. "*" allows any host, cluster-internal ones
	// included: only for development.
	UnifiedPushHosts []string
	// UnifiedPushHTTP accepts plain http endpoints, for a local test distributor.
	// UNIFIEDPUSH_ALLOW_HTTP=1; off by default, so only https.
	UnifiedPushHTTP bool
	// LogFormat is "json" or "text". HERMES_BRIDGE_LOG_FORMAT, default json.
	LogFormat string
	// Auth is the sign-in the app must present besides its device signature: none, oidc, token
	// or basic. HERMES_BRIDGE_AUTH, default none (the bridge is reachable only over a VPN).
	Auth string
	// OIDC: HERMES_BRIDGE_OIDC_ISSUER, HERMES_BRIDGE_OIDC_CLIENT_ID (a public client),
	// HERMES_BRIDGE_OIDC_SCOPES (default "openid profile offline_access"),
	// HERMES_BRIDGE_OIDC_BEARER (id_token, the default, or access_token).
	OIDCIssuer, OIDCClientID, OIDCBearer string
	OIDCScopes                           []string
	// OIDCSubjects, if set, are the only users (the token's sub) who may sign in.
	// HERMES_BRIDGE_OIDC_SUBJECTS, comma or space separated.
	OIDCSubjects []string
	// TokenFile holds the shared token for auth=token. HERMES_BRIDGE_TOKEN_FILE.
	TokenFile string
	// HtpasswdFile holds one "user:bcrypt-hash" line for auth=basic. HERMES_BRIDGE_HTPASSWD_FILE.
	HtpasswdFile string
	// MainKey pins the Hermes session key of the Main thread, for setups with more than one
	// Matrix DM. HERMES_BRIDGE_MAIN_KEY, default: the only Matrix DM.
	MainKey string
	// InstallerPlugin, if set, is the Hermes plugin whose plugin.<id>.install carries out the app's
	// installs (contract/installer.md), for a Hermes whose config is deployed from elsewhere.
	// HERMES_BRIDGE_INSTALLER: "hermes" (the default: Hermes makes each change itself) or
	// "plugin:<id>". Chosen here only: a plugin can't make itself the installer.
	InstallerPlugin string
	// KeyRecipient is the post-quantum age public key (age1pq1...) an installer plugin's keys are encrypted to.
	// HERMES_BRIDGE_KEY_RECIPIENT; without it, installs through a plugin can't carry a key. The
	// private key belongs where Hermes starts (decrypt-keys), never with the bridge.
	KeyRecipient string
}

// installerPlugin is a Hermes plugin id, as HERMES_BRIDGE_INSTALLER names one.
var installerPlugin = regexp.MustCompile(`^[a-z0-9][a-z0-9_-]{0,63}$`)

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
		Auth:                  get("HERMES_BRIDGE_AUTH", ""),
		OIDCIssuer:            get("HERMES_BRIDGE_OIDC_ISSUER", ""),
		OIDCClientID:          get("HERMES_BRIDGE_OIDC_CLIENT_ID", ""),
		OIDCBearer:            get("HERMES_BRIDGE_OIDC_BEARER", ""),
		OIDCScopes:            strings.Fields(strings.ReplaceAll(get("HERMES_BRIDGE_OIDC_SCOPES", ""), ",", " ")),
		OIDCSubjects:          strings.Fields(strings.ReplaceAll(get("HERMES_BRIDGE_OIDC_SUBJECTS", ""), ",", " ")),
		TokenFile:             get("HERMES_BRIDGE_TOKEN_FILE", ""),
		HtpasswdFile:          get("HERMES_BRIDGE_HTPASSWD_FILE", ""),
	}
	if c.ControlSocket == "" {
		c.ControlSocket = filepath.Join(c.HermesHome, "gateway.sock")
	}
	ttl, err := time.ParseDuration(get("HERMES_BRIDGE_PAIRING_TTL", "5m"))
	if err != nil || ttl <= 0 || ttl > time.Hour {
		return nil, fmt.Errorf("HERMES_BRIDGE_PAIRING_TTL must be a duration up to 1h")
	}
	c.PairingTTL = ttl
	c.UnifiedPushHTTP = get("UNIFIEDPUSH_ALLOW_HTTP", "") == "1"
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
	switch c.Auth {
	case "", userauth.TypeNone: // "" only for the CLI's other commands: serve requires a value
	case userauth.TypeOIDC:
		if c.OIDCIssuer == "" || c.OIDCClientID == "" {
			return nil, errors.New("HERMES_BRIDGE_AUTH=oidc needs HERMES_BRIDGE_OIDC_ISSUER and HERMES_BRIDGE_OIDC_CLIENT_ID")
		}
	case userauth.TypeToken:
		if c.TokenFile == "" {
			return nil, errors.New("HERMES_BRIDGE_AUTH=token needs HERMES_BRIDGE_TOKEN_FILE")
		}
	case userauth.TypeBasic:
		if c.HtpasswdFile == "" {
			return nil, errors.New("HERMES_BRIDGE_AUTH=basic needs HERMES_BRIDGE_HTPASSWD_FILE")
		}
	default:
		return nil, errors.New("HERMES_BRIDGE_AUTH must be none, oidc, token or basic")
	}
	switch inst := get("HERMES_BRIDGE_INSTALLER", "hermes"); {
	case inst == "hermes":
	case strings.HasPrefix(inst, "plugin:") && installerPlugin.MatchString(strings.TrimPrefix(inst, "plugin:")):
		c.InstallerPlugin = strings.TrimPrefix(inst, "plugin:")
	default:
		return nil, errors.New("HERMES_BRIDGE_INSTALLER must be hermes or plugin:<id> (lowercase letters, digits, '-', '_')")
	}
	c.KeyRecipient = get("HERMES_BRIDGE_KEY_RECIPIENT", "")
	if c.KeyRecipient != "" && !strings.HasPrefix(c.KeyRecipient, "age1pq1") {
		return nil, errors.New("HERMES_BRIDGE_KEY_RECIPIENT must be a post-quantum age public key (age1pq1..., from age-keygen -pq)")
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

// UserAuth builds the sign-in checker. It reads the secret files, so call it at startup.
func (c *Config) UserAuth(client *http.Client) (userauth.Checker, error) {
	switch c.Auth {
	case userauth.TypeOIDC:
		o, err := userauth.NewOIDC(c.OIDCIssuer, c.OIDCClientID, c.OIDCScopes, c.OIDCBearer, client)
		if err == nil && len(c.OIDCSubjects) > 0 {
			o.Subjects = map[string]bool{}
			for _, s := range c.OIDCSubjects {
				o.Subjects[s] = true
			}
		}
		return o, err
	case userauth.TypeToken:
		b, err := os.ReadFile(c.TokenFile)
		if err != nil {
			return nil, err
		}
		return userauth.NewToken(string(b))
	case userauth.TypeBasic:
		b, err := os.ReadFile(c.HtpasswdFile)
		if err != nil {
			return nil, err
		}
		return userauth.NewBasic(string(b))
	default:
		return userauth.None{}, nil
	}
}

// AuthMethod is the public description of the sign-in, for the pairing code and GET /v1/auth.
func (c *Config) AuthMethod() (userauth.Method, error) {
	if c.Auth == userauth.TypeOIDC {
		o, err := userauth.NewOIDC(c.OIDCIssuer, c.OIDCClientID, c.OIDCScopes, c.OIDCBearer, nil)
		if err != nil {
			return userauth.Method{}, err
		}
		return o.Method(), nil
	}
	return userauth.Method{Type: c.Auth}, nil
}

// PairingURI builds the payload of the pairing QR code. It carries the sign-in method, so the
// app can sign in before its first request, which an edge proxy doing forward auth would block.
func PairingURI(publicURL, code string, m userauth.Method) string {
	q := url.Values{}
	q.Set("v", "1")
	q.Set("url", publicURL)
	q.Set("code", code)
	if m.Type != "" && m.Type != userauth.TypeNone {
		q.Set("auth", m.Type)
	}
	if m.Type == userauth.TypeOIDC {
		q.Set("issuer", m.Issuer)
		q.Set("client_id", m.ClientID)
		q.Set("scopes", strings.Join(m.Scopes, " "))
		q.Set("bearer", m.Bearer)
	}
	return "hermesbridge://pair?" + q.Encode()
}

// UseEnv is a convenience for os.Getenv.
func UseEnv() (*Config, error) { return FromEnv(os.Getenv) }
