package orchestrator

import (
	"context"
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func TestBuildBotSystemContextAndGroupSpeakerAttribution(t *testing.T) {
	botA := proto.BotContact{
		ID:         "bot_arch",
		Name:       "架构师",
		Handle:     "@arch",
		RoleTag:    "系统架构与性能",
		RoleKind:   "SPECIALIST",
		Skills:     []string{"架构设计", "并发分析"},
		Permission: "FULL_ACCESS",
		SoulPrompt: "", // Empty SOUL must fall back to structured default persona
	}
	botB := proto.BotContact{
		ID:       "bot_git",
		Name:     "PR 审查官",
		Handle:   "@git",
		RoleTag:  "Git 与安全审查",
		RoleKind: "SPECIALIST",
		Model:    "GPT-5.4",
	}
	conv := proto.BotConversation{
		ID:             "conv_grp",
		Title:          "核心架构群",
		Kind:           "GROUP",
		DiscussionMode: "ROUNDTABLE",
		SoulPrompt:     "只讨论可落地的 Go 并发方案",
	}

	sys := BuildBotSystemContext(BotPromptContext{
		Bot:                 botA,
		Conv:                conv,
		IsGroup:             true,
		GroupMembers:        []proto.BotContact{botA, botB},
		AuthorizedPeers:     []proto.BotContact{botB},
		Workdir:             "/tmp/ws",
		GitBranch:           "main",
		EffectivePermission: "FULL_ACCESS",
		UserProfileMD:       "# USER.md\n\n## 技术栈与工作方式\n- 偏爱原生 Go 与 SwiftUI\n",
		RecalledMemories:    []string{"曾决定采用纯 Go BM25 索引"},
		MatchedSkills: []SkillDocument{{
			Slug:          "release-check",
			Name:          "发版检查",
			StepsMarkdown: "1. 跑 go test -race\n2. 核对 diff",
		}},
		AvailableToolNames: []string{"memory_search", "web_search", "ask_teammate", "workspace_rollback"},
		MemoryEnabled:      true,
		Now:                time.Date(2026, 12, 1, 16, 0, 0, 0, time.Local),
	})

	for _, mustContain := range []string{
		"架构师（@arch）",
		"绝不要自称 Claude",
		"系统架构与性能",
		"只讨论可落地的 Go 并发方案",
		"偏爱原生 Go 与 SwiftUI",
		"曾决定采用纯 Go BM25 索引",
		"发版检查",
		"PR 审查官 @git",
		"<milo_question>",
		"<milo_takeover>",
		"workspace_rollback",
	} {
		if !strings.Contains(sys, mustContain) {
			t.Errorf("BuildBotSystemContext missing %q\n---\n%s", mustContain, sys)
		}
	}

	// Side-chat isolation must NOT leak USER.md or MEMORY.md
	botWithMem := botA
	botWithMem.MemoryMarkdown = "# MEMORY.md\n- 秘密记忆条目\n"
	sideSys := BuildBotSystemContext(BotPromptContext{
		Bot:           botWithMem,
		Conv:          conv,
		InSideChat:    true,
		SideChatSoul:  "临时实验人设",
		UserProfileMD: "# USER.md\n- 全局机密偏好\n",
		MemoryEnabled: true,
	})
	if strings.Contains(sideSys, "秘密记忆条目") || strings.Contains(sideSys, "全局机密偏好") {
		t.Fatalf("side chat leaked MEMORY.md or USER.md: %s", sideSys)
	}
	if !strings.Contains(sideSys, "临时实验人设") {
		t.Fatalf("side chat missing side soul")
	}

	// Group history speaker attribution: Bot A sees own reply as assistant, Bot B's reply as attributed teammate message
	idA, idB := botA.ID, botB.ID
	bubbles := []proto.BotChatBubble{
		{ID: "u1", IsFromUser: true, Text: "怎么优化同步延迟？"},
		{ID: "b1", IsFromUser: false, SpeakerBotID: &idA, Text: "我建议加 24ms 合并窗口。"},
		{ID: "b2", IsFromUser: false, SpeakerBotID: &idB, Text: "注意检查并发锁顺序。"},
	}
	msgs := buildBotTurnHistoryMessagesForBot(bubbles, botA.ID, map[string]proto.BotContact{
		botA.ID: botA,
		botB.ID: botB,
	}, true)
	if len(msgs) != 3 {
		t.Fatalf("expected 3 messages, got %d", len(msgs))
	}
	if msgs[1].Role != "assistant" || !strings.Contains(msgs[1].Text, "24ms") {
		t.Fatalf("own past message should remain assistant, got %+v", msgs[1])
	}
	if msgs[2].Role != "user" || !strings.Contains(msgs[2].Text, "队友 PR 审查官 (@git) 发言") {
		t.Fatalf("teammate past message must be attributed, got %+v", msgs[2])
	}
}

func TestFourLayerEvolvableMemorySkillsAndDiskSync(t *testing.T) {
	dataDir := t.TempDir()
	wsDir := t.TempDir()
	st, err := store.New(dataDir, 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)

	botID := "bot_evo"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Plugins = []proto.PluginItem{{ID: "pl_memory", IsEnabled: true}}
		d.Bots = []proto.BotContact{{
			ID:               botID,
			Name:             "研发搭档",
			Handle:           "@dev",
			WorkspacePath:    wsDir,
			AutoUpdateMemory: true,
			SoulPrompt:       "初始人设",
			MemoryMarkdown:   "# MEMORY.md\n\n## 偏好与沟通风格\n- 以前使用 React 前端框架\n",
		}}
		return proto.DeltaPatch{}
	})
	st.SyncBotFiles(st.Snapshot().Bots[0])

	// 1. L0 Global USER.md
	_, changed, err := eng.UpdateUserProfile([]MemoryDiffOp{
		{Action: "add", Section: "技术栈与工作方式", Content: "主力语言是 Go、Swift 和 Kotlin"},
		{Action: "add", Section: "沟通偏好与雷区", Content: "先给结论，不要废话"},
	})
	if err != nil || !changed {
		t.Fatalf("UpdateUserProfile failed: changed=%v err=%v", changed, err)
	}
	if up := eng.ReadUserProfileMD(); !strings.Contains(up, "主力语言是 Go") {
		t.Fatalf("USER.md missing saved fact: %q", up)
	}

	// 2. L1 Conflict Resolution (UPDATE replaces old entry & archives superseded item into L2!)
	updatedBot, ok := eng.ApplyBotMemoryOps(botID, []MemoryDiffOp{
		{Action: "update", Section: memSecStyle, Replaces: "React 前端框架", Content: "现在已全面切换到 SwiftUI 与原生 Android View"},
		{Action: "add", Section: memSecLessons, Content: "修改并发状态前必须确认锁顺序避免死锁"},
	}, "测试进化")
	if !ok {
		t.Fatalf("expected ApplyBotMemoryOps changed=true")
	}
	if strings.Contains(updatedBot.MemoryMarkdown, "React 前端框架") {
		t.Fatalf("superseded memory should have been replaced in L1, got:\n%s", updatedBot.MemoryMarkdown)
	}
	if !strings.Contains(updatedBot.MemoryMarkdown, "SwiftUI 与原生 Android View") {
		t.Fatalf("updated memory missing in L1:\n%s", updatedBot.MemoryMarkdown)
	}

	// 3. L1 Budget Enforcement -> Cold eviction to L2 archive + BM25 CJK/Latin search
	topics := []string{
		"WebSocket 背压队列溢出后必须触发全量快照重同步",
		"SwiftUI 侧边栏采用瓷白曜黑发丝线边界规范",
		"Android 夜间主题通过 values-night 避免冷启动闪白",
		"PostgreSQL 慢查询阈值控制在 15ms 以内并加复合索引",
		"Redis 分布式锁需要设置续租看门狗防止脑裂",
		"Docker 多阶段构建精简生产镜像体积至 40MB",
		"Kubernetes 探针分离 readiness 与 liveness 避免雪崩",
		"Cloudflare 隧道透传时必须校验真实来源头防止绕过鉴权",
		"Noise NK 握手协议锁定安全底线绝不静默降级明文",
		"Git Worktree 隔离开发分支避免污染主仓库工作区",
		"Gradle 发布包开启 R8 混淆并使用独立签名密钥",
		"Apple Notarization 公证流程需附带 hardened runtime",
		"Markdown 流式渲染冻结前缀稳定块避免 O(N^2) 重排",
		"Go 守护进程异步初始化订阅探测使冷启动低于 80ms",
		"HKDF 密钥派生需检查信息字段长度避免截断缺陷",
		"NSD 局域网发现回调串行化处理防止竞态崩溃",
		"Playwright 端到端测试采用 8 分片并行加速 CI",
		"Prometheus 指标基数控制禁止将用户 ID 作为标签",
		"gRPC 双向流开启 keepalive 及时回收半开连接",
		"SQLite WAL 模式开启 busy_timeout 减少锁冲突",
		"OAuth2 PKCE 流程强制使用 S256 校验挑战码",
		"TypeScript 共享契约包避免跨端 JSON 字段漂移",
		"WebRTC ICE 候选收集优先直连再回退中继节点",
		"Linux cgroups v2 限制沙盒容器内存与 CPU 配额",
		"SVG 矢量图标系统禁用系统符号泄漏保持双端一致",
		"Metal 着色器管线预编译消除首帧掉帧卡顿",
		"Compose LazyColumn 稳定 key 消除列表重组闪烁",
		"HTTP/3 QUIC 连接迁移提升弱网移动端重连体验",
		"OpenTelemetry 链路追踪打通前端请求与后端协程",
		"GraphQL 查询复杂度限制防御恶意嵌套攻击",
		"Kafka 分区键按会话 ID 哈希保障单会话消息有序",
		"Elasticsearch 倒排索引配合中文分词提升检索召回",
		"Rust WASM 模块裁剪调试符号缩小首屏下载体积",
		"TLS 1.3 证书固定防范中间人代理窃听风险",
	}
	var bulkOps []MemoryDiffOp
	for _, tp := range topics {
		bulkOps = append(bulkOps, MemoryDiffOp{
			Action:  "add",
			Section: memSecDecision,
			Content: tp,
		})
	}
	updatedBot, _ = eng.ApplyBotMemoryOps(botID, bulkOps, "压力预算测试")
	if len(updatedBot.Memories) > maxHotMemoryBullets {
		t.Fatalf("L1 memory exceeded budget: %d > %d", len(updatedBot.Memories), maxHotMemoryBullets)
	}
	// Archived React entry & oldest evicted entries (e.g. WebSocket 背压) must be searchable in L2!
	hits := eng.SearchBotMemories(botID, "React 前端框架", 5)
	if len(hits) == 0 || hits[0].Tier != "L2_ARCHIVE" {
		t.Fatalf("expected archived superseded entry hit in L2_ARCHIVE, got %+v", hits)
	}
	recalled := eng.RecallRelevantArchiveMemories(botID, "WebSocket 背压", 3)
	if len(recalled) == 0 {
		t.Fatalf("expected L2 archive BM25 recall hits for 'WebSocket 背压'")
	}

	// 4. Forget removes from BOTH L1 and L2 (while preserving unrelated entries mentioning '前端')
	_, _ = eng.ApplyBotMemoryOps(botID, []MemoryDiffOp{{Action: "delete", Content: "React 前端框架"}}, "清理")
	for _, h := range eng.SearchBotMemories(botID, "React 前端框架", 5) {
		if strings.Contains(h.Text, "React") {
			t.Fatalf("expected forgotten React item removed from L1 & L2, still got %+v", h)
		}
	}
	if reactOnly := eng.SearchBotMemories(botID, "React", 5); len(reactOnly) != 0 {
		t.Fatalf("expected zero hits for forgotten 'React', got %+v", reactOnly)
	}

	// 5. L3 Procedural Skills (Save, Match, Sync to BotContact.Skills)
	sk, err := eng.SaveSkill(botID, "发版回归检查", "跑全量 race 测试并检查 diff", []string{"发版", "发布前检查"}, "1. 运行 go test -race ./...\n2. 检查 git status", false)
	if err != nil {
		t.Fatalf("SaveSkill: %v", err)
	}
	matched := eng.MatchRelevantSkills(botID, "帮我做一次发布前检查", 2)
	if len(matched) == 0 || matched[0].Slug != sk.Slug {
		t.Fatalf("expected matched skill %q, got %+v", sk.Slug, matched)
	}
	foundTag := false
	for _, s := range st.Snapshot().Bots[0].Skills {
		if s == "发版回归检查" {
			foundTag = true
		}
	}
	if !foundTag {
		t.Fatalf("expected skill name mirrored onto BotContact.Skills, got %+v", st.Snapshot().Bots[0].Skills)
	}

	// 6. Async LLM Reflector: skips trivial chit-chat, evolves on real turns
	reflectCalls := 0
	eng.SetMemoryReflectorForTest(func(ctx context.Context, bot proto.BotContact, userProfileMD, userPrompt, assistantReply, reactionEmoji string) (MemoryReflectionPlan, error) {
		reflectCalls++
		return MemoryReflectionPlan{
			Noop: false,
			BotOps: []MemoryDiffOp{
				{Action: "add", Section: memSecStyle, Content: "代码评审先列 P0 安全风险再给优化建议"},
			},
			UserOps: []MemoryDiffOp{
				{Action: "add", Section: "沟通偏好与雷区", Content: "不喜欢过多确认弹窗"},
			},
		}, nil
	})
	eng.reflectBotTurn(botID, "你好！", "你好，请问有什么可以帮您？")
	if reflectCalls != 0 {
		t.Fatalf("trivial greeting must NOT trigger LLM reflector, got %d calls", reflectCalls)
	}
	eng.reflectBotTurn(botID, "以后帮我做代码评审时，先列 P0 安全风险，别弹太多审批", "明白，以后都按这个节奏来。")
	if reflectCalls != 1 {
		t.Fatalf("expected 1 reflector call, got %d", reflectCalls)
	}
	if !strings.Contains(st.Snapshot().Bots[0].MemoryMarkdown, "先列 P0 安全风险") {
		t.Fatalf("expected evolved bot memory in MEMORY.md")
	}
	if !strings.Contains(eng.ReadUserProfileMD(), "不喜欢过多确认弹窗") {
		t.Fatalf("expected evolved user profile in USER.md")
	}

	// 7. Workspace isolation + bidirectional disk sync:
	// Bot MEMORY.md must NEVER be mirrored into shared <workspace>/.milo/bots/<id>/MEMORY.md,
	// while external edits to private ~/.milo/bots/<id>/{MEMORY,SOUL}.md still import cleanly back.
	wsMemPath := filepath.Join(wsDir, ".milo", "bots", botID, "MEMORY.md")
	if _, err := os.Stat(wsMemPath); err == nil {
		t.Fatalf("bot MEMORY.md must not be mirrored into shared workspace: %s", wsMemPath)
	}
	privMemPath := filepath.Join(dataDir, "bots", botID, "MEMORY.md")
	extMem := "# MEMORY.md\n\n## 外部编辑规则\n- 由本地 CLI 写入的新约定\n"
	if err := os.WriteFile(privMemPath, []byte(extMem), 0o600); err != nil {
		t.Fatalf("write external private MEMORY.md: %v", err)
	}
	soulPath := filepath.Join(dataDir, "bots", botID, "SOUL.md")
	if err := os.WriteFile(soulPath, []byte("由磁盘外部修改的新人设"), 0o600); err != nil {
		t.Fatalf("write external SOUL.md: %v", err)
	}
	synced, didSync := st.SyncBotFilesFromDisk(botID)
	if !didSync {
		t.Fatalf("expected SyncBotFilesFromDisk=true on external disk modification")
	}
	if !strings.Contains(synced.MemoryMarkdown, "由本地 CLI 写入的新约定") || synced.SoulPrompt != "由磁盘外部修改的新人设" {
		t.Fatalf("unexpected synced bot state: soul=%q mem=%q", synced.SoulPrompt, synced.MemoryMarkdown)
	}
	// Second immediate sync must be idempotent no-op
	if _, again := st.SyncBotFilesFromDisk(botID); again {
		t.Fatalf("expected second SyncBotFilesFromDisk to be no-op")
	}
}

