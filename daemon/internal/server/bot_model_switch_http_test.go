package server

import (
	"encoding/json"
	"testing"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestBotConvUpsertClearsProviderSessionIDOnProviderSwitch(t *testing.T) {
	srv, _ := setupTestServer(t)

	botID := "bot_x"
	convID := "bconv_x"
	srv.Store.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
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
			ProviderSessionID: "e6438c6e-9730-4c76-8926-3c822501bdbe",
			SideChats: []proto.BotSideChat{
				{ID: "sc_1", Title: "副对话", ProviderSessionID: "agy-side-session-id"},
			},
		}}
		return proto.DeltaPatch{}
	})

	// 1. Metadata update on the same provider keeps ProviderSessionID intact.
	sameProv := srv.Store.Snapshot().BotConversations[0]
	sameProv.ProviderSessionID = ""
	sameProv.SideChats[0].ProviderSessionID = ""
	sameProv.IsPinned = true
	rawSame, _ := json.Marshal(sameProv)
	if res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "u1", Method: "botConv.upsert", Params: rawSame}); res.Error != "" {
		t.Fatalf("botConv.upsert same provider: %s", res.Error)
	}
	gotSame := srv.Store.Snapshot().BotConversations[0]
	if gotSame.ProviderSessionID != "e6438c6e-9730-4c76-8926-3c822501bdbe" || gotSame.SideChats[0].ProviderSessionID != "agy-side-session-id" {
		t.Fatalf("expected same-provider upsert to preserve ProviderSessionIDs, got main=%q side=%q", gotSame.ProviderSessionID, gotSame.SideChats[0].ProviderSessionID)
	}

	// 2. Switching provider override from Antigravity -> ChatGPT must clear stale Antigravity ProviderSessionIDs.
	provOvr := "ChatGPT"
	modelOvr := "GPT-6.2-Sol"
	switched := gotSame
	switched.ProviderSessionID = ""
	switched.SideChats[0].ProviderSessionID = ""
	switched.SessionProviderOverride = &provOvr
	switched.SessionModelOverride = &modelOvr
	rawSwitched, _ := json.Marshal(switched)
	if res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "u2", Method: "botConv.upsert", Params: rawSwitched}); res.Error != "" {
		t.Fatalf("botConv.upsert switch provider: %s", res.Error)
	}
	gotSwitched := srv.Store.Snapshot().BotConversations[0]
	if gotSwitched.ProviderSessionID != "" || gotSwitched.SideChats[0].ProviderSessionID != "" {
		t.Fatalf("expected provider switch to clear stale ProviderSessionIDs, got main=%q side=%q", gotSwitched.ProviderSessionID, gotSwitched.SideChats[0].ProviderSessionID)
	}
}

func TestBotUpsertClearsProviderSessionIDForNonOverriddenConversations(t *testing.T) {
	srv, _ := setupTestServer(t)

	botID := "bot_x"
	srv.Store.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{
			ID:           botID,
			Name:         "X探长",
			ProviderName: "Antigravity",
			Model:        "Gemini 4 Hydrogen",
		}}
		ovr := "Antigravity"
		d.BotConversations = []proto.BotConversation{
			{ID: "bconv_default", BotID: botID, Kind: "DIRECT", ProviderSessionID: "agy-default-sid"},
			{ID: "bconv_pinned_ovr", BotID: botID, Kind: "DIRECT", ProviderSessionID: "agy-ovr-sid", SessionProviderOverride: &ovr},
		}
		return proto.DeltaPatch{}
	})

	updatedBot := srv.Store.Snapshot().Bots[0]
	updatedBot.ProviderName = "ChatGPT"
	updatedBot.Model = "GPT-6.2-Sol"
	rawBot, _ := json.Marshal(updatedBot)
	if res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "b1", Method: "bot.upsert", Params: rawBot}); res.Error != "" {
		t.Fatalf("bot.upsert: %s", res.Error)
	}

	convs := srv.Store.Snapshot().BotConversations
	byID := map[string]proto.BotConversation{}
	for _, c := range convs {
		byID[c.ID] = c
	}
	if byID["bconv_default"].ProviderSessionID != "" {
		t.Fatalf("expected non-overridden conversation ProviderSessionID to clear on bot provider change, got %q", byID["bconv_default"].ProviderSessionID)
	}
	if byID["bconv_pinned_ovr"].ProviderSessionID != "agy-ovr-sid" {
		t.Fatalf("expected explicitly overridden conversation ProviderSessionID to stay intact, got %q", byID["bconv_pinned_ovr"].ProviderSessionID)
	}
}

func TestBotConvUpsertStripsSessionOverridesForGroupConversations(t *testing.T) {
	srv, _ := setupTestServer(t)

	ovrProv := "Antigravity"
	ovrModel := "Gemini 4 Hydrogen"
	ovrEff := "HIGH"
	ovrPerm := "FULL_ACCESS"
	ovrFast := true

	groupConv := proto.BotConversation{
		ID:                        "bconv_grp_strip",
		BotID:                     "bot_a",
		Title:                     "研发群",
		Kind:                      "GROUP",
		MemberBotIDs:              []string{"bot_a", "bot_b"},
		DiscussionMode:            "PARALLEL",
		SessionProviderOverride:   &ovrProv,
		SessionModelOverride:      &ovrModel,
		SessionEffortOverride:     &ovrEff,
		SessionPermissionOverride: &ovrPerm,
		SessionFastModeOverride:   &ovrFast,
	}
	raw, _ := json.Marshal(groupConv)
	if res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "g1", Method: "botConv.upsert", Params: raw}); res.Error != "" {
		t.Fatalf("botConv.upsert group: %s", res.Error)
	}

	var got *proto.BotConversation
	for _, c := range srv.Store.Snapshot().BotConversations {
		if c.ID == groupConv.ID {
			cp := c
			got = &cp
			break
		}
	}
	if got == nil {
		t.Fatalf("expected group conversation to be stored")
	}
	if got.SessionProviderOverride != nil || got.SessionModelOverride != nil ||
		got.SessionEffortOverride != nil || got.SessionPermissionOverride != nil ||
		got.SessionFastModeOverride != nil {
		t.Fatalf("expected botConv.upsert to strip all session overrides on GROUP conversation, got %+v", got)
	}
}
