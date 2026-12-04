package orchestrator

import (
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/proto"
)

// BotExpression captures the unified, single-source-of-truth live expression state
// pushed from the Go daemon to Android & macOS chat headers while a Bot turn is active.
type BotExpression struct {
	Emoji  string
	Action string
	Eye    string
}

// IsEmpty reports whether all expression slots are empty.
func (e BotExpression) IsEmpty() bool {
	return e.Emoji == "" && e.Action == "" && e.Eye == ""
}

// Canonical wire action keys (1:1 parity with Android BotAvatarAction.wireKey & macOS BotAvatarAction.wireKey).
var canonicalBotActions = map[string]string{
	// A. Acknowledge & Greeting
	"perk_up":     "👀",
	"wink_greet":  "👋",
	"happy_nod":   "👌",
	"excited_hop": "✨",
	"bow_polite":  "🙏",
	// B. Thinking & Reasoning
	"ponder_gaze":       "🤔",
	"eyes_dart_analyze": "🧠",
	"head_tilt_curious": "🧐",
	"squint_suspicious": "🤨",
	"chin_sway":         "💭",
	"deep_breath":       "🌬️",
	"eureka_spark":      "💡",
	"brain_orbit":       "🌀",
	// C. Tool Craft & Working
	"book_scan":        "📖",
	"detective_search": "🔍",
	"code_craft":       "✍️",
	"terminal_rhythm":  "⚡",
	"test_lab_check":   "🧪",
	"build_hammer":     "⚙️",
	"web_surf_float":   "🌐",
	"dispatch_conduct": "🤝",
	"speed_zip":        "🚀",
	// D. Typing & Expressing
	"typing_groove":       "⌨️",
	"chatter_bounce":      "💬",
	"whisper_lean":        "🤫",
	"sync_wave":           "🎵",
	"double_wink_playful": "😉",
	// E. Waiting, Celebration & Playful Reactions
	"wait_peek":       "✋",
	"wait_tap_sway":   "⏳",
	"celebrate_cheer": "🎉",
	"happy_spin_pop":  "🥳",
	"love_swoon":      "🥰",
	"jelly_wiggle":    "🫧",
	"giggle_shiver":   "🤭",
	"surprise_boing":  "😮",
	// F. Idle Life & Quirks
	"idle_breathe": "😌",
	"cozy_doze":    "😴",
	"sneeze_pop":   "🤧",
	"shy_peek":     "🙈",
	"stretch_yawn": "🥱",
	// G. High-Clarity Work & Content Expressions (14 new)
	"head_shake_no":   "🙅",
	"facepalm_sigh":   "🤦",
	"awkward_sweat":   "😅",
	"comfort_sway":    "🫂",
	"laugh_roll":      "😂",
	"mind_blown":      "🤯",
	"debate_seesaw":   "⚖️",
	"alert_rigid":     "⚠️",
	"salute_nod":      "👌",
	"touched_blink":   "🥹",
	"cozy_sway":       "☕",
	"diff_compare":    "🔀",
	"art_sketch":      "🎨",
	"rollback_rewind": "⏪",
}

