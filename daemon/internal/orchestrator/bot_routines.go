package orchestrator

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

const routineWakeCatchupWindow = 6 * time.Hour

// BotRoutine defines a self-programmable scheduled routine managed by a Bot via tools
// and stored in ~/.milo/bots/<botId>/routines.json, mirroring its primary summary into
// BotContact.CronLabel so existing client UI displays schedule state with zero UI changes.
type BotRoutine struct {
	ID                  string `json:"id"`
	BotID               string `json:"botId"`
	Title               string `json:"title"`
	Schedule            string `json:"schedule"` // 5-field cron or Chinese/HH:MM cadence
	Prompt              string `json:"prompt"`
	NotifyOnlyIfChanged bool   `json:"notifyOnlyIfChanged"`
	Enabled             bool   `json:"enabled"`
	LastRunAtMs         int64  `json:"lastRunAtMs,omitempty"`
	LastDigestHash      string `json:"lastDigestHash,omitempty"`
	LastStatus          string `json:"lastStatus,omitempty"`
}

func (e *Engine) botRoutinesPath(botID string) string {
	safe := safeIdentifier(botID)
	if safe == "" {
		return ""
	}
	return filepath.Join(e.store.DataDir(), "bots", safe, "routines.json")
}

func (e *Engine) loadBotRoutinesLocked(botID string) []BotRoutine {
	p := e.botRoutinesPath(botID)
	if p == "" {
		return nil
	}
	raw, err := os.ReadFile(p)
	if err != nil || len(raw) == 0 {
		return nil
	}
	var list []BotRoutine
	if json.Unmarshal(raw, &list) != nil {
		return nil
	}
	return list
}

func (e *Engine) saveBotRoutinesLocked(botID string, list []BotRoutine) error {
	p := e.botRoutinesPath(botID)
	if p == "" {
		return fmt.Errorf("invalid botId")
	}
	raw, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	return writeFileAtomic(p, raw, 0o600)
}

// ListBotRoutines returns all routines configured for botID.
func (e *Engine) ListBotRoutines(botID string) []BotRoutine {
	e.routineMu.Lock()
	defer e.routineMu.Unlock()
	return e.loadBotRoutinesLocked(botID)
}

func validateRoutineSchedule(sched string) error {
	s := strings.TrimSpace(sched)
	if s == "" {
		return fmt.Errorf("schedule 不能为空（支持 5 段 cron 如 '0 9 * * 1-5'，或 '每天 09:00' / '工作日 18:00' / '每4小时'）")
	}
	if isFiveFieldCronExpr(s) {
		return nil
	}
	if _, _, ok := extractHM(s); ok {
		return nil
	}
	if strings.Contains(s, "4 小时") || strings.Contains(s, "每4小时") || strings.Contains(s, "每小时") {
		return nil
	}
	return fmt.Errorf("无法解析调度表达式 %q（请使用 5 段 cron 或含 HH:MM 的日程描述）", s)
}

func matchBotRoutineSchedule(schedule string, now time.Time) bool {
	s := strings.TrimSpace(schedule)
	if strings.Contains(s, "每小时") {
		if _, m, ok := extractHM(s); ok {
			return now.Minute() == m
		}
		return now.Minute() == 0
	}
	return matchBotCronLabel(s, now)
}

