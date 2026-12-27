package orchestrator

import (
	"context"
	"encoding/base64"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func TestBotBackendMessageSeqAndBotRunStateSync(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_seq"
	convID := "bconv_seq"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{ID: botID, Name: "小序", Model: "Claude Sonnet 4.6", ProviderName: "Claude", RunState: "IDLE"}}
		d.BotConversations = []proto.BotConversation{{
			ID:         convID,
			BotID:      botID,
			Kind:       "DIRECT",
			RunState:   "IDLE",
			MessageSeq: 1,
			Messages: []proto.BotChatBubble{
				{
					ID:             "ba_q",
					IsFromUser:     false,
					Text:           "请选择方案",
					DeliveryStatus: "REPLIED",
					QuestionCard: &proto.BotQuestionCard{
						ID:       "qc_1",
						Question: "选哪一个？",
						Options:  []string{"方案A", "方案B"},
					},
				},
				{
					ID:             "ba_tk",
					IsFromUser:     false,
					Text:           "请登录",
					DeliveryStatus: "REPLIED",
					TakeoverCard: &proto.BotTakeoverCard{
						ID:     "tc_1",
						Title:  "登录确认",
						Kind:   "BROWSER",
						Detail: "登录页面",
					},
				},
			},
		}}
		return proto.DeltaPatch{}
	})

	getSeq := func() int64 {
		for _, c := range st.Snapshot().BotConversations {
			if c.ID == convID {
				return c.MessageSeq
			}
		}
		return -1
	}
	getBotRunState := func() string {
		for _, b := range st.Snapshot().Bots {
			if b.ID == botID {
				return b.RunState
			}
		}
		return ""
	}

	// 1. ToggleBotBubbleReaction bumps MessageSeq.
	s0 := getSeq()
	if _, ok := eng.ToggleBotBubbleReaction(convID, "ba_q", "👍", nil, nil); !ok {
		t.Fatalf("ToggleBotBubbleReaction failed")
	}
	if s1 := getSeq(); s1 <= s0 {
		t.Fatalf("ToggleBotBubbleReaction did not bump MessageSeq: before=%d after=%d", s0, s1)
	}

	// 2. DismissTakeover bumps MessageSeq and clears TAKEOVER_REQUIRED.
	st.UpdateNoEmit(func(d *store.DiskState) {
		d.BotConversations[0].RunState = "TAKEOVER_REQUIRED"
	})
	sBefore := getSeq()
	if !eng.DismissTakeover(convID, "ba_tk") {
		t.Fatalf("DismissTakeover failed")
	}
	if sAfter := getSeq(); sAfter <= sBefore {
		t.Fatalf("DismissTakeover did not bump MessageSeq: before=%d after=%d", sBefore, sAfter)
	}
	if getBotRunState() != "IDLE" {
		t.Fatalf("expected bot RunState=IDLE after DismissTakeover, got %q", getBotRunState())
	}

	// 3. AnswerQuestion bumps MessageSeq and rejects duplicate second answer (idempotent).
	st.UpdateNoEmit(func(d *store.DiskState) {
		d.BotConversations[0].RunState = "QUESTION_PENDING"
	})
	sBefore = getSeq()
	if !eng.AnswerQuestion(convID, "ba_q", "方案A") {
		t.Fatalf("AnswerQuestion failed")
	}
	eng.StopBotRun(convID)
	if sAfter := getSeq(); sAfter <= sBefore {
		t.Fatalf("AnswerQuestion did not bump MessageSeq: before=%d after=%d", sBefore, sAfter)
	}
	if eng.AnswerQuestion(convID, "ba_q", "方案B") {
		t.Fatalf("expected duplicate AnswerQuestion to return false")
	}
	if eng.AnswerQuestion(convID, "nonexistent_bubble", "方案A") {
		t.Fatalf("expected AnswerQuestion on missing bubble to return false")
	}

	// 4. SendBotMessage (active) + queued SendBotMessage + StopBotRun all bump MessageSeq and sync Bot.RunState.
	sBefore = getSeq()
	convSent, _ := eng.SendBotMessage(context.Background(), BotSendParams{
		ConversationID: convID,
		Text:           "第一个任务",
		UserBubbleID:   "bu_1",
		BotBubbleID:    "ba_1",
	})
	if convSent.MessageSeq <= sBefore {
		t.Fatalf("active SendBotMessage did not bump MessageSeq: before=%d after=%d", sBefore, convSent.MessageSeq)
	}
	if getBotRunState() != "RUNNING" {
		t.Fatalf("expected BotContact.RunState=RUNNING during active turn, got %q", getBotRunState())
	}

	sBefore = getSeq()
	convQueued, qBid := eng.SendBotMessage(context.Background(), BotSendParams{
		ConversationID: convID,
		Text:           "第二个排队任务",
		UserBubbleID:   "bu_2",
	})
	if qBid != "" || convQueued.MessageSeq <= sBefore {
		t.Fatalf("queued SendBotMessage did not bump MessageSeq: bid=%q before=%d after=%d", qBid, sBefore, convQueued.MessageSeq)
	}

	sBefore = getSeq()
	eng.StopBotRun(convID)
	if sAfter := getSeq(); sAfter <= sBefore {
		t.Fatalf("StopBotRun did not bump MessageSeq: before=%d after=%d", sBefore, sAfter)
	}
	if getBotRunState() != "IDLE" {
		t.Fatalf("expected BotContact.RunState=IDLE after StopBotRun, got %q", getBotRunState())
	}

	// 5. PushProactiveBrowserTakeoverCard bumps MessageSeq, OrderSeq, and uses unique IDs.
	sBefore = getSeq()
	b1, err := eng.PushProactiveBrowserTakeoverCard(context.Background(), convID, "", "测试卡片1", "说明1")
	if err != nil {
		t.Fatalf("PushProactiveBrowserTakeoverCard #1: %v", err)
	}
	b2, err := eng.PushProactiveBrowserTakeoverCard(context.Background(), convID, "", "测试卡片2", "说明2")
	if err != nil {
		t.Fatalf("PushProactiveBrowserTakeoverCard #2: %v", err)
	}
	if b1.ID == b2.ID || b1.TakeoverCard.ID == b2.TakeoverCard.ID {
		t.Fatalf("expected unique bubble/card IDs, got b1=%s/%s b2=%s/%s", b1.ID, b1.TakeoverCard.ID, b2.ID, b2.TakeoverCard.ID)
	}
	if sAfter := getSeq(); sAfter < sBefore+2 {
		t.Fatalf("PushProactiveBrowserTakeoverCard did not bump MessageSeq twice: before=%d after=%d", sBefore, sAfter)
	}
}

