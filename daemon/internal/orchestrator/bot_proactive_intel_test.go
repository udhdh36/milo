package orchestrator

import (
	"context"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func setupTeamAndProactiveEngine(t *testing.T) (*store.Store, *Engine) {
	t.Helper()
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	nowMs := time.Now().Add(-3 * time.Hour).UnixMilli()
	st.MutateAndEmit("seedTest", func(d *store.DiskState) proto.DeltaPatch {
		d.Plugins = []proto.PluginItem{
			{ID: "pl_memory", IsEnabled: true},
			{ID: "pl_bot_schedule", IsEnabled: true},
		}
		d.ProviderSubscriptions = []proto.ProviderSubscription{
			{Provider: "Claude", IsEnabled: true, Authenticated: true},
			{Provider: "Gemini", IsEnabled: true, Authenticated: true},
		}
		d.ModelCatalog = []proto.ModelOption{
			{Provider: "Claude", Name: "Claude Sonnet 4.6", Tag: "均衡旗舰"},
			{Provider: "Claude", Name: "Claude Haiku 4.5", Tag: "高速轻量"},
			{Provider: "Gemini", Name: "Gemini 3.1 Flash", Tag: "极速"},
		}
		d.Bots = []proto.BotContact{
			{
				ID:                  "bot_chief",
				Name:                "幕僚长",
				Handle:              "@chief",
				RoleKind:            "DISPATCHER",
				RoleTag:             "CEO 总控",
				ProviderName:        "Claude",
				Model:               "Claude Sonnet 4.6",
				Permission:          "AUTO_EDIT",
				AutoUpdateMemory:    true,
				ProactiveMode:       "SMART",
				ProactiveDailyLimit: 2,
				ProactiveQuietHours: "22:30-08:30",
				MemoryMarkdown:      "# MEMORY.md\n\n## 长期目标与项目决策\n- 把 Milo 打造成最好的跨端 AI 伴侣\n",
			},
			{
				ID:             "bot_git",
				Name:           "PR 审查官",
				Handle:         "@git",
				RoleKind:       "SPECIALIST",
				RoleTag:        "代码与安全审查",
				ProviderName:   "Claude",
				Model:          "Claude Sonnet 4.6",
				Permission:     "APPROVAL",
				MemoryMarkdown: "# MEMORY.md\n\n## 经验教训与避坑\n- SQLite 并发写必须走单写锁否则触发 SQLITE_BUSY\n",
			},
			{
				ID:             "bot_x",
				Name:           "X探长",
				Handle:         "@x",
				RoleKind:       "SPECIALIST",
				RoleTag:        "社媒热点情报",
				ProviderName:   "Gemini",
				Model:          "Gemini 3.1 Flash",
				Permission:     "READ_ONLY",
				MemoryMarkdown: "# MEMORY.md\n\n## 长期目标与项目决策\n- 持续追踪 AI Agent 主动交互与开源框架进展\n",
			},
		}
		d.BotConversations = []proto.BotConversation{
			{
				ID:       "bconv_chief_main",
				BotID:    "bot_chief",
				Title:    "幕僚长总控",
				Kind:     "DISPATCHER",
				RunState: "IDLE",
				Messages: []proto.BotChatBubble{
					{ID: "bu_old", IsFromUser: true, Text: "帮我盯着整体进度", CreatedAtMs: nowMs},
				},
				SideChats: []proto.BotSideChat{
					{
						ID:    "side_chief_secret",
						Title: "旁聊草稿",
						Messages: []proto.BotChatBubble{
							{ID: "bu_side", IsFromUser: true, Text: "SIDE_SECRET_DO_NOT_LEAK_1", CreatedAtMs: nowMs},
						},
					},
				},
			},
			{
				ID:       "bconv_git_main",
				BotID:    "bot_git",
				Title:    "PR 审查官",
				Kind:     "DIRECT",
				RunState: "IDLE",
				Messages: []proto.BotChatBubble{
					{ID: "bu_g1", IsFromUser: true, Text: "帮我看下 SQLite 锁问题", CreatedAtMs: nowMs + 1000},
					{ID: "ba_g1", IsFromUser: false, Text: "确认需要统一通过 store.Mutate 串行化写入。", CreatedAtMs: nowMs + 2000},
				},
				SideChats: []proto.BotSideChat{
					{
						ID:    "side_git_secret",
						Title: "私密旁聊",
						Messages: []proto.BotChatBubble{
							{ID: "bu_g_side", IsFromUser: true, Text: "SIDE_SECRET_DO_NOT_LEAK_2", CreatedAtMs: nowMs + 3000},
						},
					},
				},
			},
			{
				ID:       "bconv_x_main",
				BotID:    "bot_x",
				Title:    "X探长",
				Kind:     "DIRECT",
				RunState: "IDLE",
				Messages: []proto.BotChatBubble{
					{ID: "bu_x1", IsFromUser: true, Text: "今天 X 上有什么 AI Agent 新东西？", CreatedAtMs: nowMs + 4000},
					{ID: "ba_x1", IsFromUser: false, Text: "Meta Muse 的主动脉搏和 PROACTIVE_PREFERENCES 讨论很热。", CreatedAtMs: nowMs + 5000},
				},
			},
		}
		d.Sessions = []proto.ChatSession{
			{
				ID:          "sess_1",
				Title:       "优化 Android 流式帧率",
				UpdatedAtMs: nowMs + 6000,
				Messages: []proto.ChatMessage{
					{ID: "m1", IsUser: true, Text: "检查一下 24ms 合帧逻辑"},
				},
			},
		}
		return proto.DeltaPatch{}
	})
	return st, New(st)
}

func TestCEOTeamIntelAggregatesSubordinatesAndExcludesSideChats(t *testing.T) {
	st, eng := setupTeamAndProactiveEngine(t)
	snap := st.Snapshot()
	chief := snap.Bots[0]

	brief := eng.BuildTeamIntelBrief(chief, snap, 2000)
	if !strings.Contains(brief, "SQLITE_BUSY") {
		t.Fatalf("expected subordinate @git MEMORY.md highlight in CEO brief, got:\n%s", brief)
	}
	if !strings.Contains(brief, "Meta Muse") {
		t.Fatalf("expected subordinate @x main conversation progress in CEO brief, got:\n%s", brief)
	}
	if !strings.Contains(brief, "优化 Android 流式帧率") {
		t.Fatalf("expected active coding ChatSession in CEO brief, got:\n%s", brief)
	}
	if strings.Contains(brief, "SIDE_SECRET_DO_NOT_LEAK") {
		t.Fatalf("CEO team intel MUST exclude SideChat sandboxes, leaked in:\n%s", brief)
	}

	// Cross-bot BM25 memory search finds @git's lesson even when invoked by CEO.
	hits := eng.SearchTeamMemories(snap, "SQLite 并发写 锁", 5)
	if len(hits) == 0 || hits[0].BotID != "bot_git" {
		t.Fatalf("expected top cross-bot memory hit from bot_git, got: %+v", hits)
	}

	// ReadTeamConversation reads main chat and never exposes SideChat.
	convText, err := eng.ReadTeamConversation(snap, "@git", 10)
	if err != nil {
		t.Fatalf("ReadTeamConversation failed: %v", err)
	}
	if !strings.Contains(convText, "store.Mutate") || strings.Contains(convText, "SIDE_SECRET_DO_NOT_LEAK") {
		t.Fatalf("unexpected ReadTeamConversation output:\n%s", convText)
	}

	// Specialist Bots must NOT be allowed to call CEO-only team intel tools.
	specCtx := BotToolContext{Bot: snap.Bots[1], Conv: snap.BotConversations[1], Permission: "AUTO_EDIT", Plugins: snap.Plugins}
	specOut, specStep, _ := eng.ExecuteBotTool(context.Background(), specCtx, "team_memory_search", `{"query":"SQLite"}`)
	if !specStep.IsWarning || !strings.Contains(specOut, "仅幕僚长") {
		t.Fatalf("expected specialist Bot to be denied team_memory_search, out=%q step=%+v", specOut, specStep)
	}

	// CEO Bot CAN call team_memory_search and gets structured JSON hits.
	ceoCtx := BotToolContext{Bot: chief, Conv: snap.BotConversations[0], Permission: "AUTO_EDIT", Plugins: snap.Plugins}
	out, _, ok := eng.ExecuteBotTool(context.Background(), ceoCtx, "team_memory_search", `{"query":"SQLite 并发"}`)
	if !ok || !strings.Contains(out, "bot_git") {
		t.Fatalf("expected CEO team_memory_search to succeed with bot_git hit, ok=%v out=%s", ok, out)
	}
}

func TestProactiveQuietHoursAndScoutModelSelection(t *testing.T) {
	st, eng := setupTeamAndProactiveEngine(t)
	snap := st.Snapshot()
	chief := snap.Bots[0]

	loc := time.Local
	if !isWithinQuietHours("22:30-08:30", time.Date(2026, 12, 3, 23, 15, 0, 0, loc)) {
		t.Fatal("23:15 should be inside 22:30-08:30")
	}
	if !isWithinQuietHours("22:30-08:30", time.Date(2026, 12, 3, 7, 30, 0, 0, loc)) {
		t.Fatal("07:30 should be inside 22:30-08:30")
	}
	if isWithinQuietHours("22:30-08:30", time.Date(2026, 12, 3, 14, 0, 0, 0, loc)) {
		t.Fatal("14:00 should be outside 22:30-08:30")
	}
	if isWithinQuietHours("OFF", time.Date(2026, 12, 3, 23, 59, 0, 0, loc)) {
		t.Fatal("OFF quiet hours should never block")
	}

	// Auto Fast prefers lightweight model from same provider (Claude Haiku 4.5) with default LOW effort & READ_ONLY permission.
	cfg := defaultProactiveConfigForBot(chief)
	prov, mod, eff, perm, fast := eng.resolveProactiveScoutEngine(chief, cfg, snap)
	if prov != "Claude" || mod != "Claude Haiku 4.5" || eff != "LOW" || perm != "READ_ONLY" || fast {
		t.Fatalf("expected Auto Fast to pick Claude Haiku 4.5 LOW/READ_ONLY, got prov=%s mod=%s eff=%s perm=%s fast=%v", prov, mod, eff, perm, fast)
	}

	// Explicit scout model + reasoning effort + permission + fastMode overrides Auto Fast.
	cfg.ScoutProvider = "Gemini"
	cfg.ScoutModel = "Gemini 3.1 Flash"
	cfg.ScoutEffort = "HIGH"
	cfg.ScoutPermission = "AUTO_EDIT"
	cfg.ScoutFastMode = true
	prov2, mod2, eff2, perm2, fast2 := eng.resolveProactiveScoutEngine(chief, cfg, snap)
	if prov2 != "Gemini" || mod2 != "Gemini 3.1 Flash" || eff2 != "HIGH" || perm2 != "AUTO_EDIT" || !fast2 {
		t.Fatalf("expected explicit scout Gemini 3.1 Flash HIGH/AUTO_EDIT/fast, got prov=%s mod=%s eff=%s perm=%s fast=%v", prov2, mod2, eff2, perm2, fast2)
	}

	// Safety invariant (REVIEW_FIXES.md): AUTO_EDIT Scout must NEVER include run_shell.
	autoEditSpecs := eng.buildProactiveScoutToolSpecs(BotToolContext{
		Bot:        chief,
		Permission: "AUTO_EDIT",
		Plugins:    snap.Plugins,
	}, []string{"team_intel", "memory", "workspace", "web"})
	for _, s := range autoEditSpecs {
		if s.RequiresShell || s.Name == "run_shell" {
			t.Fatalf("AUTO_EDIT scout must not expose shell tool %q", s.Name)
		}
	}
}

func TestProactivePulsePipelineGatingCooldownFeedbackAndContactSync(t *testing.T) {
	st, eng := setupTeamAndProactiveEngine(t)

	// 1. Update daily limit & scout model via profile-level BotContact sync.
	chief := st.Snapshot().Bots[0]
	chief.ProactiveDailyLimit = 5
	chief.ProactiveScoutProvider = "Gemini"
	chief.ProactiveScoutModel = "Gemini 3.1 Flash"
	chief.ProactiveQuietHours = "OFF"
	eng.SyncBotProactiveFromContact(chief)

	view, err := eng.GetBotProactiveConfigView("bot_chief")
	if err != nil {
		t.Fatalf("GetBotProactiveConfigView: %v", err)
	}
	if view.Config.DailyLimit != 5 || view.Config.ScoutModel != "Gemini 3.1 Flash" || view.Config.QuietHours != "OFF" {
		t.Fatalf("profile sync did not persist to PROACTIVE.md: %+v", view.Config)
	}

	// 2. Low-score Scout proposal must be silenced without polluting chat bubbles.
	eng.SetProactiveRunnersForTest(
		func(ctx context.Context, bot proto.BotContact, cfg ProactiveConfig, allowedBuckets []string, teamBrief string, history []ProactiveHistoryEntry, force bool) (ProactiveScoutProposal, string, error) {
			return ProactiveScoutProposal{
				ShouldSend:      true,
				Bucket:          proactiveBucketCeoRadar,
				TopicKey:        "low_signal_ping",
				UsefulnessScore: 4,
				FunScore:        3,
				Angle:           "没什么变化",
			}, "Gemini 3.1 Flash", nil
		},
		func(ctx context.Context, bot proto.BotContact, conv proto.BotConversation, cfg ProactiveConfig, proposal ProactiveScoutProposal, teamBrief string) (string, string, error) {
			t.Fatal("writer must NOT be called for low-score proposal")
			return "", "", nil
		},
	)
	resLow, err := eng.RunBotProactivePulse(context.Background(), "bot_chief", false)
	if err != nil || resLow.Sent {
		t.Fatalf("expected low-score proposal to stay silent, res=%+v err=%v", resLow, err)
	}

	// 3. Serendipity without real evidence must be blocked (anti-hallucination).
	eng.SetProactiveRunnersForTest(
		func(ctx context.Context, bot proto.BotContact, cfg ProactiveConfig, allowedBuckets []string, teamBrief string, history []ProactiveHistoryEntry, force bool) (ProactiveScoutProposal, string, error) {
			return ProactiveScoutProposal{
				ShouldSend:      true,
				Bucket:          proactiveBucketSerendipity,
				TopicKey:        "unverified_rumor",
				UsefulnessScore: 8,
				FunScore:        9,
				Evidence:        nil,
				Angle:           "没有证据的传闻",
			}, "Gemini 3.1 Flash", nil
		},
		nil,
	)
	resNoEv, err := eng.RunBotProactivePulse(context.Background(), "bot_chief", false)
	if err != nil || resNoEv.Sent {
		t.Fatalf("expected serendipity without evidence to be blocked, res=%+v err=%v", resNoEv, err)
	}

	// 4. High-value CEO radar passes, appends bubble to MAIN chat (not active SideChat), bumps MessageSeq & Unread.
	sideID := "side_chief_secret"
	st.MutateAndEmit("openSide", func(d *store.DiskState) proto.DeltaPatch {
		d.BotConversations[0].ActiveSideChatID = &sideID
		return proto.DeltaPatch{}
	})
	beforeSeq := st.Snapshot().BotConversations[0].MessageSeq

	eng.SetProactiveRunnersForTest(
		func(ctx context.Context, bot proto.BotContact, cfg ProactiveConfig, allowedBuckets []string, teamBrief string, history []ProactiveHistoryEntry, force bool) (ProactiveScoutProposal, string, error) {
			if !strings.Contains(teamBrief, "SQLITE_BUSY") {
				t.Errorf("expected CEO Scout to receive teamBrief with @git memory")
			}
			return ProactiveScoutProposal{
				ShouldSend:      true,
				Bucket:          proactiveBucketCeoRadar,
				TopicKey:        "sqlite_lock_conflict",
				UsefulnessScore: 9,
				FunScore:        7,
				Evidence:        []string{"@git MEMORY.md"},
				Angle:           "提醒注意 SQLite 单写锁规则",
			}, "Gemini 3.1 Flash", nil
		},
		func(ctx context.Context, bot proto.BotContact, conv proto.BotConversation, cfg ProactiveConfig, proposal ProactiveScoutProposal, teamBrief string) (string, string, error) {
			return "刚汇总了一下大家最近的进展，@git 那边记过一条 SQLite 并发写必须走单写锁的坑，刚好和你现在调的同步模块有关。\n<milo_question>{\"question\":\"要现在排查吗？\",\"options\":[\"展开聊聊\",\"以后少推这类\"]}</milo_question>", "Claude Sonnet 4.6", nil
		},
	)

	resOK, err := eng.RunBotProactivePulse(context.Background(), "bot_chief", false)
	if err != nil || !resOK.Sent || resOK.Kind != proactiveBucketCeoRadar || resOK.BubbleID == "" {
		t.Fatalf("expected proactive pulse to deliver bubble, res=%+v err=%v", resOK, err)
	}

	convAfter := st.Snapshot().BotConversations[0]
	if convAfter.MessageSeq <= beforeSeq {
		t.Fatalf("expected MessageSeq to increment, before=%d after=%d", beforeSeq, convAfter.MessageSeq)
	}
	if convAfter.UnreadCount < 1 {
		t.Fatalf("expected UnreadCount >= 1, got %d", convAfter.UnreadCount)
	}
	if len(convAfter.SideChats[0].Messages) != 1 {
		t.Fatalf("proactive bubble must NEVER pollute active SideChat, side len=%d", len(convAfter.SideChats[0].Messages))
	}
	lastMain := convAfter.Messages[len(convAfter.Messages)-1]
	if lastMain.ID != resOK.BubbleID || lastMain.ProactiveKind != proactiveBucketCeoRadar || lastMain.QuestionCard == nil {
		t.Fatalf("unexpected delivered proactive bubble: %+v", lastMain)
	}

	// 5. Reaction feedback writes into PROACTIVE.md likes/dislikes.
	eng.RecordProactiveReaction("bot_chief", resOK.BubbleID, "👎")
	viewAfterDislike, err := eng.GetBotProactiveConfigView("bot_chief")
	if err != nil {
		t.Fatalf("GetBotProactiveConfigView after dislike: %v", err)
	}
	if !strings.Contains(viewAfterDislike.Config.NotesMarkdown, "sqlite_lock_conflict") {
		t.Fatalf("expected negative reaction to append topic into PROACTIVE.md dislikes, got:\n%s", viewAfterDislike.Config.NotesMarkdown)
	}

	// 6. Adaptive backoff pauses after 4 consecutive ignored old proactive messages, and user reply resets it.
	oldMs := time.Now().Add(-10 * time.Hour).UnixMilli()
	eng.proactiveMu.Lock()
	_ = eng.saveProactiveHistoryLocked("bot_chief", []ProactiveHistoryEntry{
		{ID: "p1", BubbleID: "b1", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketCeoRadar, TopicKey: "t1", CreatedAtMs: oldMs - 4000},
		{ID: "p2", BubbleID: "b2", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketMemoryEcho, TopicKey: "t2", CreatedAtMs: oldMs - 3000},
		{ID: "p3", BubbleID: "b3", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketSerendipity, TopicKey: "t3", CreatedAtMs: oldMs - 2000},
		{ID: "p4", BubbleID: "b4", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketCeoRadar, TopicKey: "t4", CreatedAtMs: oldMs - 1000},
	})
	eng.proactiveMu.Unlock()

	resBackoff, err := eng.RunBotProactivePulse(context.Background(), "bot_chief", false)
	if err != nil || resBackoff.Sent || !strings.Contains(resBackoff.Status, "休眠") {
		t.Fatalf("expected backoff pause after 4 ignored pulses, res=%+v err=%v", resBackoff, err)
	}

	// User reply resets backoff pause.
	eng.RecordProactiveUserReply("bot_chief", "bconv_chief_main", "收到，明天一起看")
	viewResumed, _ := eng.GetBotProactiveConfigView("bot_chief")
	if viewResumed.PausedByBackoff {
		t.Fatalf("expected user reply to clear PausedByBackoff")
	}

	// 7. Bot tool proactive_config_update mirrors daily_limit & scout model/effort/permission/fast onto BotContact.
	ceoCtx := BotToolContext{Bot: st.Snapshot().Bots[0], Conv: st.Snapshot().BotConversations[0], Permission: "AUTO_EDIT", Plugins: st.Snapshot().Plugins}
	toolOut, _, ok := eng.ExecuteBotTool(context.Background(), ceoCtx, "proactive_config_update", `{"daily_limit":3,"scout_model":"Claude Haiku 4.5","scout_provider":"Claude","scout_effort":"MEDIUM","scout_permission":"AUTO_EDIT","scout_fast_mode":true,"append_like":"Rust 异步技巧"}`)
	if !ok {
		t.Fatalf("proactive_config_update tool failed: %s", toolOut)
	}
	var parsed ProactiveConfigView
	if err := json.Unmarshal([]byte(toolOut), &parsed); err != nil {
		t.Fatalf("unmarshal tool output: %v", err)
	}
	if parsed.Config.DailyLimit != 3 || parsed.Config.ScoutModel != "Claude Haiku 4.5" || parsed.Config.ScoutEffort != "MEDIUM" || parsed.Config.ScoutPermission != "AUTO_EDIT" || !parsed.Config.ScoutFastMode {
		t.Fatalf("unexpected updated config: %+v", parsed.Config)
	}
	mirroredBot := st.Snapshot().Bots[0]
	if mirroredBot.ProactiveDailyLimit != 3 || mirroredBot.ProactiveScoutModel != "Claude Haiku 4.5" || mirroredBot.ProactiveScoutEffort != "MEDIUM" || mirroredBot.ProactiveScoutPermission != "AUTO_EDIT" || !mirroredBot.ProactiveScoutFastMode {
		t.Fatalf("expected BotContact mirror updated, got limit=%d scout=%s eff=%s perm=%s fast=%v", mirroredBot.ProactiveDailyLimit, mirroredBot.ProactiveScoutModel, mirroredBot.ProactiveScoutEffort, mirroredBot.ProactiveScoutPermission, mirroredBot.ProactiveScoutFastMode)
	}
}

func TestHumanizeCronScheduleAndRoutineSync(t *testing.T) {
	cases := []struct {
		in   string
		want string
	}{
		{"0 5 * * *", "每天 05:00"},
		{"0 5 * * * · 每日下属工作总结 (台北时间 05:00)", "每天 05:00 · 每日下属工作总结 (台北时间 05:00)"},
		{"30 9 * * 1-5", "工作日 09:30"},
		{"0 10 * * 0,6", "周末 10:00"},
		{"15 18 * * 1,3,5", "每周一、三、五 18:15"},
		{"0 */4 * * *", "每 4 小时"},
		{"*/15 * * * *", "每 15 分钟"},
		{"0 * * * *", "每小时整点"},
		{"0 9 1 * *", "每月 1 日 09:00"},
		{"每天 09:30 晨间简报", "每天 09:30 晨间简报"},
	}
	for _, tc := range cases {
		got := HumanizeCronLabel(tc.in)
		if got != tc.want {
			t.Fatalf("HumanizeCronLabel(%q) = %q, want %q", tc.in, got, tc.want)
		}
		if strings.Contains(got, "*") {
			t.Fatalf("HumanizeCronLabel(%q) leaked asterisk: %q", tc.in, got)
		}
	}

	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	rawCron := "0 5 * * * · 每日下属工作总结"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{
			ID: "bot_chief", Name: "幕僚长", RoleKind: "DISPATCHER",
			CronLabel: &rawCron,
		}}
		return proto.DeltaPatch{}
	})
	eng := New(st)
	eng.NormalizeLegacyCronLabels()
	gotLabel := st.Snapshot().Bots[0].CronLabel
	if gotLabel == nil || *gotLabel != "每天 05:00 · 每日下属工作总结" {
		t.Fatalf("NormalizeLegacyCronLabels got %v", gotLabel)
	}

	// UpsertBotRoutine with 5-field cron must sync humanized CronLabel while keeping exact schedule in routines.json.
	if _, err := eng.UpsertBotRoutine("bot_chief", BotRoutine{
		Title:    "每日下属工作总结",
		Schedule: "0 5 * * *",
		Prompt:   "汇总进度",
		Enabled:  true,
	}); err != nil {
		t.Fatalf("UpsertBotRoutine: %v", err)
	}
	if cl := st.Snapshot().Bots[0].CronLabel; cl == nil || strings.Contains(*cl, "*") || *cl != "每天 05:00 · 每日下属工作总结" {
		t.Fatalf("expected humanized CronLabel from routine sync, got %v", cl)
	}
	rts := eng.ListBotRoutines("bot_chief")
	if len(rts) != 1 || rts[0].Schedule != "0 5 * * *" {
		t.Fatalf("expected raw 5-field cron preserved in routines.json, got %+v", rts)
	}
}

