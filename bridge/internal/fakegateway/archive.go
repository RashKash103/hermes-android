package fakegateway

import (
	"encoding/json"
	"sort"
	"strings"
	"time"
)

// archiveOrDelete is Hermes v1.0.7's session.archive (set or clear the archived flag; the session
// leaves session.list and the project tree) and session.delete (gone for good, refused while it
// runs, tui_gateway/methods_session.py).
func (s *Server) archiveOrDelete(method string, params []byte) (any, *rpcError) {
	var p struct {
		SessionID string `json:"session_id"`
		Archived  *bool  `json:"archived"`
	}
	allowed := []string{"session_id", "profile"}
	if method == "session.archive" {
		allowed = append(allowed, "archived", "session_key")
	}
	if e := decode(params, allowed, &p); e != nil {
		return nil, e
	}
	if p.SessionID == "" {
		return nil, &rpcError{Code: 4006, Message: "session_id required"}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[p.SessionID]
	if method == "session.delete" {
		if sess == nil || sess.deleted {
			return nil, &rpcError{Code: 4007, Message: "session not found"}
		}
		if sess.running || len(sess.subs) > 0 {
			return nil, &rpcError{Code: 4023, Message: "cannot delete an active session"}
		}
		sess.deleted = true
		return map[string]any{"deleted": sess.id}, nil
	}
	if sess == nil || sess.deleted {
		return nil, &rpcError{Code: 4001, Message: "session not found"}
	}
	sess.archived = p.Archived == nil || *p.Archived
	return map[string]any{"archived": sess.archived, "session_key": sess.id}, nil
}

// pluginArchiveOrDelete is the hermes-android plugin's archive_session and delete_session, which
// the app uses because v1.0.8's serve mode refuses session.archive and session.delete. Like the
// plugin, it answers refusals as {error, reason}, and deletes only archived threads.
func (s *Server) pluginArchiveOrDelete(method string, params []byte) (any, *rpcError) {
	var p struct {
		SessionID string `json:"session_id"`
	}
	_ = json.Unmarshal(params, &p)
	if method == "plugin.hermes-android.delete_session" {
		s.mu.Lock()
		sess := s.sessions[p.SessionID]
		archived := sess != nil && !sess.deleted && sess.archived
		s.mu.Unlock()
		if sess != nil && !sess.deleted && !archived {
			return map[string]any{"error": "Archive the thread before deleting it.", "reason": "not_archived"}, nil
		}
	}
	legacy := map[string]string{"plugin.hermes-android.archive_session": "session.archive", "plugin.hermes-android.delete_session": "session.delete"}[method]
	v, e := s.archiveOrDelete(legacy, params)
	if e == nil {
		if m, ok := v.(map[string]any); ok && legacy == "session.archive" {
			return map[string]any{"archived": m["archived"], "session_id": m["session_key"]}, nil
		}
		return v, nil
	}
	reason := map[int]string{4001: "not_found", 4007: "not_found", 4023: "still_open"}[e.Code]
	if reason == "" {
		return nil, e
	}
	return map[string]any{"error": e.Message, "reason": reason}, nil
}

// temporary is the hermes-android plugin's set_temporary and end_temporary (temporary.py): the
// first marks a thread, the second deletes a marked one and refuses any other.
func (s *Server) temporary(method string, params []byte) (any, *rpcError) {
	var p struct {
		SessionID string `json:"session_id"`
	}
	_ = json.Unmarshal(params, &p)
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[p.SessionID]
	if method == "plugin.hermes-android.set_temporary" {
		s.temporaryIDs[p.SessionID] = true
		return map[string]any{"temporary": p.SessionID}, nil
	}
	if !s.temporaryIDs[p.SessionID] {
		return map[string]any{"error": "That isn't a temporary thread.", "reason": "not_temporary"}, nil
	}
	if sess == nil || sess.deleted {
		delete(s.temporaryIDs, p.SessionID)
		return map[string]any{"deleted": p.SessionID}, nil
	}
	sess.deleted = true
	delete(s.temporaryIDs, p.SessionID)
	return map[string]any{"deleted": p.SessionID}, nil
}

// archivedSessions is the hermes-android plugin's archived_sessions: archived threads, most
// recently active first.
func (s *Server) archivedSessions(params []byte) (any, *rpcError) {
	var p struct {
		Limit  int `json:"limit"`
		Offset int `json:"offset"`
	}
	if e := decode(params, []string{"limit", "offset"}, &p); e != nil {
		return nil, e
	}
	if p.Limit == 0 {
		p.Limit = 50
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	var list []*session
	for _, id := range s.order {
		if sess := s.sessions[id]; sess.archived && !sess.deleted {
			list = append(list, sess)
		}
	}
	sort.SliceStable(list, func(i, j int) bool { return list[i].lastActive > list[j].lastActive })
	rows := []map[string]any{}
	for i := p.Offset; i < len(list) && i < p.Offset+p.Limit; i++ {
		sess := list[i]
		rows = append(rows, map[string]any{
			"session_id": sess.id, "title": nullable(sess.title), "preview": firstUserText(sess),
			"source": sess.source, "started_at": sess.startedAt, "last_active_at": sess.lastActive,
		})
	}
	return map[string]any{"sessions": rows, "more": p.Offset+p.Limit < len(list)}, nil
}

// threadFlags is the hermes-android plugin's thread_flags: which of the given threads are hidden
// or unread. A thread it doesn't have is left out.
func (s *Server) threadFlags(params json.RawMessage) (any, *rpcError) {
	var p struct {
		SessionIDs []string `json:"session_ids"`
	}
	if e := decode(params, []string{"session_ids"}, &p); e != nil {
		return nil, e
	}
	if len(p.SessionIDs) < 1 || len(p.SessionIDs) > 200 {
		return map[string]any{"error": "thread_flags takes session_ids, a list of 1-200 thread ids"}, nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	flags := map[string]any{}
	for _, id := range p.SessionIDs {
		if sess := s.sessions[id]; sess != nil && !sess.deleted {
			f := map[string]any{"hidden": sess.hidden, "unread": sess.unread()}
			if s.temporaryIDs[id] {
				f["temporary"] = true
			}
			flags[id] = f
		}
	}
	return map[string]any{"flags": flags}, nil
}

// searchMessages is the hermes-android plugin's search_messages: what was said in any thread, as
// Hermes' full-text search answers it, matches between >>> and <<<. Here every word must appear,
// case-insensitively, in a user or assistant message.
func (s *Server) searchMessages(params []byte) (any, *rpcError) {
	var p struct {
		Query  string `json:"query"`
		Limit  int    `json:"limit"`
		Offset int    `json:"offset"`
	}
	if e := decode(params, []string{"query", "limit", "offset"}, &p); e != nil {
		return nil, e
	}
	if p.Limit == 0 {
		p.Limit = 20
	}
	words := strings.Fields(strings.ToLower(p.Query))
	s.mu.Lock()
	defer s.mu.Unlock()
	hits := []map[string]any{}
	for _, id := range s.order {
		sess := s.sessions[id]
		if sess == nil || sess.deleted {
			continue
		}
		for _, m := range sess.messages {
			if m.Role != "user" && m.Role != "assistant" {
				continue
			}
			lower := strings.ToLower(m.Content)
			all := len(words) > 0
			for _, w := range words {
				all = all && strings.Contains(lower, w)
			}
			if !all {
				continue
			}
			snippet := m.Content
			for _, w := range words {
				if i := strings.Index(strings.ToLower(snippet), w); i >= 0 {
					snippet = snippet[:i] + ">>>" + snippet[i:i+len(w)] + "<<<" + snippet[i+len(w):]
				}
			}
			hits = append(hits, map[string]any{"row_id": m.RowID, "session_id": sess.id, "title": sess.title, "role": m.Role,
				"snippet": snippet, "timestamp": m.Timestamp, "source": sess.source})
		}
	}
	if p.Offset > len(hits) {
		p.Offset = len(hits)
	}
	hits = hits[p.Offset:]
	if len(hits) > p.Limit {
		hits = hits[:p.Limit]
	}
	return map[string]any{"hits": hits}, nil
}

// kanbanBoard is the hermes-android plugin's kanban: one board, its columns and tasks, as Hermes'
// kanban_db lists them. The fake keeps a fixed board.
func kanbanBoard(params []byte) (any, *rpcError) {
	var p struct {
		Board string `json:"board"`
	}
	if e := decode(params, []string{"board"}, &p); e != nil {
		return nil, e
	}
	if p.Board != "" && p.Board != "default" {
		return map[string]any{"error": "there's no board '" + p.Board + "'"}, nil
	}
	cols := []map[string]any{}
	for _, c := range [][2]string{{"triage", "Triage"}, {"todo", "Todo"}, {"scheduled", "Scheduled"}, {"ready", "Ready"},
		{"running", "Running"}, {"blocked", "Blocked"}, {"review", "Review"}, {"done", "Done"}} {
		cols = append(cols, map[string]any{"key": c[0], "label": c[1]})
	}
	now := time.Now().Unix()
	task := func(id, title, body, status string, priority int, ago int64, result string) map[string]any {
		return map[string]any{"id": id, "title": title, "body": body, "status": status, "assignee": "default", "priority": priority,
			"created_at": now - ago, "result": result, "error": "", "block_kind": "", "session_id": ""}
	}
	blocked := task("t_3", "Book the plumber", "Ask which day suits.", "blocked", 0, 7200, "")
	blocked["block_kind"] = "needs_input"
	return map[string]any{
		"boards": []map[string]any{{"slug": "default", "name": "Default", "icon": ""}},
		"board":  "default", "columns": cols,
		"tasks": []map[string]any{
			task("t_1", "Water the tomatoes", "Every **morning** before 9.", "running", 2, 600, ""),
			task("t_2", "Order seeds", "", "ready", 1, 3600, ""),
			blocked,
			task("t_4", "Plan the garden", "", "done", 0, 86400, "Beds mapped; see the sketch."),
		},
	}, nil
}
