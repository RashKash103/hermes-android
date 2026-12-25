// Package fakegateway is an in-process stand-in for the Hermes v1.1.1 gateway:
// the control socket (identify, session-ticket) and the ticketed JSON-RPC
// WebSocket with sessions, scripted turns, approvals, clarify questions and
// server requests.
//
// It follows the wire shapes in docs/spikes/protocol.md and is used by the
// bridge's tests and by `go run ./cmd/fake-hermes` for running the app on an
// emulator without a real Hermes.
//
// Prompts drive scripted turns. Include these words in the prompt text:
//
//	/tool     run a fake terminal tool call
//	/approve  ask for approval before the tool call (a message sent while a turn runs waits in a queue, as in Hermes 1.1)
//	/schedule ask Hermes 1.1's "Schedule these jobs?" card (two jobs; the reply names those kept)
//	/clarify  ask a clarify question
//	/sudo     send a sudo server request
//	/think    stream reasoning first
//	/slow     slow down streaming (for interrupt tests)
//	/hold     keep working until a file named "release" is in the gateway's folder
//	/vanish   start the turn, then drop it without a reply (a restart mid-turn); sent
//	          again, it's answered
//	/fail     end the turn with an error
package fakegateway

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"time"
)

// Options configures a fake gateway.
type Options struct {
	// Dir is where gateway.sock is created. Required.
	Dir string
	// Addr is the TCP listen address, default 127.0.0.1:0.
	Addr string
	// DeltaDelay is the pause between streamed words. Default 5 ms.
	DeltaDelay time.Duration
	// PromptTimeout bounds approval/clarify/sudo waits. Default 300 s.
	PromptTimeout time.Duration
	// NoPlugin leaves out the hermes-android plugin (hermes-plugin/hermes-android): no
	// plugin.hermes-android.* events, and its prompts method is unknown.
	NoPlugin bool
	Log      *slog.Logger
}

// Server is a running fake gateway.
type Server struct {
	phoneAsks  map[string]*phoneAsk // a routine's asks waiting on a phone in the background (phonetools.go)
	pictures   []fakePicture        // made through the plugin's make_image, newest last
	procCount  int
	vanished   map[string]bool // session and text of each "/vanish" turn dropped once
	added      []release       // releases added through the "/releases" dashboard's form
	liveRuns   int             // how often the "/live" dashboard's script has run
	restores   []string        // rollback.restore calls that went through: "session hash file"
	opts       Options
	InstanceID string
	ProfileID  string

	ctlLn  net.Listener
	apiLn  net.Listener
	httpSv *http.Server

	mu       sync.Mutex
	tickets  map[string]time.Time
	sessions map[string]*session
	// temporary holds the ids set_temporary marked, as temporary.py keeps them: a new thread is
	// marked before its first message, before this fake has a session for it.
	temporaryIDs map[string]bool
	order        []string // session ids, creation order
	conns        map[*conn]struct{}
	// broadcasts records global events sent, for tests.
	broadcasts []map[string]any
	// spoken is what the plugin's speak was asked to say, for tests.
	spoken []string
	// skin is the gateway's current skin: gateway.ready reports it, skin.changed replaces it.
	skin fakeSkin
	// calls counts model calls, to vary the thinking phrase.
	calls int
	// childCount numbers delegated children.
	childCount int
	// projects are the profile's projects.db rows; the seqs number change broadcasts.
	projects               []*project
	projectSeq, sessionSeq int64
	// PeerAllowed simulates the SO_PEERCRED same-user check. Default: allowed.
	peerAllowed bool
	// Received records every frame clients sent, for assertions.
	received []json.RawMessage
	closed   bool
	// artifacts is what the plugin keeps of each show_artifact id: its newest version.
	artifacts map[string]map[string]any
	inputs    map[string][]byte // pictures messages carried, by the path Hermes keeps them at
	// trackers are the plugin's progress trackers (show_progress), by ref.
	trackers map[string]map[string]any
	// cron is the profile's scheduled jobs (cron.manage); nil until first read.
	cron []map[string]any
	// cronRuns are each job's run sessions, oldest first (plugin.hermes-android.cron_runs).
	cronRuns map[string][]string
	// admin is what the app's admin edits changed.
	admin adminState
}

