package api

import (
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"net/http"
	"os"
	"regexp"
)

// artifactID is the plugin's artifact id: what show_artifact and the releases tool name them by.
var artifactID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

// maxArtifactFile caps what the bridge reads: the plugin stores at most 200,000 characters.
const maxArtifactFile = 1 << 20

// artifact serves the newest version the hermes-android plugin keeps of an artifact, read-only,
// for the home-screen widget, which can't hold the app's socket open. It reads the plugin's own
// file under HERMES_HOME; it never asks the gateway or fetches anything.
func (s *Server) artifact(w http.ResponseWriter, r *http.Request) {
	if s.Artifacts == "" {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "artifacts aren't set up")
		return
	}
	id := r.PathValue("id")
	if !artifactID.MatchString(id) {
		writeError(w, http.StatusBadRequest, "invalid_request", "bad artifact id")
		return
	}
	// Confined to the folder, though the id can't name another one anyway.
	root, err := os.OpenRoot(s.Artifacts)
	if errors.Is(err, fs.ErrNotExist) {
		writeError(w, http.StatusNotFound, "not_found", "")
		return
	}
	if err != nil {
		s.log().Warn("artifact folder unreadable", "err", err)
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	defer root.Close()
	f, err := root.Open(id + ".json")
	if errors.Is(err, fs.ErrNotExist) {
		writeError(w, http.StatusNotFound, "not_found", "")
		return
	}
	if err != nil {
		s.log().Warn("artifact read failed", "id", id, "err", err)
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	defer f.Close()
	var stored struct {
		ID        string  `json:"id"`
		Title     string  `json:"title"`
		Kind      string  `json:"kind"`
		Content   string  `json:"content"`
		Version   int     `json:"version"`
		UpdatedAt float64 `json:"updated_at"`
	}
	if err := json.NewDecoder(io.LimitReader(f, maxArtifactFile)).Decode(&stored); err != nil || stored.ID != id {
		writeError(w, http.StatusNotFound, "not_found", "")
		return
	}
	writeJSON(w, http.StatusOK, stored)
}
