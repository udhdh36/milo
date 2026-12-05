package orchestrator

import (
	"context"
	"testing"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestResolveBotConvEngineRespectsOverridesAndInfersProvider(t *testing.T) {
	catalog := []proto.ModelOption{
		{Provider: "Antigravity", Slug: "gemini-4-hydrogen", Name: "Gemini 4 Hydrogen"},
		{Provider: "Antigravity", Slug: "claude-opus-5-5", Name: "Claude Opus 5.5", Tag: "周额度 0%"},
		{Provider: "ChatGPT", Slug: "gpt-6.2-sol", Name: "GPT-6.2-Sol"},
	}
	subs := []proto.ProviderSubscription{
		{Provider: "Antigravity", IsEnabled: true, Installed: true},
		{Provider: "ChatGPT", IsEnabled: true, Installed: true},
	}
	bot := proto.BotContact{
		ID:           "bot_x",
		Name:         "X探长",
		ProviderName: "Antigravity",
		Model:        "Gemini 4 Hydrogen",
		Effort:       "MEDIUM",
		Permission:   "FULL_ACCESS",
	}

	// 1. Explicit provider + model override -> ChatGPT / GPT-6.2-Sol.
	provOvr := "ChatGPT"
	modelOvr := "GPT-6.2-Sol"
	effOvr := "HIGH"
	fastOvr := true
	convExplicit := proto.BotConversation{
		ID:                      "bconv_1",
		BotID:                   bot.ID,
		SessionProviderOverride: &provOvr,
		SessionModelOverride:    &modelOvr,
		SessionEffortOverride:   &effOvr,
		SessionFastModeOverride: &fastOvr,
	}
	prov, model, eff, perm, fast := resolveBotConvEngine(bot, convExplicit, subs, catalog)
	if prov != "ChatGPT" || model != "GPT-6.2-Sol" || eff != "HIGH" || perm != "FULL_ACCESS" || !fast {
		t.Fatalf("unexpected explicit override resolution: prov=%q model=%q eff=%q perm=%q fast=%v", prov, model, eff, perm, fast)
	}

	// 2. Model override without explicit provider override -> infer ChatGPT from catalog instead of staying on Antigravity.
	convModelOnly := proto.BotConversation{
		ID:                   "bconv_2",
		BotID:                bot.ID,
		SessionModelOverride: &modelOvr,
	}
	prov2, model2, _, _, _ := resolveBotConvEngine(bot, convModelOnly, subs, catalog)
	if prov2 != "ChatGPT" || model2 != "GPT-6.2-Sol" {
		t.Fatalf("expected inferred provider ChatGPT for GPT-6.2-Sol, got prov=%q model=%q", prov2, model2)
	}
}

func TestSendBotMessageSyncsConversationOverridesAndClearsStaleProviderSession(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_x"
	convID := "bconv_x"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.ModelCatalog = []proto.ModelOption{
			{Provider: "Antigravity", Slug: "gemini-4-hydrogen", Name: "Gemini 4 Hydrogen"},
			{Provider: "ChatGPT", Slug: "gpt-6.2-sol", Name: "GPT-6.2-Sol"},
		}
		d.Bots = []proto.BotContact{{
			ID:           botID,
			Name:         "X探长",
			ProviderName: "Antigravity",
			Model:        "Gemini 4 Hydrogen",
			Permission:   "FULL_ACCESS",
		}}
		d.BotConversations = []proto.BotConversation{{
			ID:                convID,
			BotID:             botID,
			Title:             "X探长",
			Kind:              "DIRECT",
			RunState:          "RUNNING", // queued path avoids spawning external CLI
			ProviderSessionID: "e6438c6e-9730-4c76-8926-3c822501bdbe",
			SideChats: []proto.BotSideChat{
				{ID: "sc_1", Title: "副对话", ProviderSessionID: "agy-side-session-id"},
			},
		}}
		return proto.DeltaPatch{}
	})

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	eng.mu.Lock()
	eng.botCancels[convID] = cancel
	eng.mu.Unlock()

	provOvr := "ChatGPT"
	modelOvr := "GPT-6.2-Sol"
	effOvr := "MEDIUM"
	eng.SendBotMessage(ctx, BotSendParams{
		ConversationID: convID,
		Conversation: &proto.BotConversation{
			ID:                      convID,
			BotID:                   botID,
			SessionProviderOverride: &provOvr,
			SessionModelOverride:    &modelOvr,
			SessionEffortOverride:   &effOvr,
		},
		Text: "拉取过去24小时动态",
	})

	after := st.Snapshot().BotConversations[0]
	if after.SessionProviderOverride == nil || *after.SessionProviderOverride != "ChatGPT" {
		t.Fatalf("expected SessionProviderOverride=ChatGPT, got %v", after.SessionProviderOverride)
	}
	if after.SessionModelOverride == nil || *after.SessionModelOverride != "GPT-6.2-Sol" {
		t.Fatalf("expected SessionModelOverride=GPT-6.2-Sol, got %v", after.SessionModelOverride)
	}
	if after.ProviderSessionID != "" {
		t.Fatalf("expected stale Antigravity ProviderSessionID to be cleared on provider switch, got %q", after.ProviderSessionID)
	}
	if len(after.SideChats) != 1 || after.SideChats[0].ProviderSessionID != "" {
		t.Fatalf("expected sideChat ProviderSessionID to be cleared on provider switch, got %+v", after.SideChats)
	}
}