// Start launches the control socket and the WebSocket listener.
func Start(opts Options) (*Server, error) {
	if opts.Dir == "" {
		return nil, errors.New("fakegateway: Dir is required")
	}
	if opts.Addr == "" {
		opts.Addr = "127.0.0.1:0"
	}
	if opts.DeltaDelay == 0 {
		opts.DeltaDelay = 5 * time.Millisecond
	}
	if opts.PromptTimeout == 0 {
		opts.PromptTimeout = 300 * time.Second
	}
	if opts.Log == nil {
		opts.Log = slog.New(slog.DiscardHandler)
	}
	s := &Server{
		opts:         opts,
		InstanceID:   randomHex(16),
		ProfileID:    opts.Dir,
		tickets:      map[string]time.Time{},
		sessions:     map[string]*session{},
		temporaryIDs: map[string]bool{},
		conns:        map[*conn]struct{}{},
		peerAllowed:  true,
		skin:         defaultSkin(),
	}
	sock := filepath.Join(opts.Dir, "gateway.sock")
	_ = os.Remove(sock)
	ctl, err := (&net.ListenConfig{}).Listen(context.Background(), "unix", sock)
	if err != nil {
		return nil, err
	}
	_ = os.Chmod(sock, 0o600)
	api, err := (&net.ListenConfig{}).Listen(context.Background(), "tcp", opts.Addr)
	if err != nil {
		_ = ctl.Close()
		return nil, err
	}
	s.ctlLn, s.apiLn = ctl, api
	mux := http.NewServeMux()
	mux.HandleFunc("/api/ws", s.serveWS)
	s.httpSv = &http.Server{Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	go s.serveControl()
	go func() { _ = s.httpSv.Serve(api) }()
	return s, nil
}

// SocketPath is the control socket path.
func (s *Server) SocketPath() string { return filepath.Join(s.opts.Dir, "gateway.sock") }

// APIOrigin is the loopback origin the WebSocket is served on.
func (s *Server) APIOrigin() string { return "http://" + s.apiLn.Addr().String() }

// SetPeerAllowed toggles the simulated same-user check on the control socket.
func (s *Server) SetPeerAllowed(ok bool) { s.mu.Lock(); s.peerAllowed = ok; s.mu.Unlock() }

// Restart simulates a gateway restart: a new instance ID, all tickets revoked,
// all sockets closed. Sessions survive, but their replay epochs change.
func (s *Server) Restart() {
	s.mu.Lock()
	s.InstanceID = randomHex(16)
	s.tickets = map[string]time.Time{}
	conns := make([]*conn, 0, len(s.conns))
	for c := range s.conns {
		conns = append(conns, c)
	}
	for _, sess := range s.sessions {
		sess.epoch = randomHex(8)
		sess.events = nil
		sess.subs = map[*conn]string{}
	}
	s.mu.Unlock()
	for _, c := range conns {
		go c.close(1012, "restart")
	}
}

// Received returns every frame clients have sent so far.
func (s *Server) Received() []json.RawMessage {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]json.RawMessage(nil), s.received...)
}

// ConnCount is the number of open WebSocket connections.
func (s *Server) ConnCount() int { s.mu.Lock(); defer s.mu.Unlock(); return len(s.conns) }

// Close stops everything.
func (s *Server) Close() error {
	s.mu.Lock()
	s.closed = true
	conns := make([]*conn, 0, len(s.conns))
	for c := range s.conns {
		conns = append(conns, c)
	}
	s.mu.Unlock()
	for _, c := range conns {
		c.close(1001, "shutdown")
	}
	_ = s.ctlLn.Close()
	return s.httpSv.Close()
}

// ---- control socket ----

func (s *Server) serveControl() {
	for {
		c, err := s.ctlLn.Accept()
		if err != nil {
			return
		}
		go s.handleControl(c)
	}
}