func TestBotToolsPermissionNormalizationPluginsAllowedToolsAndDynamicApproval(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_perm"
	convID := "bconv_perm"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Plugins = []proto.PluginItem{
			{ID: "pl_memory", IsEnabled: false},
			{ID: "pl_browser", IsEnabled: true},
			{ID: "pl_bot_schedule", IsEnabled: true},
			{ID: "pl_mcp", IsEnabled: true},
		}
		d.Bots = []proto.BotContact{{ID: botID, Name: "守卫", Permission: "approval"}}
		d.BotConversations = []proto.BotConversation{{
			ID:       convID,
			BotID:    botID,
			Kind:     "DIRECT",
			RunState: "RUNNING",
			Messages: []proto.BotChatBubble{
				{ID: "ba_live", IsFromUser: false, DeliveryStatus: "REPLYING", SpeakerBotID: &botID},
			},
		}}
		return proto.DeltaPatch{}
	})
	snap := st.Snapshot()

	// 1. Lowercase permission "read_only" normalized properly in clampPermissionCeiling & ExecuteBotTool.
	if got := clampPermissionCeiling("full_access", "read_only"); got != "READ_ONLY" {
		t.Fatalf("expected clampPermissionCeiling -> READ_ONLY, got %q", got)
	}
	if got := clampPermissionCeiling("approval", "full_access"); got != "APPROVAL" {
		t.Fatalf("expected clampPermissionCeiling -> APPROVAL, got %q", got)
	}

	// 2. Disabled plugin pl_memory is enforced directly inside ExecuteBotTool.
	tctx := BotToolContext{
		Bot:        snap.Bots[0],
		Conv:       snap.BotConversations[0],
		BubbleID:   "ba_live",
		Permission: "full_access",
		Plugins:    snap.Plugins,
	}
	outMem, stepMem, handled := eng.ExecuteBotTool(context.Background(), tctx, "memory_search", `{"query":"test"}`)
	if !handled || !stepMem.IsWarning || !strings.Contains(outMem, "pl_memory") {
		t.Fatalf("expected disabled plugin pl_memory to reject memory_search, handled=%v step=%+v out=%q", handled, stepMem, outMem)
	}

	// 3. AllowedTools whitelist is enforced in both BuildBotToolSpecs and ExecuteBotTool.
	tctxWhitelist := tctx
	tctxWhitelist.AllowedTools = []string{"list_models"}
	specs, _ := eng.BuildBotToolSpecs(tctxWhitelist)
	if len(specs) != 1 || specs[0].Name != "list_models" {
		t.Fatalf("expected AllowedTools to limit BuildBotToolSpecs to [list_models], got %+v", specs)
	}
	outBlock, stepBlock, handled := eng.ExecuteBotTool(context.Background(), tctxWhitelist, "web_search", `{"query":"go"}`)
	if !handled || !stepBlock.IsWarning || !strings.Contains(outBlock, "未开放工具") {
		t.Fatalf("expected AllowedTools to block web_search, handled=%v step=%+v out=%q", handled, stepBlock, outBlock)
	}

	// 4. APPROVAL mode (even with ViaMCP=false, HTTP API path!) prompts & blocks on dynamic-mutating
	// http_request POST and browser_act click when no conversation/bubble or when user rejects.
	tctxHTTPApproval := BotToolContext{
		Bot:        snap.Bots[0],
		Conv:       proto.BotConversation{}, // no active conv -> approval must fail closed!
		BubbleID:   "",
		Permission: "approval", // lowercase to verify case normalization too!
		Plugins:    snap.Plugins,
		ViaMCP:     false,
	}
	outPost, stepPost, _ := eng.ExecuteBotTool(context.Background(), tctxHTTPApproval, "http_request", `{"method":"POST","url":"https://example.com"}`)
	if !stepPost.IsWarning || !strings.Contains(outPost, "需审批模式") {
		t.Fatalf("expected HTTP API APPROVAL mode to gate http_request POST, step=%+v out=%q", stepPost, outPost)
	}
	outClick, stepClick, _ := eng.ExecuteBotTool(context.Background(), tctxHTTPApproval, "browser_act", `{"action":"click","selector":"#go"}`)
	if !stepClick.IsWarning || !strings.Contains(outClick, "需审批模式") {
		t.Fatalf("expected HTTP API APPROVAL mode to gate browser_act click, step=%+v out=%q", stepClick, outClick)
	}

	// 5. ViaMCP APPROVAL mode also gates proactive_config_update and proactive_preview_now.
	tctxMCPApproval := tctxHTTPApproval
	tctxMCPApproval.ViaMCP = true
	outProCfg, stepProCfg, _ := eng.ExecuteBotTool(context.Background(), tctxMCPApproval, "proactive_config_update", `{"daily_limit":3}`)
	if !stepProCfg.IsWarning || !strings.Contains(outProCfg, "需审批模式") {
		t.Fatalf("expected MCP APPROVAL mode to gate proactive_config_update, step=%+v out=%q", stepProCfg, outProCfg)
	}
	outProPrev, stepProPrev, _ := eng.ExecuteBotTool(context.Background(), tctxMCPApproval, "proactive_preview_now", `{}`)
	if !stepProPrev.IsWarning || !strings.Contains(outProPrev, "需审批模式") {
		t.Fatalf("expected MCP APPROVAL mode to gate proactive_preview_now, step=%+v out=%q", stepProPrev, outProPrev)
	}
}

