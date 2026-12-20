package fakegateway

import "sort"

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
