package push

import (
	"context"
	"fmt"
	"log/slog"
	"sync"
	"time"
)

// Status tells phones when Hermes can't be reached through this bridge and when it can again
// (KindStatus), so the app says "Hermes is restarting" rather than showing a connection error. It
// says only what changed: down once, then up once.
type Status struct {
	Push interface {
		Notify(ctx context.Context, p Payload) error
	}
	Log *slog.Logger
	// Now is the clock, for tests.
	Now func() time.Time

	mu   sync.Mutex
	last string
}

// Say sends state (StateDown or StateUp) if it isn't what was last said.
func (s *Status) Say(ctx context.Context, state string) {
	s.mu.Lock()
	if state == s.last {
		s.mu.Unlock()
		return
	}
	s.last = state
	s.mu.Unlock()
	now := time.Now
	if s.Now != nil {
		now = s.Now
	}
	p := Payload{V: Version, Kind: KindStatus, ID: fmt.Sprintf("status-%d-%s", now().Unix(), state), State: state}
	if err := s.Push.Notify(ctx, p); err != nil && s.Log != nil {
		s.Log.Warn("status push", "state", state, "err", err)
	}
	if s.Log != nil {
		s.Log.Info("told phones", "hermes", state)
	}
}

// Watch asks probe every interval until ctx ends: after misses failures in a row it says down,
// and on the next success up. A single slow answer isn't an outage.
func (s *Status) Watch(ctx context.Context, probe func(context.Context) error, interval time.Duration, misses int) {
	failed := 0
	t := time.NewTicker(interval)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
		pctx, cancel := context.WithTimeout(ctx, interval)
		err := probe(pctx)
		cancel()
		if ctx.Err() != nil {
			return
		}
		if err == nil {
			failed = 0
			s.Say(ctx, StateUp)
			continue
		}
		failed++
		if failed == misses {
			s.Say(ctx, StateDown)
		}
	}
}
