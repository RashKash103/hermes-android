package fakegateway

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

// artifactDemo is a reply with one block of each kind the app shows rendered ("/artifacts").
const artifactDemo = "\n\nHere is the plan as a diagram:\n\n" +
	"```mermaid\n" +
	"flowchart LR\n" +
	"  A[Seeds] --> B[Seedlings]\n" +
	"  B --> C{Frost over?}\n" +
	"  C -- yes --> D[Plant out]\n" +
	"  C -- no --> B\n" +
	"```\n\n" +
	"Expected harvest by month:\n\n" +
	"```vega-lite\n" +
	`{"title": "Tomato harvest", "data": {"values": [` +
	`{"month": "Jul", "kg": 2}, {"month": "Aug", "kg": 9}, {"month": "Sep", "kg": 6}]},` +
	` "mark": "bar", "encoding": {"x": {"field": "month", "type": "ordinal", "sort": null},` +
	` "y": {"field": "kg", "type": "quantitative"}}}` + "\n" +
	"```\n\n" +
	"A badge:\n\n" +
	"```svg\n" +
	`<svg xmlns="http://www.w3.org/2000/svg" width="120" height="120"><title>Garden badge</title>` +
	`<circle cx="60" cy="60" r="50" fill="#4caf50"/><text x="60" y="68" font-size="24" text-anchor="middle" fill="#fff">Grow</text></svg>` + "\n" +
	"```\n\n" +
	"And a planting timer:\n\n" +
	"```html\n" +
	`<!DOCTYPE html><html><head><title>Planting timer</title></head><body>` +
	`<h1>Planting timer</h1><section><h3>Days to planting</h3><p id="d">…</p>` +
	`<label>Last frost <input type="date" value="2027-04-20"></label></section>` +
	`<p><button onclick="document.getElementById('d').textContent='Reminder set'">Remind me</button></p>` +
	`<script>document.getElementById("d").textContent = 42 + " days";` +
	`fetch("https://example.com/leak").then(() => document.body.append(" (network reached!)"), () => document.body.append(" (offline, as it should be)"));</script>` +
	`</body></html>` + "\n" +
	"```\n"

// showArtifact runs the hermes-android plugin's show_artifact tool ("/show"): a document the app
// draws from the call's arguments. The id is fixed, so a second "/show" in a thread is version 2.
func (s *Server) showArtifact(sess *session) {
	s.showArtifactCall(sess, "Garden plan", "markdown", "garden-plan",
		"# Garden plan\n\n| Bed | Crop | Sow |\n| --- | --- | --- |\n| 1 | Tomatoes | March |\n| 2 | Peppers | April |\n\n"+
			"Water every **second** morning; mulch once the soil warms.")
}

// dashboardRuns counts "/dashboard" calls, so each one is a visibly newer version.
func (s *Server) dashboardRuns() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	if a, ok := s.artifacts["pipeline-pulse"]; ok {
		return a["version"].(int) + 1
	}
	return 1
}

