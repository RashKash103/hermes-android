package fakegateway

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

// progressRef is the hash a tracker goes by, as the plugin's progress.py computes it.
func progressRef(id string) string {
	sum := sha256.Sum256([]byte("progress:" + id))
	return hex.EncodeToString(sum[:])[:16]
}

var progressSteps = []string{"Read the code", "Make the change", "Run the tests", "Open the pull request"}

// demoProgress is "/progress": a show_progress tracker that moves through its steps during the
// turn and ends waiting on the user. "/progress back" reopens a step; "/progress done" finishes.
func (s *Server) demoProgress(ctx context.Context, sess *session, text string, delay time.Duration) bool {
	const id = "ship-the-fix"
	switch {
	case strings.Contains(text, "/progress done"):
		s.progressCall(sess, map[string]any{"progress_id": id, "status": "done", "note": "Merged and deployed"})
		return true
	case strings.Contains(text, "/progress back"):
		s.progressCall(sess, map[string]any{"progress_id": id, "current": 1, "status": "running", "note": "Reworking the change"})
		return true
	}
	s.progressCall(sess, map[string]any{"progress_id": id, "title": "Ship the fix", "steps": progressSteps, "current": 0})
	for i := 1; i < 3; i++ {
		select {
		case <-ctx.Done():
			return false
		case <-time.After(delay * 4):
		}
		s.progressCall(sess, map[string]any{"progress_id": id, "current": i})
	}
	s.progressCall(sess, map[string]any{"progress_id": id, "status": "waiting", "note": "Which branch should it go to?"})
	return true
}

// progressCall applies a show_progress call as the plugin does (the parts the demo uses), keeps
// the tracker where the plugin would, streams the call and tells subscribers by ref.
func (s *Server) progressCall(sess *session, args map[string]any) {
	id, _ := args["progress_id"].(string)
	ref := progressRef(id)
	s.mu.Lock()
	if s.trackers == nil {
		s.trackers = map[string]map[string]any{}
	}
	t := s.trackers[ref]
	if t == nil {
		t = map[string]any{"id": id, "ref": ref, "session_id": sess.id, "title": "", "status": "running", "steps": []map[string]any{},
			"percent": nil, "note": nil, "hidden": false, "version": 0, "started_at": float64(time.Now().Unix())}
		s.trackers[ref] = t
	}
	if v, ok := args["title"].(string); ok {
		t["title"] = v
	}
	if v, ok := args["steps"].([]string); ok {
		steps := make([]map[string]any, len(v))
		for i, l := range v {
			steps[i] = map[string]any{"label": l, "state": "pending"}
		}
		t["steps"] = steps
	}
	if c, ok := args["current"].(int); ok {
		for i, st := range t["steps"].([]map[string]any) {
			switch {
			case i < c:
				st["state"] = "done"
			case i == c:
				st["state"] = "active"
			default:
				st["state"] = "pending"
			}
		}
	}
	if v, ok := args["status"].(string); ok {
		t["status"] = v
		if v == "done" {
			for _, st := range t["steps"].([]map[string]any) {
				st["state"] = "done"
			}
		}
	}
	if v, ok := args["note"].(string); ok {
		t["note"] = v
	}
	t["version"] = t["version"].(int) + 1
	t["updated_at"] = float64(time.Now().UnixMilli()) / 1000
	record, _ := json.Marshal(t)
	status := t["status"]
	done, total := 0, 0
	for _, st := range t["steps"].([]map[string]any) {
		if st["state"] != "skipped" {
			total++
			if st["state"] == "done" {
				done++
			}
		}
	}
	title := t["title"]
	s.pluginEventLocked("progress.updated", map[string]any{"ref": ref, "session_id": sess.id, "status": status})
	s.mu.Unlock()
	dir := filepath.Join(s.opts.Dir, "hermes-android", "progress")
	if os.MkdirAll(dir, 0o700) == nil {
		_ = os.WriteFile(filepath.Join(dir, ref+".json"), record, 0o600)
	}
	body, _ := json.Marshal(map[string]any{"progress_id": id, "ref": ref, "title": title, "status": status,
		"steps_done": done, "steps_total": total, "shown": "The user sees it over this thread."})
	s.toolCall(sess, "show_progress", "Progress", args, string(body))
}

// listProgress is plugin.hermes-android.progress: by ref, by thread, or every current one.
func (s *Server) listProgress(params json.RawMessage) (any, *rpcError) {
	var p struct {
		Ref       string `json:"ref"`
		SessionID string `json:"session_id"`
	}
	if e := decode(params, []string{"ref", "session_id"}, &p); e != nil {
		return nil, e
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	out := []map[string]any{}
	for ref, t := range s.trackers {
		switch {
		case p.Ref != "" && ref != p.Ref:
		case p.SessionID != "" && t["session_id"] != p.SessionID:
		default:
			// A copy: the caller encodes it after the lock is gone.
			b, _ := json.Marshal(t)
			var c map[string]any
			_ = json.Unmarshal(b, &c)
			out = append(out, c)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i]["updated_at"].(float64) > out[j]["updated_at"].(float64) })
	return map[string]any{"trackers": out}, nil
}
