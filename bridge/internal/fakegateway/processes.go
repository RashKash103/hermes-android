package fakegateway

import (
	"context"
	"fmt"
	"strings"
	"time"
)

// A background process the fake's terminal tool started ("/serve" in a message): it prints a line
// a second for two minutes, or until process.kill stops it (terminal_backends/process_registry.py).
type process struct {
	id, command string
	output      strings.Builder
	running     bool
	exitCode    int
	started     time.Time
	cancel      context.CancelFunc
}

// serve starts one background process for the session and returns at once, as terminal with
// background=true does.
func (s *Server) serve(sess *session) {
	s.mu.Lock()
	s.procCount++
	ctx, cancel := context.WithCancel(context.Background())
	p := &process{id: fmt.Sprintf("proc_%d", s.procCount), command: "python3 -m http.server 8000", running: true, started: time.Now(), cancel: cancel}
	if sess.procs == nil {
		sess.procs = map[string]*process{}
	}
	sess.procs[p.id] = p
	s.mu.Unlock()
	go func() {
		defer cancel()
		tick := time.NewTicker(time.Second)
		defer tick.Stop()
		for i := 0; i < 120; i++ {
			line := fmt.Sprintf("127.0.0.1 - - \"GET /health HTTP/1.1\" 200 - (%d)\n", i+1)
			s.mu.Lock()
			if !p.running {
				s.mu.Unlock()
				return
			}
			p.output.WriteString(line)
			s.publishLocked(sess, "agent.terminal.output", map[string]any{"process_id": p.id, "chunk": line})
			s.mu.Unlock()
			select {
			case <-ctx.Done():
				return
			case <-tick.C:
			}
		}
		s.mu.Lock()
		defer s.mu.Unlock()
		if p.running {
			p.running = false
			s.publishLocked(sess, "terminal.close", map[string]any{"process_id": p.id})
		}
	}()
}

// listProcesses is process.list: the session's processes, as list_sessions rows plus output_tail.
func (s *Server) listProcesses(sessionID string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[sessionID]
	if sess == nil {
		return nil, &rpcError{Code: 5010, Message: "session not found"}
	}
	rows := []map[string]any{}
	for _, p := range sess.procs {
		status := "running"
		if !p.running {
			status = "exited"
		}
		out := p.output.String()
		rows = append(rows, map[string]any{"session_id": p.id, "command": p.command, "status": status,
			"uptime_seconds": int(time.Since(p.started).Seconds()), "output_tail": out[max(0, len(out)-4000):], "exit_code": p.exitCode})
	}
	return map[string]any{"processes": rows}, nil
}

// killProcess is process.kill: one process the session owns.
func (s *Server) killProcess(sessionID, id string) (any, *rpcError) {
	s.mu.Lock()
	defer s.mu.Unlock()
	sess := s.sessions[sessionID]
	if sess == nil {
		return nil, &rpcError{Code: 5010, Message: "session not found"}
	}
	p := sess.procs[id]
	if p == nil {
		return nil, &rpcError{Code: 4044, Message: "no such process: " + id}
	}
	if !p.running {
		return map[string]any{"status": "already_exited", "session_id": id, "command": p.command}, nil
	}
	p.running, p.exitCode = false, -15
	p.cancel()
	s.publishLocked(sess, "terminal.close", map[string]any{"process_id": p.id})
	return map[string]any{"status": "killed", "session_id": id, "command": p.command, "exit_code": -15, "termination_source": "process.kill"}, nil
}
