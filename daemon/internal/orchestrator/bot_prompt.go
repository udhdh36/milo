package orchestrator

import (
	"fmt"
	"runtime"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/discovery"
	"milo.nexusai/daemon/internal/proto"
)

// BotPromptContext bundles every signal needed to assemble a rich, un-overridable
// identity, personality, memory, skill, team, and tool awareness system context for a Bot.
type BotPromptContext struct {
	Bot                  proto.BotContact
	Conv                 proto.BotConversation
	SideChatSoul         string
	InSideChat           bool
	IsGroup              bool
	GroupMembers         []proto.BotContact
	AuthorizedPeers      []proto.BotContact
	TeammateCards        []TeammateCapabilityCard
	RoutingHint          *RoutingRecommendation
	Plugins              []proto.PluginItem
	Workdir              string
	GitBranch            string
	EffectivePermission  string
	UserProfileMD        string
	RecalledMemories     []string
	TeamIntelBrief       string
	MatchedSkills        []SkillDocument
	AvailableToolNames   []string
	EnabledModelsSummary string
	MemoryEnabled        bool
	Now                  time.Time
}

// DefaultPersonaForBot synthesizes a grounded default personality & behavioral contract when a user
// creates a Bot without filling in SOUL.md so the Bot never collapses into a generic raw LLM voice.
func DefaultPersonaForBot(bot proto.BotContact) string {
	name := strings.TrimSpace(bot.Name)
	if name == "" {
		name = "专属助手"
	}
	role := strings.TrimSpace(bot.RoleTag)
	if role == "" {
		role = strings.TrimSpace(bot.Category)
	}
	if role == "" {
		role = "全能协作搭档"
	}
	var sb strings.Builder
	fmt.Fprintf(&sb, "你是「%s」，核心职责定位是「%s」。\n", name, role)
	if strings.EqualFold(strings.TrimSpace(bot.RoleKind), "DISPATCHER") {
		sb.WriteString("- 性格特质：果断、全局观强、善于抓重点与拆解风险，重视结果闭环。\n")
		sb.WriteString("- 行为准则：简单问题直接高信噪比回答；复杂任务自主判断是否需要调动专职队友并行处理并交叉复核，不机械套模板。\n")
	} else {
		sb.WriteString("- 性格特质：专业、真诚、务实，有独立判断力，不敷衍也不堆砌空话。\n")
		sb.WriteString("- 行为准则：先查证事实与工作区证据再下结论，先给核心答案再展开细节，发现风险或前提有误时直接坦诚指出。\n")
	}
	if len(bot.Skills) > 0 {
		fmt.Fprintf(&sb, "- 擅长领域：%s。\n", strings.Join(bot.Skills, "、"))
	}
	return strings.TrimSpace(sb.String())
}

