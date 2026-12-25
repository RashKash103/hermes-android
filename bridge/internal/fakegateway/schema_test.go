package fakegateway

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"sort"
	"strings"
	"testing"
	"time"

	"github.com/santhosh-tekuri/jsonschema/v6"
)

const contractPath = "../../../contract/upstream/hermes/gateway-contract.openrpc.json"

// Fields the gateway's authority stream adds to a contract payload. The
// schemas forbid unknown fields, so these are removed before checking.
var authorityExtras = map[string][]string{
	// gateway/run_turn_progress.py:97-123 _tool_lifecycle_payload / _tool_complete_payload
	"tool.start":    {"tool_call_id", "tool_name"},
	"tool.complete": {"tool_call_id", "tool_name", "is_error", "context"},
	// gateway/session_authority.py:1217, session_settlement_recovery.py:73
	"message.complete": {"content", "admission_id", "outcome"},
}

// Events the authority stream sends that the contract doesn't list
// (docs/spikes/events.md §4); there is no schema to check them against.
var outsideContract = map[string]bool{
	"approval.request": true, "approval.settled": true, "clarify.request": true, "clarify.settled": true,
	"session.replay_gap": true, "agent.step": true, "session.updated": true, "session.tools_changed": true,
}

// Contract events that never reach a phone, or that the demo leaves out on
// purpose. Every other contract event must appear in the "/events" demo.
var notInDemo = map[string]string{
	"error":                        "legacy sidecar route",
	"session.title":                "legacy route; the title comes in session.info",
	"session.resume_progress":      "legacy route",
	"session.reclaimed":            "makes the app resubscribe, which would end the demo",
	"approval.cancelled":           "legacy sidecar broadcast",
	"request.cancel":               "follows a server request the demo doesn't make",
	"browser.progress":             "only to the caller of browser.manage",
	"billing.step_up.verification": "only to the caller of billing.step_up",
	"pet.generate.progress":        "only to the caller",
	"pet.hatch.progress":           "only to the caller",
	"preview.restart.progress":     "only to callers of preview.restart",
	"preview.restart.complete":     "only to callers of preview.restart",
	"display.install.log":          "only follows a desktop install",
	"display.install.done":         "only follows a desktop install",
	"voice.status":                 "the host's microphone",
	"voice.partial":                "the host's microphone",
	"voice.transcript":             "the host's microphone",
	"voice.interrupted":            "the host's microphone",
	"wake.detected":                "the host's microphone",
	"tip.show":                     "desktop only",
	"pet.changed":                  "desktop only",
	"onboarding.ended":             "desktop only",
	"groups.changed":               "desktop plugin feature",
	"bot_relay.outbox.pending":     "desktop plugin feature",
	"gateway.ready":                "sent on connect, not by the demo",
	"setup.ready":                  "would show a setup banner",
	"free_tier.challenge":          "would show a sign-in banner",
	"display.lease":                "follows a desktop action",
	"platforms.changed":            "a refresh signal like cron.changed",
	"pairing.changed":              "a refresh signal like cron.changed",
	"sessions.changed":             "sent by real session changes",
	"projects.changed":             "sent by real project changes",
	"model_catalog.changed":        "sent by real catalog changes",
	"provider.auth.changed":        "sent by a real provider sign-in change (Hermes 1.1)",
	"skin.changed":                 "", // in the demo, as a broadcast
}

type eventSchemas map[string]*jsonschema.Schema

func loadEventSchemas(t *testing.T) eventSchemas {
	t.Helper()
	f, err := os.Open(contractPath)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	doc, err := jsonschema.UnmarshalJSON(f)
	if err != nil {
		t.Fatal(err)
	}
	c := jsonschema.NewCompiler()
	if err := c.AddResource("contract.json", doc); err != nil {
		t.Fatal(err)
	}
	out := eventSchemas{}
	for i, n := range doc.(map[string]any)["x-notifications"].([]any) {
		note := n.(map[string]any)
		sch, err := c.Compile(fmt.Sprintf("contract.json#/x-notifications/%d/params/0/schema", i))
		if err != nil {
			t.Fatalf("%s: %v", note["name"], err)
		}
		out[note["name"].(string)] = sch
	}
	return out
}

// check validates one event payload, after dropping the authority's known extras.
func (es eventSchemas) check(t *testing.T, typ string, payload map[string]any) {
	t.Helper()
	sch, ok := es[typ]
	if !ok {
		if !outsideContract[typ] && !strings.HasPrefix(typ, "plugin.") {
			t.Errorf("%s: not in the contract", typ)
		}
		return
	}
	trimmed := map[string]any{}
	for k, v := range payload {
		trimmed[k] = v
	}
	for _, k := range authorityExtras[typ] {
		delete(trimmed, k)
	}
	// Round-trip so Go types (ints, []string) become plain JSON values.
	raw, _ := json.Marshal(trimmed)
	v, err := jsonschema.UnmarshalJSON(strings.NewReader(string(raw)))
	if err != nil {
		t.Fatal(err)
	}
	if err := sch.Validate(v); err != nil {
		t.Errorf("%s does not match the contract: %v\npayload: %s", typ, err, raw)
	}
}

// Every event the fake sends must match Hermes' own schemas, and the
// "/events" demo must cover every contract event a phone can receive.
func TestFakeEventsMatchTheContract(t *testing.T) {
	schemas := loadEventSchemas(t)
	for name := range notInDemo {
		if _, ok := schemas[name]; !ok {
			t.Errorf("notInDemo lists %s, which is not in the contract", name)
		}
	}
	dir := t.TempDir()
	s, err := Start(Options{Dir: dir, DeltaDelay: time.Microsecond})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	id := s.CreateSession("gui", "demo")
	s.mu.Lock()
	sess := s.sessions[id]
	s.mu.Unlock()
	for _, text := range []string{"/events", "/think /tool", "/fail", "/slow"} {
		s.mu.Lock()
		sess.generation++
		sess.running = true
		sess.admission = fmtID("adm")
		sess.appendMessage("user", text)
		gen := sess.generation
		s.mu.Unlock()
		ctx, cancel := context.WithCancel(context.Background())
		if text == "/slow" {
			go func() { time.Sleep(5 * time.Millisecond); cancel() }()
		}
		s.runTurn(ctx, sess, text, gen)
		cancel()
	}

	seen := map[string]bool{}
	s.mu.Lock()
	events := append([]event(nil), sess.events...)
	broadcasts := append([]map[string]any(nil), s.broadcasts...)
	s.mu.Unlock()
	if len(events) >= ringSize {
		t.Fatalf("%d events filled the replay ring; raise ringSize or split the demo", len(events))
	}
	for _, e := range events {
		typ := e.params["type"].(string)
		seen[typ] = true
		schemas.check(t, typ, e.params["payload"].(map[string]any))
	}
	for _, b := range broadcasts {
		typ := b["type"].(string)
		seen[typ] = true
		schemas.check(t, typ, b["payload"].(map[string]any))
	}
	var missing []string
	for name := range schemas {
		if _, skip := notInDemo[name]; skip && name != "skin.changed" {
			continue
		}
		if !seen[name] {
			missing = append(missing, name)
		}
	}
	sort.Strings(missing)
	if len(missing) > 0 {
		t.Errorf("the /events demo doesn't send: %v", missing)
	}
}
