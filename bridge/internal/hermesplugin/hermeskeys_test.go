package hermesplugin

import (
	"regexp"
	"testing"
)

// Every key the phone may set is one Hermes reads (else it does nothing), and none is an address,
// a switch, the approval judge's key or an account or platform credential.
func TestHermesKeysAreOnlyProviderKeys(t *testing.T) {
	exact, _ := reserved()
	never := regexp.MustCompile(`(URL|_HOST|_PROXY|_ENDPOINT|_MODEL|_MODE)$|^(HERMES_|AUXILIARY_|GITHUB|GH_|COPILOT|GOOGLE_|GATEWAY_|API_SERVER|A2A_|WEBHOOK|TOOL_GATEWAY|TELEGRAM|DISCORD|SLACK|MATRIX|WHATSAPP|SIGNAL|TWILIO|AWS_|AZURE|CLOUDFLARE|VERCEL|DOCKER|MODAL|DAYTONA|OP_|BWS_|TERMINAL_)`)
	ks := HermesKeys()
	if len(ks) < 10 {
		t.Fatalf("only %d keys: is hermes_keys.txt read?", len(ks))
	}
	seen := map[string]bool{}
	for _, k := range ks {
		if k.Group != "voice" && k.Group != "models" && k.Group != "tools" {
			t.Errorf("%s: unknown group %q", k.Name, k.Group)
		}
		if !exact[k.Name] {
			t.Errorf("%s isn't a variable Hermes reads", k.Name)
		}
		if never.MatchString(k.Name) || !envName.MatchString(k.Name) || seen[k.Name] {
			t.Errorf("%s may not be set from the phone", k.Name)
		}
		seen[k.Name] = true
		if HermesKeyName(k.Name) != nil {
			t.Errorf("%s refused", k.Name)
		}
	}
	for _, name := range []string{"AUXILIARY_APPROVAL_API_KEY", "OPENAI_BASE_URL", "GITHUB_TOKEN", "HERMES_YOLO", "ANTHROPIC_API_KEY", "TELEGRAM_BOT_TOKEN"} {
		if HermesKeyName(name) == nil {
			t.Errorf("%s allowed", name)
		}
	}
}
