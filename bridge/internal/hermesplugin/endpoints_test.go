package hermesplugin

import "testing"

func TestEndpointNamesAndKeys(t *testing.T) {
	for _, ok := range []string{"local", "my-box-2", "a"} {
		if err := EndpointName(ok); err != nil {
			t.Errorf("%s: %v", ok, err)
		}
		if err := EndpointKeyName(EndpointKeyEnv(ok)); err != nil {
			t.Errorf("%s: %v", ok, err)
		}
	}
	for _, bad := range []string{"", "Local", "a/b", "-a", "a.b", "abcdefghijklmnopqrstuvwxyz0123456"} {
		if EndpointName(bad) == nil {
			t.Errorf("%q passed", bad)
		}
	}
	if got := EndpointKeyEnv("my-box"); got != "CUSTOM_ENDPOINT_MY_BOX_API_KEY" {
		t.Errorf("EndpointKeyEnv = %s", got)
	}
	for _, bad := range []string{"OPENAI_API_KEY", "CUSTOM_ENDPOINT__API_KEY", "CUSTOM_ENDPOINT_X_TOKEN", "HERMES_CUSTOM_X_API_KEY"} {
		if EndpointKeyName(bad) == nil {
			t.Errorf("%s passed", bad)
		}
	}
	// A plugin can never claim an endpoint's key.
	if PluginKeyName("CUSTOM_ENDPOINT_LOCAL_API_KEY") == nil {
		t.Error("a plugin may set an endpoint's key")
	}
}
