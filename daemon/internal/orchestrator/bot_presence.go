package orchestrator

import (
	"context"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

var fileHintRe = regexp.MustCompile(`([A-Za-z0-9_.-]+\.(?:go|swift|kt|kts|ts|tsx|js|jsx|py|rs|md|json|ya?ml|xml|sql|sh|css|html|cpp|cc|c|h|hpp))`)

// HumanizeBotProcessActivity translates low-level tool/command steps into concise,
// conversational Chinese phrases suitable for an IM-style Bot chat header & activity pill.
func HumanizeBotProcessActivity(step proto.BotProcessStep) string {
	title := strings.TrimSpace(step.Title)
	cmd := strings.TrimSpace(step.Command)
	combined := strings.ToLower(title + " " + cmd)

	fileHint := ""
	if m := fileHintRe.FindStringSubmatch(cmd); len(m) == 2 {
		fileHint = m[1]
	} else if m := fileHintRe.FindStringSubmatch(title); len(m) == 2 {
		fileHint = m[1]
	}

	containsAny := func(s string, keys ...string) bool {
		for _, k := range keys {
			if strings.Contains(s, k) {
				return true
			}
		}
		return false
	}

	switch {
	case containsAny(combined, "memory_search", "memory_upsert", "memory_forget", "user_profile", "soul_evolve", "长期记忆", "用户画像", "人设进化"):
		return "正在更新长期记忆…"
	case containsAny(combined, "skill_save", "skill_load", "skill_list", "技能"):
		return "正在调用技能库…"
	case containsAny(combined, "ask_teammate", "dispatch_teammates", "plan_dispatch", "list_teammates", "delegate_subagent", "cross_model_debate", "run_debate", "run_dag", "队友", "协作", "派工", "流水线", "盲审"):
		return "正在与队友协同处理…"
	case containsAny(combined, "browser_open", "browser_snapshot", "browser_act", "浏览器"):
		return "正在操作浏览器…"
	case containsAny(combined, "team_intel", "team_memory_search", "team_conversation_read", "全员团队情报", "团队记忆", "队友主线对话"):
		return "正在汇集全员团队情报…"
	case containsAny(combined, "proactive_config", "proactive_preview", "主动脉搏"):
		return "正在调整主动脉搏…"
	case containsAny(combined, "routine_upsert", "routine_list", "routine_delete", "定时例程"):
		return "正在配置定时例程…"
	case containsAny(combined, "workspace_rollback", "回滚", "快照恢复"):
		return "正在恢复工作区快照…"
	case containsAny(combined, "generate_image", "生成配图"):
		return "正在生成配图…"
	case containsAny(combined, "external_mcp", "mcp_"):
		return "正在调用扩展工具…"
	case containsAny(combined, "macos_local", "日历", "提醒事项", "备忘录", "剪贴板"):
		return "正在读取本机信息…"
	case containsAny(combined, "web_search", "search_web", "fetch", "curl", "http://", "https://", "http_request", "联网", "网页"):
		return "正在查资料…"
	case containsAny(combined, "go test", "swift test", "gradlew test", "pytest", "vitest", "jest", "npm test", "sandbox_eval", "单元测试", "测试"):
		return "正在运行测试验证…"
	case containsAny(combined, "build", "compile", "bundle", "assemble", "cargo ", "workspace_script", "构建", "编译", "打包"):
		return "正在构建验证…"
	case containsAny(combined, "git diff", "git status", "git log", "git ", "gh_list", "diff", "代码变更"):
		return "正在检查代码变更…"
	case containsAny(combined, "edit_file", "write_file", "apply_patch", "patch", "写入", "修改", "编辑", "重写"):
		if fileHint != "" {
			return "正在修改 " + fileHint + "…"
		}
		return "正在修改代码…"
	case containsAny(combined, "read_file", "view_file", "cat ", "head ", "tail ", "sed ", "查看", "读取", "翻看"):
		if fileHint != "" {
			return "正在翻看 " + fileHint + "…"
		}
		return "正在翻看工作区文件…"
	case containsAny(combined, "grep", "ripgrep", "rg ", "find ", "glob", "ls ", "search", "rag", "检索", "搜索", "查找"):
		return "正在检索相关代码…"
	case containsAny(combined, "run_command", "shell", "terminal", "bash", "zsh", "exec", "命令", "终端"):
		return "正在执行命令…"
	case containsAny(combined, "plan", "think", "analy", "梳理", "规划", "分析"):
		return "正在梳理思路…"
	}

	if fileHint != "" {
		return "正在处理 " + fileHint + "…"
	}
	if title != "" {
		clean := strings.TrimPrefix(title, "正在")
		clean = strings.TrimRight(clean, "….")
		if clean != "" && utf8.RuneCountInString(clean) <= 18 {
			return "正在" + clean + "…"
		}
	}
	return "正在推进任务…"
}

// ReplyRhythmSystemPrompt returns an optional conversational pacing prompt for NATURAL rhythm bots.
// Zero extra API calls or latency; EFFICIENT bots return empty string.
func ReplyRhythmSystemPrompt(rhythm string) string {
	if !strings.EqualFold(strings.TrimSpace(rhythm), "NATURAL") {
		return ""
	}
	return "[对话节奏约定]\n" +
		"你是一位真实在线的协作队友，保持自然、简洁、有温度的聊天感：\n" +
		"- 简单问候或短问题直接轻快回答，避免机械套话。\n" +
		"- 面对排查、方案设计或多步骤任务时，第一行先用极短一句自然承接（例如「收到，我先帮你看下这块。」），空一行后再分点给出清晰结论，段落轻盈易读。"
}

func upsertAutoBotReaction(reactions []proto.BotBubbleReaction, botID, emoji string, nowMs int64) []proto.BotBubbleReaction {
	if botID == "" || emoji == "" {
		return reactions
	}
	out := make([]proto.BotBubbleReaction, 0, len(reactions)+1)
	replaced := false
	for _, r := range reactions {
		if !r.IsFromUser && r.ActorID == botID {
			if !replaced {
				out = append(out, proto.BotBubbleReaction{
					Emoji:       emoji,
					ActorID:     botID,
					IsFromUser:  false,
					CreatedAtMs: nowMs,
				})
				replaced = true
			}
			continue
		}
		out = append(out, r)
	}
	if !replaced {
		out = append(out, proto.BotBubbleReaction{
			Emoji:       emoji,
			ActorID:     botID,
			IsFromUser:  false,
			CreatedAtMs: nowMs,
		})
	}
	return out
}

func hasAutoBotReaction(reactions []proto.BotBubbleReaction, botID, emoji string) bool {
	for _, r := range reactions {
		if !r.IsFromUser && r.ActorID == botID && r.Emoji == emoji {
			return true
		}
	}
	return false
}

// clearAutoBotReactions removes transient bot-applied reactions (e.g. 👀, 📌) once a task finishes
// or is stopped, while always preserving manual user reactions (IsFromUser == true).
func clearAutoBotReactions(reactions []proto.BotBubbleReaction, botID string) []proto.BotBubbleReaction {
	if len(reactions) == 0 {
		return reactions
	}
	var out []proto.BotBubbleReaction
	changed := false
	for _, r := range reactions {
		if !r.IsFromUser && (botID == "" || r.ActorID == botID) {
			changed = true
			continue
		}
		out = append(out, r)
	}
	if !changed {
		return reactions
	}
	return out
}

func toggleUserBubbleReaction(reactions []proto.BotBubbleReaction, emoji string, nowMs int64) ([]proto.BotBubbleReaction, bool) {
	out := make([]proto.BotBubbleReaction, 0, len(reactions)+1)
	removed := false
	for _, r := range reactions {
		if r.IsFromUser && r.Emoji == emoji {
			removed = true
			continue
		}
		out = append(out, r)
	}
	if removed {
		return out, false
	}
	out = append(out, proto.BotBubbleReaction{
		Emoji:       emoji,
		ActorID:     "user",
		IsFromUser:  true,
		CreatedAtMs: nowMs,
	})
	return out, true
}

func setBotLiveExpression(c *proto.BotConversation, statusText string, expr BotExpression) {
	c.LiveStatusText = statusText
	c.LiveEmoji = expr.Emoji
	c.LiveAction = expr.Action
	c.LiveEye = expr.Eye
}

func clearBotLiveExpression(c *proto.BotConversation) {
	c.LiveStatusText = ""
	c.LiveEmoji = ""
	c.LiveAction = ""
	c.LiveEye = ""
}

func emitBotActivity(st *store.Store, convID string, topicID, sideID *string, bid, activityLabel, convStatus string) {
	emitBotActivityWithExpr(st, convID, topicID, sideID, bid, activityLabel, convStatus, nil)
}

func emitBotActivityWithExpr(st *store.Store, convID string, topicID, sideID *string, bid, activityLabel, convStatus string, expr *BotExpression) {
	topicStr := ""
	if topicID != nil {
		topicStr = *topicID
	}
	sideStr := ""
	if sideID != nil {
		sideStr = *sideID
	}
	statusCopy := convStatus
	st.MutateAndEmit("botActivity", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				if c.RunState != "RUNNING" {
					return proto.DeltaPatch{}
				}
				changed := false
				if c.LiveStatusText != statusCopy {
					c.LiveStatusText = statusCopy
					changed = true
				}
				var emojiPtr, actionPtr, eyePtr *string
				if expr != nil {
					if c.LiveEmoji != expr.Emoji {
						c.LiveEmoji = expr.Emoji
						changed = true
					}
					if c.LiveAction != expr.Action {
						c.LiveAction = expr.Action
						changed = true
					}
					if c.LiveEye != expr.Eye {
						c.LiveEye = expr.Eye
						changed = true
					}
					eCopy, aCopy, eyeCopy := expr.Emoji, expr.Action, expr.Eye
					emojiPtr = &eCopy
					actionPtr = &aCopy
					eyePtr = &eyeCopy
				}
				if bid != "" {
					c = mapScopedBotBubbles(c, topicID, sideID, func(b proto.BotChatBubble) proto.BotChatBubble {
						if b.ID == bid && b.ActivityLabel != activityLabel {
							b.ActivityLabel = activityLabel
							changed = true
						}
						return b
					})
				}
				if !changed {
					return proto.DeltaPatch{}
				}
				d.BotConversations[i] = c
				return proto.DeltaPatch{
					Kind:           "botActivity",
					BotConvID:      convID,
					TopicID:        topicStr,
					SideChatID:     sideStr,
					BubbleID:       bid,
					ActivityLabel:  activityLabel,
					LiveStatusText: &statusCopy,
					LiveEmoji:      emojiPtr,
					LiveAction:     actionPtr,
					LiveEye:        eyePtr,
				}
			}
		}
		return proto.DeltaPatch{}
	})
}

