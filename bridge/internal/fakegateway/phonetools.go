package fakegateway

import (
	"context"
	"encoding/json"
	"fmt"
	"strings"
	"time"
)

// The hermes-android plugin's phone tools, as v1.0.8 runs ctx.request_client
// (gateway/session_plugin_rpc.py): plugin.request to the thread's viewers one at a time, each that
// declines passing it to the next, the first answer ending it. With none answering, the plugin's
// own background route (phone.py): a "phone.ask" event with the ask's id, and the phone_ask and
// phone_answer calls the bridge makes for a phone its push woke. A message "/where <why>" or
// "/ask <name> <json>" stands in for the model's call; "/ask-later <name> <json>" for a routine's,
// with no viewer asked.

type phoneAsk struct {
	name, sessionID string
	payload         map[string]any
	answer          chan json.RawMessage
}

// askPhone asks for ability name, and returns the answer ({ok, value|error}) or nil.
// noted, when set, hears the id of an ask left for the phone to pick up (the e2e reads it).
func (s *Server) askPhone(ctx context.Context, sess *session, name string, payload map[string]any, viewers bool, noted ...func(string)) json.RawMessage {
	if viewers {
		s.mu.Lock()
		list := make([]*conn, 0, len(sess.subs))
		for c := range sess.subs {
			list = append(list, c)
		}
		s.mu.Unlock()
		for _, c := range list {
			if answer, ok := s.deviceRequest(ctx, sess, c, "plugin.request", map[string]any{
				"plugin": "hermes-android", "name": name, "payload": payload,
			}); ok {
				return answer
			}
		}
	}
	id := randomHex(8)
	a := &phoneAsk{name: name, sessionID: sess.id, payload: payload, answer: make(chan json.RawMessage, 1)}
	s.mu.Lock()
	if s.phoneAsks == nil {
		s.phoneAsks = map[string]*phoneAsk{}
	}
	s.phoneAsks[id] = a
	s.pluginEventLocked("phone.ask", map[string]any{"id": id})
	s.mu.Unlock()
	for _, n := range noted {
		n(id)
	}
	defer func() {
		s.mu.Lock()
		delete(s.phoneAsks, id)
		s.mu.Unlock()
	}()
	timer := time.NewTimer(150 * time.Second)
	defer timer.Stop()
	select {
	case r := <-a.answer:
		return r
	case <-timer.C:
	case <-ctx.Done():
	}
	return nil
}