// Flexible aliases so natural LLM stage-direction shorthand always resolves cleanly.
var botActionAliases = map[string]string{
	"nod":         "happy_nod",
	"yes":         "happy_nod",
	"agree":       "happy_nod",
	"ok":          "salute_nod",
	"confirm":     "salute_nod",
	"done":        "salute_nod",
	"salute":      "salute_nod",
	"no":          "head_shake_no",
	"shake":       "head_shake_no",
	"shake_no":    "head_shake_no",
	"disagree":    "head_shake_no",
	"reject":      "head_shake_no",
	"tilt":        "head_tilt_curious",
	"curious":     "head_tilt_curious",
	"question":    "head_tilt_curious",
	"confused":    "head_tilt_curious",
	"think":       "ponder_gaze",
	"thinking":    "ponder_gaze",
	"ponder":      "ponder_gaze",
	"analyze":     "eyes_dart_analyze",
	"eureka":      "eureka_spark",
	"aha":         "eureka_spark",
	"idea":        "eureka_spark",
	"spark":       "eureka_spark",
	"laugh":       "laugh_roll",
	"haha":        "laugh_roll",
	"funny":       "laugh_roll",
	"giggle":      "giggle_shiver",
	"chuckle":     "giggle_shiver",
	"comfort":     "comfort_sway",
	"empathy":     "comfort_sway",
	"warm":        "comfort_sway",
	"hug":         "comfort_sway",
	"gentle":      "comfort_sway",
	"sigh":        "facepalm_sigh",
	"sorry":       "facepalm_sigh",
	"apologize":   "facepalm_sigh",
	"facepalm":    "facepalm_sigh",
	"sad":         "facepalm_sigh",
	"oops":        "awkward_sweat",
	"awkward":     "awkward_sweat",
	"sweat":       "awkward_sweat",
	"nervous":     "awkward_sweat",
	"surprise":    "surprise_boing",
	"surprised":   "surprise_boing",
	"wow":         "surprise_boing",
	"shock":       "mind_blown",
	"shocked":     "mind_blown",
	"mindblown":   "mind_blown",
	"dizzy":       "mind_blown",
	"debate":      "debate_seesaw",
	"compare":     "debate_seesaw",
	"weigh":       "debate_seesaw",
	"seesaw":      "debate_seesaw",
	"alert":       "alert_rigid",
	"warn":        "alert_rigid",
	"warning":     "alert_rigid",
	"danger":      "alert_rigid",
	"serious":     "alert_rigid",
	"love":        "love_swoon",
	"blush":       "love_swoon",
	"praise":      "love_swoon",
	"touched":     "touched_blink",
	"thanks":      "touched_blink",
	"grateful":    "touched_blink",
	"cozy":        "cozy_sway",
	"chill":       "cozy_sway",
	"relax":       "cozy_sway",
	"sleepy":      "cozy_doze",
	"doze":        "cozy_doze",
	"tired":       "cozy_doze",
	"goodnight":   "cozy_doze",
	"celebrate":   "celebrate_cheer",
	"cheer":       "celebrate_cheer",
	"party":       "celebrate_cheer",
	"excited":     "excited_hop",
	"hop":         "excited_hop",
	"greet":       "wink_greet",
	"wave":        "wink_greet",
	"wink":        "wink_greet",
	"chat":        "chatter_bounce",
	"talk":        "chatter_bounce",
	"typing":      "typing_groove",
	"read":        "book_scan",
	"search":      "detective_search",
	"code":        "code_craft",
	"write":       "code_craft",
	"test":        "test_lab_check",
	"build":       "build_hammer",
	"diff":        "diff_compare",
	"art":         "art_sketch",
	"creative":    "art_sketch",
	"rewind":      "rollback_rewind",
	"rollback":    "rollback_rewind",
	"shy":         "shy_peek",
	"whisper":     "whisper_lean",
	"secret":      "whisper_lean",
	"wait":        "wait_peek",
	"skeptic":     "squint_suspicious",
	"suspicious":  "squint_suspicious",
	"peek":        "perk_up",
	"read_prompt": "perk_up",
}

var canonicalBotEyes = map[string]string{
	"normal":          "normal",
	"happy_arc":       "happy_arc",
	"happy":           "happy_arc",
	"arc":             "happy_arc",
	"smile":           "happy_arc",
	"sparkle_star":    "sparkle_star",
	"sparkle":         "sparkle_star",
	"star":            "sparkle_star",
	"chevron_squeeze": "chevron_squeeze",
	"chevron":         "chevron_squeeze",
	"squeeze":         "chevron_squeeze",
	"wince":           "chevron_squeeze",
	"sleepy_line":     "sleepy_line",
	"sleepy":          "sleepy_line",
	"tired":           "sleepy_line",
	"heart_eyes":      "heart_eyes",
	"heart":           "heart_eyes",
	"love":            "heart_eyes",
	"wide_surprise":   "wide_surprise",
	"wide":            "wide_surprise",
	"surprise":        "wide_surprise",
	"alert":           "wide_surprise",
	"skeptic_slant":   "skeptic_slant",
	"skeptic":         "skeptic_slant",
	"slant":           "skeptic_slant",
	"squint":          "skeptic_slant",
	"dizzy_ring":      "dizzy_ring",
	"dizzy":           "dizzy_ring",
	"shock":           "dizzy_ring",
	"gentle_comfort":  "gentle_comfort",
	"gentle":          "gentle_comfort",
	"comfort":         "gentle_comfort",
	"warm":            "gentle_comfort",
}

// NormalizeBotAction normalizes a raw action key or alias to a canonical wire action key.
func NormalizeBotAction(raw string) string {
	k := strings.ToLower(strings.TrimSpace(raw))
	k = strings.ReplaceAll(k, "-", "_")
	k = strings.ReplaceAll(k, " ", "_")
	if k == "" {
		return ""
	}
	if _, ok := canonicalBotActions[k]; ok {
		return k
	}
	if mapped, ok := botActionAliases[k]; ok {
		return mapped
	}
	return ""
}

// NormalizeBotEye normalizes a raw eye key or alias to a canonical wire eye key.
func NormalizeBotEye(raw string) string {
	k := strings.ToLower(strings.TrimSpace(raw))
	k = strings.ReplaceAll(k, "-", "_")
	k = strings.ReplaceAll(k, " ", "_")
	if k == "" {
		return ""
	}
	return canonicalBotEyes[k]
}

