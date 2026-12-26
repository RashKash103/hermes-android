package proxy

import (
	"encoding/json"
	"regexp"
	"strings"
	"sync"
	"unicode"

	"github.com/RashKash103/hermes-android/bridge/internal/gateway"
)

// The app socket carries only the methods below. Anything that answers or bypasses an approval
// stays off it: approvals go through POST /v1/requests/{id}/respond, signed by the approval key that
// needs the user's biometric. On the gateway these all resolve or disable approvals
// (docs/spikes/models-projects-commands.md §6):
//   - approval.respond itself;
//   - slash.exec / command.dispatch of /approve, /deny, /yolo, /approvals, or a quick_commands alias
//     of them, which the gateway resolves where the bridge can't see it;
//   - config.set of yolo or approvals.mode, and session.create with yolo;
//   - a message that is a slash command (a messaging session runs /approve from text), as Hermes
//     reads one: after leading attachment references (commandText), or, while an approval is open,
//     a bare approval word such as "yes" (gateway/run_busy.py:884-912). In v1.0.7 a socket's
//     prompt.submit doesn't reach that bare-word router in either gateway mode (the owner's FIFO
//     runs rows under executing_admission, session_ingress.py:389), so that check is a second
//     line; the slash check is the one that matters.
//
// It also keeps provider credentials off the bridge: model.save_key, model.disconnect and the
// api_key / base_url parameters are refused.

// check is a method's rule: nil to allow the request, else the refusal.
type check func(c *connState, params json.RawMessage) *refusal

type refusal struct {
	Reason string
	Detail string
}

