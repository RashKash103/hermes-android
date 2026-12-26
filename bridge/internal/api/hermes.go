package api

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"net/http"
	"sort"
	"strings"
	"unicode/utf8"

	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/hermesadmin"
	"github.com/RashKash103/hermes-android/bridge/internal/installer"
	"github.com/RashKash103/hermes-android/bridge/internal/keys"
)

// HermesAdmin is hermesadmin.Client: edits to Hermes' soul, its learned memory and its curator.
type HermesAdmin interface {
	SaveSoul(ctx context.Context, text, base string) error
	ChangeMemory(ctx context.Context, id string, content *string) error
	PauseCurator(ctx context.Context, paused bool) error
}

// maxSoul is the longest soul the phone may save, in characters (the plugin's MAX_SOUL).
const maxSoul = 32 << 10

// maxSoulBody bounds a soul edit's JSON: maxSoul characters of up to 4 bytes, escaped.
const maxSoulBody = 256 << 10

// maxMemoryEntry bounds one memory entry the phone may save; Hermes' own budget is smaller.
const maxMemoryEntry = 8 << 10

// saveSoul replaces Hermes' SOUL.md. Like every edit here, only the approval key may sign it:
// the soul goes into every later conversation.
func (s *Server) saveSoul(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Text *string `json:"text"`
		Base *string `json:"base"`
	}
	if !s.adminRequest(w, r, &req, maxSoulBody) {
		return
	}
	switch {
	case req.Text == nil || req.Base == nil:
		writeError(w, http.StatusBadRequest, "invalid_request", "text and base are required")
		return
	case !utf8.ValidString(*req.Text) || utf8.RuneCountInString(*req.Text) > maxSoul:
		writeError(w, http.StatusBadRequest, "invalid_request", fmt.Sprintf("the soul can be at most %d characters", maxSoul))
		return
	}
	sum := sha256.Sum256([]byte(*req.Text))
	detail := fmt.Sprintf("%s -> %s (%d characters)", *req.Base, hex.EncodeToString(sum[:]), utf8.RuneCountInString(*req.Text))
	s.adminEdit(w, r, "hermes.soul", "soul", detail, func(ctx context.Context) error {
		return s.Hermes.SaveSoul(ctx, *req.Text, *req.Base)
	})
}

// editMemory rewrites one learned memory entry.
func (s *Server) editMemory(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID      string  `json:"id"`
		Content *string `json:"content"`
	}
	if !s.adminRequest(w, r, &req, 0) {
		return
	}
	if !validMemoryID(req.ID) || req.Content == nil || strings.TrimSpace(*req.Content) == "" || len(*req.Content) > maxMemoryEntry {
		writeError(w, http.StatusBadRequest, "invalid_request", "a memory id and its new text are required")
		return
	}
	s.adminEdit(w, r, "hermes.memory.edit", req.ID, *req.Content, func(ctx context.Context) error {
		return s.Hermes.ChangeMemory(ctx, req.ID, req.Content)
	})
}

// forgetMemory removes one learned memory entry.
func (s *Server) forgetMemory(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID string `json:"id"`
	}
	if !s.adminRequest(w, r, &req, 0) {
		return
	}
	if !validMemoryID(req.ID) {
		writeError(w, http.StatusBadRequest, "invalid_request", "a memory id is required")
		return
	}
	s.adminEdit(w, r, "hermes.memory.forget", req.ID, "", func(ctx context.Context) error {
		return s.Hermes.ChangeMemory(ctx, req.ID, nil)
	})
}

// pauseCurator pauses or resumes the skill curator.
func (s *Server) pauseCurator(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Paused *bool `json:"paused"`
	}
	if !s.adminRequest(w, r, &req, 0) {
		return
	}
	if req.Paused == nil {
		writeError(w, http.StatusBadRequest, "invalid_request", "paused is required")
		return
	}
	s.adminEdit(w, r, "hermes.curator", "curator", fmt.Sprintf("paused=%t", *req.Paused), func(ctx context.Context) error {
		return s.Hermes.PauseCurator(ctx, *req.Paused)
	})
}

// validMemoryID is a learning node id for a memory entry: memory:<memory|profile>:<index>[:<fingerprint>].
func validMemoryID(id string) bool {
	parts := strings.Split(id, ":")
	if len(id) > 256 || (len(parts) != 3 && len(parts) != 4) || parts[0] != "memory" || (parts[1] != "memory" && parts[1] != "profile") {
		return false
	}
	for _, p := range parts[2:] {
		if p == "" {
			return false
		}
		if strings.Trim(p, "0123456789abcdefABCDEF") != "" {
			return false
		}
	}
	return true
}

// adminRequest checks an edit is signed with the approval key and reads its body (at most
// limit bytes, or decodeStrict's default when 0). It has answered when it returns false.
func (s *Server) adminRequest(w http.ResponseWriter, r *http.Request, v any, limit int64) bool {
	if s.Hermes == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return false
	}
	if id, _ := auth.FromContext(r.Context()); id.Key != auth.KeyApproval {
		writeError(w, http.StatusForbidden, "approval_key_required", "sign changes to Hermes with the approval key")
		return false
	}
	var err error
	if limit > 0 {
		err = decodeStrictN(r.Body, v, limit)
	} else {
		err = decodeStrict(r.Body, v)
	}
	if err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return false
	}
	return true
}

