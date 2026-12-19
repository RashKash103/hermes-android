package proxy

import (
	"encoding/json"
	"regexp"
	"strings"
)

// Slash commands the phone may run with slash.exec. Hermes resolves a typed name in this order
// (gateway/session_commands.py execute_command, Hermes v1.0.7):
//
//  1. a registry command or registry alias (hermes_cli/commands.py resolve_command, the name
//     lowercased with "_" read as "-");
//  2. otherwise a quick_commands entry, which may be an alias of any command, /approve included
//     (_resolve_alias), or a shell exec;
//  3. otherwise a plugin command, then a skill.
//
// So a registry name is safe to allow by name: no quick command can claim it. Anything else could
// be a quick alias of /approve, /deny or /yolo that the bridge can't see from the name; a skill is
// allowed only when this socket's last commands.catalog for the session lists it as a skill and no
// quick, plugin or registry entry shares its name.
//
// Left out on purpose: approve, deny (answer approvals), yolo, approvals (turn them off), the
// write forms of memory and skills (they approve staged writes, and "approval" turns that review
// off), cron writes, login (provider sign-in), debug (uploads a summary), voice, footer, pause,
// curator, autoprune, and everything Hermes itself refuses for a local session.
var commandRules = map[string]func(arg string) bool{
	// Reads.
	"help":        anyArg,
	"status":      anyArg,
	"context":     anyArg,
	"version":     anyArg,
	"whoami":      anyArg,
	"profile":     anyArg,
	"diff":        anyArg,
	"insights":    anyArg,
	"billing":     anyArg,
	"bundles":     anyArg,
	"toolsets":    anyArg,
	"platforms":   bare,
	"usage":       bare,   // "/usage reset" redeems a credit
	"suggestions": bare,   // accept or catalog schedules jobs
	"kanban":      anyArg, // Hermes refuses every verb that writes the board (_KANBAN_READS)
	"skills":      firstWordIn("", "pending", "diff"),
	"memory":      firstWordIn("", "pending"),
	"cron":        firstWordIn("", "list"),
	// Controls of this session's own state.
	"title":       anyArg,
	"reasoning":   anyArg,
	"verbose":     anyArg,
	"fast":        anyArg,
	"personality": anyArg,
	"busy":        anyArg,
	"goal":        goalArg,
	"loop":        loopArg,
	"review":      anyArg,
	"refine":      anyArg,
	// Prompt rewriters: Hermes answers with text the app submits as an ordinary message.
	"plan":      anyArg,
	"learn":     anyArg,
	"init":      anyArg,
	"moa":       anyArg,
	"blueprint": anyArg,
}

// Registry aliases of the commands above (hermes_cli/commands.py COMMAND_REGISTRY).
var commandAliases = map[string]string{"ctx": "context", "v": "version", "suggest": "suggestions", "bp": "blueprint"}

func anyArg(string) bool { return true }

// goalArg refuses "/goal gate add": a gate is a shell command the goal loop runs with no approval
// (hermes_cli/goals/manager.py run_gate, subprocess shell=True), and the TUI gateway authorizes
// adding one for any local session (methods_tools.py _cmd_goal, authorize_gate=lambda: None).
// Listing, removing and clearing gates only take checks away from Hermes' own goal loop.
func goalArg(arg string) bool {
	f := strings.Fields(strings.ToLower(arg))
	return !(len(f) >= 2 && f[0] == "gate" && f[1] == "add")
}

var (
	loopFlagRE  = regexp.MustCompile(`(?:^|\s)--(?:forever|later)(?:\s|$)`)
	loopTimesRE = regexp.MustCompile(`\s--times\s+(\S+)`)
	loopUntilRE = regexp.MustCompile(`(?s)\s--until\s+(.+)$`)
	// hermes_cli/loops.py parse_interval_token: 30s, 5m, 2h, 1h30m, and /heartbeat's spellings
	// (1.5h, 90sec, 10min, 2hours, 1d). Over-matching only makes the check stricter.
	loopIntervalRE = regexp.MustCompile(`^(?i)(\d+h)?(\d+m)?(\d+s)?$|^(?i)\d+(\.\d+)?\s*(s|sec|secs|second|seconds|m|min|mins|minute|minutes|h|hr|hrs|hour|hours|d|day|days)$`)
)

// LoopPrompt is the prompt "/loop <arg>" would run on every tick, parsed as
// hermes_cli/loops.py parse_loop_args does (v1.0.7), or "" for none.
func LoopPrompt(arg string) string {
	raw := strings.TrimSpace(arg)
	for loopFlagRE.MatchString(raw) {
		raw = strings.TrimSpace(loopFlagRE.ReplaceAllString(raw, " "))
	}
	if m := loopTimesRE.FindStringIndex(raw); m != nil {
		raw = strings.TrimSpace(raw[:m[0]] + raw[m[1]:])
	}
	if m := loopUntilRE.FindStringIndex(raw); m != nil {
		raw = strings.TrimSpace(raw[:m[0]])
	}
	tokens := strings.SplitN(raw, " ", 2)
	if len(tokens) == 2 && strings.EqualFold(tokens[0], "every") {
		raw = strings.TrimSpace(tokens[1])
		tokens = strings.SplitN(raw, " ", 2)
	}
	if len(tokens) > 0 && tokens[0] != "" && loopIntervalRE.MatchString(tokens[0]) {
		raw = ""
		if len(tokens) == 2 {
			raw = strings.TrimSpace(tokens[1])
		}
	}
	return raw
}

