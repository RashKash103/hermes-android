package proxy

import (
	"encoding/json"
	"regexp"
)

// pullRequestMethod is the hermes-android plugin's read of a GitHub pull request, for a card in a
// thread (pull_requests.py). Hermes reads it with its own GitHub access, by GET only, and returns
// the pull request's fields and a count of its checks: no credential reaches the bridge or the
// phone. It runs no turn and touches no approval.
const pullRequestMethod = "plugin.hermes-android.pull_request"

var pullRequestURL = regexp.MustCompile(`^https://github\.com/[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}/pull/[0-9]{1,9}/?$`)

func pullRequestRule(_ *connState, params json.RawMessage) *refusal {
	var p map[string]json.RawMessage
	var url string
	if json.Unmarshal(params, &p) != nil || len(p) != 1 || json.Unmarshal(p["url"], &url) != nil || !pullRequestURL.MatchString(url) {
		return &refusal{"invalid_params", pullRequestMethod + " takes only url, a GitHub pull request's"}
	}
	return nil
}
