package memwrites_test

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/fakegateway"
	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/memwrites"
)

func stage(t *testing.T, home, id, content string) {
	t.Helper()
	dir := filepath.Join(home, "pending", "memory")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	body := `{"id":"` + id + `","summary":"add to user profile: ` + content + `","origin":"foreground","created_at":1,
		"payload":{"action":"add","target":"user","content":"` + content + `"}}`
	if err := os.WriteFile(filepath.Join(dir, id+".json"), []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
}

// The verdicts go through the plugin, with no session: Hermes v1.0.7 refuses a sessionless
// /memory through command.dispatch as not_found, which the fake does too.
func TestVerdictsReachHermesWithoutASession(t *testing.T) {
	home := t.TempDir()
	fake, err := fakegateway.Start(fakegateway.Options{Dir: home, DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = fake.Close() })
	s := &memwrites.Store{Home: home, Dialer: &gateway.Dialer{Control: &gateway.Control{SocketPath: fake.SocketPath()}}}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	stage(t, home, "a1b2c3d4", "Allergic to cats")
	stage(t, home, "b2c3d4e5", "Likes jazz")
	report, err := s.Approve(ctx, "a1b2c3d4")
	if err != nil || !strings.HasPrefix(report, "Approved 1 ") {
		t.Fatalf("approve: %q %v", report, err)
	}
	if err := s.Reject(ctx, "b2c3d4e5"); err != nil {
		t.Fatalf("reject: %v", err)
	}
	if left, _ := s.List(); len(left) != 0 {
		t.Errorf("still pending: %v", left)
	}
	if _, err := s.Approve(ctx, "a1b2c3d4"); !errors.Is(err, memwrites.ErrNotFound) {
		t.Errorf("approving it again: %v", err)
	}
}