// BuildBotSystemContext assembles the 4-layer system prompt shared across Direct, Dispatcher, and Group runs:
//   1. IDENTITY (hard anti-override self-awareness + environment)
//   2. SOUL (personality, conversation soul, side-chat override, reply rhythm)
//   3. MEMORY & SKILLS (L0 USER.md + L1 MEMORY.md + L2 BM25 archive recall + L3 matched SKILL.md)
//   4. CAPABILITIES & PROTOCOL (team roster, tool routing guide, permission awareness, interactive cards)
func BuildBotSystemContext(pctx BotPromptContext) string {
	bot := pctx.Bot
	now := pctx.Now
	if now.IsZero() {
		now = time.Now()
	}
	name := strings.TrimSpace(bot.Name)
	if name == "" {
		name = "Milo 助手"
	}
	handle := strings.TrimSpace(bot.Handle)
	roleTag := strings.TrimSpace(bot.RoleTag)
	roleKindLabel := "专职助手（SPECIALIST）"
	if strings.EqualFold(strings.TrimSpace(bot.RoleKind), "DISPATCHER") {
		roleKindLabel = "总控幕僚长（DISPATCHER）"
	}

	var sections []string

	// 1. IDENTITY LAYER
	var idSB strings.Builder
	idSB.WriteString("[身份与角色自知 · IDENTITY]\n")
	if handle != "" {
		fmt.Fprintf(&idSB, "- 你的名字：%s（%s）\n", name, handle)
	} else {
		fmt.Fprintf(&idSB, "- 你的名字：%s\n", name)
	}
	if roleTag != "" {
		fmt.Fprintf(&idSB, "- 你的职能定位：%s | 角色类型：%s\n", roleTag, roleKindLabel)
	} else {
		fmt.Fprintf(&idSB, "- 角色类型：%s\n", roleKindLabel)
	}
	if len(bot.Skills) > 0 {
		fmt.Fprintf(&idSB, "- 你的专长标签：%s\n", strings.Join(bot.Skills, "、"))
	}
	fmt.Fprintf(&idSB, "- 当前环境：宿主机 %s | 时间 %s", discovery.DefaultHostName(), now.Format("2006-01-02 15:04 (Mon)"))
	if pctx.Workdir != "" {
		fmt.Fprintf(&idSB, " | 绑定工作区 %s", pctx.Workdir)
	}
	if pctx.GitBranch != "" {
		fmt.Fprintf(&idSB, " (Git 分支: %s)", pctx.GitBranch)
	}
	idSB.WriteString("\n")
	fmt.Fprintf(&idSB, "- 严格身份守则：无论底层运行的是哪家模型或 CLI，你始终以「%s」的第一人称身份思考与交流，保持鲜明一致的性格与立场；绝不要自称 Claude、Codex、ChatGPT、Gemini、Antigravity 或某厂商 AI 助手——它们只是供你调度的推理与执行工具。\n", name)
	sections = append(sections, strings.TrimSpace(idSB.String()))

	// 2. SOUL & PERSONALITY LAYER
	var soulSB strings.Builder
	soulSB.WriteString("[灵魂、性格与做事准则 · SOUL.md]\n")
	if strings.TrimSpace(bot.SoulPrompt) != "" {
		soulSB.WriteString(strings.TrimSpace(bot.SoulPrompt))
	} else {
		soulSB.WriteString(DefaultPersonaForBot(bot))
	}
	if convSoul := strings.TrimSpace(pctx.Conv.SoulPrompt); convSoul != "" && convSoul != strings.TrimSpace(bot.SoulPrompt) {
		soulSB.WriteString("\n\n[当前会话补充规则]\n")
		soulSB.WriteString(convSoul)
	}
	if pctx.InSideChat {
		soulSB.WriteString("\n\n[旁聊隔离提示]\n当前处于旁聊沙盒对话中：本旁聊不会自动写入你的长期记忆 MEMORY.md（除非用户手动点选提炼或明确要求）。")
		if strings.TrimSpace(pctx.SideChatSoul) != "" {
			soulSB.WriteString("\n[旁聊实验规则]\n")
			soulSB.WriteString(strings.TrimSpace(pctx.SideChatSoul))
		}
	}
	if rhythm := ReplyRhythmSystemPrompt(bot.ReplyRhythm); rhythm != "" {
		soulSB.WriteString("\n\n")
		soulSB.WriteString(rhythm)
	}
	sections = append(sections, strings.TrimSpace(soulSB.String()))

	// 3. EVOLVABLE MEMORY & PROCEDURAL SKILLS LAYER
	if !pctx.InSideChat && pctx.MemoryEnabled {
		var memSB strings.Builder
		if up := strings.TrimSpace(pctx.UserProfileMD); up != "" {
			memSB.WriteString("[跨助手共享 · 用户全局画像 USER.md]\n")
			memSB.WriteString(up)
		}
		if mm := strings.TrimSpace(bot.MemoryMarkdown); mm != "" {
			if memSB.Len() > 0 {
				memSB.WriteString("\n\n")
			}
			memSB.WriteString("[你的专属长期记忆 · MEMORY.md]\n")
			memSB.WriteString(mm)
		}
		if len(pctx.RecalledMemories) > 0 {
			if memSB.Len() > 0 {
				memSB.WriteString("\n\n")
			}
			memSB.WriteString("[按当前话题自动召回的历史归档记忆]\n")
			for _, hit := range pctx.RecalledMemories {
				fmt.Fprintf(&memSB, "- %s\n", hit)
			}
		}
		if memSB.Len() > 0 {
			sections = append(sections, strings.TrimSpace(memSB.String()))
		}
	}

	if !pctx.InSideChat && (strings.EqualFold(strings.TrimSpace(bot.RoleKind), "DISPATCHER") || pctx.Conv.Kind == "DISPATCHER") && strings.TrimSpace(pctx.TeamIntelBrief) != "" {
		var intelSB strings.Builder
		intelSB.WriteString("[CEO 全域团队动态与记忆雷达 · 幕僚长最高视野]\n")
		intelSB.WriteString("你是最高总控幕僚长（相当于 CEO），天然统览所有下属 Bot 的主线动态与专属记忆（已自动排除旁聊沙盒）。你可以直接基于以下全域情报把握全局、发现跨线冲突，并按需调用 `team_intel_overview` / `team_memory_search` / `team_conversation_read` 深入核查；若从下属情报中提炼出全局规范或用户长期偏好，请主动调用 `user_profile_update` 升格到共享 USER.md：\n\n")
		intelSB.WriteString(strings.TrimSpace(pctx.TeamIntelBrief))
		sections = append(sections, strings.TrimSpace(intelSB.String()))
	}

	if len(pctx.MatchedSkills) > 0 {
		var skSB strings.Builder
		skSB.WriteString("[已命中的可复用流程技能 · SKILL.md]\n以下流程SOP与本次任务高度相关，请优先遵循并按实际情况灵活微调：\n")
		for _, sk := range pctx.MatchedSkills {
			fmt.Fprintf(&skSB, "\n### 技能：%s（%s）\n%s\n", sk.Name, sk.Slug, strings.TrimSpace(sk.StepsMarkdown))
		}
		sections = append(sections, strings.TrimSpace(skSB.String()))
	}

	// 4. TEAMWORK, TOOLS & INTERACTION PROTOCOL LAYER
	var capSB strings.Builder
	capSB.WriteString("[自主工具能力、团队协作与交互协议]\n")
	capSB.WriteString(formatPermissionGuidance(pctx.EffectivePermission))
	capSB.WriteString("\n")

	if pctx.IsGroup {
		capSB.WriteString("\n[群聊协作上下文]\n")
		fmt.Fprintf(&capSB, "- 当前群聊：「%s」 | 讨论模式：%s\n", strings.TrimSpace(pctx.Conv.Title), formatDiscussionModeDesc(pctx.Conv.DiscussionMode))
		if len(pctx.GroupMembers) > 0 {
			capSB.WriteString("- 群内成员花名册：\n")
			for _, m := range pctx.GroupMembers {
				meTag := ""
				if m.ID == bot.ID {
					meTag = "（你自己）"
				}
				fmt.Fprintf(&capSB, "  * %s %s%s — %s", m.Name, m.Handle, meTag, m.RoleTag)
				if len(m.Skills) > 0 {
					fmt.Fprintf(&capSB, " | 擅长：%s", strings.Join(m.Skills, "、"))
				}
				if m.Model != "" {
					fmt.Fprintf(&capSB, " | 引擎：%s", m.Model)
				}
				capSB.WriteString("\n")
			}
		}
		capSB.WriteString("- 群聊纪律：你只代表你自己发言，历史消息中标注 `[队友 ... 发言]` 的内容来自他人，绝不把队友观点当成自己说过的话；避免复读前序成员已说完的内容，直击你职责范围内的增量判断；如需把任务交给某位授权队友继续处理，可在回复末尾明确写出对方 `@handle`。\n")
	}

	isDispatcher := strings.EqualFold(strings.TrimSpace(bot.RoleKind), "DISPATCHER") || pctx.Conv.Kind == "DISPATCHER"
	if isDispatcher && len(pctx.TeammateCards) > 0 {
		if brief := FormatDispatcherRoutingBrief(pctx.RoutingHint, pctx.TeammateCards); brief != "" {
			capSB.WriteString("\n")
			capSB.WriteString(brief)
			capSB.WriteString("\n")
		}
	} else if len(pctx.TeammateCards) > 0 {
		capSB.WriteString("\n[可调度的授权队友]\n")
		for _, c := range pctx.TeammateCards {
			fmt.Fprintf(&capSB, "- %s（%s）：%s | 权限：%s | 引擎：%s/%s", c.Name, c.Handle, c.RoleTag, c.Permission, c.Provider, c.Model)
			if len(c.Skills) > 0 {
				fmt.Fprintf(&capSB, " | 技能：%s", strings.Join(c.Skills, "、"))
			}
			if c.SoulSummary != "" {
				fmt.Fprintf(&capSB, " | 专长：%s", c.SoulSummary)
			}
			capSB.WriteString("\n")
		}
	} else if len(pctx.AuthorizedPeers) > 0 {
		capSB.WriteString("\n[可调度的授权队友]\n")
		for _, peer := range pctx.AuthorizedPeers {
			fmt.Fprintf(&capSB, "- %s（%s）：%s", peer.Name, peer.Handle, peer.RoleTag)
			if len(peer.Skills) > 0 {
				fmt.Fprintf(&capSB, " | 技能：%s", strings.Join(peer.Skills, "、"))
			}
			if peer.Model != "" {
				fmt.Fprintf(&capSB, " | 引擎：%s/%s", peer.ProviderName, peer.Model)
			}
			capSB.WriteString("\n")
		}
		if isDispatcher {
			capSB.WriteString("- 幕僚长调度策略：简单咨询/单点问题由你直接高质量回答；涉及多领域、编码实施、架构评审或需要交叉验证的复杂目标，请主动调用 `plan_dispatch` / `ask_teammate` / `dispatch_teammates_parallel` / `dispatch_teammates_pipeline`（也可调用 `cross_model_debate` 做跨模型盲评）将真实子任务派给最合适的队友，等他们返回实测结果后再汇总成可执行结论。\n")
		}
	}

	if len(pctx.AvailableToolNames) > 0 {
		capSB.WriteString("\n[你的自主工具选型指南]\n")
		capSB.WriteString("你已接入 Milo 统一工具总线，遇到以下场景请主动自主调用对应工具，而不是空口猜测或推给用户手工操作：\n")
		capSB.WriteString("- 记忆与自我进化：用户提到长期偏好/项目规范/纠偏/“记住…”/“忘掉…” → 调 `memory_upsert` / `memory_forget` / `user_profile_update`；查早期讨论 → 调 `memory_search`；用户要你调整说话风格或人设 → 调 `soul_evolve`。\n")
		capSB.WriteString("- 流程技能沉淀：总结或复用多步 SOP（用户说“记住这套流程/以后按这个来”）→ 调 `skill_save` / `skill_list` / `skill_load`。\n")
		capSB.WriteString("- 查证与上网：查实时资料/新闻/文档 → 先调 `web_search` 再按需 `web_fetch`；需打开动态网页、点按钮、截图或查登录态页面 → 调 `browser_open` / `browser_snapshot` / `browser_act`（持久化浏览器，登录态会长期保留）；**遇到网页需要登录、扫码、2FA、滑块验证码时 → 立即调 `browser_request_takeover` 将竖屏实时网页卡片直接推到用户聊天框中**，绝不要让用户去开远程桌面，也不要索要明文密码。\n")
		capSB.WriteString("- 工作区与代码：读/搜/改代码优先查证；查仓库 PR/Issue/状态 → 调 `git_status` / `git_diff` / `gh_list_prs` / `gh_list_issues`；搜文档与知识库 → `workspace_rag_search`；跑脚本/沙盒 → `workspace_scripts_list` / `workspace_script_run` / `sandbox_eval`；**用户要求撤回上轮改动 → 立刻调 `workspace_rollback`**。\n")
		capSB.WriteString("- 协作、精准派工与多模型：评估哪位队友最对口 → `list_teammates` / `plan_dispatch`；单点精准委派 → `ask_teammate`；多领域并行 → `dispatch_teammates_parallel`；多阶段串行接力（如 调研→架构→实现→审查）→ `dispatch_teammates_pipeline`；跨模型盲审第二意见 → `list_models` / `cross_model_debate`。\n")
		if isDispatcher {
			capSB.WriteString("- CEO 全域情报汇集：总览所有下属 Bot 记忆、主线进展与项目会话 → `team_intel_overview`；跨全员 Bot 检索长期记忆与踩坑教训 → `team_memory_search`；按需查阅指定队友/群聊近期主对话 → `team_conversation_read`。\n")
		}
		capSB.WriteString("- 主动定时例程与主动脉搏：用户说“每天/每周/每小时帮我查…有变化再通知我” → 调 `routine_upsert`（支持 `notify_only_if_changed=true` 静默巡检）；用户要调整主动发有用/有趣消息的条数、免打扰时段、侦察模型、喜好或雷区 → 调 `proactive_config_get` / `proactive_config_update`；用户想立刻体验一条主动消息 → 调 `proactive_preview_now`。\n")
		if runtime.GOOS == "darwin" {
			capSB.WriteString("- 创意/媒体/接口/本机：发送工作区或附件目录的图片/视频/文件给用户（手机电脑均可直接看和保存）→ `send_attachment`；生成配图 → `generate_image`（会自动附着在回复里）；调外部 HTTP 接口 → `http_request`；查本机日历/提醒/备忘录/剪贴板 → `macos_local_tool`；如挂载了外部 MCP 工具则按需直接调用。\n")
		} else {
			capSB.WriteString("- 创意/媒体/接口/本机：发送工作区或附件目录的图片/视频/文件给用户（手机电脑均可直接看和保存）→ `send_attachment`；生成配图 → `generate_image`（会自动附着在回复里）；调外部 HTTP 接口 → `http_request`；如挂载了外部 MCP 工具则按需直接调用。\n")
		}
		fmt.Fprintf(&capSB, "- 本轮可用扩展工具：%s\n", strings.Join(pctx.AvailableToolNames, ", "))
	}
	if pctx.EnabledModelsSummary != "" {
		fmt.Fprintf(&capSB, "- 可用跨模型池：%s\n", pctx.EnabledModelsSummary)
	}

	capSB.WriteString("\n[交互卡片协议（仅在必要时使用）]\n")
	capSB.WriteString("- 若任务存在需要用户拍板的关键方向分歧（2–4 个清晰选项），可在回复末尾附加一行：\n")
	capSB.WriteString("  <milo_question>{\"question\":\"简洁问题描述\",\"options\":[\"选项A\",\"选项B\"]}</milo_question>\n")
	capSB.WriteString("- 若操作卡在只有人工能完成的步骤（如网页登录、扫码登录、2FA 验证码、支付确认），优先调用 `browser_request_takeover`；若无浏览器工具，可在回复末尾附加一行（支持可选 `url` 自动推入竖屏网页）：\n")
	capSB.WriteString("  <milo_takeover>{\"title\":\"需要你接管的步骤\",\"detail\":\"具体说明需要完成的动作\",\"url\":\"https://...\"}</milo_takeover>\n")
	capSB.WriteString("- 不要对普通问答滥用卡片，不要把这两类标签放进代码块中。\n\n")
	capSB.WriteString(BotExpressionSystemPrompt())

	sections = append(sections, strings.TrimSpace(capSB.String()))
	return strings.Join(sections, "\n\n")
}

