package server

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestBotDeleteRPCCascadesServerSideAndIsIdempotent(t *testing.T) {
	srv, _ := setupTestServer(t)

	srv.Store.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{
			{ID: "bot_chief", Name: "幕僚长", RoleKind: "DISPATCHER", AuthorizedPeerIDs: []string{"bot_x", "bot_y"}},
			{ID: "bot_x", Name: "X探长", Handle: "@x"},
			{ID: "bot_y", Name: "Y专家", Handle: "@y"},
		}
		d.BotConversations = []proto.BotConversation{
			{ID: "bconv_x", BotID: "bot_x", Kind: "DIRECT", RunState: "IDLE"},
			{ID: "bconv_grp", BotID: "bot_x", Kind: "GROUP", MemberBotIDs: []string{"bot_x", "bot_y"}, RunState: "IDLE"},
		}
		return proto.DeltaPatch{}
	})

	botDiskDir := filepath.Join(srv.Store.DataDir(), "bots", "bot_x")
	_ = os.MkdirAll(botDiskDir, 0o700)
	_ = os.WriteFile(filepath.Join(botDiskDir, "SOUL.md"), []byte("soul"), 0o600)

	params, _ := json.Marshal(map[string]any{"botId": "bot_x"})
	res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "bd_1", Method: "bot.delete", Params: params})
	if res.Error != "" {
		t.Fatalf("bot.delete failed: %s", res.Error)
	}

	snap := srv.Store.Snapshot()
	for _, b := range snap.Bots {
		if b.ID == "bot_x" {
			t.Fatalf("bot_x still present after bot.delete")
		}
		if b.ID == "bot_chief" {
			for _, pid := range b.AuthorizedPeerIDs {
				if pid == "bot_x" {
					t.Fatalf("bot_x still in chief AuthorizedPeerIDs")
				}
			}
		}
	}
	if len(snap.BotConversations) != 1 || snap.BotConversations[0].ID != "bconv_grp" {
		t.Fatalf("expected direct conv bconv_x cascaded away, got %+v", snap.BotConversations)
	}
	if snap.BotConversations[0].BotID != "bot_y" {
		t.Fatalf("expected group lead transferred to bot_y, got %q", snap.BotConversations[0].BotID)
	}
	if _, err := os.Stat(botDiskDir); !os.IsNotExist(err) {
		t.Fatalf("expected bot_x disk directory removed")
	}

	// Follow-up client botConv.delete must remain idempotent.
	delConvParams, _ := json.Marshal(map[string]any{"conversationId": "bconv_x"})
	res2 := srv.executeSyncRPC(proto.RpcEnvelope{ID: "bcd_1", Method: "botConv.delete", Params: delConvParams})
	if res2.Error != "" {
		t.Fatalf("idempotent botConv.delete failed: %s", res2.Error)
	}
}

func TestOrchestratorBotToolsHTTPAllowedToolsWhitelist(t *testing.T) {
	srv, _ := setupTestServer(t)

	srv.Store.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Plugins = []proto.PluginItem{
			{ID: "pl_memory", IsEnabled: true},
			{ID: "pl_mcp_gh", IsEnabled: true},
		}
		d.Bots = []proto.BotContact{
			{ID: "bot_scout", Name: "侦察", Permission: "FULL_ACCESS"},
		}
		d.BotConversations = []proto.BotConversation{
			{ID: "bconv_scout", BotID: "bot_scout", Kind: "DIRECT"},
		}
		return proto.DeltaPatch{}
	})

	tok := srv.Store.LocalAuthToken()

	// 1. GET /v1/orchestrator/bot/tools?allowedTools=memory_search,list_models returns ONLY whitelisted tools.
	req := httptest.NewRequest(http.MethodGet, "http://127.0.0.1:8787/v1/orchestrator/bot/tools?botId=bot_scout&convId=bconv_scout&allowedTools=memory_search,list_models", nil)
	req.RemoteAddr = "127.0.0.1:51234"
	req.Header.Set("Authorization", "Bearer "+tok)
	rec := httptest.NewRecorder()
	srv.handleOrchestratorBotTools(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("GET bot/tools status=%d body=%s", rec.Code, rec.Body.String())
	}
	var listResp struct {
		OK    bool `json:"ok"`
		Tools []struct {
			Name string `json:"name"`
		} `json:"tools"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &listResp); err != nil || !listResp.OK {
		t.Fatalf("decode bot/tools: err=%v body=%s", err, rec.Body.String())
	}
	if len(listResp.Tools) != 2 {
		t.Fatalf("expected exactly 2 whitelisted tools, got %+v", listResp.Tools)
	}

	// 2. POST /v1/orchestrator/bot/tools/call rejects a non-whitelisted tool when allowedTools is supplied.
	callBody, _ := json.Marshal(map[string]any{
		"botId":        "bot_scout",
		"convId":       "bconv_scout",
		"allowedTools": []string{"memory_search"},
		"name":         "git_status",
		"arguments":    map[string]any{},
	})
	req2 := httptest.NewRequest(http.MethodPost, "http://127.0.0.1:8787/v1/orchestrator/bot/tools/call", bytes.NewReader(callBody))
	req2.RemoteAddr = "127.0.0.1:51234"
	req2.Header.Set("Authorization", "Bearer "+tok)
	rec2 := httptest.NewRecorder()
	srv.handleOrchestratorBotToolCall(rec2, req2)
	if rec2.Code != http.StatusOK {
		t.Fatalf("POST bot/tools/call status=%d body=%s", rec2.Code, rec2.Body.String())
	}
	var callResp struct {
		OK        bool   `json:"ok"`
		IsWarning bool   `json:"isWarning"`
		Output    string `json:"output"`
	}
	if err := json.Unmarshal(rec2.Body.Bytes(), &callResp); err != nil {
		t.Fatalf("decode bot/tools/call: %v", err)
	}
	if callResp.OK || !callResp.IsWarning || !strings.Contains(callResp.Output, "未开放工具") {
		t.Fatalf("expected non-whitelisted tool git_status to be blocked, got %+v", callResp)
	}
}
