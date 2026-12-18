package fakegateway

import (
	"context"
	"time"
)

// demoEvents sends every event a phone can receive, in the order a real run
// would, with payloads shaped by the vendored contract
// (contract/upstream/hermes/gateway-contract.openrpc.json). It is the
// "/events" keyword: a way to see every card on a device, and the corpus the
// schema test checks. Returns false if the turn was interrupted.
func (s *Server) demoEvents(ctx context.Context, sess *session, turnID string, userRow int64, delay time.Duration) bool {
	step := func() bool {
		select {
		case <-ctx.Done():
			return false
		case <-time.After(delay * 3):
			return true
		}
	}
	type ev struct {
		typ     string
		payload map[string]any
	}
	label := map[string]any{"kind": "connector", "app": "GitHub", "action": "upload asset", "emoji": "🐙", "text": "GitHub · upload asset", "name": "github"}
	subagent := func(id, parent string, index int, extra map[string]any) map[string]any {
		p := map[string]any{"subagent_id": id, "goal": map[string]string{"a": "Check the changelog", "b": "Run the tests", "b1": "Fix the flaky test"}[id],
			"task_index": index, "task_count": 2, "delegation_id": "del_1"}
		if parent != "" {
			p["parent_id"], p["task_count"], p["depth"] = parent, 1, 1
		}
		for k, v := range extra {
			p[k] = v
		}
		return p
	}
	now := float64(time.Now().Unix())
	todos := func(rev int, statuses ...string) map[string]any {
		names := []string{"Bump the version", "Run the test suite", "Write release notes"}
		items := []map[string]any{}
		for i, st := range statuses {
			items = append(items, map[string]any{"id": string(rune('1' + i)), "content": names[i], "status": st})
		}
		return map[string]any{"todos": items, "revision": rev}
	}
	target := func(name, state string) map[string]any {
		return map[string]any{"name": name, "kind": "connector", "action": "connect", "state": state,
			"instructions": "Sign in so Hermes can open pull requests.", "connect_url": "https://github.com/login"}
	}
	events := []ev{
		{"agent.step", map[string]any{"iteration": 1}},
		{"thinking.delta", map[string]any{"text": "Waiting for the provider"}},
		{"thinking.delta", map[string]any{"text": ""}},
		{"reasoning.available", map[string]any{"text": "Bump, test, tag, then publish; check the changelog first."}},
		{"status.update", map[string]any{"kind": "goal", "text": "Planning the release"}},
		{"session.control.update", map[string]any{"control": map[string]any{
			"goal": map[string]any{"title": "Ship 1.2 today", "status": "active", "turns_used": 1, "max_turns": 20,
				"contract": map[string]any{}, "subgoals": []string{"Tests pass"}, "gates": []any{}},
			"loop": nil,
			"heartbeat": map[string]any{"prompt": "check CI", "status": "active", "interval_seconds": 900,
				"created_at": now, "last_fired_at": now, "fire_count": 0},
			"revision": "r1", "updated_at": now,
		}}},
		{"todo.updated", todos(1, "in_progress", "pending", "pending")},
		{"message.delta", map[string]any{"text": "Starting the release.", "turn_id": turnID, "segment": 0, "offset": 0}},
		{"message.delta", map[string]any{"text": nil, "turn_id": turnID, "segment": 0}},
		{"message.interim", map[string]any{"text": "Starting the release.", "already_streamed": true, "turn_id": turnID, "segment": 0}},
		{"tool.generating", map[string]any{"name": "github_upload"}},
		{"tool.start", map[string]any{"tool_id": "call_up", "name": "github_upload", "context": "Uploading release assets",
			"tool_call_id": "call_up", "tool_name": "github_upload", "args": map[string]any{"file": "app-release.apk"}, "labels": []any{label}}},
		{"tool.progress", map[string]any{"tool_id": "call_up", "name": "github_upload", "progress": 1, "total": 4, "message": "app-release.apk"}},
		{"tool.progress", map[string]any{"tool_id": "call_up", "name": "github_upload", "progress": 3, "total": 4, "message": "app-release.apk"}},
		{"tool.output_risk", map[string]any{"tool_id": "call_up", "name": "github_upload", "risk": "low", "findings": []string{}, "redacted": false}},
		{"tool.complete", map[string]any{"tool_id": "call_up", "name": "github_upload", "tool_call_id": "call_up", "tool_name": "github_upload",
			"args": map[string]any{"file": "app-release.apk"}, "is_error": false, "result": "uploaded 1 asset", "duration_s": 2.4, "labels": []any{label}}},
		{"tool.start", map[string]any{"tool_id": "call_patch", "name": "patch", "context": "CHANGELOG.md",
			"tool_call_id": "call_patch", "tool_name": "patch", "args": map[string]any{"path": "CHANGELOG.md"}}},
		{"tool.complete", map[string]any{"tool_id": "call_patch", "name": "patch", "tool_call_id": "call_patch", "tool_name": "patch",
			"args": map[string]any{"path": "CHANGELOG.md"}, "is_error": false, "result": "applied", "duration_s": 0.1,
			"inline_diff": "--- a/CHANGELOG.md\n+++ b/CHANGELOG.md\n@@ -1,2 +1,3 @@\n # Changelog\n+## 1.2\n-## Unreleased",
			"todos":       todos(2, "completed", "in_progress", "pending")["todos"], "revision": 2}},
		{"todo.updated", todos(2, "completed", "in_progress", "pending")},
		{"subagent.spawn_requested", subagent("a", "", 0, nil)},
		{"subagent.spawn_requested", subagent("b", "", 1, nil)},
		{"subagent.start", subagent("a", "", 0, map[string]any{"model": "fake-model"})},
		{"subagent.start", subagent("b", "", 1, map[string]any{"model": "fake-model"})},
		{"subagent.thinking", subagent("a", "", 0, map[string]any{"text": "Compare merged PRs with the changelog."})},
		{"subagent.tool", subagent("a", "", 0, map[string]any{"tool_name": "read_file", "tool_preview": "CHANGELOG.md"})},
		{"subagent.progress", subagent("b", "", 1, map[string]any{"text": "42 tests passed"})},
		{"subagent.start", subagent("b1", "b", 0, map[string]any{"model": "fake-model"})},
		{"subagent.complete", subagent("b1", "b", 0, map[string]any{"status": "completed", "summary": "Retried; it passes.", "duration_seconds": 3.1})},
		{"subagent.complete", subagent("a", "", 0, map[string]any{"status": "completed", "summary": "All 14 PRs are listed.", "duration_seconds": 5.2,
			"input_tokens": 1200, "output_tokens": 300, "files_read": []string{"CHANGELOG.md"}, "files_written": []string{}})},
		{"subagent.complete", subagent("b", "", 1, map[string]any{"status": "failed", "summary": "One test still fails.", "duration_seconds": 9.0})},
		{"moa.progress", map[string]any{"label": "Reference models", "refs_done": 0, "refs_total": 2}},
		{"moa.reference", map[string]any{"label": "fake-model", "text": "Ship it; the failure is flaky.", "index": 0, "count": 2}},
		{"moa.reference", map[string]any{"label": "other/mini", "text": "Hold until the test is fixed.", "index": 1, "count": 2}},
		{"moa.phase", map[string]any{"phase": "aggregator", "refs_done": 2, "refs_total": 2}},
		{"moa.aggregating", map[string]any{"aggregator": "fake-model-large"}},
		{"connection.request", map[string]any{"op_id": "op_demo", "seq": 1, "deadline_at": now + 600, "timeout_seconds": 600,
			"targets": []any{target("github", "pending")}, "tool_call_id": "call_conn"}},
		{"connection.update", map[string]any{"op_id": "op_demo", "seq": 2, "deadline_at": now + 600, "settled": false,
			"targets": []any{target("github", "initiated")}, "owner": map[string]any{"type": "session", "session_id": sess.id},
			"target": "github", "from": "pending", "to": "initiated", "actor": "user"}},
		{"plugin.card", map[string]any{"plugin_id": "release-notes", "card_id": "rn-1",
			"text": "**Release notes drafted.** 14 changes, 2 fixes."}},
		{"plugin.release-notes.progress", map[string]any{"card_id": "rn-1", "state": "drafted"}},
		{"preview.open", map[string]any{"url": "https://example.com/releases/1.2", "label": "Release page"}},
		{"preview.open", map[string]any{"url": "http://localhost:4173", "label": "Docs preview"}},
		{"preview.close", map[string]any{"url": "http://localhost:4173"}},
		{"agent.terminal.output", map[string]any{"process_id": "proc_1", "chunk": "> gradle test\n"}},
		{"agent.terminal.output", map[string]any{"process_id": "proc_1", "chunk": "BUILD SUCCESSFUL in 41s\n"}},
		{"terminal.close", map[string]any{"process_id": "proc_1"}},
		{"agent.print", map[string]any{"text": "Tagged v1.2.0"}},
		{"status.update", map[string]any{"kind": "warn", "text": "Rate limited; retrying in 2s"}},
		{"status.update", map[string]any{"kind": "fallback", "text": "Switched to other/mini while fake-model recovers"}},
		{"status.update", map[string]any{"kind": "compacting", "text": "Compacting the conversation…"}},
		{"status.update", map[string]any{"kind": "compacted", "text": "Compacted 40 messages"}},
		{"notification.show", map[string]any{"text": "Release 1.2 is building", "level": "info", "kind": "sticky", "key": "build"}},
		{"notification.show", map[string]any{"text": "Tag pushed", "level": "success", "kind": "ttl", "ttl_ms": 4000, "key": "tag"}},
		{"notification.clear", map[string]any{"key": "build"}},
		{"session.usage", map[string]any{"usage": map[string]any{"model": "fake-model", "input": 42000, "output": 3100, "total": 45100,
			"calls": 9, "context_used": 45100, "context_max": 128000, "context_percent": 35, "cache_hit_pct": 62, "cost_usd": 0.42}}},
		{"session.info", map[string]any{"cwd": "/home/hermes/app", "branch": "release/1.2"}},
		{"review.summary", map[string]any{"text": "Memory updated: release steps"}},
		{"btw.complete", map[string]any{"task_id": "btw_1", "question": "What's the date?", "text": "It's release day."}},
		{"background.complete", map[string]any{"task_id": "bg_1", "text": "The nightly build is green.", "question": nil}},
		{"message.reaction", map[string]any{"row_id": userRow, "role": "user", "reactions": []any{map[string]any{"emoji": "🚀", "author": "agent", "at": now}}}},
		{"reaction", map[string]any{"kind": "vibe"}},
		{"notice", map[string]any{"message": "This is a demo of every event."}},
		{"pane.reveal", map[string]any{"pane": "chat"}},
		{"todo.updated", todos(3, "completed", "completed", "completed")},
	}
	for _, e := range events {
		if !step() {
			return false
		}
		s.publish(sess, e.typ, e.payload)
	}
	s.mu.Lock()
	s.broadcastLocked("skin.changed", map[string]any{"name": "ares", "colors": map[string]any{"banner_title": "#C0392B"},
		"dark_colors": map[string]any{"banner_title": "#FF8A80"}})
	s.broadcastLocked("cron.changed", map[string]any{})
	s.broadcastLocked("skills.changed", map[string]any{})
	s.broadcastLocked("display.status", map[string]any{"profile": "default", "profile_key": "default", "supported": true, "installed": true,
		"missing": []string{}, "running": true, "geometry": "1280x800", "placement": "virtual",
		"lease": map[string]any{"holder": "agent", "since": now, "epoch": 1}})
	s.mu.Unlock()
	return true
}

// broadcastLocked sends a global event (no session, no sequence) to every client.
func (s *Server) broadcastLocked(typ string, payload map[string]any) {
	frame := map[string]any{"jsonrpc": "2.0", "method": "event", "params": map[string]any{"type": typ, "session_id": "", "payload": payload}}
	s.broadcasts = append(s.broadcasts, frame["params"].(map[string]any))
	for c := range s.conns {
		c.send(frame)
	}
}
