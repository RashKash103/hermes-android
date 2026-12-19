package push

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"

	"golang.org/x/oauth2"
	"golang.org/x/oauth2/google"
)

// UnifiedPush posts the JSON payload to the endpoint the distributor (ntfy) issued.
type UnifiedPush struct {
	Client *http.Client
	// AllowedHosts, if non-empty, restricts endpoints to these hosts so a
	// device cannot make the bridge POST to arbitrary internal URLs.
	AllowedHosts []string
	// AllowHTTP accepts plain http endpoints, for a local test distributor. Off, only https.
	AllowHTTP bool
}

// noRedirects is the UnifiedPush client: an allowed host can't bounce the bridge's POST to
// another address.
var noRedirects = &http.Client{
	Timeout:       15 * time.Second,
	CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
}

// CheckEndpoint validates an endpoint before it is stored.
func (u *UnifiedPush) CheckEndpoint(endpoint string) error {
	parsed, err := url.Parse(endpoint)
	if err != nil || parsed.Host == "" {
		return fmt.Errorf("endpoint is not an absolute URL")
	}
	if parsed.Scheme != "https" && (parsed.Scheme != "http" || !u.AllowHTTP) {
		return fmt.Errorf("endpoint must be https")
	}
	if len(u.AllowedHosts) == 0 {
		return nil
	}
	for _, h := range u.AllowedHosts {
		if strings.EqualFold(parsed.Hostname(), h) {
			return nil
		}
	}
	return fmt.Errorf("endpoint host %q is not allowed", parsed.Hostname())
}

// Send implements Sender.
// target is the stored form (UnifiedPushTarget.Encode): with keys, the body is encrypted for the
// app (RFC 8291) and the distributor's server sees only ciphertext.
func (u *UnifiedPush) Send(ctx context.Context, target string, p Payload) error {
	t, err := ParseUnifiedPushTarget(target)
	if err != nil {
		return fmt.Errorf("unifiedpush target: %w", err)
	}
	if err := u.CheckEndpoint(t.Endpoint); err != nil {
		return err
	}
	body, err := json.Marshal(p)
	if err != nil {
		return err
	}
	contentType := "application/json"
	encrypted := t.P256DH != ""
	if encrypted {
		if body, err = EncryptWebPush(body, t.WebPushKeys, nil); err != nil {
			return fmt.Errorf("unifiedpush encrypt: %w", err)
		}
		contentType = "application/octet-stream"
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, t.Endpoint, bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", contentType)
	if encrypted {
		req.Header.Set("Content-Encoding", "aes128gcm")
	}
	// RFC 8030 headers, honoured by ntfy and other UnifiedPush servers.
	req.Header.Set("TTL", "86400")
	if p.HighPriority() {
		req.Header.Set("Urgency", "high")
	} else {
		req.Header.Set("Urgency", "normal")
	}
	c := u.Client
	if c == nil {
		c = noRedirects
	}
	resp, err := c.Do(req)
	if err != nil {
		return fmt.Errorf("unifiedpush: %w", err)
	}
	defer drain(resp.Body)
	switch {
	case resp.StatusCode == http.StatusNotFound || resp.StatusCode == http.StatusGone:
		return ErrTargetGone
	case resp.StatusCode >= 300:
		return fmt.Errorf("unifiedpush: status %d", resp.StatusCode)
	}
	return nil
}

// FCMScope is the OAuth scope for the FCM HTTP v1 API.
const FCMScope = "https://www.googleapis.com/auth/firebase.messaging"

// FCM sends data-only messages through the FCM HTTP v1 API.
type FCM struct {
	ProjectID string
	Tokens    oauth2.TokenSource
	Client    *http.Client
	// Endpoint overrides https://fcm.googleapis.com, for tests.
	Endpoint string
}

// NewFCMFromServiceAccount builds an FCM sender from a service account key file's contents.
func NewFCMFromServiceAccount(ctx context.Context, keyJSON []byte) (*FCM, error) {
	var meta struct {
		ProjectID string `json:"project_id"`
	}
	if err := json.Unmarshal(keyJSON, &meta); err != nil || meta.ProjectID == "" {
		return nil, fmt.Errorf("service account key has no project_id")
	}
	creds, err := google.CredentialsFromJSONWithType(ctx, keyJSON, google.ServiceAccount, FCMScope)
	if err != nil {
		return nil, err
	}
	return &FCM{ProjectID: meta.ProjectID, Tokens: creds.TokenSource}, nil
}

type fcmMessage struct {
	Message struct {
		Token   string            `json:"token"`
		Data    map[string]string `json:"data"`
		Android struct {
			Priority string `json:"priority"`
			TTL      string `json:"ttl"`
		} `json:"android"`
	} `json:"message"`
}

// Send implements Sender.
func (f *FCM) Send(ctx context.Context, token string, p Payload) error {
	var msg fcmMessage
	msg.Message.Token = token
	msg.Message.Data = p.Data()
	msg.Message.Android.Priority = "NORMAL"
	if p.HighPriority() {
		msg.Message.Android.Priority = "HIGH"
	}
	msg.Message.Android.TTL = "86400s"
	body, err := json.Marshal(msg)
	if err != nil {
		return err
	}
	base := f.Endpoint
	if base == "" {
		base = "https://fcm.googleapis.com"
	}
	endpoint := base + "/v1/projects/" + url.PathEscape(f.ProjectID) + "/messages:send"
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	tok, err := f.Tokens.Token()
	if err != nil {
		return fmt.Errorf("fcm auth: %w", err)
	}
	tok.SetAuthHeader(req)
	resp, err := client(f.Client).Do(req)
	if err != nil {
		return fmt.Errorf("fcm: %w", err)
	}
	defer drain(resp.Body)
	if resp.StatusCode < 300 {
		return nil
	}
	var e struct {
		Error struct {
			Status  string `json:"status"`
			Details []struct {
				ErrorCode string `json:"errorCode"`
			} `json:"details"`
		} `json:"error"`
	}
	_ = json.NewDecoder(io.LimitReader(resp.Body, 64<<10)).Decode(&e)
	code := e.Error.Status
	for _, d := range e.Error.Details {
		if d.ErrorCode != "" {
			code = d.ErrorCode
		}
	}
	if resp.StatusCode == http.StatusNotFound || code == "UNREGISTERED" {
		return ErrTargetGone
	}
	return fmt.Errorf("fcm: status %d %s", resp.StatusCode, code)
}

var defaultClient = &http.Client{Timeout: 15 * time.Second}

func client(c *http.Client) *http.Client {
	if c != nil {
		return c
	}
	return defaultClient
}

func drain(r io.ReadCloser) {
	_, _ = io.Copy(io.Discard, io.LimitReader(r, 64<<10))
	_ = r.Close()
}
