// Command hermes-android-bridge is the only service the Hermes Android app
// talks to. It runs next to the Hermes gateway (same pod, same UID) and proxies
// the gateway's JSON-RPC WebSocket with device auth, tickets and push.
//
// Usage:
//
//	hermes-android-bridge serve            run the bridge
//	hermes-android-bridge pair             print a one-time pairing code and QR code
//	hermes-android-bridge devices          list paired devices
//	hermes-android-bridge revoke <id>      revoke a device
//	hermes-android-bridge audit [n]        show the newest approval log entries
//	hermes-android-bridge version          print the version
//
// Configuration comes from the environment; see internal/config.
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"text/tabwriter"
	"time"

	"rsc.io/qr"

	"github.com/RashKash103/hermes-android/bridge/internal/api"
	"github.com/RashKash103/hermes-android/bridge/internal/approvals"
	"github.com/RashKash103/hermes-android/bridge/internal/auth"
	"github.com/RashKash103/hermes-android/bridge/internal/config"
	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/hermesadmin"
	"github.com/RashKash103/hermes-android/bridge/internal/hermesplugin"
	"github.com/RashKash103/hermes-android/bridge/internal/inbox"
	"github.com/RashKash103/hermes-android/bridge/internal/installer"
	"github.com/RashKash103/hermes-android/bridge/internal/keys"
	"github.com/RashKash103/hermes-android/bridge/internal/mainthread"
	"github.com/RashKash103/hermes-android/bridge/internal/memwrites"
	"github.com/RashKash103/hermes-android/bridge/internal/phoneasks"
	"github.com/RashKash103/hermes-android/bridge/internal/proxy"
	"github.com/RashKash103/hermes-android/bridge/internal/push"
	"github.com/RashKash103/hermes-android/bridge/internal/store"
	"github.com/RashKash103/hermes-android/bridge/internal/threads"
)

// version is set at build time with -ldflags "-X main.version=...".
var version = "dev"

func main() {
	if err := run(os.Args[1:], os.Stdout, os.Getenv); err != nil {
		fmt.Fprintln(os.Stderr, "error:", err)
		os.Exit(1)
	}
}

func run(args []string, out io.Writer, getenv func(string) string) error {
	if len(args) == 0 {
		args = []string{"serve"}
	}
	// Needs no configuration: it runs in an init container that shares only Hermes' data volume.
	// Also configuration-free: an init container decrypts the stored keys for Hermes' start.
	if args[0] == "decrypt-keys" {
		return decryptKeys(args[1:], out)
	}
	if args[0] == "install-plugin" {
		if len(args) != 2 {
			return errors.New("usage: install-plugin <hermes plugins dir>")
		}
		if err := hermesplugin.Install(args[1]); err != nil {
			return err
		}
		fmt.Fprintf(out, "installed %s in %s; enable it with plugins.enabled: [%s]\n", hermesplugin.Name, args[1], hermesplugin.Name)
		return nil
	}
	cfg, err := config.FromEnv(getenv)
	if err != nil {
		return err
	}
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	switch args[0] {
	case "serve":
		return serve(ctx, cfg)
	case "pair":
		return pair(ctx, cfg, out)
	case "devices":
		return devices(ctx, cfg, out)
	case "revoke":
		if len(args) != 2 {
			return errors.New("usage: revoke <device id>")
		}
		return withStore(ctx, cfg, func(s *store.Store) error {
			if err := s.RevokeDevice(ctx, args[1]); err != nil {
				return err
			}
			fmt.Fprintln(out, "revoked", args[1])
			return nil
		})
	case "audit":
		n := 50
		if len(args) == 2 {
			if n, err = strconv.Atoi(args[1]); err != nil || n <= 0 {
				return errors.New("usage: audit [count]")
			}
		}
		return audit(ctx, cfg, out, n)
	case "version":
		fmt.Fprintln(out, version)
		return nil
	default:
		return fmt.Errorf("unknown command %q", args[0])
	}
}

