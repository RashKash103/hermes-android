package hermesplugin_test

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/RashKash103/hermes-android/bridge/internal/hermesplugin"
)

func TestInstallReplacesThePlugin(t *testing.T) {
	dir := t.TempDir()
	stale := filepath.Join(dir, "hermes-android", "stale.py")
	if err := os.MkdirAll(filepath.Dir(stale), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(stale, []byte("x"), 0o644); err != nil {
		t.Fatal(err)
	}
	for range 2 {
		if err := hermesplugin.Install(dir); err != nil {
			t.Fatal(err)
		}
	}
	entries, _ := os.ReadDir(dir)
	if len(entries) != 1 || entries[0].Name() != "hermes-android" {
		t.Fatalf("plugins dir: %v", entries)
	}
	got, _ := os.ReadDir(filepath.Join(dir, "hermes-android"))
	var names []string
	for _, e := range got {
		names = append(names, e.Name())
	}
	if strings.Join(names, ",") != "__init__.py,admin.py,catalog.py,images.py,install.py,keys.py,plugin.yaml,previews.py,progress.py,refresh.py,reserved_env.txt" {
		t.Fatalf("files: %v", names)
	}
	manifest, _ := os.ReadFile(filepath.Join(dir, "hermes-android", "plugin.yaml"))
	if !strings.Contains(string(manifest), "name: hermes-android") {
		t.Fatalf("manifest: %s", manifest)
	}
}

func TestPluginKeyNames(t *testing.T) {
	for _, ok := range []string{"SPOTIFY_CLIENT_ID", "WEATHER_KEY", "A1"} {
		if err := hermesplugin.PluginKeyName(ok); err != nil {
			t.Errorf("%s: %v", ok, err)
		}
	}
	// Hermes' own: a model key, a platform token, its switches (a prefix), the process's.
	for _, bad := range []string{"OPENAI_API_KEY", "TELEGRAM_BOT_TOKEN", "GITHUB_TOKEN", "HERMES_YOLO_MODE",
		"HERMES_ANYTHING_NEW", "MCP_X_API_KEY", "PATH", "LD_PRELOAD", "PYTHONPATH", "lower", "1ABC", "A", "A-B", ""} {
		if hermesplugin.PluginKeyName(bad) == nil {
			t.Errorf("%q was allowed", bad)
		}
	}
}
