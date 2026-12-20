package api

import (
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
)

// progressRef is a tracker's hash, all a progress push carries.
var progressRef = regexp.MustCompile(`^[0-9a-f]{16}$`)

// maxProgressFile caps what the bridge reads: a tracker is a title, 12 steps and a note.
const maxProgressFile = 64 << 10

// Step is one step of a progress tracker.
type Step struct {
	Label string `json:"label"`
	State string `json:"state"`
}

// Tracker is a progress tracker as the hermes-android plugin keeps it (progress.py).
type Tracker struct {
	Ref       string   `json:"ref"`
	SessionID *string  `json:"session_id"`
	Title     string   `json:"title"`
	Status    string   `json:"status"`
	Steps     []Step   `json:"steps"`
	Percent   *float64 `json:"percent"`
	Note      *string  `json:"note"`
	Hidden    bool     `json:"hidden"`
	Version   int      `json:"version"`
	StartedAt float64  `json:"started_at"`
	UpdatedAt float64  `json:"updated_at"`
}

// progress serves a progress tracker by its ref, read-only, for a phone that got a progress push
// and shows the tracker on its lock screen without the app's socket. It reads the plugin's own
// file under HERMES_HOME (next to its artifacts); it never asks the gateway.
func (s *Server) progress(w http.ResponseWriter, r *http.Request) {
	if s.Artifacts == "" {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "progress isn't set up")
		return
	}
	ref := r.PathValue("ref")
	if !progressRef.MatchString(ref) {
		writeError(w, http.StatusBadRequest, "invalid_request", "bad progress ref")
		return
	}
	root, err := os.OpenRoot(filepath.Join(filepath.Dir(filepath.Clean(s.Artifacts)), "progress"))
	if errors.Is(err, fs.ErrNotExist) {
		writeError(w, http.StatusNotFound, "not_found", "")
		return
	}
	if err != nil {
		s.log().Warn("progress folder unreadable", "err", err)
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	defer root.Close()
	f, err := root.Open(ref + ".json")
	if errors.Is(err, fs.ErrNotExist) {
		writeError(w, http.StatusNotFound, "not_found", "")
		return
	}
	if err != nil {
		s.log().Warn("progress read failed", "ref", ref, "err", err)
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	defer f.Close()
	var t Tracker
	if err := json.NewDecoder(io.LimitReader(f, maxProgressFile)).Decode(&t); err != nil || t.Ref != ref {
		writeError(w, http.StatusNotFound, "not_found", "")
		return
	}
	writeJSON(w, http.StatusOK, t)
}
