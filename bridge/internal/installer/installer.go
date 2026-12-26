// Package installer adds, removes and turns on or off Hermes' MCP servers and plugins, for the
// app's signed requests (contract/installer.md). Which installer carries a change out is bridge
// config: Hermes itself by default, or a Hermes plugin that proposes the change elsewhere (a pull
// request to a config repository, say), for setups where an in-place change would be overwritten.
package installer

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"regexp"
	"sort"
	"strings"

	"filippo.io/age"
	"github.com/coder/websocket"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
	"github.com/RashKash103/hermes-android/bridge/internal/hermesplugin"
	"github.com/RashKash103/hermes-android/bridge/internal/keys"
)

// Kinds and actions of a Request.
const (
	KindMCP    = "mcp"
	KindPlugin = "plugin"
	// KindHermes is Hermes' own keys (ActionKeys only, no name): the fixed list the phone may
	// set (hermesplugin.HermesKeyName), each a provider's API key.
	KindHermes = "hermes"
	// KindVoice is Hermes' voice settings (ActionSet only, no name): those on voice_settings.json,
	// each to one of its choices or a plain voice name (hermesplugin.VoiceSettingValue).
	KindVoice = "voice"
	// KindEndpoint is a model endpoint the phone adds (ActionAdd, which also edits one, or
	// ActionRemove): providers.app-<name> in Hermes' config, at an https address, with its key
	// kept as CUSTOM_ENDPOINT_<NAME>_API_KEY (hermesplugin.EndpointKeyEnv).
	KindEndpoint = "endpoint"

	ActionAdd     = "add"
	ActionRemove  = "remove"
	ActionEnable  = "enable"
	ActionDisable = "disable"
	// ActionKeys sets an installed plugin's keys.
	ActionKeys = "keys"
	// ActionSet changes settings (KindVoice).
	ActionSet = "set"
)

// MaxPluginKeys is how many keys one request may set.
const MaxPluginKeys = 16

// Statuses of a Result.
const (
	StatusApplied  = "applied"
	StatusProposed = "proposed"
	StatusFailed   = "failed"
)

// Request is one change, as the app sends it and as an installer plugin receives it.
type Request struct {
	Kind    string   `json:"kind"`
	Action  string   `json:"action"`
	Name    string   `json:"name"`
	URL     string   `json:"url,omitempty"`
	Command string   `json:"command,omitempty"`
	Args    []string `json:"args,omitempty"`
	Source  string   `json:"source,omitempty"`
	Ref     string   `json:"ref,omitempty"`
	// Key is an MCP server's API key, from the app only: an installer plugin never receives it,
	// only KeyName and KeyAge. KeyEnv is the variable a stdio server reads it from, if it wants
	// one by a name of its own.
	Key    string `json:"key,omitempty"`
	KeyEnv string `json:"key_env,omitempty"`
	// Set by the bridge for an installer plugin: the variable the key is stored under
	// (MCP_<NAME>_API_KEY), the key encrypted with age to the configured public key, and its
	// fingerprint (keys.Fingerprint), which the app showed before sending it.
	KeyName        string `json:"key_name,omitempty"`
	KeyAge         string `json:"key_age,omitempty"`
	KeyFingerprint string `json:"key_fingerprint,omitempty"`
	// Keys are a plugin's keys by variable, from the app only, with adding the plugin or as
	// ActionKeys: names its manifest declares, never one Hermes reads itself
	// (hermesplugin.PluginKeyName). An installer plugin never receives them, only SealedKeys.
	Keys map[string]string `json:"keys,omitempty"`
	// Set by the bridge for an installer plugin: each of Keys, encrypted with age.
	SealedKeys []SealedKey `json:"sealed_keys,omitempty"`
	// Settings are KindVoice's changes, {"voice.voice_chat_mode": "gpt-live"}: never secret, so an
	// installer plugin receives them as they are.
	Settings map[string]string `json:"settings,omitempty"`
	// A model endpoint's (KindEndpoint) settings: never secret. URL is its address and Key its
	// key; an edit without a key keeps the one it has, unless ClearKey.
	Label         string   `json:"label,omitempty"`
	APIMode       string   `json:"api_mode,omitempty"`
	Models        []string `json:"models,omitempty"`
	ContextLength int      `json:"context_length,omitempty"`
	ClearKey      bool     `json:"clear_key,omitempty"`
	// PriceInput and PriceOutput are what the user typed its models cost, dollars per million
	// tokens ("0.6"), both or neither: Hermes has no setting for it, so only the app's picker
	// shows it, for models the endpoint's own /models doesn't price.
	PriceInput  string `json:"price_input,omitempty"`
	PriceOutput string `json:"price_output,omitempty"`
}

