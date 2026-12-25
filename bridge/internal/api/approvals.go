package api

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"unicode/utf8"

	"github.com/RashKash103/hermes-android/bridge/internal/approvals"
	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/inbox"
)

// ApprovalResponder is approvals.Responder.
type ApprovalResponder interface {
	Respond(ctx context.Context, a approvals.Answer) error
	Clarify(ctx context.Context, c approvals.Clarification) error
	Provide(ctx context.Context, v approvals.Value) (*approvals.Request, error)
}

// maxValue bounds a sudo password or secret.
const maxValue = 4 << 10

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
		// Include is a batched job card's kept jobs, 1-based (Hermes 1.1, approval/gate.py). It can
		// only narrow an allow: Hermes refuses one that names jobs the card doesn't list.
		Include []int `json:"include"`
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
	case req.Include != nil && (req.Choice == "deny" || len(req.Include) > maxIncludedJobs || !jobNumbers(req.Include)):
		writeError(w, http.StatusBadRequest, "invalid_request", "include lists the kept jobs of an allow, by number")
		return
	}
	// The audit log records what Hermes asked, not the phone's copy, and an answer is refused when
	// the two differ: the person approved what their phone showed them.
	command, known := req.Command, false
	var jobs []approvalJob
	if s.Describer != nil {
		d, derr := s.Describer.Describe(r.Context(), inbox.Prompt{ID: promptID, SessionID: req.SessionID, Kind: "approval"})
		if derr == nil {
			var p struct {
				Command string        `json:"command"`
				Jobs    []approvalJob `json:"jobs"`
			}
			_ = json.Unmarshal(d.Payload, &p)
			command, known, jobs = p.Command, true, p.Jobs
		}
	}
	if known && command != req.Command {
		detail := strings.Join([]string{req.SessionID, "refused:command_mismatch", command}, "\n")
		_ = s.Store.Audit(r.Context(), id.Device.ID, promptID, "approval."+req.Choice, detail)
		writeError(w, http.StatusConflict, "command_mismatch", "the command changed since the phone showed it; look again")
		return
	}
	if !known {
		command = "(as the phone showed it) " + req.Command
	}
	if req.Include != nil {
		command += "\n" + keptJobs(jobs, req.Include)
	}
	err := s.Approvals.Respond(r.Context(), approvals.Answer{
		SessionID: req.SessionID, Generation: *req.Generation, PromptID: promptID, Choice: req.Choice, Include: req.Include,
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
	detail := strings.Join([]string{req.SessionID, outcome, command}, "\n")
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

// provide answers a sudo or secret request with its value. Like an approval, a value needs the
// approval key: biometrics for each use. Skipping (an empty value) grants nothing, so any of the
// device's keys may sign it. The audit log keeps the command or variable name, never the value.
func (s *Server) provide(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	if s.Approvals == nil {
		writeError(w, http.StatusServiceUnavailable, "approvals_unavailable", "")
		return
	}
	var req struct {
		SessionID string  `json:"session_id"`
		Value     *string `json:"value"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", "session_id and value are required")
		return
	}
	requestID := r.PathValue("id")
	switch {
	case req.SessionID == "" || len(req.SessionID) > 256 || !strings.HasPrefix(requestID, "srq-") || len(requestID) > 256:
		writeError(w, http.StatusBadRequest, "invalid_request", "session_id and an srq- request id are required")
		return
	case req.Value == nil || len(*req.Value) > maxValue || !utf8.ValidString(*req.Value):
		writeError(w, http.StatusBadRequest, "invalid_request", "value is required, at most 4 KiB")
		return
	case *req.Value != "" && id.Key != auth.KeyApproval:
		writeError(w, http.StatusForbidden, "approval_key_required", "sign a sudo password or secret with the approval key")
		return
	}
	shown, err := s.Approvals.Provide(r.Context(), approvals.Value{SessionID: req.SessionID, RequestID: requestID, Value: *req.Value})
	outcome := "answered"
	if *req.Value == "" {
		outcome = "skipped"
	}
	var refused *approvals.RefusedError
	switch {
	case err == nil:
	case errors.Is(err, approvals.ErrAlreadyResolved):
		outcome = "already_resolved"
	case errors.Is(err, approvals.ErrUnconfirmed):
		outcome = "unconfirmed"
	case errors.As(err, &refused):
		outcome = "refused:" + refused.Reason
	default:
		outcome = "failed"
	}
	action, what := "value", ""
	if shown != nil {
		action, what = shown.Method, shown.Shown
	}
	if aerr := s.Store.Audit(r.Context(), id.Device.ID, requestID, action+".answer", strings.Join([]string{req.SessionID, outcome, what}, "\n")); aerr != nil {
		s.log().Error("audit value", "err", aerr)
	}
	s.log().Info("server request answered", "device", id.Device.ID, "session", req.SessionID, "request", requestID, "kind", action, "outcome", outcome)
	switch {
	case err == nil:
		w.WriteHeader(http.StatusNoContent)
	case errors.Is(err, approvals.ErrAlreadyResolved):
		writeError(w, http.StatusConflict, "already_resolved", "it was answered elsewhere, timed out or the turn ended")
	case errors.Is(err, approvals.ErrUnconfirmed):
		writeError(w, http.StatusAccepted, "unconfirmed", "sent, but Hermes didn't confirm it")
	case refused != nil && refused.Reason == "not_found":
		writeError(w, http.StatusNotFound, "not_found", "no such thread")
	case refused != nil:
		writeError(w, http.StatusConflict, refused.Reason, "Hermes did not take the answer")
	default:
		s.log().Error("value", "err", err)
		writeError(w, http.StatusServiceUnavailable, "gateway_unavailable", "couldn't reach Hermes")
	}
}

// maxIncludedJobs bounds a job selection; Hermes' batched cards list a handful.
const maxIncludedJobs = 64

// approvalJob is one row of a batched job card, as Hermes lists it.
type approvalJob struct {
	Index int    `json:"index"`
	Name  string `json:"name"`
}

func jobNumbers(include []int) bool {
	for _, i := range include {
		if i < 1 || i > maxIncludedJobs {
			return false
		}
	}
	return true
}

// keptJobs is the audit line for a job selection: the numbers, and the names Hermes gave them.
func keptJobs(jobs []approvalJob, include []int) string {
	names := map[int]string{}
	for _, j := range jobs {
		names[j.Index] = j.Name
	}
	kept := make([]string, 0, len(include))
	for _, i := range include {
		if n := names[i]; n != "" {
			kept = append(kept, fmt.Sprintf("%d %s", i, n))
		} else {
			kept = append(kept, fmt.Sprint(i))
		}
	}
	if len(kept) == 0 {
		return "kept jobs: none"
	}
	return "kept jobs: " + strings.Join(kept, "; ")
}