func newLogger(cfg *config.Config) *slog.Logger {
	if cfg.LogFormat == "text" {
		return slog.New(slog.NewTextHandler(os.Stderr, nil))
	}
	return slog.New(slog.NewJSONHandler(os.Stderr, nil))
}

func withStore(ctx context.Context, cfg *config.Config, fn func(*store.Store) error) error {
	s, err := store.Open(ctx, cfg.DBPath)
	if err != nil {
		return fmt.Errorf("open %s: %w", cfg.DBPath, err)
	}
	defer s.Close()
	return fn(s)
}

func serve(ctx context.Context, cfg *config.Config) error {
	log := newLogger(cfg)
	slog.SetDefault(log)
	log.Info("starting", "version", version, "listen", cfg.Listen, "control_socket", cfg.ControlSocket)
	// No default sign-in: a bridge exposed with HERMES_BRIDGE_AUTH forgotten must not start open.
	if cfg.Auth == "" {
		return errors.New("set HERMES_BRIDGE_AUTH: none (reachable only over a VPN), oidc, token or basic")
	}

	s, err := store.Open(ctx, cfg.DBPath)
	if err != nil {
		return fmt.Errorf("open %s: %w", cfg.DBPath, err)
	}
	defer s.Close()

	dialer := &gateway.Dialer{Control: &gateway.Control{SocketPath: cfg.ControlSocket}}
	gw := &gatewayState{}
	gw.set(errors.New("not checked yet"))

	senders := map[string]push.Sender{}
	if cfg.FCMServiceAccountFile != "" {
		key, err := os.ReadFile(cfg.FCMServiceAccountFile)
		if err != nil {
			return fmt.Errorf("read FCM service account: %w", err)
		}
		fcm, err := push.NewFCMFromServiceAccount(ctx, key)
		if err != nil {
			return fmt.Errorf("FCM service account: %w", err)
		}
		senders["fcm"] = fcm
	}
	var up *push.UnifiedPush
	if cfg.UnifiedPushEnabled() {
		up = &push.UnifiedPush{AllowedHosts: cfg.UnifiedPushAllowList(), AllowHTTP: cfg.UnifiedPushHTTP}
		if up.AllowedHosts == nil {
			log.Warn("UNIFIEDPUSH_ALLOWED_HOSTS is *: a paired phone can make the bridge POST to any host, internal ones included; list your distributor's host instead")
		}
		if up.AllowHTTP {
			log.Warn("UNIFIEDPUSH_ALLOW_HTTP=1: pushes may go over plain http; for local testing only")
		}
		senders["unifiedpush"] = up
	}
	fcmEnabled := senders["fcm"] != nil
	log.Info("push transports", "fcm", fcmEnabled, "unifiedpush", up != nil)

	// Prompts and finished turns across every thread, from the hermes-android plugin. A phone
	// showing the thread already sees them there, so it gets no push for it.
	foreground := api.NewForeground()
	watcher := &inbox.Watcher{
		Dialer: dialer,
		Log:    log,
		Push: &push.Dispatcher{
			Store:   s,
			Senders: senders,
			Log:     log,
			Skip: func(device string, p push.Payload) bool {
				return p.Kind != push.KindResolved && p.SessionID != "" && foreground.Showing(device, p.SessionID)
			},
		},
	}

	// Hermes going and coming back, for the phones (push.KindStatus).
	status := &push.Status{Push: &push.Dispatcher{Store: s, Senders: senders, Log: log}, Log: log}
	identify := func(ctx context.Context) error {
		_, err := dialer.Control.Identify(ctx)
		return err
	}

	inst, err := newInstaller(cfg, dialer)
	if err != nil {
		return fmt.Errorf("installer: %w", err)
	}
	userAuth, err := cfg.UserAuth(&http.Client{Timeout: 15 * time.Second})
	if err != nil {
		return fmt.Errorf("sign-in: %w", err)
	}
	log.Info("sign-in", "method", userAuth.Method().Type, "issuer", userAuth.Method().Issuer)

	sockets := &proxy.Handler{Dialer: dialer, Log: log, ApprovalOpen: watcher.ApprovalOpen,
		Paired: func(ctx context.Context, deviceID string) bool {
			_, err := s.Device(ctx, deviceID)
			// Only a missing or revoked row closes the socket; a database hiccup doesn't.
			return !errors.Is(err, store.ErrNotFound)
		},
	}
	server := &api.Server{
		Version:    version,
		UserAuth:   userAuth,
		Store:      s,
		Verifier:   &auth.Verifier{Store: s, Log: log},
		WebSocket:  sockets,
		Sockets:    sockets,
		FCMEnabled: fcmEnabled,
		Gateway:    identify,
		Log:        log,
		Main:       &mainthread.Resolver{HermesHome: cfg.HermesHome, Key: cfg.MainKey},
		Approvals:  &approvals.Responder{Dialer: dialer},
		Threads:    &threads.Client{Dialer: dialer, ApprovalOpen: watcher.ApprovalOpen},
		Memory:     &memwrites.Store{Home: cfg.HermesHome, Dialer: dialer},
		PhoneAsks:  &phoneasks.Store{Dialer: dialer},
		Hermes:     &hermesadmin.Client{Dialer: dialer},
		Refresher:  &hermesadmin.Client{Dialer: dialer},
		Installer:  inst,
		Artifacts:  filepath.Join(cfg.HermesHome, "hermes-android", "artifacts"),
		Inbox:      watcher,
		Describer:  &inbox.Describer{Dialer: dialer},
		Foreground: foreground,
		Ready:      gw.get,
	}
	if up != nil {
		server.UnifiedPush = up
	}
	if cfg.PublicURL != "" {
		method, err := cfg.AuthMethod()
		if err != nil {
			return err
		}
		server.Invite = func(code string) string { return config.PairingURI(cfg.PublicURL, code, method) }
		server.PairingTTL = cfg.PairingTTL
	}
	httpServer := &http.Server{
		Addr:              cfg.Listen,
		Handler:           server.Handler(),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       120 * time.Second,
		MaxHeaderBytes:    64 << 10,
	}
	errc := make(chan error, 1)
	go func() { errc <- httpServer.ListenAndServe() }()
	log.Info("listening", "addr", cfg.Listen)
	// The port is open before the gateway answers: the bridge may share a pod with Hermes's
	// Webapp, and a sidecar that isn't listening would hold that pod unready.
	go func() {
		if waitForGateway(ctx, log, dialer, gw) {
			go watcher.Run(ctx)
			status.Say(ctx, push.StateUp)
			// Down after about half a minute without an answer: a restart of Hermes alone.
			go status.Watch(ctx, identify, 15*time.Second, 2)
		}
	}()
	select {
	case err := <-errc:
		return err
	case <-ctx.Done():
	}
	log.Info("shutting down")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	// Phones hear it's going before it goes, so they don't take the gap for a failure. Only a
	// clean stop can say so: a crash or a lost machine can't.
	sayCtx, sayCancel := context.WithTimeout(shutdownCtx, 3*time.Second)
	status.Say(sayCtx, push.StateDown)
	sayCancel()
	return httpServer.Shutdown(shutdownCtx)
}

