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

func TestEndpointPrices(t *testing.T) {
	base := Request{Kind: KindEndpoint, Action: ActionAdd, Name: "box", URL: "https://ai.example.org/v1"}
	for _, c := range []struct {
		in, out string
		ok      bool
	}{
		{"0.6", "1.2", true}, {"0", "0", true}, {"9999.9999", "12", true}, {"", "", true},
		{"1", "", false}, {"", "1", false}, {"-1", "1", false}, {"1e3", "1", false}, {"10000", "1", false},
		{"01", "1", false}, {"1.23456", "1", false}, {"$1", "1", false},
	} {
		r := base
		r.PriceInput, r.PriceOutput = c.in, c.out
		if err := r.Validate(); (err == nil) != c.ok {
			t.Errorf("prices %q/%q: %v", c.in, c.out, err)
		}
	}
	other := Request{Kind: KindMCP, Action: ActionAdd, Name: "x", URL: "https://a.example", PriceInput: "1", PriceOutput: "1"}
	if other.Validate() == nil {
		t.Error("an MCP server took prices")
	}
	gone := Request{Kind: KindEndpoint, Action: ActionRemove, Name: "box", PriceInput: "1", PriceOutput: "1"}
	if gone.Validate() == nil {
		t.Error("remove took prices")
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