// adminEdit makes the edit, audits it with its outcome, and answers.
func (s *Server) adminEdit(w http.ResponseWriter, r *http.Request, action, target, detail string, do func(context.Context) error) {
	err := do(r.Context())
	outcome := "done"
	var refused *hermesadmin.RefusedError
	switch {
	case err == nil:
	case errors.Is(err, hermesadmin.ErrStale):
		outcome = "stale"
	case errors.As(err, &refused):
		outcome = "refused: " + refused.Reason
	default:
		outcome = "error"
	}
	device, _ := auth.FromContext(r.Context())
	if aerr := s.Store.Audit(r.Context(), device.Device.ID, target, action, outcome+"\n"+detail); aerr != nil {
		s.log().Error("audit hermes edit", "err", aerr)
	}
	s.log().Info("hermes edit", "device", device.Device.ID, "action", action, "outcome", outcome)
	switch {
	case err == nil:
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})
	case errors.Is(err, hermesadmin.ErrStale):
		writeError(w, http.StatusConflict, "stale", "it changed since you opened it")
	case refused != nil:
		writeError(w, http.StatusConflict, "not_applied", refused.Reason)
	default:
		s.log().Error(action, "err", err)
		writeError(w, http.StatusServiceUnavailable, "gateway_unavailable", "couldn't reach Hermes")
	}
}

// install adds, removes or switches an MCP server or plugin through the configured installer
// (contract/installer.md). Approval key, audited, like the edits above: what Hermes can run is the
// user's call.
func (s *Server) install(w http.ResponseWriter, r *http.Request) {
	if s.Installer == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	var req installer.Request
	if !s.adminRequest(w, r, &req, 0) {
		return
	}
	if err := req.Validate(); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	if kt, ok := s.Installer.(installer.KeyTaker); (req.Key != "" || len(req.Keys) > 0) && (!ok || !kt.TakesKeys()) {
		writeError(w, http.StatusBadRequest, "keys_unsupported", "this bridge can't send keys: it has no public key to encrypt them with")
		return
	}
	res, err := s.Installer.Install(r.Context(), req)
	outcome := res.Status
	if err != nil {
		outcome = "error"
	} else if res.Message != "" {
		outcome += ": " + res.Message
	}
	// Never the key itself.
	detail := strings.TrimSpace(strings.Join([]string{req.URL, req.Command, strings.Join(req.Args, " "), req.Source, req.Ref}, " "))
	// With each key's fingerprint, which the app showed before it was sent.
	if req.Key != "" {
		detail += " (with a key, " + keys.Fingerprint(req.Key) + ")"
	}
	if len(req.Keys) > 0 {
		names := make([]string, 0, len(req.Keys))
		for name := range req.Keys {
			names = append(names, name)
		}
		sort.Strings(names)
		for i, name := range names {
			names[i] = name + " " + keys.Fingerprint(req.Keys[name])
		}
		detail = strings.TrimSpace(detail + " (keys: " + strings.Join(names, ", ") + ")")
	}
	if len(req.Settings) > 0 {
		names := make([]string, 0, len(req.Settings))
		for k := range req.Settings {
			names = append(names, k)
		}
		sort.Strings(names)
		for i, k := range names {
			names[i] = k + "=" + req.Settings[k]
		}
		detail = strings.TrimSpace(detail + " (" + strings.Join(names, ", ") + ")")
	}
	if req.Kind == installer.KindEndpoint && req.Action == installer.ActionAdd {
		parts := []string{}
		if req.APIMode != "" {
			parts = append(parts, req.APIMode)
		}
		if len(req.Models) > 0 {
			parts = append(parts, "models: "+strings.Join(req.Models, ", "))
		}
		if req.ClearKey {
			parts = append(parts, "key cleared")
		}
		if req.PriceInput != "" {
			parts = append(parts, "$"+req.PriceInput+" in, $"+req.PriceOutput+" out per million tokens")
		}
		if len(parts) > 0 {
			detail = strings.TrimSpace(detail + " (" + strings.Join(parts, "; ") + ")")
		}
	}
	subject := req.Name
	switch req.Kind {
	case installer.KindHermes:
		subject = "Hermes"
	case installer.KindVoice:
		subject = "Hermes' voice"
	case installer.KindEndpoint:
		subject = "Model endpoint " + req.Name
	}
	if res.URL != "" {
		detail += "\n" + res.URL
	}
	device, _ := auth.FromContext(r.Context())
	action := "hermes.install." + req.Kind + "." + req.Action
	if aerr := s.Store.Audit(r.Context(), device.Device.ID, subject, action, outcome+"\n"+s.Installer.Describe()+" "+detail); aerr != nil {
		s.log().Error("audit install", "err", aerr)
	}
	s.log().Info("install", "device", device.Device.ID, "action", action, "name", req.Name, "installer", s.Installer.Describe(), "status", res.Status)
	switch {
	case err != nil:
		s.log().Error(action, "err", err)
		writeError(w, http.StatusServiceUnavailable, "gateway_unavailable", "couldn't reach Hermes")
	case res.Status == installer.StatusFailed:
		writeError(w, http.StatusConflict, "not_applied", res.Message)
	default:
		writeJSON(w, http.StatusOK, res)
	}
}

// installerInfo says which installer carries out installs, so the app can say whether a change
// applies now or is proposed for review, and whether MCP servers can be switched on and off.
func (s *Server) installerInfo(w http.ResponseWriter, _ *http.Request) {
	if s.Installer == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	d := s.Installer.Describe()
	kt, ok := s.Installer.(installer.KeyTaker)
	// voice_keys: a voice request may carry Hermes' keys too, so a provider and its key are one change.
	// endpoints: this bridge takes requests of kind endpoint.
	writeJSON(w, http.StatusOK, map[string]any{"installer": d, "mcp_toggle": d != "hermes", "keys": ok && kt.TakesKeys(), "voice_keys": true, "endpoints": true})
}
