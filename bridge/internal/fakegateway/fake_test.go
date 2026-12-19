package fakegateway

import (
	"encoding/json"
	"os"
	"strings"
	"testing"
)

type vectorFile struct {
	Vectors []struct {
		Name   string `json:"name"`
		Server struct {
			Peer string `json:"peer"`
		} `json:"server"`
		Request    json.RawMessage `json:"request"`
		RequestRaw *string         `json:"request_raw"`
		Reply      map[string]any  `json:"reply"`
	} `json:"vectors"`
}

// The fake's control socket must answer the public ticket and envelope vectors
// from Hermes exactly like the real gateway.
func TestControlSocketMatchesHermesVectors(t *testing.T) {
	raw, err := os.ReadFile("../../../contract/upstream/hermes/control-socket.vectors.json")
	if err != nil {
		t.Fatal(err)
	}
	var vf vectorFile
	if err := json.Unmarshal(raw, &vf); err != nil {
		t.Fatal(err)
	}
	dir, err := os.MkdirTemp("", "fg")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.RemoveAll(dir) })
	s, err := Start(Options{Dir: dir})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	subst := strings.NewReplacer(`"$HOME"`, jsonString(s.ProfileID), `"$INSTANCE"`, jsonString(s.InstanceID),
		`"$OTHER_INSTANCE"`, `"0000"`, `"$FOREIGN"`, `"/elsewhere"`)
	ran := 0
	for _, v := range vf.Vectors {
		if !strings.HasPrefix(v.Name, "ticket:") && !strings.HasPrefix(v.Name, "envelope:") {
			continue
		}
		if strings.Contains(v.Name, "secondary") || strings.Contains(v.Name, "multiplexer") {
			continue // the fake serves one standalone profile
		}
		t.Run(v.Name, func(t *testing.T) {
			s.SetPeerAllowed(v.Server.Peer != "none")
			line := []byte(subst.Replace(string(v.Request)))
			if v.RequestRaw != nil {
				line = []byte(*v.RequestRaw)
			}
			got := s.controlReply(line)
			if got["ok"] != v.Reply["ok"] {
				t.Fatalf("ok = %v, want %v (got %v)", got["ok"], v.Reply["ok"], got)
			}
			if want, ok := v.Reply["error"].(string); ok && got["error"] != want {
				t.Fatalf("error = %q, want %q", got["error"], want)
			}
			if prefix, ok := v.Reply["error_prefix"].(string); ok && !strings.HasPrefix(got["error"].(string), prefix) {
				t.Fatalf("error = %q, want prefix %q", got["error"], prefix)
			}
			if v.Reply["ok"] == true {
				res := got["result"].(map[string]any)
				if tk, _ := res["ticket"].(string); tk == "" || len(tk) > 256 {
					t.Fatalf("bad ticket %q", tk)
				}
				if res["expires_in_seconds"] != 30 || res["runtime_protocol"] != 1 {
					t.Fatalf("result %v", res)
				}
			}
		})
		ran++
	}
	if ran < 10 {
		t.Fatalf("only %d vectors ran", ran)
	}
}

func jsonString(s string) string {
	b, _ := json.Marshal(s)
	return string(b)
}

// Every method the fake serves must exist in Hermes's published contract, so
// the fake cannot drift into inventing protocol.
func TestFakeMethodsExistUpstream(t *testing.T) {
	raw, err := os.ReadFile("../../../contract/upstream/hermes/gateway-contract.openrpc.json")
	if err != nil {
		t.Fatal(err)
	}
	var contract struct {
		Methods []struct {
			Name string `json:"name"`
		} `json:"methods"`
		Canonical []struct {
			Name string `json:"name"`
		} `json:"x-canonical-methods"`
		Notifications []struct {
			Name string `json:"name"`
		} `json:"x-notifications"`
	}
	if err := json.Unmarshal(raw, &contract); err != nil {
		t.Fatal(err)
	}
	known := map[string]bool{}
	for _, m := range append(contract.Methods, contract.Canonical...) {
		known[m.Name] = true
	}
	// Answered on the socket's read loop rather than dispatched (tui_gateway/ws.py:1021-1025).
	known["gateway.ping"] = true
	served := []string{"gateway.ping", "model.options", "client.capabilities", "client.hello", "runtime.describe", "session.create",
		"session.resume", "session.detach", "session.list", "session.active_list", "session.events.since",
		"session.transcript", "prompt.submit", "session.interrupt", "session.steer", "approval.respond",
		"clarify.respond", "session.mutate", "config.set", "projects.list", "projects.get", "projects.create",
		"projects.update", "projects.archive", "projects.delete", "projects.tree", "projects.project_sessions", "llm.oneshot",
		"commands.catalog", "slash.exec", "subagent.steer", "subagent.interrupt",
		"image.attach_bytes", "media.attach_bytes", "file.attach", "image.detach", "command.dispatch", "subagent.list", "process.list", "process.kill"}
	for _, m := range served {
		if !known[m] {
			t.Errorf("fake serves %s, which is not in the upstream contract", m)
		}
	}
	notifications := map[string]bool{}
	for _, n := range contract.Notifications {
		notifications[n.Name] = true
	}
	// Events the session authority emits outside the generated contract (docs/spikes/protocol.md §2.8).
	for _, n := range []string{"approval.request", "approval.settled", "clarify.request", "clarify.settled", "session.replay_gap"} {
		notifications[n] = true
	}
	for _, e := range []string{"gateway.ready", "message.start", "message.delta", "message.complete", "reasoning.delta",
		"tool.generating", "tool.start", "tool.complete", "session.title", "request.cancel",
		"approval.request", "approval.settled", "clarify.request", "clarify.settled"} {
		if !notifications[e] {
			t.Errorf("fake emits %s, which is not a known notification", e)
		}
	}
}