func (s *Server) phoneAskCall(method string, params json.RawMessage) (any, *rpcError) {
	var p struct {
		ID    string          `json:"id"`
		OK    *bool           `json:"ok"`
		Value json.RawMessage `json:"value"`
		Error string          `json:"error"`
	}
	if json.Unmarshal(params, &p) != nil {
		return nil, &rpcError{Code: -32602, Message: "bad params"}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	a := s.phoneAsks[p.ID]
	if method == "phone_ask" {
		if a == nil {
			return map[string]any{"error": "no such ask"}, nil
		}
		return map[string]any{"ask": map[string]any{"id": p.ID, "name": a.name, "payload": a.payload, "session_id": a.sessionID, "expires_in_s": 150}}, nil
	}
	if a == nil || p.OK == nil || (*p.OK && len(p.Value) == 0) || (!*p.OK && p.Error == "") {
		return map[string]any{"error": "no such ask, or a bad answer"}, nil
	}
	delete(s.phoneAsks, p.ID)
	out, _ := json.Marshal(map[string]any{"ok": *p.OK, "value": p.Value, "error": p.Error})
	a.answer <- out
	return map[string]any{"answered": true}, nil
}

// phoneTurn's reply for a phone tool's answer.
func phoneReply(name string, answer json.RawMessage) string {
	if answer == nil {
		return "No phone answered."
	}
	var r struct {
		OK    bool            `json:"ok"`
		Error string          `json:"error"`
		Value json.RawMessage `json:"value"`
	}
	if json.Unmarshal(answer, &r) != nil {
		return "Your phone's answer made no sense."
	}
	if !r.OK {
		return "Your phone didn't share it: " + r.Error
	}
	if name == "location" {
		var v struct {
			Latitude  float64 `json:"latitude"`
			Longitude float64 `json:"longitude"`
			Address   string  `json:"address"`
			Place     string  `json:"place"`
		}
		_ = json.Unmarshal(r.Value, &v)
		where := fmt.Sprintf("You're at %.4f, %.4f", v.Latitude, v.Longitude)
		if a := strings.TrimSpace(v.Address); a != "" {
			where += " (" + a + ")"
		}
		if v.Place != "" {
			where += ", at " + v.Place
		}
		return where + "."
	}
	if name == "photo" {
		var v struct {
			Mime string `json:"mime"`
			Data string `json:"data_base64"`
		}
		_ = json.Unmarshal(r.Value, &v)
		return fmt.Sprintf("Got a photo: %s, %d characters of base64.", v.Mime, len(v.Data))
	}
	return "Phone " + name + ": " + string(r.Value)
}

func (s *Server) whereTurn(ctx context.Context, sess *session, why string) string {
	return phoneReply("location", s.askPhone(ctx, sess, "location", map[string]any{"why": why}, true))
}

// askTurn runs "<name> <json payload>" as a phone tool's call.
func (s *Server) askTurn(ctx context.Context, sess *session, args string, viewers bool, noted ...func(string)) string {
	name, raw, _ := strings.Cut(strings.TrimSpace(args), " ")
	payload := map[string]any{}
	if strings.TrimSpace(raw) != "" && json.Unmarshal([]byte(raw), &payload) != nil {
		return "That ask's payload isn't JSON."
	}
	return phoneReply(name, s.askPhone(ctx, sess, name, payload, viewers, noted...))
}

// shortAsk turns the e2e's short triggers into a phone tool's call: "/alarm 7 45 Wake up",
// "/calendar", "/addevent Dentist", "/photo Your plant", "/taskertasks", "/tasker Lights room=hall",
// each followed by the rest of the message.
// With "/later" before it, the ask skips the app's open threads, as a routine's does, and the
// thread says its id first (stream) so the test can hand the app its push.
func (s *Server) shortAsk(ctx context.Context, sess *session, text string, stream func(string) bool) (string, bool) {
	viewers := !strings.Contains(text, "/later ")
	var noted []func(string)
	if !viewers {
		noted = append(noted, func(id string) { stream("Left for the phone: ask " + id + ". ") })
	}
	for _, t := range []string{"/alarm ", "/calendar", "/addevent ", "/photo ", "/taskertasks", "/tasker "} {
		i := strings.Index(text, t)
		if i < 0 {
			continue
		}
		rest := strings.TrimSpace(text[i+len(t):])
		var name string
		payload := map[string]any{}
		switch t {
		case "/alarm ":
			var h, m int
			var label string
			if n, _ := fmt.Sscanf(rest, "%d %d", &h, &m); n != 2 {
				return "That alarm needs an hour and a minute.", true
			}
			if parts := strings.SplitN(rest, " ", 3); len(parts) == 3 {
				label = parts[2]
			}
			name, payload = "alarm", map[string]any{"hour": h, "minute": m, "label": label, "why": "You asked for it"}
		case "/calendar":
			day := time.Now().Format("2006-01-02")
			next := time.Now().AddDate(0, 0, 2).Format("2006-01-02")
			name, payload = "calendar_events", map[string]any{"start": day + "T00:00", "end": next + "T00:00", "why": "To see what's on"}
		case "/addevent ":
			at := time.Now().AddDate(0, 0, 1).Format("2006-01-02")
			name, payload = "add_calendar_event", map[string]any{"title": rest, "start": at + "T09:00", "end": at + "T10:00", "all_day": false, "why": "You asked me to book it in"}
		case "/photo ":
			name, payload = "photo", map[string]any{"why": rest}
		case "/taskertasks":
			name, payload = "tasker_tasks", map[string]any{"why": "To see what I can run"}
		case "/tasker ":
			// "/tasker Lights room=kitchen level=3": the task, then its inputs.
			fields := strings.Fields(rest)
			if len(fields) == 0 {
				return "Which task?", true
			}
			inputs := map[string]any{}
			for _, f := range fields[1:] {
				if k, v, ok := strings.Cut(f, "="); ok {
					inputs[k] = v
				}
			}
			name, payload = "tasker_run", map[string]any{"task": fields[0], "inputs": inputs, "why": "You asked me to"}
		}
		return phoneReply(name, s.askPhone(ctx, sess, name, payload, viewers, noted...)), true
	}
	return "", false
}