func emitBotExpressionOnly(st *store.Store, convID string, expr BotExpression) {
	if convID == "" || expr.IsEmpty() {
		return
	}
	st.MutateAndEmit("botActivity", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				if c.RunState != "RUNNING" {
					return proto.DeltaPatch{}
				}
				changed := false
				if expr.Emoji != "" && c.LiveEmoji != expr.Emoji {
					c.LiveEmoji = expr.Emoji
					changed = true
				}
				if expr.Action != "" && c.LiveAction != expr.Action {
					c.LiveAction = expr.Action
					changed = true
				}
				if c.LiveEye != expr.Eye {
					c.LiveEye = expr.Eye
					changed = true
				}
				if !changed {
					return proto.DeltaPatch{}
				}
				d.BotConversations[i] = c
				eCopy, aCopy, eyeCopy := c.LiveEmoji, c.LiveAction, c.LiveEye
				return proto.DeltaPatch{
					Kind:       "botActivity",
					BotConvID:  convID,
					LiveEmoji:  &eCopy,
					LiveAction: &aCopy,
					LiveEye:    &eyeCopy,
				}
			}
		}
		return proto.DeltaPatch{}
	})
}

func (e *Engine) updateUserBubblePresence(
	convID string,
	topicID, sideID *string,
	userBubbleID string,
	deliveryStatus string,
	botID string,
	autoEmoji string,
	onlyUpgradeFromEmoji string,
	convStatus *string,
) {
	if convID == "" {
		return
	}
	nowMs := time.Now().UnixMilli()
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				changed := false
				if convStatus != nil && c.LiveStatusText != *convStatus {
					c.LiveStatusText = *convStatus
					changed = true
				}
				if userBubbleID != "" {
					c = mapScopedBotBubbles(c, topicID, sideID, func(b proto.BotChatBubble) proto.BotChatBubble {
						if b.ID != userBubbleID {
							return b
						}
						if deliveryStatus != "" && b.DeliveryStatus != deliveryStatus && b.DeliveryStatus != "FAILED" {
							b.DeliveryStatus = deliveryStatus
							changed = true
						}
						if botID != "" && autoEmoji != "" {
							if onlyUpgradeFromEmoji == "" || hasAutoBotReaction(b.Reactions, botID, onlyUpgradeFromEmoji) {
								if !hasAutoBotReaction(b.Reactions, botID, autoEmoji) {
									b.Reactions = upsertAutoBotReaction(b.Reactions, botID, autoEmoji, nowMs)
									changed = true
								}
							}
						}
						return b
					})
				}
				if !changed {
					return proto.DeltaPatch{}
				}
				c.MessageSeq++
				d.BotConversations[i] = c
				return proto.DeltaPatch{BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})
}