func TestConcurrentBotApprovalSerializationOnSameBubble(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_appr"
	convID := "bconv_appr"
	bubbleID := "ba_appr"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{ID: botID, Name: "审批官", Permission: "APPROVAL"}}
		d.BotConversations = []proto.BotConversation{{
			ID:       convID,
			BotID:    botID,
			Kind:     "DIRECT",
			RunState: "RUNNING",
			Messages: []proto.BotChatBubble{
				{ID: bubbleID, IsFromUser: false, DeliveryStatus: "REPLYING", SpeakerBotID: &botID},
			},
		}}
		return proto.DeltaPatch{}
	})

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	var wg sync.WaitGroup
	results := make([]bool, 2)
	wg.Add(2)
	go func() {
		defer wg.Done()
		results[0] = eng.requestBotApproval(ctx, convID, nil, nil, bubbleID, "审批官", providers.PermissionRequest{
			ToolName: "tool_a", Title: "操作A", Detail: "a",
		})
	}()
	go func() {
		defer wg.Done()
		results[1] = eng.requestBotApproval(ctx, convID, nil, nil, bubbleID, "审批官", providers.PermissionRequest{
			ToolName: "tool_b", Title: "操作B", Detail: "b",
		})
	}()

	waitForPendingCard := func(prevID string) string {
		deadline := time.Now().Add(2 * time.Second)
		for time.Now().Before(deadline) {
			snap := st.Snapshot()
			card := snap.BotConversations[0].Messages[0].ApprovalCard
			if card != nil && card.Decision == "PENDING" && card.ID != prevID {
				return card.ID
			}
			time.Sleep(10 * time.Millisecond)
		}
		t.Fatalf("timed out waiting for pending approval card (prev=%q)", prevID)
		return ""
	}

	firstCardID := waitForPendingCard("")
	if !eng.ResolveApproval(convID, bubbleID, true) {
		t.Fatalf("ResolveApproval #1 failed")
	}

	secondCardID := waitForPendingCard(firstCardID)
	if secondCardID == firstCardID {
		t.Fatalf("expected distinct second serialized approval card")
	}
	if !eng.ResolveApproval(convID, bubbleID, false) {
		t.Fatalf("ResolveApproval #2 failed")
	}

	wg.Wait()
	if results[0] == results[1] {
		t.Fatalf("expected one approval true and one false after serialized resolution, got %v", results)
	}
}

