package orchestrator

import (
	"context"
	"errors"
	"fmt"
	"log"
	"runtime/debug"
	"strings"
	"sync"
	"time"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

// SendToSubagentRequest delivers a follow-up prompt or mid-turn course correction to an existing delegated subagent.
type SendToSubagentRequest struct {
	ParentSessionID string `json:"parentSessionId"`
	SubagentID      string `json:"subagentId"`
	Message         string `json:"message"`
	Mode            string `json:"mode,omitempty"` // "queue" (default) | "steer" | "interrupt"
	Wait            *bool  `json:"wait,omitempty"` // default true
	Wakeup          string `json:"wakeup,omitempty"`
	TimeoutSec      int    `json:"timeoutSec,omitempty"`
}

// SubagentDiffReport exposes structured git diff details for a delegated subagent's workspace/worktree.
type SubagentDiffReport struct {
	SubagentID     string                `json:"subagentId"`
	Title          string                `json:"title"`
	Provider       string                `json:"provider"`
	Model          string                `json:"model"`
	WorktreePath   string                `json:"worktreePath,omitempty"`
	WorktreeBranch string                `json:"worktreeBranch,omitempty"`
	DiffAdded      int                   `json:"diffAdded"`
	DiffRemoved    int                   `json:"diffRemoved"`
	Files          []proto.ProjectDiffFile `json:"files,omitempty"`
	Summary        string                `json:"summary"`
}

// DebateRequest launches a native Go multi-round blind cross-model debate & consensus engine.
type DebateRequest struct {
	ParentSessionID string   `json:"parentSessionId"`
	Topic           string   `json:"topic"`
	Models          []string `json:"models,omitempty"`     // default: 2 contrasting enabled models
	Rounds          int      `json:"rounds,omitempty"`     // default 2 (Round 1 blind, Round 2 cross-exam), max 3
	JudgeModel      string   `json:"judgeModel,omitempty"` // optional 3rd judge model for final verdict
	Isolation       string   `json:"isolation,omitempty"`  // default "read_only"
	Wait            *bool    `json:"wait,omitempty"`       // default true
	Wakeup          string   `json:"wakeup,omitempty"`     // when wait=false, default "all_done"
	TimeoutSec      int      `json:"timeoutSec,omitempty"`
}

// DebateRoundEntry records one participant's output for a single debate round.
type DebateRoundEntry struct {
	Round      int    `json:"round"`
	SubagentID string `json:"subagentId"`
	Label      string `json:"label"`
	Provider   string `json:"provider"`
	Model      string `json:"model"`
	Duration   string `json:"duration,omitempty"`
	Output     string `json:"output"`
	Error      string `json:"error,omitempty"`
}

// DebateResult summarizes all rounds and optional judge verdict of a native cross-model debate.
type DebateResult struct {
	DebateID        string                 `json:"debateId"`
	ParentSessionID string                 `json:"parentSessionId"`
	Topic           string                 `json:"topic"`
	Status          string                 `json:"status"` // RUNNING | COMPLETED | FAILED
	RoundsCompleted int                    `json:"roundsCompleted"`
	Participants    []DelegateSubagentResult `json:"participants"`
	Transcript      []DebateRoundEntry     `json:"transcript,omitempty"`
	JudgeVerdict    *DelegateSubagentResult `json:"judgeVerdict,omitempty"`
	SummaryMarkdown string                 `json:"summaryMarkdown,omitempty"`
}

// SendToSubagent continues an existing child subagent with full conversation history & ProviderSessionID,
// supporting mid-turn "steer", "interrupt", and "queue" modes.
func (e *Engine) SendToSubagent(ctx context.Context, req SendToSubagentRequest) (DelegateSubagentResult, error) {
	parentID := strings.TrimSpace(req.ParentSessionID)
	childID := strings.TrimSpace(req.SubagentID)
	msg := strings.TrimSpace(req.Message)
	if parentID == "" || childID == "" {
		return DelegateSubagentResult{}, errors.New("parentSessionId and subagentId are required")
	}
	if msg == "" {
		return DelegateSubagentResult{}, errors.New("message is required")
	}

	child, ok := e.lookupSession(childID)
	if !ok {
		return DelegateSubagentResult{}, fmt.Errorf("subagent %q not found", childID)
	}
	if child.IsLocked || child.IsArchived {
		return DelegateSubagentResult{}, errors.New("subagent session is not editable")
	}
	if child.ParentSessionID == nil || *child.ParentSessionID != parentID {
		return DelegateSubagentResult{}, errors.New("subagent does not belong to this parent session")
	}

	mode := strings.ToLower(strings.TrimSpace(req.Mode))
	if mode == "" {
		mode = "queue"
	}

	// Coordinate with any currently running turn on this child subagent.
	e.mu.Lock()
	existingRun := e.delegatedRuns[childID]
	existingCancel := e.sessionCancels[childID]
	e.mu.Unlock()

	if child.IsRunning || existingRun != nil {
		switch mode {
		case "steer", "interrupt":
			if existingCancel != nil {
				existingCancel()
			}
			if existingRun != nil {
				select {
				case <-existingRun.done:
				case <-time.After(3 * time.Second):
				case <-ctx.Done():
					return DelegateSubagentResult{}, ctx.Err()
				}
			}
			if mode == "steer" && !strings.HasPrefix(msg, "[中途纠偏指令]") {
				msg = "[中途纠偏指令] " + msg
			}
		default: // queue: wait for active turn to finish cleanly before starting follow-up
			if existingRun != nil {
				select {
				case <-existingRun.done:
				case <-ctx.Done():
					return DelegateSubagentResult{}, ctx.Err()
				}
			}
		}
	}

	// Re-read fresh child state after waiting/interrupting.
	child, ok = e.lookupSession(childID)
	if !ok {
		return DelegateSubagentResult{}, fmt.Errorf("subagent %q disappeared", childID)
	}
	snap := e.store.Snapshot()
	providers.SeedModelCatalogIfEmpty(snap.ModelCatalog)

	var projPath string
	if child.ProjectID != nil {
		for _, pr := range snap.Projects {
			if pr.ID == *child.ProjectID {
				projPath = pr.WorkspacePath
				break
			}
		}
	}

	userMsgID := e.store.NextID("sa_u")
	asstMsgID := e.store.NextID("sa_a")
	runID := e.store.NextID("dfollow")

	var historyMsgs []proto.TurnMessage
	started := false
	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if d.Sessions[i].ID != childID {
				continue
			}
			s := &d.Sessions[i]
			if s.IsLocked || s.IsArchived || s.ParentSessionID == nil || *s.ParentSessionID != parentID || s.MessageSeq != child.MessageSeq {
				return proto.DeltaPatch{}
			}
			started = true
			manualEff := sessionUsesManualEffort(d.ModelCatalog, s.ProviderName, s.ModelName, s.ReasoningEffort)
			effLbl := LocalizedEffortLabel(s.ReasoningEffort, s.ProviderName)
			var effPtr *string
			if manualEff {
				ec := effLbl
				effPtr = &ec
			}
			tag := formatSessionModelTag(s.ProviderName, s.ModelName, effLbl, manualEff)
			pCopy := s.ProviderName
			mCopy := s.ModelName

			s.Messages = append(s.Messages,
				proto.ChatMessage{
					ID:        userMsgID,
					IsUser:    true,
					Text:      msg,
					Timestamp: "刚刚",
				},
				proto.ChatMessage{
					ID:           asstMsgID,
					IsUser:       false,
					Text:         "",
					Timestamp:    "刚刚",
					ModelTag:     &tag,
					ProviderName: &pCopy,
					ModelName:    &mCopy,
					EffortLabel:  effPtr,
				},
			)
			historyMsgs = buildTurnHistoryMessages(s.Messages)
			activeMsgCopy := asstMsgID
			s.IsRunning = true
			s.ActiveMessageID = &activeMsgCopy
			s.SubagentStatus = "RUNNING"
			s.UpdatedAt = "进行中"
			s.UpdatedAtMs = time.Now().UnixMilli()
			s.MessageSeq++
			cp := *s
			return proto.DeltaPatch{Session: &cp}
		}
		return proto.DeltaPatch{}
	})

	if !started {
		return DelegateSubagentResult{}, errors.New("subagent changed or is not editable")
	}
	childCtx, childCancel := context.WithCancel(context.Background())
	role := ""
	if child.SubagentRoleBadge != nil {
		role = *child.SubagentRoleBadge
	}
	runState := &delegatedRunState{
		parentID: parentID,
		done:     make(chan struct{}),
		result: DelegateSubagentResult{
			SubagentID:      childID,
			ParentSessionID: parentID,
			Title:           child.Title,
			Role:            role,
			Provider:        child.ProviderName,
			Model:           child.ModelName,
			Status:          "RUNNING",
			WorktreeBranch:  child.WorktreeBranch,
		},
	}

	e.mu.Lock()
	e.sessionCancels[childID] = childCancel
	e.activeChatRuns[childID] = runID
	e.delegatedRuns[childID] = runState
	e.mu.Unlock()

	wait := true
	if req.Wait != nil {
		wait = *req.Wait
	}
	if !wait {
		wMode := normalizeWakeupMode(req.Wakeup, false)
		if wMode != WakeupNone {
			e.registerWakeupBarrier(parentID, []string{childID}, wMode, "子代理追问 · "+child.Title)
		}
	}

	go e.executeSubagentFollowUp(
		childCtx, childCancel, runID, parentID, childID, asstMsgID,
		child, projPath, snap.Settings, snap.Plugins, msg, historyMsgs, runState,
	)

	if !wait {
		return runState.result, nil
	}
	timeout := defaultDelegateWaitTimeout
	if req.TimeoutSec > 0 {
		timeout = time.Duration(req.TimeoutSec) * time.Second
	}
	return e.waitForDelegatedRun(ctx, runState, timeout, false)
}

