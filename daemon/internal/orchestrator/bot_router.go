package orchestrator

import (
	"encoding/json"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

// TeammateCapabilityCard summarizes everything a Dispatcher needs to accurately decide
// which Bot should own which kind of task (including user-created custom Bots).
type TeammateCapabilityCard struct {
	ID            string   `json:"id"`
	Name          string   `json:"name"`
	Handle        string   `json:"handle"`
	RoleTag       string   `json:"roleTag"`
	Category      string   `json:"category,omitempty"`
	RoleKind      string   `json:"roleKind"`
	Skills        []string `json:"skills,omitempty"`
	SavedSkillSOP []string `json:"savedSkillSops,omitempty"`
	SoulSummary   string   `json:"soulSummary"`
	Permission    string   `json:"permission"`
	WorkspacePath string   `json:"workspacePath,omitempty"`
	Provider      string   `json:"provider"`
	Model         string   `json:"model"`
	RunState      string   `json:"runState"`
	IsCorePeer    bool     `json:"isCorePeer"`
	SuccessCount  int      `json:"successCount,omitempty"`
	FailCount     int      `json:"failCount,omitempty"`
	AvgLatencySec float64  `json:"avgLatencySec,omitempty"`
}

// RoutingCandidate is one scored candidate Bot for a concrete user request.
type RoutingCandidate struct {
	Card    TeammateCapabilityCard `json:"card"`
	Score   float64                `json:"score"`
	Reasons []string               `json:"reasons"`
	Caveats []string               `json:"caveats,omitempty"`
}

// RoutingStage suggests one step in a recommended sequential pipeline.
type RoutingStage struct {
	Stage   string `json:"stage"`
	BotName string `json:"botName"`
	Handle  string `json:"handle"`
	Purpose string `json:"purpose"`
}

// RoutingRecommendation provides deterministic pre-turn routing intelligence to a Dispatcher Bot.
type RoutingRecommendation struct {
	Topology        string             `json:"topology"` // DIRECT_SELF | SINGLE_DELEGATE | PARALLEL_DISPATCH | PIPELINE_CHAIN
	TopologyReason  string             `json:"topologyReason"`
	DetectedIntents []string           `json:"detectedIntents,omitempty"`
	Candidates      []RoutingCandidate `json:"candidates"`
	SuggestedStages []RoutingStage     `json:"suggestedStages,omitempty"`
}

// RoutingStatRecord tracks historical dispatch performance per peer Bot so routing improves over time.
type RoutingStatRecord struct {
	BotID         string   `json:"botId"`
	SuccessCount  int      `json:"successCount"`
	FailCount     int      `json:"failCount"`
	TotalDurMs    int64    `json:"totalDurMs"`
	RecentTopics  []string `json:"recentTopics,omitempty"`
	LastUpdatedMs int64    `json:"lastUpdatedMs"`
}

type taskIntentKind string

const (
	intentDesign      taskIntentKind = "架构与方案设计"
	intentImplement   taskIntentKind = "编码实现与修复"
	intentReview      taskIntentKind = "代码与PR审查"
	intentResearch    taskIntentKind = "调研与资料检索"
	intentSocialIntel taskIntentKind = "社媒情报与抓取汇报"
	intentOps         taskIntentKind = "运维与部署排障"
	intentContent     taskIntentKind = "文案与内容创作"
	intentData        taskIntentKind = "数据与数据库分析"
	intentSimple      taskIntentKind = "简单问答咨询"
)

type intentRule struct {
	kind       taskIntentKind
	promptCues []string
	botCues    []string
	needsWrite bool
}

var dispatchIntentRules = []intentRule{
	{
		kind:       intentDesign,
		promptCues: []string{"架构", "设计", "重构方案", "模块边界", "技术方案", "性能瓶颈", "性能分析", "系统设计", "选型", "rfc", "architecture", "design", "bottleneck", "refactor plan"},
		botCues:    []string{"架构", "设计", "重构", "性能", "边界", "系统", "arch", "architect", "design"},
		needsWrite: false,
	},
	{
		kind:       intentImplement,
		promptCues: []string{"实现", "开发", "写代码", "编码", "修复", "改bug", "修bug", "新增功能", "落地", "改造", "补测试", "写单测", "联调", "implement", "build feature", "fix bug", "code", "write test"},
		botCues:    []string{"全栈", "工程师", "开发", "实现", "编码", "修复", "测试", "联调", "前端", "后端", "dev", "engineer", "fullstack", "coder"},
		needsWrite: true,
	},
	{
		kind:       intentReview,
		promptCues: []string{"审查", "review", "diff", "pr", "拉取请求", "代码质量", "安全隐患", "竞态", "回归检查", "code review", "audit", "分支", "合入前", "检查变更"},
		botCues:    []string{"审查", "review", "git", "diff", "pr", "ci", "安全", "审计", "回归", "质量", "竞态", "audit"},
		needsWrite: false,
	},
	{
		kind:       intentResearch,
		promptCues: []string{"调研", "对比", "竞品", "搜索", "查资料", "最新", "新闻", "报告", "分析市场", "研究", "research", "compare", "benchmark", "investigate"},
		botCues:    []string{"调研", "研究", "竞品", "情报", "检索", "市场", "宏观", "汇报", "research", "analyst", "intel"},
		needsWrite: false,
	},
	{
		kind:       intentSocialIntel,
		promptCues: []string{"x.com", "x上", "x 上", "x平台", "x 平台", "twitter", "推特", "推文", "爬取", "抓取", "热榜", "舆情", "热点", "大v", "博主", "美股", "股价", "ai板块", "行情", "社媒", "reddit", "小红书", "微博", "hacker news"},
		botCues:    []string{"x.com", "x探长", "于x", "对x", "@x", "twitter", "推特", "推文", "爬取", "抓取", "爬虫", "探长", "情报", "舆情", "热榜", "热点", "社媒", "美股", "行情", "汇报"},
		needsWrite: false,
	},
	{
		kind:       intentOps,
		promptCues: []string{"部署", "容器", "docker", "k8s", "nginx", "ssh", "服务器", "日志", "监控", "告警", "ci/cd", "pipeline", "deploy", "ops", "infra"},
		botCues:    []string{"运维", "部署", "容器", "监控", "服务器", "infra", "devops", "sre", "ops"},
		needsWrite: true,
	},
	{
		kind:       intentContent,
		promptCues: []string{"文案", "文章", "周报", "纪要", "润色", "翻译", "公众号", "推特", "公告", "release note", "copywriting", "blog", "draft", "summary"},
		botCues:    []string{"文案", "写作", "纪要", "产品", "内容", "编辑", "翻译", "writer", "copy", "pm", "editor"},
		needsWrite: false,
	},
	{
		kind:       intentData,
		promptCues: []string{"sql", "数据库", "索引", "慢查询", "表结构", "迁移", "数据分析", "报表", "schema", "database", "query", "postgres", "sqlite"},
		botCues:    []string{"数据", "数据库", "索引", "查询", "sql", "dba", "data", "analytics"},
		needsWrite: false,
	},
}

func detectTaskIntents(prompt string) ([]taskIntentKind, bool) {
	lower := strings.ToLower(strings.TrimSpace(prompt))
	if lower == "" {
		return nil, false
	}
	var matched []taskIntentKind
	needsWrite := false
	for _, r := range dispatchIntentRules {
		for _, cue := range r.promptCues {
			if strings.Contains(lower, cue) {
				matched = append(matched, r.kind)
				if r.needsWrite {
					needsWrite = true
				}
				break
			}
		}
	}
	return matched, needsWrite
}

func (e *Engine) routingStatsPath(dispatcherBotID string) string {
	safe := safeIdentifier(dispatcherBotID)
	if safe == "" {
		return ""
	}
	return filepath.Join(e.store.DataDir(), "bots", safe, "routing_stats.json")
}

type cachedRoutingStats struct {
	exists bool
	mtime  int64
	size   int64
	stats  map[string]RoutingStatRecord
}

func cloneRoutingStatsMap(src map[string]RoutingStatRecord) map[string]RoutingStatRecord {
	out := make(map[string]RoutingStatRecord, len(src))
	for k, v := range src {
		out[k] = v
	}
	return out
}

func (e *Engine) loadRoutingStats(dispatcherBotID string) map[string]RoutingStatRecord {
	e.memoryMu.Lock()
	defer e.memoryMu.Unlock()
	p := e.routingStatsPath(dispatcherBotID)
	if p == "" {
		return map[string]RoutingStatRecord{}
	}
	var exists bool
	var mtime, size int64
	if st, sErr := os.Stat(p); sErr == nil && !st.IsDir() {
		exists = true
		mtime = st.ModTime().UnixNano()
		size = st.Size()
	}
	if e.routingStatsCache != nil {
		if c, ok := e.routingStatsCache[p]; ok && c.exists == exists && c.mtime == mtime && c.size == size {
			return cloneRoutingStatsMap(c.stats)
		}
	}
	m := map[string]RoutingStatRecord{}
	if exists {
		if raw, err := os.ReadFile(p); err == nil && len(raw) > 0 {
			var parsed map[string]RoutingStatRecord
			if json.Unmarshal(raw, &parsed) == nil && parsed != nil {
				m = parsed
			}
		}
	}
	if e.routingStatsCache == nil {
		e.routingStatsCache = make(map[string]cachedRoutingStats)
	}
	e.routingStatsCache[p] = cachedRoutingStats{
		exists: exists,
		mtime:  mtime,
		size:   size,
		stats:  cloneRoutingStatsMap(m),
	}
	return m
}

// RecordRoutingOutcome persists peer dispatch performance so the Dispatcher learns which Bot
// performs reliably on which kinds of work over time.
func (e *Engine) RecordRoutingOutcome(dispatcherBotID, peerBotID, taskSummary string, success bool, durMs int64) {
	if safeIdentifier(dispatcherBotID) == "" || safeIdentifier(peerBotID) == "" {
		return
	}
	e.memoryMu.Lock()
	defer e.memoryMu.Unlock()
	p := e.routingStatsPath(dispatcherBotID)
	m := map[string]RoutingStatRecord{}
	if raw, err := os.ReadFile(p); err == nil && len(raw) > 0 {
		_ = json.Unmarshal(raw, &m)
	}
	rec := m[peerBotID]
	rec.BotID = peerBotID
	if success {
		rec.SuccessCount++
	} else {
		rec.FailCount++
	}
	if durMs > 0 {
		rec.TotalDurMs += durMs
	}
	if topic := truncateOneLine(taskSummary, 42); topic != "" {
		rec.RecentTopics = append([]string{topic}, rec.RecentTopics...)
		if len(rec.RecentTopics) > 8 {
			rec.RecentTopics = rec.RecentTopics[:8]
		}
	}
	rec.LastUpdatedMs = time.Now().UnixMilli()
	m[peerBotID] = rec
	if rawOut, err := json.MarshalIndent(m, "", "  "); err == nil {
		_ = writeFileAtomic(p, rawOut, 0o600)
	}
	if e.routingStatsCache != nil {
		delete(e.routingStatsCache, p)
	}
}

// BuildTeammateCapabilityCards builds rich capability profiles for every Bot a caller can dispatch to.
func (e *Engine) BuildTeammateCapabilityCards(caller proto.BotContact, snap proto.WorkspaceSyncSnapshot) []TeammateCapabilityCard {
	peers := e.ListAuthorizedTeammates(caller, snap)
	if len(peers) == 0 {
		return nil
	}
	coreSet := make(map[string]bool, len(caller.AuthorizedPeerIDs))
	for _, pid := range caller.AuthorizedPeerIDs {
		coreSet[pid] = true
	}
	stats := e.loadRoutingStats(caller.ID)

	cards := make([]TeammateCapabilityCard, 0, len(peers))
	for _, p := range peers {
		soulSum := strings.TrimSpace(p.SoulPrompt)
		if soulSum == "" {
			soulSum = DefaultPersonaForBot(p)
		}
		soulSum = truncateOneLine(soulSum, 120)

		var sopNames []string
		for _, sk := range e.ListSkills(p.ID) {
			if sk.BotID == p.ID {
				sopNames = append(sopNames, sk.Name)
			}
		}

		st := stats[p.ID]
		avgSec := 0.0
		totalRuns := st.SuccessCount + st.FailCount
		if totalRuns > 0 && st.TotalDurMs > 0 {
			avgSec = math.Round((float64(st.TotalDurMs)/float64(totalRuns)/1000.0)*10) / 10
		}

		liveState := computeLiveBotRunState(snap.BotConversations, p.ID)
		if liveState == "IDLE" && strings.TrimSpace(p.RunState) != "" {
			liveState = strings.TrimSpace(p.RunState)
		}

		cards = append(cards, TeammateCapabilityCard{
			ID:            p.ID,
			Name:          p.Name,
			Handle:        p.Handle,
			RoleTag:       p.RoleTag,
			Category:      p.Category,
			RoleKind:      p.RoleKind,
			Skills:        append([]string(nil), p.Skills...),
			SavedSkillSOP: sopNames,
			SoulSummary:   soulSum,
			Permission:    p.Permission,
			WorkspacePath: p.WorkspacePath,
			Provider:      p.ProviderName,
			Model:         p.Model,
			RunState:      liveState,
			IsCorePeer:    coreSet[p.ID],
			SuccessCount:  st.SuccessCount,
			FailCount:     st.FailCount,
			AvgLatencySec: avgSec,
		})
	}
	return cards
}

// RecommendTeammatesForTask deterministically scores all candidate Bots against a concrete prompt
// using BM25 capability matching, intent/permission alignment, workspace hint matching, and
// historical routing reliability, and recommends the optimal dispatch topology.
func (e *Engine) RecommendTeammatesForTask(caller proto.BotContact, prompt string, snap proto.WorkspaceSyncSnapshot) RoutingRecommendation {
	cards := e.BuildTeammateCapabilityCards(caller, snap)
	return e.RecommendTeammatesForTaskWithCards(caller, prompt, snap, cards)
}

// RecommendTeammatesForTaskWithCards reuses already-computed teammate capability cards so a single
// Bot turn never scans skills and routing stats twice.
func (e *Engine) RecommendTeammatesForTaskWithCards(caller proto.BotContact, prompt string, snap proto.WorkspaceSyncSnapshot, cards []TeammateCapabilityCard) RoutingRecommendation {
	if len(cards) == 0 {
		return RoutingRecommendation{
			Topology:       "DIRECT_SELF",
			TopologyReason: "当前没有可调度的其他专职队友，由你直接高质量完成。",
		}
	}

	trimmed := strings.TrimSpace(prompt)
	lowerPrompt := strings.ToLower(trimmed)
	intents, needsWrite := detectTaskIntents(trimmed)
	intentLabels := make([]string, 0, len(intents))
	for _, it := range intents {
		intentLabels = append(intentLabels, string(it))
	}

	// Fast check for trivial greetings / tiny single-fact questions -> DIRECT_SELF
	if isTrivialChitChat(trimmed) || (len([]rune(trimmed)) <= 16 && len(intents) == 0 && !strings.Contains(trimmed, "@")) {
		return RoutingRecommendation{
			Topology:       "DIRECT_SELF",
			TopologyReason: "这是轻量/简单问题，无需派发工单，由你直接秒答最省时。",
		}
	}

	// Build BM25 corpus over each Bot's complete profile
	docs := make([]string, len(cards))
	botByID := make(map[string]proto.BotContact, len(snap.Bots))
	for _, b := range snap.Bots {
		botByID[b.ID] = b
	}
	for i, c := range cards {
		var sb strings.Builder
		// Weight Name + RoleTag + SoulSummary higher than generic boilerplate default skills.
		coreIdentity := c.Name + " " + c.Handle + " " + c.RoleTag + " " + c.Category + " " + c.SoulSummary
		sb.WriteString(coreIdentity + " " + coreIdentity + " ")
		for _, sk := range c.Skills {
			if sk == "代码与文档分析" || sk == "宿主机 CLI 执行" {
				continue
			}
			sb.WriteString(sk + " ")
		}
		sb.WriteString(strings.Join(c.SavedSkillSOP, " ") + " ")
		if fullBot, ok := botByID[c.ID]; ok && fullBot.MemoryMarkdown != "" {
			sb.WriteString(truncateOneLine(fullBot.MemoryMarkdown, 600))
		}
		docs[i] = sb.String()
	}
	bm25Scores := bm25ScoreDocs(trimmed, docs)
	stats := e.loadRoutingStats(caller.ID)

	candidates := make([]RoutingCandidate, 0, len(cards))
	for i, c := range cards {
		score := bm25Scores[i] * 1.4
		var reasons []string
		var caveats []string

		if bm25Scores[i] >= 0.8 {
			reasons = append(reasons, fmt.Sprintf("画像/技能语义高匹配(%.1f)", bm25Scores[i]))
		}

		// Explicit @mention or name match by user gets top priority
		if matchesBotHandleMention(lowerPrompt, c.Handle) ||
			(c.Name != "" && strings.Contains(lowerPrompt, strings.ToLower(c.Name))) {
			score += 12.0
			reasons = append(reasons, "用户明确点名")
		}

		// Intent-to-capability alignment
		profileLower := strings.ToLower(c.Name + " " + c.Handle + " " + c.RoleTag + " " + c.Category + " " + strings.Join(c.Skills, " ") + " " + strings.Join(c.SavedSkillSOP, " ") + " " + c.SoulSummary)
		for _, intent := range intents {
			for _, rule := range dispatchIntentRules {
				if rule.kind != intent {
					continue
				}
				hits := 0
				for _, bc := range rule.botCues {
					if strings.Contains(profileLower, bc) {
						hits++
					}
				}
				if hits > 0 {
					boost := math.Min(6.5, 3.0+float64(hits)*1.2)
					score += boost
					reasons = append(reasons, "专长契合「"+string(intent)+"」")
				}
			}
		}

		// Workspace path alignment (if prompt names a repo folder matching this Bot's bound workspace)
		if wsBase := strings.ToLower(filepath.Base(strings.TrimRight(strings.TrimSpace(c.WorkspacePath), "/"))); wsBase != "" && wsBase != "workspace" && wsBase != "." {
			if strings.Contains(lowerPrompt, wsBase) {
				score += 4.0
				reasons = append(reasons, "已绑定目标工作区 "+wsBase)
			}
		}

		// Permission fitness check
		perm := strings.ToUpper(strings.TrimSpace(c.Permission))
		if needsWrite {
			switch perm {
			case "FULL_ACCESS":
				score += 2.0
				reasons = append(reasons, "具备完全执行权限")
			case "AUTO_EDIT":
				score += 1.5
				reasons = append(reasons, "具备自动改码权限")
			case "READ_ONLY":
				score -= 4.0
				caveats = append(caveats, "当前为只读权限，无法直接改文件")
			case "APPROVAL":
				caveats = append(caveats, "写操作需审批，适合评审/方案而非大段直接改码")
			}
		}

		// Historical reliability evolution from routing_stats.json
		if st, ok := stats[c.ID]; ok {
			total := st.SuccessCount + st.FailCount
			if total >= 2 {
				rate := float64(st.SuccessCount) / float64(total)
				if rate >= 0.8 {
					score += 1.2
					reasons = append(reasons, fmt.Sprintf("历史派工成功率 %.0f%%(%d/%d)", rate*100, st.SuccessCount, total))
				} else if rate < 0.5 {
					score -= 1.5
					caveats = append(caveats, fmt.Sprintf("近期派工失败偏高(%d/%d)", st.FailCount, total))
				}
			}
			// Boost if recent successful topics overlap with current prompt
			for _, rt := range st.RecentTopics {
				if tokenJaccard(trimmed, rt) >= 0.25 {
					score += 1.5
					reasons = append(reasons, "曾处理过相似任务")
					break
				}
			}
		}

		if strings.EqualFold(c.RunState, "RUNNING") {
			score -= 0.8
			caveats = append(caveats, "当前正忙")
		}

		candidates = append(candidates, RoutingCandidate{
			Card:    c,
			Score:   math.Round(score*100) / 100,
			Reasons: reasons,
			Caveats: caveats,
		})
	}

	sort.SliceStable(candidates, func(i, j int) bool {
		if candidates[i].Score != candidates[j].Score {
			return candidates[i].Score > candidates[j].Score
		}
		if candidates[i].Card.IsCorePeer != candidates[j].Card.IsCorePeer {
			return candidates[i].Card.IsCorePeer
		}
		return candidates[i].Card.Name < candidates[j].Card.Name
	})

	// Determine optimal dispatch topology:
	// 1. PIPELINE_CHAIN when task spans dependent stages (e.g. Research/Intel -> Design -> Implement -> Review)
	hasDesign := containsIntent(intents, intentDesign)
	hasImpl := containsIntent(intents, intentImplement)
	hasReview := containsIntent(intents, intentReview)
	hasIntel := containsIntent(intents, intentSocialIntel) || containsIntent(intents, intentResearch)
	hasSequentialCue := (strings.Contains(lowerPrompt, "先") && (strings.Contains(lowerPrompt, "再") || strings.Contains(lowerPrompt, "然后") || strings.Contains(lowerPrompt, "接着") || strings.Contains(lowerPrompt, "最后"))) ||
		strings.Contains(lowerPrompt, "根据调研") || strings.Contains(lowerPrompt, "根据结果") || strings.Contains(lowerPrompt, "step 1")

	pickBestForIntent := func(target taskIntentKind, used map[string]bool) *TeammateCapabilityCard {
		var best *TeammateCapabilityCard
		bestScore := -1.0
		for _, cand := range candidates {
			if used[cand.Card.ID] {
				continue
			}
			prof := strings.ToLower(cand.Card.Name + " " + cand.Card.Handle + " " + cand.Card.RoleTag + " " + strings.Join(cand.Card.Skills, " ") + " " + cand.Card.SoulSummary)
			s := 0.0
			for _, rule := range dispatchIntentRules {
				if rule.kind == target {
					for _, bc := range rule.botCues {
						if strings.Contains(prof, bc) {
							s += 2.0
						}
					}
				}
			}
			if target == intentImplement && (cand.Card.Permission == "FULL_ACCESS" || cand.Card.Permission == "AUTO_EDIT") {
				s += 1.5
			}
			if s > bestScore && s > 0 {
				bestScore = s
				cp := cand.Card
				best = &cp
			}
		}
		return best
	}

	var stages []RoutingStage
	if (hasDesign && hasImpl) || (hasImpl && hasReview) || (hasDesign && hasReview) || (hasSequentialCue && hasIntel && (hasDesign || hasImpl)) {
		used := map[string]bool{}
		if hasIntel && hasSequentialCue {
			if b := pickBestForIntent(intentSocialIntel, used); b != nil {
				used[b.ID] = true
				stages = append(stages, RoutingStage{Stage: "1. 情报抓取与调研", BotName: b.Name, Handle: b.Handle, Purpose: "采集一手外部资料与舆情信号"})
			} else if b := pickBestForIntent(intentResearch, used); b != nil {
				used[b.ID] = true
				stages = append(stages, RoutingStage{Stage: "1. 资料调研与分析", BotName: b.Name, Handle: b.Handle, Purpose: "检索事实证据与竞品分析"})
			}
		}
		if hasDesign {
			if b := pickBestForIntent(intentDesign, used); b != nil {
				used[b.ID] = true
				stages = append(stages, RoutingStage{Stage: fmt.Sprintf("%d. 方案与边界设计", len(stages)+1), BotName: b.Name, Handle: b.Handle, Purpose: "厘清模块边界、权衡取舍与改造蓝图"})
			}
		}
		if hasImpl {
			if b := pickBestForIntent(intentImplement, used); b != nil {
				used[b.ID] = true
				stages = append(stages, RoutingStage{Stage: fmt.Sprintf("%d. 代码实现与验证", len(stages)+1), BotName: b.Name, Handle: b.Handle, Purpose: "按蓝图落地代码并跑通单元测试"})
			}
		}
		if hasReview {
			if b := pickBestForIntent(intentReview, used); b != nil {
				used[b.ID] = true
				stages = append(stages, RoutingStage{Stage: fmt.Sprintf("%d. 变更与安全审查", len(stages)+1), BotName: b.Name, Handle: b.Handle, Purpose: "核查 Diff、并发竞态、安全边界与回归风险"})
			}
		}
	}

	if len(stages) >= 2 {
		return RoutingRecommendation{
			Topology:        "PIPELINE_CHAIN",
			TopologyReason:  "任务跨越多个先后依赖阶段，建议用 `dispatch_teammates_pipeline` 按顺序接力推进（上一阶段结论自动传给下一阶段）。",
			DetectedIntents: intentLabels,
			Candidates:      candidates,
			SuggestedStages: stages,
		}
	}

	// 2. PARALLEL_DISPATCH when multiple independent intent families and >=2 genuinely strong distinct specialists match
	// (avoid summoning a weak runner-up when #1 dominates overwhelmingly, e.g. 31.9 vs 5.2).
	topScore := 0.0
	if len(candidates) > 0 {
		topScore = candidates[0].Score
	}
	highMatches := 0
	for i, c := range candidates {
		if c.Score >= 4.2 && (i == 0 || c.Score >= topScore*0.35 || c.Score >= 8.0) {
			highMatches++
		}
	}
	distinctFamilies := countDistinctIntentFamilies(intents)
	explicitParallel := strings.Contains(lowerPrompt, "并行") || strings.Contains(lowerPrompt, "同时") || strings.Contains(lowerPrompt, "一起") || strings.Contains(lowerPrompt, "分别")
	if (distinctFamilies >= 2 && highMatches >= 2) || (explicitParallel && highMatches >= 2) {
		return RoutingRecommendation{
			Topology:        "PARALLEL_DISPATCH",
			TopologyReason:  "任务包含多个可独立推进的专业维度，建议用 `dispatch_teammates_parallel` 并发派发给多位高匹配队友再由你汇总。",
			DetectedIntents: intentLabels,
			Candidates:      candidates,
		}
	}

	// 3. SINGLE_DELEGATE when one specialist clearly fits
	if len(candidates) > 0 && candidates[0].Score >= 3.2 {
		top := candidates[0]
		return RoutingRecommendation{
			Topology:        "SINGLE_DELEGATE",
			TopologyReason:  fmt.Sprintf("「%s（%s）」与本任务高度匹配（评分 %.1f），建议用 `ask_teammate` 精准派发。", top.Card.Name, top.Card.Handle, top.Score),
			DetectedIntents: intentLabels,
			Candidates:      candidates,
		}
	}

	// 4. Otherwise no specialist strongly fits -> DIRECT_SELF (never force-delegate to a mismatched Bot!)
	return RoutingRecommendation{
		Topology:        "DIRECT_SELF",
		TopologyReason:  "当前没有明显对口的专职队友（或属于通用目标），请由你直接高质量处理，不要勉强派给不对口的 Bot。",
		DetectedIntents: intentLabels,
		Candidates:      candidates,
	}
}

func containsIntent(list []taskIntentKind, target taskIntentKind) bool {
	for _, it := range list {
		if it == target {
			return true
		}
	}
	return false
}

func countDistinctIntentFamilies(list []taskIntentKind) int {
	seen := make(map[string]bool, len(list))
	for _, it := range list {
		switch it {
		case intentResearch, intentSocialIntel:
			seen["intel"] = true
		default:
			seen[string(it)] = true
		}
	}
	return len(seen)
}

// matchesBotHandleMention checks whether prompt mentions @handle cleanly without falsely matching
// email addresses or domains like foo@x.com.
func matchesBotHandleMention(lowerPrompt, handle string) bool {
	h := strings.ToLower(strings.TrimSpace(handle))
	if h == "" {
		return false
	}
	start := 0
	for {
		idx := strings.Index(lowerPrompt[start:], h)
		if idx < 0 {
			return false
		}
		abs := start + idx
		leftOK := abs == 0 || !isASCIIAlphaNum(lowerPrompt[abs-1])
		end := abs + len(h)
		rightOK := end >= len(lowerPrompt) || (!isASCIIAlphaNum(lowerPrompt[end]) && lowerPrompt[end] != '.')
		if leftOK && rightOK {
			return true
		}
		start = abs + len(h)
		if start >= len(lowerPrompt) {
			return false
		}
	}
}

func isASCIIAlphaNum(b byte) bool {
	return (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9') || b == '_'
}

// FormatDispatcherRoutingBrief renders the full teammate capability matrix and this turn's smart
// routing analysis for injection into the Dispatcher Bot's system prompt.
func FormatDispatcherRoutingBrief(rec *RoutingRecommendation, cards []TeammateCapabilityCard) string {
	if len(cards) == 0 {
		return ""
	}
	var sb strings.Builder
	sb.WriteString("[幕僚长专属 · 团队能力矩阵与精准派工规则]\n")
	sb.WriteString("你是总控幕僚长，核心职责之一是**一眼分辨什么任务该给哪个 Bot、什么任务该并行/串行、什么任务该自己直接做**：\n")
	sb.WriteString("1. **先看能力边界再派工**：绝不把编码实施硬塞给只读/审查型 Bot，也不把 Diff/安全审查塞给无关领域 Bot；如果没有对口专职 Bot，直接由你亲自高质量完成。\n")
	sb.WriteString("2. **三种派工武器按拓扑选用**：\n")
	sb.WriteString("   - 简单问题 / 无对口专职 → **直接自答**，零浪费；\n")
	sb.WriteString("   - 单领域深度任务 → **`ask_teammate`** 精准指派给最对口的 1 位队友；\n")
	sb.WriteString("   - 多领域互不依赖 / 交叉视角 → **`dispatch_teammates_parallel`** 并发派给多位队友；\n")
	sb.WriteString("   - 有先后依赖的完整交付（如 架构设计 → 编码实现 → PR审查）→ **`dispatch_teammates_pipeline`** 串行接力，自动把上一步产出与 Diff 传给下一步！\n\n")

	sb.WriteString("当前全部可调度队友完整画像（含用户自建 Bot）：\n")
	for _, c := range cards {
		fmt.Fprintf(&sb, "- **%s（%s）** | 定位：%s", c.Name, c.Handle, c.RoleTag)
		if c.Category != "" {
			fmt.Fprintf(&sb, "（%s）", c.Category)
		}
		if len(c.Skills) > 0 {
			fmt.Fprintf(&sb, " | 技能：%s", strings.Join(c.Skills, "、"))
		}
		if len(c.SavedSkillSOP) > 0 {
			fmt.Fprintf(&sb, " | 已沉淀 SOP：%s", strings.Join(c.SavedSkillSOP, "、"))
		}
		fmt.Fprintf(&sb, " | 权限：%s | 引擎：%s/%s", c.Permission, c.Provider, c.Model)
		if c.WorkspacePath != "" {
			fmt.Fprintf(&sb, " | 工作区：%s", c.WorkspacePath)
		}
		if c.SuccessCount+c.FailCount > 0 {
			fmt.Fprintf(&sb, " | 历史战绩：%d成/%d败(均%.1fs)", c.SuccessCount, c.FailCount, c.AvgLatencySec)
		}
		if c.SoulSummary != "" {
			fmt.Fprintf(&sb, "\n  人设摘要：%s", c.SoulSummary)
		}
		sb.WriteString("\n")
	}

	if rec != nil {
		sb.WriteString("\n[本轮任务智能路由预判（供你拍板参考）]\n")
		if len(rec.DetectedIntents) > 0 {
			fmt.Fprintf(&sb, "- 识别到的任务意图：%s\n", strings.Join(rec.DetectedIntents, " + "))
		}
		fmt.Fprintf(&sb, "- 推荐协作拓扑：**%s** — %s\n", rec.Topology, rec.TopologyReason)
		if len(rec.SuggestedStages) > 0 {
			sb.WriteString("- 建议流水线阶段：\n")
			for _, st := range rec.SuggestedStages {
				fmt.Fprintf(&sb, "  * %s → %s（%s）：%s\n", st.Stage, st.BotName, st.Handle, st.Purpose)
			}
		}
		limit := min(4, len(rec.Candidates))
		if limit > 0 {
			sb.WriteString("- 候选队友匹配排序：\n")
			for i := 0; i < limit; i++ {
				cand := rec.Candidates[i]
				if cand.Score <= 0 && i >= 2 {
					continue
				}
				line := fmt.Sprintf("  %d) %s（%s）评分 %.1f", i+1, cand.Card.Name, cand.Card.Handle, cand.Score)
				if len(cand.Reasons) > 0 {
					line += " · 优势：" + strings.Join(cand.Reasons, "；")
				}
				if len(cand.Caveats) > 0 {
					line += " · 注意：" + strings.Join(cand.Caveats, "；")
				}
				sb.WriteString(line + "\n")
			}
		}
	}
	return strings.TrimSpace(sb.String())
}
