package fakegateway

import (
	"encoding/json"
	"regexp"
	"sort"
	"strings"
	"time"
)

// Projects ("folders" on the phone), as tui_gateway/methods_projects.py serves them from projects.db.
// Membership is the session's project_id column: nil means folder inference (no folders here, so
// Home), "" means detached (Home), anything else names a project (tui_gateway/project_tree.py:493-503).

const (
	errNoProject  = 5062 // the id resolves to nothing
	errProjectArg = 5063 // invalid argument
)

type project struct {
	id, slug, name, description, icon, color string
	createdAt                                int64
	archived, deleted                        bool
}

func (p *project) info() map[string]any {
	return map[string]any{
		"id": p.id, "slug": p.slug, "name": p.name, "description": nullable(p.description),
		"icon": nullable(p.icon), "color": nullable(p.color), "board_slug": nil, "primary_path": nil,
		"archived": p.archived, "created_at": p.createdAt, "folders": []any{},
	}
}

var slugUnsafe = regexp.MustCompile(`[^a-z0-9]+`)

func (s *Server) projectLocked(id string) (*project, *rpcError) {
	for _, p := range s.projects {
		if p.id == id && !p.deleted {
			return p, nil
		}
	}
	return nil, &rpcError{Code: errNoProject, Message: "project not found: " + id}
}

func (s *Server) projectsPayloadLocked() map[string]any {
	list := []any{}
	for _, p := range s.projects {
		if !p.deleted {
			list = append(list, p.info())
		}
	}
	return map[string]any{"projects": list, "active_id": nil}
}

// projectsChangedLocked is the change watcher's broadcast when projects.db moves.
func (s *Server) projectsChangedLocked() {
	s.projectSeq++
	s.broadcastLocked("projects.changed", map[string]any{"profiles": []string{"default"},
		"profile_seqs": map[string]any{"default": s.projectSeq}})
}

// sessionsChangedLocked is the change watcher's broadcast when state.db rows move.
func (s *Server) sessionsChangedLocked(ids ...string) {
	s.sessionSeq++
	s.broadcastLocked("sessions.changed", map[string]any{"profiles": []string{"default"},
		"changes": []any{map[string]any{"profile": "default", "seq": s.sessionSeq, "session_ids": ids}}})
}