func (e *Engine) executeSubagentFollowUp(
	ctx context.Context,
	cancel context.CancelFunc,
	runID, parentID, childID, asstMsgID string,
	child proto.ChatSession,
	projPath string,
	settings proto.ExecutionSettings,
	plugins []proto.PluginItem,
	prompt string,
	historyMsgs []proto.TurnMessage,
	runState *delegatedRunState,
) {
	startedAt := time.Now()
	role := ""
	if child.SubagentRoleBadge != nil {
		role = *child.SubagentRoleBadge
	}
	finalResult := DelegateSubagentResult{
		SubagentID:      childID,
		ParentSessionID: parentID,
		Title:           child.Title,
		Role:            role,
		Provider:        child.ProviderName,
		Model:           child.ModelName,
		Status:          "FAILED",
		WorktreeBranch:  child.WorktreeBranch,
	}

	defer func() {
		if r := recover(); r != nil {
			log.Printf("[orchestrator] PANIC recovered in executeSubagentFollowUp(child=%s): %v\n%s", childID, r, string(debug.Stack()))
			finalResult.Status = "FAILED"
			finalResult.Error = fmt.Sprintf("子代理追问异常恢复：%v", r)
		}
		cancel()
		e.mu.Lock()
		if e.activeChatRuns[childID] == runID {
			delete(e.sessionCancels, childID)
			delete(e.activeChatRuns, childID)
		}
		runState.result = finalResult
		e.mu.Unlock()
		close(runState.done)
		e.onDelegatedChildSettled(childID, finalResult)
		time.AfterFunc(30*time.Minute, func() {
			e.mu.Lock()
			if cur, ok := e.delegatedRuns[childID]; ok && cur == runState {
				delete(e.delegatedRuns, childID)
			}
			e.mu.Unlock()
		})
	}()

	workdir := strings.TrimSpace(child.WorktreePath)
	wtBranch := child.WorktreeBranch
	if workdir == "" {
		workdir, wtBranch = e.resolveSessionWorkdir(ctx, child, projPath, "LOCAL", "", settings)
	}
	preTree, _ := gitops.CaptureTurnCheckpointWithMode(ctx, workdir, childID, child.PlanMode || child.Permission == "READ_ONLY")
	coal := newSessionDeltaCoalescer(e.store, childID, asstMsgID)
	thinkCoal := newSessionThinkingCoalescer(e.store, childID, asstMsgID)
	var steps []proto.BotProcessStep

	workerMCP := e.miloWorkerMCPConfig(parentID, childID)
	childSys := e.buildChatSystemPrompt(child, workdir, plugins, nil)
	if childSys != "" {
		childSys += "\n"
	}
	childSys += "你是 Milo 主会话委派的独立子代理，正在继续同一子任务的多轮协作。请结合前文直接回应最新追问或纠偏指令。"
	if workerMCP != nil {
		childSys += "\n你可以使用共享黑板工具（blackboard_put / blackboard_get / blackboard_list / claim_file / release_file）与其他并行子代理共享发现并避免文件修改冲突。"
	}

	res := providers.RunTurn(ctx, providers.TurnRequest{
		Provider:          child.ProviderName,
		Model:             child.ModelName,
		ReasoningEffort:   child.ReasoningEffort,
		Permission:        child.Permission,
		PlanMode:          child.PlanMode,
		SystemPrompt:      childSys,
		Prompt:            prompt,
		Messages:          historyMsgs,
		Workdir:           workdir,
		UploadsDir:        e.store.UploadsDir(),
		ProviderSessionID: child.ProviderSessionID,
		MiloMCP:           workerMCP,
	}, providers.StreamCallbacks{
		OnTextDelta:     func(delta string) { coal.Append(delta) },
		OnThinkingDelta: func(delta string) { thinkCoal.Append(delta) },
		OnProcessStep: func(st proto.BotProcessStep) {
			coal.Flush()
			steps = providers.UpsertProcessStep(steps, st)
			emitSessionProcessStep(e.store, childID, asstMsgID, st)
		},
		OnSessionBound: func(psid string) {
			e.store.UpdateNoEmit(func(d *store.DiskState) {
				for i := range d.Sessions {
					if currentChatTurn(&d.Sessions[i], childID, asstMsgID) {
						d.Sessions[i].ProviderSessionID = psid
					}
				}
			})
		},
		OnPermissionRequest: func(pctx context.Context, r providers.PermissionRequest) bool {
			thinkCoal.Flush()
			coal.Flush()
			return e.requestChatApproval(pctx, childID, asstMsgID, r)
		},
	})
	thinkCoal.CloseAndFlush()
	coal.CloseAndFlush()

	durMs := res.DurationMs
	if durMs <= 0 {
		durMs = time.Since(startedAt).Milliseconds()
	}
	durLabel := formatSubagentDuration(startedAt, durMs)
	finalText := strings.TrimSpace(res.FullText)
	subStatus := "NEEDS_REVIEW"
	errStr := ""
	if ctx.Err() != nil {
		subStatus = "COMPLETED"
		durLabel = "已停止"
		if finalText == "" {
			finalText = "_（子代理已停止）_"
		}
		errStr = "cancelled"
	} else if res.Error != nil {
		subStatus = "FAILED"
		errStr = res.Error.Error()
		finalText = formatTurnStreamFailure(finalText, res.Error, "子代理执行失败：")
	}

	recordRunTokenUsage(e.store, res, "", "", prompt, finalText, false)

	isRepo := gitops.IsGitRepo(workdir)
	var diffFiles []proto.ProjectDiffFile
	var addN, delN int
	if !child.PlanMode && child.Permission != "READ_ONLY" && isRepo {
		diffFiles, addN, delN = gitops.ComputeDualDiffs(context.Background(), workdir, preTree)
	}

	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if !currentChatTurn(&d.Sessions[i], childID, asstMsgID) {
				continue
			}
			d.Sessions[i].IsRunning = false
			d.Sessions[i].ActiveMessageID = nil
			d.Sessions[i].HasUnreadCompletion = true
			d.Sessions[i].UpdatedAt = "刚刚"
			d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
			d.Sessions[i].SubagentStatus = subStatus
			d.Sessions[i].DurationLabel = &durLabel
			if addN > 0 || delN > 0 || len(diffFiles) > 0 {
				d.Sessions[i].DiffAdded = addN
				d.Sessions[i].DiffRemoved = delN
				if isRepo {
					d.Sessions[i].DiffFiles = diffFiles
				}
			}
			if res.ProviderSessionID != "" {
				d.Sessions[i].ProviderSessionID = res.ProviderSessionID
			}
			for mi := range d.Sessions[i].Messages {
				if d.Sessions[i].Messages[mi].ID != asstMsgID {
					continue
				}
				d.Sessions[i].Messages[mi].Text = finalText
				if strings.TrimSpace(res.ThinkingText) != "" && len(res.ThinkingText) >= len(d.Sessions[i].Messages[mi].ThinkingText) {
					d.Sessions[i].Messages[mi].ThinkingText = res.ThinkingText
				}
				if len(steps) > 0 {
					merged := append([]proto.BotProcessStep(nil), d.Sessions[i].Messages[mi].ProcessSteps...)
					for _, st := range steps {
						merged = providers.UpsertProcessStep(merged, st)
					}
					d.Sessions[i].Messages[mi].ProcessSteps = settleRunningSteps(merged, ctx.Err() != nil)
				} else if len(d.Sessions[i].Messages[mi].ProcessSteps) > 0 {
					d.Sessions[i].Messages[mi].ProcessSteps = settleRunningSteps(d.Sessions[i].Messages[mi].ProcessSteps, ctx.Err() != nil)
				}
			}
			d.Sessions[i].MessageSeq++
			cp := d.Sessions[i]
			return proto.DeltaPatch{Session: &cp}
		}
		return proto.DeltaPatch{}
	})

	finalResult = DelegateSubagentResult{
		SubagentID:      childID,
		ParentSessionID: parentID,
		Title:           child.Title,
		Role:            role,
		Provider:        child.ProviderName,
		Model:           child.ModelName,
		Status:          subStatus,
		DurationLabel:   durLabel,
		Output:          truncateRunes(finalText, maxDelegatedOutputRunes),
		Error:           errStr,
		DiffAdded:       addN,
		DiffRemoved:     delN,
		WorktreeBranch:  wtBranch,
	}
}

