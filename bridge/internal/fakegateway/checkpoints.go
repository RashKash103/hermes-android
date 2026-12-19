package fakegateway

import (
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"strings"
	"time"
)

// checkpoint is a snapshot of the workspace taken before the agent edited a file.
type checkpoint struct {
	hash    string
	at      time.Time
	reason  string
	file    string
	userRow int64 // the user message whose turn made it
}

// makeCheckpoint records one as if the agent were about to patch a file ("/checkpoint").
func (s *Server) makeCheckpoint(sess *session, userRow int64) {
	b := make([]byte, 20)
	_, _ = rand.Read(b)
	s.mu.Lock()
	defer s.mu.Unlock()
	n := len(sess.checkpoints) + 1
	file := fmt.Sprintf("notes/plan-%d.md", n)
	sess.checkpoints = append(sess.checkpoints, &checkpoint{hash: hex.EncodeToString(b), at: time.Now(),
		reason: "before patch " + file, file: file, userRow: userRow})
}

func (s *Server) findCheckpoint(sess *session, hash string) *checkpoint {
	for _, c := range sess.checkpoints {
		if hash != "" && strings.HasPrefix(c.hash, hash) {
			return c
		}
	}
	return nil
}

// listCheckpoints answers rollback.list: newest first, as Hermes' manager lists them.
func (s *Server) listCheckpoints(id string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	rows := []map[string]any{}
	for i := len(sess.checkpoints) - 1; i >= 0; i-- {
		c := sess.checkpoints[i]
		rows = append(rows, map[string]any{"hash": c.hash[:8], "timestamp": c.at.Format(time.RFC3339), "message": c.reason})
	}
	return map[string]any{"enabled": true, "checkpoints": rows}, nil
}

func (s *Server) diffCheckpoint(id, hash string) (any, *rpcError) {
	if hash == "" {
		return nil, &rpcError{Code: 4014, Message: "hash required"}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	c := s.findCheckpoint(sess, hash)
	if c == nil {
		return nil, &rpcError{Code: 5022, Message: "unknown checkpoint"}
	}
	diff := fmt.Sprintf("diff --git a/%[1]s b/%[1]s\n--- a/%[1]s\n+++ b/%[1]s\n@@ -1,3 +1,4 @@\n # Plan\n-Water weekly\n+Water every second morning\n+Mulch once the soil warms\n Harvest in August\n", c.file)
	return map[string]any{"stat": " " + c.file + " | 3 ++-\n 1 file changed, 2 insertions(+), 1 deletion(-)", "diff": diff}, nil
}

// restoreCheckpoint answers rollback.restore. A whole-tree restore refuses mid-turn and rewinds
// the newest turn when that turn made the checkpoint, as methods_tools.py does.
func (s *Server) restoreCheckpoint(id, hash, file string) (any, *rpcError) {
	if hash == "" {
		return nil, &rpcError{Code: 4014, Message: "hash required"}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[id]
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	if file == "" && sess.running {
		return nil, &rpcError{Code: 4009, Message: "session busy"}
	}
	c := s.findCheckpoint(sess, hash)
	if c == nil {
		return map[string]any{"success": false, "error": "unknown checkpoint " + hash}, nil
	}
	s.restores = append(s.restores, id+" "+c.hash[:8]+" "+file)
	if file != "" {
		return map[string]any{"success": true, "restored_to": c.hash[:8], "file": file}, nil
	}
	removed := 0
	var lastUser int64
	for _, m := range sess.messages {
		if m.Role == "user" {
			lastUser = m.RowID
		}
	}
	if lastUser != 0 && c.userRow >= lastUser {
		for i, m := range sess.messages {
			if m.RowID == lastUser {
				sess.messages = sess.messages[:i]
				break
			}
		}
		sess.revision++
		removed = 1
	}
	return map[string]any{"success": true, "restored_to": c.hash[:8], "history_removed": removed}, nil
}
