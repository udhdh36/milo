package orchestrator

import (
	"fmt"
	"math"
	"sort"
	"strings"
	"time"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/proto"
)

// TeamMemorySearchHit represents a cross-bot BM25 memory match visible to a CEO/Dispatcher Bot.
type TeamMemorySearchHit struct {
	BotID   string  `json:"botId"`
	BotName string  `json:"botName"`
	Handle  string  `json:"handle"`
	Tier    string  `json:"tier"` // L1_HOT | L2_ARCHIVE
	Section string  `json:"section"`
	Text    string  `json:"text"`
	Score   float64 `json:"score"`
}

func isDispatcherBot(bot proto.BotContact) bool {
	return strings.EqualFold(strings.TrimSpace(bot.RoleKind), "DISPATCHER")
}

// BuildTeamIntelBrief synthesizes a bounded, recency-sorted executive overview of ALL subordinate Bots'
// memories & recent main/group conversations (strictly excluding isolated SideChats), plus active
// coding projects/sessions. Intended exclusively for the CEO / DISPATCHER Bot.
func (e *Engine) BuildTeamIntelBrief(dispatcher proto.BotContact, snap proto.WorkspaceSyncSnapshot, maxRunes int) string {
	if maxRunes <= 0 {
		maxRunes = 1500
	}
	botByID := make(map[string]proto.BotContact, len(snap.Bots))
	for _, b := range snap.Bots {
		botByID[b.ID] = b
	}

	type botIntelItem struct {
		bot         proto.BotContact
		lastActMs   int64
		orderSeq    int
		memBullets  []string
		recentLines []string
		pendingNote string
	}

	convByBot := make(map[string][]proto.BotConversation)
	var groupConvs []proto.BotConversation
	for _, c := range snap.BotConversations {
		if strings.EqualFold(c.Kind, "GROUP") {
			groupConvs = append(groupConvs, c)
			continue
		}
		convByBot[c.BotID] = append(convByBot[c.BotID], c)
	}

	now := time.Now()
	var items []botIntelItem
	for _, b := range snap.Bots {
		if b.ID == dispatcher.ID {
			continue
		}
		it := botIntelItem{bot: b}
		// Extract high-value L1 MEMORY.md bullets (preferring newest entries inside each section
		// so recent interests & lessons surface ahead of older setup logs).
		_, secs := parseMemoryMarkdown(b.MemoryMarkdown)
		for _, sec := range secs {
			for bi := len(sec.Items) - 1; bi >= 0; bi-- {
				clean := truncateOneLine(sec.Items[bi], 72)
				if clean == "" {
					continue
				}
				if len(it.memBullets) < 4 {
					it.memBullets = append(it.memBullets, fmt.Sprintf("[%s] %s", sec.Heading, clean))
				}
			}
		}

		// Extract recent main-chat bubbles (STRICTLY excluding SideChats!).
		var latestMsgs []proto.BotChatBubble
		for _, c := range convByBot[b.ID] {
			if c.OrderSeq > it.orderSeq {
				it.orderSeq = c.OrderSeq
			}
			for mi, m := range c.Messages {
				// A scheduled instruction is for its owner. Share the result,
				// never the trigger or a bubble attributed to another DM.
				if m.IsContextResetMarker || (m.IsFromUser && isBotScheduledPrompt(m.Text)) ||
					(!m.IsFromUser && m.SpeakerBotID != nil && *m.SpeakerBotID != "" && *m.SpeakerBotID != b.ID) {
					continue
				}
				if m.CreatedAtMs > it.lastActMs {
					it.lastActMs = m.CreatedAtMs
				}
				if isProactiveCardFreshAndActive(c.Messages, mi, now) {
					if m.ApprovalCard != nil && (strings.EqualFold(m.ApprovalCard.Decision, "PENDING") || strings.TrimSpace(m.ApprovalCard.Decision) == "") {
						it.pendingNote = "待审批: " + truncateOneLine(m.ApprovalCard.Title, 40)
					} else if m.QuestionCard != nil && (m.QuestionCard.SelectedOption == nil || strings.TrimSpace(*m.QuestionCard.SelectedOption) == "") && m.ProactiveKind == "" {
						it.pendingNote = "待拍板: " + truncateOneLine(m.QuestionCard.Question, 40)
					} else if m.TakeoverCard != nil && !m.TakeoverCard.IsResolved {
						it.pendingNote = "待人工接管: " + truncateOneLine(m.TakeoverCard.Title, 40)
					}
				}
				if strings.TrimSpace(m.Text) != "" {
					latestMsgs = append(latestMsgs, m)
				}
			}
		}
		if len(latestMsgs) > 3 {
			latestMsgs = latestMsgs[len(latestMsgs)-3:]
		}
		for _, m := range latestMsgs {
			role := b.Name
			if m.IsFromUser {
				role = "用户"
			}
			it.recentLines = append(it.recentLines, fmt.Sprintf("%s: %s", role, truncateOneLine(m.Text, 80)))
		}
		if len(it.memBullets) > 0 || len(it.recentLines) > 0 || it.pendingNote != "" {
			items = append(items, it)
		}
	}

	sort.Slice(items, func(i, j int) bool {
		if items[i].lastActMs != items[j].lastActMs {
			return items[i].lastActMs > items[j].lastActMs
		}
		return items[i].orderSeq > items[j].orderSeq
	})

	var sb strings.Builder
	if len(items) > 0 {
		sb.WriteString("【下属 Bot 记忆与主线动态】\n")
		for idx, it := range items {
			if idx >= 8 {
				break
			}
			handle := strings.TrimSpace(it.bot.Handle)
			if handle == "" {
				handle = it.bot.ID
			}
			fmt.Fprintf(&sb, "- %s（%s | %s", it.bot.Name, handle, strings.TrimSpace(it.bot.RoleTag))
			if it.lastActMs > 0 {
				fmt.Fprintf(&sb, " | 最近活跃 %s", formatRelativeAge(it.lastActMs))
			}
			sb.WriteString("）\n")
			if it.pendingNote != "" {
				fmt.Fprintf(&sb, "  · 状态提醒：%s\n", it.pendingNote)
			}
			if len(it.memBullets) > 0 {
				fmt.Fprintf(&sb, "  · 记忆要点：%s\n", strings.Join(it.memBullets, "；"))
			}
			if len(it.recentLines) > 0 {
				fmt.Fprintf(&sb, "  · 近期对话：%s\n", strings.Join(it.recentLines, " / "))
			}
		}
	}

	// Recent active group chats (top 3 by recency).
	type groupDigest struct {
		title     string
		lastActMs int64
		lines     []string
	}
	var gDigests []groupDigest
	for _, g := range groupConvs {
		var msgs []proto.BotChatBubble
		msgs = append(msgs, g.Messages...)
		for _, tp := range g.Topics {
			msgs = append(msgs, tp.Messages...)
		}
		var maxMs int64
		var nonEmpty []proto.BotChatBubble
		for _, m := range msgs {
			if m.IsContextResetMarker || strings.TrimSpace(m.Text) == "" {
				continue
			}
			if m.CreatedAtMs > maxMs {
				maxMs = m.CreatedAtMs
			}
			nonEmpty = append(nonEmpty, m)
		}
		if len(nonEmpty) == 0 {
			continue
		}
		if len(nonEmpty) > 3 {
			nonEmpty = nonEmpty[len(nonEmpty)-3:]
		}
		gd := groupDigest{title: strings.TrimSpace(g.Title), lastActMs: maxMs}
		if gd.title == "" {
			gd.title = g.ID
		}
		for _, m := range nonEmpty {
			who := "用户"
			if !m.IsFromUser {
				if m.SpeakerBotID != nil {
					if sbBot, ok := botByID[*m.SpeakerBotID]; ok && sbBot.Name != "" {
						who = sbBot.Name
					} else {
						who = *m.SpeakerBotID
					}
				} else {
					who = "助手"
				}
			}
			gd.lines = append(gd.lines, fmt.Sprintf("%s: %s", who, truncateOneLine(m.Text, 70)))
		}
		gDigests = append(gDigests, gd)
	}
	sort.Slice(gDigests, func(i, j int) bool { return gDigests[i].lastActMs > gDigests[j].lastActMs })
	if len(gDigests) > 0 {
		if sb.Len() > 0 {
			sb.WriteString("\n")
		}
		sb.WriteString("【近期群聊进展】\n")
		for i, gd := range gDigests {
			if i >= 3 {
				break
			}
			fmt.Fprintf(&sb, "- 群「%s」：%s\n", gd.title, strings.Join(gd.lines, " / "))
		}
	}

	// Active coding ChatSessions & Projects (top 5 non-archived root sessions).
	projNameByID := make(map[string]string, len(snap.Projects))
	for _, p := range snap.Projects {
		projNameByID[p.ID] = p.Name
	}
	var sessions []proto.ChatSession
	for _, s := range snap.Sessions {
		if s.IsArchived || (s.ParentSessionID != nil && strings.TrimSpace(*s.ParentSessionID) != "") {
			continue
		}
		if len(s.Messages) == 0 && !s.IsRunning {
			continue
		}
		sessions = append(sessions, s)
	}
	sort.Slice(sessions, func(i, j int) bool { return sessions[i].UpdatedAtMs > sessions[j].UpdatedAtMs })
	if len(sessions) > 0 {
		if sb.Len() > 0 {
			sb.WriteString("\n")
		}
		sb.WriteString("【近期编码项目会话】\n")
		for i, s := range sessions {
			if i >= 5 {
				break
			}
			projTag := ""
			if s.ProjectID != nil {
				if pn := projNameByID[*s.ProjectID]; pn != "" {
					projTag = "[" + pn + "] "
				}
			}
			stateTag := ""
			if s.IsRunning {
				stateTag = " (运行中)"
			} else if s.HasUnreadCompletion {
				stateTag = " (有新完成结果)"
			}
			ageTag := ""
			if age := formatRelativeAge(s.UpdatedAtMs); age != "" {
				ageTag = " [" + age + "]"
			}
			lastSnippet := ""
			for mi := len(s.Messages) - 1; mi >= 0; mi-- {
				if txt := strings.TrimSpace(s.Messages[mi].Text); txt != "" {
					who := "AI"
					if s.Messages[mi].IsUser {
						who = "用户"
					}
					lastSnippet = fmt.Sprintf(" — 最新 %s: %s", who, truncateOneLine(txt, 68))
					break
				}
			}
			fmt.Fprintf(&sb, "- %s%s%s%s%s\n", projTag, truncateOneLine(s.Title, 42), ageTag, stateTag, lastSnippet)
		}
	}

	out := strings.TrimSpace(sb.String())
	if utf8.RuneCountInString(out) > maxRunes {
		out = truncateRunes(out, maxRunes)
	}
	return out
}

