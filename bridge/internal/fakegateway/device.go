package fakegateway

import (
	"context"
	"encoding/json"
	"strings"
	"time"
)

// This phone as Hermes' device, as v1.0.8 runs a device="user" terminal call
// (gateway/user_device_bridge.py, tools/user_device/dispatch.py, terminal_backends/device.py): the
// declaring socket alone gets device.authorize, then device.exec with the grant it gave, then
// device.release for a once-grant. A message "/phone <command>" stands in for the model's call.

func (s *Server) declareDevice(c *conn, device map[string]any) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if device == nil || device["mode"] == "off" {
		c.device = nil
		return
	}
	c.device = device
}

// DeviceDeclared is the phone a socket declared last, for tests: nil for none.
func (s *Server) DeviceDeclared() map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, sess := range s.sessions {
		for c := range sess.subs {
			if c.device != nil {
				return c.device
			}
		}
	}
	return nil
}

// phoneTurn runs command on the session's phone and says how it went.
func (s *Server) phoneTurn(ctx context.Context, sess *session, command string) string {
	s.mu.Lock()
	var phone *conn
	for c := range sess.subs {
		if c.device != nil {
			phone = c
		}
	}
	var id string
	if phone != nil {
		id, _ = phone.device["device_id"].(string)
	}
	s.mu.Unlock()
	if phone == nil {
		return "No phone is connected to this chat."
	}
	first := strings.SplitN(command, "\n", 2)[0]
	answer, ok := s.deviceRequest(ctx, sess, phone, "device.authorize", map[string]any{
		"device_id": id, "tool": "terminal", "summary": "Run a command: " + first, "detail": command, "profile": "default",
	})
	var grant struct {
		Grant  string `json:"grant"`
		Scope  string `json:"scope"`
		Denied bool   `json:"denied"`
	}
	if !ok || json.Unmarshal(answer, &grant) != nil || grant.Denied || grant.Grant == "" {
		return "Your phone didn't allow it."
	}
	answer, ok = s.deviceRequest(ctx, sess, phone, "device.exec", map[string]any{
		"device_id": id, "exec_id": randomHex(8), "grant": grant.Grant, "command": command, "timeout_s": 60, "profile": "default",
	})
	var out struct {
		Output   string `json:"output"`
		ExitCode int    `json:"exit_code"`
	}
	if grant.Scope == "once" {
		_, _ = s.deviceRequest(ctx, sess, phone, "device.release", map[string]any{"device_id": id, "grant": grant.Grant, "profile": "default"})
	}
	if !ok || json.Unmarshal(answer, &out) != nil {
		return "Your phone didn't run it."
	}
	return "Your phone said: " + strings.TrimSpace(out.Output)
}

// deviceRequest asks the phone on c alone, as ask_transport(target=...) does; ok is false for a
// decline or no answer.
func (s *Server) deviceRequest(ctx context.Context, sess *session, c *conn, method string, params map[string]any) (json.RawMessage, bool) {
	s.mu.Lock()
	r := &serverRequest{id: "srq-" + randomHex(6), method: method, params: params, sessionID: sess.id, answer: make(chan json.RawMessage, 1)}
	params["session_id"] = sess.id
	sess.srqs[r.id] = r
	c.send(map[string]any{"jsonrpc": "2.0", "id": r.id, "method": method, "params": params})
	s.mu.Unlock()
	timer := time.NewTimer(120 * time.Second)
	defer timer.Stop()
	var result json.RawMessage
	select {
	case result = <-r.answer:
	case <-timer.C:
	case <-ctx.Done():
	}
	s.mu.Lock()
	delete(sess.srqs, r.id)
	s.mu.Unlock()
	return result, result != nil
}
