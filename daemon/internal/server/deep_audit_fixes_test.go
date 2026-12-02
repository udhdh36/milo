package server

import (
	"context"
	"encoding/base64"
	"encoding/json"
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