// SearchTeamMemories performs cross-bot BM25 search across ALL Bots' L1 MEMORY.md and L2 archives.
func (e *Engine) SearchTeamMemories(snap proto.WorkspaceSyncSnapshot, query string, topK int) []TeamMemorySearchHit {
	q := strings.TrimSpace(query)
	if q == "" {
		return nil
	}
	if topK <= 0 {
		topK = 10
	}
	if topK > 24 {
		topK = 24
	}
	type candidate struct {
		bot     proto.BotContact
		tier    string
		section string
		text    string
		weight  float64
	}
	var cands []candidate
	for _, b := range snap.Bots {
		_, secs := parseMemoryMarkdown(b.MemoryMarkdown)
		for _, s := range secs {
			for _, item := range s.Items {
				cands = append(cands, candidate{
					bot:     b,
					tier:    "L1_HOT",
					section: s.Heading,
					text:    item,
					weight:  1.15,
				})
			}
		}
		if safeIdentifier(b.ID) != "" {
			e.memoryMu.Lock()
			arc := e.loadArchiveLocked(b.ID)
			e.memoryMu.Unlock()
			for _, it := range arc {
				w := it.Weight
				if w <= 0 {
					w = 0.8
				}
				cands = append(cands, candidate{
					bot:     b,
					tier:    "L2_ARCHIVE",
					section: it.Section,
					text:    it.Text,
					weight:  w,
				})
			}
		}
	}
	if len(cands) == 0 {
		return nil
	}
	docs := make([]string, len(cands))
	for i, c := range cands {
		docs[i] = c.bot.Name + " " + c.bot.Handle + " " + c.section + " " + c.text
	}
	scores := bm25ScoreDocs(q, docs)
	var hits []TeamMemorySearchHit
	for i, c := range cands {
		sc := scores[i] * c.weight
		if sc <= 0.05 {
			continue
		}
		hits = append(hits, TeamMemorySearchHit{
			BotID:   c.bot.ID,
			BotName: c.bot.Name,
			Handle:  c.bot.Handle,
			Tier:    c.tier,
			Section: c.section,
			Text:    c.text,
			Score:   math.Round(sc*1000) / 1000,
		})
	}
	sort.Slice(hits, func(i, j int) bool { return hits[i].Score > hits[j].Score })
	if len(hits) > topK {
		hits = hits[:topK]
	}
	return hits
}