// loopArg refuses a loop whose prompt is a slash command or an approval word. Hermes runs a
// slash prompt through command.dispatch on every tick (tui_gateway/session_notifications.py
// _notif_slash_loop_tick), out of this proxy's sight: "/loop 1m /yolo" would turn approvals off.
// The bare-word check assumes an approval may be open when the tick fires.
func loopArg(arg string) bool {
	// The parsed prompt, and the text with one or two leading words dropped, in case Hermes reads
	// a word as an interval (or "every") that this parse doesn't.
	candidates := []string{LoopPrompt(arg), strings.TrimSpace(arg)}
	rest := strings.TrimSpace(loopFlagRE.ReplaceAllString(" "+arg+" ", " "))
	for i := 0; i < 2; i++ {
		parts := strings.SplitN(rest, " ", 2)
		if len(parts) < 2 {
			break
		}
		rest = strings.TrimSpace(parts[1])
		candidates = append(candidates, rest)
	}
	for _, p := range candidates {
		if code, _ := MessageRefusal(p, true); code != "" {
			return false
		}
	}
	return true
}

func bare(arg string) bool { return strings.TrimSpace(arg) == "" }

func firstWordIn(words ...string) func(string) bool {
	return func(arg string) bool {
		f := strings.Fields(arg)
		first := ""
		if len(f) > 0 {
			first = strings.ToLower(f[0])
		}
		for _, w := range words {
			if first == w {
				return true
			}
		}
		return false
	}
}

// commandName is Hermes' lookup key for a typed name: no slash, lowercase, "_" spelled "-".
func commandName(name string) string {
	return strings.ReplaceAll(strings.ToLower(strings.TrimLeft(strings.TrimSpace(name), "/")), "_", "-")
}

// splitCommand reads "/name args" as Hermes' _parse does.
func splitCommand(text string) (name, arg string) {
	t := strings.TrimLeft(strings.TrimSpace(text), "/")
	i := strings.IndexFunc(t, isSpace)
	if i < 0 {
		return t, ""
	}
	return t[:i], strings.TrimLeftFunc(t[i:], isSpace)
}

func isSpace(r rune) bool {
	return r == ' ' || r == '\t' || r == '\n' || r == '\r' || r == '\v' || r == '\f'
}

// catalog is what a commands.catalog reply says about names: the skills, and every other name.
type catalog struct {
	skills map[string]bool // normalized skill names
	others map[string]bool // normalized registry, alias, quick, plugin and client names
}

func parseCatalog(result json.RawMessage) *catalog {
	var r struct {
		Pairs          [][]json.RawMessage        `json:"pairs"`
		Canon          map[string]string          `json:"canon"`
		Commands       map[string]json.RawMessage `json:"commands"`
		Skills         map[string]json.RawMessage `json:"skills"`
		PluginCommands map[string]json.RawMessage `json:"plugin_commands"`
		Categories     []struct {
			Name  string              `json:"name"`
			Pairs [][]json.RawMessage `json:"pairs"`
		} `json:"categories"`
	}
	if json.Unmarshal(result, &r) != nil {
		return nil
	}
	c := &catalog{skills: map[string]bool{}, others: map[string]bool{}}
	for k := range r.Skills {
		c.skills[commandName(k)] = true
	}
	for k, v := range r.Canon {
		c.others[commandName(k)] = true
		c.others[commandName(v)] = true
	}
	for k := range r.Commands {
		c.others[commandName(k)] = true
	}
	for k := range r.PluginCommands {
		c.others[commandName(k)] = true
	}
	// Skills are appended to pairs only, never to a category (command_discovery.py _catalog_skills):
	// a categorized name is always something else, even when a skill shares it.
	for _, cat := range r.Categories {
		for _, p := range cat.Pairs {
			var name string
			if len(p) > 0 && json.Unmarshal(p[0], &name) == nil {
				c.others[commandName(name)] = true
			}
		}
	}
	// Every listed name that isn't a skill is something else, whatever list it came from.
	for _, p := range r.Pairs {
		var name string
		if len(p) > 0 && json.Unmarshal(p[0], &name) == nil && !c.skills[commandName(name)] {
			c.others[commandName(name)] = true
		}
	}
	return c
}

func slashExec(c *connState, raw json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if json.Unmarshal(raw, &p) != nil {
		return &refusal{"invalid_params", ""}
	}
	for k := range p {
		if k != "session_id" && k != "command" {
			return &refusal{"invalid_params", "slash.exec takes only session_id and command from the app"}
		}
	}
	var sessionID, command string
	if json.Unmarshal(p["session_id"], &sessionID) != nil || json.Unmarshal(p["command"], &command) != nil {
		return &refusal{"invalid_params", ""}
	}
	typed, arg := splitCommand(command)
	name := commandName(typed)
	if canonical, ok := commandAliases[name]; ok {
		name = canonical
	}
	if rule, ok := commandRules[name]; ok {
		if rule(arg) {
			return nil
		}
		return &refusal{"command_not_allowed", "/" + name + " can't run with those arguments from the app"}
	}
	c.mu.Lock()
	cat := c.catalogs[sessionID]
	c.mu.Unlock()
	if cat != nil && name != "" && cat.skills[name] && !cat.others[name] {
		return nil
	}
	return &refusal{"command_not_allowed", "/" + typed + " isn't available from the app"}
}

func commandsCatalog(c *connState, raw json.RawMessage) *refusal {
	var p struct {
		SessionID string `json:"session_id"`
	}
	_ = json.Unmarshal(raw, &p)
	if p.SessionID == "" {
		// Skills are per session (its workspace adds project skills): ask with a session_id.
		return &refusal{"invalid_params", "commands.catalog needs a session_id from the app"}
	}
	return nil
}