// IsValidLiveEmoji checks whether s is a concise Unicode emoji/symbol suitable for the header badge.
func IsValidLiveEmoji(s string) bool {
	s = strings.TrimSpace(s)
	if s == "" || len(s) > 24 {
		return false
	}
	hasSymbol := false
	for _, r := range s {
		if r == '\n' || r == '\r' || r == '[' || r == ']' || r == '|' || r == '"' || r == '\'' || r == '<' || r == '>' {
			return false
		}
		if r < 128 && (unicode.IsLetter(r) || unicode.IsDigit(r)) {
			return false
		}
		if r >= 0x2000 {
			hasSymbol = true
		}
	}
	return hasSymbol
}

// BotExpressionSystemPrompt instructs the model to emit lightweight, system-stripped stage
// direction tags so both header emoji and mascot choreography match text tone in real time.
func BotExpressionSystemPrompt() string {
	return "[实时神态同步协议（系统自动隐藏，绝不展示给用户）]\n" +
		"- 为了让聊天顶栏的小动物头像动作与状态 Emoji 实时贴合你的文字情绪，请在回复最开头（以及情绪/语气明显转折的新段落开头）附带一个极短标记：`[[mood:Emoji|动作|眼型]]`（眼型可省）。\n" +
		"- Emoji 不限，直接选最贴合当前话题或情绪的单个 Emoji（如 💡、😂、🫂、😅、⚠️、☕、🍜、📈、🎉、👌、🧐）。\n" +
		"- 动作请从以下常用键名里选最贴切的一项：\n" +
		"  happy_nod（赞同点头）、salute_nod（干脆确认）、head_shake_no（否定/劝阻摇头）、head_tilt_curious（好奇反问歪头）、eureka_spark（灵光一现）、laugh_roll（大笑）、giggle_shiver（偷笑）、comfort_sway（温柔安慰）、facepalm_sigh（叹气抱歉）、awkward_sweat（尴尬踩坑）、surprise_boing（惊讶）、mind_blown（大受震撼）、debate_seesaw（权衡利弊）、alert_rigid（严肃警告）、love_swoon（开心夸赞）、touched_blink（感动感谢）、cozy_sway（惬意日常）、cozy_doze（困倦晚安）、chatter_bounce（轻快聊天）、celebrate_cheer（欢呼搞定）。\n" +
		"- 可选眼型：happy_arc（^ ^）、sparkle_star（✦ ✦）、chevron_squeeze（> <）、sleepy_line（- -）、heart_eyes（♥ ♥）、wide_surprise（● ●）、skeptic_slant（◔ ◔）、dizzy_ring（◎ ◎）、gentle_comfort（◡ ◡）。\n" +
		"- 严守约束：整条回复最多写 1–3 次（仅在开头或语气明显转折处）；绝不要放进代码块或引号里，也不要向用户解释该标记。"
}

