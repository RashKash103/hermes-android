package proxy

import (
	"context"
	"testing"
	"time"
)

func TestASocketClosesWhenItsSignInExpires(t *testing.T) {
	h := &Handler{RecheckEvery: time.Hour}
	kill := make(chan string, 1)
	go h.watch(context.Background(), "dev", time.Now().Add(20*time.Millisecond), kill)
	select {
	case why := <-kill:
		if why != "sign-in expired" {
			t.Fatal(why)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("still open")
	}
}

func TestCloseDeviceReachesOnlyThatDevice(t *testing.T) {
	h := &Handler{}
	a, doneA := h.register("a")
	b, doneB := h.register("b")
	defer doneA()
	defer doneB()
	h.CloseDevice("a")
	if len(a) != 1 || len(b) != 0 {
		t.Fatalf("a=%d b=%d", len(a), len(b))
	}
}