// gatewayState is why the bridge can't serve yet, or nil once it has reached a compatible
// gateway.
type gatewayState struct{ err atomic.Pointer[error] }

func (g *gatewayState) set(err error) { g.err.Store(&err) }

func (g *gatewayState) get() error {
	if p := g.err.Load(); p != nil {
		return *p
	}
	return nil
}

// waitForGateway runs the preflight check until it passes, then marks the bridge ready. It
// never gives up: an unreachable or incompatible gateway leaves the bridge answering 503 (and
// logging why) rather than exiting, so a restart loop can't take a shared pod down. It
// returns false only when ctx ends first.
func waitForGateway(ctx context.Context, log *slog.Logger, d *gateway.Dialer, state *gatewayState) bool {
	start := time.Now()
	backoff := time.Second
	for {
		pctx, cancel := context.WithTimeout(ctx, 20*time.Second)
		id, err := gateway.Preflight(pctx, d)
		cancel()
		if err == nil {
			state.set(nil)
			log.Info("gateway compatible", "instance", id.InstanceID, "code_sha", id.CodeSHA, "api_origin", id.APIOrigin)
			return true
		}
		state.set(err)
		if _, ok := errors.AsType[*gateway.IncompatibleError](err); ok {
			log.Error("gateway incompatible; serving 503 until it changes", "err", err)
			backoff = time.Minute
		} else {
			log.Warn("gateway not ready, retrying", "err", err, "in", backoff)
			// Every 15 seconds at first, then once a minute: a gateway down for long is logged
			// without flooding.
			limit := 15 * time.Second
			if time.Since(start) > 5*time.Minute {
				limit = time.Minute
			}
			backoff = min(backoff*2, limit)
		}
		select {
		case <-ctx.Done():
			return false
		case <-time.After(backoff):
		}
	}
}

