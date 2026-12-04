package orchestrator

import (
	"fmt"
	"strings"
	"sync"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

type nativeSubagentRecord struct {
	childID       string
	userMsgID     string
	asstMsgID     string
	startedAt     time.Time
	placeholderU  bool
	lastStatus    string
	nativeConvID  string
}

type nativeSubagentTracker struct {
	engine     *Engine
	parentID   string
	runID      string
	parentSess proto.ChatSession

	mu       sync.Mutex
	byExtID  map[string]*nativeSubagentRecord
	order    []string
}

func newNativeSubagentTracker(e *Engine, parentID, runID string, parentSess proto.ChatSession) *nativeSubagentTracker {
	return &nativeSubagentTracker{
		engine:     e,
		parentID:   parentID,
		runID:      runID,
		parentSess: parentSess,
		byExtID:    make(map[string]*nativeSubagentRecord),
	}
}

func formatSubagentDuration(startedAt time.Time, durationMs int64) string {
	ms := durationMs
	if ms <= 0 && !startedAt.IsZero() {
		ms = time.Since(startedAt).Milliseconds()
	}
	if ms < 100 {
		ms = 100
	}
	return fmt.Sprintf("%.1fs", float64(ms)/1000.0)
}

func (t *nativeSubagentTracker) HandleEvent(ev providers.SubagentEvent) {
	if t == nil || t.engine == nil || strings.TrimSpace(ev.ExternalID) == "" {
		return
	}
	if !t.engine.isActiveChatRun(t.parentID, t.runID) {
		return
	}

	t.mu.Lock()
	rec, exists := t.byExtID[ev.ExternalID]
	if !exists {
		startedAt := time.Now()
		if ev.StartedAtMs > 0 {
			startedAt = time.UnixMilli(ev.StartedAtMs)
		}
		rec = &nativeSubagentRecord{
			childID:      t.engine.store.NextID("sa"),
			userMsgID:    t.engine.store.NextID("sa_u"),
			asstMsgID:    t.engine.store.NextID("sa_a"),
			startedAt:    startedAt,
			placeholderU: strings.TrimSpace(ev.Prompt) == "",
			lastStatus:   "running",
			nativeConvID: strings.TrimSpace(ev.NativeConversationID),
		}
		t.byExtID[ev.ExternalID] = rec
		t.order = append(t.order, ev.ExternalID)
	} else if ev.NativeConversationID != "" {
		rec.nativeConvID = strings.TrimSpace(ev.NativeConversationID)
	}
	childID := rec.childID
	userMsgID := rec.userMsgID
	asstMsgID := rec.asstMsgID
	startedAt := rec.startedAt
	wasPlaceholderU := rec.placeholderU
	if ev.Prompt != "" {
		rec.placeholderU = false
	}
	if ev.Status != "" {
		rec.lastStatus = ev.Status
	}
	t.mu.Unlock()

	if !exists {
		t.spawnChildSession(childID, userMsgID, asstMsgID, startedAt, ev)
		return
	}
	t.updateChildSession(childID, userMsgID, asstMsgID, startedAt, wasPlaceholderU, ev)
}

func (t *nativeSubagentTracker) spawnChildSession(
	childID, userMsgID, asstMsgID string,
	startedAt time.Time,
	ev providers.SubagentEvent,
) {
	prov := strings.TrimSpace(ev.Provider)
	if prov == "" {
		prov = t.parentSess.ProviderName
	}
	model := strings.TrimSpace(ev.Model)
	if model == "" {
		model = t.parentSess.ModelName
	}
	title := strings.TrimSpace(ev.Title)
	if title == "" {
		title = strings.TrimSpace(ev.Role)
	}
	if title == "" {
		title = "子代理"
	}
	role := strings.TrimSpace(ev.Role)
	if role == "" {
		role = title
	}
	iso := strings.TrimSpace(ev.IsolationBadge)
	if iso == "" {
		iso = "并行子代理"
	}
	promptText := strings.TrimSpace(ev.Prompt)
	if promptText == "" {
		promptText = title
	}

	subStatus := "RUNNING"
	isRunning := true
	updatedAt := "进行中"
	var durPtr *string
	hasUnread := false
	asstText := strings.TrimSpace(ev.FinalText)

	switch ev.Status {
	case "completed":
		subStatus = "NEEDS_REVIEW"
		isRunning = false
		updatedAt = "刚刚"
		hasUnread = true
		d := formatSubagentDuration(startedAt, ev.DurationMs)
		durPtr = &d
	case "failed":
		subStatus = "FAILED"
		isRunning = false
		updatedAt = "刚刚"
		hasUnread = true
		d := formatSubagentDuration(startedAt, ev.DurationMs)
		durPtr = &d
		if asstText == "" && strings.TrimSpace(ev.ErrorText) != "" {
			asstText = "子代理执行失败：" + strings.TrimSpace(ev.ErrorText)
		}
	}

	t.engine.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		if !t.engine.isActiveChatRun(t.parentID, t.runID) {
			return proto.DeltaPatch{}
		}
		for _, existing := range d.Sessions {
			if existing.ID == childID {
				return proto.DeltaPatch{}
			}
		}
		manualEff := sessionUsesManualEffort(d.ModelCatalog, prov, model, t.parentSess.ReasoningEffort)
		effLbl := LocalizedEffortLabel(t.parentSess.ReasoningEffort, prov)
		var effPtr *string
		if manualEff {
			effCopy := effLbl
			effPtr = &effCopy
		}
		tag := formatSessionModelTag(prov, model, effLbl, manualEff)
		provCopy := prov
		modCopy := model
		pid := t.parentID
		roleCopy := role
		isoCopy := iso
		stepsCopy := append([]proto.BotProcessStep(nil), ev.ProcessSteps...)

		child := proto.ChatSession{
			ID:                  childID,
			Title:               title,
			ProjectID:           t.parentSess.ProjectID,
			GroupLabel:          t.parentSess.GroupLabel,
			ModelName:           model,
			UpdatedAt:           updatedAt,
			UpdatedAtMs:         time.Now().UnixMilli(),
			ProviderName:        prov,
			ReasoningEffort:     t.parentSess.ReasoningEffort,
			Permission:          t.parentSess.Permission,
			FastMode:            t.parentSess.FastMode,
			PlanMode:            t.parentSess.PlanMode,
			ParentSessionID:     &pid,
			SubagentStatus:      subStatus,
			SubagentRoleBadge:   &roleCopy,
			IsolationBadge:      &isoCopy,
			DurationLabel:       durPtr,
			IsRunning:           isRunning,
			HasUnreadCompletion: hasUnread,
			HasCustomTitle:      true,
			ProviderSessionID:   strings.TrimSpace(ev.NativeConversationID),
			MessageSeq:          2,
			Messages: []proto.ChatMessage{
				{
					ID:        userMsgID,
					IsUser:    true,
					Text:      promptText,
					Timestamp: "刚刚",
				},
				{
					ID:           asstMsgID,
					IsUser:       false,
					Text:         asstText,
					ThinkingText: strings.TrimSpace(ev.ThinkingText),
					ProcessSteps: stepsCopy,
					Timestamp:    "刚刚",
					ModelTag:     &tag,
					ProviderName: &provCopy,
					ModelName:    &modCopy,
					EffortLabel:  effPtr,
				},
			},
		}
		d.Sessions = append([]proto.ChatSession{child}, d.Sessions...)
		return proto.DeltaPatch{Kind: "subagentsSpawned", Sessions: []proto.ChatSession{child}}
	})
}