var allowed = map[string]check{
	// Connection.
	"gateway.ping":        nil,
	"client.hello":        nil,
	"client.capabilities": clientCapabilitiesRule, // this phone as a device (device.go)
	"runtime.describe":    nil,
	// Sessions.
	"session.create":       nil, // its shape has no yolo, api_key or base_url (params.go)
	"session.resume":       nil,
	"session.detach":       nil,
	"session.list":         nil,
	"session.active_list":  nil,
	"session.events.since": nil,
	"session.transcript":   nil,
	"session.interrupt":    nil,
	"session.steer":        nil, // steer text is the person's words, never a control (run_busy.py:154-160)
	"session.mutate":       sessionMutate,
	"session.archive":      sessionArchiveRule, // archive.go
	"session.delete":       sessionDeleteRule,
	"prompt.submit":        promptSubmit,
	"prompt.cancel":        queuedRule, // take back a queued message (queued.go)
	"prompt.steer_queued":  queuedRule, // hand a queued message to the running turn, as session.steer
	"prompt.receipt":       queuedRule, // read where a message stands
	"prompt.btw":           btwRule,    // a side question with no tools (side.go)
	"clarify.respond":      nil,
	// One delegated child of a session the socket owns. Steer text is queued as the child's next
	// user row (agent/interrupt_control.py steer), never read as an approval answer; interrupt stops
	// only that child (tui_gateway/methods_session.py "subagent.steer", methods_subagents.py).
	// session.transcript with subagent_id reads the child's rows.
	"subagent.steer":     nil,
	"subagent.interrupt": nil,
	// Read-only rosters: a session's live children and its failed background delegations, and which
	// sessions have children or processes running (methods_subagents.py "subagent.list", "subagent.roster").
	"subagent.list":   nil,
	"subagent.roster": nil,
	// Background processes of a session the socket owns: list them, and kill one
	// (methods_tools.py "process.kill" checks the process is the session's). process.stop, which
	// kills every process on the host, stays off.
	"process.list": nil,
	"process.kill": nil,
	// Checkpoints, read-only (methods_tools.py "rollback.list", "rollback.diff"). rollback.restore
	// rewrites files and can rewind history, so it goes only through the signed REST endpoint with
	// the approval key (api/threads.go threadRestore).
	// Goal, loop and heartbeat state, and a closed set of actions on it (control.go).
	"session.control.read": nil,
	"session.control":      controlRule,
	// What fills the context window, by category, read-only (methods_session.py
	// "session.context_breakdown": it measures the prompt and history and changes nothing).
	"session.context_breakdown": nil,
	"rollback.list":             nil,
	"rollback.diff":             nil,
	// Scheduled jobs: list, pause, resume, remove; never add (cron.go).
	"cron.manage": cronManage,
	// Files for the next turn, sent as bytes (attachments.go).
	"image.attach_bytes": attachRule("image.attach_bytes"),
	"media.attach_bytes": attachRule("media.attach_bytes"),
	"file.attach":        attachRule("file.attach"),
	"image.detach":       attachRule("image.detach"),
	// A voice note to text, through the hermes-android plugin (voice.go).
	transcribeMethod: transcribeRule,
	// Voice calls: how Hermes talks, a GPT-Live call's answer, its hang-up, a reply in Hermes'
	// voice (voice.go).
	voiceStatusMethod:  voiceStatusRule,
	voiceSessionMethod: voiceSessionRule,
	voiceReleaseMethod: voiceReleaseRule,
	speakMethod:        speakRule,
	voiceSampleMethod:  voiceSampleRule,
	// A GitHub pull request, read by Hermes for a card (pullrequest.go).
	pullRequestMethod: pullRequestRule,
	// An artifact's newest version, from the files show_artifact keeps (artifact.go).
	artifactMethod:        artifactRule,
	artifactsMethod:       artifactsRule,
	archiveArtifactMethod: archiveArtifactRule,
	deleteArtifactMethod:  deleteArtifactRule,
	refreshArtifactMethod: refreshArtifactRule,
	imageMethod:           imageRule,
	// A scheduled job's runs, by session ID, for the routine timeline (cronruns.go).
	cronRunsMethod:  cronRunsRule,
	cronRunOfMethod: cronRunOfRule,
	cronJobsMethod:  noParams(cronJobsMethod),
	// Archived threads, which session.list leaves out, and which listed ones are hidden or unread
	// (archive.go).
	archivedMethod:    archivedRule,
	threadFlagsMethod: threadFlagsRule,
	// The same archive and delete, for a Hermes whose serve mode refuses those methods (archive.go).
	archiveSessionMethod: sessionArchiveRule,
	deleteSessionMethod:  sessionDeleteRule,
	// Temporary threads: no memory or skill saved from them, deleted once left (archive.go).
	setTemporaryMethod: onlySessionID(setTemporaryMethod),
	endTemporaryMethod: onlySessionID(endTemporaryMethod),
	// Full-text search of what was said, read-only (search.go).
	searchMethod: searchRule,
	// One kanban board, read-only (search.go).
	kanbanMethod: kanbanRule,
	// Pictures made by Hermes' image tool, kept for the Library (pictures.go).
	makeImageMethod:     makeImageRule,
	picturesMethod:      picturesRule,
	pictureMethod:       pictureIDRule(pictureMethod),
	deletePictureMethod: pictureIDRule(deletePictureMethod),
	// Progress trackers the show_progress tool keeps, read-only (progress.go).
	progressMethod: progressRule,
	// Which Hermes is running, for the app's About section (about.go).
	aboutMethod: aboutRule,
	// The app's Usage and Memory & Learning screens, reads only (admin.go): what Hermes' dashboard
	// shows, from the plugin; one learned node's text; MCP servers (secrets as env-key names) and
	// their cached status, neither connecting nor probing; and plugins.manage's list, nothing else.
	usageMethod:          usageRule,
	memoryStatusMethod:   noParams(memoryStatusMethod),
	learningMethod:       noParams(learningMethod),
	soulMethod:           noParams(soulMethod),
	catalogMethod:        catalogRule,
	catalogReadmeMethod:  catalogReadmeRule,
	previewFileMethod:    previewFileRule,
	inputImageMethod:     inputImageRule,
	pluginKeysMethod:     pluginKeysRule,
	hermesKeysMethod:     noParams(hermesKeysMethod),
	voiceSettingsMethod:  noParams(voiceSettingsMethod),
	approvalRulesMethod:  noParams(approvalRulesMethod),
	endpointsMethod:      noParams(endpointsMethod),
	endpointPricesMethod: noParams(endpointPricesMethod),
	"learning.detail":    learningDetailRule,
	"mcp.servers.list":   noParams("mcp.servers.list"),
	"mcp.servers.status": noParams("mcp.servers.status"),
	"plugins.manage":     pluginsListRule,
	// Hermes' desktop, to watch only (tui_gateway/methods_display.py): its status, and one JPEG grab
	// of the screen, which never changes who drives it and is held back while a person does. Not
	// observe (the screen-sharing stream takes keys and clicks), the lease (take over), start, stop
	// or install: a desktop driven from the phone could open a terminal and switch approvals off.
	"display.status":    noParams("display.status"),
	"display.thumbnail": noParams("display.thumbnail"),
	// Signing in to an OAuth MCP server, the redirect caught by the phone (mcpoauth.go).
	mcpOAuthStartMethod:    mcpOAuthStartRule,
	mcpOAuthPollMethod:     mcpOAuthFlowRule(mcpOAuthPollMethod),
	mcpOAuthCallbackMethod: mcpOAuthCallbackRule,
	mcpOAuthCancelMethod:   mcpOAuthFlowRule(mcpOAuthCancelMethod),
	// Settings the app may change, and reading them.
	"config.get": nil,
	"config.set": configSet,
	// A connections card: skip rows and Continue. Approving a row installs or signs in, can
	// run code and carries credentials in env, so that stays on the desktop
	// (tools/connectors/mcp.py:574-604 apply_answer).
	"connection.respond": connectionRespond,
	// Whether Hermes' own OAuth sign-ins to model providers still work, and re-checking one after
	// it was renewed where Hermes runs (tui_gateway/methods_provider_auth.py). Health only: the
	// refresh re-reads Hermes' stored credentials and takes none, and neither runs a turn or touches
	// an approval. No profile: each reads the gateway's own.
	"provider.auth.status":  noParams("provider.auth.status"),
	"provider.auth.refresh": nil,
	// Models and projects (folders).
	"model.options":             nil,
	"projects.list":             nil,
	"projects.tree":             nil,
	"projects.get":              nil,
	"projects.project_sessions": nil,
	"projects.create":           nil,
	"projects.update":           nil,
	"projects.archive":          nil,
	"projects.delete":           nil,
	// The command catalog, and the commands and skills reviewed in commands.go.
	"commands.catalog": commandsCatalog,
	"slash.exec":       slashExec, // only the commands in commands.go
	// One stateless completion with no tools (agent/oneshot.py run_oneshot: a system and a user
	// message to call_llm, text back), used to pick a new thread's folder. It touches no session
	// state and no approval.
	"llm.oneshot": llmOneshot,
}

