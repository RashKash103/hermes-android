package api_test

import (
	"context"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

// The whole approval path: the card's answer, signed with the approval key, reaches Hermes on
// the bridge's own connection, the turn goes on, and the audit log keeps what was approved.
func TestApprovalAnsweredWithTheApprovalKey(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "clean /approve", "submission_id": "a"})
	p := c.waitEvent(ctx, "approval.request")["payload"].(map[string]any)
	path := "/v1/requests/" + p["prompt_id"].(string) + "/respond"
	body := map[string]any{"session_id": sid, "execution_generation": p["execution_generation"], "choice": "once", "command": "rm -rf build"}

	// The device key, which needs no biometrics, can't answer.
	if resp, b := d.do("POST", path, body); resp.StatusCode != 403 || !strings.Contains(string(b), "approval_key_required") {
		t.Fatalf("device key: %d %s", resp.StatusCode, b)
	}
	for _, bad := range []map[string]any{
		{"session_id": sid, "execution_generation": p["execution_generation"], "choice": "yolo", "command": "x"},
		{"session_id": sid, "choice": "once", "command": "x"},
		{"session_id": sid, "execution_generation": p["execution_generation"], "choice": "once", "command": "x", "extra": 1},
	} {
		if resp, b := d.doApproval("POST", path, bad); resp.StatusCode != 400 {
			t.Fatalf("%v: %d %s", bad, resp.StatusCode, b)
		}
	}
	// The phone must have shown what Hermes asks (security audit, finding 8).
	other := map[string]any{"session_id": sid, "execution_generation": p["execution_generation"], "choice": "once", "command": "ls"}
	if resp, b := d.doApproval("POST", path, other); resp.StatusCode != 409 || !strings.Contains(string(b), "command_mismatch") {
		t.Fatalf("other command: %d %s", resp.StatusCode, b)
	}
	if resp, b := d.doApproval("POST", path, body); resp.StatusCode != 204 {
		t.Fatalf("approve: %d %s", resp.StatusCode, b)
	}
	c.waitEvent(ctx, "approval.settled")
	c.waitEvent(ctx, "message.complete")
	if resp, b := d.doApproval("POST", path, body); resp.StatusCode != 409 || !strings.Contains(string(b), "already_resolved") {
		t.Fatalf("second answer: %d %s", resp.StatusCode, b)
	}
	log, _ := e.store.AuditLog(ctx, 10)
	var answered bool
	for _, l := range log {
		answered = answered || (l.Action == "approval.once" && strings.Contains(l.Detail, "answered\nrm -rf build") && l.DeviceID == d.id)
	}
	if !answered {
		t.Fatalf("audit: %+v", log)
	}
}

// A question answered over REST, as a notification's reply does: the device key is enough, and
// the same endpoint cannot answer an approval.
func TestQuestionAnsweredOverREST(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)

	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "clean /approve", "submission_id": "a"})
	ap := c.waitEvent(ctx, "approval.request")["payload"].(map[string]any)
	// "once" as a question's answer to an approval: Hermes refuses it by kind.
	resp, b := d.do("POST", "/v1/requests/"+ap["prompt_id"].(string)+"/answer",
		map[string]any{"session_id": sid, "execution_generation": ap["execution_generation"], "answer": "once"})
	if resp.StatusCode != 409 || !strings.Contains(string(b), "invalid_params") {
		t.Fatalf("answer to an approval: %d %s", resp.StatusCode, b)
	}
	if resp, b := d.doApproval("POST", "/v1/requests/"+ap["prompt_id"].(string)+"/respond",
		map[string]any{"session_id": sid, "execution_generation": ap["execution_generation"], "choice": "deny", "command": "rm -rf build"}); resp.StatusCode != 204 {
		t.Fatalf("deny: %d %s", resp.StatusCode, b)
	}
	c.waitEvent(ctx, "message.complete")

	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "branch /clarify", "submission_id": "b"})
	q := c.waitEvent(ctx, "clarify.request")["payload"].(map[string]any)
	path := "/v1/requests/" + q["prompt_id"].(string) + "/answer"
	for _, bad := range []map[string]any{
		{"session_id": sid, "execution_generation": q["execution_generation"], "answer": "  "},
		{"session_id": sid, "answer": "dev"},
		{"session_id": sid, "execution_generation": q["execution_generation"], "answer": strings.Repeat("x", 5000)},
	} {
		if resp, b := d.do("POST", path, bad); resp.StatusCode != 400 {
			t.Fatalf("%v: %d %s", bad, resp.StatusCode, b)
		}
	}
	body := map[string]any{"session_id": sid, "execution_generation": q["execution_generation"], "answer": "dev"}
	if resp, b := d.do("POST", path, body); resp.StatusCode != 204 {
		t.Fatalf("answer: %d %s", resp.StatusCode, b)
	}
	c.waitEvent(ctx, "clarify.settled")
	if resp, b := d.do("POST", path, body); resp.StatusCode != 409 || !strings.Contains(string(b), "already_resolved") {
		t.Fatalf("second answer: %d %s", resp.StatusCode, b)
	}
}

