package server

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/orchestrator"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
	"milo.nexusai/daemon/internal/ws"
)

func TestDeepAuditPreAuthE2EEWebSocketAndPairAuth(t *testing.T) {
	srv, ts := setupTestServer(t)
	wsAddr := strings.TrimPrefix(ts.URL, "http://")

	_, tok, approved := srv.Store.RegisterOrRequestDevice(
		"dev_audit_1", "Audit Phone", "android", "android", "", "", "LAN", "10.0.0.8",
	)
	if !approved || tok == "" {
		t.Fatalf("expected approved device token")
	}

	// 1. Calling business RPC in plaintext before e2ee.upgrade must fail closed (drop/close or error).
	connUnauth, err := ws.Dial(wsAddr, "/ws?e2ee=1", map[string]string{
		"X-Forwarded-For": "198.51.100.42",
	}, 3*time.Second)
	if err != nil {
		t.Fatalf("pre-auth /ws?e2ee=1 dial failed: %v", err)
	}
	_ = connUnauth.WriteText(mustMarshalJSON(t, map[string]any{
		"id":     "rpc_unauth",
		"type":   "rpc",
		"method": "device.list",
		"params": map[string]any{},
	}))
	if _, raw, rErr := connUnauth.ReadMessage(); rErr == nil {
		var preEnv proto.RpcEnvelope
		if json.Unmarshal(raw, &preEnv) == nil && preEnv.OK != nil && *preEnv.OK {
			t.Fatalf("expected plaintext RPC before e2ee.upgrade to be rejected, got %+v", preEnv)
		}
	}
	_ = connUnauth.Close()

	// 2. Upgrade to nk-v2 with fresh nonces without exposing Bearer token in HTTP headers.
	conn, err := ws.Dial(wsAddr, "/ws?e2ee=1", map[string]string{
		"X-Forwarded-For": "198.51.100.42",
	}, 3*time.Second)
	if err != nil {
		t.Fatalf("pre-auth /ws?e2ee=1 dial failed: %v", err)
	}
	defer conn.Close()
	cliPriv, cliPub, err := crypto.GenerateX25519KeyPair()
	if err != nil {
		t.Fatal(err)
	}
	cliNonce, err := crypto.GenerateRandomNonceB64(32)
	if err != nil {
		t.Fatal(err)
	}
	_ = conn.WriteText(mustMarshalJSON(t, map[string]any{
		"id":     "upg_1",
		"type":   "rpc",
		"method": "e2ee.upgrade",
		"params": map[string]any{
			"clientPubKey": cliPub,
			"protocol":     "nk-v2",
			"clientNonce":  cliNonce,
		},
	}))
	_, upgRaw, err := conn.ReadMessage()
	if err != nil {
		t.Fatalf("read e2ee.upgrade reply: %v", err)
	}
	var upgEnv proto.RpcEnvelope
	_ = json.Unmarshal(upgRaw, &upgEnv)
	var upgRes struct {
		HostPubKey  string `json:"hostPubKey"`
		ServerID    string `json:"serverId"`
		ServerNonce string `json:"serverNonce"`
	}
	_ = json.Unmarshal(upgEnv.Result, &upgRes)
	if upgRes.HostPubKey == "" || upgRes.ServerNonce == "" {
		t.Fatalf("missing nk-v2 upgrade fields: %+v", upgRes)
	}
	c2sKey, s2cKey, _, err := crypto.DeriveDirectionalSessionWithNonces(
		cliPriv, upgRes.HostPubKey, upgRes.ServerID, cliNonce, upgRes.ServerNonce,
	)
	if err != nil {
		t.Fatalf("derive client keys: %v", err)
	}
	var recvWin crypto.ReplayWindow

	sendEnc := func(seq uint64, payload any) proto.RpcEnvelope {
		t.Helper()
		plain := mustMarshalJSON(t, payload)
		ct, sErr := crypto.SealCounterFrameAppend(nil, c2sKey[:], crypto.DirClientToServer, seq, plain)
		if sErr != nil {
			t.Fatal(sErr)
		}
		wrapped := mustMarshalJSON(t, map[string]string{
			"e2ee2": base64.StdEncoding.EncodeToString(ct),
		})
		if wErr := conn.WriteText(wrapped); wErr != nil {
			t.Fatal(wErr)
		}
		for {
			_, rBytes, rErr := conn.ReadMessage()
			if rErr != nil {
				t.Fatalf("read encrypted reply: %v", rErr)
			}
			var box struct {
				E2EE2 string `json:"e2ee2"`
			}
			if json.Unmarshal(rBytes, &box) != nil || box.E2EE2 == "" {
				t.Fatalf("expected e2ee2 box frame, got %s", string(rBytes))
			}
			pkt, dErr := base64.StdEncoding.DecodeString(box.E2EE2)
			if dErr != nil {
				t.Fatalf("decode base64 frame: %v", dErr)
			}
			dec, oErr := crypto.OpenCounterFrame(s2cKey[:], crypto.DirServerToClient, &recvWin, pkt)
			if oErr != nil {
				t.Fatalf("decrypt reply: %v", oErr)
			}
			var env proto.RpcEnvelope
			if json.Unmarshal(dec, &env) == nil && env.Type == proto.EventRpcResult {
				return env
			}
		}
	}

	// 3. Authenticate inside E2EE via pair.auth, then call protected RPC.
	authEnv := sendEnc(1, map[string]any{
		"id":     "auth_1",
		"type":   "rpc",
		"method": "pair.auth",
		"params": map[string]any{"deviceToken": tok},
	})
	if authEnv.OK == nil || !*authEnv.OK {
		t.Fatalf("pair.auth inside nk-v2 failed: %+v", authEnv)
	}

	listEnv := sendEnc(2, map[string]any{
		"id":     "list_1",
		"type":   "rpc",
		"method": "device.list",
		"params": map[string]any{},
	})
	if listEnv.OK == nil || !*listEnv.OK {
		t.Fatalf("device.list after pair.auth failed: %+v", listEnv)
	}
}