func (t *nativeSubagentTracker) updateChildSession(
	childID, userMsgID, asstMsgID string,
	startedAt time.Time,
	wasPlaceholderU bool,
	ev providers.SubagentEvent,
) {
	t.engine.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		if !t.engine.isActiveChatRun(t.parentID, t.runID) {
			return proto.DeltaPatch{}
		}
		for si := range d.Sessions {
			if d.Sessions[si].ID != childID {
				continue
			}
			s := &d.Sessions[si]
			changed := false

			if newTitle := strings.TrimSpace(ev.Title); newTitle != "" && newTitle != "子代理" && (s.Title == "" || s.Title == "子代理") {
				s.Title = newTitle
				changed = true
			}
			if newRole := strings.TrimSpace(ev.Role); newRole != "" && newRole != "子代理" && (s.SubagentRoleBadge == nil || *s.SubagentRoleBadge == "" || *s.SubagentRoleBadge == "子代理" || *s.SubagentRoleBadge == "Claude 子代理") {
				rc := newRole
				s.SubagentRoleBadge = &rc
				changed = true
			}
			if newIso := strings.TrimSpace(ev.IsolationBadge); newIso != "" && (s.IsolationBadge == nil || *s.IsolationBadge != newIso) {
				ic := newIso
				s.IsolationBadge = &ic
				changed = true
			}
			if newModel := strings.TrimSpace(ev.Model); newModel != "" && newModel != s.ModelName {
				s.ModelName = newModel
				changed = true
			}
			if convID := strings.TrimSpace(ev.NativeConversationID); convID != "" && s.ProviderSessionID != convID {
				s.ProviderSessionID = convID
				changed = true
			}

			for mi := range s.Messages {
				if s.Messages[mi].ID == userMsgID && wasPlaceholderU && strings.TrimSpace(ev.Prompt) != "" {
					if s.Messages[mi].Text != strings.TrimSpace(ev.Prompt) {
						s.Messages[mi].Text = strings.TrimSpace(ev.Prompt)
						changed = true
					}
				}
				if s.Messages[mi].ID == asstMsgID {
					m := &s.Messages[mi]
					newText := strings.TrimSpace(ev.FinalText)
					if newText == "" && ev.Status == "failed" && strings.TrimSpace(ev.ErrorText) != "" {
						newText = "子代理执行失败：" + strings.TrimSpace(ev.ErrorText)
					}
					if newText != "" && newText != m.Text {
						m.Text = newText
						changed = true
					}
					newThink := strings.TrimSpace(ev.ThinkingText)
					if newThink != "" && len(newThink) > len(m.ThinkingText) {
						m.ThinkingText = newThink
						changed = true
					}
					if len(ev.ProcessSteps) > 0 {
						merged := append([]proto.BotProcessStep(nil), m.ProcessSteps...)
						beforeLen := len(merged)
						for _, st := range ev.ProcessSteps {
							merged = providers.UpsertProcessStep(merged, st)
						}
						if len(merged) != beforeLen || !equalProcessSteps(m.ProcessSteps, merged) {
							m.ProcessSteps = merged
							changed = true
						}
					}
					if s.ModelName != "" && (m.ModelName == nil || *m.ModelName != s.ModelName) {
						manualEff := sessionUsesManualEffort(d.ModelCatalog, s.ProviderName, s.ModelName, s.ReasoningEffort)
						effLbl := LocalizedEffortLabel(s.ReasoningEffort, s.ProviderName)
						if manualEff {
							ec := effLbl
							m.EffortLabel = &ec
						} else {
							m.EffortLabel = nil
						}
						pc := s.ProviderName
						mc := s.ModelName
						tag := formatSessionModelTag(pc, mc, effLbl, manualEff)
						m.ProviderName = &pc
						m.ModelName = &mc
						m.ModelTag = &tag
						changed = true
					}
				}
			}

			switch ev.Status {
			case "completed":
				if s.IsRunning {
					s.IsRunning = false
					s.ActiveMessageID = nil
					changed = true
				}
				if s.SubagentStatus == "RUNNING" {
					s.SubagentStatus = "NEEDS_REVIEW"
					s.HasUnreadCompletion = true
					changed = true
				}
				dur := formatSubagentDuration(startedAt, ev.DurationMs)
				if s.DurationLabel == nil || *s.DurationLabel == "" {
					s.DurationLabel = &dur
					changed = true
				}
				if s.UpdatedAt != "刚刚" {
					s.UpdatedAt = "刚刚"
					changed = true
				}
			case "failed":
				if s.IsRunning {
					s.IsRunning = false
					s.ActiveMessageID = nil
					changed = true
				}
				if s.SubagentStatus != "FAILED" {
					s.SubagentStatus = "FAILED"
					s.HasUnreadCompletion = true
					changed = true
				}
				dur := formatSubagentDuration(startedAt, ev.DurationMs)
				if s.DurationLabel == nil || *s.DurationLabel == "" {
					s.DurationLabel = &dur
					changed = true
				}
				if s.UpdatedAt != "刚刚" {
					s.UpdatedAt = "刚刚"
					changed = true
				}
			}

			if !changed {
				return proto.DeltaPatch{}
			}
			s.UpdatedAtMs = time.Now().UnixMilli()
			s.MessageSeq++
			cp := *s
			return proto.DeltaPatch{Session: &cp}
		}
		return proto.DeltaPatch{}
	})
}