func TestStopPreemptionLateActivityCoalescerAndRestartRecovery(t *testing.T) {
	dir := t.TempDir()
	st, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_z"
	convID := "bconv_z"
	sideID := "side_z"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{ID: botID, Name: "清理测试", Model: "Claude Sonnet 4.6", ProviderName: "Claude"}}
		d.BotConversations = []proto.BotConversation{{
			ID:               convID,
			BotID:            botID,
			Kind:             "DIRECT",
			RunState:         "RUNNING",
			ActiveSideChatID: &sideID,
			MessageSeq:       2,
			Messages: []proto.BotChatBubble{
				{ID: "bu_q", IsFromUser: true, DeliveryStatus: "QUEUED", Reactions: []proto.BotBubbleReaction{{Emoji: "📌", ActorID: botID, IsFromUser: false}}},
				{
					ID:             "ba_old",
					IsFromUser:     false,
					DeliveryStatus: "REPLYING",
					ActivityLabel:  "正在跑命令…",
					ProcessSteps: []proto.BotProcessStep{
						{UID: "s1", Title: "run_shell", Status: "running", DurationLabel: "运行中"},
					},
					ApprovalCard: &proto.BotApprovalCard{ID: "ap_1", Decision: "PENDING"},
				},
			},
			SideChats: []proto.BotSideChat{{
				ID:        sideID,
				Title:     "旁聊",
				HasUnread: true,
				Messages: []proto.BotChatBubble{
					{
						ID:             "ba_side_appr",
						IsFromUser:     false,
						DeliveryStatus: "REPLIED",
						ApprovalCard:   &proto.BotApprovalCard{ID: "ap_side", Decision: "PENDING"},
					},
				},
			}},
			Tickets: []proto.BotTicketItem{
				{ID: "tk_1", Title: "协作工单", Status: "RUNNING", Summary: "正在协作执行…"},
			},
		}}
		return proto.DeltaPatch{}
	})

	// 1. Preemption via AsSteer settles old REPLYING bubble, running steps, pending approval, running ticket,
	// while preserving 📌 on QUEUED user bubble!
	convPreempt, _ := eng.SendBotMessage(context.Background(), BotSendParams{
		ConversationID: convID,
		Text:           "改一下方向",
		AsSteer:        true,
		ForceMainScope: true,
	})
	eng.StopBotRun(convID)

	// ForceMainScope must NOT mutate ActiveSideChatID or pollute side chat!
	if convPreempt.ActiveSideChatID == nil || *convPreempt.ActiveSideChatID != sideID {
		t.Fatalf("ForceMainScope mutated ActiveSideChatID: %v", convPreempt.ActiveSideChatID)
	}
	if len(convPreempt.SideChats[0].Messages) != 1 {
		t.Fatalf("ForceMainScope leaked bubble into SideChat: len=%d", len(convPreempt.SideChats[0].Messages))
	}
	if convPreempt.Messages[0].DeliveryStatus != "QUEUED" || !hasAutoBotReaction(convPreempt.Messages[0].Reactions, botID, "📌") {
		t.Fatalf("preemption wiped QUEUED 📌 reaction: %+v", convPreempt.Messages[0])
	}
	oldB := convPreempt.Messages[1]
	if oldB.DeliveryStatus != "INTERRUPTED" || oldB.ActivityLabel != "" || oldB.ApprovalCard.Decision != "REJECTED" {
		t.Fatalf("preemption left zombie bubble state: %+v", oldB)
	}
	if oldB.ProcessSteps[0].Status != "failed" || oldB.ProcessSteps[0].DurationLabel != "已停止" {
		t.Fatalf("preemption did not settle running ProcessStep: %+v", oldB.ProcessSteps[0])
	}
	if convPreempt.Tickets[0].Status != "FAILED" {
		t.Fatalf("preemption did not settle running ticket: %+v", convPreempt.Tickets[0])
	}

	// 2. emitBotActivityWithExpr MUST ignore updates when RunState != RUNNING (now IDLE).
	expr := BotExpression{Emoji: "📖", Action: "book_scan"}
	emitBotActivityWithExpr(st, convID, nil, nil, "ba_old", "僵尸状态", "僵尸状态", &expr)
	if got := st.Snapshot().BotConversations[0].LiveStatusText; got != "" {
		t.Fatalf("emitBotActivityWithExpr wrote zombie LiveStatusText=%q on IDLE conv", got)
	}

	// 3. botDeltaCoalescer with inactive run drops chunks cleanly.
	coal := newBotDeltaCoalescer(st, convID, nil, nil, "ba_old", func() bool { return false })
	coal.Append("zombie_chunk")
	coal.CloseAndFlush()
	if strings.Contains(st.Snapshot().BotConversations[0].Messages[1].Text, "zombie_chunk") {
		t.Fatalf("inactive coalescer leaked zombie chunk into bubble text")
	}

	// 4. Scoped unread clearing in ResolveApproval clears SideChat.HasUnread.
	eng.ResolveApproval(convID, "ba_side_appr", false)
	if st.Snapshot().BotConversations[0].SideChats[0].HasUnread {
		t.Fatalf("ResolveApproval did not clear scoped SideChat.HasUnread")
	}

	// 5. StopBrowserTaskForConversation with explicit bubbleID stops active run & settles state.
	st.MutateAndEmit("seedBrowserActive", func(d *store.DiskState) proto.DeltaPatch {
		c := d.BotConversations[0]
		c.RunState = "RUNNING"
		c.Messages = append(c.Messages, proto.BotChatBubble{
			ID:             "ba_br",
			IsFromUser:     false,
			DeliveryStatus: "REPLYING",
			TakeoverCard:   &proto.BotTakeoverCard{ID: "tc_br", Kind: "BROWSER", IsResolved: false},
			ProcessSteps:   []proto.BotProcessStep{{UID: "br_s", Title: "browser_open", Status: "running", DurationLabel: "运行中"}},
		})
		d.BotConversations[0] = c
		return proto.DeltaPatch{}
	})
	eng.mu.Lock()
	eng.activeBotRuns[convID] = "run_br"
	eng.mu.Unlock()
	if !eng.StopBrowserTaskForConversation(convID, "ba_br") {
		t.Fatalf("StopBrowserTaskForConversation failed")
	}
	afterBr := st.Snapshot().BotConversations[0]
	if afterBr.RunState != "IDLE" || eng.isActiveBotRun(convID, "run_br") {
		t.Fatalf("StopBrowserTaskForConversation did not reset RunState/activeBotRuns: state=%q", afterBr.RunState)
	}
	lastBr := afterBr.Messages[len(afterBr.Messages)-1]
	if lastBr.DeliveryStatus != "INTERRUPTED" || !lastBr.TakeoverCard.IsResolved || lastBr.ProcessSteps[0].Status != "failed" {
		t.Fatalf("StopBrowserTaskForConversation did not settle bubble/card/step: %+v", lastBr)
	}

	// 6. Store reload recovery settles running ProcessSteps & running Tickets and bumps MessageSeq.
	beforeReloadSeq := st.Snapshot().BotConversations[0].MessageSeq
	st.MutateAndEmit("dirtyBeforeCrash", func(d *store.DiskState) proto.DeltaPatch {
		d.BotConversations[0].RunState = "RUNNING"
		d.BotConversations[0].Tickets = []proto.BotTicketItem{{ID: "tk_crash", Status: "RUNNING", Summary: "正在协作执行…"}}
		d.BotConversations[0].Messages = append(d.BotConversations[0].Messages, proto.BotChatBubble{
			ID:             "ba_crash",
			IsFromUser:     false,
			DeliveryStatus: "REPLYING",
			ProcessSteps:   []proto.BotProcessStep{{UID: "crash_s", Title: "exec", Status: "running", DurationLabel: "运行中"}},
		})
		return proto.DeltaPatch{}
	})
	st.FlushNow()

	reloaded, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New reload: %v", err)
	}
	rc := reloaded.Snapshot().BotConversations[0]
	if rc.RunState != "IDLE" {
		t.Fatalf("expected reloaded RunState=IDLE, got %q", rc.RunState)
	}
	if rc.MessageSeq <= beforeReloadSeq {
		t.Fatalf("expected reload recovery to bump MessageSeq: before=%d after=%d", beforeReloadSeq, rc.MessageSeq)
	}
	if rc.Tickets[0].Status != "FAILED" || rc.Tickets[0].Summary != "服务重启已中断" {
		t.Fatalf("expected running ticket settled on reload, got %+v", rc.Tickets[0])
	}
	crashB := rc.Messages[len(rc.Messages)-1]
	if crashB.DeliveryStatus != "INTERRUPTED" || crashB.ProcessSteps[0].Status != "failed" || crashB.ProcessSteps[0].DurationLabel != "已中断" {
		t.Fatalf("expected running ProcessStep settled on reload, got %+v", crashB)
	}
}