// A run that ended, as its notification shows it; a reply from the notification; Stop.
func TestThreadFromANotification(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "hello", "submission_id": "a"})
	c.waitEvent(ctx, "message.complete")

	resp, b := d.do("GET", "/v1/sessions/"+sid+"/summary", nil)
	if resp.StatusCode != 200 || !strings.Contains(string(b), `"preview":"`) || !strings.Contains(string(b), `"session_id":"`+sid) {
		t.Fatalf("summary: %d %s", resp.StatusCode, b)
	}
	resp, b = d.do("GET", "/v1/sessions/recent?limit=3", nil)
	if resp.StatusCode != 200 || !strings.Contains(string(b), `"session_id":"`+sid) || !strings.Contains(string(b), `"preview":"`) {
		t.Fatalf("recent: %d %s", resp.StatusCode, b)
	}
	if resp, b := d.do("GET", "/v1/sessions/recent?limit=50", nil); resp.StatusCode != 400 {
		t.Fatalf("recent limit: %d %s", resp.StatusCode, b)
	}
	if resp, b := d.do("GET", "/v1/sessions/nope/summary", nil); resp.StatusCode != 404 {
		t.Fatalf("unknown thread: %d %s", resp.StatusCode, b)
	}

	// Slash commands are refused, as on the socket.
	if resp, b := d.do("POST", "/v1/sessions/"+sid+"/messages", map[string]any{"text": "/yolo"}); resp.StatusCode != 409 || !strings.Contains(string(b), "commands_not_allowed") {
		t.Fatalf("command: %d %s", resp.StatusCode, b)
	}
	if resp, b := d.do("POST", "/v1/sessions/"+sid+"/messages", map[string]any{"text": " "}); resp.StatusCode != 400 {
		t.Fatalf("empty: %d %s", resp.StatusCode, b)
	}

	// With an approval open, a bare "yes" is refused; it would answer it.
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "clean /approve", "submission_id": "b"})
	c.waitEvent(ctx, "approval.request")
	if resp, b := d.do("POST", "/v1/sessions/"+sid+"/messages", map[string]any{"text": "Yes"}); resp.StatusCode != 409 || !strings.Contains(string(b), "approval_requires_signature") {
		t.Fatalf("yes with an approval open: %d %s", resp.StatusCode, b)
	}
	// Stop ends the turn, and the approval with it.
	if resp, b := d.do("POST", "/v1/sessions/"+sid+"/interrupt", nil); resp.StatusCode != 204 {
		t.Fatalf("interrupt: %d %s", resp.StatusCode, b)
	}
	c.waitEvent(ctx, "message.complete")

	if resp, b := d.do("POST", "/v1/sessions/"+sid+"/messages", map[string]any{"text": "and then?"}); resp.StatusCode != 202 {
		t.Fatalf("reply: %d %s", resp.StatusCode, b)
	}
	c.waitEvent(ctx, "message.complete")

	// The outbox names its message, so a retry after a lost reply doesn't send it twice.
	queued := map[string]any{"text": "sent from the outbox", "submission_id": "out_7d1c9a2b"}
	for range 2 {
		if resp, b := d.do("POST", "/v1/sessions/"+sid+"/messages", queued); resp.StatusCode != 202 {
			t.Fatalf("outbox send: %d %s", resp.StatusCode, b)
		}
	}
	c.waitEvent(ctx, "message.complete")
	if resp, b := d.do("POST", "/v1/sessions/"+sid+"/messages", map[string]any{"text": "x", "submission_id": "bad id!"}); resp.StatusCode != 400 {
		t.Fatalf("bad submission id: %d %s", resp.StatusCode, b)
	}
	snap := c.call(ctx, "session.resume", map[string]any{"session_id": sid})["result"].(map[string]any)
	n := 0
	for _, m := range snap["messages"].([]any) {
		if row := m.(map[string]any); row["role"] == "user" && row["content"] == "sent from the outbox" {
			n++
		}
	}
	if n != 1 {
		t.Fatalf("the outbox message is in the thread %d times", n)
	}
}

