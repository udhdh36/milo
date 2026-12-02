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