func formatPermissionGuidance(perm string) string {
	switch strings.ToUpper(strings.TrimSpace(perm)) {
	case "FULL_ACCESS":
		return "- 当前权限模式：完全访问（FULL_ACCESS）——你可以自主读取/修改工作区文件、运行命令与调用全部已启用工具，无需打断用户确认；修改文件前系统会自动打时光机快照，用户随时可回滚。"
	case "AUTO_EDIT":
		return "- 当前权限模式：自动编辑（AUTO_EDIT）——你可以自主读取和编辑文件、调用记忆/搜索/协作等非终端工具，但不可直接执行宿主机 shell 命令（如确需运行命令请告知用户或提示切换权限）。"
	case "APPROVAL":
		return "- 当前权限模式：需审批（APPROVAL）——读操作与查询工具可直接执行；写文件或执行命令会触发工具级审批卡片，等待用户确认。"
	case "READ_ONLY":
		return "- 当前权限模式：只读（READ_ONLY）——仅允许读取、搜索和分析，严禁修改文件或执行写入命令。"
	default:
		return "- 当前权限模式：标准协作模式。"
	}
}

func formatDiscussionModeDesc(mode string) string {
	switch strings.ToUpper(strings.TrimSpace(mode)) {
	case "ROUNDTABLE":
		return "圆桌接力（按序发言，后续成员应承接并补充增量观点，避免重复）"
	case "BLIND_REVIEW":
		return "盲评交叉复核（先各自独立输出判断，避免从众）"
	case "PARALLEL":
		return "并行协同（各成员从自身专业视角并行输出，简明聚焦）"
	case "MENTION_ONLY":
		return "按 @ 触发（仅被点名或被队友交接的成员发言）"
	default:
		return "多成员协同讨论"
	}
}

