package fakegateway

import (
	"encoding/json"
	"time"
)

// cronManage is cron.manage (tui_gateway/methods_tools.py) over a few sample jobs, in the shape of
// cron/job_args.py _format_job: list (paused ones only with include_disabled), pause, resume,
// remove. Each change broadcasts cron.changed, as the gateway's file watcher does.
func (s *Server) cronManage(params json.RawMessage) (any, *rpcError) {
	var p struct {
		Action          string `json:"action"`
		Name            string `json:"name"`
		IncludeDisabled bool   `json:"include_disabled"`
	}
	if e := decode(params, []string{"action", "name", "include_disabled", "profile", "schedule", "prompt", "repeat", "continuity", "deliver"}, &p); e != nil {
		return nil, e
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.cron == nil {
		s.cron = sampleJobs(time.Now())
	}
	switch p.Action {
	case "", "list":
		jobs := []map[string]any{}
		for _, j := range s.cron {
			if p.IncludeDisabled || j["enabled"] == true {
				jobs = append(jobs, j)
			}
		}
		return map[string]any{"success": true, "count": len(jobs), "jobs": jobs}, nil
	case "pause", "resume", "remove":
		for i, j := range s.cron {
			if j["job_id"] != p.Name && j["name"] != p.Name {
				continue
			}
			switch p.Action {
			case "pause":
				j["enabled"], j["state"], j["paused_at"] = false, "paused", time.Now().Format(time.RFC3339)
			case "resume":
				j["enabled"], j["state"], j["paused_at"] = true, "scheduled", nil
			default:
				s.cron = append(s.cron[:i], s.cron[i+1:]...)
			}
			s.broadcastLocked("cron.changed", map[string]any{})
			return map[string]any{"success": true, "job": j}, nil
		}
		return map[string]any{"success": false, "error": "Job '" + p.Name + "' not found"}, nil
	}
	return nil, &rpcError{Code: 4016, Message: "unknown cron action: " + p.Action}
}

func sampleJobs(now time.Time) []map[string]any {
	at := func(d time.Duration) string { return now.Add(d).Format(time.RFC3339) }
	return []map[string]any{
		{"job_id": "a1b2c3", "name": "Morning brief", "schedule": "every day at 08:00", "repeat": "forever",
			"prompt_preview": "Summarize my calendar, the weather and anything that needs me today.", "deliver": "origin",
			"next_run_at": at(14 * time.Hour), "last_run_at": at(-10 * time.Hour), "last_status": "ok",
			"enabled": true, "state": "scheduled", "skills": []string{}},
		{"job_id": "d4e5f6", "name": "Release check", "schedule": "Mon, Thu at 10:00", "repeat": "forever",
			"prompt_preview": "Research date changes for my tracked releases.", "deliver": "origin",
			"skills": []string{"release-tracker"}, "next_run_at": at(50 * time.Hour), "last_run_at": at(-30 * time.Hour),
			"last_status": "error", "last_error": "web_search: rate limited", "enabled": true, "state": "scheduled"},
		{"job_id": "g7h8i9", "name": "Weekly review", "schedule": "Sun at 18:00", "repeat": "forever",
			"prompt_preview": "Review the week's threads and suggest what to follow up on.", "deliver": "origin",
			"next_run_at": nil, "last_run_at": nil, "last_status": nil, "enabled": false, "state": "paused",
			"paused_at": at(-72 * time.Hour), "skills": []string{}},
	}
}

// btw is prompt.btw: it replies with the task id at once, and the answer comes a moment later as
// btw.complete, as tui_gateway's _spawn_side_agent does.
func (s *Server) btw(id, text string) (any, *rpcError) {
	if text == "" {
		return nil, &rpcError{Code: 4012, Message: "text required"}
	}
	s.mu.Lock()
	sess := s.sessions[id]
	s.mu.Unlock()
	if sess == nil {
		return nil, refusal("not_found", nil)
	}
	task := "btw_" + randomHex(3)
	go func() {
		time.Sleep(1500 * time.Millisecond)
		s.publish(sess, "btw.complete", map[string]any{"task_id": task, "question": text,
			"text": "On the side: you asked \"" + text + "\". The main thread carries on."})
	}()
	return map[string]any{"task_id": task}, nil
}
