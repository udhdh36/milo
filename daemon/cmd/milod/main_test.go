package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestParseRelayPathVariants(t *testing.T) {
	cases := []struct {
		in   string
		want string
	}{
		{"wss://relay.example.com", "/v1/relay/host"},
		{"wss://relay.example.com/", "/v1/relay/host"},
		{"wss://relay.example.com/v1/relay", "/v1/relay/host"},
		{"wss://relay.example.com/v1/relay/client", "/v1/relay/host"},
		{"wss://relay.example.com/v1/relay/host", "/v1/relay/host"},
		{"https://relay.example.com/custom/v1/relay/client", "/custom/v1/relay/host"},
	}
	for _, tc := range cases {
		if got := parseRelayPath(tc.in); got != tc.want {
			t.Errorf("parseRelayPath(%q) = %q, want %q", tc.in, got, tc.want)
		}
	}
}

func TestRelayOnlyHandlerBlocksDaemonEndpoints(t *testing.T) {
	hs := httptest.NewServer(newRelayOnlyHandler())
	defer hs.Close()

	resp, err := http.Get(hs.URL + "/v1/health")
	if err != nil {
		t.Fatalf("health get: %v", err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on /v1/health, got %d", resp.StatusCode)
	}

	// Daemon endpoints MUST NOT be exposed in -relay-only mode.
	for _, blocked := range []string{"/ws", "/v1/pair/exchange", "/v1/host/info", "/v1/pair/offer"} {
		r, err := http.Get(hs.URL + blocked)
		if err != nil {
			t.Fatalf("get %s: %v", blocked, err)
		}
		r.Body.Close()
		if r.StatusCode != http.StatusNotFound {
			t.Fatalf("expected 404 on %s in relay-only mode, got %d", blocked, r.StatusCode)
		}
	}

	// /v1/relay/host exists (rejects plain non-WS GET with 400/426, never 404).
	r, err := http.Get(hs.URL + "/v1/relay/host?serverId=test")
	if err != nil {
		t.Fatalf("get relay host: %v", err)
	}
	r.Body.Close()
	if r.StatusCode == http.StatusNotFound || strings.Contains(r.Status, "404") {
		t.Fatalf("expected /v1/relay/host to be mounted, got %d", r.StatusCode)
	}
}

func TestListenTCPDualStackAcceptsIPv4AndIPv6(t *testing.T) {
	ln, err := listenTCPDualStack("0.0.0.0:0")
	if err != nil {
		t.Fatalf("listenTCPDualStack(0.0.0.0:0): %v", err)
	}
	defer ln.Close()

	srv := &http.Server{Handler: newRelayOnlyHandler()}
	defer srv.Close()
	go func() { _ = srv.Serve(ln) }()

	_, port, err := splitHostPortForTest(ln.Addr().String())
	if err != nil {
		t.Fatalf("splitHostPort: %v", err)
	}

	resp4, err := http.Get("http://127.0.0.1:" + port + "/v1/health")
	if err != nil {
		t.Fatalf("IPv4 GET against dual-stack wildcard listener failed: %v", err)
	}
	resp4.Body.Close()
	if resp4.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 over IPv4, got %d", resp4.StatusCode)
	}

	// Verify IPv6 loopback also succeeds whenever the host kernel has ::1 enabled.
	if probe6, err6 := listenTCPDualStack("[::1]:0"); err6 == nil {
		_ = probe6.Close()
		resp6, err := http.Get("http://[::1]:" + port + "/v1/health")
		if err != nil {
			t.Fatalf("IPv6 GET against dual-stack 0.0.0.0 wildcard listener failed: %v", err)
		}
		resp6.Body.Close()
		if resp6.StatusCode != http.StatusOK {
			t.Fatalf("expected 200 over IPv6, got %d", resp6.StatusCode)
		}
	}
}

func splitHostPortForTest(addr string) (string, string, error) {
	idx := strings.LastIndex(addr, ":")
	if idx < 0 {
		return addr, "", http.ErrNotSupported
	}
	return addr[:idx], addr[idx+1:], nil
}
