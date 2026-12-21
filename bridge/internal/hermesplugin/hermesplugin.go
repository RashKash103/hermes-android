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
)

// Name is the plugin's directory and manifest name, and what plugins.enabled lists.
const Name = "hermes-android"

//go:embed hermes-android/plugin.yaml hermes-android/__init__.py hermes-android/admin.py hermes-android/catalog.py hermes-android/images.py hermes-android/install.py hermes-android/progress.py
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
