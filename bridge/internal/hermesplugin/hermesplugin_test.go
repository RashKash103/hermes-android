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
	if strings.Join(names, ",") != "__init__.py,admin.py,catalog.py,images.py,install.py,plugin.yaml,progress.py" {
		t.Fatalf("files: %v", names)
	}
	manifest, _ := os.ReadFile(filepath.Join(dir, "hermes-android", "plugin.yaml"))
	if !strings.Contains(string(manifest), "name: hermes-android") {
		t.Fatalf("manifest: %s", manifest)
	}
}