// session.mutate operations: only the ones the app sends (file, switch model or reasoning,
// branch), each with its payload's shape in params.go. edit_policy, editor_mcp, workspace and
// import change what the agent may do and stay off the app socket.
// rename and sidebar's pinned, hidden and unread are the thread's own title and flags: metadata
// Hermes stores on the row (persistence/authority/runtime.py Rename, Sidebar; unread is the
// last_read_at watermark), read by no turn and no approval.
// compress and reset (what /compress and /new do) publish a new transcript target, which Hermes
// refuses while a turn runs or its outcome is unknown (persistence/sqlite/authority/_runtime_guards.py
// require_target_advanceable), so no approval is open; both take an empty payload here.
var mutateOperations = map[string]bool{
	"sidebar": true, "model": true, "reasoning": true, "branch": true, "rename": true, "compress": true, "reset": true,
}

// configKeys are the settings the app may write.
var configKeys = map[string]bool{"show_reasoning": true}

// sessionMutate allows the operations in mutateOperations, each with the payload the app sends.
func sessionMutate(_ *connState, params json.RawMessage) *refusal {
	p, _ := strictValue(params) // already parsed strictly: numbers stay json.Number for the shapes
	obj, _ := p.(map[string]any)
	payload := obj["payload"]
	delete(obj, "payload")
	if !mutateFields.fits(obj) {
		return &refusal{"invalid_params", "session.mutate takes only the parameters the app sends"}
	}
	op, _ := obj["operation"].(string)
	if !mutateOperations[op] {
		return &refusal{"operation_not_allowed", "session.mutate " + op + " is not available from the app"}
	}
	if !mutatePayloadFits(op, payload) {
		return &refusal{"invalid_params", "session.mutate " + op + " takes only the payload the app sends"}
	}
	return nil
}