func (s *Server) handleControl(c net.Conn) {
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(2 * time.Second))
	line, err := bufio.NewReaderSize(c, 64<<10).ReadBytes('\n')
	if err != nil && len(line) == 0 {
		return
	}
	reply := s.controlReply(line)
	out, _ := json.Marshal(reply)
	_, _ = c.Write(append(out, '\n'))
}

// ControlReply computes the reply for one raw request line. Exposed so tests
// can check it against Hermes's control-socket vectors.
func (s *Server) controlReply(line []byte) map[string]any {
	var generic any
	if err := json.Unmarshal(line, &generic); err != nil {
		return map[string]any{"ok": false, "protocol": 1, "error": "JSONDecodeError: " + err.Error()}
	}
	req, ok := generic.(map[string]any)
	if !ok {
		return map[string]any{"ok": false, "protocol": 1, "error": "ValueError: request must be a JSON object"}
	}
	id := req["id"]
	fail := func(msg string) map[string]any {
		return map[string]any{"ok": false, "protocol": 1, "id": id, "error": msg}
	}
	verb, _ := req["verb"].(string)
	switch verb {
	case "identify":
		s.mu.Lock()
		defer s.mu.Unlock()
		return map[string]any{"ok": true, "protocol": 1, "id": id, "result": map[string]any{
			"runtime_protocol": 1, "state": "ready", "instance_id": s.InstanceID, "authority_epoch": 3,
			"api_origin": s.APIOrigin(), "supervisor": "none",
			"capabilities":    []string{"session-authority-v1", "durable-admission-v1", "event-replay-v1"},
			"code_sha":        "fakegateway",
			"served_profiles": []map[string]string{{"home": s.ProfileID, "profile_id": s.ProfileID}},
			"pid":             os.Getpid(),
		}}
	case "session-ticket":
		for k := range req {
			if k != "protocol" && k != "id" && k != "verb" && k != "params" {
				return fail("PermissionError: invalid bootstrap envelope")
			}
		}
		if p, ok := req["protocol"].(float64); !ok || p != 1 {
			return fail("PermissionError: invalid bootstrap envelope")
		}
		params, ok := req["params"].(map[string]any)
		if !ok {
			return fail("PermissionError: invalid bootstrap parameters")
		}
		purpose, _ := params["purpose"].(string)
		profile, _ := params["profile_id"].(string)
		instance, _ := params["instance_id"].(string)
		if purpose == "" || profile == "" || instance == "" {
			return fail("PermissionError: invalid bootstrap parameters")
		}
		if rw, ok := params["restart_wait"]; ok && rw != "refuse" {
			return fail("PermissionError: invalid bootstrap parameters")
		}
		s.mu.Lock()
		defer s.mu.Unlock()
		if !s.peerAllowed {
			return fail("PermissionError: authenticated runtime bootstrap unavailable")
		}
		if instance != s.InstanceID {
			return fail("PermissionError: stale runtime instance")
		}
		if profile != s.ProfileID || purpose != "interactive" {
			return fail("PermissionError: bootstrap binding rejected")
		}
		ticket := randomToken()
		s.tickets[ticket] = time.Now().Add(30 * time.Second)
		return map[string]any{"ok": true, "protocol": 1, "id": id, "result": map[string]any{
			"ticket": ticket, "expires_in_seconds": 30, "instance_id": s.InstanceID,
			"profile_id": s.ProfileID, "runtime_protocol": 1,
		}}
	default:
		return fail(fmt.Sprintf("unknown verb: %q", verb))
	}
}

// redeem consumes a ticket. Tickets are single use and expire after 30 s.
func (s *Server) redeem(ticket string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	exp, ok := s.tickets[ticket]
	delete(s.tickets, ticket)
	return ok && time.Now().Before(exp)
}

func randomHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func randomToken() string {
	b := make([]byte, 32)
	_, _ = rand.Read(b)
	const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
	out := make([]byte, 43)
	for i := range out {
		out[i] = alphabet[int(b[i%32]+byte(i))%64]
	}
	return string(out)
}

// Restores lists the rollback.restore calls that went through, for tests.
func (s *Server) Restores() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]string(nil), s.restores...)
}