// SealedKey is one key, encrypted with age to the configured public key, with its fingerprint
// (keys.Fingerprint): what the app showed before sending it, for a pull request to show too.
type SealedKey struct {
	Name        string `json:"name"`
	Age         string `json:"age"`
	Fingerprint string `json:"fingerprint"`
}

// Result is how a change went.
type Result struct {
	Status  string `json:"status"`
	Message string `json:"message,omitempty"`
	URL     string `json:"url,omitempty"`
}

var (
	namePattern = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$`)
	// Hermes' registry key for a plugin in a category folder (model-providers/deepinfra): what a
	// switch on or off names, since plugin names collide across categories.
	pluginKeyPattern = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}/[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$`)
	refPattern       = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9_./-]{0,127}$`)
	// A git URL, or GitHub's owner/repo shorthand, as Hermes' plugin install takes.
	sourcePattern = regexp.MustCompile(`^(https://[^\s]+|[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*)$`)
)

// Validate checks a request has what its kind and action need, and nothing else.
func (r Request) Validate() error {
	if r.KeyName != "" || r.KeyAge != "" || r.KeyFingerprint != "" || len(r.SealedKeys) > 0 {
		return errors.New("key_name, key_age, key_fingerprint and sealed_keys are set by the bridge")
	}
	if r.Kind == KindHermes {
		return r.validateHermesKeys()
	}
	if r.Kind == KindEndpoint {
		return r.validateEndpoint()
	}
	if r.Label != "" || r.APIMode != "" || len(r.Models) > 0 || r.ContextLength != 0 || r.ClearKey || r.PriceInput != "" || r.PriceOutput != "" {
		return errors.New("label, api_mode, models, context_length, clear_key and prices are for endpoints")
	}
	if r.Kind == KindVoice {
		return r.validateVoice()
	}
	if len(r.Settings) > 0 {
		return errors.New("settings are for voice")
	}
	if r.Kind != KindMCP && r.Kind != KindPlugin {
		return errors.New("kind must be mcp, plugin, hermes, voice or endpoint")
	}
	switch r.Action {
	case ActionAdd, ActionRemove, ActionEnable, ActionDisable, ActionKeys:
	default:
		return errors.New("action must be add, remove, enable, disable or keys")
	}
	toggle := r.Kind == KindPlugin && (r.Action == ActionEnable || r.Action == ActionDisable)
	if !namePattern.MatchString(r.Name) && (!toggle || !pluginKeyPattern.MatchString(r.Name)) {
		return errors.New("name must be 1-64 letters, digits, '.', '_' or '-'")
	}
	if r.Action == ActionKeys && (r.Kind != KindPlugin || len(r.Keys) == 0) {
		return errors.New("keys sets a plugin's keys, and needs at least one")
	}
	if len(r.Keys) > 0 {
		if r.Kind != KindPlugin || (r.Action != ActionAdd && r.Action != ActionKeys) {
			return errors.New("a plugin's keys go only with adding it, or as its keys")
		}
		if len(r.Keys) > MaxPluginKeys {
			return fmt.Errorf("at most %d keys at once", MaxPluginKeys)
		}
		for name, value := range r.Keys {
			if err := hermesplugin.PluginKeyName(name); err != nil {
				return err
			}
			if value == "" || len(value) > keys.MaxValue || strings.ContainsAny(value, "\r\n") {
				return fmt.Errorf("%s is empty, too long, or spans lines", name)
			}
		}
	}
	if r.Key != "" || r.KeyEnv != "" {
		if r.Kind != KindMCP || r.Action != ActionAdd || r.Key == "" {
			return errors.New("a key goes only with adding an MCP server")
		}
		if len(r.Key) > keys.MaxValue || strings.ContainsAny(r.Key, "\r\n") {
			return errors.New("the key is too long, or spans lines")
		}
		if r.KeyEnv != "" && (r.Command == "" || !keys.ValidName(r.KeyEnv)) {
			return errors.New("key_env names a stdio server's variable: capitals, digits and '_'")
		}
	}
	adding := r.Action == ActionAdd
	switch {
	case r.Kind == KindMCP && adding:
		if (r.URL == "") == (r.Command == "") {
			return errors.New("an MCP server needs a url or a command")
		}
		if r.URL != "" && (!strings.HasPrefix(r.URL, "https://") && !strings.HasPrefix(r.URL, "http://") || len(r.URL) > 2048 || strings.ContainsAny(r.URL, " \t\n")) {
			return errors.New("url must be an http(s) URL")
		}
		if len(r.Command) > 256 || len(r.Args) > 32 {
			return errors.New("command or args too long")
		}
		for _, a := range r.Args {
			if len(a) > 512 {
				return errors.New("an argument is too long")
			}
		}
		if r.URL != "" && len(r.Args) > 0 {
			return errors.New("args go with a command")
		}
		if r.Source != "" || r.Ref != "" {
			return errors.New("source and ref are for plugins")
		}
	case r.Kind == KindPlugin && adding:
		if !sourcePattern.MatchString(r.Source) || len(r.Source) > 2048 {
			return errors.New("source must be a git https URL or owner/repo")
		}
		if r.Ref != "" && !refPattern.MatchString(r.Ref) {
			return errors.New("ref must be a tag, branch or commit")
		}
		if r.URL != "" || r.Command != "" || len(r.Args) > 0 {
			return errors.New("url, command and args are for MCP servers")
		}
	default:
		if r.URL != "" || r.Command != "" || len(r.Args) > 0 || r.Source != "" || r.Ref != "" {
			return fmt.Errorf("%s takes only a name", r.Action)
		}
	}
	return nil
}