// ClassifyBotProcessExpression maps a live tool/execution step to BOTH its human-readable Chinese
// status phrase and its exact work-state BotExpression (Emoji + Action + Eye).
func ClassifyBotProcessExpression(step proto.BotProcessStep) (string, BotExpression) {
	phrase := HumanizeBotProcessActivity(step)
	title := strings.TrimSpace(step.Title)
	cmd := strings.TrimSpace(step.Command)
	out := strings.TrimSpace(step.OutputLog)
	combined := strings.ToLower(title + " " + cmd)

	containsAny := func(s string, keys ...string) bool {
		for _, k := range keys {
			if strings.Contains(s, k) {
				return true
			}
		}
		return false
	}

	if step.IsWarning || containsAny(strings.ToLower(out), "exit status", "failed", "error:", "panic:") && containsAny(combined, "retry", "重试", "修复", "fix") {
		if step.IsWarning {
			return phrase, BotExpression{Emoji: "🔧", Action: "awkward_sweat", Eye: "chevron_squeeze"}
		}
	}

	switch {
	case containsAny(combined, "memory_search", "memory_upsert", "memory_forget", "user_profile", "soul_evolve", "长期记忆", "用户画像", "人设进化"):
		return phrase, BotExpression{Emoji: "🗂️", Action: "ponder_gaze"}
	case containsAny(combined, "skill_save", "skill_load", "skill_list", "技能"):
		return phrase, BotExpression{Emoji: "🧩", Action: "eureka_spark", Eye: "sparkle_star"}
	case containsAny(combined, "cross_model_debate", "run_debate", "盲审", "辩论"):
		return phrase, BotExpression{Emoji: "⚖️", Action: "debate_seesaw", Eye: "skeptic_slant"}
	case containsAny(combined, "ask_teammate", "dispatch_teammates", "plan_dispatch", "list_teammates", "delegate_subagent", "run_dag", "队友", "协作", "派工", "流水线"):
		return phrase, BotExpression{Emoji: "🤝", Action: "dispatch_conduct"}
	case containsAny(combined, "browser_open", "browser_snapshot", "browser_act", "浏览器"):
		return phrase, BotExpression{Emoji: "🖥️", Action: "web_surf_float", Eye: "wide_surprise"}
	case containsAny(combined, "team_intel", "team_memory_search", "team_conversation_read", "全员团队情报", "团队记忆", "队友主线对话"):
		return phrase, BotExpression{Emoji: "🧭", Action: "ponder_gaze"}
	case containsAny(combined, "proactive_config", "proactive_preview", "主动脉搏"):
		return phrase, BotExpression{Emoji: "✨", Action: "eureka_spark", Eye: "sparkle_star"}
	case containsAny(combined, "routine_upsert", "routine_list", "routine_delete", "定时例程"):
		return phrase, BotExpression{Emoji: "⏰", Action: "salute_nod"}
	case containsAny(combined, "workspace_rollback", "回滚", "快照恢复"):
		return phrase, BotExpression{Emoji: "⏪", Action: "rollback_rewind"}
	case containsAny(combined, "generate_image", "生成配图"):
		return phrase, BotExpression{Emoji: "🎨", Action: "art_sketch", Eye: "sparkle_star"}
	case containsAny(combined, "external_mcp", "mcp_"):
		return phrase, BotExpression{Emoji: "🧩", Action: "terminal_rhythm"}
	case containsAny(combined, "macos_local", "日历", "提醒事项", "备忘录", "剪贴板"):
		return phrase, BotExpression{Emoji: "📅", Action: "book_scan"}
	case containsAny(combined, "web_search", "search_web", "fetch", "curl", "http://", "https://", "http_request", "联网", "网页"):
		return phrase, BotExpression{Emoji: "🌐", Action: "web_surf_float"}
	case containsAny(combined, "go test", "swift test", "gradlew test", "pytest", "vitest", "jest", "npm test", "sandbox_eval", "单元测试", "测试"):
		return phrase, BotExpression{Emoji: "🧪", Action: "test_lab_check", Eye: "skeptic_slant"}
	case containsAny(combined, "build", "compile", "bundle", "assemble", "cargo ", "workspace_script", "构建", "编译", "打包"):
		return phrase, BotExpression{Emoji: "⚙️", Action: "build_hammer"}
	case containsAny(combined, "git diff", "git status", "git log", "git ", "gh_list", "diff", "代码变更"):
		return phrase, BotExpression{Emoji: "🔀", Action: "diff_compare", Eye: "skeptic_slant"}
	case containsAny(combined, "edit_file", "write_file", "apply_patch", "patch", "写入", "修改", "编辑", "重写"):
		return phrase, BotExpression{Emoji: "✍️", Action: "code_craft"}
	case containsAny(combined, "read_file", "view_file", "cat ", "head ", "tail ", "sed ", "查看", "读取", "翻看"):
		return phrase, BotExpression{Emoji: "📖", Action: "book_scan"}
	case containsAny(combined, "grep", "ripgrep", "rg ", "find ", "glob", "ls ", "search", "rag", "检索", "搜索", "查找"):
		return phrase, BotExpression{Emoji: "🔍", Action: "detective_search"}
	case containsAny(combined, "run_command", "shell", "terminal", "bash", "zsh", "exec", "命令", "终端"):
		return phrase, BotExpression{Emoji: "⚡", Action: "terminal_rhythm"}
	case containsAny(combined, "plan", "think", "analy", "梳理", "规划", "分析"):
		return phrase, BotExpression{Emoji: "🧠", Action: "ponder_gaze"}
	default:
		return phrase, BotExpression{Emoji: "⚡", Action: "speed_zip"}
	}
}

