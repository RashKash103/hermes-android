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
	if strings.Join(names, ",") != "__init__.py,admin.py,catalog.py,endpoints.py,hermes_keys.txt,images.py,inputs.py,install.py,keys.py,matrixfix.py,pet.py,phone.py,pictures.py,plugin.yaml,previews.py,progress.py,pull_requests.py,refresh.py,reserved_env.txt,temporary.py,turtle_pet.png,voice.py,voice_settings.json,voice_settings.py" {
		t.Fatalf("files: %v", names)
	}
	manifest, _ := os.ReadFile(filepath.Join(dir, "hermes-android", "plugin.yaml"))
	if !strings.Contains(string(manifest), "name: hermes-android") {
		t.Fatalf("manifest: %s", manifest)
	}
}

// Every module the plugin's source has (tests aside) is installed: one left off the embed list
// would be missing in Hermes, though the fake gateway and the Python tests never notice.
func TestInstallHasEveryModule(t *testing.T) {
	dir := t.TempDir()
	if err := hermesplugin.Install(dir); err != nil {
		t.Fatal(err)
	}
	source, err := filepath.Glob("hermes-android/*.py")
	if err != nil || len(source) == 0 {
		t.Fatalf("source: %v %v", source, err)
	}
	for _, f := range source {
		name := filepath.Base(f)
		if strings.HasPrefix(name, "test_") {
			continue
		}
		if _, err := os.Stat(filepath.Join(dir, "hermes-android", name)); err != nil {
			t.Errorf("%s isn't installed: add it to the go:embed line", name)
		}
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
