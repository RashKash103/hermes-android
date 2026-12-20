package hermesadmin

import (
	"errors"
	"testing"
)

func TestResult(t *testing.T) {
	if err := result("m", []byte(`{"ok":true,"paused":true}`)); err != nil {
		t.Fatal(err)
	}
	if err := result("m", []byte(`{"error":"The soul changed since you opened it","stale":true}`)); !errors.Is(err, ErrStale) {
		t.Fatalf("stale: %v", err)
	}
	var refused *RefusedError
	if err := result("m", []byte(`{"error":"Only memory entries can be changed here"}`)); !errors.As(err, &refused) || refused.Reason != "Only memory entries can be changed here" {
		t.Fatalf("refused: %v", err)
	}
	// Anything else isn't taken as done.
	for _, raw := range []string{`{}`, `{"ok":false}`, `[]`, `"ok"`} {
		if err := result("m", []byte(raw)); err == nil || errors.Is(err, ErrStale) || errors.As(err, &refused) {
			t.Fatalf("%s: %v", raw, err)
		}
	}
}