// InferBotTextExpression provides a fast, zero-latency content-aware fallback expression
// whenever a provider or external CLI does not emit an explicit [[mood:...]] stage tag.
func InferBotTextExpression(text string) (BotExpression, bool) {
	trimmed := strings.TrimSpace(text)
	if utf8.RuneCountInString(trimmed) < 4 {
		return BotExpression{}, false
	}
	lower := strings.ToLower(trimmed)
	has := func(keys ...string) bool {
		for _, k := range keys {
			if strings.Contains(lower, k) {
				return true
			}
		}
		return false
	}

	switch {
	case has("抱歉", "不好意思", "对不起", "搞错了", "漏掉了", "写错了", "踩坑", "翻车", "sorry", "apolog", "my bad"):
		return BotExpression{Emoji: "😅", Action: "facepalm_sigh", Eye: "chevron_squeeze"}, true
	case has("执行失败", "报错", "崩溃", "失败了", "无法连接", "权限不足", "failed", "crash"):
		return BotExpression{Emoji: "🔧", Action: "awkward_sweat", Eye: "chevron_squeeze"}, true
	case has("千万不要", "不建议", "绝对不能", "禁止", "危险", "高风险", "安全隐患", "注意风险", "不要直接", "warning", "dangerous", "do not"):
		return BotExpression{Emoji: "⚠️", Action: "head_shake_no", Eye: "wide_surprise"}, true
	case has("辛苦了", "抱抱", "别难过", "别担心", "没关系的", "慢慢来", "我理解你", "陪着你", "安慰", "挺不容易"):
		return BotExpression{Emoji: "🫂", Action: "comfort_sway", Eye: "gentle_comfort"}, true
	case has("哈哈", "笑死", "太逗了", "段子", "幽默", "爆笑", "haha", "lmao", "lol", "😂"):
		return BotExpression{Emoji: "😂", Action: "laugh_roll", Eye: "happy_arc"}, true
	case has("震惊", "离谱", "没想到", "居然", "太炸裂", "反转", "mind blown", "whoa", "insane"):
		return BotExpression{Emoji: "🤯", Action: "mind_blown", Eye: "dizzy_ring"}, true
	case has("找到原因", "根因", "破案", "关键在于", "巧解", "原来如此", "灵感", "好主意", "点子", "eureka", "root cause"):
		return BotExpression{Emoji: "💡", Action: "eureka_spark", Eye: "sparkle_star"}, true
	case has("权衡", "优缺点", "一方面", "另一方面", "对比", "方案 a", "方案一", "trade-off", "pros and cons"):
		return BotExpression{Emoji: "⚖️", Action: "debate_seesaw", Eye: "skeptic_slant"}, true
	case has("全部通过", "搞定", "已全部完成", "0 警告", "恭喜", "完美收官", "太棒了", "大功告成", "all tests pass"):
		return BotExpression{Emoji: "🎉", Action: "celebrate_cheer", Eye: "happy_arc"}, true
	case has("晚安", "早点休息", "熬夜", "困了", "睡觉", "goodnight", "sleep well"):
		return BotExpression{Emoji: "🌙", Action: "cozy_doze", Eye: "sleepy_line"}, true
	case has("谢谢", "感谢", "暖心", "感动", "真厉害", "太赞了", "爱你", "夸", "thank you", "appreciate"):
		return BotExpression{Emoji: "🥰", Action: "touched_blink", Eye: "heart_eyes"}, true
	case has("咖啡", "拿铁", "美式", "奶茶", "下午茶", "coffee"):
		return BotExpression{Emoji: "☕", Action: "cozy_sway", Eye: "happy_arc"}, true
	case has("拉面", "火锅", "烧烤", "美食", "午饭", "晚饭", "早餐", "好吃", "餐厅"):
		return BotExpression{Emoji: "🍜", Action: "cozy_sway", Eye: "happy_arc"}, true
	case has("航班", "机票", "旅行", "旅游", "出差", "酒店", "行程"):
		return BotExpression{Emoji: "✈️", Action: "cozy_sway", Eye: "happy_arc"}, true
	case has("股票", "股价", "大涨", "营收", "增长", "指标", "财报", "数据走势"):
		return BotExpression{Emoji: "📈", Action: "eyes_dart_analyze"}, true
	case has("大跌", "暴跌", "亏损", "下滑", "回撤"):
		return BotExpression{Emoji: "📉", Action: "awkward_sweat", Eye: "chevron_squeeze"}, true
	case has("配色", "排版", "设计", "画画", "配图", "插画", "美学", "灵感创作"):
		return BotExpression{Emoji: "🎨", Action: "art_sketch", Eye: "sparkle_star"}, true
	case has("音乐", "听歌", "旋律", "歌单", "歌词"):
		return BotExpression{Emoji: "🎵", Action: "sync_wave", Eye: "happy_arc"}, true
	case has("收到", "没问题", "好的", "明白", "马上安排", "交给我", "got it", "on it"):
		return BotExpression{Emoji: "👌", Action: "salute_nod", Eye: "happy_arc"}, true
	case has("你好", "早安", "早上好", "下午好", "晚上好", "嗨", "hello", "hi there"):
		return BotExpression{Emoji: "👋", Action: "wink_greet", Eye: "happy_arc"}, true
	case strings.HasSuffix(trimmed, "？") || strings.HasSuffix(trimmed, "?") || has("你更倾向", "你想要", "确认一下", "哪一种", "吗？", "呢？"):
		return BotExpression{Emoji: "🧐", Action: "head_tilt_curious"}, true
	case has("代码", "函数", "接口", "重构", "架构", "数据库", "组件", "编译"):
		return BotExpression{Emoji: "💻", Action: "chatter_bounce"}, true
	default:
		return BotExpression{}, false
	}
}

