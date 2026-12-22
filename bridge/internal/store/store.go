// Package store keeps the bridge's state in one SQLite file: devices, pairing
// codes, pending gateway requests, event cursors, notification dedupe keys and
// the approval audit log. Transcripts stay in Hermes.
package store

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/base32"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	_ "modernc.org/sqlite" // registers the "sqlite" driver
)

// ErrNotFound is returned when a row does not exist.
var ErrNotFound = errors.New("not found")

// ErrConflict is returned when a state transition is not allowed, such as
// using a pairing code twice or answering a resolved request.
var ErrConflict = errors.New("conflict")

// Store is safe for concurrent use.
type Store struct {
	db  *sql.DB
	now func() time.Time
}

// Open opens or creates the database at path and applies migrations.
// Use ":memory:" for tests.
func Open(ctx context.Context, path string) (*Store, error) {
	dsn := path
	if path == ":memory:" {
		// A shared-cache named in-memory DB so every pooled connection sees the same data.
		dsn = "file:" + randomID(8) + "?mode=memory&cache=shared"
	}
	sep := "?"
	if strings.Contains(dsn, "?") {
		sep = "&"
	}
	dsn += sep + "_pragma=busy_timeout(5000)&_pragma=foreign_keys(1)&_pragma=journal_mode(WAL)"
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, err
	}
	s := &Store{db: db, now: time.Now}
	if err := s.migrate(ctx); err != nil {
		_ = db.Close()
		return nil, err
	}
	return s, nil
}

// SetClock overrides the clock, for tests.
func (s *Store) SetClock(now func() time.Time) { s.now = now }

// Close closes the database.
func (s *Store) Close() error { return s.db.Close() }

// Ping checks the database is usable.
func (s *Store) Ping(ctx context.Context) error { return s.db.PingContext(ctx) }

var migrations = []string{
	`CREATE TABLE devices (
		id            TEXT PRIMARY KEY,
		name          TEXT NOT NULL,
		device_key    TEXT NOT NULL,
		approval_key  TEXT NOT NULL,
		push_transport TEXT NOT NULL DEFAULT 'none',
		push_target   TEXT NOT NULL DEFAULT '',
		created_at    INTEGER NOT NULL,
		last_seen_at  INTEGER,
		revoked_at    INTEGER
	);
	CREATE TABLE pairing_codes (
		code_hash  TEXT PRIMARY KEY,
		created_at INTEGER NOT NULL,
		expires_at INTEGER NOT NULL,
		used_at    INTEGER
	);
	CREATE TABLE nonces (
		device_id  TEXT NOT NULL,
		nonce      TEXT NOT NULL,
		expires_at INTEGER NOT NULL,
		PRIMARY KEY (device_id, nonce)
	);
	CREATE TABLE pending_requests (
		id          TEXT PRIMARY KEY,
		kind        TEXT NOT NULL,
		session_id  TEXT NOT NULL,
		method      TEXT NOT NULL,
		params      TEXT NOT NULL,
		created_at  INTEGER NOT NULL,
		expires_at  INTEGER,
		resolved_at INTEGER,
		resolution  TEXT
	);
	CREATE INDEX pending_open ON pending_requests (resolved_at, created_at);
	CREATE TABLE session_cursors (
		session_id TEXT PRIMARY KEY,
		cursor     TEXT NOT NULL,
		updated_at INTEGER NOT NULL
	);
	CREATE TABLE notify_dedupe (
		key        TEXT PRIMARY KEY,
		created_at INTEGER NOT NULL
	);
	CREATE TABLE audit_log (
		id         INTEGER PRIMARY KEY AUTOINCREMENT,
		at         INTEGER NOT NULL,
		device_id  TEXT NOT NULL,
		request_id TEXT NOT NULL,
		action     TEXT NOT NULL,
		detail     TEXT NOT NULL DEFAULT ''
	);`,
	// The signed-in user a device paired as (userauth subject); empty when the bridge asks
	// for no sign-in.
	`ALTER TABLE devices ADD COLUMN auth_subject TEXT NOT NULL DEFAULT ''`,
	// What the app keeps for a user across their phones (settings), as one JSON object. The app
	// decides its contents; it never puts message text there.
	`CREATE TABLE user_state (
		subject    TEXT PRIMARY KEY,
		revision   INTEGER NOT NULL,
		body       TEXT NOT NULL,
		updated_at INTEGER NOT NULL
	)`,
	// The signed-in user a phone's invite is for: only they can redeem it. NULL for a code from
	// the CLI, which the server's operator hands to whoever they choose.
	`ALTER TABLE pairing_codes ADD COLUMN for_subject TEXT`,
}

