package orchestrator

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/i18n"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

const (
	WakeupAllDone = "all_done"
	WakeupAnyDone = "any_done"
	WakeupNone    = "none"
)

type wakeupBarrier struct {
	ID              string                            `json:"id"`
	ParentSessionID string                            `json:"parentSessionId"`
	ChildIDs        []string                          `json:"childIds"`
	Mode            string                            `json:"mode"` // all_done | any_done
	Label           string                            `json:"label,omitempty"`
	CustomSummary   string                            `json:"customSummary,omitempty"`
	CreatedAtMs     int64                             `json:"createdAtMs"`
	Triggered       bool                              `json:"triggered"`
	Cancelled       bool                              `json:"cancelled"`
	Settled         map[string]DelegateSubagentResult `json:"-"`
}

type persistedOrchState struct {
	Barriers []*wakeupBarrier `json:"barriers,omitempty"`
}

func normalizeWakeupMode(raw string, wait bool) string {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "all", "all_done", "barrier", "auto":
		return WakeupAllDone
	case "any", "any_done", "first":
		return WakeupAnyDone
	case "none", "off", "false":
		return WakeupNone
	default:
		if !wait {
			// Default async behavior wakes parent once all launched subagents settle.
			return WakeupAllDone
		}
		return WakeupNone
	}
}

func (e *Engine) orchStatePath() string {
	return filepath.Join(e.store.DataDir(), "orch_state.json")
}

func (e *Engine) persistOrchStateLocked() {
	active := make([]*wakeupBarrier, 0, len(e.wakeupBarriers))
	for _, b := range e.wakeupBarriers {
		if b != nil && !b.Triggered && !b.Cancelled {
			cp := *b
			cp.Settled = nil
			active = append(active, &cp)
		}
	}
	path := e.orchStatePath()
	if len(active) == 0 {
		_ = os.Remove(path)
		return
	}
	raw, err := json.MarshalIndent(persistedOrchState{Barriers: active}, "", "  ")
	if err != nil {
		return
	}
	tmp := path + ".tmp"
	if os.WriteFile(tmp, raw, 0o600) == nil {
		_ = os.Rename(tmp, path)
	}
}

// recoverOrchStateOnStart reconciles any subagents/barriers that were in-flight before a daemon restart.
func (e *Engine) recoverOrchStateOnStart() {
	path := e.orchStatePath()
	raw, err := os.ReadFile(path)
	if err != nil {
		return
	}
	var st persistedOrchState
	if json.Unmarshal(raw, &st) != nil {
		_ = os.Remove(path)
		return
	}
	orphanChildren := map[string]bool{}
	for _, b := range st.Barriers {
		if b == nil || b.Triggered || b.Cancelled {
			continue
		}
		for _, cid := range b.ChildIDs {
			orphanChildren[cid] = true
		}
	}
	if len(orphanChildren) > 0 {
		e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
			var changed []proto.ChatSession
			for i := range d.Sessions {
				if orphanChildren[d.Sessions[i].ID] && d.Sessions[i].IsRunning {
					d.Sessions[i].IsRunning = false
					d.Sessions[i].ActiveMessageID = nil
					d.Sessions[i].SubagentStatus = "COMPLETED"
					lbl := "重启中断"
					d.Sessions[i].DurationLabel = &lbl
					d.Sessions[i].UpdatedAt = "已中断"
					d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
					changed = append(changed, d.Sessions[i])
				}
			}
			if len(changed) == 0 {
				return proto.DeltaPatch{}
			}
			return proto.DeltaPatch{Sessions: changed}
		})
	}
	_ = os.Remove(path)
}