func configSet(_ *connState, params json.RawMessage) *refusal {
	var p struct {
		Key string `json:"key"`
	}
	_ = json.Unmarshal(params, &p)
	if !configKeys[p.Key] {
		return &refusal{"setting_not_allowed", "config.set " + p.Key + " is not available from the app"}
	}
	return nil
}

func promptSubmit(c *connState, params json.RawMessage) *refusal {
	var p struct {
		SessionID    string  `json:"session_id"`
		Text         string  `json:"text"`
		Surface      *string `json:"surface"`
		VoiceContext *string `json:"voice_context"`
	}
	_ = json.Unmarshal(params, &p)
	if r := voiceTurnRefusal(p.Surface, p.VoiceContext); r != nil {
		return r
	}
	// Only into a thread this socket opened: its own view of open approvals covers only those.
	if !c.isAttached(p.SessionID) {
		return &refusal{"session_not_attached", "open the thread (session.create or session.resume) on this connection first"}
	}
	if code, msg := MessageRefusal(p.Text, c.approvalOpen(p.SessionID)); code != "" {
		return &refusal{code, msg}
	}
	return nil
}

// MessageRefusal says why a message can't be sent from the phone, or "" if it can: no slash
// commands, and no reply Hermes would take as an answer while an approval is open. The bridge's
// own sends (a reply from a notification) go through it too.
func MessageRefusal(text string, approvalOpen bool) (code, message string) {
	t := strings.TrimSpace(text)
	if strings.HasPrefix(commandText(text), "/") {
		return "commands_not_allowed", "slash commands can't be sent as messages"
	}
	if approvalOpen && approvalWords[strings.ToLower(t)] {
		return "approval_requires_signature", "answer the open approval on its card"
	}
	return "", ""
}

// connState is what one app socket's policy remembers: which approvals are open per session, from
// the events and snapshots the gateway sends, and which requests were resumes, to read their replies.
type connState struct {
	mu        sync.Mutex
	open      map[string]map[string]bool // session id -> open approval prompt ids
	snapshots map[string]bool            // ids of session.create / session.resume requests
	catalogs  map[string]*catalog        // session id -> its last commands.catalog reply
	asked     map[string]string          // commands.catalog request id -> session id
	attached  map[string]bool            // sessions this socket created or resumed
	devices   map[string]string          // device.* request id from Hermes -> its method, until answered
	// elsewhere, if set, reports an approval the inbox watcher sees open in a session.
	elsewhere func(sessionID string) bool
}

func newConnState() *connState {
	return &connState{
		open: map[string]map[string]bool{}, snapshots: map[string]bool{},
		catalogs: map[string]*catalog{}, asked: map[string]string{}, attached: map[string]bool{},
		devices: map[string]string{},
	}
}

func (c *connState) approvalOpen(sessionID string) bool {
	c.mu.Lock()
	seen := len(c.open[sessionID]) > 0
	c.mu.Unlock()
	return seen || (c.elsewhere != nil && c.elsewhere(sessionID))
}

func (c *connState) isAttached(sessionID string) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.attached[sessionID]
}