func (s *Store) migrate(ctx context.Context) error {
	if _, err := s.db.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL)`); err != nil {
		return fmt.Errorf("migrate: %w", err)
	}
	var version int
	err := s.db.QueryRowContext(ctx, `SELECT version FROM schema_version`).Scan(&version)
	if errors.Is(err, sql.ErrNoRows) {
		if _, err := s.db.ExecContext(ctx, `INSERT INTO schema_version (version) VALUES (0)`); err != nil {
			return fmt.Errorf("migrate: %w", err)
		}
	} else if err != nil {
		return fmt.Errorf("migrate: %w", err)
	}
	for i := version; i < len(migrations); i++ {
		tx, err := s.db.BeginTx(ctx, nil)
		if err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, migrations[i]); err != nil {
			_ = tx.Rollback()
			return fmt.Errorf("migration %d: %w", i+1, err)
		}
		if _, err := tx.ExecContext(ctx, `UPDATE schema_version SET version = ?`, i+1); err != nil {
			_ = tx.Rollback()
			return err
		}
		if err := tx.Commit(); err != nil {
			return err
		}
	}
	return nil
}

// ---- Pairing codes ----

// pairingAlphabet avoids look-alike characters.
const pairingAlphabet = "ABCDEFGHJKMNPQRSTVWXYZ23456789"

// NewPairingCode creates a single-use code valid for ttl. Only its hash is stored.
func (s *Store) NewPairingCode(ctx context.Context, ttl time.Duration) (string, error) {
	return s.newCode(ctx, ttl, nil)
}

// NewInvite is a pairing code only the signed-in user subject can redeem: one phone inviting the
// owner's next one.
func (s *Store) NewInvite(ctx context.Context, ttl time.Duration, subject string) (string, error) {
	return s.newCode(ctx, ttl, &subject)
}

func (s *Store) newCode(ctx context.Context, ttl time.Duration, subject *string) (string, error) {
	var b strings.Builder
	// Rejection sampling: only bytes below the largest multiple of the alphabet's size, so every
	// character is equally likely.
	limit := byte(256 / len(pairingAlphabet) * len(pairingAlphabet))
	one := make([]byte, 1)
	for n := 0; n < 10; {
		if _, err := rand.Read(one); err != nil {
			return "", err
		}
		if one[0] >= limit {
			continue
		}
		if n == 5 {
			b.WriteByte('-')
		}
		b.WriteByte(pairingAlphabet[int(one[0])%len(pairingAlphabet)])
		n++
	}
	code := b.String()
	now := s.now()
	_, err := s.db.ExecContext(ctx,
		`INSERT INTO pairing_codes (code_hash, created_at, expires_at, for_subject) VALUES (?, ?, ?, ?)`,
		hashCode(code), now.Unix(), now.Add(ttl).Unix(), subject)
	return code, err
}

func hashCode(code string) string {
	sum := sha256.Sum256([]byte(strings.ToUpper(strings.TrimSpace(code))))
	return hex.EncodeToString(sum[:])
}

// Device is a paired phone.
type Device struct {
	ID            string
	Name          string
	DeviceKey     string
	ApprovalKey   string
	PushTransport string // fcm, unifiedpush or none
	PushTarget    string // FCM token or UnifiedPush endpoint
	CreatedAt     time.Time
	LastSeenAt    *time.Time
	RevokedAt     *time.Time
	// AuthSubject is the signed-in user the device paired as, or "".
	AuthSubject string
}

// PairingCodeLive says whether code could still pair a phone: known, unused and not expired. It
// changes nothing. An invite for one user is live here for anyone; only its user can redeem it.
func (s *Store) PairingCodeLive(ctx context.Context, code string) (bool, error) {
	var n int
	err := s.db.QueryRowContext(ctx,
		`SELECT COUNT(*) FROM pairing_codes WHERE code_hash = ? AND used_at IS NULL AND expires_at > ?`,
		hashCode(code), s.now().Unix()).Scan(&n)
	return n > 0, err
}

// RedeemPairingCode consumes code and registers a device in one transaction.
// It returns ErrConflict if the code is unknown, expired or used.
func (s *Store) RedeemPairingCode(ctx context.Context, code, name, deviceKey, approvalKey, authSubject string) (*Device, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	now := s.now()
	res, err := tx.ExecContext(ctx,
		`UPDATE pairing_codes SET used_at = ? WHERE code_hash = ? AND used_at IS NULL AND expires_at > ?
		 AND (for_subject IS NULL OR for_subject = ?)`,
		now.Unix(), hashCode(code), now.Unix(), authSubject)
	if err != nil {
		return nil, err
	}
	if n, _ := res.RowsAffected(); n != 1 {
		return nil, ErrConflict
	}
	d := &Device{
		ID:            "dev_" + randomID(16),
		Name:          name,
		DeviceKey:     deviceKey,
		ApprovalKey:   approvalKey,
		PushTransport: "none",
		CreatedAt:     time.Unix(now.Unix(), 0),
		AuthSubject:   authSubject,
	}
	if _, err := tx.ExecContext(ctx,
		`INSERT INTO devices (id, name, device_key, approval_key, created_at, auth_subject) VALUES (?, ?, ?, ?, ?, ?)`,
		d.ID, d.Name, d.DeviceKey, d.ApprovalKey, now.Unix(), d.AuthSubject); err != nil {
		return nil, err
	}
	return d, tx.Commit()
}

// ---- Devices ----

const deviceCols = `id, name, device_key, approval_key, push_transport, push_target, created_at, last_seen_at, revoked_at, auth_subject`

func scanDevice(row interface{ Scan(...any) error }) (*Device, error) {
	var d Device
	var created int64
	var seen, revoked sql.NullInt64
	if err := row.Scan(&d.ID, &d.Name, &d.DeviceKey, &d.ApprovalKey, &d.PushTransport, &d.PushTarget, &created, &seen, &revoked, &d.AuthSubject); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return nil, ErrNotFound
		}
		return nil, err
	}
	d.CreatedAt = time.Unix(created, 0)
	d.LastSeenAt = nullTime(seen)
	d.RevokedAt = nullTime(revoked)
	return &d, nil
}

// Device returns an active (not revoked) device.
func (s *Store) Device(ctx context.Context, id string) (*Device, error) {
	return scanDevice(s.db.QueryRowContext(ctx,
		`SELECT `+deviceCols+` FROM devices WHERE id = ? AND revoked_at IS NULL`, id))
}

// Devices lists all devices, including revoked ones.
func (s *Store) Devices(ctx context.Context) ([]*Device, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT `+deviceCols+` FROM devices ORDER BY created_at`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*Device
	for rows.Next() {
		d, err := scanDevice(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, d)
	}
	return out, rows.Err()
}

