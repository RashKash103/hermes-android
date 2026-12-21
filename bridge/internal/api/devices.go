package api

import (
	"bytes"
	"encoding/json"
	"errors"
	"net/http"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/store"
)

// MaxUserState caps the stored state. Settings fit in a fraction of it.
const MaxUserState = 32 << 10

type deviceView struct {
	ID         string     `json:"id"`
	Name       string     `json:"name"`
	CreatedAt  time.Time  `json:"created_at"`
	LastSeenAt *time.Time `json:"last_seen_at"`
	Push       string     `json:"push"`
	ThisDevice bool       `json:"this_device"`
}

// devices lists the caller's user's phones: never their keys or push targets.
func (s *Server) devices(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	list, err := s.Store.UserDevices(r.Context(), id.Device.AuthSubject)
	if err != nil {
		s.log().Error("devices", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	out := make([]deviceView, 0, len(list))
	for _, d := range list {
		out = append(out, deviceView{d.ID, d.Name, d.CreatedAt.UTC(), d.LastSeenAt, d.PushTransport, d.ID == id.Device.ID})
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": out})
}

// revoke unpairs one of the caller's user's phones, the caller included. Its keys stop working at once.
func (s *Server) revoke(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	target := r.PathValue("id")
	list, err := s.Store.UserDevices(r.Context(), id.Device.AuthSubject)
	if err != nil {
		s.log().Error("revoke", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	var found *store.Device
	for _, d := range list {
		if d.ID == target {
			found = d
		}
	}
	// Another user's phone answers the same as an unknown one.
	if found == nil {
		writeError(w, http.StatusNotFound, "not_found", "no such device")
		return
	}
	// A phone may unpair itself; removing another needs the approval key (biometrics).
	if target != id.Device.ID && id.Key != auth.KeyApproval {
		writeError(w, http.StatusForbidden, "approval_key_required", "sign removing another phone with the approval key")
		return
	}
	if err := s.Store.RevokeDevice(r.Context(), target); err != nil && !errors.Is(err, store.ErrNotFound) {
		s.log().Error("revoke", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	if s.Sockets != nil {
		s.Sockets.CloseDevice(target)
	}
	_ = s.Store.Audit(r.Context(), id.Device.ID, "", "device.revoke", target+" "+found.Name)
	s.log().Info("device revoked", "device", target, "name", found.Name, "by", id.Device.ID)
	w.WriteHeader(http.StatusNoContent)
}

// newPairingCode lets a paired phone invite the next one, as `hermes-android-bridge pair` does.
// A new phone gets its own approval key, so inviting one needs the approval key (biometrics),
// and only the same signed-in user can redeem the invite.
func (s *Server) newPairingCode(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	if id.Key != auth.KeyApproval {
		writeError(w, http.StatusForbidden, "approval_key_required", "sign invites with the approval key")
		return
	}
	if s.Invite == nil {
		writeError(w, http.StatusNotFound, "no_public_url", "this bridge has no public URL to put in an invite")
		return
	}
	if !s.PairLimiter.Allow(limitKey(r)) {
		writeError(w, http.StatusTooManyRequests, "rate_limited", "too many pairing attempts; wait a minute")
		return
	}
	ttl := s.PairingTTL
	if ttl <= 0 {
		ttl = 10 * time.Minute
	}
	code, err := s.Store.NewInvite(r.Context(), ttl, id.Device.AuthSubject)
	if err != nil {
		s.log().Error("pairing code", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	_ = s.Store.Audit(r.Context(), id.Device.ID, "", "device.invite", "")
	writeJSON(w, http.StatusCreated, map[string]any{
		"code": code, "invite": s.Invite(code), "expires_at": time.Now().Add(ttl).UTC(),
	})
}

func (s *Server) state(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	rev, body, err := s.Store.UserState(r.Context(), id.Device.AuthSubject)
	if err != nil {
		s.log().Error("state", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"revision": rev, "state": json.RawMessage(body)})
}

// putState replaces the user's state if no other phone wrote since revision; on a conflict the
// answer carries the current state, to merge into and retry.
func (s *Server) putState(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	var req struct {
		Revision *int64         `json:"revision"`
		State    map[string]any `json:"state"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	if req.Revision == nil || *req.Revision < 0 || req.State == nil {
		writeError(w, http.StatusBadRequest, "invalid_request", "revision and a state object are required")
		return
	}
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(req.State); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	body := bytes.TrimSpace(buf.Bytes())
	if len(body) > MaxUserState {
		writeError(w, http.StatusRequestEntityTooLarge, "too_large", "state is over 32 KiB")
		return
	}
	rev, err := s.Store.PutUserState(r.Context(), id.Device.AuthSubject, *req.Revision, string(body))
	if errors.Is(err, store.ErrConflict) {
		cur, curBody, err := s.Store.UserState(r.Context(), id.Device.AuthSubject)
		if err != nil {
			s.log().Error("state", "err", err)
			writeError(w, http.StatusInternalServerError, "internal", "")
			return
		}
		writeJSON(w, http.StatusConflict, map[string]any{"error": "conflict", "revision": cur, "state": json.RawMessage(curBody)})
		return
	}
	if err != nil {
		s.log().Error("put state", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"revision": rev})
}

type auditView struct {
	At         time.Time `json:"at"`
	Device     string    `json:"device"`
	ThisDevice bool      `json:"this_device"`
	Action     string    `json:"action"`
	Detail     string    `json:"detail"`
}

// audit is what the caller's user's phones did with the approval key, newest first: approvals,
// edits and installs, as the bridge recorded them. Read-only; other users' entries aren't shown.
func (s *Server) audit(w http.ResponseWriter, r *http.Request) {
	id, _ := auth.FromContext(r.Context())
	list, err := s.Store.UserDevices(r.Context(), id.Device.AuthSubject)
	if err != nil {
		s.log().Error("audit devices", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	names := map[string]string{}
	for _, d := range list {
		names[d.ID] = d.Name
	}
	entries, err := s.Store.AuditLog(r.Context(), 500)
	if err != nil {
		s.log().Error("audit", "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "")
		return
	}
	out := []auditView{}
	for _, e := range entries {
		name, ok := names[e.DeviceID]
		if !ok {
			continue
		}
		out = append(out, auditView{e.At.UTC(), name, e.DeviceID == id.Device.ID, e.Action, e.Detail})
		if len(out) == 200 {
			break
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"entries": out})
}