// ParseMoodTagPayload parses the inner payload of [[mood:...]] into a validated BotExpression.
// Accepted formats:
//   - "💡|eureka_spark|sparkle_star"
//   - "💡|eureka_spark"
//   - "eureka_spark" (uses default emoji for the action)
//   - "☕" (emoji only -> pairs with cozy_sway / chatter_bounce)
func ParseMoodTagPayload(payload string) (BotExpression, bool) {
	raw := strings.TrimSpace(payload)
	if raw == "" {
		return BotExpression{}, false
	}
	parts := strings.Split(raw, "|")
	var emoji, action, eye string
	switch len(parts) {
	case 1:
		p0 := strings.TrimSpace(parts[0])
		if IsValidLiveEmoji(p0) {
			emoji = p0
		} else if a := NormalizeBotAction(p0); a != "" {
			action = a
		} else {
			return BotExpression{}, false
		}
	case 2:
		p0 := strings.TrimSpace(parts[0])
		p1 := strings.TrimSpace(parts[1])
		if IsValidLiveEmoji(p0) {
			emoji = p0
			action = NormalizeBotAction(p1)
			if action == "" {
				eye = NormalizeBotEye(p1)
			}
		} else if a := NormalizeBotAction(p0); a != "" {
			action = a
			eye = NormalizeBotEye(p1)
			if eye == "" && IsValidLiveEmoji(p1) {
				emoji = p1
			}
		} else {
			return BotExpression{}, false
		}
	default:
		p0 := strings.TrimSpace(parts[0])
		p1 := strings.TrimSpace(parts[1])
		p2 := strings.TrimSpace(parts[2])
		if IsValidLiveEmoji(p0) {
			emoji = p0
		}
		action = NormalizeBotAction(p1)
		eye = NormalizeBotEye(p2)
		if action == "" && !IsValidLiveEmoji(p0) {
			action = NormalizeBotAction(p0)
		}
		if eye == "" && action == "" {
			eye = NormalizeBotEye(p1)
		}
	}

	if emoji == "" && action != "" {
		emoji = canonicalBotActions[action]
	}
	if action == "" && emoji != "" {
		action = defaultActionForEmoji(emoji)
	}
	if emoji == "" && action == "" && eye == "" {
		return BotExpression{}, false
	}
	return BotExpression{
		Emoji:  emoji,
		Action: action,
		Eye:    eye,
	}, true
}

func defaultActionForEmoji(emoji string) string {
	switch emoji {
	case "😂", "🤣", "😆":
		return "laugh_roll"
	case "🤭", "😄", "😁":
		return "giggle_shiver"
	case "💡", "✨", "⚡":
		return "eureka_spark"
	case "🫂", "🫶", "💛", "🤍":
		return "comfort_sway"
	case "😅", "😬", "💦":
		return "awkward_sweat"
	case "🤦", "😔", "😞", "😢", "🥺":
		return "facepalm_sigh"
	case "🙅", "🚫", "❌":
		return "head_shake_no"
	case "⚠️", "🚨", "❗":
		return "alert_rigid"
	case "🤯", "😱", "😵":
		return "mind_blown"
	case "😮", "😲", "😯":
		return "surprise_boing"
	case "🧐", "❓", "🤨":
		return "head_tilt_curious"
	case "🤔", "🧠", "💭":
		return "ponder_gaze"
	case "⚖️":
		return "debate_seesaw"
	case "🎉", "🥳", "🏆", "🎊":
		return "celebrate_cheer"
	case "👌", "✅", "👍", "🫡":
		return "salute_nod"
	case "🥰", "❤️", "💖", "😍":
		return "love_swoon"
	case "🥹", "🙏":
		return "touched_blink"
	case "😴", "🌙", "🥱":
		return "cozy_doze"
	case "☕", "🍵", "🍜", "🍰", "✈️", "🌤️":
		return "cozy_sway"
	case "🎨", "🎬", "📸":
		return "art_sketch"
	case "🎵", "🎶", "🎧":
		return "sync_wave"
	case "👋":
		return "wink_greet"
	default:
		return "chatter_bounce"
	}
}

const moodTagPrefix = "[[mood:"
const moodTagMaxBytes = 80