// ActiveDevices lists devices that are not revoked.
func (s *Store) ActiveDevices(ctx context.Context) ([]*Device, error) {
	all, err := s.Devices(ctx)
	if err != nil {
		return nil, err
	}
	out := all[:0]
	for _, d := range all {
		if d.RevokedAt == nil {
			out = append(out, d)
		}
	}
	return out, nil
}

// RevokeDevice marks a device revoked. Its keys stop working immediately.
func (s *Store) RevokeDevice(ctx context.Context, id string) error {
	res, err := s.db.ExecContext(ctx,
		`UPDATE devices SET revoked_at = ?, push_transport = 'none', push_target = '' WHERE id = ? AND revoked_at IS NULL`,
		s.now().Unix(), id)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n != 1 {
		return ErrNotFound
	}
	return nil
}

// UserDevices lists the active devices paired as subject, oldest first.
func (s *Store) UserDevices(ctx context.Context, subject string) ([]*Device, error) {
	all, err := s.ActiveDevices(ctx)
	if err != nil {
		return nil, err
	}
	out := all[:0]
	for _, d := range all {
		if d.AuthSubject == subject {
			out = append(out, d)
		}
	}
	return out, nil
}

// ---- User state ----

// UserState returns subject's state and its revision; revision 0 and "{}" when there is none.
func (s *Store) UserState(ctx context.Context, subject string) (int64, string, error) {
	var rev int64
	var body string
	err := s.db.QueryRowContext(ctx, `SELECT revision, body FROM user_state WHERE subject = ?`, subject).Scan(&rev, &body)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, "{}", nil
	}
	return rev, body, err
}

// PutUserState replaces subject's state if its revision is still expected, and returns the new
// revision. ErrConflict when another write came first.
func (s *Store) PutUserState(ctx context.Context, subject string, expected int64, body string) (int64, error) {
	var res sql.Result
	var err error
	if expected == 0 {
		res, err = s.db.ExecContext(ctx,
			`INSERT INTO user_state (subject, revision, body, updated_at) VALUES (?, 1, ?, ?) ON CONFLICT (subject) DO NOTHING`,
			subject, body, s.now().Unix())
	} else {
		res, err = s.db.ExecContext(ctx,
			`UPDATE user_state SET revision = revision + 1, body = ?, updated_at = ? WHERE subject = ? AND revision = ?`,
			body, s.now().Unix(), subject, expected)
	}
	if err != nil {
		return 0, err
	}
	if n, _ := res.RowsAffected(); n != 1 {
		return 0, ErrConflict
	}
	return expected + 1, nil
}

