package orchestrator

import (
	"context"
	"fmt"
	"strings"
	"sync"
	"time"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

const maxTeammateCallDepth = 2

// TeammateTaskRequest specifies one sub-task delegated to a peer Bot.
type TeammateTaskRequest struct {
	Teammate string `json:"teammate"` // @handle, bot ID, or display name
	Task     string `json:"task"`
}

// TeammateTaskResult holds the verified result returned by a delegated peer Bot.
type TeammateTaskResult struct {
	TicketID    string `json:"ticketId"`
	BotID       string `json:"botId"`
	Name        string `json:"name"`
	Handle      string `json:"handle"`
	Model       string `json:"model"`
	Status      string `json:"status"` // DONE | FAILED
	Duration    string `json:"duration"`
	Output      string `json:"output"`
	DiffSummary string `json:"diffSummary,omitempty"`
	Error       string `json:"error,omitempty"`
}

// TeammatePipelineStage defines one sequential stage in a multi-Bot dependency pipeline.
type TeammatePipelineStage struct {
	Teammate        string `json:"teammate"`
	Stage           string `json:"stage,omitempty"`
	Task            string `json:"task"`
	ContinueOnError bool   `json:"continue_on_error,omitempty"`
}

// ListAuthorizedTeammates resolves the Bots a caller can dispatch to.
// For a DISPATCHER ("幕僚长"), ALL specialist/custom Bots in the workspace are automatically
// discoverable (core AuthorizedPeerIDs ordered first, followed by any user-created custom Bots),
// so newly created Bots are immediately routable without manual peer-list wiring.
func (e *Engine) ListAuthorizedTeammates(caller proto.BotContact, snap proto.WorkspaceSyncSnapshot) []proto.BotContact {
	allowed := make(map[string]bool, len(caller.AuthorizedPeerIDs))
	for _, pid := range caller.AuthorizedPeerIDs {
		if strings.TrimSpace(pid) != "" {
			allowed[pid] = true
		}
	}
	isDispatcher := strings.EqualFold(strings.TrimSpace(caller.RoleKind), "DISPATCHER")
	var core, extra []proto.BotContact
	for _, b := range snap.Bots {
		if b.ID == caller.ID {
			continue
		}
		if allowed[b.ID] {
			core = append(core, b)
		} else if isDispatcher || len(allowed) == 0 {
			extra = append(extra, b)
		}
	}
	return append(core, extra...)
}

func resolveTeammateBot(caller proto.BotContact, query string, snap proto.WorkspaceSyncSnapshot, e *Engine) (proto.BotContact, error) {
	q := strings.ToLower(strings.TrimSpace(query))
	if q == "" {
		return proto.BotContact{}, fmt.Errorf("teammate 不能为空，请指定队友的 @handle、名称或 ID")
	}
	peers := e.ListAuthorizedTeammates(caller, snap)
	if len(peers) == 0 {
		// Fallback to any other bot in workspace so ad-hoc collaboration still works.
		for _, b := range snap.Bots {
			if b.ID != caller.ID {
				peers = append(peers, b)
			}
		}
	}
	qNoAt := strings.TrimPrefix(q, "@")
	for _, p := range peers {
		if strings.ToLower(p.ID) == q ||
			strings.ToLower(p.Handle) == q ||
			strings.TrimPrefix(strings.ToLower(p.Handle), "@") == qNoAt ||
			strings.ToLower(strings.TrimSpace(p.Name)) == q {
			return p, nil
		}
	}
	for _, p := range peers {
		if strings.Contains(strings.ToLower(p.Name), qNoAt) ||
			strings.Contains(strings.ToLower(p.RoleTag), qNoAt) ||
			strings.Contains(strings.ToLower(p.Handle), qNoAt) {
			return p, nil
		}
	}
	var avail []string
	for _, p := range peers {
		avail = append(avail, fmt.Sprintf("%s(%s)", p.Name, p.Handle))
	}
	return proto.BotContact{}, fmt.Errorf("未找到队友 %q（可选队友：%s）", query, strings.Join(avail, "、"))
}

// AskTeammate invokes a real peer Bot with that peer's own Identity, SOUL.md, MEMORY.md, Model,
// Workspace, and Tools, while recording a live BotTicketItem & ProcessStep in the caller's conversation.
func (e *Engine) AskTeammate(
	ctx context.Context,
	toolCtx BotToolContext,
	teammateQuery, task string,
) TeammateTaskResult {
	if toolCtx.Depth >= maxTeammateCallDepth {
		return TeammateTaskResult{
			Status: "FAILED",
			Error:  "已达最大跨 Bot 协作深度上限，避免递归调用",
		}
	}
	task = strings.TrimSpace(task)
	if task == "" {
		return TeammateTaskResult{Status: "FAILED", Error: "task 不能为空"}
	}
	snap := e.store.Snapshot()
	peer, err := resolveTeammateBot(toolCtx.Bot, teammateQuery, snap, e)
	if err != nil {
		return TeammateTaskResult{Status: "FAILED", Error: err.Error()}
	}
	// Bidirectional sync from disk before running peer
	if refreshed, ok := e.store.SyncBotFilesFromDisk(peer.ID); ok {
		peer = refreshed
	}

	prov, model, peerEffort, _, peerFast := resolveBotDefaultEngine(peer, snap.ProviderSubscriptions, snap.ModelCatalog)

	// Respect caller permission ceiling so a READ_ONLY caller cannot escalate through a FULL_ACCESS peer.
	peerPerm := clampPermissionCeiling(peer.Permission, toolCtx.Permission)
	peerWorkdir := gitops.EnsureDirectoryExists(peer.WorkspacePath)
	if strings.TrimSpace(peer.WorkspacePath) == "" || peer.WorkspacePath == "~/Workspace" {
		if toolCtx.Workdir != "" {
			peerWorkdir = toolCtx.Workdir
		}
	}

	ticketID := e.store.NextID("tk")
	ticketTitle := fmt.Sprintf("%s · %s", peer.Name, truncateOneLine(task, 28))
	engineLabel := strings.TrimSpace(prov + " · " + model)
	tk := proto.BotTicketItem{
		ID:         ticketID,
		Title:      ticketTitle,
		EngineName: engineLabel,
		Status:     "RUNNING",
		Summary:    "正在协作执行…",
	}

	if toolCtx.Conv.ID != "" {
		e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if store.SameBotConversationOwner(d.BotConversations[i], toolCtx.Conv) {
					c := d.BotConversations[i]
					c.Tickets = append([]proto.BotTicketItem{tk}, c.Tickets...)
					setBotLiveExpression(&c, fmt.Sprintf("正在协作 · %s 推进中…", peer.Name), BotExpression{
						Emoji:  "🤝",
						Action: "dispatch_conduct",
					})
					c.MessageSeq++
					d.BotConversations[i] = c
					return proto.DeltaPatch{BotConv: &c}
				}
			}
			return proto.DeltaPatch{}
		})
	}

	t0 := time.Now()
	preTree, _ := gitops.CaptureTurnCheckpointWithMode(ctx, peerWorkdir, toolCtx.Conv.ID+"_"+ticketID, peerPerm == "READ_ONLY")

	inSideChat := toolCtx.SideChatID != nil && strings.TrimSpace(*toolCtx.SideChatID) != ""
	peerToolCtx := BotToolContext{
		Bot:        peer,
		Conv:       toolCtx.Conv,
		TopicID:    toolCtx.TopicID,
		SideChatID: toolCtx.SideChatID,
		BubbleID:   toolCtx.BubbleID,
		Workdir:    peerWorkdir,
		Permission: peerPerm,
		Plugins:    snap.Plugins,
		Depth:      toolCtx.Depth + 1,
	}
	peerCustomTools, peerToolNames := e.BuildBotToolSpecs(peerToolCtx)
	var peerRecalled []string
	if !inSideChat && e.isPluginEnabled(snap.Plugins, "pl_memory") {
		peerRecalled = e.RecallRelevantArchiveMemories(peer.ID, task, 4)
	}
	peerSys := BuildBotSystemContext(BotPromptContext{
		Bot:                 peer,
		Conv:                toolCtx.Conv,
		InSideChat:          inSideChat,
		Plugins:             snap.Plugins,
		Workdir:             peerWorkdir,
		GitBranch:           gitops.CurrentBranch(peerWorkdir),
		EffectivePermission: peerPerm,
		UserProfileMD:       e.ReadUserProfileMD(),
		RecalledMemories:    peerRecalled,
		MatchedSkills:       e.MatchRelevantSkills(peer.ID, task, 2),
		AvailableToolNames:  peerToolNames,
		MemoryEnabled:       e.isPluginEnabled(snap.Plugins, "pl_memory"),
		Now:                 time.Now(),
	})

	delegatedPrompt := fmt.Sprintf(
		"[队友协作任务 · 来自 %s (%s)]\n%s\n\n请基于你的专业职责与工作区实证给出清晰、可直接验收的结论。",
		toolCtx.Bot.Name, toolCtx.Bot.Handle, task,
	)

	cctx, cancel := context.WithTimeout(ctx, 4*time.Minute)
	defer cancel()
	var peerCallbacks providers.StreamCallbacks
	if normalizeBotPermission(peerPerm) == "APPROVAL" && toolCtx.Conv.ID != "" && toolCtx.BubbleID != "" {
		peerCallbacks.OnPermissionRequest = func(pctx context.Context, r providers.PermissionRequest) bool {
			return e.requestBotApproval(pctx, toolCtx.Conv.ID, toolCtx.TopicID, toolCtx.SideChatID, toolCtx.BubbleID, peer.Name, r)
		}
	}
	res := providers.RunTurn(cctx, providers.TurnRequest{
		BotID:              peer.ID,
		Provider:           prov,
		Model:              model,
		ReasoningEffort:    peerEffort,
		Permission:         peerPerm,
		FastMode:           peerFast,
		SystemPrompt:       peerSys,
		Prompt:             delegatedPrompt,
		Workdir:            peerWorkdir,
		UploadsDir:         e.store.UploadsDir(),
		AllowFallback:      false,
		MiloMCP:            e.miloBotMCPConfigWithScope(peer, toolCtx.Conv, peerWorkdir, peerPerm, peerToolCtx.BubbleID, peerToolCtx.Depth),
		ExternalMCPServers: e.externalMCPServersForPerm(snap.Plugins, peerPerm, toolCtx.Conv.ID != ""),
		CustomTools:        peerCustomTools,
		ExecuteCustomTool: func(tctx context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
			return e.ExecuteBotTool(tctx, peerToolCtx, name, rawArgs)
		},
	}, peerCallbacks)

	durMs := time.Since(t0).Milliseconds()
	dur := fmt.Sprintf("%.1fs", float64(durMs)/1000.0)
	status := "DONE"
	cleanedOut, _, _ := StripMoodTags(res.FullText)
	outText := strings.TrimSpace(cleanedOut)
	errStr := ""
	if res.Error != nil {
		errStr = res.Error.Error()
		if outText == "" || cctx.Err() != nil {
			status = "FAILED"
			if outText == "" {
				outText = "执行失败：" + errStr
			}
		}
	}

	e.RecordRoutingOutcome(toolCtx.Bot.ID, peer.ID, task, status == "DONE", durMs)

	var diffFiles []proto.ProjectDiffFile
	var addN, delN int
	if peerPerm != "READ_ONLY" {
		diffFiles, addN, delN = gitops.ComputeDualDiffs(context.Background(), peerWorkdir, preTree)
	}
	diffSummary := ""
	if len(diffFiles) > 0 && (addN > 0 || delN > 0) {
		diffSummary = fmt.Sprintf("+%d -%d (%d 个文件)", addN, delN, len(diffFiles))
	}

	summaryLine := truncateOneLine(outText, 64)
	if diffSummary != "" {
		summaryLine = diffSummary + " · " + summaryLine
	}

	if toolCtx.Conv.ID != "" {
		e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if store.SameBotConversationOwner(d.BotConversations[i], toolCtx.Conv) {
					c := d.BotConversations[i]
					for ti := range c.Tickets {
						if c.Tickets[ti].ID == ticketID {
							c.Tickets[ti].Status = status
							c.Tickets[ti].Summary = summaryLine
							break
						}
					}
					c.MessageSeq++
					d.BotConversations[i] = c
					return proto.DeltaPatch{BotConv: &c}
				}
			}
			return proto.DeltaPatch{}
		})
	}

	if !inSideChat && status == "DONE" && peer.AutoUpdateMemory && e.isPluginEnabled(snap.Plugins, "pl_memory") {
		peerID := peer.ID
		e.spawnBackground(func(_ context.Context) {
			e.reflectBotTurn(peerID, task, outText)
		})
	}

	usedModel := model
	if res.ModelUsed != "" {
		usedModel = res.ModelUsed
	}
	return TeammateTaskResult{
		TicketID:    ticketID,
		BotID:       peer.ID,
		Name:        peer.Name,
		Handle:      peer.Handle,
		Model:       usedModel,
		Status:      status,
		Duration:    dur,
		Output:      truncateUTF8WithSuffix(outText, 12000, "\n…（输出已截断）"),
		DiffSummary: diffSummary,
		Error:       errStr,
	}
}