// ToggleBotBubbleReaction toggles a user emoji reaction on any bubble in a Bot conversation
// and, for main-chat bot replies with auto-memory enabled, feeds back a lightweight preference cue.
func (e *Engine) ToggleBotBubbleReaction(convID, bubbleID, emoji string, topicID, sideID *string) (proto.BotConversation, bool) {
	cleanEmoji := strings.TrimSpace(emoji)
	if convID == "" || bubbleID == "" || cleanEmoji == "" || len(cleanEmoji) > 24 {
		return proto.BotConversation{}, false
	}
	nowMs := time.Now().UnixMilli()
	var (
		outConv       proto.BotConversation
		found         bool
		added         bool
		targetIsBot   bool
		targetBotID   string
		targetExcerpt string
		inSideChat    bool
		leadBot       proto.BotContact
		memEnabled    bool
	)

	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		memEnabled = e.isPluginEnabled(d.Plugins, "pl_memory")
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				var foundTopic, foundSide *string
				if topicID != nil || sideID != nil {
					foundTopic = topicID
					foundSide = sideID
					if sideID != nil && *sideID != "" {
						inSideChat = true
					}
					c = mapScopedBotBubbles(c, topicID, sideID, func(b proto.BotChatBubble) proto.BotChatBubble {
						if b.ID == bubbleID {
							found = true
							b.Reactions, added = toggleUserBubbleReaction(b.Reactions, cleanEmoji, nowMs)
							targetIsBot = !b.IsFromUser
							if b.SpeakerBotID != nil {
								targetBotID = *b.SpeakerBotID
							}
							targetExcerpt = truncateOneLine(b.Text, 64)
						}
						return b
					})
				}
				if !found {
					c, foundTopic, foundSide = mapAllBotBubbles(c, bubbleID, func(b proto.BotChatBubble) proto.BotChatBubble {
						found = true
						b.Reactions, added = toggleUserBubbleReaction(b.Reactions, cleanEmoji, nowMs)
						targetIsBot = !b.IsFromUser
						if b.SpeakerBotID != nil {
							targetBotID = *b.SpeakerBotID
						}
						targetExcerpt = truncateOneLine(b.Text, 64)
						return b
					})
					if foundSide != nil && *foundSide != "" {
						inSideChat = true
					}
				}
				if !found {
					return proto.DeltaPatch{}
				}
				if targetBotID == "" {
					targetBotID = c.BotID
				}
				for _, b := range d.Bots {
					if b.ID == targetBotID {
						leadBot = b
						break
					}
				}
				c.MessageSeq++
				store.ClearBotConvUnread(&c, foundTopic, foundSide, false)
				c.MessageSeq++
				d.BotConversations[i] = c
				outConv = c
				return proto.DeltaPatch{BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})

	if found && added && targetIsBot && !inSideChat && leadBot.ID != "" {
		bID := leadBot.ID
		autoMem := leadBot.AutoUpdateMemory && memEnabled && targetExcerpt != ""
		e.spawnBackground(func(_ context.Context) {
			e.RecordProactiveReaction(bID, bubbleID, cleanEmoji)
			if autoMem {
				e.distillReactionPreference(bID, cleanEmoji, targetExcerpt)
			}
		})
	}
	return outConv, found
}

