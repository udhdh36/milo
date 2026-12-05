package orchestrator

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestLocalizedEffortLabel(t *testing.T) {
	cases := []struct {
		effort   string
		provider string
		want     string
	}{
		{"NONE", "ChatGPT", "无思考"},
		{"MINIMAL", "Antigravity", "极简"},
		{"LOW", "DeepSeek", "低"},
		{"MEDIUM", "ChatGPT", "中"},
		{"medium", "ChatGPT", "中"},
		{"HIGH", "Claude", "高"},
		{"XHIGH", "ChatGPT", "超高"},
		{"XHIGH", "Antigravity", "超高"},
		{"MAX", "Claude", "最高"},
		{"ULTRA", "ChatGPT", "极限"},
		{"中", "ChatGPT", "中"},
		{"", "ChatGPT", "高"},
	}
	for _, tc := range cases {
		if got := LocalizedEffortLabel(tc.effort, tc.provider); got != tc.want {
			t.Errorf("LocalizedEffortLabel(%q, %q) = %q, want %q", tc.effort, tc.provider, got, tc.want)
		}
	}
}

func TestReconcileDiskModelsNormalizesRawEffort(t *testing.T) {
	rawEff := "MEDIUM"
	rawTag := "ChatGPT · GPT-6.2-Sol · 思考:MEDIUM"
	xhighEff := "XHIGH"
	d := &store.DiskState{
		ProviderSubscriptions: []proto.ProviderSubscription{
			{Provider: "ChatGPT", Installed: true, IsEnabled: true},
			{Provider: "Antigravity", Installed: true, IsEnabled: true},
		},
		ModelCatalog: []proto.ModelOption{
			{Provider: "ChatGPT", Slug: "gpt-6.2-sol", Name: "GPT-6.2-Sol", SupportedEfforts: []string{"LOW", "MEDIUM", "HIGH", "XHIGH", "MAX", "ULTRA"}, DefaultEffort: "LOW"},
			{Provider: "Antigravity", Slug: "gemini-4-neon", Name: "Gemini 4 Neon", SupportedEfforts: []string{"LOW", "MEDIUM", "HIGH", "XHIGH"}, DefaultEffort: "HIGH"},
			{Provider: "Antigravity", Slug: "gemini-pro-orchestrator", Name: "Orchestrator (Carbon)", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
		},
		Sessions: []proto.ChatSession{
			{
				ID:              "sess_home",
				ProviderName:    "ChatGPT",
				ModelName:       "GPT-6.2-Sol",
				ReasoningEffort: "MEDIUM",
				Messages: []proto.ChatMessage{
					{ID: "u1", IsUser: true, Text: "hi"},
					{
						ID:          "a1",
						IsUser:      false,
						Text:        "hello",
						EffortLabel: &rawEff,
						ModelTag:    &rawTag,
					},
					{
						ID:          "a2",
						IsUser:      false,
						Text:        "deep",
						EffortLabel: &xhighEff,
					},
				},
			},
			{
				ID:              "sess_agy_legacy",
				ProviderName:    "Antigravity",
				ModelName:       "Gemini 4 Neon (Low)",
				ReasoningEffort: "HIGH",
			},
			{
				ID:              "sess_agy_orch",
				ProviderName:    "Antigravity",
				ModelName:       "Orchestrator (Carbon)",
				ReasoningEffort: "HIGH",
			},
		},
	}

	changed := reconcileDiskModels(d)
	if len(changed) != 3 {
		t.Fatalf("expected 3 changed sessions, got %d", len(changed))
	}
	if got := *d.Sessions[0].Messages[1].EffortLabel; got != "中" {
		t.Fatalf("expected localized effortLabel '中', got %q", got)
	}
	if got := *d.Sessions[0].Messages[1].ModelTag; got != "ChatGPT · GPT-6.2-Sol · 思考:中" {
		t.Fatalf("expected localized modelTag, got %q", got)
	}
	if got := *d.Sessions[0].Messages[2].EffortLabel; got != "超高" {
		t.Fatalf("expected XHIGH -> '超高', got %q", got)
	}
	if d.Sessions[1].ModelName != "Gemini 4 Neon" || d.Sessions[1].ReasoningEffort != "LOW" {
		t.Fatalf("expected legacy AGY migration to base Gemini 4 Neon / LOW, got %q / %q", d.Sessions[1].ModelName, d.Sessions[1].ReasoningEffort)
	}
	if d.Sessions[2].ReasoningEffort != "NONE" {
		t.Fatalf("expected Orchestrator fixed effort coerced to NONE, got %q", d.Sessions[2].ReasoningEffort)
	}

	// Idempotent on second run
	if again := reconcileDiskModels(d); len(again) != 0 {
		t.Fatalf("expected idempotent 0 changed sessions on second pass, got %d", len(again))
	}
}

func TestMidTurnSendModeQueueSteerAndProcessSteps(t *testing.T) {
	if got := resolveChatMidTurnBehavior(true, "auto", "", "QUEUE"); got != "queue" {
		t.Fatalf("expected auto + QUEUE -> queue, got %q", got)
	}
	if got := resolveChatMidTurnBehavior(true, "auto", "", "STEER"); got != "steer" {
		t.Fatalf("expected auto + STEER -> steer, got %q", got)
	}
	if got := resolveChatMidTurnBehavior(true, "", "queue", "STEER"); got != "queue" {
		t.Fatalf("expected explicit mode=queue override -> queue, got %q", got)
	}

	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.FlushNow()
	eng := New(st)
	defer eng.Stop()

	st.MutateAndEmit("init", func(d *store.DiskState) proto.DeltaPatch {
		d.Settings.MidTurnSendMode = "QUEUE"
		d.Sessions = append(d.Sessions, proto.ChatSession{
			ID:        "sess_busy",
			Title:     "Busy",
			IsRunning: true,
			Messages: []proto.ChatMessage{
				{ID: "u1", IsUser: true, Text: "first task"},
				{ID: "a1", IsUser: false, Text: ""},
			},
		})
		return proto.DeltaPatch{}
	})

	// Upsert step on running assistant message
	emitSessionProcessStep(st, "sess_busy", "a1", proto.BotProcessStep{
		UID: "st1", Title: "调用工具 · Bash", Command: "ls", DurationLabel: "运行中",
	})
	emitSessionProcessStep(st, "sess_busy", "a1", proto.BotProcessStep{
		UID: "st1", DurationLabel: "已完成", OutputLog: "go.mod",
	})

	// Even with non-empty AssistantMsgID, auto + MidTurnSendMode=QUEUE must enqueue instead of interrupting
	updated, retAsst := eng.SendChat(context.Background(), ChatSendParams{
		SessionID:      "sess_busy",
		Text:           "queued follow-up",
		AssistantMsgID: "a_client_ignored",
		Behavior:       "auto",
	})
	if retAsst != "" || len(updated.QueuedPrompts) != 1 || updated.QueuedPrompts[0].Text != "queued follow-up" {
		t.Fatalf("expected queued follow-up, got retAsst=%q queued=%+v", retAsst, updated.QueuedPrompts)
	}

	// Second queued prompt, then remove the first
	updated2, _ := eng.SendChat(context.Background(), ChatSendParams{
		SessionID: "sess_busy",
		Text:      "second queued",
		Behavior:  "queue",
	})
	if len(updated2.QueuedPrompts) != 2 {
		t.Fatalf("expected 2 queued prompts, got %d", len(updated2.QueuedPrompts))
	}
	if !eng.RemoveChatQueuedPrompt("sess_busy", updated2.QueuedPrompts[0].ID) {
		t.Fatal("expected RemoveChatQueuedPrompt to succeed")
	}

	// Promote remaining queued prompt to steer: removes from queue, marks empty previous assistant msg, appends [引导当前方向]
	sessSteered, steeredAsst, ok := eng.PromoteChatQueueToSteer(context.Background(), "sess_busy", updated2.QueuedPrompts[1].ID)
	eng.StopChat("sess_busy")
	if !ok || steeredAsst == "" || len(sessSteered.QueuedPrompts) != 0 {
		t.Fatalf("expected promoted steer run, got ok=%v asst=%q queued=%d", ok, steeredAsst, len(sessSteered.QueuedPrompts))
	}
	snap := st.Snapshot()
	var busySess *proto.ChatSession
	for i := range snap.Sessions {
		if snap.Sessions[i].ID == "sess_busy" {
			busySess = &snap.Sessions[i]
			break
		}
	}
	if busySess == nil || len(busySess.Messages) < 4 {
		t.Fatalf("expected updated messages on sess_busy, got %+v", busySess)
	}
	if len(busySess.Messages[1].ProcessSteps) != 1 || busySess.Messages[1].ProcessSteps[0].DurationLabel != "已完成" {
		t.Fatalf("expected upserted step on a1, got %+v", busySess.Messages[1].ProcessSteps)
	}
	if !strings.Contains(busySess.Messages[1].Text, "已根据新引导切换执行方向") {
		t.Fatalf("expected transition note on superseded empty assistant msg, got %q", busySess.Messages[1].Text)
	}
	if !strings.HasPrefix(busySess.Messages[2].Text, "[引导当前方向] ") {
		t.Fatalf("expected steer prefix on promoted user message, got %q", busySess.Messages[2].Text)
	}
}

func TestLegacyMultiAgentGatingIgnoresKeywordForceFlagAndGuardsPrompt(t *testing.T) {
	baseSess := proto.ChatSession{
		ID:             "sess_essay",
		MultiAgentMode: false,
	}

	// 1. Legacy Android client sends session.multiAgentMode=false with forceMultiAgent=true due to keyword regex.
	//    Daemon MUST NOT hijack the turn into the hardcoded 3-agent swarm.
	legacyClientSess := baseSess
	if shouldInvokeLegacyMultiAgent(baseSess, ChatSendParams{
		SessionID:       baseSess.ID,
		Session:         &legacyClientSess,
		Text:            "这是我的一篇想法，讨论团队协同、并行分工和多模型演进，请不要开多agent直接聊聊",
		ForceMultiAgent: true,
	}, "这是我的一篇想法") {
		t.Fatal("expected legacy forceMultiAgent=true to be ignored when session.multiAgentMode=false")
	}

	// 2. Explicit session toggle (multiAgentMode=true) MUST enable multi-agent mode.
	explicitOnSess := baseSess
	explicitOnSess.MultiAgentMode = true
	if !shouldInvokeLegacyMultiAgent(baseSess, ChatSendParams{
		SessionID:       baseSess.ID,
		Session:         &explicitOnSess,
		Text:            "排查架构问题",
		ForceMultiAgent: true,
	}, "排查架构问题") {
		t.Fatal("expected explicit session.multiAgentMode=true to enable multi-agent mode")
	}

	// 3. Automated wakeup summary / SuppressMultiAgent MUST NEVER re-trigger multi-agent even if session toggle is on.
	if shouldInvokeLegacyMultiAgent(explicitOnSess, ChatSendParams{
		SessionID:          explicitOnSess.ID,
		Text:               "🔔 后台子代理已完成（2/2），请汇总",
		SuppressMultiAgent: true,
	}, "🔔 后台子代理已完成（2/2），请汇总") {
		t.Fatal("expected wakeup/suppressed turn not to re-trigger legacy multi-agent")
	}

	// 4. Child subagent sessions MUST NEVER spawn nested legacy multi-agent swarms.
	pid := "sess_parent"
	childSess := explicitOnSess
	childSess.ParentSessionID = &pid
	if shouldInvokeLegacyMultiAgent(childSess, ChatSendParams{
		SessionID:       childSess.ID,
		Session:         &childSess,
		ForceMultiAgent: true,
	}, "继续") {
		t.Fatal("expected child subagent never to trigger legacy multi-agent")
	}

	// 5. CLI / direct RPC without session payload still honors explicit ForceMultiAgent.
	if !shouldInvokeLegacyMultiAgent(baseSess, ChatSendParams{
		SessionID:       baseSess.ID,
		ForceMultiAgent: true,
	}, "显式 CLI 触发") {
		t.Fatal("expected direct RPC without session payload to honor explicit ForceMultiAgent")
	}

	// 6. Verify root system prompt contains explicit restraint guardrails against auto-triggering subagents on essays/ideas.
	st, err := store.New(t.TempDir(), 18789, "")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	defer st.FlushNow()
	eng := New(st)
	defer eng.Stop()
	eng.SetMiloCLIBin("/usr/local/bin/milo")
	rootMCP := eng.miloMCPConfigForSession(baseSess)
	if rootMCP == nil {
		t.Fatal("expected rootMCP to be non-nil for root session")
	}
	sysPrompt := eng.buildChatSystemPrompt(baseSess, "", nil, rootMCP)
	for _, want := range []string{"触发边界", "严禁擅自拉起子代理", "一律由你单模型直接回复"} {
		if !strings.Contains(sysPrompt, want) {
			t.Fatalf("expected system prompt to contain guardrail %q, got:\n%s", want, sysPrompt)
		}
	}
}

func TestStandaloneSessionWorkdirIsolatedFromBotWorkspace(t *testing.T) {
	dataDir := t.TempDir()
	sharedWorkspace := t.TempDir()
	// Simulate a Bot's scripts & memory sitting under DefaultProjectsRootPath (~/Workspace).
	botProjectDir := filepath.Join(sharedWorkspace, "new-app-ai")
	if err := os.MkdirAll(botProjectDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(botProjectDir, "colab_grabber.py"), []byte("# colab bot script"), 0o644); err != nil {
		t.Fatal(err)
	}

	st, err := store.New(dataDir, 18790, "")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	defer st.FlushNow()
	eng := New(st)
	defer eng.Stop()

	settings := proto.ExecutionSettings{
		DefaultProjectsRootPath:   sharedWorkspace,
		DefaultWorkspaceIsolation: "LOCAL",
	}

	// Standalone chat (no projectId / projPath) MUST resolve to an isolated empty scratch dir
	// under dataDir/standalone_workspaces/<sessionId>, NOT sharedWorkspace.
	parentSess := proto.ChatSession{ID: "sess_video_style"}
	parentDir, wtBr := eng.resolveSessionWorkdir(context.Background(), parentSess, "", "LOCAL", "", settings)
	if wtBr != "" {
		t.Fatalf("expected empty worktree branch for standalone session, got %q", wtBr)
	}
	if parentDir == sharedWorkspace || strings.HasPrefix(parentDir, sharedWorkspace+string(filepath.Separator)) {
		t.Fatalf("standalone session workdir leaked into shared workspace: %q", parentDir)
	}
	wantParentDir := filepath.Join(dataDir, "standalone_workspaces", "sess_video_style")
	if parentDir != wantParentDir {
		t.Fatalf("expected standalone workdir %q, got %q", wantParentDir, parentDir)
	}
	entries, err := os.ReadDir(parentDir)
	if err != nil {
		t.Fatalf("read standalone workdir: %v", err)
	}
	if len(entries) != 0 {
		t.Fatalf("expected clean empty standalone workdir, got %d entries", len(entries))
	}

	// Child subagent of that standalone session MUST share the parent's isolated scratch dir.
	pid := parentSess.ID
	childSess := proto.ChatSession{ID: "sa_child_1", ParentSessionID: &pid}
	childDir, _ := eng.resolveSessionWorkdir(context.Background(), childSess, "", "LOCAL", "", settings)
	if childDir != parentDir {
		t.Fatalf("expected child subagent to share parent standalone dir %q, got %q", parentDir, childDir)
	}

	// A different standalone session MUST get its own separate scratch dir.
	otherSess := proto.ChatSession{ID: "sess_other"}
	otherDir, _ := eng.resolveSessionWorkdir(context.Background(), otherSess, "", "LOCAL", "", settings)
	if otherDir == parentDir {
		t.Fatalf("expected distinct standalone sessions to use distinct scratch dirs, both got %q", otherDir)
	}

	// A project-bound session MUST still resolve to its project workspace.
	projID := "proj_code"
	projSess := proto.ChatSession{ID: "sess_proj", ProjectID: &projID}
	gotProjDir, _ := eng.resolveSessionWorkdir(context.Background(), projSess, botProjectDir, "LOCAL", "", settings)
	if gotProjDir != botProjectDir {
		t.Fatalf("expected project session workdir %q, got %q", botProjectDir, gotProjDir)
	}
}

func TestMultiAgentPriorHistoryAndNonProjectPrompts(t *testing.T) {
	msgs := []proto.ChatMessage{
		{ID: "u1", IsUser: true, Text: "这种视频是什么风格"},
		{ID: "a1", IsUser: false, Text: "这是实景微缩 CG + 潮玩风格"},
		{ID: "u2", IsUser: true, Text: "AI正在重新定义一个人“会什么”"},
		{ID: "a2", IsUser: false, Text: "_（已根据新引导切换执行方向）_"},
		{ID: "u3", IsUser: true, Text: "[引导当前方向] 重点讲画面和音乐"},
		{ID: "a3", IsUser: false, Text: ""},
	}
	prior := buildMultiAgentPriorHistory(msgs, "a3", "[引导当前方向] 重点讲画面和音乐")
	if len(prior) != 3 {
		t.Fatalf("expected 3 prior history entries (excluding steer placeholder & trailing current goal), got %d: %+v", len(prior), prior)
	}
	if prior[0].Text != "这种视频是什么风格" || prior[2].Text != "AI正在重新定义一个人“会什么”" {
		t.Fatalf("unexpected prior history contents: %+v", prior)
	}

	// Standalone non-project multi-agent specs must NOT use engineering/repo prompts or worktrees.
	standaloneSpecs := buildMultiAgentSpecs(
		proto.ChatSession{ID: "sess_video", Permission: "FULL_ACCESS"},
		"",
		"[引导当前方向] 重点讲画面和音乐",
		"Claude", "Claude Opus 5.5",
		"ChatGPT", "GPT-6.2-Sol",
		"Antigravity", "Gemini 4 Neon",
	)
	if len(standaloneSpecs) != 3 {
		t.Fatalf("expected 3 specs, got %d", len(standaloneSpecs))
	}
	for i, sp := range standaloneSpecs {
		if sp.useWT {
			t.Fatalf("standalone spec %d must not request git worktree", i)
		}
		if strings.Contains(sp.prompt, "工程结构") || strings.Contains(sp.prompt, "关键改动点") {
			t.Fatalf("standalone spec %d leaked software engineering prompt: %q", i, sp.prompt)
		}
		if !strings.Contains(sp.systemPrompt, "严禁扫描本地目录") || !strings.Contains(sp.prompt, "前序对话上下文") {
			t.Fatalf("standalone spec %d missing context/isolation guardrails: sys=%q prompt=%q", i, sp.systemPrompt, sp.prompt)
		}
	}

	// Code-project multi-agent specs keep worktree on worker 2 and include prior context grounding.
	projID := "proj_1"
	projSpecs := buildMultiAgentSpecs(
		proto.ChatSession{ID: "sess_code", ProjectID: &projID, Permission: "AUTO_EDIT"},
		"/tmp/repo",
		"修复登录超时",
		"Claude", "Claude Opus 5.5",
		"ChatGPT", "GPT-6.2-Sol",
		"Antigravity", "Gemini 4 Neon",
	)
	if !projSpecs[1].useWT {
		t.Fatal("expected code-project implementation worker to keep useWT=true")
	}
	for i, sp := range projSpecs {
		if !strings.Contains(sp.prompt, "前序对话上下文") || !strings.Contains(sp.systemPrompt, "其他助手/Bot") {
			t.Fatalf("project spec %d missing context/bot-isolation guardrail", i)
		}
	}
}

type captureTurnPhaseSub struct {
	mu   sync.Mutex
	msgs [][]byte
}

func (c *captureTurnPhaseSub) SendBytes(b []byte) {
	c.mu.Lock()
	defer c.mu.Unlock()
	cp := make([]byte, len(b))
	copy(cp, b)
	c.msgs = append(c.msgs, cp)
}

func TestEmitModelConnectedBroadcastsTurnPhaseWithoutBumpingRev(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	sub := &captureTurnPhaseSub{}
	st.AddSubscriber(sub)
	defer st.RemoveSubscriber(sub)

	revBefore := st.Snapshot().Rev
	emitSessionModelConnected(st, "sess_1", "a_msg_1")
	topic := "topic_1"
	side := "side_1"
	emitBotModelConnected(st, "bconv_1", &topic, &side, "bb_9")

	if revAfter := st.Snapshot().Rev; revAfter != revBefore {
		t.Fatalf("turn.phase must be transient and not bump rev: before=%d after=%d", revBefore, revAfter)
	}

	sub.mu.Lock()
	defer sub.mu.Unlock()
	if len(sub.msgs) != 2 {
		t.Fatalf("expected 2 broadcast envelopes, got %d", len(sub.msgs))
	}

	var env1, env2 proto.RpcEnvelope
	if err := json.Unmarshal(sub.msgs[0], &env1); err != nil {
		t.Fatalf("unmarshal session turn.phase: %v", err)
	}
	if env1.Type != proto.EventTurnPhase || env1.TurnPhase == nil ||
		env1.TurnPhase.TargetType != "session" || env1.TurnPhase.Phase != "connected" ||
		env1.TurnPhase.SessionID != "sess_1" || env1.TurnPhase.MessageID != "a_msg_1" {
		t.Fatalf("unexpected session turn.phase envelope: %+v", env1)
	}

	if err := json.Unmarshal(sub.msgs[1], &env2); err != nil {
		t.Fatalf("unmarshal bot turn.phase: %v", err)
	}
	if env2.Type != proto.EventTurnPhase || env2.TurnPhase == nil ||
		env2.TurnPhase.TargetType != "bot" || env2.TurnPhase.Phase != "connected" ||
		env2.TurnPhase.BotConvID != "bconv_1" || env2.TurnPhase.TopicID != "topic_1" ||
		env2.TurnPhase.SideChatID != "side_1" || env2.TurnPhase.BubbleID != "bb_9" {
		t.Fatalf("unexpected bot turn.phase envelope: %+v", env2)
	}
}