// showDashboard is "/dashboard": a show_artifact call with a dashboard of every section type.
func (s *Server) showDashboard(sess *session) {
	days := []string{"Dec 6", "Dec 7", "Dec 8", "Dec 9", "Dec 10", "Dec 11", "Dec 12", "Dec 13", "Dec 14", "Dec 15", "Dec 16", "Dec 17", "Dec 18", "Dec 19"}
	d := map[string]any{
		"title":    "Pipeline pulse",
		"subtitle": "main · last 14 days · 412 runs",
		"sections": []any{
			map[string]any{"type": "stats", "items": []any{
				map[string]any{"label": "Success rate", "value": fmt.Sprintf("%d%%", 90+s.dashboardRuns()), "delta": "+3.2 pts", "trend": "up"},
				map[string]any{"label": "Median run", "value": "6m 12s", "delta": "+48s", "trend": "up", "good": false},
				map[string]any{"label": "Runs", "value": "412", "delta": "−5%", "trend": "down", "tone": "neutral"},
				map[string]any{"label": "Flaky tests", "value": "7", "delta": "2 new", "trend": "up", "tone": "warning", "caption": "Quarantined: 3"},
			}},
			map[string]any{"type": "callout", "tone": "warning", "title": "Android job is the bottleneck",
				"text": "It takes 71% of total run time; D8 ran out of memory twice this week."},
			map[string]any{"type": "chart", "title": "Runs per day", "chart": "stacked", "x": days, "series": []any{
				map[string]any{"name": "Passed", "tone": "good", "values": []any{24, 31, 28, 19, 33, 35, 30, 12, 9, 29, 34, 31, 27, 22}},
				map[string]any{"name": "Failed", "tone": "bad", "values": []any{3, 2, 5, 1, 2, 4, 1, 0, 1, 6, 2, 1, 3, 2}},
				map[string]any{"name": "Cancelled", "tone": "neutral", "values": []any{1, 0, 2, 0, 1, 1, 0, 0, 0, 2, 1, 0, 1, 0}},
			}},
			map[string]any{"type": "chart", "title": "Median duration", "chart": "area", "unit": " min", "x": days, "series": []any{
				map[string]any{"name": "Android", "values": []any{5.1, 5.3, 5.2, 5.8, 6.0, 5.9, 6.4, 6.1, 6.0, 6.6, 6.3, 6.2, 6.5, 6.2}},
				map[string]any{"name": "Bridge", "values": []any{1.2, 1.1, 1.2, 1.3, 1.2, 1.2, 1.4, 1.3, 1.2, 1.3, 1.3, 1.2, 1.4, 1.3}},
			}},
			map[string]any{"type": "table", "title": "Latest runs", "columns": []any{
				map[string]any{"key": "commit", "label": "Commit", "format": "mono"},
				map[string]any{"key": "message", "label": "Message"},
				map[string]any{"key": "status", "label": "Status", "format": "status"},
				map[string]any{"key": "minutes", "label": "Minutes", "format": "bar", "max": 12},
				map[string]any{"key": "delta", "label": "vs median", "format": "delta"},
			}, "rows": []any{
				map[string]any{"commit": "2f5ceb0", "message": "Goal, loop and heartbeat controls", "status": "Running", "minutes": 4.2, "delta": -2.0},
				map[string]any{"commit": "82495d9", "message": "Satisfy staticcheck", "status": "Passed", "minutes": 1.3, "delta": -4.9},
				map[string]any{"commit": "9de4384", "message": "Close two ways around approvals", "status": "Cancelled", "minutes": 0.8, "delta": -5.4},
				map[string]any{"commit": "d38dbf1", "message": "Material look for artifacts", "status": "Passed", "minutes": 6.9, "delta": 0.7},
				map[string]any{"commit": "8d489e6", "message": "show_artifact tool", "status": "Failed", "minutes": 11.4, "delta": 5.2},
			}},
			map[string]any{"type": "progress", "title": "Coverage", "items": []any{
				map[string]any{"label": "Transcript reducer", "value": 94, "tone": "good"},
				map[string]any{"label": "Proxy policy", "value": 88, "tone": "good"},
				map[string]any{"label": "Compose UI", "value": 41, "tone": "warning"},
			}},
			map[string]any{"type": "list", "title": "Flakiest tests", "items": []any{
				map[string]any{"title": "SubagentScreenTest.opensChild", "subtitle": "Timed out waiting for idle", "meta": "4 of 30", "tone": "bad"},
				map[string]any{"title": "ApiTest.TestPushRetry", "subtitle": "Port already in use", "meta": "2 of 30", "tone": "warning"},
			}},
			map[string]any{"type": "timeline", "title": "This week", "items": []any{
				map[string]any{"time": "Dec 19, 14:02", "title": "Gradle heap raised to 4 GB", "text": "D8 out-of-memory failures stopped.", "tone": "good"},
				map[string]any{"time": "Dec 18, 09:40", "title": "Android job failed on main", "tone": "bad"},
				map[string]any{"time": "Dec 16, 17:15", "title": "Screenshot tests added to CI"},
			}},
			map[string]any{"type": "text", "title": "Notes", "markdown": "Split the **Android** job into unit and screenshot shards to bring the median under *5 minutes*."},
		},
	}
	content, _ := json.Marshal(d)
	s.showArtifactCall(sess, "Pipeline pulse", "dashboard", "pipeline-pulse", string(content))
}

// artifactRef is the hash the app pins an artifact by, as the plugin computes it.
func artifactRef(id string) string {
	sum := sha256.Sum256([]byte("tool:" + id))
	return hex.EncodeToString(sum[:])[:16]
}