// UpsertBotRoutine creates or updates a custom BotRoutine and mirrors its summary to Bot.CronLabel.
func (e *Engine) UpsertBotRoutine(botID string, r BotRoutine) (BotRoutine, error) {
	if safeIdentifier(botID) == "" {
		return BotRoutine{}, fmt.Errorf("invalid botId")
	}
	r.BotID = botID
	r.Title = strings.TrimSpace(r.Title)
	r.Schedule = strings.TrimSpace(r.Schedule)
	r.Prompt = strings.TrimSpace(r.Prompt)
	if r.Title == "" {
		r.Title = "定时例程"
	}
	if r.Prompt == "" {
		return BotRoutine{}, fmt.Errorf("routine prompt 不能为空")
	}
	if err := validateRoutineSchedule(r.Schedule); err != nil {
		return BotRoutine{}, err
	}
	if strings.TrimSpace(r.ID) == "" {
		r.ID = e.store.NextID("rt")
	}

	e.routineMu.Lock()
	list := e.loadBotRoutinesLocked(botID)
	replaced := false
	for i := range list {
		if list[i].ID == r.ID || (r.Title != "" && strings.EqualFold(list[i].Title, r.Title)) {
			r.ID = list[i].ID
			r.LastRunAtMs = list[i].LastRunAtMs
			r.LastDigestHash = list[i].LastDigestHash
			list[i] = r
			replaced = true
			break
		}
	}
	if !replaced {
		list = append(list, r)
	}
	err := e.saveBotRoutinesLocked(botID, list)
	e.routineMu.Unlock()
	if err != nil {
		return BotRoutine{}, err
	}
	e.syncBotCronLabelFromRoutines(botID, list)
	return r, nil
}

// DeleteBotRoutine removes a routine by ID or title and refreshes Bot.CronLabel.
func (e *Engine) DeleteBotRoutine(botID, idOrTitle string) bool {
	q := strings.TrimSpace(idOrTitle)
	if safeIdentifier(botID) == "" || q == "" {
		return false
	}
	e.routineMu.Lock()
	list := e.loadBotRoutinesLocked(botID)
	kept := make([]BotRoutine, 0, len(list))
	removed := false
	for _, it := range list {
		if it.ID == q || strings.EqualFold(it.Title, q) {
			removed = true
			continue
		}
		kept = append(kept, it)
	}
	if removed {
		_ = e.saveBotRoutinesLocked(botID, kept)
	}
	e.routineMu.Unlock()
	if removed {
		e.syncBotCronLabelFromRoutines(botID, kept)
	}
	return removed
}

func (e *Engine) syncBotCronLabelFromRoutines(botID string, list []BotRoutine) {
	var primary *string
	for _, r := range list {
		if r.Enabled {
			humanSched := HumanizeCronSchedule(r.Schedule)
			lbl := humanSched
			if r.Title != "" && !strings.Contains(lbl, r.Title) {
				lbl = humanSched + " · " + r.Title
			}
			primary = &lbl
			break
		}
	}
	e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Bots {
			if d.Bots[i].ID == botID {
				d.Bots[i].CronLabel = primary
				cp := d.Bots[i]
				return proto.DeltaPatch{Bot: &cp}
			}
		}
		return proto.DeltaPatch{}
	})
}