func (e *Engine) registerWakeupBarrier(parentID string, childIDs []string, mode, label string) string {
	if parentID == "" || len(childIDs) == 0 || mode == WakeupNone {
		return ""
	}
	bid := e.store.NextID("wb")
	b := &wakeupBarrier{
		ID:              bid,
		ParentSessionID: parentID,
		ChildIDs:        append([]string(nil), childIDs...),
		Mode:            mode,
		Label:           strings.TrimSpace(label),
		CreatedAtMs:     time.Now().UnixMilli(),
		Settled:         make(map[string]DelegateSubagentResult, len(childIDs)),
	}
	e.mu.Lock()
	e.wakeupBarriers[bid] = b
	e.persistOrchStateLocked()
	e.mu.Unlock()
	return bid
}

func (e *Engine) cancelBarriersForParent(parentID string) {
	if parentID == "" {
		return
	}
	e.mu.Lock()
	changed := false
	for id, b := range e.wakeupBarriers {
		if b != nil && b.ParentSessionID == parentID {
			b.Cancelled = true
			delete(e.wakeupBarriers, id)
			changed = true
		}
	}
	if changed {
		e.persistOrchStateLocked()
	}
	e.mu.Unlock()
}

func (e *Engine) onDelegatedChildSettled(childID string, res DelegateSubagentResult) {
	// Release any advisory file locks held by this subagent on completion.
	e.releaseFileClaimsForSubagent(childID)

	var readyBarriers []*wakeupBarrier
	e.mu.Lock()
	for id, b := range e.wakeupBarriers {
		if b == nil || b.Triggered || b.Cancelled {
			continue
		}
		member := false
		for _, cid := range b.ChildIDs {
			if cid == childID {
				member = true
				break
			}
		}
		if !member {
			continue
		}
		if b.Settled == nil {
			b.Settled = make(map[string]DelegateSubagentResult)
		}
		b.Settled[childID] = res

		shouldFire := false
		switch b.Mode {
		case WakeupAnyDone:
			shouldFire = true
		default: // all_done
			allDone := true
			for _, cid := range b.ChildIDs {
				if _, ok := b.Settled[cid]; !ok {
					allDone = false
					break
				}
			}
			shouldFire = allDone
		}
		if shouldFire {
			b.Triggered = true
			cp := *b
			cp.Settled = make(map[string]DelegateSubagentResult, len(b.Settled))
			for k, v := range b.Settled {
				cp.Settled[k] = v
			}
			readyBarriers = append(readyBarriers, &cp)
			delete(e.wakeupBarriers, id)
		}
	}
	if len(readyBarriers) > 0 {
		e.persistOrchStateLocked()
	}
	e.mu.Unlock()

	for _, b := range readyBarriers {
		go e.fireParentWakeup(b)
	}
}

// triggerDirectAsyncWakeup immediately fires a single aggregated parent wakeup (used by async RunDebate / RunDAG).
func (e *Engine) triggerDirectAsyncWakeup(parentID, label, summaryBody string, results []DelegateSubagentResult) {
	b := &wakeupBarrier{
		ID:              e.store.NextID("wb"),
		ParentSessionID: parentID,
		Mode:            WakeupAllDone,
		Label:           label,
		CustomSummary:   summaryBody,
		Settled:         make(map[string]DelegateSubagentResult, len(results)),
	}
	for _, r := range results {
		b.ChildIDs = append(b.ChildIDs, r.SubagentID)
		b.Settled[r.SubagentID] = r
	}
	go e.fireParentWakeup(b)
}

