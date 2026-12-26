package installer

import (
	"strings"
	"testing"
)

func TestEndpointSaved(t *testing.T) {
	long := strings.Repeat("x", 300)
	for _, c := range []struct {
		found       int
		probe, want string
	}{
		{1, "", "Saved box. It lists 1 model, now in the picker."},
		{8, "", "Saved box. It lists 8 models, now in the picker."},
		{0, "connection refused", "Saved box, but Hermes couldn't list its models: connection refused"},
		{0, long, "Saved box, but Hermes couldn't list its models: " + long[:200]},
		{0, "", "Saved box. Its models show in the picker."},
	} {
		if got := endpointSaved("box", c.found, c.probe); got != c.want {
			t.Errorf("endpointSaved(%d, %q) = %q", c.found, c.probe, got)
		}
	}
}

func TestEndpointURL(t *testing.T) {
	for u, ok := range map[string]bool{
		"https://ai.example.org/v1": true, "https://ai.example.org:8443/v1": true,
		"http://ai.example.org/v1": false, "https://u:p@ai.example.org": false, "https://a.example/v1?k=1": false,
		"https://a.example/v1#x": false, "https:///v1": false, "": false, "https://a.example/ v1": false,
	} {
		if got := EndpointURL(u) == nil; got != ok {
			t.Errorf("EndpointURL(%q) ok = %v, want %v", u, got, ok)
		}
	}
}
