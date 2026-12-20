package api_test

import (
	"net/http"
	"testing"
)

func TestAboutSaysTheBridgesVersionToAPairedDevice(t *testing.T) {
	e := newEnv(t)
	e.api.Version = "0.1.6"
	if res, err := http.Get(e.server.URL + "/v1/about"); err != nil || res.StatusCode != http.StatusUnauthorized {
		t.Fatalf("unsigned: %v %v", res, err)
	}
	d := e.pair("pixel")
	res, body := d.do("GET", "/v1/about", nil)
	if res.StatusCode != http.StatusOK || string(body) != `{"bridge":"0.1.6"}`+"\n" {
		t.Fatalf("got %d %q", res.StatusCode, body)
	}
}
