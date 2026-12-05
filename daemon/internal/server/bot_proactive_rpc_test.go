package server

import (
	"encoding/json"
	"testing"

	"milo.nexusai/daemon/internal/orchestrator"
	"milo.nexusai/daemon/internal/proto"
)

func TestBotProactiveRPCAndProfileSync(t *testing.T) {
	srv, _ := setupTestServer(t)

	// 1. Default seeded bot_chief should expose SMART proactive mode & default daily limit 2.
	getRaw, _ := json.Marshal(map[string]any{"botId": "bot_chief"})
	resGet := srv.executeSyncRPC(proto.RpcEnvelope{ID: "pr_get_1", Method: "bot.proactive.get", Params: getRaw})
	if resGet.OK == nil || !*resGet.OK {
		t.Fatalf("bot.proactive.get failed: %s", resGet.Error)
	}
	var view orchestrator.ProactiveConfigView
	if err := json.Unmarshal(resGet.Result, &view); err != nil {
		t.Fatalf("unmarshal view: %v", err)
	}
	if view.Config.Mode != "SMART" || view.Config.DailyLimit != 2 {
		t.Fatalf("expected seeded bot_chief SMART limit=2, got %+v", view.Config)
	}

	// 2. bot.proactive.update changes dailyLimit, scoutModel & focus and mirrors onto BotContact.
	updRaw, _ := json.Marshal(map[string]any{
		"botId":         "bot_chief",
		"mode":          "IMPORTANT_ONLY",
		"dailyLimit":    8,
		"scoutProvider": "Gemini",
		"scoutModel":    "Gemini 3.1 Flash",
		"quietHours":    "23:00-08:00",
		"focus":         "关注代码进展与开源动态",
	})
	resUpd := srv.executeSyncRPC(proto.RpcEnvelope{ID: "pr_upd_1", Method: "bot.proactive.update", Params: updRaw})
	if resUpd.OK == nil || !*resUpd.OK {
		t.Fatalf("bot.proactive.update failed: %s", resUpd.Error)
	}
	var chief proto.BotContact
	for _, b := range srv.Store.Snapshot().Bots {
		if b.ID == "bot_chief" {
			chief = b
			break
		}
	}
	if chief.ProactiveMode != "IMPORTANT_ONLY" || chief.ProactiveDailyLimit != 8 || chief.ProactiveScoutModel != "Gemini 3.1 Flash" || chief.ProactiveQuietHours != "23:00-08:00" || chief.ProactiveFocus != "关注代码进展与开源动态" {
		t.Fatalf("expected mirrored BotContact proactive fields, got %+v", chief)
	}

	// 3. Profile card bot.upsert updates PROACTIVE.md in reverse direction while preserving server-owned telemetry.
	chief.ProactiveMode = "SMART"
	chief.ProactiveDailyLimit = 4
	chief.ProactiveScoutProvider = "Claude"
	chief.ProactiveScoutModel = "Claude Haiku 4.5"
	chief.ProactiveFocus = "跟进 PR 风险"
	chief.ProactiveTodaySent = 99 // must be ignored by server
	upBotRaw, _ := json.Marshal(chief)
	resBot := srv.executeSyncRPC(proto.RpcEnvelope{ID: "pr_bot_1", Method: "bot.upsert", Params: upBotRaw})
	if resBot.OK == nil || !*resBot.OK {
		t.Fatalf("bot.upsert failed: %s", resBot.Error)
	}
	resGet2 := srv.executeSyncRPC(proto.RpcEnvelope{ID: "pr_get_2", Method: "bot.proactive.get", Params: getRaw})
	if resGet2.OK == nil || !*resGet2.OK {
		t.Fatalf("bot.proactive.get 2 failed: %s", resGet2.Error)
	}
	var view2 orchestrator.ProactiveConfigView
	if err := json.Unmarshal(resGet2.Result, &view2); err != nil {
		t.Fatalf("unmarshal view2: %v", err)
	}
	if view2.Config.Mode != "SMART" || view2.Config.DailyLimit != 4 || view2.Config.ScoutModel != "Claude Haiku 4.5" || view2.Config.Focus != "跟进 PR 风险" {
		t.Fatalf("expected PROACTIVE.md synced from bot.upsert, got %+v", view2.Config)
	}
	for _, b := range srv.Store.Snapshot().Bots {
		if b.ID == "bot_chief" && b.ProactiveTodaySent == 99 {
			t.Fatalf("bot.upsert must not allow client to overwrite server-owned proactiveTodaySent")
		}
	}

	// 4. bot.proactive.trigger accepts and starts async run cleanly without racing TempDir teardown.
	for i := 0; i < 4; i++ {
		trigRaw, _ := json.Marshal(map[string]any{"botId": "bot_chief", "force": true})
		resTrig := srv.executeSyncRPC(proto.RpcEnvelope{ID: "pr_trig_1", Method: "bot.proactive.trigger", Params: trigRaw})
		if resTrig.OK == nil || !*resTrig.OK {
			t.Fatalf("bot.proactive.trigger failed: %s", resTrig.Error)
		}
	}
}