// SetPush replaces the device's push transport.
func (s *Store) SetPush(ctx context.Context, id, transport, target string) error {
	res, err := s.db.ExecContext(ctx,
		`UPDATE devices SET push_transport = ?, push_target = ? WHERE id = ? AND revoked_at IS NULL`,
		transport, target, id)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n != 1 {
		return ErrNotFound
	}
	return nil
}

// ClearPushTarget drops a push target the transport reported as gone, if it is still current.
func (s *Store) ClearPushTarget(ctx context.Context, id, target string) error {
	_, err := s.db.ExecContext(ctx,
		`UPDATE devices SET push_transport = 'none', push_target = '' WHERE id = ? AND push_target = ?`, id, target)
	return err
}

// TouchDevice records that the device made an authenticated request.
func (s *Store) TouchDevice(ctx context.Context, id string) error {
	_, err := s.db.ExecContext(ctx, `UPDATE devices SET last_seen_at = ? WHERE id = ?`, s.now().Unix(), id)
	return err
}

// UseNonce records a nonce for a device. It returns ErrConflict if the nonce was already used.
func (s *Store) UseNonce(ctx context.Context, deviceID, nonce string, ttl time.Duration) error {
	now := s.now()
	if _, err := s.db.ExecContext(ctx, `DELETE FROM nonces WHERE expires_at <= ?`, now.Unix()); err != nil {
		return err
	}
	res, err := s.db.ExecContext(ctx,
		`INSERT INTO nonces (device_id, nonce, expires_at) VALUES (?, ?, ?) ON CONFLICT DO NOTHING`,
		deviceID, nonce, now.Add(ttl).Unix())
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n != 1 {
		return ErrConflict
	}
	return nil
}

// ---- Pending requests ----

// PendingRequest is a gateway server-to-client request waiting for an answer.
type PendingRequest struct {
	ID         string          `json:"id"`
	Kind       string          `json:"kind"`
	SessionID  string          `json:"session_id"`
	Method     string          `json:"method"`
	Params     json.RawMessage `json:"params"`
	CreatedAt  time.Time       `json:"created_at"`
	ExpiresAt  *time.Time      `json:"expires_at"`
	ResolvedAt *time.Time      `json:"-"`
	Resolution string          `json:"-"`
}

// PutPendingRequest stores a request. It returns false if the ID was already known,
// so callers can skip duplicate notifications.
func (s *Store) PutPendingRequest(ctx context.Context, r *PendingRequest) (bool, error) {
	var expires any
	if r.ExpiresAt != nil {
		expires = r.ExpiresAt.Unix()
	}
	params := r.Params
	if len(params) == 0 {
		params = json.RawMessage("null")
	}
	res, err := s.db.ExecContext(ctx,
		`INSERT INTO pending_requests (id, kind, session_id, method, params, created_at, expires_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING`,
		r.ID, r.Kind, r.SessionID, r.Method, string(params), r.CreatedAt.Unix(), expires)
	if err != nil {
		return false, err
	}
	n, _ := res.RowsAffected()
	return n == 1, nil
}

const pendingCols = `id, kind, session_id, method, params, created_at, expires_at, resolved_at, resolution`

func scanPending(row interface{ Scan(...any) error }) (*PendingRequest, error) {
	var r PendingRequest
	var params string
	var created int64
	var expires, resolved sql.NullInt64
	var resolution sql.NullString
	if err := row.Scan(&r.ID, &r.Kind, &r.SessionID, &r.Method, &params, &created, &expires, &resolved, &resolution); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return nil, ErrNotFound
		}
		return nil, err
	}
	r.Params = json.RawMessage(params)
	r.CreatedAt = time.Unix(created, 0).UTC()
	r.ExpiresAt = nullTime(expires)
	r.ResolvedAt = nullTime(resolved)
	r.Resolution = resolution.String
	return &r, nil
}

// PendingRequest returns a request, resolved or not.
func (s *Store) PendingRequest(ctx context.Context, id string) (*PendingRequest, error) {
	return scanPending(s.db.QueryRowContext(ctx, `SELECT `+pendingCols+` FROM pending_requests WHERE id = ?`, id))
}

