package gateway

import "os"

// tempDir returns a short directory so unix socket paths stay under the
// ~104-byte sun_path limit (t.TempDir paths can be longer).
func tempDir() (string, error) { return os.MkdirTemp("", "hg") }

func removeAll(dir string) { _ = os.RemoveAll(dir) }
