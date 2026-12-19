package proxy

import "encoding/json"

// cronActions are what the app may do to a scheduled job through cron.manage
// (tui_gateway/methods_tools.py): list them, pause, resume or remove one by id or name. "add" stays
// off: a job runs unattended under cron's own approval mode, so making one is the desktop's (or the
// agent's, through its approved cronjob tool), not a phone socket's.
var cronActions = map[string]bool{"list": true, "pause": true, "resume": true, "remove": true}

func cronManage(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"operation_not_allowed", "only listing, pausing, resuming and removing scheduled jobs is available from the app"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	action := "list" // the gateway's default
	for k, v := range p {
		switch k {
		case "action":
			if json.Unmarshal(v, &action) != nil {
				return deny
			}
		case "name", "include_disabled":
		default:
			return deny
		}
	}
	if !cronActions[action] {
		return deny
	}
	if action != "list" {
		var name string
		if json.Unmarshal(p["name"], &name) != nil || name == "" {
			return &refusal{"invalid_params", "cron.manage " + action + " needs the job's id as name"}
		}
	}
	return nil
}
