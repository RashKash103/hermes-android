// Package keys encrypts the API keys the app sends for an MCP server, so an installer can store
// them where others can read them (a config repository) as ciphertext only, and decrypts them again
// where Hermes runs. Encryption is age (filippo.io/age) to a public key set in the bridge's config;
// the private key lives only where decrypt-keys runs, never in the bridge.
package keys

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"

	"filippo.io/age"
	"filippo.io/age/armor"
)

// MaxValue is the longest key the bridge accepts.
const MaxValue = 4096

// namePattern is an environment variable name a key may be stored under.
var namePattern = regexp.MustCompile(`^[A-Z][A-Z0-9_]{0,127}$`)

// EnvName is the variable a server's key is stored under: MCP_<NAME>_API_KEY, the name Hermes'
// own mcp.servers.set_api_key uses, with the server's name in capitals and '-' and '.' as '_'.
func EnvName(server string) string {
	return "MCP_" + strings.Map(func(r rune) rune {
		switch {
		case r >= 'a' && r <= 'z':
			return r - 'a' + 'A'
		case r == '-' || r == '.':
			return '_'
		}
		return r
	}, server) + "_API_KEY"
}

// Fingerprint is a short, safe-to-show token of a key: the first 32 bits of its SHA-256, as two
// groups of four hex digits. The app shows it before sending a key, and a pull request can show it
// too, so the two can be matched without the key appearing anywhere. (contract/installer.md has
// the same steps for the app.)
func Fingerprint(value string) string {
	sum := sha256.Sum256([]byte(value))
	h := hex.EncodeToString(sum[:4])
	return h[:4] + "-" + h[4:]
}

// ValidName reports whether name can be an environment variable a key is stored under.
func ValidName(name string) bool { return namePattern.MatchString(name) }

// ParseRecipient reads one post-quantum age public key (age1pq1...), as `age-keygen -pq` makes.
func ParseRecipient(s string) (age.Recipient, error) {
	rs, err := age.ParsePostQuantumRecipients(strings.NewReader(strings.TrimSpace(s)))
	if err != nil {
		return nil, fmt.Errorf("not a post-quantum age public key: %w", err)
	}
	if len(rs) != 1 {
		return nil, errors.New("give exactly one age public key")
	}
	return rs[0], nil
}

// Encrypt returns value encrypted to r, ASCII-armored.
func Encrypt(r age.Recipient, value string) (string, error) {
	if value == "" || len(value) > MaxValue {
		return "", fmt.Errorf("a key must be 1-%d bytes", MaxValue)
	}
	var buf bytes.Buffer
	a := armor.NewWriter(&buf)
	w, err := age.Encrypt(a, r)
	if err != nil {
		return "", err
	}
	if _, err := io.WriteString(w, value); err != nil {
		return "", err
	}
	if err := w.Close(); err != nil {
		return "", err
	}
	if err := a.Close(); err != nil {
		return "", err
	}
	return buf.String(), nil
}

// Decrypt reads one armored ciphertext with the identities.
func Decrypt(ids []age.Identity, armored []byte) (string, error) {
	r, err := age.Decrypt(armor.NewReader(bytes.NewReader(armored)), ids...)
	if err != nil {
		return "", err
	}
	b, err := io.ReadAll(io.LimitReader(r, MaxValue+1))
	if err != nil {
		return "", err
	}
	if len(b) == 0 || len(b) > MaxValue {
		return "", errors.New("decrypted key is empty or too long")
	}
	return string(b), nil
}

// DecryptDir decrypts every <prefix...>NAME.age file in dir (a mounted ConfigMap: a key may carry a
// path before NAME, up to its last ".."), and writes one `export NAME='value'` line per key to out,
// for a shell to source before starting Hermes. Only names that start with one of prefixes are
// taken, so a stored key can never replace an unrelated variable (PATH, a model key). A file that
// can't be decrypted is reported and skipped: one bad key mustn't keep Hermes from starting.
//
// With pluginKey, a plugin's keys are taken too: secrets/plugins/<plugin>/<NAME>.age (in the
// ConfigMap, secrets..plugins..<plugin>..<NAME>.age), whatever its prefix, when pluginKey(NAME)
// allows it (hermesplugin.PluginKeyName: never a variable Hermes reads itself).
//
// With hermesKey, Hermes' own keys are taken too: secrets/hermes/<NAME>.age (secrets..hermes..<NAME>.age),
// when hermesKey(NAME) allows it (hermesplugin.HermesKeyName: the fixed list of provider keys the
// phone may set).
//
// With endpointKey, the keys of the model endpoints the phone adds are taken too:
// secrets/endpoints/<NAME>.age (secrets..endpoints..<NAME>.age), when endpointKey(NAME) allows it
// (hermesplugin.EndpointKeyName: CUSTOM_ENDPOINT_<NAME>_API_KEY only).
func DecryptDir(identityFile, dir string, prefixes []string, pluginKey, hermesKey, endpointKey func(string) error, out io.Writer, errs io.Writer) (int, error) {
	f, err := os.Open(identityFile) //nolint:gosec // the operator names this file on the command line
	if err != nil {
		return 0, err
	}
	ids, err := age.ParseIdentities(f)
	_ = f.Close()
	if err != nil {
		return 0, fmt.Errorf("identity: %w", err)
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		return 0, err
	}
	names := []string{}
	for _, e := range entries {
		if !e.Type().IsRegular() && e.Type()&os.ModeSymlink == 0 { // ConfigMap files are symlinks
			continue
		}
		names = append(names, e.Name())
	}
	sort.Strings(names)
	n := 0
	seen := map[string]bool{}
	for _, file := range names {
		if !strings.HasSuffix(file, ".age") {
			continue
		}
		segs := strings.Split(strings.TrimSuffix(file, ".age"), "..")
		name := segs[len(segs)-1]
		allowed := hasPrefix(name, prefixes)
		if len(segs) == 4 && segs[0] == "secrets" && segs[1] == "plugins" {
			allowed = pluginKey != nil && pluginKey(name) == nil
		}
		if len(segs) == 3 && segs[0] == "secrets" && segs[1] == "hermes" {
			allowed = hermesKey != nil && hermesKey(name) == nil
		}
		if len(segs) == 3 && segs[0] == "secrets" && segs[1] == "endpoints" {
			allowed = endpointKey != nil && endpointKey(name) == nil
		}
		if !ValidName(name) || !allowed || seen[name] {
			fmt.Fprintf(errs, "skipping %s: not an allowed key name\n", file)
			continue
		}
		raw, err := os.ReadFile(filepath.Join(dir, file)) //nolint:gosec // a file in the directory the operator named
		if err != nil {
			fmt.Fprintf(errs, "skipping %s: %v\n", file, err)
			continue
		}
		value, err := Decrypt(ids, raw)
		if err != nil {
			fmt.Fprintf(errs, "skipping %s: %v\n", file, err)
			continue
		}
		seen[name] = true
		if _, err := fmt.Fprintf(out, "export %s=%s\n", name, shellQuote(value)); err != nil {
			return n, err
		}
		n++
	}
	return n, nil
}

func hasPrefix(name string, prefixes []string) bool {
	for _, p := range prefixes {
		if p != "" && strings.HasPrefix(name, p) {
			return true
		}
	}
	return false
}

// shellQuote single-quotes s for sh.
func shellQuote(s string) string { return "'" + strings.ReplaceAll(s, "'", `'\''`) + "'" }
