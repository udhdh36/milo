package orchestrator

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func buildSmartRoutingFixture(t *testing.T) (*Engine, proto.BotContact, proto.WorkspaceSyncSnapshot) {
	t.Helper()
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)

	chief := proto.BotContact{
		ID:                "bot_chief",
		Name:              "幕僚长",
		Handle:            "@chief",
		RoleTag:           "目标拆解与派工",
		RoleKind:          "DISPATCHER",
		Permission:        "FULL_ACCESS",
		ProviderName:      "Antigravity",
		Model:             "Gemini 4 Neon",
		AuthorizedPeerIDs: []string{"bot_arch", "bot_dev", "bot_git"},
		Skills:            []string{"目标拆解", "并行工单", "多引擎汇总"},
	}
	arch := proto.BotContact{
		ID:           "bot_arch",
		Name:         "架构师",
		Handle:       "@arch",
		RoleTag:      "原生架构与性能",
		Category:     "研发专家",
		RoleKind:     "SPECIALIST",
		Permission:   "APPROVAL",
		ProviderName: "Antigravity",
		Model:        "Gemini 4 Neon",
		Skills:       []string{"Go/C++20 调优", "Swift 6 并发", "系统架构设计"},
		SoulPrompt:   "专注 Go/C++20/Swift/Kotlin 高性能系统架构、重构方案与性能瓶颈分析。",
	}
	dev := proto.BotContact{
		ID:           "bot_dev",
		Name:         "全栈工程师",
		Handle:       "@dev",
		RoleTag:      "编码实现与交付",
		Category:     "研发专家",
		RoleKind:     "SPECIALIST",
		Permission:   "FULL_ACCESS",
		ProviderName: "Codex",
		Model:        "GPT-5.4",
		Skills:       []string{"后端开发", "单元测试", "缺陷修复"},
		SoulPrompt:   "专注端到端功能开发、代码编写、Bug 修复与测试闭环落地。",
	}
	gitBot := proto.BotContact{
		ID:           "bot_git",
		Name:         "代码审查官",
		Handle:       "@git",
		RoleTag:      "代码质量与安全审计",
		Category:     "研发专家",
		RoleKind:     "SPECIALIST",
		Permission:   "READ_ONLY",
		ProviderName: "Claude",
		Model:        "Claude Sonnet 4.6",
		Skills:       []string{"PR 审查", "Git Diff 审计", "安全与竞态检查"},
		SoulPrompt:   "专注审查 Git Diff、PR 变更、并发竞态与安全回归隐患，严把合入关。",
	}
	xBot := proto.BotContact{
		ID:             "bot_custom_x",
		Name:           "X探长",
		Handle:         "@x",
		RoleTag:        "自定义助手",
		Category:       "效率与创作",
		RoleKind:       "SPECIALIST",
		Permission:     "FULL_ACCESS",
		ProviderName:   "Antigravity",
		Model:          "Gemini 4 Hydrogen",
		Skills:         []string{"代码与文档分析", "宿主机 CLI 执行"},
		SoulPrompt:     "针对于X的内容爬取汇报",
		MemoryMarkdown: "# MEMORY.md\n- 长期跟踪 X(Twitter) 热榜、美股 AI 板块多空情绪与推文抓取汇报",
	}

	st.UpdateNoEmit(func(d *store.DiskState) {
		d.Bots = []proto.BotContact{chief, arch, dev, gitBot, xBot}
	})
	return eng, chief, st.Snapshot()
}

func TestDispatcherAutoDiscoversCustomBots(t *testing.T) {
	eng, chief, snap := buildSmartRoutingFixture(t)

	peers := eng.ListAuthorizedTeammates(chief, snap)
	if len(peers) != 4 {
		t.Fatalf("expected DISPATCHER to auto-discover all 4 non-self bots (including custom X探长), got %d", len(peers))
	}
	// Core authorized peers should appear before newly discovered custom bots.
	if peers[0].ID != "bot_arch" || peers[3].ID != "bot_custom_x" {
		t.Fatalf("expected core peers first and custom bot discovered too, got order: %s, %s, %s, %s",
			peers[0].ID, peers[1].ID, peers[2].ID, peers[3].ID)
	}

	// Non-dispatcher specialist must still respect explicit AuthorizedPeerIDs scope.
	specialist := snap.Bots[1]
	specialist.AuthorizedPeerIDs = []string{"bot_git"}
	specPeers := eng.ListAuthorizedTeammates(specialist, snap)
	if len(specPeers) != 1 || specPeers[0].ID != "bot_git" {
		t.Fatalf("expected specialist scoping to keep only authorized peer bot_git, got %+v", specPeers)
	}
}