// ReadTeamConversation returns the latest main-chat (or group-chat) bubbles for a target Bot or
// conversation ID/title. SideChat sandboxes are NEVER exposed.
func (e *Engine) ReadTeamConversation(snap proto.WorkspaceSyncSnapshot, target string, limit int) (string, error) {
	q := strings.TrimSpace(target)
	if q == "" {
		return "", fmt.Errorf("target 不能为空（可传 Bot @handle / 名称 / ID，或群聊 ID / 标题）")
	}
	if limit <= 0 {
		limit = 12
	}
	if limit > 30 {
		limit = 30
	}
	qLower := strings.ToLower(strings.TrimPrefix(q, "@"))

	botByID := make(map[string]proto.BotContact, len(snap.Bots))
	var matchedBotID string
	for _, b := range snap.Bots {
		botByID[b.ID] = b
		h := strings.ToLower(strings.TrimPrefix(strings.TrimSpace(b.Handle), "@"))
		if strings.EqualFold(b.ID, q) || (h != "" && h == qLower) || strings.EqualFold(strings.TrimSpace(b.Name), q) ||
			(qLower != "" && strings.Contains(strings.ToLower(b.Name), qLower)) {
			matchedBotID = b.ID
		}
	}

	var matchedConv *proto.BotConversation
	for i := range snap.BotConversations {
		c := &snap.BotConversations[i]
		if strings.EqualFold(c.ID, q) || strings.EqualFold(strings.TrimSpace(c.Title), q) {
			matchedConv = c
			break
		}
	}
	if matchedConv == nil && matchedBotID != "" {
		for i := range snap.BotConversations {
			c := &snap.BotConversations[i]
			if c.BotID == matchedBotID && !strings.EqualFold(c.Kind, "GROUP") {
				matchedConv = c
				break
			}
		}
	}
	if matchedConv == nil {
		// Fuzzy title match on group conversations.
		for i := range snap.BotConversations {
			c := &snap.BotConversations[i]
			if strings.Contains(strings.ToLower(c.Title), qLower) {
				matchedConv = c
				break
			}
		}
	}
	if matchedConv == nil {
		return "", fmt.Errorf("未找到匹配的 Bot 或会话：%s", target)
	}

	// Collect main-chat / group-topic bubbles ONLY (explicitly ignoring SideChats).
	var msgs []proto.BotChatBubble
	msgs = append(msgs, matchedConv.Messages...)
	if strings.EqualFold(matchedConv.Kind, "GROUP") {
		for _, tp := range matchedConv.Topics {
			msgs = append(msgs, tp.Messages...)
		}
	}
	var filtered []proto.BotChatBubble
	for _, m := range msgs {
		if m.IsContextResetMarker || strings.TrimSpace(m.Text) == "" {
			continue
		}
		filtered = append(filtered, m)
	}
	if len(filtered) == 0 {
		return fmt.Sprintf("会话「%s」目前暂无主线聊天记录（旁聊沙盒已按隐私规则自动隔离）。", matchedConv.Title), nil
	}
	if len(filtered) > limit {
		filtered = filtered[len(filtered)-limit:]
	}

	var sb strings.Builder
	fmt.Fprintf(&sb, "【会话：%s (%s | %s)，最近 %d 条主线消息（已排除旁聊）】\n", matchedConv.Title, matchedConv.ID, matchedConv.Kind, len(filtered))
	for _, m := range filtered {
		who := "用户"
		if !m.IsFromUser {
			if m.SpeakerBotID != nil {
				if sbBot, ok := botByID[*m.SpeakerBotID]; ok && sbBot.Name != "" {
					who = sbBot.Name
				} else {
					who = *m.SpeakerBotID
				}
			} else if lead, ok := botByID[matchedConv.BotID]; ok && lead.Name != "" {
				who = lead.Name
			} else {
				who = "助手"
			}
		}
		ts := strings.TrimSpace(m.Timestamp)
		if m.CreatedAtMs > 0 {
			ts = time.UnixMilli(m.CreatedAtMs).Format("01-02 15:04")
		}
		fmt.Fprintf(&sb, "- [%s] %s: %s\n", ts, who, truncateOneLine(m.Text, 240))
	}
	return strings.TrimSpace(sb.String()), nil
}

func formatRelativeAge(tsMs int64) string {
	if tsMs <= 0 {
		return ""
	}
	d := time.Since(time.UnixMilli(tsMs))
	if d < 0 {
		d = 0
	}
	switch {
	case d < time.Minute:
		return "刚刚"
	case d < time.Hour:
		return fmt.Sprintf("%d分钟前", int(d.Minutes()))
	case d < 24*time.Hour:
		return fmt.Sprintf("%d小时前", int(d.Hours()))
	default:
		return fmt.Sprintf("%d天前", int(d.Hours()/24))
	}
}