// InspectSubagentDiff returns the live git diff summary & hunks for a delegated subagent.
func (e *Engine) InspectSubagentDiff(parentSessionID, subagentID string) (SubagentDiffReport, error) {
	pid := strings.TrimSpace(parentSessionID)
	cid := strings.TrimSpace(subagentID)
	if pid == "" || cid == "" {
		return SubagentDiffReport{}, errors.New("parentSessionId and subagentId are required")
	}
	s, ok := e.lookupSession(cid)
	if !ok {
		return SubagentDiffReport{}, fmt.Errorf("subagent %q not found", cid)
	}
	if s.ParentSessionID == nil || *s.ParentSessionID != pid {
		return SubagentDiffReport{}, errors.New("subagent does not belong to this parent session")
	}
	files := append([]proto.ProjectDiffFile(nil), s.DiffFiles...)
	addN, delN := s.DiffAdded, s.DiffRemoved
	if s.WorktreePath != "" && gitops.IsGitRepo(s.WorktreePath) && len(files) == 0 {
		liveFiles, la, ld := gitops.ComputeDualDiffs(context.Background(), s.WorktreePath, "")
		if len(liveFiles) > 0 {
			files, addN, delN = liveFiles, la, ld
		}
	}
	// Cap total hunk payload for LLM consumption (~16KB).
	const maxHunkBudget = 16 * 1024
	used := 0
	for i := range files {
		rem := maxHunkBudget - used
		if rem <= 0 {
			files[i].Hunk = "…（已省略剩余 diff，可进入子代理查看）"
			continue
		}
		if len(files[i].Hunk) > rem {
			files[i].Hunk = files[i].Hunk[:rem] + "\n…（已截断）"
		}
		used += len(files[i].Hunk)
	}
	summary := fmt.Sprintf("无工作区改动（+%d -%d）", addN, delN)
	if len(files) > 0 || addN > 0 || delN > 0 {
		summary = fmt.Sprintf("共改动 %d 个文件（+%d -%d）", len(files), addN, delN)
		if s.WorktreeBranch != "" {
			summary += " · 分支 " + s.WorktreeBranch
		}
	}
	return SubagentDiffReport{
		SubagentID:     s.ID,
		Title:          s.Title,
		Provider:       s.ProviderName,
		Model:          s.ModelName,
		WorktreePath:   s.WorktreePath,
		WorktreeBranch: s.WorktreeBranch,
		DiffAdded:      addN,
		DiffRemoved:    delN,
		Files:          files,
		Summary:        summary,
	}, nil
}

