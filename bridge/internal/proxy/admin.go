package proxy

import (
	"encoding/json"
	"regexp"
	"strings"
	"unicode"
	"unicode/utf8"
)

// The app's Usage and Memory & Learning screens: reads only. Every write (a memory's edit, the
// soul, the curator) goes through the bridge's REST endpoints, signed with the approval key, never
// through here. None of these runs a turn or touches a prompt, so none can answer or turn off an
// approval, and none takes a profile, so each reads the gateway's own.
const (
	// The hermes-android plugin's reads of what Hermes' dashboard shows (admin.py).
	usageMethod        = "plugin.hermes-android.usage"
	memoryStatusMethod = "plugin.hermes-android.memory_status"
	learningMethod     = "plugin.hermes-android.learning"
	soulMethod         = "plugin.hermes-android.soul"
	// One page of Hermes' curated plugin catalog (catalog.py). Installing goes through the bridge.
	catalogMethod = "plugin.hermes-android.catalog"
	// One catalog plugin's README at its pinned commit, fetched by Hermes for the app's plugin page.
	catalogReadmeMethod = "plugin.hermes-android.catalog_readme"
	// The page or picture a reply's ::preview{file} names, from Hermes' working or scratch folder
	// only, and nothing but HTML and pictures (previews.py).
	previewFileMethod = "plugin.hermes-android.preview_file"
	// Which keys an installed plugin asks for, and whether each is set: never a value (keys.py).
	// Saving them (set_plugin_keys) is the bridge's alone, for a signed install request.
	pluginKeysMethod = "plugin.hermes-android.plugin_keys"
	// Which of Hermes' own keys the phone may set are set, each with its fingerprint: never a
	// value (keys.py). Saving them (set_hermes_keys) is the bridge's alone, as above.
	hermesKeysMethod = "plugin.hermes-android.hermes_keys"
	// Hermes' voice settings the phone may change, with their values now (voice_settings.py).
	// Saving them (set_voice_settings) is the bridge's alone, as above.
	voiceSettingsMethod = "plugin.hermes-android.voice_settings"
	// The approval mode and approvals.tools' per-tool rules, as Hermes reads them (admin.py). Only
	// shown: a rule changes in the config repository, never from the phone.
	approvalRulesMethod = "plugin.hermes-android.approval_rules"
	// Hermes' custom model endpoints: addresses and whether each has a key (its fingerprint),
	// never a key (endpoints.py). Changing one (set_endpoint, remove_endpoint) is the bridge's
	// alone, for a signed install request.
	endpointsMethod = "plugin.hermes-android.endpoints"
	// What each custom endpoint's own /models says its models cost, per million tokens, for the
	// picker (Hermes' own leaves it out for these). Read-only; its keys go only to their addresses.
	endpointPricesMethod = "plugin.hermes-android.endpoint_prices"
)

// noParams allows a method with no params, null or {}.
func noParams(method string) check {
	return func(_ *connState, params json.RawMessage) *refusal {
		var p map[string]json.RawMessage
		if len(params) == 0 || string(params) == "null" || (json.Unmarshal(params, &p) == nil && len(p) == 0) {
			return nil
		}
		return &refusal{"invalid_params", method + " takes no params"}
	}
}

func usageRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if len(params) == 0 || string(params) == "null" {
		return nil
	}
	if json.Unmarshal(params, &p) != nil || len(p) > 1 || (len(p) == 1 && p["days"] == nil) {
		return &refusal{"invalid_params", usageMethod + " takes only days"}
	}
	if raw := p["days"]; raw != nil {
		var days int
		if json.Unmarshal(raw, &days) != nil || days < 1 || days > 365 {
			return &refusal{"invalid_params", "days must be 1-365"}
		}
	}
	return nil
}

func learningDetailRule(_ *connState, params json.RawMessage) *refusal {
	var p struct {
		ID string `json:"id"`
	}
	var keys map[string]json.RawMessage
	if json.Unmarshal(params, &keys) != nil || len(keys) != 1 || json.Unmarshal(params, &p) != nil || !learningID(p.ID) {
		return &refusal{"invalid_params", "learning.detail takes one node's id"}
	}
	return nil
}

// learningID is a skill's name or a memory node's id (memory:<memory|profile>:<n>:<fingerprint>).
func learningID(id string) bool {
	if id == "" || len(id) > 256 || !utf8.ValidString(id) {
		return false
	}
	for _, r := range id {
		if unicode.IsControl(r) {
			return false
		}
	}
	return true
}

