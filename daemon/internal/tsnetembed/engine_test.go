package tsnetembed

import (
	"net/netip"
	"strings"
	"testing"

	"go4.org/mem"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"
)

func TestSanitizeHostname(t *testing.T) {
	cases := []struct {
		raw  string
		want string
	}{
		{"Pixel 9 Pro", "milo-pixel-9-pro"},
		{"Shanzhi's MacBook Pro!", "milo-shanzhi-s-macbook-pro"},
		{"milo-custom-node", "milo-custom-node"},
		{"   ", "milo-device"},
		{strings.Repeat("a", 80), "milo-" + strings.Repeat("a", 58)},
	}
	for _, tc := range cases {
		got := SanitizeHostname(tc.raw)
		if got != tc.want {
			t.Fatalf("SanitizeHostname(%q) = %q, want %q", tc.raw, got, tc.want)
		}
		if len(got) > 63 {
			t.Fatalf("hostname %q exceeds 63 chars", got)
		}
	}
}

func TestBuildStatusFromIPNSortsPeersAndBuildsEndpoints(t *testing.T) {
	uid := tailcfg.UserID(7)
	st := &ipnstate.Status{
		BackendState: "Running",
		TailscaleIPs: []netip.Addr{
			netip.MustParseAddr("100.64.12.34"),
			netip.MustParseAddr("fd7a:115c:a1e0::1234"),
		},
		Self: &ipnstate.PeerStatus{
			UserID:  uid,
			DNSName: "milo-mac.tail99.ts.net.",
		},
		CurrentTailnet: &ipnstate.TailnetStatus{
			Name:           "shanzhi@github",
			MagicDNSSuffix: "tail99.ts.net.",
		},
		User: map[tailcfg.UserID]tailcfg.UserProfile{
			uid: {LoginName: "shanzhi@github"},
		},
	}
	var raw1, raw2 [32]byte
	raw1[0] = 1
	raw2[0] = 2
	k1 := key.NodePublicFromRaw32(mem.B(raw1[:]))
	k2 := key.NodePublicFromRaw32(mem.B(raw2[:]))
	st.Peer = map[key.NodePublic]*ipnstate.PeerStatus{
		k1: {
			ID:           "node_offline",
			HostName:     "alpha-pc",
			DNSName:      "alpha-pc.tail99.ts.net.",
			OS:           "windows",
			Online:       false,
			TailscaleIPs: []netip.Addr{netip.MustParseAddr("100.64.12.90")},
		},
		k2: {
			ID:           "node_online",
			HostName:     "zeta-mac",
			DNSName:      "zeta-mac.tail99.ts.net.",
			OS:           "macOS",
			Online:       true,
			Active:       true,
			TailscaleIPs: []netip.Addr{netip.MustParseAddr("100.64.12.10")},
		},
	}

	snap := buildStatusFromIPN(st, Config{
		Hostname:   "milo-mac",
		ListenPort: 8787,
	}, "https://login.tailscale.com/a/stale", "")

	if !snap.Running || !snap.Enabled {
		t.Fatalf("expected running snapshot, got %+v", snap)
	}
	if snap.SelfIP != "100.64.12.34" {
		t.Fatalf("SelfIP = %q, want 100.64.12.34", snap.SelfIP)
	}
	if snap.DNSName != "milo-mac.tail99.ts.net" {
		t.Fatalf("DNSName = %q", snap.DNSName)
	}
	if snap.AuthURL != "" {
		t.Fatalf("expected AuthURL cleared once Running, got %q", snap.AuthURL)
	}
	if len(snap.Endpoints) != 3 || snap.Endpoints[0] != "ws://100.64.12.34:8787/ws" || snap.Endpoints[2] != "ws://milo-mac.tail99.ts.net:8787/ws" {
		t.Fatalf("unexpected endpoints: %v", snap.Endpoints)
	}
	if len(snap.Peers) != 2 || snap.Peers[0].HostName != "zeta-mac" || !snap.Peers[0].Online {
		t.Fatalf("expected online peer sorted first, got %+v", snap.Peers)
	}
}