func TestRecommendTeammatesForTask_SmartRoutingMatrix(t *testing.T) {
	eng, chief, snap := buildSmartRoutingFixture(t)

	t.Run("trivial greeting routes DIRECT_SELF", func(t *testing.T) {
		rec := eng.RecommendTeammatesForTask(chief, "你好，在吗", snap)
		if rec.Topology != "DIRECT_SELF" {
			t.Fatalf("expected DIRECT_SELF for greeting, got %s (%s)", rec.Topology, rec.TopologyReason)
		}
	})

	t.Run("X social crawling and market intel routes to custom X探长", func(t *testing.T) {
		rec := eng.RecommendTeammatesForTask(chief, "帮我看看 X 上今天大家对美股 AI 板块的推文讨论并抓取汇报", snap)
		if rec.Topology != "SINGLE_DELEGATE" {
			t.Fatalf("expected SINGLE_DELEGATE, got %s (%s)", rec.Topology, rec.TopologyReason)
		}
		if len(rec.Candidates) == 0 || rec.Candidates[0].Card.ID != "bot_custom_x" {
			t.Fatalf("expected top candidate bot_custom_x (X探长), got %+v", rec.Candidates)
		}
	})

	t.Run("architecture bottleneck routes to 架构师", func(t *testing.T) {
		rec := eng.RecommendTeammatesForTask(chief, "排查 Go 后端和 Swift 6 并发性能瓶颈并给出架构重构方案", snap)
		if rec.Topology != "SINGLE_DELEGATE" {
			t.Fatalf("expected SINGLE_DELEGATE, got %s", rec.Topology)
		}
		if len(rec.Candidates) == 0 || rec.Candidates[0].Card.ID != "bot_arch" {
			t.Fatalf("expected top candidate bot_arch, got %+v", rec.Candidates)
		}
	})

	t.Run("coding implementation routes to 全栈工程师 and flags READ_ONLY caveat", func(t *testing.T) {
		rec := eng.RecommendTeammatesForTask(chief, "编码实现新的任务重试功能，修复 bug 并写单测联调", snap)
		if rec.Topology != "SINGLE_DELEGATE" {
			t.Fatalf("expected SINGLE_DELEGATE, got %s", rec.Topology)
		}
		if len(rec.Candidates) == 0 || rec.Candidates[0].Card.ID != "bot_dev" {
			t.Fatalf("expected top candidate bot_dev, got %+v", rec.Candidates)
		}
		foundReadOnlyCaveat := false
		for _, c := range rec.Candidates {
			if c.Card.ID == "bot_git" && strings.Contains(strings.Join(c.Caveats, " "), "只读") {
				foundReadOnlyCaveat = true
			}
		}
		if !foundReadOnlyCaveat {
			t.Fatalf("expected READ_ONLY caveat on bot_git for write task, candidates=%+v", rec.Candidates)
		}
	})

	t.Run("git diff and PR audit routes to 代码审查官", func(t *testing.T) {
		rec := eng.RecommendTeammatesForTask(chief, "审查当前分支的 git diff 和 PR 代码质量，排查安全隐患和竞态", snap)
		if rec.Topology != "SINGLE_DELEGATE" {
			t.Fatalf("expected SINGLE_DELEGATE, got %s", rec.Topology)
		}
		if len(rec.Candidates) == 0 || rec.Candidates[0].Card.ID != "bot_git" {
			t.Fatalf("expected top candidate bot_git, got %+v", rec.Candidates)
		}
	})

	t.Run("end-to-end design -> implement -> review routes PIPELINE_CHAIN", func(t *testing.T) {
		rec := eng.RecommendTeammatesForTask(chief, "先做系统架构重构方案设计，再编码实现功能，最后做 PR 审查和安全回归检查", snap)
		if rec.Topology != "PIPELINE_CHAIN" {
			t.Fatalf("expected PIPELINE_CHAIN, got %s (%s)", rec.Topology, rec.TopologyReason)
		}
		if len(rec.SuggestedStages) != 3 {
			t.Fatalf("expected 3 ordered stages, got %+v", rec.SuggestedStages)
		}
		if rec.SuggestedStages[0].Handle != "@arch" || rec.SuggestedStages[1].Handle != "@dev" || rec.SuggestedStages[2].Handle != "@git" {
			t.Fatalf("expected @arch -> @dev -> @git pipeline order, got %+v", rec.SuggestedStages)
		}
	})

	t.Run("sequential intel -> architecture routes PIPELINE_CHAIN with X探长 first", func(t *testing.T) {
		rec := eng.RecommendTeammatesForTask(chief, "先抓取 X 上关于竞品崩溃的热点推文，再根据调研结果设计一套容灾重构架构方案", snap)
		if rec.Topology != "PIPELINE_CHAIN" {
			t.Fatalf("expected PIPELINE_CHAIN, got %s (%s)", rec.Topology, rec.TopologyReason)
		}
		if len(rec.SuggestedStages) < 2 || rec.SuggestedStages[0].Handle != "@x" || rec.SuggestedStages[1].Handle != "@arch" {
			t.Fatalf("expected @x -> @arch sequential pipeline, got %+v", rec.SuggestedStages)
		}
	})

	t.Run("independent multi-domain task routes PARALLEL_DISPATCH", func(t *testing.T) {
		rec := eng.RecommendTeammatesForTask(chief, "同时做两件事：一方面分析 Go 架构性能瓶颈，另一方面抓取 X 平台上最新 AI 板块热榜舆情", snap)
		if rec.Topology != "PARALLEL_DISPATCH" {
			t.Fatalf("expected PARALLEL_DISPATCH, got %s (%s)", rec.Topology, rec.TopologyReason)
		}
	})

	t.Run("email address foo@x.com does not false-trigger @x mention", func(t *testing.T) {
		if matchesBotHandleMention("please send mail to foo@x.com today", "@x") {
			t.Fatalf("expected foo@x.com NOT to match @x handle mention")
		}
		if !matchesBotHandleMention("让 @x 看看今天热榜", "@x") {
			t.Fatalf("expected standalone @x to match")
		}
	})
}

