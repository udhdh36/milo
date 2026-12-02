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
