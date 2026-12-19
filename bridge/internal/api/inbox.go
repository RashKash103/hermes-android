package api

import (
	"context"
	"errors"
	"net/http"

	"github.com/RashKash103/hermes-android/bridge/internal/inbox"
)

// Inbox is inbox.Watcher: the prompts open across every thread.
type Inbox interface {
	Open() []inbox.Prompt
	Get(id string) (inbox.Prompt, bool)
	State() inbox.State
}

// PromptDescriber is inbox.Describer.
type PromptDescriber interface {
	Describe(ctx context.Context, p inbox.Prompt) (*inbox.Detail, error)
}

// inboxList lists the open prompts, oldest first. watching is false while the bridge can't follow
// Hermes (no plugin, or reconnecting), so the app can say the list may be incomplete.
func (s *Server) inboxList(w http.ResponseWriter, r *http.Request) {
	if s.Inbox == nil {
		writeJSON(w, http.StatusOK, map[string]any{"requests": []inbox.Prompt{}, "state": inbox.NoPlugin})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"requests": s.Inbox.Open(), "state": s.Inbox.State()})
}

// request returns one open prompt with Hermes' payload for it, for a notification or the inbox.
func (s *Server) request(w http.ResponseWriter, r *http.Request) {
	if s.Inbox == nil || s.Describer == nil {
		writeError(w, http.StatusNotFound, "not_found", "no such request")
		return
	}
	p, ok := s.Inbox.Get(r.PathValue("id"))
	if !ok {
		writeError(w, http.StatusNotFound, "not_found", "no such request")
		return
	}
	d, err := s.Describer.Describe(r.Context(), p)
	switch {
	case errors.Is(err, inbox.ErrGone):
		writeError(w, http.StatusNotFound, "not_found", "no longer open")
	case err != nil:
		s.log().Warn("describe request", "err", err)
		writeError(w, http.StatusServiceUnavailable, "gateway_unavailable", "")
	default:
		writeJSON(w, http.StatusOK, d)
	}
}