func (e *Engine) distillReactionPreference(botID, emoji, replyExcerpt string) {
	var prefix string
	switch emoji {
	case "👍", "❤️", "🔥", "🎉", "✅":
		prefix = "正向反馈（" + emoji + "）："
	case "🤔", "👎", "😕":
		prefix = "待改进反馈（" + emoji + "）："
	default:
		return
	}

	var bot proto.BotContact
	e.store.Read(func(d *store.DiskState) {
		for _, b := range d.Bots {
			if b.ID == botID {
				bot = store.CloneBotContact(b)
				break
			}
		}
	})
	if bot.ID == "" {
		return
	}

	// Try semantic LLM reflection first when a live provider or test reflector is configured.
	plan, err := e.invokeLLMReflector(context.Background(), bot, e.ReadUserProfileMD(), "", replyExcerpt, emoji)
	if err == nil && !plan.Noop && (len(plan.BotOps) > 0 || len(plan.UserOps) > 0) {
		var taggedOps []MemoryDiffOp
		for _, op := range plan.BotOps {
			if strings.TrimSpace(op.Content) != "" && !strings.Contains(op.Content, "反馈（") {
				op.Content = prefix + strings.TrimSpace(op.Content)
			}
			if strings.TrimSpace(op.Section) == "" {
				op.Section = memSecStyle
			}
			taggedOps = append(taggedOps, op)
		}
		if len(taggedOps) > 0 {
			e.ApplyBotMemoryOps(botID, taggedOps, "刚刚由反馈进化")
		}
		if len(plan.UserOps) > 0 {
			_, _, _ = e.UpdateUserProfile(plan.UserOps)
		}
		if len(taggedOps) > 0 {
			return
		}
	}

	// Deterministic local fallback when offline or no provider configured.
	cue := prefix + replyExcerpt
	e.ApplyBotMemoryOps(botID, []MemoryDiffOp{{
		Action:  "add",
		Section: memSecStyle,
		Content: cue,
	}}, "刚刚")
}