func TestGroupBotUsesOwnDefaultModelAndIgnoresConvOverrides(t *testing.T) {
	catalog := []proto.ModelOption{
		{Provider: "Antigravity", Slug: "gemini-4-hydrogen", Name: "Gemini 4 Hydrogen"},
		{Provider: "ChatGPT", Slug: "gpt-6.2-sol", Name: "GPT-6.2-Sol"},
		{Provider: "Claude", Slug: "claude-opus-4-6", Name: "Claude 4.6 Opus"},
	}
	subs := []proto.ProviderSubscription{
		{Provider: "Antigravity", IsEnabled: true, Installed: true},
		{Provider: "ChatGPT", IsEnabled: true, Installed: true},
		{Provider: "Claude", IsEnabled: true, Installed: true},
	}

	botA := proto.BotContact{
		ID:           "bot_a",
		Name:         "首席注册官",
		Handle:       "@reg",
		ProviderName: "Claude",
		Model:        "Claude 4.6 Opus",
		Effort:       "HIGH",
		Permission:   "READ_ONLY",
		FastMode:     false,
	}
	botB := proto.BotContact{
		ID:           "bot_b",
		Name:         "微信管家",
		Handle:       "@wechat",
		ProviderName: "", // Empty provider must be inferred from ModelCatalog for botB's own model
		Model:        "GPT-6.2-Sol",
		Effort:       "MEDIUM",
		Permission:   "FULL_ACCESS",
		FastMode:     true,
	}

	ovrProv := "Antigravity"
	ovrModel := "Gemini 4 Hydrogen"
	ovrEff := "LOW"
	ovrPerm := "FULL_ACCESS"
	ovrFast := true
	groupConv := proto.BotConversation{
		ID:                        "bconv_grp_1",
		BotID:                     botA.ID,
		Kind:                      "GROUP",
		MemberBotIDs:              []string{botB.ID, botA.ID},
		DiscussionMode:            "MENTION_ONLY",
		SessionProviderOverride:   &ovrProv,
		SessionModelOverride:      &ovrModel,
		SessionEffortOverride:     &ovrEff,
		SessionPermissionOverride: &ovrPerm,
		SessionFastModeOverride:   &ovrFast,
	}

	// 1. resolveBotDefaultEngine & resolveBotConvEngine on GROUP must use each Bot's own default model & infer missing provider.
	pA, mA, eA, permA, fastA := resolveBotConvEngine(botA, groupConv, subs, catalog)
	if pA != "Claude" || mA != "Claude 4.6 Opus" || eA != "HIGH" || permA != "READ_ONLY" || fastA {
		t.Fatalf("botA group engine unexpectedly overridden: prov=%q model=%q eff=%q perm=%q fast=%v", pA, mA, eA, permA, fastA)
	}
	pB, mB, eB, permB, fastB := resolveBotDefaultEngine(botB, subs, catalog)
	if pB != "ChatGPT" || mB != "GPT-6.2-Sol" || eB != "MEDIUM" || permB != "FULL_ACCESS" || !fastB {
		t.Fatalf("botB group default engine mismatch: prov=%q model=%q eff=%q perm=%q fast=%v", pB, mB, eB, permB, fastB)
	}
	if effProv := EffectiveBotConvProvider(botA, groupConv, catalog); effProv != "Claude" {
		t.Fatalf("expected EffectiveBotConvProvider for GROUP to ignore override and return Claude, got %q", effProv)
	}

	// 2. ResolveBotToolContextWithMeta must NOT let a stale GROUP SessionPermissionOverride escalate botA's READ_ONLY permission.
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.ModelCatalog = catalog
		d.ProviderSubscriptions = subs
		d.Bots = []proto.BotContact{botA, botB}
		d.BotConversations = []proto.BotConversation{groupConv}
		return proto.DeltaPatch{}
	})

	toolCtx, err := eng.ResolveBotToolContextWithMeta(botA.ID, groupConv.ID, "", "FULL_ACCESS", "ba_1", 0)
	if err != nil {
		t.Fatalf("ResolveBotToolContextWithMeta: %v", err)
	}
	if toolCtx.Permission != "READ_ONLY" {
		t.Fatalf("expected GROUP MCP tool context to enforce botA's READ_ONLY permission, got %q", toolCtx.Permission)
	}

	// 3. SendBotMessage on GROUP must clear incoming/stale Session*Override instead of storing them.
	eng.SendBotMessage(context.Background(), BotSendParams{
		ConversationID: groupConv.ID,
		Conversation:   &groupConv,
		Text:           "无点名消息（MENTION_ONLY 不触发外部 CLI）",
	})
	var stored proto.BotConversation
	for _, c := range st.Snapshot().BotConversations {
		if c.ID == groupConv.ID {
			stored = c
			break
		}
	}
	if stored.SessionProviderOverride != nil || stored.SessionModelOverride != nil ||
		stored.SessionEffortOverride != nil || stored.SessionPermissionOverride != nil ||
		stored.SessionFastModeOverride != nil {
		t.Fatalf("expected GROUP conversation overrides to be cleared on SendBotMessage, got %+v", stored)
	}
}
