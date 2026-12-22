package proxy

import (
	"encoding/json"
	"regexp"
)

// cronRunsMethod is the hermes-android plugin's list of one scheduled job's runs
// (internal/hermesplugin/hermes-android cron_runs): session IDs and start times, read from Hermes'
// own state database through its read-only reader. It runs no turn and touches no prompt or job,
// so it can't answer or turn off an approval; the runs' messages come through session.transcript.
const cronRunsMethod = "plugin.hermes-android.cron_runs"

// cronJobsMethod is the plugin's cron_jobs: every job's whole instruction and whether it runs once
// (cron.manage's list sends only the first 100 characters). Takes nothing, only reads.
const cronJobsMethod = "plugin.hermes-android.cron_jobs"

var cronJobID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

func cronRunsRule(_ *connState, params json.RawMessage) *refusal {
	deny := &refusal{"invalid_params", cronRunsMethod + " takes a job_id and an optional limit (1-50) and offset"}
	var p map[string]json.RawMessage
	if json.Unmarshal(params, &p) != nil {
		return deny
	}
	for k, v := range p {
		switch k {
		case "job_id":
			var id string
			if json.Unmarshal(v, &id) != nil || !cronJobID.MatchString(id) {
				return deny
			}
		case "limit", "offset":
			var n int
			if json.Unmarshal(v, &n) != nil || n < 0 || (k == "limit" && (n < 1 || n > 50)) {
				return deny
			}
		default:
			return deny
		}
	}
	if p["job_id"] == nil {
		return deny
	}
	return nil
}