func TestDeepAuditBotToolPermissionClampingAndSymlinkDiffIsolation(t *testing.T) {
	dataDir := t.TempDir()
	repoDir := t.TempDir()
	outsideFile := filepath.Join(t.TempDir(), "secret_outside.txt")
	_ = os.WriteFile(outsideFile, []byte("TOP_SECRET_OUTSIDE_REPO\n"), 0o600)

	runGit := func(args ...string) {
		t.Helper()
		cmd := exec.Command("git", args...)
		cmd.Dir = repoDir
		if out, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("git %v: %v\n%s", args, err, string(out))
		}
	}
	runGit("init")
	runGit("config", "user.email", "test@milo.local")
	runGit("config", "user.name", "Milo Test")
	_ = os.WriteFile(filepath.Join(repoDir, "main.go"), []byte("package main\n"), 0o644)
	runGit("add", "-A")
	runGit("commit", "-m", "init")

	// Untracked symlink pointing outside repo must NOT leak outsideFile contents into syntheticUntrackedDiff.
	_ = os.Symlink(outsideFile, filepath.Join(repoDir, "leak_link.txt"))
	diffs, _, _ := gitops.ComputeDualDiffs(context.Background(), repoDir, "")
	for _, df := range diffs {
		if strings.Contains(df.Hunk, "TOP_SECRET_OUTSIDE_REPO") {
			t.Fatalf("untracked symlink leaked external file content into diff hunk: %+v", df)
		}
	}

	st, err := store.New(dataDir, 0, "")
	if err != nil {
		t.Fatal(err)
	}
	eng := orchestrator.New(st)
	t.Cleanup(func() { eng.Stop() })

	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Plugins = []proto.PluginItem{
			{ID: "pl_memory", IsEnabled: true},
			{ID: "pl_code_exec", IsEnabled: true},
			{ID: "pl_bot_schedule", IsEnabled: true},
			{ID: "pl_mcp", IsEnabled: true},
		}
		d.Bots = []proto.BotContact{{
			ID:            "bot_ro",
			Name:          "只读审计员",
			Handle:        "@audit",
			Permission:    "READ_ONLY",
			WorkspacePath: repoDir,
		}}
		d.BotConversations = []proto.BotConversation{{
			ID:       "conv_ro",
			BotID:    "bot_ro",
			Kind:     "DIRECT",
			RunState: "SCHEDULED_WATCH",
		}}
		return proto.DeltaPatch{}
	})

	// Attempting to pass perm="FULL_ACCESS" to ResolveBotToolContextWithMeta must clamp to READ_ONLY!
	tctx, err := eng.ResolveBotToolContextWithMeta("bot_ro", "conv_ro", repoDir, "FULL_ACCESS", "", 0)
	if err != nil {
		t.Fatal(err)
	}
	if tctx.Permission != "READ_ONLY" {
		t.Fatalf("expected READ_ONLY permission ceiling, got %q", tctx.Permission)
	}
	if _, step, handled := eng.ExecuteBotTool(context.Background(), tctx, "skill_save", `{"name":"x","steps_markdown":"y"}`); !handled || !step.IsWarning {
		t.Fatalf("expected skill_save blocked in READ_ONLY mode")
	}
	if _, step, handled := eng.ExecuteBotTool(context.Background(), tctx, "sandbox_eval", `{"language":"sh","code":"echo hi"}`); !handled || !step.IsWarning {
		t.Fatalf("expected sandbox_eval blocked in READ_ONLY mode")
	}

	standaloneDir := filepath.Join(dataDir, "standalone_workspaces", "sess_standalone_check")
	_ = os.MkdirAll(standaloneDir, 0o700)
	_ = os.WriteFile(filepath.Join(standaloneDir, "scratch.txt"), []byte("tmp"), 0o600)
	eng.CleanupStandaloneWorkspace("sess_standalone_check")
	if _, statErr := os.Stat(standaloneDir); !os.IsNotExist(statErr) {
		t.Fatalf("expected CleanupStandaloneWorkspace to remove %s", standaloneDir)
	}
	st.FlushNow()
}