func TestGroupEmptyHandleMentionAndProactiveScoutToolsAndDeletedConv(t *testing.T) {
	st, eng := setupTeamAndProactiveEngine(t)
	defer eng.Stop()

	// 1. Empty handle must NEVER match prompt via matchesBotHandleMention.
	if matchesBotHandleMention("hello everyone", "") {
		t.Fatalf("empty handle matched prompt")
	}

	// 2. buildProactiveScoutToolSpecs uses real tool names (memory_upsert, git_diff, workspace_scripts_list, etc.)
	snap := st.Snapshot()
	allPlugins := []proto.PluginItem{
		{ID: "pl_memory", IsEnabled: true},
		{ID: "pl_mcp_gh", IsEnabled: true},
		{ID: "pl_rag", IsEnabled: true},
		{ID: "pl_code_exec", IsEnabled: true},
	}
	autoSpecs := eng.buildProactiveScoutToolSpecs(BotToolContext{
		Bot:        snap.Bots[0],
		Permission: "AUTO_EDIT",
		Plugins:    allPlugins,
	}, []string{"memory", "workspace"})
	names := map[string]bool{}
	for _, s := range autoSpecs {
		names[s.Name] = true
		if s.RequiresShell {
			t.Fatalf("AUTO_EDIT scout must not include shell tool %q", s.Name)
		}
	}
	for _, want := range []string{"memory_search", "memory_upsert", "git_status", "git_diff", "workspace_scripts_list"} {
		if !names[want] {
			t.Fatalf("expected AUTO_EDIT scout tools to include %q, got %+v", want, names)
		}
	}

	fullSpecs := eng.buildProactiveScoutToolSpecs(BotToolContext{
		Bot:        snap.Bots[0],
		Permission: "FULL_ACCESS",
		Plugins:    allPlugins,
	}, []string{"workspace"})
	fullNames := map[string]bool{}
	for _, s := range fullSpecs {
		fullNames[s.Name] = true
	}
	if !fullNames["workspace_script_run"] || !fullNames["sandbox_eval"] {
		t.Fatalf("expected FULL_ACCESS scout workspace tools to include workspace_script_run & sandbox_eval, got %+v", fullNames)
	}

	// 3. Proactive pulse skips history write when target conversation is deleted mid-pulse.
	eng.SetProactiveRunnersForTest(
		func(ctx context.Context, bot proto.BotContact, cfg ProactiveConfig, allowedBuckets []string, teamBrief string, history []ProactiveHistoryEntry, force bool) (ProactiveScoutProposal, string, error) {
			return ProactiveScoutProposal{
				ShouldSend:      true,
				Bucket:          proactiveBucketCeoRadar,
				TopicKey:        "deleted_conv_check",
				UsefulnessScore: 9,
				FunScore:        8,
				Evidence:        []string{"real_evidence"},
				Angle:           "test",
			}, "Gemini 3.1 Flash", nil
		},
		func(ctx context.Context, bot proto.BotContact, conv proto.BotConversation, cfg ProactiveConfig, proposal ProactiveScoutProposal, teamBrief string) (string, string, error) {
			// Simulate user deleting the conversation while Writer is generating.
			st.MutateAndEmit("botConvDelete", func(d *store.DiskState) proto.DeltaPatch {
				d.BotConversations = nil
				return proto.DeltaPatch{DeletedBotConvID: conv.ID}
			})
			return "不应该落盘到历史的消息", "Claude Sonnet 4.6", nil
		},
	)
	resDel, err := eng.RunBotProactivePulse(context.Background(), "bot_chief", true)
	if err != nil || resDel.Sent {
		t.Fatalf("expected pulse to abort cleanly when conv deleted, res=%+v err=%v", resDel, err)
	}
	view, _ := eng.GetBotProactiveConfigView("bot_chief")
	if len(view.RecentHistory) != 0 {
		t.Fatalf("expected no proactive history entry when target conv was deleted, got %+v", view.RecentHistory)
	}
}