// OpenRequests lists unresolved, unexpired requests, oldest first.
func (s *Store) OpenRequests(ctx context.Context) ([]*PendingRequest, error) {
	rows, err := s.db.QueryContext(ctx,
		`SELECT `+pendingCols+` FROM pending_requests
		 WHERE resolved_at IS NULL AND (expires_at IS NULL OR expires_at > ?)
		 ORDER BY created_at, id`, s.now().Unix())
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []*PendingRequest{}
	for rows.Next() {
		r, err := scanPending(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, r)
	}
	return out, rows.Err()
}

// ResolveRequest marks a request answered. It returns ErrConflict if it was already
// resolved and ErrNotFound if it does not exist.
func (s *Store) ResolveRequest(ctx context.Context, id, resolution string) error {
	res, err := s.db.ExecContext(ctx,
		`UPDATE pending_requests SET resolved_at = ?, resolution = ? WHERE id = ? AND resolved_at IS NULL`,
		s.now().Unix(), resolution, id)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 1 {
		return nil
	}
	if _, err := s.PendingRequest(ctx, id); err != nil {
		return err
	}
	return ErrConflict
}

// ---- Cursors ----

// SetCursor stores the latest event cursor seen for a session.
func (s *Store) SetCursor(ctx context.Context, sessionID, cursor string) error {
	_, err := s.db.ExecContext(ctx,
		`INSERT INTO session_cursors (session_id, cursor, updated_at) VALUES (?, ?, ?)
		 ON CONFLICT (session_id) DO UPDATE SET cursor = excluded.cursor, updated_at = excluded.updated_at`,
		sessionID, cursor, s.now().Unix())
	return err
}

// Cursor returns the stored cursor for a session, or ErrNotFound.
func (s *Store) Cursor(ctx context.Context, sessionID string) (string, error) {
	var c string
	err := s.db.QueryRowContext(ctx, `SELECT cursor FROM session_cursors WHERE session_id = ?`, sessionID).Scan(&c)
	if errors.Is(err, sql.ErrNoRows) {
		return "", ErrNotFound
	}
	return c, err
}

// ---- Notification dedupe ----

// MarkNotified records a dedupe key. It returns false if the key was already recorded.
// Keys older than 7 days are pruned.
func (s *Store) MarkNotified(ctx context.Context, key string) (bool, error) {
	now := s.now()
	if _, err := s.db.ExecContext(ctx, `DELETE FROM notify_dedupe WHERE created_at < ?`, now.Add(-7*24*time.Hour).Unix()); err != nil {
		return false, err
	}
	res, err := s.db.ExecContext(ctx,
		`INSERT INTO notify_dedupe (key, created_at) VALUES (?, ?) ON CONFLICT DO NOTHING`, key, now.Unix())
	if err != nil {
		return false, err
	}
	n, _ := res.RowsAffected()
	return n == 1, nil
}

// ---- Audit ----

// AuditEntry is one approval-log line.
type AuditEntry struct {
	At        time.Time
	DeviceID  string
	RequestID string
	Action    string
	Detail    string
}

// Audit appends to the approval log.
func (s *Store) Audit(ctx context.Context, deviceID, requestID, action, detail string) error {
	_, err := s.db.ExecContext(ctx,
		`INSERT INTO audit_log (at, device_id, request_id, action, detail) VALUES (?, ?, ?, ?, ?)`,
		s.now().Unix(), deviceID, requestID, action, detail)
	return err
}

// AuditLog returns the newest entries first.
func (s *Store) AuditLog(ctx context.Context, limit int) ([]AuditEntry, error) {
	rows, err := s.db.QueryContext(ctx,
		`SELECT at, device_id, request_id, action, detail FROM audit_log ORDER BY id DESC LIMIT ?`, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []AuditEntry
	for rows.Next() {
		var e AuditEntry
		var at int64
		if err := rows.Scan(&at, &e.DeviceID, &e.RequestID, &e.Action, &e.Detail); err != nil {
			return nil, err
		}
		e.At = time.Unix(at, 0)
		out = append(out, e)
	}
	return out, rows.Err()
}

func nullTime(n sql.NullInt64) *time.Time {
	if !n.Valid {
		return nil
	}
	t := time.Unix(n.Int64, 0).UTC()
	return &t
}

func randomID(n int) string {
	buf := make([]byte, n)
	if _, err := rand.Read(buf); err != nil {
		panic(err)
	}
	return strings.ToLower(base32.StdEncoding.WithPadding(base32.NoPadding).EncodeToString(buf))
}
