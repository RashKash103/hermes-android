// Package push delivers ID-only payloads to devices over FCM or UnifiedPush.
//
// Both transports carry the same payload (contract/push-payload.schema.json).
// The app fetches content from the bridge and builds notifications itself.
package push

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"regexp"
	"strconv"

	"github.com/RashKash103/hermes-android/bridge/internal/store"
)

// Kind is the notification kind.
type Kind string

const (
	KindQuestion Kind = "question"
	KindApproval Kind = "approval"
	KindDone     Kind = "done"
	KindError    Kind = "error"
	KindDelivery Kind = "delivery"
	KindResolved Kind = "resolved"
	// KindProgress: a progress tracker changed; Ref names it. The phone shows it only if it's pinned.
	KindProgress Kind = "progress"
	// KindPhone: a routine asks this phone for something (internal/phoneasks); RequestID is the
	// ask's id, which the phone reads through the bridge.
	KindPhone Kind = "phone"
	// KindStatus: the bridge is going down (State "down": it's stopping, or Hermes stopped
	// answering) or is back ("up"). The phone shows no notification: it says so instead of a
	// connection error, and reconnects on up.
	KindStatus Kind = "status"
)

// The States a KindStatus payload carries.
const (
	StateDown = "down"
	StateUp   = "up"
)

var progressRef = regexp.MustCompile(`^[0-9a-f]{16}$`)

// phoneAsk is a routine's ask's id, as the plugin mints it (phone.py).
var phoneAsk = regexp.MustCompile(`^[0-9a-f]{16}$`)

// Version is the payload version.
const Version = 1

// Payload is the wire payload. It must never carry titles or message text.
type Payload struct {
	V         int    `json:"v"`
	Kind      Kind   `json:"kind"`
	ID        string `json:"id"`
	RequestID string `json:"request_id,omitempty"`
	SessionID string `json:"session_id,omitempty"`
	// Ref is a progress tracker's hash (never its id or title), for KindProgress.
	Ref string `json:"ref,omitempty"`
	// State is KindStatus's "down" or "up".
	State string `json:"state,omitempty"`
}

// HighPriority reports whether the payload should wake the device immediately.
func (p Payload) HighPriority() bool {
	return p.Kind == KindQuestion || p.Kind == KindApproval || p.Kind == KindResolved || p.Kind == KindPhone
}

// Data returns the payload as a flat string map, the form FCM data messages require.
func (p Payload) Data() map[string]string {
	m := map[string]string{"v": strconv.Itoa(p.V), "kind": string(p.Kind), "id": p.ID}
	if p.RequestID != "" {
		m["request_id"] = p.RequestID
	}
	if p.SessionID != "" {
		m["session_id"] = p.SessionID
	}
	if p.Ref != "" {
		m["ref"] = p.Ref
	}
	if p.State != "" {
		m["state"] = p.State
	}
	return m
}

// Validate checks the invariants of the schema that Go types do not.
func (p Payload) Validate() error {
	if p.V != Version {
		return fmt.Errorf("unsupported version %d", p.V)
	}
	if p.ID == "" {
		return errors.New("id is required")
	}
	switch p.Kind {
	case KindQuestion, KindApproval, KindResolved:
		if p.RequestID == "" {
			return fmt.Errorf("%s requires request_id", p.Kind)
		}
	case KindDone, KindError, KindDelivery:
		if p.SessionID == "" {
			return fmt.Errorf("%s requires session_id", p.Kind)
		}
	case KindPhone:
		if !phoneAsk.MatchString(p.RequestID) {
			return errors.New("phone requires a 16-hex-digit request_id")
		}
	case KindProgress:
		if !progressRef.MatchString(p.Ref) {
			return errors.New("progress requires a 16-hex-digit ref")
		}
	case KindStatus:
		if p.State != StateDown && p.State != StateUp {
			return errors.New("status requires state down or up")
		}
	default:
		return fmt.Errorf("unknown kind %q", p.Kind)
	}
	return nil
}

// ErrTargetGone means the transport reported the token or endpoint as no
// longer valid. The dispatcher clears it so it is not retried.
var ErrTargetGone = errors.New("push target gone")

// Sender delivers one payload to one target on one transport.
type Sender interface {
	Send(ctx context.Context, target string, p Payload) error
}

// DeviceStore is the subset of the store the dispatcher needs.
type DeviceStore interface {
	ActiveDevices(ctx context.Context) ([]*store.Device, error)
	ClearPushTarget(ctx context.Context, id, target string) error
}

// Dispatcher fans a payload out to every device on its active transport.
type Dispatcher struct {
	Store   DeviceStore
	Senders map[string]Sender // keyed by transport name: "fcm", "unifiedpush"
	Log     *slog.Logger
	// Skip, if set, is asked per device whether to suppress this payload,
	// for example because the device shows the session in the foreground.
	Skip func(deviceID string, p Payload) bool
}

// Notify sends p to all devices. Delivery errors for one device do not stop
// the others; the joined error is returned for logging.
func (d *Dispatcher) Notify(ctx context.Context, p Payload) error {
	if err := p.Validate(); err != nil {
		return fmt.Errorf("invalid payload: %w", err)
	}
	devices, err := d.Store.ActiveDevices(ctx)
	if err != nil {
		return err
	}
	var errs []error
	for _, dev := range devices {
		if dev.PushTransport == "none" || dev.PushTarget == "" {
			continue
		}
		if d.Skip != nil && d.Skip(dev.ID, p) {
			continue
		}
		sender, ok := d.Senders[dev.PushTransport]
		if !ok {
			errs = append(errs, fmt.Errorf("device %s: transport %q not configured", dev.ID, dev.PushTransport))
			continue
		}
		if err := sender.Send(ctx, dev.PushTarget, p); err != nil {
			if errors.Is(err, ErrTargetGone) {
				if d.Log != nil {
					d.Log.Warn("push target gone, clearing", "device", dev.ID, "transport", dev.PushTransport)
				}
				_ = d.Store.ClearPushTarget(ctx, dev.ID, dev.PushTarget)
			}
			errs = append(errs, fmt.Errorf("device %s: %w", dev.ID, err))
		}
	}
	return errors.Join(errs...)
}
