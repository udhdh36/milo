package discovery

import (
	"context"
	"net"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

func TestStartAdvertiserAndProbeLAN(t *testing.T) {
	// Pick a free UDP port for isolated loopback discovery testing.
	pc, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 0})
	if err != nil {
		t.Fatal(err)
	}
	port := pc.LocalAddr().(*net.UDPAddr).Port
	_ = pc.Close()

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	adv := StartAdvertiser(ctx, proto.HostInfo{
		ServerID: "srv_disc_test",
		Name:     "TestMac",
		OSKind:   "MACOS",
		Port:     port,
		Version:  "2.34.0",
	})
	defer adv.Stop()

	res := ProbeLAN(port, 400*time.Millisecond)
	if len(res) == 0 {
		t.Fatalf("expected UDP ProbeLAN discovery on port %d", port)
	}
	if res[0].ServerID != "srv_disc_test" || res[0].Kind != "MILO_ANNOUNCE_V1" || len(res[0].Addrs) == 0 {
		t.Fatalf("unexpected ProbeResponse: %+v", res[0])
	}
}

func TestVirtualBridgeInterfaceFiltering(t *testing.T) {
	for _, virt := range []string{"docker0", "br-a1b2c3d4", "virbr0", "veth1234", "cni0", "podman0", "lxdbr0", "vboxnet0"} {
		if !isVirtualBridgeInterfaceName(virt) {
			t.Fatalf("expected %q to be classified as virtual bridge", virt)
		}
	}
	for _, phys := range []string{"eth0", "enp3s0", "wlan0", "wlp2s0", "en0", "tailscale0"} {
		if isVirtualBridgeInterfaceName(phys) {
			t.Fatalf("expected %q NOT to be classified as virtual bridge", phys)
		}
	}
}

func TestFormatTailscaleInfoIncludesIPv4MagicDNSAndIPv6(t *testing.T) {
	info := formatTailscaleInfo(tailscaleRawState{
		installed: true,
		running:   true,
		selfIP:    "100.88.12.34",
		dnsName:   "macbook-pro.tail99.ts.net",
		ips:       []string{"100.88.12.34"},
		ipv6s:     []string{"fd7a:115c:a1e0::1234"},
	}, 8787)
	if !info.Running || len(info.Endpoints) != 3 {
		t.Fatalf("expected 3 Tailscale endpoints (IPv4, MagicDNS, IPv6), got %+v", info)
	}
	want := []string{
		"ws://100.88.12.34:8787/ws",
		"ws://macbook-pro.tail99.ts.net:8787/ws",
		"ws://[fd7a:115c:a1e0::1234]:8787/ws",
	}
	for i, w := range want {
		if info.Endpoints[i] != w {
			t.Fatalf("endpoint[%d] = %q, want %q", i, info.Endpoints[i], w)
		}
	}
	if tailscaleULAIPv6 == nil || !tailscaleULAIPv6.Contains(net.ParseIP("fd7a:115c:a1e0::abcd")) {
		t.Fatalf("expected tailscaleULAIPv6 to match fd7a:115c:a1e0::abcd")
	}
	if tailscaleULAIPv6.Contains(net.ParseIP("fd00::1")) {
		t.Fatalf("expected tailscaleULAIPv6 NOT to match non-Tailscale ULA fd00::1")
	}
}