// MoodTagStreamFilter incrementally strips [[mood:...]] stage-direction tags from streaming LLM text
// while preserving Markdown links, brackets, inline code, and fenced code blocks verbatim.
type MoodTagStreamFilter struct {
	onExpression func(BotExpression)

	// Code context tracking so [[mood:...]] inside code snippets is never touched.
	atLineStart  bool
	fenceRunChar byte
	fenceRunLen  int
	inFence      bool
	fenceChar    byte
	inInlineCode bool

	// Pending tag buffer (only populated while matching a prefix of "[[mood:...]]").
	pending strings.Builder

	// Trim one immediate separator (space or newline) right after a stripped tag at start of line/reply.
	trimOneSep      bool
	lastEmittedByte byte
}

// NewMoodTagStreamFilter creates a new incremental stage-direction tag filter.
func NewMoodTagStreamFilter(onExpression func(BotExpression)) *MoodTagStreamFilter {
	return &MoodTagStreamFilter{
		onExpression: onExpression,
		atLineStart:  true,
	}
}

// Process filters a streaming delta chunk and returns the clean user-visible text.
func (f *MoodTagStreamFilter) Process(chunk string) string {
	if chunk == "" {
		return ""
	}
	var out strings.Builder
	out.Grow(len(chunk))

	emitByte := func(b byte) {
		if f.trimOneSep {
			f.trimOneSep = false
			if b == '\r' {
				f.trimOneSep = true
				return
			}
			if b == '\n' && (f.lastEmittedByte == 0 || f.lastEmittedByte == '\n') {
				return
			}
			if b == ' ' && (f.lastEmittedByte == 0 || f.lastEmittedByte == '\n' || f.lastEmittedByte == ' ') {
				return
			}
		}
		out.WriteByte(b)
		f.lastEmittedByte = b

		// Maintain lightweight Markdown code-fence / inline-code tracking on emitted bytes.
		if b == '\n' {
			f.atLineStart = true
			f.fenceRunChar = 0
			f.fenceRunLen = 0
			f.inInlineCode = false
			return
		}
		if f.atLineStart {
			if (b == '`' || b == '~') && (f.fenceRunLen == 0 || f.fenceRunChar == b) {
				f.fenceRunChar = b
				f.fenceRunLen++
				if f.fenceRunLen == 3 {
					if !f.inFence {
						f.inFence = true
						f.fenceChar = b
					} else if f.fenceChar == b {
						f.inFence = false
						f.fenceChar = 0
					}
					f.atLineStart = false
					f.fenceRunLen = 0
					f.fenceRunChar = 0
				}
				return
			}
			if f.fenceRunLen == 0 && (b == ' ' || b == '\t') {
				return
			}
			// Leading 1-2 backticks on line start count as inline code when not in a fence.
			if !f.inFence && f.fenceRunChar == '`' && f.fenceRunLen == 1 {
				f.inInlineCode = !f.inInlineCode
			}
			f.atLineStart = false
			f.fenceRunLen = 0
			f.fenceRunChar = 0
		}
		if !f.inFence && b == '`' {
			f.inInlineCode = !f.inInlineCode
		}
	}

	flushPending := func() {
		if f.pending.Len() == 0 {
			return
		}
		s := f.pending.String()
		f.pending.Reset()
		for j := 0; j < len(s); j++ {
			emitByte(s[j])
		}
	}

	for i := 0; i < len(chunk); i++ {
		b := chunk[i]
		if f.atLineStart && f.fenceRunLen > 0 && b != f.fenceRunChar {
			if !f.inFence && f.fenceRunChar == '`' && f.fenceRunLen == 1 {
				f.inInlineCode = !f.inInlineCode
			}
			f.atLineStart = false
			f.fenceRunLen = 0
			f.fenceRunChar = 0
		}
		if f.inFence || f.inInlineCode {
			flushPending()
			emitByte(b)
			continue
		}

		if f.pending.Len() == 0 {
			if b == '[' {
				f.pending.WriteByte(b)
				continue
			}
			emitByte(b)
			continue
		}

		// Currently buffering a potential [[mood:...]] tag.
		curLen := f.pending.Len()
		if curLen < len(moodTagPrefix) {
			expected := moodTagPrefix[curLen]
			lowerB := b
			if lowerB >= 'A' && lowerB <= 'Z' {
				lowerB += 'a' - 'A'
			}
			if lowerB == expected {
				f.pending.WriteByte(b)
				continue
			}
			// Not a [[mood: tag (e.g. regular Markdown link [text](url) or [[wiki]]).
			flushPending()
			if b == '[' {
				f.pending.WriteByte(b)
			} else {
				emitByte(b)
			}
			continue
		}

		// Already matched "[[mood:"; wait for closing "]]" within tight bounds and single line.
		if b == '\n' || b == '\r' || f.pending.Len() >= moodTagMaxBytes {
			flushPending()
			emitByte(b)
			continue
		}
		f.pending.WriteByte(b)
		buf := f.pending.String()
		if strings.HasSuffix(buf, "]]") {
			payload := buf[len(moodTagPrefix) : len(buf)-2]
			if expr, ok := ParseMoodTagPayload(payload); ok {
				f.pending.Reset()
				f.trimOneSep = true
				if f.onExpression != nil {
					f.onExpression(expr)
				}
			} else {
				// Invalid payload inside [[mood:...]] -> strip anyway if looks like malformed mood tag,
				// or emit verbatim if empty.
				f.pending.Reset()
				f.trimOneSep = true
			}
		}
	}
	return out.String()
}

