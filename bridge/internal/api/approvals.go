package api

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"unicode/utf8"

	"github.com/RashKash103/hermes-android/bridge/internal/approvals"
	"github.com/RashKash103/hermes-android/bridge/internal/auth"
)

// ApprovalResponder is approvals.Responder.
type ApprovalResponder interface {
	Respond(ctx context.Context, a approvals.Answer) error
	Clarify(ctx context.Context, c approvals.Clarification) error
}

// maxClarifyAnswer bounds an answer to a question.
const maxClarifyAnswer = 4 << 10

// maxApprovalCommand bounds the command text kept in the audit log.
const maxApprovalCommand = 8 << 10

// respond answers an approval. Only the approval key may sign it: it needs biometrics for
// each use, so the answer is the user's own. The command the phone showed comes with
// the answer and goes into the audit log, under the same signature.
func (s *Server) respond(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	if id.Key != auth.KeyApproval {
		writeError(w, http.StatusForbidden, "approval_key_required", "sign approval answers with the approval key")
		return
	}
	if s.Approvals == nil {
		writeError(w, http.StatusServiceUnavailable, "approvals_unavailable", "")
		return
	}
	var req struct {
		SessionID  string `json:"session_id"`
		Generation *int64 `json:"execution_generation"`
		Choice     string `json:"choice"`
		Command    string `json:"command"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	promptID := r.PathValue("id")
	switch {
	case req.SessionID == "" || len(req.SessionID) > 256 || promptID == "" || len(promptID) > 256:
		writeError(w, http.StatusBadRequest, "invalid_request", "session_id and the prompt id are required")
		return
	case req.Generation == nil:
		writeError(w, http.StatusBadRequest, "invalid_request", "execution_generation is required")
		return
	case !approvals.Choices[req.Choice]:
		writeError(w, http.StatusBadRequest, "invalid_request", "choice must be once, session, always or deny")
		return
	case len(req.Command) > maxApprovalCommand || !utf8.ValidString(req.Command):
		writeError(w, http.StatusBadRequest, "invalid_request", "command is the text the phone showed, at most 8 KiB")
		return
	}
	err := s.Approvals.Respond(r.Context(), approvals.Answer{
		SessionID: req.SessionID, Generation: *req.Generation, PromptID: promptID, Choice: req.Choice,
	})
	outcome := "answered"
	var refused *approvals.RefusedError
	switch {
	case err == nil:
	case errors.Is(err, approvals.ErrAlreadyResolved):
		outcome = "already_resolved"
	case errors.As(err, &refused):
		outcome = "refused:" + refused.Reason
	default:
		outcome = "failed"
	}
	detail := strings.Join([]string{req.SessionID, outcome, req.Command}, "\n")
	if aerr := s.Store.Audit(r.Context(), id.Device.ID, promptID, "approval."+req.Choice, detail); aerr != nil {
		s.log().Error("audit approval", "err", aerr)
	}
	s.log().Info("approval", "device", id.Device.ID, "session", req.SessionID, "prompt", promptID, "choice", req.Choice, "outcome", outcome)
	switch {
	case err == nil:
		w.WriteHeader(http.StatusNoContent)
	case errors.Is(err, approvals.ErrAlreadyResolved):
		writeError(w, http.StatusConflict, "already_resolved", "it was answered elsewhere, timed out or the turn ended")
	case refused != nil && refused.Reason == "not_found":
		writeError(w, http.StatusNotFound, "not_found", "no such thread")
	case refused != nil:
		writeError(w, http.StatusConflict, refused.Reason, "Hermes did not take the answer")
	default:
		s.log().Error("approval", "err", err)
		writeError(w, http.StatusServiceUnavailable, "gateway_unavailable", "couldn't reach Hermes")
	}
}

// answer answers a question (a clarify prompt), e.g. from a notification's reply. Any of the
// device's keys may sign it: it is what the app socket may already send (clarify.respond), and
// Hermes takes it only for a clarify prompt.
func (s *Server) answer(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	if s.Approvals == nil {
		writeError(w, http.StatusServiceUnavailable, "approvals_unavailable", "")
		return
	}
	var req struct {
		SessionID  string `json:"session_id"`
		Generation *int64 `json:"execution_generation"`
		Answer     string `json:"answer"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	promptID := r.PathValue("id")
	switch {
	case req.SessionID == "" || len(req.SessionID) > 256 || promptID == "" || len(promptID) > 256:
		writeError(w, http.StatusBadRequest, "invalid_request", "session_id and the prompt id are required")
		return
	case req.Generation == nil:
		writeError(w, http.StatusBadRequest, "invalid_request", "execution_generation is required")
		return
	case strings.TrimSpace(req.Answer) == "" || len(req.Answer) > maxClarifyAnswer || !utf8.ValidString(req.Answer):
		writeError(w, http.StatusBadRequest, "invalid_request", "answer is required, at most 4 KiB")
		return
	}
	err := s.Approvals.Clarify(r.Context(), approvals.Clarification{
		SessionID: req.SessionID, Generation: *req.Generation, PromptID: promptID, Answer: req.Answer,
	})
	var refused *approvals.RefusedError
	switch {
	case err == nil:
		s.log().Info("question answered", "device", id.Device.ID, "session", req.SessionID, "prompt", promptID)
		w.WriteHeader(http.StatusNoContent)
	case errors.Is(err, approvals.ErrAlreadyResolved):
		writeError(w, http.StatusConflict, "already_resolved", "it was answered elsewhere, timed out or the turn ended")
	case errors.As(err, &refused) && refused.Reason == "not_found":
		writeError(w, http.StatusNotFound, "not_found", "no such thread")
	case refused != nil:
		writeError(w, http.StatusConflict, refused.Reason, "Hermes did not take the answer")
	default:
		s.log().Error("answer", "err", err)
		writeError(w, http.StatusServiceUnavailable, "gateway_unavailable", "couldn't reach Hermes")
	}
}
