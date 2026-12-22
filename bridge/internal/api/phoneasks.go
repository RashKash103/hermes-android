package api

import (
	"context"
	"errors"
	"net/http"

	"github.com/RashKash103/hermes-android/bridge/internal/phoneasks"
)

// PhoneAsks is phoneasks.Store: what routines ask the phones, and their answers.
type PhoneAsks interface {
	Get(ctx context.Context, id string) (*phoneasks.Ask, error)
	Answer(ctx context.Context, id string, a phoneasks.Answer) error
}

// phoneAsk serves GET /v1/phone/asks/{id}: what a routine asks, for a phone its push woke.
func (s *Server) phoneAsk(w http.ResponseWriter, r *http.Request) {
	if s.PhoneAsks == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	ask, err := s.PhoneAsks.Get(r.Context(), r.PathValue("id"))
	switch {
	case errors.Is(err, phoneasks.ErrNotFound):
		writeError(w, http.StatusNotFound, "not_found", "")
	case err != nil:
		s.log().Warn("phone ask unreadable", "err", err)
		writeError(w, http.StatusBadGateway, "gateway_error", "")
	default:
		writeJSON(w, http.StatusOK, ask)
	}
}

// phoneAnswer serves POST /v1/phone/asks/{id}/answer. Any of the device's keys may sign it: the
// answer is data for the tool that asked, never an approval.
func (s *Server) phoneAnswer(w http.ResponseWriter, r *http.Request) {
	if s.PhoneAsks == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	var a phoneasks.Answer
	if err := decodeStrictN(r.Body, &a, phoneasks.MaxValue+4096); err != nil || !a.Valid() {
		writeError(w, http.StatusBadRequest, "invalid_request", "an answer is {ok: true, value} or {ok: false, error}")
		return
	}
	err := s.PhoneAsks.Answer(r.Context(), r.PathValue("id"), a)
	switch {
	case errors.Is(err, phoneasks.ErrNotFound):
		writeError(w, http.StatusNotFound, "not_found", "that ask isn't waiting any more")
	case err != nil:
		s.log().Warn("phone answer failed", "err", err)
		writeError(w, http.StatusBadGateway, "gateway_error", "")
	default:
		w.WriteHeader(http.StatusNoContent)
	}
}
