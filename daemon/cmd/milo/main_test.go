package main

import "testing"

func TestResolveHostEndpoints(t *testing.T) {
	cases := []struct {
		in       string
		httpBase string
		wsAddr   string
		wsPath   string
		port     int
	}{
		{"127.0.0.1:8787", "http://127.0.0.1:8787", "127.0.0.1:8787", "/ws", 8787},
		{"https://foo.trycloudflare.com", "https://foo.trycloudflare.com", "wss://foo.trycloudflare.com", "/ws", 443},
		{"wss://foo.trycloudflare.com/ws", "https://foo.trycloudflare.com", "wss://foo.trycloudflare.com", "/ws", 443},
		{"http://192.168.1.9:9090/", "http://192.168.1.9:9090", "ws://192.168.1.9:9090", "/ws", 9090},
	}
	for _, tc := range cases {
		hb, wa, wp, port := resolveHostEndpoints(tc.in)
		if hb != tc.httpBase || wa != tc.wsAddr || wp != tc.wsPath || port != tc.port {
			t.Fatalf("resolveHostEndpoints(%q) = (%q, %q, %q, %d), want (%q, %q, %q, %d)",
				tc.in, hb, wa, wp, port, tc.httpBase, tc.wsAddr, tc.wsPath, tc.port)
		}
	}
}