func TestProactiveDynamicPacingBackoffResetReadRecoveryAndJSONExtraction(t *testing.T) {
	st, eng := setupTeamAndProactiveEngine(t)

	// 1. Dynamic pacing: 8/day with 22:30-08:30 (14h active) must NOT stay stuck at legacy 4h gap or 90m idle.
	cfg8 := ProactiveConfig{
		Mode:             proactiveModeSmart,
		DailyLimit:       8,
		QuietHours:       "22:30-08:30",
		MinGapHours:      defaultProactiveMinGapHours, // legacy serialized 4h on existing disk
		IdleAfterChatMin: defaultProactiveIdleAfterChat,
	}
	gap8 := effectiveProactiveMinGap(cfg8)
	if gap8 >= 90*time.Minute || gap8 < 45*time.Minute {
		t.Fatalf("expected 8/day auto min gap ~68m (not legacy 4h), got %v", gap8)
	}
	idle8 := effectiveProactiveIdleWindow(cfg8)
	if idle8 != 15*time.Minute {
		t.Fatalf("expected 8/day idle window 15m (not legacy 90m), got %v", idle8)
	}

	// 2. Two old ignored messages must NOT crush 8/day down to 1/day + 24h cliff.
	daytime := time.Date(2026, 12, 4, 15, 0, 0, 0, time.Local)
	conv := proto.BotConversation{ID: "bconv_chief_main", BotID: "bot_chief", RunState: "IDLE"}
	twoIgnored := []ProactiveHistoryEntry{
		{ID: "p1", ConvID: conv.ID, CreatedAtMs: daytime.Add(-12 * time.Hour).UnixMilli()},
		{ID: "p2", ConvID: conv.ID, CreatedAtMs: daytime.Add(-8 * time.Hour).UnixMilli()},
	}
	allow2, reason2 := evaluateProactiveGate(cfg8, conv, twoIgnored, ProactiveState{}, daytime, false)
	if !allow2 {
		t.Fatalf("expected 2 ignored messages NOT to block 8/day after 8h gap, blocked: %s", reason2)
	}

	// 3. Four old (>30h) ignored entries pause, and RecordProactiveConvRead / late reply / config update permanently clear via BackoffResetAtMs.
	old30h := time.Now().Add(-30 * time.Hour).UnixMilli()
	seed4Ignored := func() {
		eng.proactiveMu.Lock()
		_ = eng.saveProactiveHistoryLocked("bot_chief", []ProactiveHistoryEntry{
			{ID: "o1", BubbleID: "b1", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketCeoRadar, TopicKey: "t1", CreatedAtMs: old30h - 4000},
			{ID: "o2", BubbleID: "b2", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketMemoryEcho, TopicKey: "t2", CreatedAtMs: old30h - 3000},
			{ID: "o3", BubbleID: "b3", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketSerendipity, TopicKey: "t3", CreatedAtMs: old30h - 2000},
			{ID: "o4", BubbleID: "b4", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketCeoRadar, TopicKey: "t4", CreatedAtMs: old30h - 1000},
		})
		eng.saveProactiveStateLocked("bot_chief", ProactiveState{PausedByBackoff: true, ConsecutiveIgnored: 4})
		eng.proactiveMu.Unlock()
	}

	// 3a. Opening/reading conversation clears backoff.
	seed4Ignored()
	eng.RecordProactiveConvRead("bconv_chief_main")
	eng.proactiveMu.Lock()
	stAfterRead := eng.loadProactiveStateLocked("bot_chief")
	histAfterRead := eng.loadProactiveHistoryLocked("bot_chief")
	eng.proactiveMu.Unlock()
	if stAfterRead.PausedByBackoff || countConsecutiveIgnoredSince(histAfterRead, stAfterRead.BackoffResetAtMs, time.Now()) != 0 {
		t.Fatalf("RecordProactiveConvRead failed to reset backoff watermark: state=%+v", stAfterRead)
	}

	// 3b. Replying >24h later clears backoff AND marks latest entry replied.
	seed4Ignored()
	eng.RecordProactiveUserReply("bot_chief", "bconv_chief_main", "看到了，继续推进")
	eng.proactiveMu.Lock()
	stAfterReply := eng.loadProactiveStateLocked("bot_chief")
	histAfterReply := eng.loadProactiveHistoryLocked("bot_chief")
	eng.proactiveMu.Unlock()
	if stAfterReply.PausedByBackoff || histAfterReply[len(histAfterReply)-1].Feedback != "replied" ||
		countConsecutiveIgnoredSince(histAfterReply, stAfterReply.BackoffResetAtMs, time.Now()) != 0 {
		t.Fatalf("late RecordProactiveUserReply failed to clear backoff: state=%+v last=%+v", stAfterReply, histAfterReply[len(histAfterReply)-1])
	}

	// 3c. Updating focus / dailyLimit clears backoff permanently AND mirrors proactiveFocus onto BotContact.
	seed4Ignored()
	lim8 := 8
	focusTxt := "仓库进展、AI Agent 开源项目"
	viewUpd, err := eng.UpdateBotProactiveConfig("bot_chief", ProactiveUpdatePatch{
		DailyLimit: &lim8,
		Focus:      &focusTxt,
	})
	if err != nil {
		t.Fatalf("UpdateBotProactiveConfig: %v", err)
	}
	if viewUpd.PausedByBackoff || viewUpd.ConsecutiveIgnored != 0 || viewUpd.Config.Focus != focusTxt {
		t.Fatalf("expected config update to clear backoff and save focus, got %+v", viewUpd)
	}
	if gotFocus := st.Snapshot().Bots[0].ProactiveFocus; gotFocus != focusTxt {
		t.Fatalf("expected BotContact.ProactiveFocus=%q, got %q", focusTxt, gotFocus)
	}

	// 4. Auto Fast Scout must skip unauthenticated Installed-only provider.
	st.MutateAndEmit("unauthSub", func(d *store.DiskState) proto.DeltaPatch {
		d.ProviderSubscriptions = []proto.ProviderSubscription{
			{Provider: "Claude", IsEnabled: true, Installed: true, Authenticated: false, HasAPIKey: false},
			{Provider: "Gemini", IsEnabled: true, Installed: true, Authenticated: true, HasAPIKey: false},
		}
		return proto.DeltaPatch{}
	})
	snap2 := st.Snapshot()
	scProv, scMod, _, _, _ := eng.resolveProactiveScoutEngine(snap2.Bots[0], defaultProactiveConfigForBot(snap2.Bots[0]), snap2)
	if scProv != "Gemini" || scMod != "Gemini 3.1 Flash" {
		t.Fatalf("expected Auto Fast to skip unauthenticated Claude CLI and pick Gemini 3.1 Flash, got %s / %s", scProv, scMod)
	}

	// 5. Balanced JSON extraction handles prose with braces before the final JSON payload.
	noisy := "先检查了配置 {debug: true}，结论如下：\n```json\n{\"should_send\": true, \"bucket\": \"spark\", \"topic_key\": \"rust_async\", \"usefulness_score\": 8, \"fun_score\": 7, \"evidence\": [\"https://example.com/rust\"], \"angle\": \"新发布工具\"}\n```"
	prop, ok := extractProactiveProposalJSON(noisy)
	if !ok || !prop.ShouldSend || prop.TopicKey != "rust_async" || prop.UsefulnessScore != 8 {
		t.Fatalf("extractProactiveProposalJSON failed on noisy output: ok=%v prop=%+v", ok, prop)
	}
	normB, bOK := normalizeProactiveBucket(prop.Bucket, []string{proactiveBucketCeoRadar, proactiveBucketSerendipity})
	if !bOK || normB != proactiveBucketSerendipity {
		t.Fatalf("expected bucket alias 'spark' -> serendipity, got %q ok=%v", normB, bOK)
	}

	// 6. Missing pl_bot_schedule in legacy Plugins list defaults to enabled (explicit false still disables).
	if !proactiveSchedulePluginEnabled([]proto.PluginItem{{ID: "pl_memory", IsEnabled: true}}) {
		t.Fatalf("missing pl_bot_schedule should default to enabled")
	}
	if proactiveSchedulePluginEnabled([]proto.PluginItem{{ID: "pl_bot_schedule", IsEnabled: false}}) {
		t.Fatalf("explicitly disabled pl_bot_schedule must still disable ticks")
	}
}