func TestBotApprovalGateRollbackRoutinesAndExternalMCP(t *testing.T) {
	dataDir := t.TempDir()
	repoDir := t.TempDir()

	// Initialize a real temporary git repo for time-machine checkpoint + rollback test
	runGitCmd := func(args ...string) {
		t.Helper()
		cmd := exec.Command("git", args...)
		cmd.Dir = repoDir
		if out, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("git %v failed: %v\n%s", args, err, string(out))
		}
	}
	runGitCmd("init")
	runGitCmd("config", "user.email", "test@milo.local")
	runGitCmd("config", "user.name", "Milo Test")
	origFile := filepath.Join(repoDir, "app.txt")
	_ = os.WriteFile(origFile, []byte("version-1\n"), 0o644)
	runGitCmd("add", "-A")
	runGitCmd("commit", "-m", "init")

	st, err := store.New(dataDir, 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)

	botID := "bot_chief"
	convID := "conv_chief"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Plugins = []proto.PluginItem{
			{ID: "pl_memory", IsEnabled: true},
			{ID: "pl_bot_schedule", IsEnabled: true},
			{ID: "pl_mcp_gh", IsEnabled: true},
			{ID: "pl_rag", IsEnabled: true},
			{ID: "pl_code_exec", IsEnabled: true},
			{ID: "pl_mcp", IsEnabled: true},
			{ID: "pl_browser", IsEnabled: true},
		}
		d.Bots = []proto.BotContact{
			{ID: botID, Name: "幕僚长", Handle: "@chief", RoleKind: "DISPATCHER", Permission: "FULL_ACCESS", WorkspacePath: repoDir, AuthorizedPeerIDs: []string{"bot_dev"}},
			{ID: "bot_dev", Name: "工程师", Handle: "@dev", RoleKind: "SPECIALIST", Permission: "AUTO_EDIT", WorkspacePath: repoDir},
		}
		d.BotConversations = []proto.BotConversation{{
			ID:     convID,
			BotID:  botID,
			Kind:   "DISPATCHER",
			RunState: "RUNNING",
			Messages: []proto.BotChatBubble{
				{ID: "ba_live", IsFromUser: false, Text: "", DeliveryStatus: "REPLYING", SpeakerBotID: &botID},
			},
		}}
		return proto.DeltaPatch{}
	})

	// 1. Capture checkpoint, mutate tracked file + add untracked file, then invoke workspace_rollback tool!
	treeHash, err := gitops.CaptureTurnCheckpointWithMode(context.Background(), repoDir, convID, false)
	if err != nil || treeHash == "" {
		t.Fatalf("CaptureTurnCheckpointWithMode failed: hash=%q err=%v", treeHash, err)
	}
	eng.mu.Lock()
	eng.lastBotCheckpoints[convID] = botTurnCheckpoint{Workdir: repoDir, TreeHash: treeHash, SavedAt: time.Now()}
	eng.mu.Unlock()

	_ = os.WriteFile(origFile, []byte("version-broken\n"), 0o644)
	junkFile := filepath.Join(repoDir, "unwanted_new.txt")
	_ = os.WriteFile(junkFile, []byte("junk\n"), 0o644)

	tctx, err := eng.ResolveBotToolContext(botID, convID, repoDir, "FULL_ACCESS")
	if err != nil {
		t.Fatalf("ResolveBotToolContext: %v", err)
	}
	rbOut, rbStep, handled := eng.ExecuteBotTool(context.Background(), tctx, "workspace_rollback", `{"confirm":true}`)
	if !handled || rbStep.IsWarning {
		t.Fatalf("workspace_rollback failed: out=%q step=%+v", rbOut, rbStep)
	}
	gotContent, _ := os.ReadFile(origFile)
	if string(gotContent) != "version-1\n" {
		t.Fatalf("expected tracked file restored to version-1, got %q", string(gotContent))
	}
	if _, statErr := os.Stat(junkFile); !os.IsNotExist(statErr) {
		t.Fatalf("expected newly added file removed on rollback")
	}

	// 2. Self-programmable Routine + CronLabel sync + wake catch-up
	rtOut, rtStep, ok := eng.ExecuteBotTool(context.Background(), tctx, "routine_upsert", `{"title":"早间PR巡检","schedule":"每天 09:00","prompt":"检查未合并 PR","notify_only_if_changed":true}`)
	if !ok || rtStep.IsWarning || !strings.Contains(rtOut, "早间PR巡检") {
		t.Fatalf("routine_upsert failed: out=%q step=%+v", rtOut, rtStep)
	}
	if cl := st.Snapshot().Bots[0].CronLabel; cl == nil || !strings.Contains(*cl, "每天 09:00") {
		t.Fatalf("expected CronLabel synced from routine, got %v", cl)
	}
	routines := eng.ListBotRoutines(botID)
	if len(routines) != 1 {
		t.Fatalf("expected 1 saved routine, got %d", len(routines))
	}
	// Simulate Mac sleeping from 08:30 to 10:15 (missed 09:00) -> wake catch-up must trigger!
	prevTick := time.Date(2026, 12, 1, 8, 30, 0, 0, time.Local)
	nowWake := time.Date(2026, 12, 1, 10, 15, 0, 0, time.Local)
	if !isRoutineDueNow(routines[0], prevTick, nowWake) {
		t.Fatalf("expected wake catch-up to fire routine missed at 09:00")
	}

	// 3. Tool-level Bot Approval round-trip (only when user explicitly chooses APPROVAL)
	done := make(chan bool, 1)
	go func() {
		done <- eng.requestBotApproval(context.Background(), convID, nil, nil, "ba_live", "幕僚长", providers.PermissionRequest{
			ToolName: "run_shell",
			Title:    "执行命令",
			Detail:   "rm -rf /tmp/demo",
			Risk:     "执行命令",
		})
	}()
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		c := st.Snapshot().BotConversations[0]
		if c.RunState == "APPROVAL_PAUSED" && c.Messages[0].ApprovalCard != nil && c.Messages[0].ApprovalCard.Decision == "PENDING" {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if !eng.ResolveApproval(convID, "ba_live", true) {
		t.Fatalf("ResolveApproval returned false")
	}
	if approved := <-done; !approved {
		t.Fatalf("expected approved=true")
	}

	// 4. External MCP discovery from <dataDir>/mcp_servers.json (excluding "milo")
	mcpCfg, _ := json.Marshal(map[string]any{
		"mcpServers": map[string]any{
			"milo":   map[string]any{"command": "/bin/milo"},
			"notion": map[string]any{"command": "npx", "args": []string{"-y", "@notionhq/mcp"}},
		},
	})
	_ = os.WriteFile(filepath.Join(dataDir, "mcp_servers.json"), mcpCfg, 0o600)
	discovered := DiscoverExternalMCPServers(dataDir)
	hasNotion, hasMilo := false, false
	for _, s := range discovered {
		if s.Name == "notion" {
			hasNotion = true
		}
		if strings.EqualFold(s.Name, "milo") {
			hasMilo = true
		}
	}
	if !hasNotion || hasMilo {
		t.Fatalf("unexpected discovered MCP servers: notion=%v milo=%v list=%+v", hasNotion, hasMilo, discovered)
	}
}
