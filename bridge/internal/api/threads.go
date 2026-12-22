package api

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/threads"
)

// ThreadClient is threads.Client.
type ThreadClient interface {
	Summary(ctx context.Context, sessionID string) (*threads.Summary, error)
	Send(ctx context.Context, sessionID, text, submission string) error
	SendAndWait(ctx context.Context, sessionID, text, submission string, wait time.Duration) (*threads.Reply, error)
	Wait(ctx context.Context, sessionID string, wait time.Duration) (*threads.Reply, error)
	Interrupt(ctx context.Context, sessionID string) error
	Recent(ctx context.Context, limit int) ([]threads.Recent, error)
	Restore(ctx context.Context, sessionID, hash, filePath string) (json.RawMessage, error)
}

// threadsRecent is the newest threads for the home-screen widget: ?limit=1..10, default 5.
func (s *Server) threadsRecent(w http.ResponseWriter, r *http.Request) {
	if s.Threads == nil {
		writeError(w, http.StatusServiceUnavailable, "threads_unavailable", "")
		return
	}
	limit := 5
	if v := r.URL.Query().Get("limit"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil || n < 1 || n > threads.MaxRecent {
			writeError(w, http.StatusBadRequest, "invalid_request", "limit is 1 to 10")
			return
		}
		limit = n
	}
	rows, err := s.Threads.Recent(r.Context(), limit)
	if err != nil {
		s.threadError(w, "recent", err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"sessions": rows})
}

func (s *Server) threadID(w http.ResponseWriter, r *http.Request) (string, bool) {
	if s.Threads == nil {
		writeError(w, http.StatusServiceUnavailable, "threads_unavailable", "")
		return "", false
	}
	id := r.PathValue("id")
	if id == "" || len(id) > 256 {
		writeError(w, http.StatusBadRequest, "invalid_request", "bad session id")
		return "", false
	}
	return id, true
}

// threadSummary is what a notification shows when a run ends: the title and the start of the
// last reply. Text comes only from here, signed; never in a push.
func (s *Server) threadSummary(w http.ResponseWriter, r *http.Request) {
	id, ok := s.threadID(w, r)
	if !ok {
		return
	}
	sum, err := s.Threads.Summary(r.Context(), id)
	if err != nil {
		s.threadError(w, "summary", err)
		return
	}
	writeJSON(w, http.StatusOK, sum)
}

// threadSend is a reply typed into a notification. It goes through the check the app socket's
// prompt.submit does: no slash commands, nothing that would answer an open approval.
func (s *Server) threadSend(w http.ResponseWriter, r *http.Request) {
	id, ok := s.threadID(w, r)
	if !ok {
		return
	}
	var req struct {
		Text string `json:"text"`
		// SubmissionID makes a retry the same message (the app's outbox).
		SubmissionID string `json:"submission_id"`
		// WaitS, 1 to 50, waits that many seconds for the reply (Tasker's "Ask Hermes"): 200 with it.
		WaitS int `json:"wait_s"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	if req.WaitS < 0 || time.Duration(req.WaitS)*time.Second > threads.MaxWait {
		writeError(w, http.StatusBadRequest, "invalid_request", "wait_s is 0 to 50")
		return
	}
	reply, err := s.Threads.SendAndWait(r.Context(), id, req.Text, req.SubmissionID, time.Duration(req.WaitS)*time.Second)
	if err != nil {
		s.threadError(w, "send", err)
		return
	}
	dev, _ := auth.FromContext(r.Context())
	s.log().Info("message sent", "device", dev.Device.ID, "session", id)
	if reply != nil {
		writeJSON(w, http.StatusOK, reply)
		return
	}
	w.WriteHeader(http.StatusAccepted)
}

// threadReply waits for the thread's turn to end (?wait_s=1..50, default 50): the reply then, or
// status "working". With no turn running it's Hermes's last reply.
func (s *Server) threadReply(w http.ResponseWriter, r *http.Request) {
	id, ok := s.threadID(w, r)
	if !ok {
		return
	}
	wait := threads.MaxWait
	if v := r.URL.Query().Get("wait_s"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil || n < 1 || time.Duration(n)*time.Second > threads.MaxWait {
			writeError(w, http.StatusBadRequest, "invalid_request", "wait_s is 1 to 50")
			return
		}
		wait = time.Duration(n) * time.Second
	}
	reply, err := s.Threads.Wait(r.Context(), id, wait)
	if err != nil {
		s.threadError(w, "reply", err)
		return
	}
	writeJSON(w, http.StatusOK, reply)
}

// threadInterrupt is Stop on a run in progress.
func (s *Server) threadInterrupt(w http.ResponseWriter, r *http.Request) {
	id, ok := s.threadID(w, r)
	if !ok {
		return
	}
	if err := s.Threads.Interrupt(r.Context(), id); err != nil {
		s.threadError(w, "interrupt", err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// threadRestore brings a thread's workspace back to a checkpoint. It rewrites files and can
// rewind the thread, and an old checkpoint could hold an older config, so like an approval it
// needs the approval key (biometrics on the phone) and is logged; the socket offers only
// rollback.list and rollback.diff.
func (s *Server) threadRestore(w http.ResponseWriter, r *http.Request) {
	dev, _ := auth.FromContext(r.Context())
	if dev.Key != auth.KeyApproval {
		writeError(w, http.StatusForbidden, "approval_key_required", "sign a restore with the approval key")
		return
	}
	id, ok := s.threadID(w, r)
	if !ok {
		return
	}
	var req struct {
		Hash     string `json:"hash"`
		FilePath string `json:"file_path"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	result, err := s.Threads.Restore(r.Context(), id, req.Hash, req.FilePath)
	what := req.FilePath
	if what == "" {
		what = "whole workspace"
	}
	outcome := "restored"
	if err != nil {
		outcome = "refused: " + err.Error()
	}
	if aerr := s.Store.Audit(r.Context(), dev.Device.ID, id, "rollback.restore", req.Hash+"\n"+what+"\n"+outcome); aerr != nil {
		s.log().Error("audit restore", "err", aerr)
	}
	s.log().Info("checkpoint restore", "device", dev.Device.ID, "session", id, "hash", req.Hash, "file", req.FilePath, "ok", err == nil)
	if err != nil {
		s.threadError(w, "restore", err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"result": result})
}

func (s *Server) threadError(w http.ResponseWriter, what string, err error) {
	var refused *threads.RefusedError
	switch {
	case errors.Is(err, threads.ErrNotFound):
		writeError(w, http.StatusNotFound, "not_found", "no such thread")
	case errors.As(err, &refused) && refused.Code == "invalid_request":
		writeError(w, http.StatusBadRequest, refused.Code, refused.Message)
	case refused != nil:
		writeError(w, http.StatusConflict, refused.Code, refused.Message)
	default:
		s.log().Error(what, "err", err)
		writeError(w, http.StatusServiceUnavailable, "gateway_unavailable", "couldn't reach Hermes")
	}
}