func TestBrowserScopedTakeoverURLCaseUniquePNGAndRoutineValidation(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	// 1. Scoped pendingBrowserTakeovers isolates concurrent conversations for the same bot.
	eng.recordPendingBrowserTakeoverForScope("bot_1", "conv_a", "b_1", &proto.BotTakeoverCard{ID: "tc_a", Title: "A"})
	eng.recordPendingBrowserTakeoverForScope("bot_1", "conv_b", "b_2", &proto.BotTakeoverCard{ID: "tc_b", Title: "B"})
	gotA := eng.consumePendingBrowserTakeoverForScope("bot_1", "conv_a", "b_1")
	gotB := eng.consumePendingBrowserTakeoverForScope("bot_1", "conv_b", "b_2")
	if gotA == nil || gotA.ID != "tc_a" || gotB == nil || gotB.ID != "tc_b" {
		t.Fatalf("scoped pendingBrowserTakeover cross-talk: gotA=%+v gotB=%+v", gotA, gotB)
	}

	// 2. validateBrowserNavigationURL accepts uppercase HTTP/HTTPS schemes.
	eng.getBrowserManager().allowLoopbackForTest = true
	if norm, err := eng.validateBrowserNavigationURL(context.Background(), "HTTP://127.0.0.1:9999/login"); err != nil || norm == "" {
		t.Fatalf("expected uppercase HTTP:// URL to validate, got norm=%q err=%v", norm, err)
	}

	// 3. saveBase64PNGToUploads generates collision-free filenames in the same millisecond.
	tinyPNG := base64.StdEncoding.EncodeToString([]byte("\x89PNG\r\n\x1a\nfakedata"))
	p1 := eng.saveBase64PNGToUploads(tinyPNG)
	p2 := eng.saveBase64PNGToUploads(tinyPNG)
	if p1 == "" || p2 == "" || p1 == p2 {
		t.Fatalf("expected distinct upload filenames, got p1=%q p2=%q", p1, p2)
	}

	// 4. validateRoutineSchedule rejects arbitrary 5-word gibberish, accepts valid 5-field cron.
	if err := validateRoutineSchedule("hello world foo bar baz"); err == nil {
		t.Fatalf("expected invalid 5-word schedule to be rejected")
	}
	if err := validateRoutineSchedule("0 9 * * 1-5"); err != nil {
		t.Fatalf("expected valid 5-field cron to pass, got %v", err)
	}
}