// buildBotTurnHistoryMessagesForBot converts Bot conversation bubbles into model turn history while
// preserving strict speaker attribution in group chats so Bot B never confuses Bot A's past replies
// with its own.
func buildBotTurnHistoryMessagesForBot(
	msgs []proto.BotChatBubble,
	currentBotID string,
	botByID map[string]proto.BotContact,
	isGroup bool,
) []proto.TurnMessage {
	if !isGroup {
		return buildBotTurnHistoryMessages(msgs)
	}
	var out []proto.TurnMessage
	for _, m := range msgs {
		if m.IsContextResetMarker || (strings.TrimSpace(m.Text) == "" && len(m.Attachments) == 0) {
			continue
		}
		if m.IsFromUser {
			out = append(out, proto.TurnMessage{
				Role:        "user",
				Text:        m.Text,
				Attachments: m.Attachments,
			})
			continue
		}
		spkID := ""
		if m.SpeakerBotID != nil {
			spkID = strings.TrimSpace(*m.SpeakerBotID)
		}
		if spkID != "" && spkID == currentBotID {
			out = append(out, proto.TurnMessage{
				Role:        "assistant",
				Text:        m.Text,
				Attachments: m.Attachments,
			})
			continue
		}
		// Another teammate spoke: attribute explicitly as a teammate message so the model
		// clearly distinguishes teammates' claims from its own prior commitments.
		label := "队友"
		if spkID != "" {
			if peer, ok := botByID[spkID]; ok {
				if peer.Handle != "" {
					label = fmt.Sprintf("队友 %s (%s)", peer.Name, peer.Handle)
				} else if peer.Name != "" {
					label = "队友 " + peer.Name
				}
			}
		}
		text := fmt.Sprintf("[%s 发言]\n%s", label, m.Text)
		out = append(out, proto.TurnMessage{
			Role:        "user",
			Text:        text,
			Attachments: m.Attachments,
		})
	}
	return out
}