// pickContrastingDebateModels selects 2 healthy enabled models from distinct provider families when none are specified.
func pickContrastingDebateModels(models []OrchestratorModelInfo) []string {
	var healthy []OrchestratorModelInfo
	for _, m := range models {
		if m.QuotaStatus != "exhausted" {
			healthy = append(healthy, m)
		}
	}
	if len(healthy) == 0 {
		healthy = models
	}
	var picked []string
	seenProv := map[string]bool{}
	for _, m := range healthy {
		if !seenProv[m.Provider] {
			seenProv[m.Provider] = true
			picked = append(picked, m.Name)
			if len(picked) == 2 {
				return picked
			}
		}
	}
	for _, m := range healthy {
		already := false
		for _, p := range picked {
			if p == m.Name {
				already = true
				break
			}
		}
		if !already {
			picked = append(picked, m.Name)
			if len(picked) == 2 {
				return picked
			}
		}
	}
	return picked
}

// RunDebate executes a native Go multi-round blind cross-model debate (Round 1 blind -> Round 2+ anonymous critique -> optional judge).
func (e *Engine) RunDebate(ctx context.Context, req DebateRequest) (DebateResult, error) {
	parentID := strings.TrimSpace(req.ParentSessionID)
	topic := strings.TrimSpace(req.Topic)
	if parentID == "" {
		return DebateResult{}, errors.New("parentSessionId is required")
	}
	if topic == "" {
		return DebateResult{}, errors.New("topic is required")
	}
	parentSess, ok := e.lookupSession(parentID)
	if !ok {
		return DebateResult{}, fmt.Errorf("parent session %q not found", parentID)
	}
	if parentSess.ParentSessionID != nil {
		return DebateResult{}, errors.New("nested debate from a child subagent is not allowed")
	}

	models := e.ListOrchestratorModels()
	targetModels := make([]string, 0, len(req.Models))
	for _, m := range req.Models {
		if s := strings.TrimSpace(m); s != "" {
			targetModels = append(targetModels, s)
		}
	}
	if len(targetModels) == 0 {
		targetModels = pickContrastingDebateModels(models)
	}
	if len(targetModels) < 2 {
		return DebateResult{}, errors.New("跨模型盲审辩论至少需要 2 个可用模型")
	}
	if len(targetModels) > 4 {
		targetModels = targetModels[:4]
	}

	rounds := req.Rounds
	if rounds <= 0 {
		rounds = 2
	}
	if rounds > 3 {
		rounds = 3
	}
	iso := strings.TrimSpace(req.Isolation)
	if iso == "" {
		iso = "read_only"
	}

	debateID := e.store.NextID("deb")
	wait := true
	if req.Wait != nil {
		wait = *req.Wait
	}
	wakeupMode := normalizeWakeupMode(req.Wakeup, wait)

	runDebateFn := func(runCtx context.Context) (DebateResult, error) {
		out := DebateResult{
			DebateID:        debateID,
			ParentSessionID: parentID,
			Topic:           topic,
			Status:          "RUNNING",
		}

		// Round 1: Blind parallel opinions (participants do NOT see each other).
		r1Tasks := make([]DelegateSubagentRequest, len(targetModels))
		for i, mod := range targetModels {
			r1Tasks[i] = DelegateSubagentRequest{
				ParentSessionID: parentID,
				Title:           fmt.Sprintf("盲审 · %s", mod),
				Role:            fmt.Sprintf("辩论 #%d", i+1),
				Model:           mod,
				Isolation:       iso,
				AutoFallback:    true,
				SkipBarrier:     true,
				Prompt: fmt.Sprintf(
					"【跨模型盲审辩论 · 第 1/%d 轮（独立盲审）】\n议题：%s\n\n"+
						"要求：\n1. 请完全独立地给出你的核心立场、技术方案/判断依据与关键风险；\n"+
						"2. 用清晰要点表达，确保你的论证能经得起另一位顶级专家的匿名挑刺。",
					rounds, topic,
				),
			}
		}

		waitTrue := true
		r1Res, err := e.DelegateSubagentsBatch(runCtx, DelegateSubagentsBatchRequest{
			ParentSessionID: parentID,
			Tasks:           r1Tasks,
			Wait:            &waitTrue,
			Wakeup:          WakeupNone,
			TimeoutSec:      req.TimeoutSec,
		})
		if err != nil {
			out.Status = "FAILED"
			return out, err
		}

		out.Participants = r1Res
		out.RoundsCompleted = 1
		latestOutputs := make([]string, len(r1Res))
		for i, r := range r1Res {
			latestOutputs[i] = r.Output
			out.Transcript = append(out.Transcript, DebateRoundEntry{
				Round:      1,
				SubagentID: r.SubagentID,
				Label:      fmt.Sprintf("立场 %c", 'A'+i),
				Provider:   r.Provider,
				Model:      r.Model,
				Duration:   r.DurationLabel,
				Output:     r.Output,
				Error:      r.Error,
			})
		}

		// Rounds 2..N: Anonymous parallel cross-examination on each participant's own session!
		for round := 2; round <= rounds; round++ {
			if runCtx.Err() != nil {
				out.Status = "FAILED"
				return out, runCtx.Err()
			}
			nextOutputs := make([]string, len(r1Res))
			nextResults := make([]DelegateSubagentResult, len(r1Res))
			var wg sync.WaitGroup
			for i, p := range r1Res {
				if p.SubagentID == "" || (p.Status == "FAILED" && p.Output == "") {
					nextResults[i] = p
					continue
				}
				var peers strings.Builder
				peerLabel := 'A'
				for j := range r1Res {
					if j == i {
						continue
					}
					if strings.TrimSpace(latestOutputs[j]) == "" {
						continue
					}
					fmt.Fprintf(&peers, "\n--- 匿名对手方案 %c ---\n%s\n", peerLabel, truncateRunes(latestOutputs[j], 4500))
					peerLabel++
				}
				if peers.Len() == 0 {
					nextResults[i] = p
					continue
				}
				critiquePrompt := fmt.Sprintf(
					"【跨模型盲审辩论 · 第 %d/%d 轮（匿名交叉质询）】\n以下是其他专家对同一议题的匿名观点：%s\n"+
						"请严格客观地完成三件事：\n"+
						"1. 指出对方方案中具体成立的亮点（不要为了反对而反对）；\n"+
						"2. 精准指出对方方案的漏洞、盲区、事实错误或更差的权衡；\n"+
						"3. 结合双方论点给出你修正后的最终立场与建议。",
					round, rounds, peers.String(),
				)
				wg.Add(1)
				go func(idx int, subID, promptStr string) {
					defer wg.Done()
					res, sErr := e.SendToSubagent(runCtx, SendToSubagentRequest{
						ParentSessionID: parentID,
						SubagentID:      subID,
						Message:         promptStr,
						Mode:            "queue",
						Wait:            &waitTrue,
						Wakeup:          WakeupNone,
						TimeoutSec:      req.TimeoutSec,
					})
					if sErr != nil {
						nextResults[idx] = r1Res[idx]
						nextResults[idx].Error = sErr.Error()
						return
					}
					nextResults[idx] = res
					nextOutputs[idx] = res.Output
				}(i, p.SubagentID, critiquePrompt)
			}
			wg.Wait()

			for i, res := range nextResults {
				if res.SubagentID != "" {
					out.Participants[i] = res
					if nextOutputs[i] != "" {
						latestOutputs[i] = nextOutputs[i]
					}
					out.Transcript = append(out.Transcript, DebateRoundEntry{
						Round:      round,
						SubagentID: res.SubagentID,
						Label:      fmt.Sprintf("立场 %c", 'A'+i),
						Provider:   res.Provider,
						Model:      res.Model,
						Duration:   res.DurationLabel,
						Output:     res.Output,
						Error:      res.Error,
					})
				}
			}
			out.RoundsCompleted = round
		}

		// Optional dedicated Judge verdict.
		if strings.TrimSpace(req.JudgeModel) != "" && runCtx.Err() == nil {
			var dossier strings.Builder
			fmt.Fprintf(&dossier, "【辩论裁判裁决】\n议题：%s\n\n以下是各匿名专家 %d 轮交锋的完整记录：\n", topic, out.RoundsCompleted)
			for _, tr := range out.Transcript {
				fmt.Fprintf(&dossier, "\n### 第 %d 轮 · %s（%s / %s）\n%s\n", tr.Round, tr.Label, tr.Provider, tr.Model, truncateRunes(tr.Output, 3500))
			}
			dossier.WriteString("\n请以独立裁判身份输出：\n1. **已达成共识**；\n2. **核心分歧与谁的论据更强**；\n3. **最终采纳方案**（可执行、无骑墙）。")

			jRes, jErr := e.DelegateSubagent(runCtx, DelegateSubagentRequest{
				ParentSessionID: parentID,
				Title:           "裁判裁决 · " + strings.TrimSpace(req.JudgeModel),
				Role:            "裁判收敛",
				Model:           strings.TrimSpace(req.JudgeModel),
				Isolation:       "read_only",
				AutoFallback:    true,
				SkipBarrier:     true,
				Wait:            &waitTrue,
				Prompt:          dossier.String(),
				TimeoutSec:      req.TimeoutSec,
			})
			if jErr == nil {
				out.JudgeVerdict = &jRes
			}
		}

		out.Status = "COMPLETED"
		out.SummaryMarkdown = formatDebateSummaryMarkdown(out)
		return out, nil
	}

	if !wait {
		started := e.spawnBackground(func(bgCtx context.Context) {
			asyncCtx, cancel := context.WithCancel(bgCtx)
			e.registerAsyncParentCancel(parentID, debateID, cancel)
			defer func() {
				e.unregisterAsyncParentCancel(parentID, debateID)
				cancel()
			}()
			res, err := runDebateFn(asyncCtx)
			if err != nil || asyncCtx.Err() != nil {
				return
			}
			if wakeupMode != WakeupNone {
				allSubs := append([]DelegateSubagentResult(nil), res.Participants...)
				if res.JudgeVerdict != nil {
					allSubs = append(allSubs, *res.JudgeVerdict)
				}
				e.triggerDirectAsyncWakeup(parentID, "跨模型盲审辩论", res.SummaryMarkdown, allSubs)
			}
		})
		if !started {
			return DebateResult{}, fmt.Errorf("engine is stopping")
		}
		return DebateResult{
			DebateID:        debateID,
			ParentSessionID: parentID,
			Topic:           topic,
			Status:          "RUNNING",
			SummaryMarkdown: fmt.Sprintf("已在后台启动 %d 轮跨模型盲审辩论（%s），完成后将自动唤醒主会话汇总。", rounds, strings.Join(targetModels, " vs ")),
		}, nil
	}

	return runDebateFn(ctx)
}

func formatDebateSummaryMarkdown(res DebateResult) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "## 跨模型盲审辩论记录（共 %d 轮）\n议题：%s\n", res.RoundsCompleted, res.Topic)
	for _, tr := range res.Transcript {
		fmt.Fprintf(&sb, "\n### 第 %d 轮 · %s（%s / %s", tr.Round, tr.Label, tr.Provider, tr.Model)
		if tr.Duration != "" {
			fmt.Fprintf(&sb, " · %s", tr.Duration)
		}
		sb.WriteString("）\n")
		if tr.Error != "" && strings.TrimSpace(tr.Output) == "" {
			fmt.Fprintf(&sb, "_错误：%s_\n", tr.Error)
		} else {
			sb.WriteString(truncateRunes(tr.Output, 4000))
			sb.WriteByte('\n')
		}
	}
	if res.JudgeVerdict != nil && strings.TrimSpace(res.JudgeVerdict.Output) != "" {
		fmt.Fprintf(&sb, "\n### 裁判裁决（%s / %s）\n%s\n", res.JudgeVerdict.Provider, res.JudgeVerdict.Model, truncateRunes(res.JudgeVerdict.Output, 6000))
	}
	return sb.String()
}
