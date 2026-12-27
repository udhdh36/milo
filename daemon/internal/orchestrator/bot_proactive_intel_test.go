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
				Title:    "幕僚长",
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

func TestProactiveMutedDeliveryAutoConvCreateScheduleCamelCaseAndActionableSignals(t *testing.T) {
	st, eng := setupTeamAndProactiveEngine(t)
	defer eng.Stop()

	// 1. Muted conversation MUST still receive proactive delivery (mute only suppresses notification popups).
	st.MutateAndEmit("muteChief", func(d *store.DiskState) proto.DeltaPatch {
		d.BotConversations[0].IsMuted = true
		d.Bots[0].ProactiveQuietHours = "OFF"
		return proto.DeltaPatch{}
	})
	eng.SyncBotProactiveFromContact(st.Snapshot().Bots[0])

	// HydrateProactiveTelemetry heals obsolete legacy "跳过：会话已静音" persisted status.
	eng.proactiveMu.Lock()
	eng.saveProactiveStateLocked("bot_chief", ProactiveState{LastStatus: proactiveLegacyMutedStatusText, LastAutoCheckAtMs: time.Now().UnixMilli()})
	eng.proactiveMu.Unlock()
	eng.HydrateProactiveTelemetry()
	if got := st.Snapshot().Bots[0].ProactiveLastStatus; got != proactiveReadyStatusText {
		t.Fatalf("expected HydrateProactiveTelemetry to heal legacy muted skip status, got %q", got)
	}

	// Run proactive pulse on muted conversation: must deliver, sync BotContact preview, and attach fallback QuestionCard.
	eng.SetProactiveRunnersForTest(
		func(ctx context.Context, bot proto.BotContact, cfg ProactiveConfig, allowedBuckets []string, teamBrief string, history []ProactiveHistoryEntry, force bool) (ProactiveScoutProposal, string, error) {
			for _, b := range allowedBuckets {
				if b == proactiveBucketDelight {
					t.Errorf("auto proactive buckets should focus on utility tracks without delight filler: %+v", allowedBuckets)
				}
			}
			return ProactiveScoutProposal{
				ShouldSend:       true,
				Bucket:           proactiveBucketCeoRadar,
				TopicKey:         "muted_silent_delivery_check",
				UsefulnessScore:  9,
				FunScore:         6,
				Evidence:         []string{"@git MEMORY.md"},
				Angle:            "发现未读完成编码会话与 SQLite 锁风险，建议直接合并验证",
				SuggestedActions: []string{"帮我复查改动", "先记进待办"},
			}, "Gemini 3.1 Flash", nil
		},
		func(ctx context.Context, bot proto.BotContact, conv proto.BotConversation, cfg ProactiveConfig, proposal ProactiveScoutProposal, teamBrief string) (string, string, error) {
			if bot.ID == "bot_fresh" {
				return "情报员跟进：刚抓取到最新的上游版本变更与接口兼容性摘要，已整理好要点待你审阅。", "Gemini 3.1 Flash", nil
			}
			// Deliberately omit <milo_question> to verify fallback actionable QuestionCard synthesis.
			return "刚巡查发现 Android 流式帧率优化会话已跑完待验收，同时 @git 提醒过 SQLite 单写锁坑，我可以帮你顺手做一轮回归核对。", "Claude Sonnet 4.6", nil
		},
	)
	resMuted, err := eng.RunBotProactivePulse(context.Background(), "bot_chief", false)
	if err != nil || !resMuted.Sent || !strings.Contains(resMuted.Status, "免打扰静默送达") {
		t.Fatalf("expected muted conv to receive silent proactive delivery, res=%+v err=%v", resMuted, err)
	}
	snapAfterMuted := st.Snapshot()
	lastChiefMsg := snapAfterMuted.BotConversations[0].Messages[len(snapAfterMuted.BotConversations[0].Messages)-1]
	if lastChiefMsg.QuestionCard == nil || len(lastChiefMsg.QuestionCard.Options) < 2 || lastChiefMsg.QuestionCard.Options[0] != "帮我复查改动" {
		t.Fatalf("expected synthesized actionable QuestionCard on proactive bubble, got %+v", lastChiefMsg.QuestionCard)
	}
	if snapAfterMuted.Bots[0].ProactiveTodaySent != 1 || !strings.Contains(snapAfterMuted.Bots[0].ProactiveLastStatus, "免打扰静默送达") {
		t.Fatalf("expected mirrored BotContact telemetry after muted delivery, got today=%d status=%q", snapAfterMuted.Bots[0].ProactiveTodaySent, snapAfterMuted.Bots[0].ProactiveLastStatus)
	}

	// 2. Specialist Bot without an existing BotConversation auto-creates its primary DIRECT conversation.
	st.MutateAndEmit("addFreshBot", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = append(d.Bots, proto.BotContact{
			ID:                  "bot_fresh",
			Name:                "情报员",
			RoleKind:            "SPECIALIST",
			ProactiveMode:       "SMART",
			ProactiveDailyLimit: 3,
			ProactiveQuietHours: "OFF",
			ProviderName:        "Gemini",
			Model:               "Gemini 3.1 Flash",
		})
		return proto.DeltaPatch{}
	})
	resFresh, err := eng.RunBotProactivePulse(context.Background(), "bot_fresh", false)
	if err != nil || !resFresh.Sent {
		t.Fatalf("expected fresh bot without prior conv to auto-create main conv and send, res=%+v err=%v", resFresh, err)
	}
	if c := eng.findMainConvForBot(st.Snapshot(), "bot_fresh"); c.ID == "" || len(c.Messages) != 1 {
		t.Fatalf("expected auto-created primary conv with 1 proactive message, got %+v", c)
	}

	// 3. 24h auto-recovery prevents permanent backoff deadlock after 4 ignored pulses.
	dayNow := time.Date(2026, 12, 9, 14, 0, 0, 0, time.Local)
	old30h := dayNow.Add(-30 * time.Hour).UnixMilli()
	fourOld := []ProactiveHistoryEntry{
		{ID: "a1", ConvID: "bconv_chief_main", Kind: proactiveBucketCeoRadar, TopicKey: "k1", CreatedAtMs: old30h - 4000},
		{ID: "a2", ConvID: "bconv_chief_main", Kind: proactiveBucketMemoryEcho, TopicKey: "k2", CreatedAtMs: old30h - 3000},
		{ID: "a3", ConvID: "bconv_chief_main", Kind: proactiveBucketSerendipity, TopicKey: "k3", CreatedAtMs: old30h - 2000},
		{ID: "a4", ConvID: "bconv_chief_main", Kind: proactiveBucketCeoRadar, TopicKey: "k4", CreatedAtMs: old30h - 1000},
	}
	allowRecover, reasonRecover := evaluateProactiveGate(
		ProactiveConfig{Mode: proactiveModeSmart, DailyLimit: 3, QuietHours: "OFF"},
		proto.BotConversation{ID: "bconv_chief_main", BotID: "bot_chief", RunState: "IDLE"},
		fourOld,
		ProactiveState{PausedByBackoff: true, ConsecutiveIgnored: 4, LastSentAtMs: old30h - 1000},
		dayNow,
		false,
	)
	if !allowRecover {
		t.Fatalf("expected 24h auto-recovery probe after 30h cooldown, blocked by: %s", reasonRecover)
	}

	// 4. CamelCase JSON proposal parsing & web_fetch read-only scout tool exposure.
	camelJSON := `{"shouldSend": true, "kind": "serendipity", "topicKey": "go_126_gc", "usefulnessScore": "9", "funScore": 7, "urls": ["https://go.dev/blog/gc"], "finding": "Go 新 GC 特性", "suggestedActions": ["评估升级收益"]}`
	parsedCamel, ok := extractProactiveProposalJSON(camelJSON)
	if !ok || !parsedCamel.ShouldSend || parsedCamel.Bucket != proactiveBucketSerendipity || parsedCamel.TopicKey != "go_126_gc" || parsedCamel.UsefulnessScore != 9 || len(parsedCamel.Evidence) != 1 || len(parsedCamel.SuggestedActions) != 1 {
		t.Fatalf("camelCase proactive proposal extraction failed: ok=%v prop=%+v", ok, parsedCamel)
	}

	webSpecs := eng.buildProactiveScoutToolSpecs(BotToolContext{
		Bot:        st.Snapshot().Bots[0],
		Permission: "READ_ONLY",
		Plugins:    st.Snapshot().Plugins,
	}, []string{"web"})
	hasWebSearch, hasWebFetch := false, false
	for _, s := range webSpecs {
		if s.Name == "web_search" {
			hasWebSearch = true
		}
		if s.Name == "web_fetch" {
			hasWebFetch = true
		}
	}
	if !hasWebSearch || !hasWebFetch {
		t.Fatalf("expected READ_ONLY web scout tools to include web_search & web_fetch, got %+v", webSpecs)
	}

	// 5. Actionable signals pack picks up unread completed coding sessions & pending approvals.
	st.MutateAndEmit("seedActionable", func(d *store.DiskState) proto.DeltaPatch {
		d.Sessions[0].HasUnreadCompletion = true
		d.Sessions[0].UpdatedAtMs = time.Now().UnixMilli()
		d.BotConversations[1].Messages = append(d.BotConversations[1].Messages, proto.BotChatBubble{
			ID:           "ba_pending_ap",
			IsFromUser:   false,
			ApprovalCard: &proto.BotApprovalCard{ID: "ap_p1", Title: "合并数据库迁移", Decision: "PENDING"},
			CreatedAtMs:  time.Now().UnixMilli(),
		})
		return proto.DeltaPatch{}
	})
	snapSig := st.Snapshot()
	signals := eng.buildProactiveActionableSignals(snapSig.Bots[0], snapSig, time.Now())
	if !strings.Contains(signals, "未读编码成果") || !strings.Contains(signals, "待审批") {
		t.Fatalf("expected buildProactiveActionableSignals to include unread session & pending approval, got:\n%s", signals)
	}
	if !eng.hasProactiveHighSignal(snapSig.Bots[0], snapSig, time.Now().Add(-time.Hour).UnixMilli()) {
		t.Fatalf("expected hasProactiveHighSignal=true for unread session & pending approval")
	}

	// 6. Off-boundary minute tick (e.g. 10:07) triggers proactive check when >= 15m elapsed since LastAutoCheckAtMs.
	eng.mu.Lock()
	eng.startedAt = time.Now().Add(-5 * time.Minute)
	offBoundaryNow := time.Date(2026, 12, 9, 10, 7, 0, 0, time.Local)
	eng.mu.Unlock()
	eng.proactiveMu.Lock()
	eng.saveProactiveStateLocked("bot_chief", ProactiveState{
		LastAutoCheckAtMs: offBoundaryNow.Add(-20 * time.Minute).UnixMilli(),
		LastSentAtMs:      offBoundaryNow.Add(-5 * time.Hour).UnixMilli(),
	})
	_ = eng.saveProactiveHistoryLocked("bot_chief", nil)
	eng.proactiveMu.Unlock()

	triggered := make(chan struct{}, 2)
	eng.SetProactiveRunnersForTest(
		func(ctx context.Context, bot proto.BotContact, cfg ProactiveConfig, allowedBuckets []string, teamBrief string, history []ProactiveHistoryEntry, force bool) (ProactiveScoutProposal, string, error) {
			if bot.ID == "bot_chief" {
				select {
				case triggered <- struct{}{}:
				default:
				}
			}
			return ProactiveScoutProposal{ShouldSend: false, Reason: "test_only"}, "mock", nil
		},
		nil,
	)
	eng.tickBotProactivePulse(offBoundaryNow.Add(-time.Minute), offBoundaryNow, st.Snapshot())
	select {
	case <-triggered:
	case <-time.After(2 * time.Second):
		t.Fatalf("expected off-boundary minute tick (10:07) to trigger proactive evaluation when >=15m elapsed")
	}
}