func (s *Server) projectMethod(method string, params json.RawMessage) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	switch method {
	case "projects.list":
		if e := decode(params, []string{"profile"}, &struct{}{}); e != nil {
			return nil, e
		}
		return s.projectsPayloadLocked(), nil
	case "projects.get":
		var p struct {
			ID string `json:"id"`
		}
		if e := decode(params, []string{"profile", "id"}, &p); e != nil {
			return nil, e
		}
		pr, e := s.projectLocked(p.ID)
		if e != nil {
			return nil, e
		}
		return map[string]any{"project": pr.info()}, nil
	case "projects.create":
		var p struct {
			Name, Description, Icon, Color string
		}
		if e := decode(params, []string{"profile", "name", "folders", "slug", "primary_path", "description", "icon", "color", "board_slug", "use"}, &p); e != nil {
			return nil, e
		}
		if strings.TrimSpace(p.Name) == "" {
			return nil, &rpcError{Code: errProjectArg, Message: "name is required"}
		}
		slug := strings.Trim(slugUnsafe.ReplaceAllString(strings.ToLower(p.Name), "-"), "-")
		pr := &project{id: "p_" + randomHex(4), slug: slug, name: strings.TrimSpace(p.Name), description: p.Description,
			icon: p.Icon, color: p.Color, createdAt: time.Now().Unix()}
		s.projects = append(s.projects, pr)
		s.projectsChangedLocked()
		return map[string]any{"project": pr.info()}, nil
	case "projects.update":
		var p struct {
			ID                             string
			Name, Description, Icon, Color *string
		}
		if e := decode(params, []string{"profile", "id", "name", "description", "icon", "color", "board_slug"}, &p); e != nil {
			return nil, e
		}
		pr, e := s.projectLocked(p.ID)
		if e != nil {
			return nil, e
		}
		if p.Name != nil {
			if strings.TrimSpace(*p.Name) == "" {
				return nil, &rpcError{Code: errProjectArg, Message: "name can't be empty"}
			}
			pr.name = strings.TrimSpace(*p.Name)
		}
		for dst, src := range map[*string]*string{&pr.description: p.Description, &pr.icon: p.Icon, &pr.color: p.Color} {
			if src != nil {
				*dst = *src // "" clears
			}
		}
		s.projectsChangedLocked()
		return map[string]any{"project": pr.info()}, nil
	case "projects.archive", "projects.delete":
		var p struct {
			ID      string
			Restore bool
		}
		if e := decode(params, []string{"profile", "id", "restore"}, &p); e != nil {
			return nil, e
		}
		pr, e := s.projectLocked(p.ID)
		if e != nil {
			return nil, e
		}
		if method == "projects.delete" {
			pr.deleted = true
		} else {
			pr.archived = !p.Restore
		}
		s.projectsChangedLocked()
		return s.projectsPayloadLocked(), nil
	case "projects.tree":
		var p struct {
			PreviewLimit int `json:"preview_limit"`
		}
		if e := decode(params, []string{"profile", "preview_limit", "session_limit", "per_project_limit", "pinned_ids"}, &p); e != nil {
			return nil, e
		}
		// Hermes: int(preview_limit or 3), no cap (tui_gateway/methods_config.py).
		preview := p.PreviewLimit
		if preview == 0 {
			preview = 3
		}
		nodes := []any{}
		for _, pr := range s.projects {
			if !pr.deleted && !pr.archived {
				nodes = append(nodes, s.projectNodeLocked(pr.id, false, preview))
			}
		}
		nodes = append(nodes, s.projectNodeLocked("", false, preview))
		return map[string]any{"projects": nodes, "active_id": nil, "scoped_session_ids": []string{}}, nil
	case "projects.project_sessions":
		var p struct {
			ProjectID string `json:"project_id"`
		}
		if e := decode(params, []string{"profile", "project_id", "session_limit", "limit", "cursor", "pinned_ids"}, &p); e != nil {
			return nil, e
		}
		if p.ProjectID != noProjectID {
			if _, e := s.projectLocked(p.ProjectID); e != nil {
				return map[string]any{"project": nil}, nil
			}
		}
		id := p.ProjectID
		if id == noProjectID {
			id = ""
		}
		return map[string]any{"project": s.projectNodeLocked(id, true, 3)}, nil
	}
	return nil, unknownMethod(method)
}

// noProjectID is the synthetic Home bucket's id (tui_gateway/project_tree.py:29-31).
const noProjectID = "__no_project__"

// projectNodeLocked builds a ProjectTreeNode for project id ("" for Home); hydrate fills the lane.
func (s *Server) projectNodeLocked(id string, hydrate bool, previewLimit int) map[string]any {
	var members []*session
	for _, sid := range s.order {
		sess := s.sessions[sid]
		if sess.deleted || sess.archived || sess.source == "matrix" {
			continue
		}
		if s.projectOfLocked(sess) == id {
			members = append(members, sess)
		}
	}
	sort.SliceStable(members, func(i, j int) bool { return members[i].lastActive > members[j].lastActive })
	ids, rows := []string{}, []any{}
	var last float64
	for _, sess := range members {
		ids = append(ids, sess.id)
		rows = append(rows, treeRow(sess))
		last = max(last, sess.lastActive)
	}
	preview := rows[:max(0, min(previewLimit, len(rows)))]
	node := map[string]any{
		"id": id, "label": "Home", "path": nil, "color": nil, "icon": nil, "isAuto": false, "isNoProject": id == "",
		"sessionCount": len(members), "lastActive": last, "totalTokens": 0, "totalCostUsd": 0.0,
		"repos": []any{}, "previewSessions": preview, "sessionIds": ids,
	}
	if id == "" {
		node["id"] = noProjectID
	} else if pr, _ := s.projectLocked(id); pr != nil {
		node["label"], node["color"], node["icon"], node["folders"] = pr.name, nullable(pr.color), nullable(pr.icon), []string{}
	}
	if hydrate {
		node["repos"] = []any{map[string]any{"id": "default", "label": node["label"], "path": nil, "sessionCount": len(members),
			"groups": []any{map[string]any{"id": "main", "label": "main", "path": nil, "isMain": true, "isKanban": false,
				"isGit": false, "sessions": rows, "sessionCount": len(members)}}}}
		node["hasMore"], node["nextCursor"] = false, nil
	}
	return node
}