// fromApp decides an app frame. It returns the bytes to forward to the gateway (nil: forward
// nothing) and the reply to send the app instead (nil: none). What it forwards is always its own
// encoding of the frame it checked (canon.go), so the gateway can't read the frame differently.
func (c *connState) fromApp(raw []byte) (reply, forward []byte) {
	f, err := parseAppFrame(raw)
	if err != nil {
		// Not one JSON-RPC object the bridge can read exactly: never forwarded.
		var probe struct {
			ID     json.RawMessage `json:"id"`
			Method json.RawMessage `json:"method"`
		}
		// A request gets a refusal; anything else (an answer to a server request) is dropped.
		if json.Unmarshal(raw, &probe) == nil && len(probe.Method) > 0 && len(probe.ID) > 0 && string(probe.ID) != "null" {
			return refuse(probe.ID, &refusal{"invalid_request", "the frame isn't a JSON-RPC request the bridge can check"}), nil
		}
		return nil, nil
	}
	if f.method == "" {
		// A response to a server request. The app may decline one, and answer only Hermes' device.*
		// requests for this phone, which the phone itself authorizes (device.go), and its own plugin's
		// phone tools (phonetools.go): a sudo password or
		// secret goes through POST /v1/requests/{id}/value, signed with the approval key.
		if f.hasResult {
			return nil, c.deviceAnswer(f)
		}
		c.mu.Lock()
		delete(c.devices, string(f.idJSON()))
		c.mu.Unlock()
		return nil, encode(map[string]any{"jsonrpc": "2.0", "id": f.id, "error": declined(raw)})
	}
	params := f.paramsJSON()
	rule, known := allowed[f.method]
	var r *refusal
	switch {
	case !known && f.method == "approval.respond":
		r = &refusal{"approval_requires_signature", "answer approvals with POST /v1/requests/{id}/respond signed by the approval key"}
	case !known:
		r = &refusal{"method_not_allowed", f.method + " is not available through the bridge"}
	default:
		if r = paramsRefusal(f.method, f.params); r == nil && rule != nil {
			r = rule(c, params)
		}
	}
	out := map[string]any{"jsonrpc": "2.0", "method": f.method, "params": f.params}
	if !f.isRequest() {
		// Notifications get no answer; drop a refused one rather than forward it.
		if r != nil {
			return nil, nil
		}
		if f.hasID {
			out["id"] = nil
		}
		return nil, encode(out)
	}
	if r != nil {
		return refuse(f.idJSON(), r), nil
	}
	id := string(f.idJSON())
	switch f.method {
	case "session.create", "session.resume":
		c.mu.Lock()
		c.snapshots[id] = true
		c.mu.Unlock()
	case "commands.catalog":
		sessionID, _ := f.params["session_id"].(string)
		c.mu.Lock()
		c.asked[id] = sessionID
		c.mu.Unlock()
	}
	out["id"] = f.id
	return nil, encode(out)
}

// declined is the error object of a declined server request, rebuilt from its parts.
func declined(raw []byte) map[string]any {
	var e struct {
		Error struct {
			Code    json.Number `json:"code"`
			Message string      `json:"message"`
		} `json:"error"`
	}
	_ = json.Unmarshal(raw, &e)
	return map[string]any{"code": e.Error.Code, "message": e.Error.Message}
}

func refuse(id json.RawMessage, r *refusal) []byte {
	out, _ := json.Marshal(map[string]any{
		"jsonrpc": "2.0",
		"id":      id,
		"error": map[string]any{
			"code":    4003,
			"message": r.Reason,
			"data":    map[string]any{"reason": r.Reason, "detail": r.Detail},
		},
	})
	return out
}

