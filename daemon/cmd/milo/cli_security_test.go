package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestVerifyOrPinCLIKnownHostTOFUAndMismatchBlocking(t *testing.T) {
	dir := t.TempDir()
	wsAddr := "ws://192.0.2.15:8787"

	// First connection pins TOFU hostPubKey with 0600 permissions.
	if err := verifyOrPinCLIKnownHost(dir, wsAddr, "HOST_PUB_1", ""); err != nil {
		t.Fatalf("expected TOFU pin to succeed: %v", err)
	}
	st, err := os.Stat(filepath.Join(dir, "cli_known_hosts.json"))
	if err != nil {
		t.Fatalf("expected cli_known_hosts.json created: %v", err)
	}
	if st.Mode().Perm() != 0o600 {
		t.Fatalf("expected 0600 mode on cli_known_hosts.json, got %o", st.Mode().Perm())
	}

	// Same key reconnects cleanly.
	if err := verifyOrPinCLIKnownHost(dir, wsAddr, "HOST_PUB_1", ""); err != nil {
		t.Fatalf("expected matching pinned hostPubKey to pass: %v", err)
	}

	// Changed hostPubKey without explicit -host-pubkey override must fail closed before sending deviceToken!
	if err := verifyOrPinCLIKnownHost(dir, wsAddr, "HOST_PUB_MITM", ""); err == nil {
		t.Fatalf("expected MITM hostPubKey mismatch to fail closed")
	}

	// Explicit -host-pubkey mismatch must also fail closed.
	if err := verifyOrPinCLIKnownHost(dir, wsAddr, "HOST_PUB_MITM", "HOST_PUB_EXPECTED"); err == nil {
		t.Fatalf("expected explicit -host-pubkey mismatch to fail closed")
	}

	// Explicit matching -host-pubkey re-pins intentionally rotated host key.
	if err := verifyOrPinCLIKnownHost(dir, wsAddr, "HOST_PUB_ROTATED", "HOST_PUB_ROTATED"); err != nil {
		t.Fatalf("expected explicit matching -host-pubkey re-pin to succeed: %v", err)
	}
}