// validateHermesKeys checks a request for Hermes' own keys: keys from the fixed list, and nothing else.
func (r Request) validateHermesKeys() error {
	if r.Action != ActionKeys || len(r.Keys) == 0 {
		return errors.New("hermes takes only keys, and needs at least one")
	}
	if r.Name != "" || r.URL != "" || r.Command != "" || len(r.Args) > 0 || r.Source != "" || r.Ref != "" || r.Key != "" || r.KeyEnv != "" {
		return errors.New("hermes keys take only keys")
	}
	if len(r.Keys) > MaxPluginKeys {
		return fmt.Errorf("at most %d keys at once", MaxPluginKeys)
	}
	for name, value := range r.Keys {
		if err := hermesplugin.HermesKeyName(name); err != nil {
			return err
		}
		if value == "" || len(value) > keys.MaxValue || strings.ContainsAny(value, "\r\n") {
			return fmt.Errorf("%s is empty, too long, or spans lines", name)
		}
	}
	return nil
}

// MaxSettings is how many settings one voice request may change.
const MaxSettings = 24

// validateVoice checks a request for Hermes' voice settings: settings on the list, and nothing else.
// It may carry Hermes' own keys too, as a kind hermes request does, so a provider and its key go
// as one change.
func (r Request) validateVoice() error {
	if r.Action != ActionSet || len(r.Settings)+len(r.Keys) == 0 {
		return errors.New("voice takes only set, with at least one setting or key")
	}
	if r.Name != "" || r.URL != "" || r.Command != "" || len(r.Args) > 0 || r.Source != "" || r.Ref != "" || r.Key != "" || r.KeyEnv != "" {
		return errors.New("voice takes only settings and Hermes' keys")
	}
	if len(r.Keys) > MaxPluginKeys {
		return fmt.Errorf("at most %d keys at once", MaxPluginKeys)
	}
	for name, value := range r.Keys {
		if err := hermesplugin.HermesKeyName(name); err != nil {
			return err
		}
		if value == "" || len(value) > keys.MaxValue || strings.ContainsAny(value, "\r\n") {
			return fmt.Errorf("%s is empty, too long, or spans lines", name)
		}
	}
	if len(r.Settings) > MaxSettings {
		return fmt.Errorf("at most %d settings at once", MaxSettings)
	}
	for k, v := range r.Settings {
		if err := hermesplugin.VoiceSettingValue(k, v); err != nil {
			return err
		}
	}
	return nil
}

