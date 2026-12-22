package fakegateway

import "testing"

func TestParseLoop(t *testing.T) {
	for arg, want := range map[string]struct {
		prompt string
		every  int
	}{
		"15m Check the build":                       {"Check the build", 900},
		"Tidy the inbox --times 3":                  {"Tidy the inbox", 0},
		"1h Check prices --later --until they drop": {"Check prices", 3600},
		"1d Water reminder --forever":               {"Water reminder", 86400},
		"Stretch for 5m":                            {"Stretch for 5m", 0},
	} {
		if p, e := parseLoop(arg); p != want.prompt || e != want.every {
			t.Errorf("%q: %q %d", arg, p, e)
		}
	}
}
