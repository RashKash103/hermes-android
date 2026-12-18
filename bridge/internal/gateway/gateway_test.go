package gateway

import (
	"context"
	"encoding/json"
	"errors"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/fakegateway"
)

func startFake(t *testing.T) *fakegateway.Server {
	t.Helper()
	// Unix socket paths are limited to ~100 bytes, so use a short temp dir.
	dir, err := tempDir()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { removeAll(dir) })
	s, err := fakegateway.Start(fakegateway.Options{Dir: dir})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = s.Close() })
	return s
}

func TestIdentifyAndTicket(t *testing.T) {
	s := startFake(t)
	c := &Control{SocketPath: s.SocketPath()}
	ctx := context.Background()
	id, err := c.Identify(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if id.InstanceID != s.InstanceID || id.ProfileID() != s.ProfileID || id.APIOrigin != s.APIOrigin() {
		t.Fatalf("identity %+v", id)
	}
	if !strings.HasPrefix(id.WebSocketURL(), "ws://127.0.0.1:") || !strings.HasSuffix(id.WebSocketURL(), "/api/ws") {
		t.Fatalf("ws url %s", id.WebSocketURL())
	}
	tk, err := c.SessionTicket(ctx, id)
	if err != nil {
		t.Fatal(err)
	}
	if tk.ExpiresInSeconds != 30 || tk.Ticket == "" {
		t.Fatalf("ticket %+v", tk)
	}
}

func TestTicketRefusedForOtherUser(t *testing.T) {
	s := startFake(t)
	s.SetPeerAllowed(false)
	c := &Control{SocketPath: s.SocketPath()}
	id, err := c.Identify(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	_, err = c.SessionTicket(context.Background(), id)
	var refused *RefusedError
	if !errors.As(err, &refused) || !strings.Contains(refused.Message, "authenticated runtime bootstrap unavailable") {
		t.Fatalf("got %v", err)
	}
}

func TestSessionTicketRequestMatchesUpstreamShape(t *testing.T) {
	raw, _ := json.Marshal(SessionTicketRequest("/opt/data", "abc"))
	want := `{"protocol":1,"id":1,"verb":"session-ticket","params":{"instance_id":"abc","profile_id":"/opt/data","purpose":"interactive"}}`
	if string(raw) != want {
		t.Fatalf("got  %s\nwant %s", raw, want)
	}
}

func TestIdentityCheck(t *testing.T) {
	good := func() *Identity {
		id := &Identity{RuntimeProtocol: 1, State: "ready", InstanceID: "i", APIOrigin: "http://127.0.0.1:9119",
			Capabilities: []string{"session-authority-v1"}}
		id.ServedProfiles = append(id.ServedProfiles, struct {
			Home      string `json:"home"`
			ProfileID string `json:"profile_id"`
		}{"/opt/data", "/opt/data"})
		return id
	}
	if err := good().Check(); err != nil {
		t.Fatal(err)
	}
	cases := map[string]func(*Identity){
		"runtime protocol 2":   func(i *Identity) { i.RuntimeProtocol = 2 },
		"missing capability":   func(i *Identity) { i.Capabilities = []string{"event-replay-v1"} },
		"no instance":          func(i *Identity) { i.InstanceID = "" },
		"no profiles":          func(i *Identity) { i.ServedProfiles = nil },
		"non-loopback origin":  func(i *Identity) { i.APIOrigin = "http://10.0.0.5:9119" },
		"https origin":         func(i *Identity) { i.APIOrigin = "https://127.0.0.1:9119" },
		"origin without port":  func(i *Identity) { i.APIOrigin = "http://127.0.0.1" },
		"hostname not literal": func(i *Identity) { i.APIOrigin = "http://hermes.local:9119" },
	}
	for name, mutate := range cases {
		t.Run(name, func(t *testing.T) {
			id := good()
			mutate(id)
			var inc *IncompatibleError
			if err := id.Check(); !errors.As(err, &inc) {
				t.Fatalf("got %v", err)
			}
		})
	}
}

// A gateway still starting answers identify without its runtime fields; that is a wait, not an
// incompatibility (seen with real Hermes v1.0.7 when the bridge starts with it).
func TestIdentityCheckWaitsUntilReady(t *testing.T) {
	for _, state := range []string{"", "starting", "draining", "conflict"} {
		id := &Identity{State: state}
		var wait *NotReadyError
		if err := id.Check(); !errors.As(err, &wait) {
			t.Errorf("state %q: got %v, want NotReadyError", state, err)
		}
	}
}

func TestDialReadsReady(t *testing.T) {
	s := startFake(t)
	d := &Dialer{Control: &Control{SocketPath: s.SocketPath()}}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	conn, err := d.Dial(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.WS.CloseNow()
	if !strings.Contains(string(conn.Ready), `"gateway.ready"`) {
		t.Fatalf("ready = %s", conn.Ready)
	}
	// The socket works: ping.
	if err := conn.WS.Write(ctx, websocket.MessageText, []byte(`{"jsonrpc":"2.0","id":1,"method":"gateway.ping"}`)); err != nil {
		t.Fatal(err)
	}
	_, raw, err := conn.WS.Read(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if string(raw) != `{"id":1,"jsonrpc":"2.0","result":{"ok":true}}` {
		t.Fatalf("ping reply %s", raw)
	}
}

func TestTicketIsSingleUse(t *testing.T) {
	s := startFake(t)
	c := &Control{SocketPath: s.SocketPath()}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	id, _ := c.Identify(ctx)
	tk, _ := c.SessionTicket(ctx, id)
	dial := func() (*websocket.Conn, error) {
		ws, _, err := websocket.Dial(ctx, id.WebSocketURL(), &websocket.DialOptions{
			Subprotocols: []string{Subprotocol, TicketProtocolPrefix + tk.Ticket},
		})
		return ws, err
	}
	ws, err := dial()
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := ws.Read(ctx); err != nil {
		t.Fatalf("first dial: %v", err)
	}
	ws.CloseNow()
	ws, err = dial()
	if err != nil {
		t.Fatal(err)
	}
	_, _, err = ws.Read(ctx)
	if websocket.CloseStatus(err) != 4403 {
		t.Fatalf("reused ticket: got %v, want close 4403", err)
	}
}

func TestDialAfterRestart(t *testing.T) {
	s := startFake(t)
	d := &Dialer{Control: &Control{SocketPath: s.SocketPath()}}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	first, err := d.Dial(ctx)
	if err != nil {
		t.Fatal(err)
	}
	old := first.Identity.InstanceID
	s.Restart()
	if _, _, err := first.WS.Read(ctx); err == nil {
		t.Fatal("old socket still open after restart")
	}
	second, err := d.Dial(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer second.WS.CloseNow()
	if second.Identity.InstanceID == old {
		t.Fatal("instance id did not change")
	}
}

func TestCheckReady(t *testing.T) {
	for name, frame := range map[string]string{
		"not json":        `nope`,
		"not an event":    `{"jsonrpc":"2.0","id":1,"result":{}}`,
		"other event":     `{"jsonrpc":"2.0","method":"event","params":{"type":"message.delta","payload":{}}}`,
		"no authority":    `{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{"session_authority":false}}}`,
		"payload not obj": `{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":[]}}`,
	} {
		if err := checkReady([]byte(frame)); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
}

func TestPreflight(t *testing.T) {
	s := startFake(t)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	id, err := Preflight(ctx, &Dialer{Control: &Control{SocketPath: s.SocketPath()}})
	if err != nil {
		t.Fatal(err)
	}
	if id.InstanceID != s.InstanceID {
		t.Fatal("wrong identity")
	}
}

func TestPreflightMissingCapability(t *testing.T) {
	s := startFake(t)
	saved := RequiredRuntimeCapabilities
	RequiredRuntimeCapabilities = append(slices.Clone(saved), "teleport-v1")
	defer func() { RequiredRuntimeCapabilities = saved }()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_, err := Preflight(ctx, &Dialer{Control: &Control{SocketPath: s.SocketPath()}})
	var inc *IncompatibleError
	if !errors.As(err, &inc) || !strings.Contains(inc.Reason, "teleport-v1") {
		t.Fatalf("got %v", err)
	}
}