func TestRouterDerivesLiveBusyRunStateAndDeleteBotCascade(t *testing.T) {
	dataDir := t.TempDir()
	st, err := store.New(dataDir, 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{
			{ID: "bot_chief", Name: "幕僚长", RoleKind: "DISPATCHER", AuthorizedPeerIDs: []string{"bot_del", "bot_keep"}},
			{ID: "bot_del", Name: "待删专家", Handle: "@del", RunState: "IDLE"},
			{ID: "bot_keep", Name: "保留专家", Handle: "@keep", RunState: "IDLE"},
		}
		d.BotConversations = []proto.BotConversation{
			{ID: "conv_del_direct", BotID: "bot_del", Kind: "DIRECT", RunState: "RUNNING"},
			{ID: "conv_grp_keep", BotID: "bot_del", Kind: "GROUP", MemberBotIDs: []string{"bot_del", "bot_keep"}, RunState: "IDLE"},
			{ID: "conv_grp_empty", BotID: "bot_del", Kind: "GROUP", MemberBotIDs: []string{"bot_del"}, RunState: "IDLE"},
		}
		return proto.DeltaPatch{}
	})

	// 1. Router derives live RUNNING state from BotConversations even when BotContact.RunState is stale "IDLE".
	snap := st.Snapshot()
	cards := eng.BuildTeammateCapabilityCards(snap.Bots[0], snap)
	foundBusy := false
	for _, card := range cards {
		if card.ID == "bot_del" && card.RunState == "RUNNING" {
			foundBusy = true
		}
	}
	if !foundBusy {
		t.Fatalf("expected BuildTeammateCapabilityCards to derive live RUNNING RunState for bot_del, got %+v", cards)
	}

	// Create on-disk files under ~/.milo/bots/bot_del to verify disk cleanup.
	botDir := filepath.Join(dataDir, "bots", "bot_del")
	if err := os.MkdirAll(botDir, 0o700); err != nil {
		t.Fatalf("mkdir botDir: %v", err)
	}
	if err := os.WriteFile(filepath.Join(botDir, "MEMORY.md"), []byte("# mem"), 0o600); err != nil {
		t.Fatalf("write MEMORY.md: %v", err)
	}

	beforeRev := st.Snapshot().Rev
	eng.DeleteBotCascade("bot_del")

	after := st.Snapshot()
	if len(after.Bots) != 2 {
		t.Fatalf("expected 2 bots remaining, got %d", len(after.Bots))
	}
	if len(after.Bots[0].AuthorizedPeerIDs) != 1 || after.Bots[0].AuthorizedPeerIDs[0] != "bot_keep" {
		t.Fatalf("expected bot_del stripped from chief AuthorizedPeerIDs, got %+v", after.Bots[0].AuthorizedPeerIDs)
	}
	if len(after.BotConversations) != 1 || after.BotConversations[0].ID != "conv_grp_keep" {
		t.Fatalf("expected only conv_grp_keep remaining, got %+v", after.BotConversations)
	}
	if after.BotConversations[0].BotID != "bot_keep" || len(after.BotConversations[0].MemberBotIDs) != 1 || after.BotConversations[0].MemberBotIDs[0] != "bot_keep" {
		t.Fatalf("expected conv_grp_keep lead transferred to bot_keep, got %+v", after.BotConversations[0])
	}
	if _, err := os.Stat(botDir); !os.IsNotExist(err) {
		t.Fatalf("expected bot disk dir %s to be deleted, stat err=%v", botDir, err)
	}

	deltas, ok := st.DeltasSince(beforeRev)
	if !ok || len(deltas) < 4 {
		t.Fatalf("expected cascade deltas emitted (botDelete + convDeletes + groupUpsert + peerUpsert), got %+v", deltas)
	}
}