func (t *nativeSubagentTracker) Finalize(cancelled bool) {
	if t == nil || t.engine == nil {
		return
	}
	t.mu.Lock()
	if len(t.order) == 0 {
		t.mu.Unlock()
		return
	}
	type pendingItem struct {
		childID   string
		startedAt time.Time
	}
	var items []pendingItem
	for _, extID := range t.order {
		if rec := t.byExtID[extID]; rec != nil {
			items = append(items, pendingItem{childID: rec.childID, startedAt: rec.startedAt})
		}
	}
	t.mu.Unlock()

	if len(items) == 0 {
		return
	}
	startedByID := make(map[string]time.Time, len(items))
	for _, it := range items {
		startedByID[it.childID] = it.startedAt
	}

	t.engine.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		var updated []proto.ChatSession
		for i := range d.Sessions {
			startedAt, ok := startedByID[d.Sessions[i].ID]
			if !ok {
				continue
			}
			if !d.Sessions[i].IsRunning && d.Sessions[i].SubagentStatus != "RUNNING" {
				continue
			}
			d.Sessions[i].IsRunning = false
			d.Sessions[i].ActiveMessageID = nil
			d.Sessions[i].UpdatedAt = "刚刚"
			d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
			if cancelled {
				d.Sessions[i].SubagentStatus = "COMPLETED"
				lbl := "已停止"
				d.Sessions[i].DurationLabel = &lbl
			} else {
				d.Sessions[i].SubagentStatus = "NEEDS_REVIEW"
				d.Sessions[i].HasUnreadCompletion = true
				dur := formatSubagentDuration(startedAt, 0)
				d.Sessions[i].DurationLabel = &dur
			}
			d.Sessions[i].MessageSeq++
			updated = append(updated, d.Sessions[i])
		}
		if len(updated) == 0 {
			return proto.DeltaPatch{}
		}
		return proto.DeltaPatch{Sessions: updated}
	})
}

func equalProcessSteps(a, b []proto.BotProcessStep) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		x, y := a[i], b[i]
		if x.UID != y.UID ||
			x.Title != y.Title ||
			x.Command != y.Command ||
			x.DurationLabel != y.DurationLabel ||
			x.OutputLog != y.OutputLog ||
			x.IsWarning != y.IsWarning ||
			x.Status != y.Status ||
			x.ToolKind != y.ToolKind ||
			x.ToolName != y.ToolName ||
			x.Target != y.Target ||
			x.StartedAtMs != y.StartedAtMs ||
			x.DurationMs != y.DurationMs ||
			len(x.ArgsSummary) != len(y.ArgsSummary) {
			return false
		}
		if (x.AfterTextOffset == nil) != (y.AfterTextOffset == nil) ||
			(x.AfterTextOffset != nil && *x.AfterTextOffset != *y.AfterTextOffset) {
			return false
		}
		for j := range x.ArgsSummary {
			if x.ArgsSummary[j] != y.ArgsSummary[j] {
				return false
			}
		}
	}
	return true
}
