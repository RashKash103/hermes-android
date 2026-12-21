// Package hermesplugin carries the hermes-android Hermes plugin (hermes-android/), which tells
// the bridge which prompts are open and which turns ended, by ID only. The bridge image installs
// it into Hermes' plugins directory with `hermes-android-bridge install-plugin <dir>`, so the
// plugin always matches the bridge that reads it.
package hermesplugin

import (
	"embed"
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

//go:embed hermes-android/plugin.yaml hermes-android/__init__.py hermes-android/admin.py hermes-android/catalog.py hermes-android/images.py hermes-android/inputs.py hermes-android/install.py hermes-android/keys.py hermes-android/matrixfix.py hermes-android/previews.py hermes-android/progress.py hermes-android/refresh.py hermes-android/reserved_env.txt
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