func mustMarshalJSON(t *testing.T, v any) []byte {
	t.Helper()
	b, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func TestCrossStackAuditProtocolFixes(t *testing.T) {
	srv, ts := setupTestServer(t)

	// 1. /v1/health must expose osKind so mobile probes display accurate macOS/Linux/Windows OS icons
	resp, err := http.Get(ts.URL + "/v1/health")
	if err != nil {
		t.Fatalf("GET /v1/health: %v", err)
	}
	defer resp.Body.Close()
	var healthBody map[string]any
	if err := json.NewDecoder(resp.Body).Decode(&healthBody); err != nil {
		t.Fatalf("decode /v1/health: %v", err)
	}
	osKind, _ := healthBody["osKind"].(string)
	if strings.TrimSpace(osKind) == "" {
		t.Fatalf("expected non-empty osKind in /v1/health, got %+v", healthBody)
	}

	// 2. Enable approval policy so pair.exchange returns pendingApproval; test encrypted pair.status -> pair.auth -> device.setApprovalPolicy
	srv.Store.SetRequireDeviceApproval(true)

	// 3. pair.status over pre-auth Noise_NK-v2 E2EE WS polls pending -> approved + deviceToken without plaintext HTTP
	wsAddr := strings.TrimPrefix(ts.URL, "http://")
	conn, err := ws.Dial(wsAddr, "/ws?e2ee=1", map[string]string{
		"X-Forwarded-For": "198.51.100.77",
	}, 3*time.Second)
	if err != nil {
		t.Fatalf("pre-auth /ws?e2ee=1 dial: %v", err)
	}
	defer conn.Close()

	cliPriv, cliPub, err := crypto.GenerateX25519KeyPair()
	if err != nil {
		t.Fatal(err)
	}
	cliNonce, err := crypto.GenerateRandomNonceB64(32)
	if err != nil {
		t.Fatal(err)
	}
	_ = conn.WriteText(mustMarshalJSON(t, map[string]any{
		"id":     "upg_ps",
		"type":   "rpc",
		"method": "e2ee.upgrade",
		"params": map[string]any{
			"clientPubKey": cliPub,
			"protocol":     "nk-v2",
			"clientNonce":  cliNonce,
		},
	}))
	_, upgRaw, err := conn.ReadMessage()
	if err != nil {
		t.Fatalf("read e2ee.upgrade: %v", err)
	}
	var upgEnv proto.RpcEnvelope
	_ = json.Unmarshal(upgRaw, &upgEnv)
	var upgRes struct {
		HostPubKey  string `json:"hostPubKey"`
		ServerID    string `json:"serverId"`
		ServerNonce string `json:"serverNonce"`
	}
	_ = json.Unmarshal(upgEnv.Result, &upgRes)
	c2sKey, s2cKey, _, err := crypto.DeriveDirectionalSessionWithNonces(
		cliPriv, upgRes.HostPubKey, upgRes.ServerID, cliNonce, upgRes.ServerNonce,
	)
	if err != nil {
		t.Fatalf("derive keys: %v", err)
	}
	var recvWin crypto.ReplayWindow
	sendEnc := func(seq uint64, payload any) proto.RpcEnvelope {
		t.Helper()
		ct, sErr := crypto.SealCounterFrameAppend(nil, c2sKey[:], crypto.DirClientToServer, seq, mustMarshalJSON(t, payload))
		if sErr != nil {
			t.Fatal(sErr)
		}
		if wErr := conn.WriteText(mustMarshalJSON(t, map[string]string{"e2ee2": base64.StdEncoding.EncodeToString(ct)})); wErr != nil {
			t.Fatal(wErr)
		}
		for {
			_, rBytes, rErr := conn.ReadMessage()
			if rErr != nil {
				t.Fatalf("read encrypted reply: %v", rErr)
			}
			var wire struct {
				E2EE2 string `json:"e2ee2"`
			}
			if json.Unmarshal(rBytes, &wire) != nil || wire.E2EE2 == "" {
				continue
			}
			ctIn, dErr := base64.StdEncoding.DecodeString(wire.E2EE2)
			if dErr != nil {
				t.Fatal(dErr)
			}
			plain, oErr := crypto.OpenCounterFrame(s2cKey[:], crypto.DirServerToClient, &recvWin, ctIn)
			if oErr != nil {
				t.Fatalf("decrypt reply: %v", oErr)
			}
			var env proto.RpcEnvelope
			if json.Unmarshal(plain, &env) != nil {
				continue
			}
			if env.Type == proto.EventRpcResult {
				return env
			}
		}
	}

	// pair.exchange without offerToken while requireDeviceApproval=true -> pendingApproval
	exEnv := sendEnc(1, map[string]any{
		"id":     "ex_1",
		"type":   "rpc",
		"method": "pair.exchange",
		"params": map[string]any{
			"deviceId":        "dev_enc_poll_1",
			"deviceName":      "Encrypted Poll iPhone",
			"platform":        "ios",
			"clientPublicKey": cliPub,
			"transport":       "LAN",
		},
	})
	if exEnv.OK == nil || !*exEnv.OK {
		t.Fatalf("expected pair.exchange ok, got %+v", exEnv)
	}
	var exRes struct {
		PendingApproval bool   `json:"pendingApproval"`
		DeviceID        string `json:"deviceId"`
		ApprovalCode    string `json:"approvalCode"`
	}
	_ = json.Unmarshal(exEnv.Result, &exRes)
	if !exRes.PendingApproval || exRes.ApprovalCode == "" {
		t.Fatalf("expected pendingApproval with approvalCode, got %+v (raw=%s)", exRes, string(exEnv.Result))
	}

	// Poll pair.status over encrypted WS -> pending
	st1 := sendEnc(2, map[string]any{
		"id":     "ps_1",
		"type":   "rpc",
		"method": "pair.status",
		"params": map[string]any{
			"deviceId":     "dev_enc_poll_1",
			"approvalCode": exRes.ApprovalCode,
		},
	})
	if st1.OK == nil || !*st1.OK {
		t.Fatalf("expected encrypted pair.status ok, got %+v", st1)
	}
	var st1Res struct {
		Status string `json:"status"`
	}
	_ = json.Unmarshal(st1.Result, &st1Res)
	if !strings.EqualFold(st1Res.Status, "PENDING") {
		t.Fatalf("expected PENDING status, got %q", st1Res.Status)
	}

	// Approve on host -> encrypted pair.status returns approved + deviceToken
	if _, _, ok := srv.Store.ApprovePairedDevice("dev_enc_poll_1"); !ok {
		t.Fatalf("expected ApprovePairedDevice to succeed")
	}
	st2 := sendEnc(3, map[string]any{
		"id":     "ps_2",
		"type":   "rpc",
		"method": "pair.status",
		"params": map[string]any{
			"deviceId":     "dev_enc_poll_1",
			"approvalCode": exRes.ApprovalCode,
		},
	})
	if st2.OK == nil || !*st2.OK {
		t.Fatalf("expected approved encrypted pair.status ok, got %+v", st2)
	}
	var st2Res struct {
		Status      string `json:"status"`
		DeviceToken string `json:"deviceToken"`
	}
	_ = json.Unmarshal(st2.Result, &st2Res)
	if !strings.EqualFold(st2Res.Status, "APPROVED") || st2Res.DeviceToken == "" {
		t.Fatalf("expected APPROVED with deviceToken over E2EE WS, got %+v (raw=%s, env=%+v)", st2Res, string(st2.Result), st2)
	}

	// 4. Authenticate with the newly issued deviceToken inside nk-v2 and verify device.setApprovalPolicy
	//    accepts both canonical `require` and backwards-compatible `requireDeviceApproval`
	authEnv := sendEnc(4, map[string]any{
		"id":     "auth_enc",
		"type":   "rpc",
		"method": "pair.auth",
		"params": map[string]any{"deviceToken": st2Res.DeviceToken},
	})
	if authEnv.OK == nil || !*authEnv.OK {
		t.Fatalf("expected pair.auth ok, got %+v", authEnv)
	}
	polOff := sendEnc(5, map[string]any{
		"id":     "pol_off",
		"type":   "rpc",
		"method": "device.setApprovalPolicy",
		"params": map[string]any{"require": false},
	})
	if polOff.OK == nil || !*polOff.OK || srv.Store.RequireDeviceApproval() {
		t.Fatalf("expected require=false to disable approval policy, env=%+v, policy=%v", polOff, srv.Store.RequireDeviceApproval())
	}
	polLegacyOn := sendEnc(6, map[string]any{
		"id":     "pol_legacy_on",
		"type":   "rpc",
		"method": "device.setApprovalPolicy",
		"params": map[string]any{"requireDeviceApproval": true},
	})
	if polLegacyOn.OK == nil || !*polLegacyOn.OK || !srv.Store.RequireDeviceApproval() {
		t.Fatalf("expected legacy requireDeviceApproval=true to enable approval policy, env=%+v, policy=%v", polLegacyOn, srv.Store.RequireDeviceApproval())
	}
	polCanonOff := sendEnc(7, map[string]any{
		"id":     "pol_canon_off",
		"type":   "rpc",
		"method": "device.setApprovalPolicy",
		"params": map[string]any{"require": false},
	})
	if polCanonOff.OK == nil || !*polCanonOff.OK || srv.Store.RequireDeviceApproval() {
		t.Fatalf("expected require=false to disable approval policy, env=%+v, policy=%v", polCanonOff, srv.Store.RequireDeviceApproval())
	}
	polCanonOn := sendEnc(8, map[string]any{
		"id":     "pol_canon_on",
		"type":   "rpc",
		"method": "device.setApprovalPolicy",
		"params": map[string]any{"require": true},
	})
	if polCanonOn.OK == nil || !*polCanonOn.OK || !srv.Store.RequireDeviceApproval() {
		t.Fatalf("expected require=true to enable approval policy, env=%+v, policy=%v", polCanonOn, srv.Store.RequireDeviceApproval())
	}

	// 5. Verify session.mergeSubagent prefers subagentId over sessionId when both are provided
	mergeEnv := sendEnc(9, map[string]any{
		"id":     "merge_pref",
		"type":   "rpc",
		"method": "session.mergeSubagent",
		"params": map[string]any{
			"sessionId":  "parent_sess_should_not_win",
			"subagentId": "sub_target_expected",
		},
	})
	if mergeEnv.OK != nil && *mergeEnv.OK {
		t.Fatalf("expected non-existent subagent merge to fail cleanly, got %+v", mergeEnv)
	}
	if strings.Contains(mergeEnv.Error, "parent_sess_should_not_win") {
		t.Fatalf("expected session.mergeSubagent to prefer subagentId over sessionId, got error=%q", mergeEnv.Error)
	}
}

func TestClassifyWSRequestTransportAndTouchDeviceTailscalePreservation(t *testing.T) {
	mkReq := func(remoteAddr string, localIP string, headers map[string]string) *http.Request {
		r, err := http.NewRequest(http.MethodGet, "http://example.local/ws", nil)
		if err != nil {
			t.Fatalf("NewRequest: %v", err)
		}
		r.RemoteAddr = remoteAddr
		for k, v := range headers {
			r.Header.Set(k, v)
		}
		if localIP != "" {
			r = r.WithContext(context.WithValue(r.Context(), http.LocalAddrContextKey, &net.TCPAddr{
				IP:   net.ParseIP(localIP),
				Port: 8787,
			}))
		}
		return r
	}

	if got := classifyWSRequestTransport(mkReq("100.103.184.60:12160", "", nil)); got != "TAILSCALE" {
		t.Fatalf("expected Tailscale IPv4 CGNAT peer classified as TAILSCALE, got %q", got)
	}
	if got := classifyWSRequestTransport(mkReq("[fd7a:115c:a1e0::1234]:54321", "", nil)); got != "TAILSCALE" {
		t.Fatalf("expected Tailscale IPv6 ULA peer classified as TAILSCALE, got %q", got)
	}
	if got := classifyWSRequestTransport(mkReq("192.168.50.25:51000", "100.124.216.68", nil)); got != "TAILSCALE" {
		t.Fatalf("expected subnet-routed peer hitting local Tailscale interface classified as TAILSCALE, got %q", got)
	}
	if got := classifyWSRequestTransport(mkReq("192.168.50.25:51000", "192.168.50.141", nil)); got != "LAN" {
		t.Fatalf("expected physical LAN peer classified as LAN, got %q", got)
	}
	if got := classifyWSRequestTransport(mkReq("127.0.0.1:55014", "127.0.0.1", nil)); got != "LOCAL" {
		t.Fatalf("expected loopback peer without proxy headers classified as LOCAL, got %q", got)
	}
	if got := classifyWSRequestTransport(mkReq("127.0.0.1:55014", "127.0.0.1", map[string]string{"Cf-Connecting-Ip": "203.0.113.9"})); got != "TUNNEL" {
		t.Fatalf("expected Cloudflare tunnel loopback request classified as TUNNEL, got %q", got)
	}

	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	_, _, ok := st.RegisterOrRequestDevice("dev_ssh_1", "iPhone SSH", "ios", "IOS", "", "", "SSH", "127.0.0.1:52100")
	if !ok {
		t.Fatalf("expected dev_ssh_1 registered")
	}
	// SSH port-forward reconnects hit 127.0.0.1 ("LOCAL"); TouchDevice must preserve "SSH".
	st.TouchDevice("dev_ssh_1", "LOCAL", "127.0.0.1:52199")
	_, _, ok = st.RegisterOrRequestDevice("dev_ts_1", "iPhone 15 Pro Max", "ios", "IOS", "", "", "DIRECT", "100.103.184.60:12160")
	if !ok {
		t.Fatalf("expected dev_ts_1 registered")
	}
	st.TouchDevice("dev_ts_1", "TAILSCALE", "100.103.184.60:12160")

	snap := st.Snapshot()
	byID := map[string]proto.PairedDevice{}
	for _, d := range snap.HostInfo.PairedDevices {
		byID[d.DeviceID] = d
	}
	if byID["dev_ssh_1"].Transport != "SSH" {
		t.Fatalf("expected SSH transport preserved across loopback reconnect, got %q", byID["dev_ssh_1"].Transport)
	}
	if byID["dev_ts_1"].Transport != "TAILSCALE" {
		t.Fatalf("expected legacy DIRECT upgraded to TAILSCALE, got %q", byID["dev_ts_1"].Transport)
	}
}