// storedArtifact is plugin.hermes-android.artifact: the newest version of an id or ref.
func (s *Server) storedArtifact(id, ref string) map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	for k, a := range s.artifacts {
		if k == id || (ref != "" && artifactRef(k) == ref) {
			return a
		}
	}
	return map[string]any{"error": "not_found"}
}

// putAwayArtifact is the plugin's archive_artifact and delete_artifact.
func (s *Server) putAwayArtifact(id string, archived, remove bool) map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	a, ok := s.artifacts[id]
	switch {
	case remove:
		delete(s.artifacts, id)
		if ok {
			_ = os.Remove(filepath.Join(s.opts.Dir, "hermes-android", "artifacts", id+".json"))
		}
	case !ok:
		return map[string]any{"error": "It's already gone.", "reason": "not_found"}
	case archived:
		a["archived"] = true
	default:
		delete(a, "archived")
	}
	return map[string]any{"ok": true}
}

// showArtifactCall streams a show_artifact tool call and stores it as Hermes would.
func (s *Server) showArtifactCall(sess *session, title, kind, id, content string) {
	s.storeArtifact(id, title, kind, content, "")
	args := map[string]any{"title": title, "kind": kind, "id": id, "content": content}
	body, _ := json.Marshal(map[string]any{"artifact_id": id, "title": title, "kind": kind,
		"shown": "The user can open it in the app. Pass this artifact_id to revise it."})
	s.toolCall(sess, "show_artifact", title, args, string(body))
}

// storeArtifact keeps the newest version of an artifact, as the plugin does (or, with an owner, as
// a skill's script that keeps one does), and returns it.
func (s *Server) storeArtifact(id, title, kind, content, owner string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.artifacts == nil {
		s.artifacts = map[string]map[string]any{}
	}
	version := 1
	if old, ok := s.artifacts[id]; ok {
		version = old["version"].(int) + 1
	}
	record := map[string]any{"id": id, "ref": artifactRef(id), "title": title, "kind": kind, "content": content,
		"version": version, "updated_at": float64(time.Now().Unix())}
	if owner != "" {
		record["owner"] = owner
	}
	s.artifacts[id] = record
	s.keepFile(record)
	return version
}

// keepFile writes a record where the plugin keeps it, so a bridge sharing this HERMES_HOME serves
// it (GET /v1/artifacts).
func (s *Server) keepFile(record map[string]any) {
	dir := filepath.Join(s.opts.Dir, "hermes-android", "artifacts")
	if b, err := json.Marshal(record); err == nil && os.MkdirAll(dir, 0o700) == nil {
		_ = os.WriteFile(filepath.Join(dir, record["id"].(string)+".json"), b, 0o600)
	}
}

// toolCall publishes a finished call of a tool, with what it does while it runs, and stores it in the thread.
func (s *Server) toolCall(sess *session, name, context string, args map[string]any, body string, during ...func()) {
	s.mu.Lock()
	callID := fmt.Sprintf("call_art_%d", sess.nextRow+1)
	s.mu.Unlock()
	start := map[string]any{"tool_id": callID, "name": name, "context": context, "tool_call_id": callID,
		"tool_name": name, "args": args}
	s.publish(sess, "tool.start", start)
	for _, f := range during {
		f()
	}
	complete := map[string]any{"duration_s": 0.01, "is_error": false, "result": body}
	for k, v := range start {
		complete[k] = v
	}
	s.publish(sess, "tool.complete", complete)
	call := toolCall{ID: callID, Type: "function"}
	// Live events name the tool; the stored call is the tool_call bridge the model reached it through.
	argJSON, _ := json.Marshal(map[string]any{"calls": []any{map[string]any{"name": name, "arguments": args}}})
	call.Function.Name, call.Function.Arguments = "tool_call", string(argJSON)
	s.mu.Lock()
	sess.appendRow(message{Role: "assistant", ToolCalls: []toolCall{call}})
	sess.appendRow(message{Role: "tool", Content: body, ToolCallID: callID, ToolName: name})
	s.mu.Unlock()
}

// release is one entry on the "/releases" dashboard.
type release struct {
	title, kind string
	in          int // days from now
}