func pair(ctx context.Context, cfg *config.Config, out io.Writer) error {
	if cfg.PublicURL == "" {
		return errors.New("HERMES_BRIDGE_PUBLIC_URL must be set so the app knows where to connect")
	}
	return withStore(ctx, cfg, func(s *store.Store) error {
		code, err := s.NewPairingCode(ctx, cfg.PairingTTL)
		if err != nil {
			return err
		}
		method, err := cfg.AuthMethod()
		if err != nil {
			return err
		}
		uri := config.PairingURI(cfg.PublicURL, code, method)
		qrCode, err := qr.Encode(uri, qr.M)
		if err != nil {
			return err
		}
		fmt.Fprintln(out, renderQR(qrCode))
		fmt.Fprintf(out, "Bridge: %s\nCode:   %s\nValid for %s, once.\n", cfg.PublicURL, code, cfg.PairingTTL)
		if method.Type != "none" {
			fmt.Fprintf(out, "Sign-in: %s %s\n", method.Type, method.Issuer)
		}
		fmt.Fprintf(out, "Link:   %s\n", uri)
		return nil
	})
}

// renderQR draws a QR code with half-block characters, two modules per line,
// inverted so it scans on dark terminals.
func renderQR(c *qr.Code) string {
	const quiet = 2
	size := c.Size
	black := func(x, y int) bool {
		if x < 0 || y < 0 || x >= size || y >= size {
			return false
		}
		return c.Black(x, y)
	}
	var b []byte
	for y := -quiet; y < size+quiet; y += 2 {
		for x := -quiet; x < size+quiet; x++ {
			top, bottom := black(x, y), black(x, y+1)
			switch {
			case top && bottom:
				b = append(b, ' ')
			case top:
				b = append(b, "▄"...)
			case bottom:
				b = append(b, "▀"...)
			default:
				b = append(b, "█"...)
			}
		}
		b = append(b, '\n')
	}
	return string(b)
}

func devices(ctx context.Context, cfg *config.Config, out io.Writer) error {
	return withStore(ctx, cfg, func(s *store.Store) error {
		list, err := s.Devices(ctx)
		if err != nil {
			return err
		}
		tw := tabwriter.NewWriter(out, 0, 4, 2, ' ', 0)
		fmt.Fprintln(tw, "ID\tNAME\tPUSH\tPAIRED\tLAST SEEN\tSTATUS")
		for _, d := range list {
			seen, status := "never", "active"
			if d.LastSeenAt != nil {
				seen = d.LastSeenAt.Format(time.DateTime)
			}
			if d.RevokedAt != nil {
				status = "revoked " + d.RevokedAt.Format(time.DateOnly)
			}
			fmt.Fprintf(tw, "%s\t%s\t%s\t%s\t%s\t%s\n", d.ID, d.Name, d.PushTransport, d.CreatedAt.Format(time.DateOnly), seen, status)
		}
		return tw.Flush()
	})
}

