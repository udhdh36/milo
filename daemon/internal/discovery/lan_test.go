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