func TestRoutingStatsEvolution(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	chief := proto.BotContact{ID: "bot_chief", Name: "幕僚长", RoleKind: "DISPATCHER", Permission: "FULL_ACCESS"}
	devA := proto.BotContact{ID: "bot_dev_a", Name: "工程师甲", Handle: "@deva", RoleTag: "后端开发", RoleKind: "SPECIALIST", Permission: "FULL_ACCESS", SoulPrompt: "负责后端代码开发与缺陷修复"}
	devB := proto.BotContact{ID: "bot_dev_b", Name: "工程师乙", Handle: "@devb", RoleTag: "后端开发", RoleKind: "SPECIALIST", Permission: "FULL_ACCESS", SoulPrompt: "负责后端代码开发与缺陷修复"}
	st.UpdateNoEmit(func(d *store.DiskState) {
		d.Bots = []proto.BotContact{chief, devA, devB}
	})

	for i := 0; i < 4; i++ {
		eng.RecordRoutingOutcome(chief.ID, devA.ID, "重构 Redis 缓存过期策略与并发测试", true, 2400)
	}
	for i := 0; i < 3; i++ {
		eng.RecordRoutingOutcome(chief.ID, devB.ID, "修复登录接口超时", false, 8000)
	}

	rec := eng.RecommendTeammatesForTask(chief, "编码实现并重构 Redis 缓存过期策略", st.Snapshot())
	if len(rec.Candidates) < 2 || rec.Candidates[0].Card.ID != devA.ID {
		t.Fatalf("expected historically reliable devA to rank first, got %+v", rec.Candidates)
	}
	if !strings.Contains(strings.Join(rec.Candidates[0].Reasons, " "), "历史派工成功率") {
		t.Fatalf("expected reliability reason on devA, got %+v", rec.Candidates[0].Reasons)
	}
	if !strings.Contains(strings.Join(rec.Candidates[1].Caveats, " "), "近期派工失败偏高") {
		t.Fatalf("expected high failure caveat on devB, got %+v", rec.Candidates[1].Caveats)
	}
}