func audit(ctx context.Context, cfg *config.Config, out io.Writer, n int) error {
	return withStore(ctx, cfg, func(s *store.Store) error {
		entries, err := s.AuditLog(ctx, n)
		if err != nil {
			return err
		}
		tw := tabwriter.NewWriter(out, 0, 4, 2, ' ', 0)
		fmt.Fprintln(tw, "TIME\tDEVICE\tREQUEST\tACTION\tDETAIL")
		for _, e := range entries {
			fmt.Fprintf(tw, "%s\t%s\t%s\t%s\t%s\n", e.At.Format(time.DateTime), e.DeviceID, e.RequestID, e.Action, e.Detail)
		}
		return tw.Flush()
	})
}

// newInstaller is the installer the config names: Hermes itself, or an installer plugin.
func newInstaller(cfg *config.Config, dialer *gateway.Dialer) (installer.Installer, error) {
	if cfg.InstallerPlugin != "" {
		p := &installer.Plugin{ID: cfg.InstallerPlugin, Dialer: dialer}
		if cfg.KeyRecipient != "" {
			r, err := keys.ParseRecipient(cfg.KeyRecipient)
			if err != nil {
				return nil, err
			}
			p.Recipient = r
		}
		return p, nil
	}
	return &installer.Hermes{Dialer: dialer}, nil
}

// decryptKeys: decrypt-keys --identity FILE --prefix MCP_[,PLUGIN_] [--plugin-keys] [--hermes-keys] [--endpoint-keys] --out FILE DIR.
// Writes the export lines for a shell to source before Hermes starts, readable by its owner only.
// --plugin-keys also takes plugins' keys (secrets/plugins/<plugin>/<NAME>.age), under any name
// Hermes itself never reads. --hermes-keys also takes Hermes' own keys (secrets/hermes/<NAME>.age),
// only those on the fixed list the phone may set. --endpoint-keys also takes the keys of the model
// endpoints the phone adds (secrets/endpoints/CUSTOM_ENDPOINT_<NAME>_API_KEY.age).
func decryptKeys(args []string, out io.Writer) error {
	fs := flag.NewFlagSet("decrypt-keys", flag.ContinueOnError)
	identity := fs.String("identity", "", "age identity (private key) file")
	prefix := fs.String("prefix", "MCP_", "comma-separated name prefixes a key may have")
	dest := fs.String("out", "", "file to write the export lines to")
	pluginKeys := fs.Bool("plugin-keys", false, "also take plugins' keys, under names Hermes itself never reads")
	hermesKeys := fs.Bool("hermes-keys", false, "also take Hermes' own provider keys, those the phone may set")
	endpointKeys := fs.Bool("endpoint-keys", false, "also take the keys of the model endpoints the phone adds")
	if err := fs.Parse(args); err != nil {
		return err
	}
	if *identity == "" || *dest == "" || fs.NArg() != 1 {
		return errors.New("usage: decrypt-keys --identity FILE [--prefix MCP_] [--plugin-keys] [--hermes-keys] [--endpoint-keys] --out FILE DIR")
	}
	f, err := os.OpenFile(*dest, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0o600)
	if err != nil {
		return err
	}
	var allow func(string) error
	if *pluginKeys {
		allow = hermesplugin.PluginKeyName
	}
	var hermes func(string) error
	if *hermesKeys {
		hermes = hermesplugin.HermesKeyName
	}
	var endpoint func(string) error
	if *endpointKeys {
		endpoint = hermesplugin.EndpointKeyName
	}
	n, err := keys.DecryptDir(*identity, fs.Arg(0), strings.Split(*prefix, ","), allow, hermes, endpoint, f, os.Stderr)
	if cerr := f.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		return err
	}
	fmt.Fprintf(out, "decrypted %d keys into %s\n", n, *dest)
	return nil
}
