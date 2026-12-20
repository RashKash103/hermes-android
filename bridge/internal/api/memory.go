package api

import (
	"context"
	"errors"
	"net/http"
	"strings"

	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/memwrites"
)

// MemoryWrites is memwrites.Store.
type MemoryWrites interface {
	List() ([]memwrites.Write, error)
	Get(id string) (memwrites.Write, error)
	Approve(ctx context.Context, id string) (string, error)
	Reject(ctx context.Context, id string) error
}

// memoryPending lists the memory writes Hermes staged for review.
func (s *Server) memoryPending(w http.ResponseWriter, _ *http.Request) {
	if s.Memory == nil {
		writeJSON(w, http.StatusOK, map[string]any{"writes": []memwrites.Write{}})
		return
	}
	writes, err := s.Memory.List()
	if err != nil {
		s.log().Error("list pending memory", "err", err)
		writeError(w, http.StatusServiceUnavailable, "unavailable", "couldn't read Hermes' pending writes")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"writes": writes})
}

// memoryApprove applies a staged write. Only the approval key may sign it: what Hermes
// remembers goes into every later conversation, so it is the user's call, like an approval.
func (s *Server) memoryApprove(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	if id.Key != auth.KeyApproval {
		writeError(w, http.StatusForbidden, "approval_key_required", "sign memory approvals with the approval key")
		return
	}
	s.memoryVerdict(w, r, "approve", func(ctx context.Context, wid string) (string, error) {
		return s.Memory.Approve(ctx, wid)
	})
}

// memoryReject drops a staged write. Any of the device's keys may sign it: dropping one
// changes nothing Hermes knows.
func (s *Server) memoryReject(w http.ResponseWriter, r *http.Request) {
	s.memoryVerdict(w, r, "reject", func(ctx context.Context, wid string) (string, error) {
		return "", s.Memory.Reject(ctx, wid)
	})
}

func (s *Server) memoryVerdict(w http.ResponseWriter, r *http.Request, verb string, do func(context.Context, string) (string, error)) {
	if s.Memory == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	if err := decodeStrict(r.Body, &struct{}{}); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	wid := r.PathValue("id")
	if !memwrites.ValidID(wid) {
		writeError(w, http.StatusNotFound, "not_found", "no such pending write")
		return
	}
	// The log keeps the write's own text, read here, not anything the phone sent.
	write, err := s.Memory.Get(wid)
	if errors.Is(err, memwrites.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "it was approved or rejected elsewhere")
		return
	}
	if err != nil {
		s.log().Error("read pending memory", "err", err)
		writeError(w, http.StatusServiceUnavailable, "unavailable", "couldn't read the pending write")
		return
	}
	report, err := do(r.Context(), wid)
	outcome := "done"
	var failed *memwrites.FailedError
	switch {
	case err == nil:
	case errors.Is(err, memwrites.ErrNotFound):
		outcome = "not_found"
	case errors.As(err, &failed) && failed.Stale:
		outcome = "stale"
	case errors.As(err, &failed):
		outcome = "failed"
	default:
		outcome = "error"
	}
	device, _ := auth.FromContext(r.Context())
	lines := []string{write.Target, outcome, write.Summary}
	for _, op := range write.Ops {
		lines = append(lines, op.Action+": "+op.Content+" | "+op.Entry)
	}
	if aerr := s.Store.Audit(r.Context(), device.Device.ID, wid, "memory."+verb, strings.Join(lines, "\n")); aerr != nil {
		s.log().Error("audit memory", "err", aerr)
	}
	s.log().Info("memory write", "device", device.Device.ID, "id", wid, "verdict", verb, "outcome", outcome)
	switch {
	case err == nil:
		writeJSON(w, http.StatusOK, map[string]any{"report": report})
	case errors.Is(err, memwrites.ErrNotFound):
		writeError(w, http.StatusNotFound, "not_found", "it was approved or rejected elsewhere")
	case failed != nil && failed.Stale:
		writeError(w, http.StatusConflict, "stale", failed.Output)
	case failed != nil:
		writeError(w, http.StatusConflict, "not_applied", failed.Output)
	default:
		s.log().Error("memory "+verb, "err", err)
		writeError(w, http.StatusServiceUnavailable, "gateway_unavailable", "couldn't reach Hermes")
	}
}
