// Command fake-hermes runs the in-process fake Hermes gateway for local
// development, so the bridge and the app can run without a real Hermes.
//
//	go run ./cmd/fake-hermes -dir /tmp/fake-hermes
//	HERMES_CONTROL_SOCKET=/tmp/fake-hermes/gateway.sock go run ./cmd/hermes-android-bridge serve
//
// See package fakegateway for the prompt keywords that script turns.
package main

import (
	"flag"
	"fmt"
	"log/slog"
	"os"
	"os/signal"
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
	s.CreateSession("matrix", "Matrix DM", "Good morning", "Morning! You have two meetings today.")
	s.CreateSession("gui", "Plan the garden", "What should I plant in March?", "Peas, spinach and onions do well in March.")
	log.Info("fake Hermes gateway running", "control_socket", s.SocketPath(), "api_origin", s.APIOrigin())
	ch := make(chan os.Signal, 1)
	signal.Notify(ch, syscall.SIGINT, syscall.SIGTERM)
	<-ch
}
