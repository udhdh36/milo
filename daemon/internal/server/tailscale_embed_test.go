package server

import (
	"encoding/json"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

func TestEmbeddedTailscaleEndpointsAndRPCContract(t *testing.T) {
	srv, _ := setupTestServer(t)

	// Even when the OS listener is loopback-only, embedded tsnet listens directly inside userspace,
	// so embedded Tailscale endpoints must still be published in HostInfo and QR PairingOffer!
	srv.Store.SetListenAddr("127.0.0.1:8787")
	srv.Store.SetEmbeddedTailscaleEndpoints([]string{
		"ws://100.64.55.66:8787/ws",
		"ws://milo-host.tail55.ts.net:8787/ws",
	})

	hi := srv.Store.HostInfo()
	if len(hi.TailscaleEndpoints) < 2 || hi.TailscaleEndpoints[0] != "ws://100.64.55.66:8787/ws" {
		t.Fatalf("expected embedded Tailscale endpoints in HostInfo even on loopback listenAddr, got %v", hi.TailscaleEndpoints)
	}

	offer, uri := srv.Store.BuildPairingOffer(10 * time.Minute)
	if len(offer.TailscaleEndpoints) == 0 || offer.TailscaleEndpoints[0] != "ws://100.64.55.66:8787/ws" || uri == "" {
		t.Fatalf("expected embedded Tailscale endpoint in PairingOffer, got %+v", offer)
	}

	// Verify tailscale.status RPC contract
	stEnv := srv.executeSyncRPCForCaller("", nil, proto.RpcEnvelope{
		ID:     "ts_st_1",
		Method: "tailscale.status",
	})
	if stEnv.OK == nil || !*stEnv.OK {
		t.Fatalf("tailscale.status failed: %+v", stEnv)
	}
	var stDoc struct {
		Embedded struct {
			Enabled      bool   `json:"enabled"`
			Running      bool   `json:"running"`
			BackendState string `json:"backendState"`
		} `json:"embedded"`
	}
	if err := json.Unmarshal(stEnv.Result, &stDoc); err != nil {
		t.Fatalf("unmarshal tailscale.status: %v", err)
	}
	if stDoc.Embedded.Running || stDoc.Embedded.BackendState != "Stopped" {
		t.Fatalf("expected initial Stopped state, got %+v", stDoc.Embedded)
	}

	// Verify tunnel.status also exposes embeddedTailscale
	tunEnv := srv.executeSyncRPCForCaller("", nil, proto.RpcEnvelope{
		ID:     "tun_st_1",
		Method: "tunnel.status",
	})
	if tunEnv.OK == nil || !*tunEnv.OK {
		t.Fatalf("tunnel.status failed: %+v", tunEnv)
	}
	var tunMap map[string]json.RawMessage
	if err := json.Unmarshal(tunEnv.Result, &tunMap); err != nil {
		t.Fatalf("unmarshal tunnel.status: %v", err)
	}
	if _, ok := tunMap["embeddedTailscale"]; !ok {
		t.Fatalf("expected embeddedTailscale field in tunnel.status, got keys: %v", tunMap)
	}

	// Persist config and verify tailscale.stop / tailscale.logout clear enabled flag & endpoints
	srv.Store.SetEmbeddedTailscaleConfig(true, "https://hs.example.com", "milo-mac")
	stopEnv := srv.executeSyncRPCForCaller("", nil, proto.RpcEnvelope{
		ID:     "ts_stop_1",
		Method: "tailscale.stop",
	})
	if stopEnv.OK == nil || !*stopEnv.OK {
		t.Fatalf("tailscale.stop failed: %+v", stopEnv)
	}
	enabled, ctrlURL, host := srv.Store.EmbeddedTailscaleConfig()
	if enabled || ctrlURL != "https://hs.example.com" || host != "milo-mac" {
		t.Fatalf("expected enabled=false while preserving saved controlUrl/hostname, got enabled=%v ctrl=%q host=%q", enabled, ctrlURL, host)
	}

	logoutEnv := srv.executeSyncRPCForCaller("", nil, proto.RpcEnvelope{
		ID:     "ts_logout_1",
		Method: "tailscale.logout",
	})
	if logoutEnv.OK == nil || !*logoutEnv.OK {
		t.Fatalf("tailscale.logout failed: %+v", logoutEnv)
	}
}