// NormalizeLegacyCronLabels upgrades any persisted BotContact.CronLabel containing raw
// 5-field cron asterisks (e.g. "0 5 * * * · 每日总结") into clean human-readable labels.
func (e *Engine) NormalizeLegacyCronLabels() {
	snap := e.store.Snapshot()
	for _, bot := range snap.Bots {
		if bot.CronLabel == nil {
			continue
		}
		raw := strings.TrimSpace(*bot.CronLabel)
		if raw == "" || !strings.Contains(raw, "*") {
			continue
		}
		human := HumanizeCronLabel(raw)
		if human == "" || human == raw {
			continue
		}
		botID := bot.ID
		e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Bots {
				if d.Bots[i].ID == botID && d.Bots[i].CronLabel != nil {
					next := HumanizeCronLabel(*d.Bots[i].CronLabel)
					d.Bots[i].CronLabel = &next
					cp := store.CloneBotContact(d.Bots[i])
					return proto.DeltaPatch{Bot: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
	}
}

func isCronTokenField(tok string) bool {
	if tok == "" {
		return false
	}
	for _, r := range tok {
		if (r >= '0' && r <= '9') || r == '*' || r == '/' || r == '-' || r == ',' {
			continue
		}
		return false
	}
	return true
}

func isFiveFieldCronExpr(expr string) bool {
	fields := strings.Fields(strings.TrimSpace(expr))
	if len(fields) != 5 {
		return false
	}
	for _, f := range fields {
		if !isCronTokenField(f) {
			return false
		}
	}
	return true
}

func formatCronDowListZH(dow string) string {
	clean := strings.TrimSpace(dow)
	switch clean {
	case "1-5":
		return "工作日"
	case "0,6", "6,0", "6,7", "7,6", "6-7", "0-0":
		if clean == "0-0" {
			return "每周日"
		}
		return "周末"
	}
	names := map[int]string{
		0: "日", 7: "日", 1: "一", 2: "二", 3: "三", 4: "四", 5: "五", 6: "六",
	}
	parts := strings.Split(clean, ",")
	labels := make([]string, 0, len(parts))
	for _, p := range parts {
		p = strings.TrimSpace(p)
		n, err := strconv.Atoi(p)
		if err != nil {
			return ""
		}
		lbl, ok := names[n]
		if !ok {
			return ""
		}
		labels = append(labels, lbl)
	}
	if len(labels) == 0 {
		return ""
	}
	return "每周" + strings.Join(labels, "、")
}

// HumanizeCronSchedule turns a 5-field cron expression (such as "0 5 * * *" or "30 9 * * 1-5")
// into a clean, asterisk-free Chinese schedule description while preserving non-cron labels as-is.
func HumanizeCronSchedule(sched string) string {
	s := strings.TrimSpace(sched)
	if !isFiveFieldCronExpr(s) {
		return s
	}
	fields := strings.Fields(s)
	minF, hourF, domF, monF, dowF := fields[0], fields[1], fields[2], fields[3], fields[4]

	// Every N minutes: */N * * * *
	if strings.HasPrefix(minF, "*/") && hourF == "*" && domF == "*" && monF == "*" && dowF == "*" {
		if n, err := strconv.Atoi(strings.TrimPrefix(minF, "*/")); err == nil && n > 0 {
			return fmt.Sprintf("每 %d 分钟", n)
		}
	}

	minVal, minErr := strconv.Atoi(minF)
	// Every N hours: 0 */N * * * or M */N * * *
	if strings.HasPrefix(hourF, "*/") && domF == "*" && monF == "*" && dowF == "*" {
		if n, err := strconv.Atoi(strings.TrimPrefix(hourF, "*/")); err == nil && n > 0 {
			if minErr == nil && minVal > 0 && minVal < 60 {
				return fmt.Sprintf("每 %d 小时 (:%02d)", n, minVal)
			}
			return fmt.Sprintf("每 %d 小时", n)
		}
	}

	// Hourly: 0 * * * * or M * * * *
	if hourF == "*" && domF == "*" && monF == "*" && dowF == "*" {
		if minErr == nil && minVal >= 0 && minVal < 60 {
			if minVal == 0 {
				return "每小时整点"
			}
			return fmt.Sprintf("每小时 :%02d", minVal)
		}
		return "每小时"
	}

	hourVal, hourErr := strconv.Atoi(hourF)
	if minErr == nil && hourErr == nil && minVal >= 0 && minVal < 60 && hourVal >= 0 && hourVal < 24 {
		hm := fmt.Sprintf("%02d:%02d", hourVal, minVal)
		if domF == "*" && monF == "*" {
			if dowF == "*" {
				return "每天 " + hm
			}
			if dowLabel := formatCronDowListZH(dowF); dowLabel != "" {
				return dowLabel + " " + hm
			}
		}
		if domVal, err := strconv.Atoi(domF); err == nil && domVal >= 1 && domVal <= 31 && dowF == "*" {
			if monF == "*" {
				return fmt.Sprintf("每月 %d 日 %s", domVal, hm)
			}
			if monVal, mErr := strconv.Atoi(monF); mErr == nil && monVal >= 1 && monVal <= 12 {
				return fmt.Sprintf("每年 %d 月 %d 日 %s", monVal, domVal, hm)
			}
		}
		return "定时 " + hm
	}
	return "定时计划"
}

// HumanizeCronLabel converts either a standalone 5-field cron expression or a
// "<5-field cron> · <title>" compound label into human-readable text without asterisks.
func HumanizeCronLabel(raw string) string {
	s := strings.TrimSpace(raw)
	if s == "" {
		return ""
	}
	if isFiveFieldCronExpr(s) {
		return HumanizeCronSchedule(s)
	}
	for _, sep := range []string{" · ", "·", " - ", " — "} {
		if left, right, ok := strings.Cut(s, sep); ok {
			leftTrim := strings.TrimSpace(left)
			rightTrim := strings.TrimSpace(right)
			if isFiveFieldCronExpr(leftTrim) {
				human := HumanizeCronSchedule(leftTrim)
				if rightTrim == "" {
					return human
				}
				return human + " · " + rightTrim
			}
		}
	}
	// Fallback: check leading 5 space-separated tokens (e.g. "0 5 * * * 每日总结").
	fields := strings.Fields(s)
	if len(fields) > 5 {
		prefix := strings.Join(fields[:5], " ")
		if isFiveFieldCronExpr(prefix) {
			rest := strings.TrimSpace(strings.TrimLeft(strings.Join(fields[5:], " "), "·-— "))
			human := HumanizeCronSchedule(prefix)
			if rest == "" {
				return human
			}
			return human + " · " + rest
		}
	}
	return s
}

// SyncBotCronToggle disables persisted routines when a user turns off a Bot's schedule switch in UI.
func (e *Engine) SyncBotCronToggle(bot proto.BotContact) {
	if safeIdentifier(bot.ID) == "" {
		return
	}
	if bot.CronLabel != nil && strings.TrimSpace(*bot.CronLabel) != "" {
		return
	}
	e.routineMu.Lock()
	list := e.loadBotRoutinesLocked(bot.ID)
	changed := false
	for i := range list {
		if list[i].Enabled {
			list[i].Enabled = false
			changed = true
		}
	}
	if changed {
		_ = e.saveBotRoutinesLocked(bot.ID, list)
	}
	e.routineMu.Unlock()
}

// isRoutineDueNow checks exact match at `now`, plus macOS sleep wake catch-up within the missed window.
func isRoutineDueNow(r BotRoutine, prevTick, now time.Time) bool {
	if !r.Enabled {
		return false
	}
	if r.LastRunAtMs > 0 {
		lastRun := time.UnixMilli(r.LastRunAtMs)
		if now.Sub(lastRun) < 55*time.Second {
			return false
		}
	}
	if matchBotRoutineSchedule(r.Schedule, now) {
		return true
	}
	// Wake catch-up: if the host slept across >2 minutes since previous scheduler tick,
	// scan missed minutes (bounded by routineWakeCatchupWindow) to catch up once.
	if !prevTick.IsZero() && now.Sub(prevTick) > 2*time.Minute {
		scanStart := prevTick.Add(time.Minute).Truncate(time.Minute)
		earliest := now.Add(-routineWakeCatchupWindow).Truncate(time.Minute)
		if scanStart.Before(earliest) {
			scanStart = earliest
		}
		if r.LastRunAtMs > 0 {
			afterLast := time.UnixMilli(r.LastRunAtMs).Add(time.Minute).Truncate(time.Minute)
			if afterLast.After(scanStart) {
				scanStart = afterLast
			}
		}
		end := now.Truncate(time.Minute)
		for t := scanStart; t.Before(end); t = t.Add(time.Minute) {
			if matchBotRoutineSchedule(r.Schedule, t) {
				return true
			}
		}
	}
	return false
}

func isBotReportTarget(c proto.BotConversation, botID string) bool {
	return botID != "" && c.ID != "" && c.BotID == botID && !strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP")
}

const (
	routinePromptPrefix = "⏱ [定时例程 · "
	cronPromptPrefix    = "⏱ [定时主动汇报 · "
)

func isBotScheduledPrompt(text string) bool {
	return strings.HasPrefix(text, routinePromptPrefix) || strings.HasPrefix(text, cronPromptPrefix)
}

// Only commit a background result to its original Bot's main chat. Check the
// live owner under the store lock, since inference can outlive the conversation.
func (e *Engine) appendBotReport(botID, convID string, bubble proto.BotChatBubble) bool {
	bubble.SpeakerBotID = &botID
	bubble.Timestamp = "刚刚"
	bubble.DeliveryStatus = "REPLIED"
	patch := e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		if !slices.ContainsFunc(d.Bots, func(b proto.BotContact) bool { return b.ID == botID }) {
			return proto.DeltaPatch{}
		}
		for i := range d.BotConversations {
			c := &d.BotConversations[i]
			if c.ID != convID || !isBotReportTarget(*c, botID) {
				continue
			}
			if floorMs := store.MaxBotConvBubbleCreatedAtMs(*c); floorMs > bubble.CreatedAtMs {
				bubble.CreatedAtMs = floorMs
			}
			c.Messages = append(c.Messages, bubble)
			if bubble.TakeoverCard != nil {
				c.RunState = "TAKEOVER_REQUIRED"
				setBotLiveExpression(c, "等待你接管", BotExpression{Emoji: "🤝", Action: "wait_peek"})
			} else if bubble.QuestionCard != nil && bubble.ProactiveKind == "" {
				c.RunState = "QUESTION_PENDING"
				setBotLiveExpression(c, "等待你选择", BotExpression{Emoji: "❓", Action: "head_tilt_curious"})
			}
			c.LastTime = bubble.Timestamp
			c.UpdatedAtMs = bubble.CreatedAtMs
			c.OrderSeq = e.store.NextBotOrderSeq()
			c.MessageSeq++
			store.BumpBotConvUnread(c, nil, nil)
			botDelta := syncBotContactsForConv(d, *c)
			cp := store.CloneBotConv(*c)
			return proto.DeltaPatch{Bot: botDelta, BotConv: &cp}
		}
		return proto.DeltaPatch{}
	})
	return patch.BotConv != nil
}

func isBotConvReadyForScheduledRun(runState string) bool {
	return runState == "IDLE" || runState == "SCHEDULED_WATCH"
}

func (e *Engine) tickBotRoutines(prevTick, now time.Time, snap proto.WorkspaceSyncSnapshot) {
	if !e.isPluginEnabled(snap.Plugins, "pl_bot_schedule") {
		return
	}
	handledBots := make(map[string]bool)

	for _, bot := range snap.Bots {
		routines := e.ListBotRoutines(bot.ID)
		hasEnabled := false
		for _, r := range routines {
			if r.Enabled {
				hasEnabled = true
				break
			}
		}
		if !hasEnabled {
			continue
		}
		handledBots[bot.ID] = true
		var targetConv proto.BotConversation
		for _, conv := range snap.BotConversations {
			if isBotReportTarget(conv, bot.ID) && isBotConvReadyForScheduledRun(conv.RunState) {
				targetConv = conv
				break
			}
		}
		if targetConv.ID == "" {
			continue
		}
		for _, r := range routines {
			if (r.BotID != "" && r.BotID != bot.ID) || !isRoutineDueNow(r, prevTick, now) {
				continue
			}
			e.markRoutineRunStart(bot.ID, r.ID, now.UnixMilli())
			if r.NotifyOnlyIfChanged {
				e.launchSilentRoutineAsync(bot, targetConv, r)
			} else {
				e.SendBotMessage(context.Background(), BotSendParams{
					ConversationID: targetConv.ID,
					pinnedScope:    true,
					ForceMainScope: true,
					expectedBotID:  bot.ID,
					Text:           routinePromptPrefix + r.Title + "] " + r.Prompt,
				})
			}
		}
	}

	// Backward compatibility: Bots configured solely via UI CronLabel switch without routines.json.
	for _, bot := range snap.Bots {
		if handledBots[bot.ID] || bot.CronLabel == nil || strings.TrimSpace(*bot.CronLabel) == "" {
			continue
		}
		if !matchBotRoutineSchedule(*bot.CronLabel, now) {
			continue
		}
		for _, conv := range snap.BotConversations {
			if isBotReportTarget(conv, bot.ID) && isBotConvReadyForScheduledRun(conv.RunState) {
				e.SendBotMessage(context.Background(), BotSendParams{
					ConversationID: conv.ID,
					pinnedScope:    true,
					ForceMainScope: true,
					expectedBotID:  bot.ID,
					Text:           cronPromptPrefix + *bot.CronLabel + "] 请基于当前工作区与长期记忆输出最新进展与风险检查。",
				})
				break
			}
		}
	}
}

func (e *Engine) launchSilentRoutineAsync(bot proto.BotContact, conv proto.BotConversation, r BotRoutine) {
	e.mu.Lock()
	if e.stopped {
		e.mu.Unlock()
		return
	}
	parentCtx := e.engineCtx
	if parentCtx == nil {
		parentCtx = context.Background()
	}
	e.bgWG.Add(1)
	e.mu.Unlock()
	go func() {
		defer e.bgWG.Done()
		e.executeSilentRoutine(parentCtx, bot, conv, r)
	}()
}

func (e *Engine) markRoutineRunStart(botID, routineID string, nowMs int64) {
	e.routineMu.Lock()
	list := e.loadBotRoutinesLocked(botID)
	for i := range list {
		if list[i].ID == routineID {
			list[i].LastRunAtMs = nowMs
			list[i].LastStatus = "执行中"
			break
		}
	}
	_ = e.saveBotRoutinesLocked(botID, list)
	e.routineMu.Unlock()
}

func routineDigestHash(text string) string {
	norm := strings.Join(strings.Fields(strings.ToLower(strings.TrimSpace(text))), " ")
	sum := sha256.Sum256([]byte(norm))
	return hex.EncodeToString(sum[:12])
}

// executeSilentRoutine runs a notify_only_if_changed routine in the background without creating any
// noisy chat bubble unless there is genuinely new actionable content.
func (e *Engine) executeSilentRoutine(parentCtx context.Context, bot proto.BotContact, conv proto.BotConversation, r BotRoutine) {
	if parentCtx == nil {
		parentCtx = context.Background()
	}
	ctx, cancel := context.WithTimeout(parentCtx, 3*time.Minute)
	defer cancel()

	snap := e.store.Snapshot()
	prov, model, eff, perm, fast := resolveBotConvEngine(bot, conv, snap.ProviderSubscriptions, snap.ModelCatalog)
	workdir := gitops.EnsureDirectoryExists(bot.WorkspacePath)
	toolCtx := BotToolContext{
		Bot:         bot,
		Conv:        conv,
		Workdir:     workdir,
		Permission:  perm,
		Plugins:     snap.Plugins,
		Depth:       0,
	}
	customSpecs, toolNames := e.BuildBotToolSpecs(toolCtx)
	var teamBrief string
	if isDispatcherBot(bot) {
		teamBrief = e.BuildTeamIntelBrief(bot, snap, 1400)
	}
	sysPrompt := BuildBotSystemContext(BotPromptContext{
		Bot:                 bot,
		Conv:                conv,
		BackgroundReport:    true,
		TeamIntelBrief:      teamBrief,
		Plugins:             snap.Plugins,
		Workdir:             workdir,
		GitBranch:           gitops.CurrentBranch(workdir),
		EffectivePermission: perm,
		UserProfileMD:       e.ReadUserProfileMD(),
		RecalledMemories:    e.RecallRelevantArchiveMemories(bot.ID, r.Prompt, 4),
		MatchedSkills:       e.MatchRelevantSkills(bot.ID, r.Prompt, 2),
		AvailableToolNames:  toolNames,
		MemoryEnabled:       e.isPluginEnabled(snap.Plugins, "pl_memory"),
		Now:                 time.Now(),
	})

	silentPrompt := fmt.Sprintf(
		"[后台静默例程：%s]\n任务：%s\n\n重要规则：请先用工具核查真实状态。如果一切正常、没有值得打扰用户的新变化或风险，请仅回复 `[SILENT_OK]` 这一个标记；只有确实发现新变动、异常或重要进展时，再输出简洁高信噪比汇报。",
		r.Title, r.Prompt,
	)

	res := providers.RunTurn(ctx, providers.TurnRequest{
		BotID:              bot.ID,
		Provider:           prov,
		Model:              model,
		ReasoningEffort:    eff,
		Permission:         perm,
		FastMode:           fast,
		SystemPrompt:       sysPrompt,
		Prompt:             silentPrompt,
		Workdir:            workdir,
		UploadsDir:         e.store.UploadsDir(),
		AllowFallback:      false,
		MiloMCP:            e.miloBotMCPConfig(bot, conv, workdir, perm),
		ExternalMCPServers: e.externalMCPServersForPerm(snap.Plugins, perm, false),
		CustomTools:        customSpecs,
		ExecuteCustomTool: func(tctx context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
			return e.ExecuteBotTool(tctx, toolCtx, name, rawArgs)
		},
	}, providers.StreamCallbacks{})

	cleanedRoutineOut, qCard, tCard := extractInteractiveTags(res.FullText)
	out := strings.TrimSpace(cleanedRoutineOut)
	failed := res.Error != nil && out == ""
	silent := failed || out == "" || strings.Contains(out, "[SILENT_OK]")
	digest := routineDigestHash(out)
	if !silent && r.LastDigestHash != "" && digest == r.LastDigestHash {
		silent = true
	}

	if failed {
		e.routineMu.Lock()
		list := e.loadBotRoutinesLocked(bot.ID)
		for i := range list {
			if list[i].ID == r.ID {
				list[i].LastStatus = "执行失败：" + truncateOneLine(res.Error.Error(), 60)
				break
			}
		}
		e.saveBotRoutinesLocked(bot.ID, list)
		e.routineMu.Unlock()
		return
	}
	nowMs := time.Now().UnixMilli()
	var bubbleID string
	sent := false
	if !silent {
		if res.ModelUsed != "" {
			model = res.ModelUsed
		}
		bubbleID = e.store.NextID("ba_rt")
		sent = e.appendBotReport(bot.ID, conv.ID, proto.BotChatBubble{
			ID:          bubbleID,
			Text:        fmt.Sprintf("**⏱ 主动巡检提醒 · %s**\n\n%s", r.Title, out),
			EngineBadge:  &model,
			QuestionCard: qCard,
			TakeoverCard: tCard,
			CreatedAtMs:  nowMs,
		})
	}

	e.routineMu.Lock()
	list := e.loadBotRoutinesLocked(bot.ID)
	for i := range list {
		if list[i].ID == r.ID {
			switch {
			case silent:
				list[i].LastStatus = "无变化（静默）"
			case sent:
				list[i].LastDigestHash = digest
				list[i].LastStatus = "已发现变化并推送"
			default:
				list[i].LastStatus = "原会话已失效，未推送"
			}
			break
		}
	}
	_ = e.saveBotRoutinesLocked(bot.ID, list)
	e.routineMu.Unlock()

	if !sent {
		return
	}
	e.store.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventNotify,
		Notify: &proto.NotifyEvent{
			Kind:              "routine_alert",
			Title:             proto.StripMarkdownForNotification(bot.Name + " · " + r.Title),
			Body:              proto.FormatNotificationText(out, 90),
			TargetID:          conv.ID,
			TargetType:        "bot",
			SenderID:          bot.ID,
			SenderName:        proto.StripMarkdownForNotification(bot.Name),
			SenderAvatarStyle: bot.AvatarStyle,
			SenderAvatarColor: bot.AvatarColor,
			ConversationName:  proto.StripMarkdownForNotification(bot.Name),
			BubbleID:          bubbleID,
		},
		TimestampMs: nowMs,
	})
}
