package push

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

type said struct {
	mu   sync.Mutex
	sent []Payload
}

func (s *said) Notify(_ context.Context, p Payload) error {
	if err := p.Validate(); err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.sent = append(s.sent, p)
	return nil
}

func (s *said) states() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := []string{}
	for _, p := range s.sent {
		out = append(out, p.State)
	}
	return out
}

func TestStatusSaysOnlyWhatChanged(t *testing.T) {
	out := &said{}
	st := &Status{Push: out}
	ctx := context.Background()
	st.Say(ctx, StateUp)
	st.Say(ctx, StateUp)
	st.Say(ctx, StateDown)
	st.Say(ctx, StateDown)
	st.Say(ctx, StateUp)
	if got := out.states(); len(got) != 3 || got[0] != "up" || got[1] != "down" || got[2] != "up" {
		t.Fatalf("said %v", got)
	}
	if out.sent[0].ID == out.sent[2].ID && out.sent[0].State == out.sent[2].State {
		t.Logf("same second; ids may repeat, which the app dedupes by id: fine")
	}
}

func TestStatusWatchWaitsForMissesInARow(t *testing.T) {
	out := &said{}
	st := &Status{Push: out}
	// up, one miss (no change), up, three misses (down after the second), up again.
	answers := []error{nil, errors.New("x"), nil, errors.New("x"), errors.New("x"), errors.New("x"), nil}
	var i atomic.Int32
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		st.Watch(ctx, func(context.Context) error {
			n := int(i.Add(1)) - 1
			if n >= len(answers) {
				cancel()
				return nil
			}
			return answers[n]
		}, time.Millisecond, 2)
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("Watch didn't end with its context")
	}
	if got := out.states(); len(got) != 3 || got[0] != "up" || got[1] != "down" || got[2] != "up" {
		t.Fatalf("said %v", got)
	}
}
