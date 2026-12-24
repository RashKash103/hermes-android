package fakegateway

import (
	"encoding/json"
	"fmt"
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
	s.seedCronLocked()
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
			"prompt_preview": preview(morningBrief), "deliver": "origin",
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
		{"job_id": "j1k2l3", "name": "Dentist reminder", "schedule": "once at " + now.Add(26*time.Hour).Format("2006-01-02 15:04"), "repeat": "once",
			"prompt_preview": preview(dentist), "deliver": "origin",
			"next_run_at": at(26 * time.Hour), "last_run_at": nil, "last_status": nil, "enabled": true, "state": "scheduled", "skills": []string{}},
		{"job_id": "m4n5o6", "name": "Check the parcel", "schedule": "once in 2h", "repeat": "1/1",
			"prompt_preview": preview("Check whether the parcel arrived and tell me."), "deliver": "origin",
			"next_run_at": nil, "last_run_at": at(-5 * time.Hour), "last_status": "ok", "enabled": false, "state": "completed", "skills": []string{}},
	}
}

const (
	morningBrief = "Summarize my calendar, the weather and anything that needs me today. Start with what's first, " +
		"then anything I have to prepare for: documents to read, people to reply to, things to bring. " +
		"If it's going to rain after 4pm, say so. Keep it under ten lines, and stay silent if there's nothing."
	dentist = "Remind me about the dentist at 14:30, and that I need to bring the insurance card."
)

// preview is a prompt as _format_job sends it: its first 100 characters.
func preview(prompt string) string {
	if len(prompt) > 100 {
		return prompt[:100] + "..."
	}
	return prompt
}

// fullPrompts are the sample jobs' whole instructions, which only cron_jobs sends.
var fullPrompts = map[string]string{
	"a1b2c3": morningBrief,
	"d4e5f6": "Research date changes for my tracked releases.",
	"g7h8i9": "Review the week's threads and suggest what to follow up on.",
	"j1k2l3": dentist,
	"m4n5o6": "Check whether the parcel arrived and tell me.",
}

// cronJobs is plugin.hermes-android.cron_jobs: each job's whole instruction and whether it runs once.
func (s *Server) cronJobs() (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.seedCronLocked()
	out := map[string]any{}
	for _, j := range s.cron {
		id, _ := j["job_id"].(string)
		r, _ := j["repeat"].(string)
		out[id] = map[string]any{"prompt": fullPrompts[id], "once": r == "once" || r == "1/1"}
	}
	return map[string]any{"jobs": out}, nil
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

// seedCronLocked makes the sample jobs and their past runs, once: a run is a session of source
// cron holding the job's prompt and the reply, as Hermes' scheduler writes it.
func (s *Server) seedCronLocked() {
	if s.cron != nil {
		return
	}
	now := time.Now()
	s.cron = sampleJobs(now)
	s.cronRuns = map[string][]string{}
	runs := []struct {
		job, name, prompt, reply string
		ago                      time.Duration
	}{
		{"a1b2c3", "Morning brief", morningBrief,
			"**Today**\n\n- 10:00 Design review\n- 14:30 Dentist\n\nRain after 4pm: take a coat.", 58 * time.Hour},
		{"a1b2c3", "Morning brief", morningBrief, "[SILENT]", 34 * time.Hour},
		{"a1b2c3", "Morning brief", morningBrief,
			"**Today**\n\n- 09:00 Standup\n\nClear skies, 18°.", 10 * time.Hour},
		{"d4e5f6", "Release check", "Research date changes for my tracked releases.", "[SILENT]", 30 * time.Hour},
	}
	for i, r := range runs {
		sess := s.newSessionLocked("cron", r.name)
		// Hermes' legacy run ids name the job: cron_<job>_<when>. Fixed here, so a test can open one.
		delete(s.sessions, sess.id)
		s.order = s.order[:len(s.order)-1]
		sess.id = fmt.Sprintf("cron_%s_%d", r.job, i)
		s.sessions[sess.id] = sess
		s.order = append(s.order, sess.id)
		sess.appendMessage("user", r.prompt)
		sess.appendMessage("assistant", r.reply)
		at := float64(now.Add(-r.ago).UnixMilli()) / 1000
		sess.startedAt, sess.lastActive = at, at+20
		s.cronRuns[r.job] = append(s.cronRuns[r.job], sess.id)
	}
}

// cronRunOf is plugin.hermes-android.cron_run_of: the job a session is a run of, if any.
func (s *Server) cronRunOf(params json.RawMessage) (any, *rpcError) {
	var p struct {
		SessionID string `json:"session_id"`
	}
	if e := decode(params, []string{"session_id"}, &p); e != nil {
		return nil, e
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.seedCronLocked()
	for job, ids := range s.cronRuns {
		for _, id := range ids {
			if id == p.SessionID {
				return map[string]any{"job_id": job, "execution_id": nil}, nil
			}
		}
	}
	return map[string]any{"job_id": nil, "execution_id": nil}, nil
}

// cronRunsOf is plugin.hermes-android.cron_runs: a job's runs, newest first.
func (s *Server) cronRunsOf(params json.RawMessage) (any, *rpcError) {
	var p struct {
		JobID  string `json:"job_id"`
		Limit  int    `json:"limit"`
		Offset int    `json:"offset"`
	}
	if e := decode(params, []string{"job_id", "limit", "offset"}, &p); e != nil {
		return nil, e
	}
	if p.Limit <= 0 {
		p.Limit = 20
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.seedCronLocked()
	ids := s.cronRuns[p.JobID]
	runs := []map[string]any{}
	for i := len(ids) - 1 - p.Offset; i >= 0 && len(runs) < p.Limit; i-- {
		sess := s.sessions[ids[i]]
		if sess == nil || sess.deleted {
			continue
		}
		runs = append(runs, map[string]any{"session_id": sess.id, "started_at": sess.startedAt,
			"ended_at": sess.lastActive, "execution_id": nil})
	}
	return map[string]any{"runs": runs, "more": len(ids)-p.Offset > p.Limit}, nil
}