func TestProactiveReliabilityFreshSignalsThematicDedupAndImmediateRecovery(t *testing.T) {
	st, eng := setupTeamAndProactiveEngine(t)
	defer eng.Stop()

	// Use deterministic daytime (14:30 local) so running tests after 23:00 local never hits default quietHours (23:00-08:30),
	// while now.Add(-2h) (12:30) and now.Add(-5h) (09:30) remain on the same calendar day.
	baseDay := time.Now()
	now := time.Date(baseDay.Year(), baseDay.Month(), baseDay.Day(), 14, 30, 0, 0, time.Local)

	// 1. Resilient JSON parser handles trailing commas, curly quotes, literal newlines in strings & draft_message.
	messyJSON := "{\n  “should_send”: true,\n  \"bucket\": \"serendipity\",\n  \"topic_key\": \"rust-mesh-release\",\n  \"usefulness_score\": 8,\n  \"angle\": \"第一行发现\n第二行结论\",\n  \"draft_message\": \"直接可用的草稿内容\",\n  \"evidence\": [\"https://example.com/release\",],\n}"
	prop, ok := extractProactiveProposalJSON(messyJSON)
	if !ok || !prop.ShouldSend || prop.Bucket != proactiveBucketSerendipity || prop.TopicKey != "rust-mesh-release" || prop.DraftMessage != "直接可用的草稿内容" || len(prop.Evidence) != 1 {
		t.Fatalf("expected relaxed JSON parser to recover messy Scout output, ok=%v prop=%+v", ok, prop)
	}

	// 2. Same-day thematic deduplication blocks back-to-back rehashing of the same theme while allowing fresh dimensions.
	hist := []ProactiveHistoryEntry{
		{
			ID:          "h1",
			BotID:       "bot_chief",
			ConvID:      "bconv_chief_main",
			Kind:        proactiveBucketMemoryEcho,
			TopicKey:    "tailscale-vps-custom-derp-mobile",
			Summary:     "把你之前的 VPS 改造成 Tailscale 私有 DERP 中继解决手机 5G 打洞失败延迟高问题",
			CreatedAtMs: now.Add(-2 * time.Hour).UnixMilli(),
		},
	}
	rehash := ProactiveScoutProposal{
		ShouldSend: true,
		Bucket:     proactiveBucketSerendipity,
		TopicKey:   "vps-tailscale-derp-mesh-mobile",
		Angle:      "继续优化手机 5G 环境下 Tailscale VPS 私有 DERP 中继延迟高的问题",
	}
	if covered, _ := isProposalRecentlyCovered(hist, rehash, now, proactiveTopicCooldownDuration); !covered {
		t.Fatalf("expected same-day thematic rehash to be deduplicated")
	}
	distinct := ProactiveScoutProposal{
		ShouldSend: true,
		Bucket:     proactiveBucketCeoRadar,
		TopicKey:   "ios-refactor-phase4-perf",
		Angle:      "刚提交的 iOS 第四阶段重构移除了所有 AnyView 与 O(N^2) 渲染，建议补一轮真机滚动帧率压测",
	}
	if covered, matched := isProposalRecentlyCovered(hist, distinct, now, proactiveTopicCooldownDuration); covered {
		t.Fatalf("expected distinct fresh topic not to be deduplicated, matched=%q", matched)
	}

	// 3. Stale/superseded blockers (8-day-old TakeoverCard followed by newer user chat, 5-day-old session error)
	// MUST NOT leak into buildProactiveActionableSignals or BuildTeamIntelBrief.
	eightDaysAgo := now.Add(-8 * 24 * time.Hour).UnixMilli()
	fiveDaysAgo := now.Add(-5 * 24 * time.Hour).UnixMilli()
	st.MutateAndEmit("seedStaleSignals", func(d *store.DiskState) proto.DeltaPatch {
		d.BotConversations[2].Messages = []proto.BotChatBubble{
			{
				ID:           "ba_old_takeover",
				IsFromUser:   false,
				Text:         "已为你打开登录网页",
				TakeoverCard: &proto.BotTakeoverCard{ID: "tk_old", Title: "旧登录卡片", IsResolved: false},
				CreatedAtMs:  eightDaysAgo,
			},
			{
				ID:          "bu_newer_chat",
				IsFromUser:  true,
				Text:        "今天美股盘前为什么跌",
				CreatedAtMs: fiveDaysAgo,
			},
		}
		d.Sessions = append(d.Sessions, proto.ChatSession{
			ID:          "sess_old_err",
			Title:       "五天前报错会话",
			UpdatedAtMs: fiveDaysAgo,
			Messages: []proto.ChatMessage{
				{ID: "m_u", IsUser: true, Text: "跑个命令"},
				{ID: "m_a", IsUser: false, Text: "执行失败：agy exited: exit status 2"},
			},
		})
		return proto.DeltaPatch{}
	})
	snapStale := st.Snapshot()
	staleSignals := eng.buildProactiveActionableSignals(snapStale.Bots[0], snapStale, now)
	if strings.Contains(staleSignals, "旧登录卡片") || strings.Contains(staleSignals, "五天前报错会话") {
		t.Fatalf("stale/superseded cards and 5-day-old errors must be excluded from actionable signals, got:\n%s", staleSignals)
	}
	teamBrief := eng.BuildTeamIntelBrief(snapStale.Bots[0], snapStale, 2000)
	if strings.Contains(teamBrief, "旧登录卡片") {
		t.Fatalf("superseded 8-day-old TakeoverCard must not leak into BuildTeamIntelBrief, got:\n%s", teamBrief)
	}

	// 4. RecordProactiveConvRead clears stale "静默：侦察结果格式无法解析" status, resets check timers,
	// and mirrors ready status back to BotContact immediately.
	eng.proactiveMu.Lock()
	eng.saveProactiveStateLocked("bot_chief", ProactiveState{
		LastAutoCheckAtMs: now.Add(-2 * time.Minute).UnixMilli(),
		LastScoutRunAtMs:  now.Add(-2 * time.Minute).UnixMilli(),
		LastStatus:        "静默：侦察结果格式无法解析",
		PausedByBackoff:   true,
	})
	eng.proactiveMu.Unlock()
	eng.mirrorProactiveTelemetry("bot_chief", 0, 0, "静默：侦察结果格式无法解析")

	eng.RecordProactiveConvRead("bconv_chief_main")
	eng.proactiveMu.Lock()
	stRead := eng.loadProactiveStateLocked("bot_chief")
	eng.proactiveMu.Unlock()
	if stRead.LastStatus != proactiveReadyStatusText || stRead.LastAutoCheckAtMs != 0 || stRead.LastScoutRunAtMs != 0 || stRead.PausedByBackoff {
		t.Fatalf("expected RecordProactiveConvRead to clear parse-fail status and check timers, got %+v", stRead)
	}
	if got := st.Snapshot().Bots[0].ProactiveLastStatus; got != proactiveReadyStatusText {
		t.Fatalf("expected RecordProactiveConvRead to mirror ready status onto BotContact, got %q", got)
	}

	// 5. Transient failure uses fast 10m retry window instead of 25m silence backoff.
	qhOff := "OFF"
	if _, err := eng.UpdateBotProactiveConfig("bot_chief", ProactiveUpdatePatch{QuietHours: &qhOff}); err != nil {
		t.Fatalf("UpdateBotProactiveConfig(QuietHours=OFF): %v", err)
	}
	eng.mu.Lock()
	eng.startedAt = now.Add(-1 * time.Hour)
	eng.mu.Unlock()
	eng.proactiveMu.Lock()
	eng.saveProactiveStateLocked("bot_chief", ProactiveState{
		LastAutoCheckAtMs: now.Add(-16 * time.Minute).UnixMilli(),
		LastScoutRunAtMs:  now.Add(-12 * time.Minute).UnixMilli(),
		LastSentAtMs:      now.Add(-5 * time.Hour).UnixMilli(),
		LastStatus:        "静默：侦察结果格式无法解析",
	})
	_ = eng.saveProactiveHistoryLocked("bot_chief", nil)
	eng.proactiveMu.Unlock()

	retried := make(chan struct{}, 2)
	eng.SetProactiveRunnersForTest(
		func(ctx context.Context, bot proto.BotContact, cfg ProactiveConfig, allowedBuckets []string, teamBrief string, history []ProactiveHistoryEntry, force bool) (ProactiveScoutProposal, string, error) {
			if bot.ID == "bot_chief" {
				select {
				case retried <- struct{}{}:
				default:
				}
			}
			return ProactiveScoutProposal{ShouldSend: false, Reason: "test_retry_ok"}, "mock", nil
		},
		nil,
	)
	eng.tickBotProactivePulse(now.Add(-time.Minute), now, st.Snapshot())
	select {
	case <-retried:
	case <-time.After(2 * time.Second):
		t.Fatalf("expected transient parse failure to retry within 12m instead of waiting 25m")
	}
}