// A sudo password from the phone: only through REST with the approval key, never on the socket,
// and the audit log keeps the command but never the password.
func TestSudoAnsweredWithTheApprovalKey(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "install it /sudo", "submission_id": "a"})
	srq := c.waitRequest(ctx, "sudo")
	// Answering on the socket is dropped: the request stays open.
	raw, _ := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": srq, "result": map[string]any{"value": "from-the-socket"}})
	if err := ws.Write(ctx, websocket.MessageText, raw); err != nil {
		t.Fatal(err)
	}

	path := "/v1/requests/" + srq + "/value"
	body := map[string]any{"session_id": sid, "value": "hunter2"}
	if resp, b := d.do("POST", path, body); resp.StatusCode != 403 || !strings.Contains(string(b), "approval_key_required") {
		t.Fatalf("device key: %d %s", resp.StatusCode, b)
	}
	if resp, b := d.doApproval("POST", "/v1/requests/p1/value", body); resp.StatusCode != 400 {
		t.Fatalf("not an srq id: %d %s", resp.StatusCode, b)
	}
	if resp, b := d.doApproval("POST", path, body); resp.StatusCode != 204 {
		t.Fatalf("answer: %d %s", resp.StatusCode, b)
	}
	c.waitEvent(ctx, "message.complete")
	if _, b := d.do("GET", "/v1/sessions/"+sid+"/summary", nil); !strings.Contains(string(b), "Sudo password received") {
		t.Fatalf("the turn didn't get the password: %s", b)
	}
	if resp, b := d.doApproval("POST", path, body); resp.StatusCode != 409 {
		t.Fatalf("second answer: %d %s", resp.StatusCode, b)
	}
	log, _ := e.store.AuditLog(ctx, 10)
	var audited bool
	for _, l := range log {
		if strings.Contains(l.Detail, "hunter2") || strings.Contains(l.Detail, "from-the-socket") {
			t.Fatalf("the password reached the audit log: %+v", l)
		}
		audited = audited || (l.Action == "sudo.answer" && strings.Contains(l.Detail, "answered\napt install cowsay"))
	}
	if !audited {
		t.Fatalf("audit: %+v", log)
	}
}

// Skipping a secret grants nothing, so the device key may do it.
func TestSecretSkippedWithTheDeviceKey(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "weather /secret", "submission_id": "a"})
	srq := c.waitRequest(ctx, "secret")
	if resp, b := d.do("POST", "/v1/requests/"+srq+"/value", map[string]any{"session_id": sid, "value": ""}); resp.StatusCode != 204 {
		t.Fatalf("skip: %d %s", resp.StatusCode, b)
	}
	c.waitEvent(ctx, "message.complete")
	log, _ := e.store.AuditLog(ctx, 10)
	if len(log) == 0 || log[0].Action != "secret.answer" || !strings.Contains(log[0].Detail, "skipped\nOPENWEATHER_API_KEY") {
		t.Fatalf("audit: %+v", log)
	}
}

// Tasker's "Ask Hermes": a message that waits for the reply, and a wait that picks up after it.
func TestAskAndWaitForTheReply(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)

	resp, b := d.do("POST", "/v1/sessions/"+sid+"/messages", map[string]any{"text": "what's up", "wait_s": 20})
	var r struct{ Status, Reply string }
	if resp.StatusCode != 200 || json.Unmarshal(b, &r) != nil || r.Status != "complete" || r.Reply == "" {
		t.Fatalf("ask: %d %s", resp.StatusCode, b)
	}
	// No turn running: the last reply, at once.
	resp, b = d.do("GET", "/v1/sessions/"+sid+"/reply?wait_s=5", nil)
	var again struct{ Status, Reply string }
	if resp.StatusCode != 200 || json.Unmarshal(b, &again) != nil || again != r {
		t.Fatalf("reply: %d %s, want %+v", resp.StatusCode, b, r)
	}
	if resp, b := d.do("POST", "/v1/sessions/"+sid+"/messages", map[string]any{"text": "x", "wait_s": 51}); resp.StatusCode != 400 {
		t.Fatalf("too long a wait: %d %s", resp.StatusCode, b)
	}
	if resp, b := d.do("GET", "/v1/sessions/"+sid+"/reply?wait_s=0", nil); resp.StatusCode != 400 {
		t.Fatalf("no wait: %d %s", resp.StatusCode, b)
	}
}