// DispatchTeammatesParallel runs multiple teammate tasks concurrently and returns all ticket results.
func (e *Engine) DispatchTeammatesParallel(
	ctx context.Context,
	toolCtx BotToolContext,
	tasks []TeammateTaskRequest,
) []TeammateTaskResult {
	if len(tasks) == 0 {
		return nil
	}
	if len(tasks) > 6 {
		tasks = tasks[:6]
	}
	results := make([]TeammateTaskResult, len(tasks))
	var wg sync.WaitGroup
	for i, t := range tasks {
		wg.Add(1)
		go func(idx int, req TeammateTaskRequest) {
			defer wg.Done()
			results[idx] = e.AskTeammate(ctx, toolCtx, req.Teammate, req.Task)
		}(i, t)
	}
	wg.Wait()
	return results
}

// DispatchTeammatesPipeline executes dependent multi-Bot stages sequentially (e.g. Design -> Implement -> Review),
// automatically passing each stage's verified output & diff summary into the next stage's task context.
func (e *Engine) DispatchTeammatesPipeline(
	ctx context.Context,
	toolCtx BotToolContext,
	stages []TeammatePipelineStage,
) []TeammateTaskResult {
	if len(stages) == 0 {
		return nil
	}
	if len(stages) > 5 {
		stages = stages[:5]
	}
	results := make([]TeammateTaskResult, 0, len(stages))
	var priorSummary strings.Builder

	for idx, st := range stages {
		if ctx.Err() != nil {
			results = append(results, TeammateTaskResult{
				Name:   st.Teammate,
				Status: "FAILED",
				Error:  "上下文已取消",
			})
			break
		}
		stageTask := strings.TrimSpace(st.Task)
		if priorSummary.Len() > 0 {
			if strings.Contains(stageTask, "{{prev_output}}") {
				stageTask = strings.ReplaceAll(stageTask, "{{prev_output}}", priorSummary.String())
			} else {
				stageTask = fmt.Sprintf("[前序阶段交付结果]\n%s\n\n[本阶段任务（%d/%d）]\n%s", priorSummary.String(), idx+1, len(stages), stageTask)
			}
		}
		if st.Stage != "" {
			stageTask = fmt.Sprintf("阶段「%s」：%s", strings.TrimSpace(st.Stage), stageTask)
		}
		res := e.AskTeammate(ctx, toolCtx, st.Teammate, stageTask)
		results = append(results, res)

		if res.Status == "FAILED" {
			if !st.ContinueOnError {
				break
			}
			fmt.Fprintf(&priorSummary, "- 阶段 %d (%s %s) 失败：%s\n", idx+1, res.Name, res.Handle, res.Error)
			continue
		}
		fmt.Fprintf(&priorSummary, "- 阶段 %d (%s %s)", idx+1, res.Name, res.Handle)
		if res.DiffSummary != "" {
			fmt.Fprintf(&priorSummary, " [代码改动 %s]", res.DiffSummary)
		}
		fmt.Fprintf(&priorSummary, "：\n%s\n\n", truncateUTF8WithSuffix(res.Output, 3000, "…"))
	}
	return results
}

func normalizeBotPermission(p string) string {
	trimmed := strings.ToUpper(strings.TrimSpace(p))
	switch trimmed {
	case "":
		return ""
	case "READ_ONLY":
		return "READ_ONLY"
	case "APPROVAL":
		return "APPROVAL"
	case "AUTO_EDIT":
		return "AUTO_EDIT"
	case "FULL_ACCESS":
		return "FULL_ACCESS"
	default:
		return "READ_ONLY"
	}
}

func permissionRank(p string) int {
	switch normalizeBotPermission(p) {
	case "READ_ONLY":
		return 0
	case "APPROVAL":
		return 1
	case "AUTO_EDIT":
		return 2
	case "FULL_ACCESS":
		return 3
	default:
		return 0
	}
}

func clampPermissionCeiling(peerPerm, callerPerm string) string {
	normPeer := normalizeBotPermission(peerPerm)
	normCaller := normalizeBotPermission(callerPerm)
	if normCaller == "" {
		return normPeer
	}
	if normPeer == "" {
		return normCaller
	}
	if permissionRank(normPeer) > permissionRank(normCaller) {
		return normCaller
	}
	return normPeer
}