// Limits of a model endpoint (endpoints.py holds the same).
const (
	MaxEndpointModels = 64
	minContext        = 1024
	maxContext        = 10_000_000
)

var (
	modelName = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,127}$`)
	apiModes  = map[string]bool{"": true, "chat_completions": true, "anthropic_messages": true, "codex_responses": true}
)

// EndpointURL says whether u can be a model endpoint's address: https, with a host and no user,
// query or fragment, so a key never rides in it and Hermes' conversations go only where intended.
func EndpointURL(u string) error {
	if u == "" || len(u) > 512 || strings.ContainsAny(u, " \t\r\n") {
		return errors.New("the address must be one line, up to 512 characters")
	}
	p, err := url.Parse(u)
	if err != nil || p.Scheme != "https" || p.Hostname() == "" || p.Opaque != "" {
		return errors.New("the address must start with https://")
	}
	if p.User != nil || p.RawQuery != "" || p.Fragment != "" || strings.ContainsAny(u, "@?#") {
		return errors.New("the address can't carry a user, a query or a fragment")
	}
	return nil
}

// validateEndpoint checks a request for a model endpoint: add (or edit) with its address, or remove.
func (r Request) validateEndpoint() error {
	if r.Command != "" || len(r.Args) > 0 || r.Source != "" || r.Ref != "" || r.KeyEnv != "" || len(r.Keys) > 0 || len(r.Settings) > 0 {
		return errors.New("an endpoint takes only its name, address, label, API, models, context length and key")
	}
	if err := hermesplugin.EndpointName(r.Name); err != nil {
		return err
	}
	switch r.Action {
	case ActionRemove:
		if r.URL != "" || r.Key != "" || r.Label != "" || r.APIMode != "" || len(r.Models) > 0 || r.ContextLength != 0 || r.ClearKey ||
			r.PriceInput != "" || r.PriceOutput != "" {
			return errors.New("remove takes only a name")
		}
		return nil
	case ActionAdd:
	default:
		return errors.New("an endpoint is added (or changed) or removed")
	}
	if err := EndpointURL(r.URL); err != nil {
		return err
	}
	if len(r.Label) > 48 || strings.ContainsFunc(r.Label, func(c rune) bool { return c < ' ' || c == 0x7f }) {
		return errors.New("the label must be one line, up to 48 characters")
	}
	if !apiModes[r.APIMode] {
		return errors.New("api_mode must be chat_completions, anthropic_messages or codex_responses, or left out")
	}
	if len(r.Models) > MaxEndpointModels {
		return fmt.Errorf("up to %d models", MaxEndpointModels)
	}
	for _, m := range r.Models {
		if !modelName.MatchString(m) {
			return fmt.Errorf("%q isn't a model's name", m)
		}
	}
	if r.ContextLength != 0 && (r.ContextLength < minContext || r.ContextLength > maxContext) {
		return errors.New("context_length is 0 (Hermes finds it) or 1024 to 10,000,000")
	}
	if r.Key != "" && (len(r.Key) > keys.MaxValue || strings.ContainsAny(r.Key, "\r\n")) {
		return errors.New("the key is too long, or spans lines")
	}
	if r.Key != "" && r.ClearKey {
		return errors.New("send a key or clear it, not both")
	}
	if (r.PriceInput == "") != (r.PriceOutput == "") {
		return errors.New("give both prices, input and output, or neither")
	}
	if r.PriceInput != "" && (!endpointPrice.MatchString(r.PriceInput) || !endpointPrice.MatchString(r.PriceOutput)) {
		return errors.New("a price is dollars per million tokens, 0 to 9999.9999")
	}
	return nil
}

// endpointPrice is a typed price, dollars per million tokens (endpoints.py's PRICE).
var endpointPrice = regexp.MustCompile(`^(0|[1-9][0-9]{0,3})(\.[0-9]{1,4})?$`)

// KeyTaker is an Installer that says whether requests may carry a key.
type KeyTaker interface{ TakesKeys() bool }

// Installer carries a request out. An error means it couldn't be asked (Hermes unreachable, say);
// a change it refused is a Result with StatusFailed.
type Installer interface {
	Install(ctx context.Context, r Request) (Result, error)
	// Describe says which installer this is, for the app: "hermes" or "plugin:<id>".
	Describe() string
}

// caller makes one gateway call on a fresh socket.
type caller struct{ Dialer *gateway.Dialer }

func (c caller) call(ctx context.Context, method string, params any) (json.RawMessage, error) {
	conn, err := c.Dialer.Dial(ctx)
	if err != nil {
		return nil, err
	}
	defer conn.WS.Close(websocket.StatusNormalClosure, "done")
	return gateway.Call(ctx, conn.WS, 1, method, params)
}

// Plugin hands each request to plugin.<ID>.install, a Hermes plugin's RPC (contract/installer.md).
// A key in the request reaches the plugin only encrypted to Recipient; without one, requests with
// a key are refused.
type Plugin struct {
	ID        string
	Dialer    *gateway.Dialer
	Recipient age.Recipient
}

// TakesKeys reports whether a request may carry a key.
func (p *Plugin) TakesKeys() bool { return p.Recipient != nil }

// Describe implements Installer.
func (p *Plugin) Describe() string { return "plugin:" + p.ID }

// Install implements Installer.
func (p *Plugin) Install(ctx context.Context, r Request) (Result, error) {
	if r.Key != "" {
		if p.Recipient == nil {
			return Result{Status: StatusFailed, Message: "The bridge has no public key to encrypt keys with, so it can't send one."}, nil
		}
		sealed, err := keys.Encrypt(p.Recipient, r.Key)
		if err != nil {
			return Result{}, err
		}
		name := keys.EnvName(r.Name)
		if r.Kind == KindEndpoint {
			name = hermesplugin.EndpointKeyEnv(r.Name)
		}
		r.KeyName, r.KeyAge, r.KeyFingerprint, r.Key = name, sealed, keys.Fingerprint(r.Key), ""
	}
	if len(r.Keys) > 0 {
		if p.Recipient == nil {
			return Result{Status: StatusFailed, Message: "The bridge has no public key to encrypt keys with, so it can't send them."}, nil
		}
		names := make([]string, 0, len(r.Keys))
		for name := range r.Keys {
			names = append(names, name)
		}
		sort.Strings(names)
		for _, name := range names {
			sealed, err := keys.Encrypt(p.Recipient, r.Keys[name])
			if err != nil {
				return Result{}, err
			}
			r.SealedKeys = append(r.SealedKeys, SealedKey{Name: name, Age: sealed, Fingerprint: keys.Fingerprint(r.Keys[name])})
		}
		r.Keys = nil
	}
	raw, err := caller{p.Dialer}.call(ctx, "plugin."+p.ID+".install", r)
	if err != nil {
		var rpc *gateway.RPCError
		if errors.As(err, &rpc) {
			return Result{Status: StatusFailed, Message: rpc.Message}, nil
		}
		return Result{}, err
	}
	var res Result
	if json.Unmarshal(raw, &res) != nil {
		return Result{}, fmt.Errorf("plugin.%s.install: unexpected result %s", p.ID, raw)
	}
	switch res.Status {
	case StatusApplied, StatusFailed:
	case StatusProposed:
		if res.URL != "" && !strings.HasPrefix(res.URL, "https://") {
			res.URL = "" // the app opens it: only https
		}
	default:
		return Result{}, fmt.Errorf("plugin.%s.install: unknown status %q", p.ID, res.Status)
	}
	if len(res.Message) > 2000 {
		res.Message = res.Message[:2000]
	}
	return res, nil
}