// projectOfLocked is the project a session is filed in: its project_id if that names a live,
// unarchived project, else Home (no folders to infer from in the fake).
func (s *Server) projectOfLocked(sess *session) string {
	if sess.projectID == nil || *sess.projectID == "" {
		return ""
	}
	if pr, _ := s.projectLocked(*sess.projectID); pr != nil && !pr.archived {
		return pr.id
	}
	return ""
}

// treeRow is methods_projects._project_tree_row.
func treeRow(sess *session) map[string]any {
	var pid any
	if sess.projectID != nil {
		pid = *sess.projectID
	}
	return map[string]any{
		"id": sess.id, "title": nullable(sess.title), "preview": nullable(firstUserText(sess)),
		"started_at": sess.startedAt, "ended_at": nil, "last_active": sess.lastActive, "source": sess.source,
		"archived": false, "pinned": sess.pinned, "message_count": len(sess.messages), "tool_call_count": 0,
		"input_tokens": 0, "output_tokens": 0, "actual_cost_usd": nil, "estimated_cost_usd": nil, "model": "fake-model",
		"is_active": false, "cwd": nil, "git_branch": nil, "git_repo_root": nil, "project_id": pid,
	}
}

// sidebarLocked applies session.mutate sidebar's project_membership
// (persistence/authority/runtime.py:284-346; gateway/session_mutations.py:266-275).
func (s *Server) sidebarLocked(sess *session, payload json.RawMessage) (map[string]any, *rpcError) {
	var p struct {
		Membership *struct {
			State     string `json:"state"`
			ProjectID string `json:"project_id"`
		} `json:"project_membership"`
		Pinned *bool `json:"pinned"`
		Hidden *bool `json:"hidden"`
		Unread *bool `json:"unread"`
	}
	if err := json.Unmarshal(payload, &p); err != nil || (p.Membership == nil && p.Pinned == nil && p.Hidden == nil && p.Unread == nil) {
		return nil, refusal("invalid_params", map[string]any{"fields": []string{"payload"}})
	}
	if p.Membership == nil {
		// The row's flags (persistence/sqlite/authority/_mutation.py): unread writes the
		// last_read_at watermark, 0 for unread and now for read.
		out := map[string]any{}
		if p.Pinned != nil {
			sess.pinned, out["pinned"] = *p.Pinned, *p.Pinned
		}
		if p.Hidden != nil {
			sess.hidden, out["hidden"] = *p.Hidden, *p.Hidden
		}
		if p.Unread != nil {
			at := float64(time.Now().UnixMilli()) / 1000
			if *p.Unread {
				at = 0
			}
			sess.readAt, out["unread"] = &at, *p.Unread
		}
		sess.revision++
		s.sessionsChangedLocked(sess.id)
		return out, nil
	}
	m := p.Membership
	var stored *string
	switch m.State {
	case "assigned":
		pr, _ := s.projectLocked(m.ProjectID)
		if pr == nil || pr.archived {
			return nil, refusal("invalid_project", nil)
		}
		stored = &pr.id
	case "detached":
		empty := ""
		stored = &empty
	case "auto":
	default:
		return nil, refusal("invalid_params", map[string]any{"fields": []string{"payload.project_membership.state"}})
	}
	sess.projectID = stored
	sess.revision++
	s.sessionsChangedLocked(sess.id)
	wire := map[string]any{"state": m.State}
	if m.State == "assigned" {
		wire["project_id"] = *stored
	}
	var pid any
	if stored != nil {
		pid = *stored
	}
	return map[string]any{"project_membership": wire, "project_id": pid}, nil
}

// oneshot stands in for a model asked to pick a folder: the first live project whose name appears
// in the input, else "none". Real Hermes sends instructions and input to the model with no tools.
func (s *Server) oneshot(_, input string) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	lower := strings.ToLower(input)
	for _, p := range s.projects {
		if !p.deleted && !p.archived && strings.Contains(lower, strings.ToLower(p.name)) {
			return p.name
		}
	}
	return "none"
}