// Hermes 1.1's batched job card: the phone's signed allow keeps only the jobs ticked, the audit
// names them, and a selection can't ride on a deny.
func TestJobCardKeepsOnlyTheTickedJobs(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "remind me /schedule", "submission_id": "a"})
	p := c.waitEvent(ctx, "approval.request")["payload"].(map[string]any)
	if p["approval_kind"] != "schedule" || len(p["jobs"].([]any)) != 2 {
		t.Fatalf("card: %v", p)
	}
	path := "/v1/requests/" + p["prompt_id"].(string) + "/respond"
	base := func(choice string, include any) map[string]any {
		return map[string]any{"session_id": sid, "execution_generation": p["execution_generation"], "choice": choice, "command": "cron_create", "include": include}
	}
	for _, bad := range []map[string]any{base("deny", []int{1}), base("once", []int{0}), base("once", []int{65}), base("once", "1")} {
		if resp, b := d.doApproval("POST", path, bad); resp.StatusCode != 400 {
			t.Fatalf("%v: %d %s", bad, resp.StatusCode, b)
		}
	}
	// A job the card doesn't list: Hermes refuses it.
	if resp, b := d.doApproval("POST", path, base("once", []int{3})); resp.StatusCode != 409 || !strings.Contains(string(b), "invalid_params") {
		t.Fatalf("unlisted job: %d %s", resp.StatusCode, b)
	}
	if resp, b := d.doApproval("POST", path, base("once", []int{2})); resp.StatusCode != 204 {
		t.Fatalf("allow: %d %s", resp.StatusCode, b)
	}
	done := c.waitEvent(ctx, "message.complete")["payload"].(map[string]any)
	if text, _ := done["text"].(string); !strings.Contains(text, "Scheduled Release check.") || strings.Contains(text, "Morning weather") {
		t.Fatalf("reply: %v", done)
	}
	log, _ := e.store.AuditLog(ctx, 10)
	var audited bool
	for _, l := range log {
		audited = audited || (l.Action == "approval.once" && strings.Contains(l.Detail, "kept jobs: 2 Release check"))
	}
	if !audited {
		t.Fatalf("audit: %+v", log)
	}
}

// Hermes 1.1's queue: a message sent while a turn runs waits; the phone can take it back, or
// steer it into the running turn and later read whether a reply followed it.
func TestQueuedMessagesThroughTheProxy(t *testing.T) {
	e := newEnv(t)
	d := e.pair("phone")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ws, _, err := d.dialWS(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	c := &rpc{t: t, ws: ws}
	c.read(ctx)
	sid := c.call(ctx, "session.create", map[string]any{"source": "gui"})["result"].(map[string]any)["session_id"].(string)
	c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": "write the report /slow", "submission_id": "s1"})
	start := c.waitEvent(ctx, "message.start")["payload"].(map[string]any)
	if start["user_submission_id"] != "s1" || start["user_text"] != "write the report /slow" {
		t.Fatalf("start: %v", start)
	}
	adm := func(text, sub string) string {
		r := c.call(ctx, "prompt.submit", map[string]any{"session_id": sid, "text": text, "submission_id": sub})["result"].(map[string]any)
		if r["status"] != "queued" {
			t.Fatalf("queued: %v", r)
		}
		return r["admission_id"].(string)
	}
	gone, steered, later := adm("never mind", "s2"), adm("use the 2025 numbers", "s3"), adm("then email it", "s4")
	if r := c.call(ctx, "prompt.cancel", map[string]any{"session_id": sid, "admission_id": gone})["result"].(map[string]any); r["outcome"] != "cancelled" {
		t.Fatalf("cancel: %v", r)
	}
	if r := c.call(ctx, "prompt.steer_queued", map[string]any{"session_id": sid, "admission_id": steered})["result"].(map[string]any); r["status"] != "started" {
		t.Fatalf("steer: %v", r)
	}
	done := c.waitEvent(ctx, "message.complete")["payload"].(map[string]any)
	if text, _ := done["text"].(string); !strings.Contains(text, "steered: use the 2025 numbers") || strings.Contains(text, "never mind") {
		t.Fatalf("first turn: %v", done)
	}
	// The message still queued runs next, as its own turn.
	next := c.waitEvent(ctx, "message.start")["payload"].(map[string]any)
	if next["user_submission_id"] != "s4" {
		t.Fatalf("next: %v", next)
	}
	r := c.call(ctx, "prompt.receipt", map[string]any{"session_id": sid, "admission_id": steered})["result"].(map[string]any)
	if r["status"] != "terminal" || r["outcome"] != "steered" {
		t.Fatalf("receipt: %v", r)
	}
	_ = later
}
