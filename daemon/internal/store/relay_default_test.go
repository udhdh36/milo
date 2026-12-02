package store

import (
	"testing"
)

func TestApplyDefaultRelayURLRespectsExplicitDisableAndCustomOverride(t *testing.T) {
	dir := t.TempDir()
	const defaultRelay = "wss://relay.example.com/v1/relay/host"

	// 1. Fresh store picks up default relay URL automatically.
	s1, err := New(dir, 8787, "")
	if err != nil {
		t.Fatalf("New s1: %v", err)
	}
	if got := s1.ApplyDefaultRelayURL(defaultRelay); got != defaultRelay {
		t.Fatalf("expected default relay %q, got %q", defaultRelay, got)
	}
	if s1.HostInfo().RelayURL != defaultRelay {
		t.Fatalf("expected HostInfo.RelayURL %q, got %q", defaultRelay, s1.HostInfo().RelayURL)
	}
	s1.FlushNow()

	// 2. Explicitly clearing relay persists RelayDisabled and prevents default from re-applying on restart.
	s1.SetRelayURL("")
	s1.FlushNow()
	if s1.RelayURL() != "" {
		t.Fatalf("expected cleared relay URL, got %q", s1.RelayURL())
	}

	s2, err := New(dir, 8787, "")
	if err != nil {
		t.Fatalf("New s2: %v", err)
	}
	if got := s2.ApplyDefaultRelayURL(defaultRelay); got != "" {
		t.Fatalf("expected disabled relay to stay empty after restart, got %q", got)
	}

	// 3. Setting a custom relay URL re-enables relay and is never overwritten by defaultRelay.
	const customRelay = "wss://custom.example.com/v1/relay/host"
	s2.SetRelayURL(customRelay)
	s2.FlushNow()

	s3, err := New(dir, 8787, "")
	if err != nil {
		t.Fatalf("New s3: %v", err)
	}
	if got := s3.ApplyDefaultRelayURL(defaultRelay); got != customRelay {
		t.Fatalf("expected custom relay %q to be preserved, got %q", customRelay, got)
	}
}