// catalogRule allows a search of the catalog: query, category, offset and limit, nothing else.
func catalogRule(_ *connState, params json.RawMessage) *refusal {
	if len(params) == 0 || string(params) == "null" {
		return nil
	}
	var p struct {
		Query    *string `json:"query"`
		Category *string `json:"category"`
		Offset   *int    `json:"offset"`
		Limit    *int    `json:"limit"`
	}
	var keys map[string]json.RawMessage
	bad := &refusal{"invalid_params", catalogMethod + " takes query, category, offset (0-100000) and limit (1-50)"}
	if json.Unmarshal(params, &keys) != nil || json.Unmarshal(params, &p) != nil {
		return bad
	}
	for k := range keys {
		switch k {
		case "query", "category", "offset", "limit":
		default:
			return bad
		}
	}
	if (p.Query != nil && utf8.RuneCountInString(*p.Query) > 100) || (p.Category != nil && len(*p.Category) > 20) ||
		(p.Offset != nil && (*p.Offset < 0 || *p.Offset > 100000)) || (p.Limit != nil && (*p.Limit < 1 || *p.Limit > 50)) {
		return bad
	}
	return nil
}

// pluginKeysRule allows the keys of one plugin, named as Hermes lists its user plugins.
func pluginKeysRule(_ *connState, params json.RawMessage) *refusal {
	return oneName(pluginKeysMethod, params)
}

// catalogReadmeRule allows one catalog plugin's README, by the catalog's name for it.
func catalogReadmeRule(_ *connState, params json.RawMessage) *refusal {
	return oneName(catalogReadmeMethod, params)
}

// previewFileRule allows {path}: one path, up to 4096 bytes. The plugin decides what it may read.
func previewFileRule(_ *connState, params json.RawMessage) *refusal {
	var p struct {
		Path string `json:"path"`
	}
	var keys map[string]json.RawMessage
	if json.Unmarshal(params, &keys) != nil || len(keys) != 1 || json.Unmarshal(params, &p) != nil || p.Path == "" || len(p.Path) > 4096 {
		return &refusal{"invalid_params", previewFileMethod + " takes one path"}
	}
	return nil
}

// inputImageMethod is the hermes-android plugin's read of a picture the user sent
// (internal/hermesplugin/hermes-android inputs.py): a file of Hermes' content-addressed store of
// message inputs, whose bytes must still match its folder's hash. It runs no turn and touches no
// prompt, so it can't answer or turn off an approval.
const inputImageMethod = "plugin.hermes-android.input_image"

var inputImagePath = regexp.MustCompile(`^/[^\x00]*/native-inputs/[0-9a-f]{64}/[^/\x00]{1,255}$`)

// inputImageRule allows {path}: a file directly in a native-inputs/<sha256> folder, with no "..".
func inputImageRule(_ *connState, params json.RawMessage) *refusal {
	var p struct {
		Path string `json:"path"`
	}
	var keys map[string]json.RawMessage
	if json.Unmarshal(params, &keys) != nil || len(keys) != 1 || json.Unmarshal(params, &p) != nil ||
		len(p.Path) > 4096 || !inputImagePath.MatchString(p.Path) || strings.Contains(p.Path, "/../") {
		return &refusal{"invalid_params", inputImageMethod + " takes the path of a picture from a message"}
	}
	return nil
}

// oneName refuses anything but {name} with a plugin's name.
func oneName(method string, params json.RawMessage) *refusal {
	var p struct {
		Name string `json:"name"`
	}
	var keys map[string]json.RawMessage
	if json.Unmarshal(params, &keys) != nil || len(keys) != 1 || json.Unmarshal(params, &p) != nil || !pluginName.MatchString(p.Name) {
		return &refusal{"invalid_params", method + " takes one plugin's name"}
	}
	return nil
}

var pluginName = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$`)

func pluginsListRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	if len(params) == 0 || string(params) == "null" {
		return nil
	}
	if json.Unmarshal(params, &p) != nil {
		return &refusal{"invalid_params", "plugins.manage takes {action: list}"}
	}
	var action string
	switch {
	case len(p) == 0:
		return nil
	case len(p) == 1 && p["action"] != nil && json.Unmarshal(p["action"], &action) == nil && action == "list":
		return nil
	}
	return &refusal{"method_not_allowed", "only plugins.manage's list is allowed; installs and switches go through the installer"}
}
