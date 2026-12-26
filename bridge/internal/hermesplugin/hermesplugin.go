// Package hermesplugin carries the hermes-android Hermes plugin (hermes-android/), which tells
// the bridge which prompts are open and which turns ended, by ID only. The bridge image installs
// it into Hermes' plugins directory with `hermes-android-bridge install-plugin <dir>`, so the
// plugin always matches the bridge that reads it.
package hermesplugin

import (
	"embed"
	"encoding/json"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
)

// Name is the plugin's directory and manifest name, and what plugins.enabled lists.
const Name = "hermes-android"

//go:embed hermes-android/plugin.yaml hermes-android/__init__.py hermes-android/admin.py hermes-android/catalog.py hermes-android/endpoints.py hermes-android/images.py hermes-android/inputs.py hermes-android/install.py hermes-android/keys.py hermes-android/matrixfix.py hermes-android/pet.py hermes-android/phone.py hermes-android/pictures.py hermes-android/previews.py hermes-android/progress.py hermes-android/pull_requests.py hermes-android/refresh.py hermes-android/temporary.py hermes-android/reserved_env.txt hermes-android/hermes_keys.txt hermes-android/voice.py hermes-android/voice_settings.py hermes-android/voice_settings.json hermes-android/turtle_pet.png
var files embed.FS

// Install writes the plugin to dir/hermes-android, replacing what was there. Only this UID can
// read it, which is enough: Hermes runs as the same one. Files are written beside it first
// (MkdirTemp makes the directory 0700) and swapped in, so Hermes never loads half a plugin.
func Install(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	staging, err := os.MkdirTemp(dir, "."+Name+"-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(staging)
	err = fs.WalkDir(files, Name, func(path string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return err
		}
		b, err := files.ReadFile(path)
		if err != nil {
			return err
		}
		return os.WriteFile(filepath.Join(staging, filepath.Base(path)), b, 0o600)
	})
	if err != nil {
		return err
	}
	target := filepath.Join(dir, Name)
	old := filepath.Join(dir, "."+Name+".old")
	_ = os.RemoveAll(old)
	if err := os.Rename(target, old); err != nil && !os.IsNotExist(err) {
		return fmt.Errorf("move old plugin aside: %w", err)
	}
	if err := os.Rename(staging, target); err != nil {
		return err
	}
	return os.RemoveAll(old)
}

// envName is what a plugin's key may be stored under: an upper-case variable name.
var envName = regexp.MustCompile(`^[A-Z][A-Z0-9_]{1,63}$`)

var reserved = sync.OnceValues(func() (map[string]bool, []string) {
	raw, err := files.ReadFile(Name + "/reserved_env.txt")
	if err != nil {
		panic(err) // embedded above
	}
	exact, prefixes := map[string]bool{}, []string{}
	for _, line := range strings.Split(string(raw), "\n") {
		line = strings.TrimSpace(line)
		switch {
		case line == "" || strings.HasPrefix(line, "#"):
		case strings.HasSuffix(line, "*"):
			prefixes = append(prefixes, strings.TrimSuffix(line, "*"))
		default:
			exact[line] = true
		}
	}
	return exact, prefixes
})

// PluginKeyName says whether a plugin's key may be stored under name, and if not, why: it must be
// a variable name that Hermes itself never reads (reserved_env.txt, generated from its source by
// scripts/reserved-env.py), so a key from the phone can't set a model provider's key, a chat
// platform's token, or a switch that changes how Hermes runs or answers approvals.
func PluginKeyName(name string) error {
	if !envName.MatchString(name) {
		return fmt.Errorf("%q isn't a variable name (A-Z, 0-9 and _)", name)
	}
	exact, prefixes := reserved()
	if exact[name] {
		return fmt.Errorf("%s is one Hermes reads itself; set it on Hermes' side", name)
	}
	for _, p := range prefixes {
		if strings.HasPrefix(name, p) {
			return fmt.Errorf("%s is one Hermes reads itself; set it on Hermes' side", name)
		}
	}
	return nil
}

// HermesKey is one of Hermes' own keys that the phone may set (hermes_keys.txt).
type HermesKey struct {
	Group string // voice, models or tools
	Name  string
}

