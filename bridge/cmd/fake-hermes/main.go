// Command fake-hermes runs the in-process fake Hermes gateway for local
// development, so the bridge and the app can run without a real Hermes.
//
//	go run ./cmd/fake-hermes -dir /tmp/fake-hermes
//	HERMES_CONTROL_SOCKET=/tmp/fake-hermes/gateway.sock HERMES_BRIDGE_AUTH=none go run ./cmd/hermes-android-bridge serve
//
// See package fakegateway for the prompt keywords that script turns.
package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"log/slog"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"github.com/RashKash103/hermes-android/bridge/internal/fakegateway"
)

func main() {
	dir := flag.String("dir", "/tmp/fake-hermes", "directory for gateway.sock")
	delay := flag.Duration("delay", 40*time.Millisecond, "pause between streamed words")
	flag.Parse()
	if err := os.MkdirAll(*dir, 0o700); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	log := slog.New(slog.NewTextHandler(os.Stderr, nil))
	s, err := fakegateway.Start(fakegateway.Options{Dir: *dir, DeltaDelay: *delay, Log: log})
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	defer s.Close()
	dm := s.CreateSession("matrix", "", "Good morning", "Morning! You have two meetings today.")
	if err := writeRouting(*dir, dm); err != nil {
		log.Warn("could not write sessions.json; the bridge won't find a Main thread", "err", err)
	}
	s.CreateSession("gui", "Plan the garden", "What should I plant in March?", "Peas, spinach and onions do well in March.")
	log.Info("fake Hermes gateway running", "control_socket", s.SocketPath(), "api_origin", s.APIOrigin())
	ch := make(chan os.Signal, 1)
	signal.Notify(ch, syscall.SIGINT, syscall.SIGTERM)
	<-ch
}

// writeRouting records the Matrix DM the way Hermes mirrors gateway routing
// (<HERMES_HOME>/sessions/sessions.json), so a bridge with HERMES_HOME set to the same
// directory resolves it as the Main thread.
func writeRouting(home, sessionID string) error {
	dir := filepath.Join(home, "sessions")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	origin := map[string]any{"platform": "matrix", "chat_id": "!fake:example.org", "chat_type": "dm", "thread_id": nil}
	entries := map[string]any{
		"agent:main:matrix:dm:!fake:example.org": map[string]any{
			"session_key": "agent:main:matrix:dm:!fake:example.org", "session_id": sessionID,
			"platform": "matrix", "chat_type": "dm", "origin": origin,
		},
	}
	b, err := json.Marshal(entries)
	if err != nil {
		return err
	}
	return os.WriteFile(filepath.Join(dir, "sessions.json"), b, 0o600)
}