func TestDispatcherPromptAndToolsIntegration(t *testing.T) {
	eng, chief, snap := buildSmartRoutingFixture(t)
	conv := proto.BotConversation{ID: "bconv_chief_main", Kind: "DISPATCHER", BotID: chief.ID}
	tctx := BotToolContext{
		Bot:        chief,
		Conv:       conv,
		Workdir:    t.TempDir(),
		Permission: "FULL_ACCESS",
		Plugins:    snap.Plugins,
	}

	_, toolNames := eng.BuildBotToolSpecs(tctx)
	joinedTools := strings.Join(toolNames, ",")
	for _, want := range []string{"list_teammates", "plan_dispatch", "ask_teammate", "dispatch_teammates_parallel", "dispatch_teammates_pipeline"} {
		if !strings.Contains(joinedTools, want) {
			t.Fatalf("expected tool %q in BuildBotToolSpecs, got %s", want, joinedTools)
		}
	}

	cards := eng.BuildTeammateCapabilityCards(chief, snap)
	rec := eng.RecommendTeammatesForTask(chief, "抓取 X 上最新推文并汇报", snap)
	sysPrompt := BuildBotSystemContext(BotPromptContext{
		Bot:                 chief,
		Conv:                conv,
		TeammateCards:       cards,
		RoutingHint:         &rec,
		EffectivePermission: "FULL_ACCESS",
		AvailableToolNames:  toolNames,
	})
	for _, want := range []string{"团队能力矩阵与精准派工规则", "X探长", "dispatch_teammates_pipeline", "SINGLE_DELEGATE"} {
		if !strings.Contains(sysPrompt, want) {
			t.Fatalf("expected %q in dispatcher system prompt, prompt:\n%s", want, sysPrompt)
		}
	}

	// Verify list_teammates returns rich capability cards including custom bots
	rawList, _, ok := eng.ExecuteBotTool(context.Background(), tctx, "list_teammates", `{}`)
	if !ok {
		t.Fatalf("expected list_teammates handled=true")
	}
	var gotCards []TeammateCapabilityCard
	if err := json.Unmarshal([]byte(rawList), &gotCards); err != nil {
		t.Fatalf("unmarshal list_teammates output: %v\nraw=%s", err, rawList)
	}
	if len(gotCards) != 4 {
		t.Fatalf("expected 4 capability cards, got %d", len(gotCards))
	}

	// Verify plan_dispatch returns deterministic routing recommendation JSON
	rawPlan, _, ok := eng.ExecuteBotTool(context.Background(), tctx, "plan_dispatch", `{"task":"先做系统架构重构方案设计，再编码实现功能，最后做 PR 审查"}`)
	if !ok {
		t.Fatalf("expected plan_dispatch handled=true")
	}
	var gotRec RoutingRecommendation
	if err := json.Unmarshal([]byte(rawPlan), &gotRec); err != nil {
		t.Fatalf("unmarshal plan_dispatch output: %v\nraw=%s", err, rawPlan)
	}
	if gotRec.Topology != "PIPELINE_CHAIN" || len(gotRec.SuggestedStages) != 3 {
		t.Fatalf("unexpected plan_dispatch output: %+v", gotRec)
	}

	// Verify dispatch_teammates_pipeline gracefully rejects empty stages
	rawPipeErr, stStep, ok := eng.ExecuteBotTool(context.Background(), tctx, "dispatch_teammates_pipeline", `{"stages":[]}`)
	if !ok || !stStep.IsWarning || !strings.Contains(rawPipeErr, "stages") {
		t.Fatalf("expected clean error on empty stages, got ok=%v warn=%v out=%s", ok, stStep.IsWarning, rawPipeErr)
	}
}