var hermesKeys = sync.OnceValue(func() []HermesKey {
	raw, err := files.ReadFile(Name + "/hermes_keys.txt")
	if err != nil {
		panic(err) // embedded above
	}
	out := []HermesKey{}
	for _, line := range strings.Split(string(raw), "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		f := strings.Fields(line)
		if len(f) != 2 {
			panic("hermes_keys.txt: " + line)
		}
		out = append(out, HermesKey{f[0], f[1]})
	}
	return out
})

// HermesKeys lists Hermes' own keys that the phone may set, in the file's order.
func HermesKeys() []HermesKey { return append([]HermesKey(nil), hermesKeys()...) }

// HermesKeyName says whether a key from the phone may be stored under name as one of Hermes' own:
// only the fixed list the user chose (hermes_keys.txt), each a provider's API key.
func HermesKeyName(name string) error {
	for _, k := range hermesKeys() {
		if k.Name == name {
			return nil
		}
	}
	return fmt.Errorf("%s isn't one of the keys the phone may set", name)
}

// VoiceSetting is one of Hermes' voice settings the phone may change (voice_settings.json).
type VoiceSetting struct {
	Key     string   `json:"key"`
	Group   string   `json:"group"`
	Label   string   `json:"label"`
	Default string   `json:"default"`
	Choices []string `json:"choices"`
	Suggest []string `json:"suggest"`
	When    string   `json:"when"`
	// More is the provider's page listing every voice, for the app to link to.
	More     string `json:"more"`
	Language bool   `json:"language"`
}

var voiceSettings = sync.OnceValue(func() []VoiceSetting {
	raw, err := files.ReadFile(Name + "/voice_settings.json")
	if err != nil {
		panic(err) // embedded above
	}
	var f struct {
		Settings []VoiceSetting `json:"settings"`
	}
	if err := json.Unmarshal(raw, &f); err != nil {
		panic(err)
	}
	return f.Settings
})

// VoiceSettings lists the voice settings the phone may change, in the file's order.
func VoiceSettings() []VoiceSetting { return append([]VoiceSetting(nil), voiceSettings()...) }

var (
	voiceName = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9 ._:-]{0,79}$`)
	language  = regexp.MustCompile(`^[a-z]{2,3}(-[A-Za-z0-9]{2,8})?$`)
)

// VoiceSettingValue says whether the phone may set key to value: a setting on voice_settings.json,
// to one of its choices or a plain voice name (as voice_settings.py checks on Hermes' side).
func VoiceSettingValue(key, value string) error {
	for _, s := range voiceSettings() {
		if s.Key != key {
			continue
		}
		switch {
		case len(s.Choices) > 0:
			for _, c := range s.Choices {
				if c == value {
					return nil
				}
			}
			return fmt.Errorf("%s must be one of %s", key, strings.Join(s.Choices, ", "))
		case s.Language:
			if !language.MatchString(value) {
				return fmt.Errorf("%s must be a language code, like en or pt-BR", key)
			}
		case !voiceName.MatchString(value):
			return fmt.Errorf("%s must be a voice's name: letters, digits, spaces, '.', '_', ':' or '-'", key)
		}
		return nil
	}
	return fmt.Errorf("%q isn't one of the voice settings the phone may change", key)
}

// EndpointPrefix is the providers: key prefix of a model endpoint the phone adds (endpoints.py),
// so one can never take over one of Hermes' own providers.
const EndpointPrefix = "app-"

var (
	endpointName = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{0,31}$`)
	endpointKey  = regexp.MustCompile(`^CUSTOM_ENDPOINT_[A-Z0-9][A-Z0-9_]{0,31}_API_KEY$`)
)

// EndpointName says whether name can name a model endpoint the phone adds: 1-32 lower-case
// letters, digits or '-'.
func EndpointName(name string) error {
	if !endpointName.MatchString(name) {
		return fmt.Errorf("an endpoint's name is 1-32 lower-case letters, digits or '-'")
	}
	return nil
}

// EndpointKeyEnv is the variable a model endpoint's key is kept under: CUSTOM_ENDPOINT_<NAME>_API_KEY,
// read only through that endpoint's key_env (endpoints.py).
func EndpointKeyEnv(name string) string {
	return "CUSTOM_ENDPOINT_" + strings.ToUpper(strings.ReplaceAll(name, "-", "_")) + "_API_KEY"
}

// EndpointKeyName says whether a key may be stored under name as a model endpoint's key.
func EndpointKeyName(name string) error {
	if !endpointKey.MatchString(name) {
		return fmt.Errorf("%s isn't a model endpoint's key", name)
	}
	return nil
}
