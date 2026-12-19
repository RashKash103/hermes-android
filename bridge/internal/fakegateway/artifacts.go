package fakegateway

import (
	"encoding/json"
	"fmt"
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
	s.mu.Lock()
	callID := fmt.Sprintf("call_art_%d", sess.nextRow+1)
	s.mu.Unlock()
	args := map[string]any{"title": "Garden plan", "kind": "markdown", "id": "garden-plan",
		"content": "# Garden plan\n\n| Bed | Crop | Sow |\n| --- | --- | --- |\n| 1 | Tomatoes | March |\n| 2 | Peppers | April |\n\n" +
			"Water every **second** morning; mulch once the soil warms."}
	body, _ := json.Marshal(map[string]any{"artifact_id": "garden-plan", "title": "Garden plan", "kind": "markdown",
		"shown": "The user can open it in the app. Pass this artifact_id to revise it."})
	start := map[string]any{"tool_id": callID, "name": "show_artifact", "context": "Garden plan", "tool_call_id": callID,
		"tool_name": "show_artifact", "args": args}
	s.publish(sess, "tool.start", start)
	complete := map[string]any{"duration_s": 0.01, "is_error": false, "result": string(body)}
	for k, v := range start {
		complete[k] = v
	}
	s.publish(sess, "tool.complete", complete)
	call := toolCall{ID: callID, Type: "function"}
	argJSON, _ := json.Marshal(args)
	call.Function.Name, call.Function.Arguments = "show_artifact", string(argJSON)
	s.mu.Lock()
	sess.appendRow(message{Role: "assistant", ToolCalls: []toolCall{call}})
	sess.appendRow(message{Role: "tool", Content: string(body), ToolCallID: callID, ToolName: "show_artifact"})
	s.mu.Unlock()
}
