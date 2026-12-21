package api

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"net/http"
	"os"
	"regexp"
	"time"
)

// artifactID is the plugin's artifact id: what show_artifact and the releases tool name them by.
var artifactID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

// maxArtifactFile caps what the bridge reads: the plugin stores at most 200,000 characters.
const maxArtifactFile = 1 << 20

// keptArtifact is what a phone is sent of an artifact's record.
type keptArtifact struct {
	ID          string  `json:"id"`
	Title       string  `json:"title"`
	Kind        string  `json:"kind"`
	Content     string  `json:"content"`
	Version     int     `json:"version"`
	UpdatedAt   float64 `json:"updated_at"`
	RefreshedAt float64 `json:"refreshed_at,omitempty"`
	// Problem is why a refresh gave nothing newer.
	Problem string `json:"problem,omitempty"`
}

// ArtifactRefresher is hermesadmin.Client's RefreshArtifact.
type ArtifactRefresher interface {
	RefreshArtifact(ctx context.Context, id string, force bool) (artifact json.RawMessage, problem string, err error)
}

// refreshTimeout is a little over what the plugin gives a script (refresh.py TIMEOUT_S), and under
// what the app waits.
const refreshTimeout = 25 * time.Second

// refreshArtifact has the plugin run a live dashboard's own script and answers with the result, for
// the home-screen widget: what the app asks over its socket, without one. It names an artifact and
// nothing else, so like the socket's method it runs no turn and no script the plugin wasn't given.
// An artifact with no script is served as it's kept.
func (s *Server) refreshArtifact(w http.ResponseWriter, r *http.Request) {
	if s.Refresher == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "")
		return
	}
	id := r.PathValue("id")
	if !artifactID.MatchString(id) {
		writeError(w, http.StatusBadRequest, "invalid_request", "bad artifact id")
		return
	}
	var req struct {
		Force bool `json:"force"`
	}
	if err := decodeStrict(r.Body, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid_request", err.Error())
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), refreshTimeout)
	defer cancel()
	raw, problem, err := s.Refresher.RefreshArtifact(ctx, id, req.Force)
	if err != nil {
		s.log().Warn("artifact refresh failed", "id", id, "err", err)
		writeError(w, http.StatusServiceUnavailable, "gateway_unavailable", "couldn't reach Hermes")
		return
	}
	if len(raw) == 0 || string(raw) == "null" {
		if problem != "" {
			writeError(w, http.StatusConflict, "not_refreshed", problem)
			return
		}
		s.artifact(w, r)
		return
	}
	var got keptArtifact
	if err := json.Unmarshal(raw, &got); err != nil || got.ID != id {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "Hermes sent something unexpected")
		return
	}
	got.Problem = problem
	writeJSON(w, http.StatusOK, got)
}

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
	var stored keptArtifact
	if err := json.NewDecoder(io.LimitReader(f, maxArtifactFile)).Decode(&stored); err != nil || stored.ID != id {
		writeError(w, http.StatusNotFound, "not_found", "")
		return
	}
	writeJSON(w, http.StatusOK, stored)
}