// Flush returns any remaining buffered non-tag prefix at stream end.
func (f *MoodTagStreamFilter) Flush() string {
	if f.pending.Len() == 0 {
		return ""
	}
	s := f.pending.String()
	f.pending.Reset()
	return s
}

// StripMoodTags removes all valid [[mood:...]] stage-direction tags outside Markdown code blocks
// and returns both the clean text and the last parsed BotExpression (if any).
func StripMoodTags(raw string) (string, BotExpression, bool) {
	var last BotExpression
	hasLast := false
	filter := NewMoodTagStreamFilter(func(expr BotExpression) {
		last = expr
		hasLast = true
	})
	cleaned := filter.Process(raw) + filter.Flush()
	return cleaned, last, hasLast
}

// botStreamExpressionTracker coordinates incremental [[mood:...]] stripping with throttled
// paragraph-level semantic fallback so Track 2 (text-content expression) stays crisp even when
// a provider omits explicit tags.
type botStreamExpressionTracker struct {
	mu                 sync.Mutex
	filter             *MoodTagStreamFilter
	paraBuf            strings.Builder
	paraHasExplicitTag bool
	lastExpr           BotExpression
	hasLastExpr        bool
	lastFallbackAt     time.Time
	pendingTagExpr     *BotExpression
}

func newBotStreamExpressionTracker() *botStreamExpressionTracker {
	tr := &botStreamExpressionTracker{}
	tr.filter = NewMoodTagStreamFilter(func(expr BotExpression) {
		cp := expr
		tr.pendingTagExpr = &cp
	})
	return tr
}

// ProcessChunk strips hidden tags from rawDelta and returns the clean user-visible text alongside
// an optional new BotExpression when an explicit tag or fresh paragraph-level tone match fires.
func (t *botStreamExpressionTracker) ProcessChunk(rawDelta string) (string, *BotExpression) {
	t.mu.Lock()
	defer t.mu.Unlock()

	t.pendingTagExpr = nil
	clean := t.filter.Process(rawDelta)

	var outExpr *BotExpression
	if t.pendingTagExpr != nil {
		cp := *t.pendingTagExpr
		t.paraHasExplicitTag = true
		if !t.hasLastExpr || cp != t.lastExpr {
			t.lastExpr = cp
			t.hasLastExpr = true
			outExpr = &cp
		}
	}

	if clean != "" {
		t.paraBuf.WriteString(clean)
		bufStr := t.paraBuf.String()
		if idx := strings.LastIndex(bufStr, "\n\n"); idx >= 0 {
			tail := bufStr[idx+2:]
			t.paraBuf.Reset()
			t.paraBuf.WriteString(tail)
			t.paraHasExplicitTag = false
			bufStr = tail
		}
		if outExpr == nil && !t.paraHasExplicitTag {
			now := time.Now()
			if utf8.RuneCountInString(strings.TrimSpace(bufStr)) >= 6 &&
				(t.lastFallbackAt.IsZero() || now.Sub(t.lastFallbackAt) >= 850*time.Millisecond) {
				if inferred, ok := InferBotTextExpression(bufStr); ok {
					t.lastFallbackAt = now
					if !t.hasLastExpr || inferred != t.lastExpr {
						t.lastExpr = inferred
						t.hasLastExpr = true
						cp := inferred
						outExpr = &cp
					}
				}
			}
		}
	}
	return clean, outExpr
}

// ResetParagraphForToolResume clears the current paragraph buffer when a turn leaves a tool step
// and starts a new block of conversational text so fresh content tone is detected immediately.
func (t *botStreamExpressionTracker) ResetParagraphForToolResume() {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.paraBuf.Reset()
	t.paraHasExplicitTag = false
	t.lastFallbackAt = time.Time{}
}

// LastExpression returns the latest resolved content expression, if any.
func (t *botStreamExpressionTracker) LastExpression() (BotExpression, bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.lastExpr, t.hasLastExpr
}

// Flush drains any trailing non-tag buffer from the stream filter.
func (t *botStreamExpressionTracker) Flush() string {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.filter.Flush()
}