func TestSendBotMessageAdoptsNewClientTopicAndGroupMentionOnlyEarlyExitBumpsMessageSeq(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_grp_member"
	groupID := "conv_grp_topic_race"
	topicID := "topic_new_mobile"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{
			ID:         botID,
			Name:       "研究员",
			Handle:     "researcher",
			Permission: "READ_ONLY",
		}}
		d.BotConversations = []proto.BotConversation{{
			ID:             groupID,
			BotID:          botID,
			Title:          "研发群",
			Kind:           "GROUP",
			MemberBotIDs:   []string{botID},
			DiscussionMode: "MENTION_ONLY",
			RunState:       "IDLE",
			MessageSeq:     4,
			Topics:         []proto.BotGroupTopic{},
			Messages:       []proto.BotChatBubble{},
		}}
		return proto.DeltaPatch{}
	})

	// Send a message without @mention into a newly-created mobile Topic before `botConv.upsert` arrived:
	// 1) Daemon must adopt `topic_new_mobile` from `p.Conversation.Topics` and place the user bubble in that Topic (NOT main Messages);
	// 2) `executeGroupTurn` early-exits under `MENTION_ONLY` (no @mention), transitioning `RunState` back to `IDLE`
	//    and incrementing `MessageSeq` monotonically (`4 -> 5 -> 6`).
	clientConv := proto.BotConversation{
		ID:            groupID,
		Kind:          "GROUP",
		ActiveTopicID: &topicID,
		Topics: []proto.BotGroupTopic{{
			ID:    topicID,
			Title: "iOS 同步专项",
		}},
	}
	retConv, _ := eng.SendBotMessage(context.Background(), BotSendParams{
		ConversationID: groupID,
		Conversation:   &clientConv,
		TopicID:        &topicID,
		Text:           "仅同步群内备忘，不触发成员回复",
		UserBubbleID:   "bub_u_topic_1",
	})
	if retConv.ID != groupID {
		t.Fatalf("SendBotMessage returned conv.ID=%q, want %s", retConv.ID, groupID)
	}

	deadline := time.Now().Add(2 * time.Second)
	var finalConv proto.BotConversation
	for time.Now().Before(deadline) {
		snap := st.Snapshot()
		for _, c := range snap.BotConversations {
			if c.ID == groupID {
				finalConv = c
				break
			}
		}
		if finalConv.RunState == "IDLE" && finalConv.MessageSeq >= 6 {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}

	if finalConv.RunState != "IDLE" {
		t.Fatalf("expected MENTION_ONLY group turn without mention to settle RunState=IDLE, got %q", finalConv.RunState)
	}
	if finalConv.MessageSeq < 6 {
		t.Fatalf("expected MessageSeq >= 6 after start + early-exit settle, got %d", finalConv.MessageSeq)
	}
	if len(finalConv.Messages) != 0 {
		t.Fatalf("expected scoped topic message NOT to leak into main Messages, got %+v", finalConv.Messages)
	}
	if len(finalConv.Topics) != 1 || finalConv.Topics[0].ID != topicID || len(finalConv.Topics[0].Messages) != 1 {
		t.Fatalf("expected new topic %q adopted with 1 user bubble, got %+v", topicID, finalConv.Topics)
	}
	if finalConv.Topics[0].Messages[0].ID != "bub_u_topic_1" {
		t.Fatalf("unexpected topic bubble ID: %+v", finalConv.Topics[0].Messages[0])
	}
}

func TestFormatTurnStreamFailurePreservesPartialText(t *testing.T) {
	err := errors.New("provider reported an error during streaming")
	gotPartial := formatTurnStreamFailure("partial reply", err, "执行失败：")
	if !strings.HasPrefix(gotPartial, "partial reply\n\n> 生成中断：") || !strings.Contains(gotPartial, err.Error()) {
		t.Fatalf("expected partial text + interruption banner, got %q", gotPartial)
	}
	gotEmpty := formatTurnStreamFailure("   ", err, "执行失败：")
	if gotEmpty != "执行失败："+err.Error() {
		t.Fatalf("expected prefixed empty failure, got %q", gotEmpty)
	}
}