// fromGateway watches what the gateway sends the app for approvals opening and closing.
func (c *connState) fromGateway(raw []byte) {
	// Cheap test first: most frames are deltas.
	s := string(raw)
	c.mu.Lock()
	awaiting := len(c.snapshots) > 0
	c.mu.Unlock()
	if !awaiting && !strings.Contains(s, "approval") && !strings.Contains(s, `"prompts"`) && !strings.Contains(s, `"skills"`) &&
		!strings.Contains(s, `"device.`) && !strings.Contains(s, `"plugin.request"`) {
		return
	}
	var f gateway.Frame
	if json.Unmarshal(raw, &f) != nil {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if strings.HasPrefix(f.Method, "device.") && len(f.ID) > 0 {
		c.sawDeviceRequest(string(f.ID), f.Method)
		return
	}
	if f.Method == "plugin.request" && len(f.ID) > 0 {
		c.sawPluginRequest(string(f.ID), f.Params)
		return
	}
	if f.Method == "event" {
		var e struct {
			Type      string `json:"type"`
			SessionID string `json:"session_id"`
			Payload   struct {
				PromptID string `json:"prompt_id"`
			} `json:"payload"`
		}
		if json.Unmarshal(f.Params, &e) != nil || e.Payload.PromptID == "" {
			return
		}
		switch e.Type {
		case "approval.request":
			c.add(e.SessionID, e.Payload.PromptID)
		case "approval.settled", "approval.cancelled":
			for _, ids := range c.open {
				delete(ids, e.Payload.PromptID)
			}
		}
		return
	}
	if sessionID, ok := c.asked[string(f.ID)]; ok && len(f.ID) > 0 {
		delete(c.asked, string(f.ID))
		if cat := parseCatalog(f.Result); cat != nil {
			c.catalogs[sessionID] = cat
		}
		return
	}
	if len(f.ID) == 0 || !c.snapshots[string(f.ID)] {
		return
	}
	delete(c.snapshots, string(f.ID))
	var snap struct {
		SessionID string `json:"session_id"`
		Prompts   []struct {
			Kind     string `json:"kind"`
			PromptID string `json:"prompt_id"`
		} `json:"prompts"`
	}
	if json.Unmarshal(f.Result, &snap) != nil || snap.SessionID == "" {
		return
	}
	// A snapshot is the whole truth for its session.
	c.attached[snap.SessionID] = true
	delete(c.open, snap.SessionID)
	for _, p := range snap.Prompts {
		if p.Kind == "approval" && p.PromptID != "" {
			c.add(snap.SessionID, p.PromptID)
		}
	}
}

func (c *connState) add(sessionID, promptID string) {
	if c.open[sessionID] == nil {
		c.open[sessionID] = map[string]bool{}
	}
	c.open[sessionID][promptID] = true
}

// connectionRespond lets the app skip connections and Continue: every row must be
// maxOneshotTokens bounds a one-shot's reply: the app asks for a folder name, not prose.
const maxOneshotTokens = 64

// llmOneshot allows the app's own prompt on the session's model and nothing else: no profile (it
// would run on, and bill, another profile's provider), no task or template (other backends and
// prompts), and a short reply.
func llmOneshot(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"operation_not_allowed", "only a short one-shot on the thread's model is available from the app"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	for k, v := range p {
		switch k {
		case "instructions", "input", "session_id", "temperature":
		case "max_tokens":
			var n int
			if json.Unmarshal(v, &n) != nil || n < 1 || n > maxOneshotTokens {
				return deny
			}
		default:
			return deny
		}
	}
	if _, ok := p["max_tokens"]; !ok {
		return deny // Hermes defaults to 1024
	}
	return nil
}

// "skipped" with no env, settled_by only "continue", no typed "said" answer, and the
// operation must belong to a session (not the account).
func connectionRespond(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"operation_not_allowed", "only skipping connections and Continue are available from the app"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	for k := range p {
		if k != "op_id" && k != "owner" && k != "result" {
			return deny
		}
	}
	var owner struct {
		Type string `json:"type"`
	}
	if json.Unmarshal(p["owner"], &owner) != nil || owner.Type != "session" {
		return deny
	}
	var result map[string]json.RawMessage
	if json.Unmarshal(p["result"], &result) != nil {
		return deny
	}
	for k, v := range result {
		switch k {
		case "settled_by":
			var by string
			if json.Unmarshal(v, &by) != nil || by != "continue" {
				return deny
			}
		case "targets":
			var targets []map[string]json.RawMessage
			if json.Unmarshal(v, &targets) != nil {
				return deny
			}
			for _, t := range targets {
				var status string
				if json.Unmarshal(t["status"], &status) != nil || status != "skipped" {
					return deny
				}
				for tk := range t {
					if tk != "name" && tk != "status" {
						return deny
					}
				}
			}
		default:
			return deny
		}
	}
	return nil
}

// attachmentRefs is Hermes' leading attachment references, which it strips before deciding
// whether a message is a command (gateway/platforms/event.py _ATTACHMENT_REF_RE).
var attachmentRefs = regexp.MustCompile(`(?i)^(?:@(?:image|file|url):[^\n]+\n?)+`)

// commandText is the text Hermes tests for a leading "/" (MessageEvent._command_text): leading
// space stripped, then leading attachment references, then space again. Python's str.lstrip
// also strips \x1c-\x1f, which unicode.IsSpace doesn't.
func commandText(text string) string {
	strip := func(s string) string {
		return strings.TrimLeftFunc(s, func(r rune) bool { return unicode.IsSpace(r) || (r >= 0x1c && r <= 0x1f) })
	}
	return strip(attachmentRefs.ReplaceAllString(strip(text), ""))
}