func TestReplyQuoteAndProactiveOutOfBandContextPropagation(t *testing.T) {
	st, eng := setupTeamAndProactiveEngine(t)
	snap := st.Snapshot()
	botByID := make(map[string]proto.BotContact, len(snap.Bots))
	for _, b := range snap.Bots {
		botByID[b.ID] = b
	}
	chief := botByID["bot_chief"]

	longOriginal := "第一部分：鉴权网关在并发重放时会触发版本号断档；第二部分：需要在 `internal/server/http.go` 第 412 行补齐幂等锁与滑动窗口校验，否则移动端偶发收不到完整回执。"
	proactiveBody := "我刚巡检仓库发现 `auth_refresh.go` 存在 token 提前 30 秒失效的竞态，建议顺手补一个原子续期锁。"
	chiefID := "bot_chief"
	conv := proto.BotConversation{
		ID:                "bconv_chief_main",
		BotID:             "bot_chief",
		Title:             "幕僚长",
		Kind:              "DISPATCHER",
		ProviderSessionID: "deea75f2-a4c6-43c5-b48c-9d24378f41fd",
		Messages: []proto.BotChatBubble{
			{
				ID:             "bu_1",
				IsFromUser:     true,
				Text:           "先帮我盘点下网关隐患",
				DeliveryStatus: "READ",
			},
			{
				ID:             "ba_long",
				IsFromUser:     false,
				SpeakerBotID:   &chiefID,
				Text:           longOriginal,
				DeliveryStatus: "REPLIED",
			},
			{
				ID:             "ba_pr_101",
				IsFromUser:     false,
				SpeakerBotID:   &chiefID,
				Text:           proactiveBody,
				DeliveryStatus: "REPLIED",
				ProactiveKind:  proactiveBucketCeoRadar,
				QuestionCard: &proto.BotQuestionCard{
					ID:       "qc_pr_101",
					Question: "要怎么处理这条隐患？",
					Options:  []string{"展开聊聊", "帮我推进", "以后少推这类"},
				},
			},
			{
				ID:             "bu_fw_1",
				IsFromUser:     true,
				Text:           "[聊天记录] 架构组讨论",
				DeliveryStatus: "READ",
				ForwardRecord: &proto.BotForwardRecord{
					Title: "架构组讨论",
					Lines: []string{"小狐狸：建议加上抖动退避", "老猫：同意，顺便补单测"},
				},
			},
		},
	}

	// 1. Long-press quote-reply resolves full 90+ rune original text (not just 16-char UI excerpt),
	//    and keeps turnPrompt == historyMsgs[last].Text so HTTP SSE drivers never duplicate user turn.
	shortQuote := &proto.BotReplyQuote{
		BubbleID:   "ba_long",
		SenderName: "幕僚长",
		Excerpt:    "第一部分：鉴权网关在并发…",
	}
	userQuoteBubble := proto.BotChatBubble{
		ID:             "bu_quote",
		IsFromUser:     true,
		Text:           "第二部分具体该怎么加锁？",
		DeliveryStatus: "SENT",
		ReplyQuote:     shortQuote,
	}
	convWithQuote := conv
	convWithQuote.Messages = append(append([]proto.BotChatBubble(nil), conv.Messages...), userQuoteBubble)

	turnPrompt := formatPromptWithReplyQuote(userQuoteBubble.Text, shortQuote, convWithQuote, convWithQuote.Messages, botByID)
	if !strings.Contains(turnPrompt, "[引用回复 幕僚长 的原文]") ||
		!strings.Contains(turnPrompt, "第 412 行补齐幂等锁与滑动窗口校验") ||
		!strings.HasSuffix(turnPrompt, "第二部分具体该怎么加锁？") {
		t.Fatalf("expected full original quoted text in turnPrompt, got:\n%s", turnPrompt)
	}
	histMsgs := buildBotTurnHistoryMessagesInConv(convWithQuote, convWithQuote.Messages, botByID)
	if len(histMsgs) == 0 || histMsgs[len(histMsgs)-1].Text != turnPrompt {
		t.Fatalf("expected last history message to match turnPrompt verbatim (prevents SSE duplication), got:\nlast=%q\nprompt=%q",
			histMsgs[len(histMsgs)-1].Text, turnPrompt)
	}
	// ForwardRecord and proactive QuestionCard must also be expanded in historyMsgs.
	var joinedHist strings.Builder
	for _, hm := range histMsgs {
		joinedHist.WriteString(hm.Text)
		joinedHist.WriteByte('\n')
	}
	if !strings.Contains(joinedHist.String(), "小狐狸：建议加上抖动退避") {
		t.Fatalf("expected ForwardRecord lines in history, got:\n%s", joinedHist.String())
	}
	if !strings.Contains(joinedHist.String(), "要怎么处理这条隐患？") {
		t.Fatalf("expected QuestionCard question in history, got:\n%s", joinedHist.String())
	}

	// 1b. Diff-file focus excerpt that isn't inside bubble.Text is preserved as [引用焦点：...].
	diffQuote := &proto.BotReplyQuote{
		BubbleID:   "ba_long",
		SenderName: "幕僚长",
		Excerpt:    "文件 internal/server/http.go (+14/-3)",
	}
	diffPrompt := formatPromptWithReplyQuote("这里删掉的 3 行是什么？", diffQuote, convWithQuote, convWithQuote.Messages, botByID)
	if !strings.Contains(diffPrompt, "[引用焦点：文件 internal/server/http.go (+14/-3)]") {
		t.Fatalf("expected diff focus tag in diffPrompt, got:\n%s", diffPrompt)
	}

	// 2. Direct reply after out-of-band proactive message + forwarded record on a resumed CLI session
	//    (ProviderSessionID != "") injects trailing out-of-band originals into modelPrompt.
	directUser := proto.BotChatBubble{
		ID:             "bu_direct",
		IsFromUser:     true,
		Text:           "好，帮我补上这个原子续期锁",
		DeliveryStatus: "SENT",
	}
	convDirect := conv
	convDirect.Messages = append(append([]proto.BotChatBubble(nil), conv.Messages...), directUser)
	resumedPrompt := formatResumedCLIOutOfBandContext(
		directUser.Text,
		nil,
		convDirect,
		convDirect.Messages,
		directUser.ID,
		"ba_next",
		chief,
		botByID,
	)
	if !strings.Contains(resumedPrompt, "auth_refresh.go") ||
		!strings.Contains(resumedPrompt, "要怎么处理这条隐患？") ||
		!strings.Contains(resumedPrompt, "小狐狸：建议加上抖动退避") ||
		strings.Contains(resumedPrompt, "第 412 行补齐幂等锁") {
		t.Fatalf("expected resumed CLI prompt to include only trailing out-of-band proactive/forwarded messages (not prior in-session ba_long), got:\n%s", resumedPrompt)
	}

	// 2b. Quoting the proactive message directly does not duplicate it twice in resumed CLI prompt.
	prQuote := &proto.BotReplyQuote{
		BubbleID:   "ba_pr_101",
		SenderName: "幕僚长",
		Excerpt:    "我刚巡检仓库发现…",
	}
	prTurnPrompt := formatPromptWithReplyQuote("展开聊聊具体竞态路径", prQuote, convDirect, convDirect.Messages, botByID)
	if !strings.Contains(prTurnPrompt, "（主动消息 · 全局雷达）") || !strings.Contains(prTurnPrompt, "auth_refresh.go") {
		t.Fatalf("expected proactive origin badge and full proactive body in prTurnPrompt, got:\n%s", prTurnPrompt)
	}
	prResumed := formatResumedCLIOutOfBandContext(prTurnPrompt, prQuote, convDirect, convDirect.Messages, directUser.ID, "ba_next", chief, botByID)
	if strings.Count(prResumed, "auth_refresh.go") != 1 {
		t.Fatalf("expected proactive body to appear exactly once when already quoted, count=%d:\n%s",
			strings.Count(prResumed, "auth_refresh.go"), prResumed)
	}

	// 3. AnswerQuestion on an earlier proactive message attaches ReplyQuote pointing to that exact
	//    proactive bubble, and targeted "以后少推这类" marks that specific proactive history entry negative.
	st.MutateAndEmit("seedProactiveBubbles", func(d *store.DiskState) proto.DeltaPatch {
		d.ProviderSubscriptions = nil // prevent external CLI spawn during unit test
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == "bconv_chief_main" {
				d.BotConversations[i].Messages = append(d.BotConversations[i].Messages,
					proto.BotChatBubble{
						ID:             "ba_pr_first",
						IsFromUser:     false,
						SpeakerBotID:   &chiefID,
						Text:           "第一条主动消息：Rust 编译缓存优化建议",
						DeliveryStatus: "REPLIED",
						ProactiveKind:  proactiveBucketSerendipity,
						QuestionCard: &proto.BotQuestionCard{
							ID:       "qc_first",
							Question: "感兴趣吗？",
							Options:  []string{"展开聊聊", "以后少推这类"},
						},
					},
					proto.BotChatBubble{
						ID:             "ba_pr_second",
						IsFromUser:     false,
						SpeakerBotID:   &chiefID,
						Text:           "第二条主动消息：Go 竞态检测报告",
						DeliveryStatus: "REPLIED",
						ProactiveKind:  proactiveBucketCeoRadar,
					},
				)
				cp := d.BotConversations[i]
				return proto.DeltaPatch{BotConv: &cp}
			}
		}
		return proto.DeltaPatch{}
	})
	nowMs := time.Now().UnixMilli()
	eng.proactiveMu.Lock()
	_ = eng.saveProactiveHistoryLocked("bot_chief", []ProactiveHistoryEntry{
		{ID: "h1", BubbleID: "ba_pr_first", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketSerendipity, TopicKey: "rust_cache_opt", CreatedAtMs: nowMs - 2000},
		{ID: "h2", BubbleID: "ba_pr_second", BotID: "bot_chief", ConvID: "bconv_chief_main", Kind: proactiveBucketCeoRadar, TopicKey: "go_race_report", CreatedAtMs: nowMs - 1000},
	})
	eng.proactiveMu.Unlock()

	if !eng.AnswerQuestion("bconv_chief_main", "ba_pr_first", "以后少推这类") {
		t.Fatalf("expected AnswerQuestion on ba_pr_first to succeed")
	}
	// Wait cleanly for the async turn (and RecordProactiveUserReply goroutine) to settle.
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		eng.mu.Lock()
		running := len(eng.activeBotRuns)
		eng.mu.Unlock()
		eng.proactiveMu.Lock()
		h := eng.loadProactiveHistoryLocked("bot_chief")
		fbDone := len(h) == 2 && h[0].Feedback == "negative"
		eng.proactiveMu.Unlock()
		if running == 0 && fbDone {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	eng.StopBotRun("bconv_chief_main")

	var userAnswerBubble *proto.BotChatBubble
	for _, c := range st.Snapshot().BotConversations {
		if c.ID == "bconv_chief_main" {
			for i := len(c.Messages) - 1; i >= 0; i-- {
				if c.Messages[i].IsFromUser && c.Messages[i].ReplyQuote != nil {
					cp := c.Messages[i]
					userAnswerBubble = &cp
					break
				}
			}
		}
	}
	if userAnswerBubble == nil || userAnswerBubble.ReplyQuote.BubbleID != "ba_pr_first" {
		t.Fatalf("expected AnswerQuestion user bubble to carry ReplyQuote->ba_pr_first, got %+v", userAnswerBubble)
	}
	eng.proactiveMu.Lock()
	finalHist := eng.loadProactiveHistoryLocked("bot_chief")
	eng.proactiveMu.Unlock()
	if len(finalHist) != 2 || finalHist[0].Feedback != "negative" || finalHist[1].Feedback != "" {
		t.Fatalf("expected quoted ba_pr_first (not ba_pr_second) marked negative, got %+v", finalHist)
	}

	// 4. Exact 510.jpg regression: proactive card -> user choice -> hung REPLYING / FAILED bubble -> "[引导当前任务] ?"
	//    must NOT stop backward scan at hung/failed bubble, and stripMiloRefContext must clean client envelopes.
	cleanSteer, emb := stripMiloRefContext("[引导当前任务] <milo_ref_context>\n[引用回复]\n> 原文\n</milo_ref_context>\n?")
	if cleanSteer != "[引导当前任务] ?" || !strings.Contains(emb, "原文") {
		t.Fatalf("stripMiloRefContext steer failed: clean=%q emb=%q", cleanSteer, emb)
	}
	hungConv := proto.BotConversation{
		ID:                "bconv_mail_admin",
		BotID:             "bot_chief",
		Title:             "邮箱管理员",
		Kind:              "DIRECT",
		ProviderSessionID: "deea75f2-a4c6-43c5-b48c-9d24378f41fd",
		Messages: []proto.BotChatBubble{
			{ID: "ba_old_done", IsFromUser: false, Text: "ZA Bank：2026-12-19 01:11 资金记录", DeliveryStatus: "REPLIED"},
			{
				ID:             "ba_pr_mail",
				IsFromUser:     false,
				Text:           "检测到 3 条续费提醒账单配置异常，可一键修正。",
				DeliveryStatus: "REPLIED",
				ProactiveKind:  proactiveBucketCeoRadar,
				QuestionCard: &proto.BotQuestionCard{
					ID:       "qc_mail",
					Question: "如何处理？",
					Options:  []string{"直接帮我改", "直接全部改好"},
				},
			},
			{
				ID:             "bu_pick",
				IsFromUser:     true,
				Text:           "我确认选择：「直接全部改好」，请按此方案继续推进。",
				DeliveryStatus: "READ",
				ReplyQuote: &proto.BotReplyQuote{
					BubbleID:   "ba_pr_mail",
					SenderName: "邮箱管理员",
					Excerpt:    "检测到 3 条续费提醒…",
				},
			},
			{
				ID:             "ba_hung",
				IsFromUser:     false,
				Text:           "",
				ActivityLabel:  "正在梳理思路…",
				DeliveryStatus: "REPLYING",
			},
			{
				ID:             "bu_steer",
				IsFromUser:     true,
				Text:           "[引导当前任务] ?",
				DeliveryStatus: "SENT",
			},
		},
	}
	bridged := formatResumedCLIOutOfBandContext(
		"[引导当前任务] ?",
		nil,
		hungConv,
		hungConv.Messages,
		"bu_steer",
		"ba_steer_reply",
		chief,
		botByID,
	)
	if !strings.Contains(bridged, "检测到 3 条续费提醒账单配置异常") ||
		!strings.Contains(bridged, "直接全部改好") ||
		strings.Contains(bridged, "ZA Bank") {
		t.Fatalf("expected hung turn + proactive card bridged cleanly without replaying old REPLIED history, got:\n%s", bridged)
	}
}