// formField reads "- Label: value" from a dashboard form's message, as the app writes it.
func formField(text, label string) string {
	for _, line := range strings.Split(text, "\n") {
		if v, ok := strings.CutPrefix(line, "- "+label+": "); ok {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

// addRelease takes the "/releases" form's message: a title, a kind and a date.
func (s *Server) addRelease(text string) (string, string) {
	title := formField(text, "Title")
	if title == "" {
		return "", "That needs a title."
	}
	in := 30
	if d, err := time.Parse("2006-01-02", formField(text, "Release date")); err == nil {
		in = int(time.Until(d).Hours()/24) + 1
	}
	kind := formField(text, "Kind")
	if kind == "" {
		kind = "Film"
	}
	s.mu.Lock()
	s.added = append(s.added, release{title, kind, in})
	s.mu.Unlock()
	return title, fmt.Sprintf("Added %s to your releases.", title)
}

// showReleases is "/releases" and the tracker's form. Like a skill's script that keeps a
// dashboard (hermes-config's release tracker), it writes the Releases artifact itself, then
// shows it with show_artifact by id alone: the model never writes its content.
func (s *Server) showReleases(sess *session) {
	day := func(n int) string { return time.Now().AddDate(0, 0, n).Format("2006-01-02") }
	rels := []release{{"Dune: Part Three", "Film", 9}, {"The Winds of Winter", "Book", 1}, {"Hollow Knight: Silksong DLC", "Game", 23},
		{"Severance S3", "Show", 0}, {"Blue Album II", "Album", -4}, {"Arcane: Origins", "Show", 47}}
	s.mu.Lock()
	rels = append(s.added, rels...)
	s.mu.Unlock()
	var tiles, events []any
	for i, r := range rels {
		img := fmt.Sprintf("https://covers.example.com/%d.jpg", i)
		tiles = append(tiles, map[string]any{"title": r.title, "subtitle": r.kind, "image": img, "date": day(r.in)})
		tone := "neutral"
		if r.in <= 0 {
			tone = "good"
		}
		events = append(events, map[string]any{"date": day(r.in), "title": r.title, "time": r.kind, "tone": tone})
	}
	d := map[string]any{
		"title":    "Releases",
		"subtitle": "What's coming out that you follow",
		"sections": []any{
			map[string]any{"type": "gallery", "title": "Coming up", "items": tiles},
			map[string]any{"type": "calendar", "title": "Calendar", "events": events},
			map[string]any{"type": "form", "title": "Track a release", "submit": "Add release", "fields": []any{
				map[string]any{"key": "title", "label": "Title", "required": true, "placeholder": "Dune: Part Three"},
				map[string]any{"key": "kind", "label": "Kind", "options": []string{"Film", "Show", "Book", "Game", "Album"}},
				map[string]any{"key": "note", "label": "Notes", "type": "longtext", "placeholder": "Season, edition, where to watch"},
			}},
		},
	}
	content, _ := json.Marshal(d)
	version := s.storeArtifact("releases", "Releases", "dashboard", string(content), "release-tracker")
	body, _ := json.Marshal(map[string]any{
		"artifact": map[string]any{"id": "releases", "title": "Releases", "kind": "dashboard", "version": version},
		"shown":    "The user can open it in the app. It stays current as it's kept.",
	})
	s.toolCall(sess, "show_artifact", "Releases", map[string]any{"id": "releases"}, string(body))
}

// listArtifacts is plugin.hermes-android.artifacts: every kept artifact, newest first, no content.
func (s *Server) listArtifacts() map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	rows := make([]map[string]any, 0, len(s.artifacts))
	for _, a := range s.artifacts {
		row := map[string]any{}
		for _, k := range []string{"id", "ref", "title", "kind", "version", "updated_at", "owner", "archived"} {
			if v, ok := a[k]; ok {
				row[k] = v
			}
		}
		rows = append(rows, row)
	}
	sort.Slice(rows, func(i, j int) bool {
		ti, _ := rows[i]["updated_at"].(float64)
		tj, _ := rows[j]["updated_at"].(float64)
		if ti != tj {
			return ti > tj
		}
		return rows[i]["id"].(string) < rows[j]["id"].(string)
	})
	return map[string]any{"artifacts": rows}
}