func (e *Engine) fireParentWakeup(b *wakeupBarrier) {
	if b == nil || b.ParentSessionID == "" {
		return
	}
	// Ensure parent session still exists and isn't archived/locked.
	parent, ok := e.lookupSession(b.ParentSessionID)
	if !ok || parent.IsArchived || parent.IsLocked {
		return
	}

	var names []string
	var sb strings.Builder
	titlePrefix := "🔔 后台子代理已完成"
	if b.Label != "" {
		titlePrefix = "🔔 " + b.Label + " 已完成"
	}
	fmt.Fprintf(&sb, "%s（%d/%d），请综合以下子代理结论直接向用户汇总：\n", titlePrefix, len(b.Settled), len(b.ChildIDs))

	if strings.TrimSpace(b.CustomSummary) != "" {
		sb.WriteByte('\n')
		sb.WriteString(strings.TrimSpace(b.CustomSummary))
		sb.WriteByte('\n')
	}

	for idx, cid := range b.ChildIDs {
		r, ok := b.Settled[cid]
		if !ok {
			if cur, err := e.GetDelegatedSubagentStatus(b.ParentSessionID, cid); err == nil {
				r = cur
			} else {
				continue
			}
		}
		shortName := r.Model
		if r.Title != "" && r.Title != r.Model {
			shortName = fmt.Sprintf("%s (%s)", r.Title, r.Model)
		}
		if r.DurationLabel != "" {
			names = append(names, fmt.Sprintf("%s %s", r.Model, r.DurationLabel))
		} else {
			names = append(names, r.Model)
		}
		if strings.TrimSpace(b.CustomSummary) == "" {
			fmt.Fprintf(&sb, "\n### %d. %s [%s · %s", idx+1, shortName, r.Status, r.Provider)
			if r.DurationLabel != "" {
				fmt.Fprintf(&sb, " · %s", r.DurationLabel)
			}
			if r.DiffAdded > 0 || r.DiffRemoved > 0 {
				fmt.Fprintf(&sb, " · +%d -%d", r.DiffAdded, r.DiffRemoved)
			}
			if r.WorktreeBranch != "" {
				fmt.Fprintf(&sb, " · 分支 %s", r.WorktreeBranch)
			}
			sb.WriteString("]\n")
			if r.Error != "" {
				fmt.Fprintf(&sb, "错误：%s\n", r.Error)
			}
			if strings.TrimSpace(r.Output) != "" {
				sb.WriteString(truncateRunes(r.Output, 6000))
				sb.WriteByte('\n')
			}
		}
	}

	// Emit one aggregated mobile/desktop notification.
	lang := e.store.AppLanguage()
	parentTitle := ""
	parentProjectID := ""
	e.store.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ID == b.ParentSessionID {
				parentTitle = strings.TrimSpace(s.Title)
				if s.ProjectID != nil {
					parentProjectID = strings.TrimSpace(*s.ProjectID)
				}
				break
			}
		}
	})
	notifyTitle := i18n.T(lang, "🔔 后台子代理已完成", "🔔 Background subagents completed")
	if b.Label != "" {
		notifyTitle = "🔔 " + b.Label + i18n.T(lang, " 已完成", " completed")
	} else if parentTitle != "" {
		notifyTitle = "🔔 " + parentTitle + i18n.T(lang, " · 子代理已完成", " · Subagents completed")
	}
	notifyBody := strings.Join(names, " · ")
	if notifyBody == "" {
		notifyBody = i18n.T(lang, "所有后台子代理已完成，主会话正在汇总", "All background subagents finished; main session is summarizing")
	}
	convName := parentTitle
	if convName == "" {
		convName = notifyTitle
	}
	e.store.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventNotify,
		Notify: &proto.NotifyEvent{
			Kind:             "subagent_complete",
			Title:            proto.StripMarkdownForNotification(notifyTitle),
			Body:             proto.FormatNotificationText(notifyBody, 90),
			TargetID:         b.ParentSessionID,
			TargetType:       "session",
			SenderID:         b.ParentSessionID,
			SenderName:       proto.StripMarkdownForNotification(convName),
			ConversationName: proto.StripMarkdownForNotification(convName),
			ProjectID:        parentProjectID,
		},
		TimestampMs: time.Now().UnixMilli(),
	})

	// Queue cleanly onto the parent session: runs immediately if parent is idle,
	// or drains automatically the instant parent finishes its current turn!
	e.SendChat(context.Background(), ChatSendParams{
		SessionID:          b.ParentSessionID,
		Text:               strings.TrimSpace(sb.String()),
		Behavior:           "queue",
		SuppressMultiAgent: true,
	})
}
