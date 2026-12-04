package com.nexusai.app

import com.nexusai.app.model.AppLanguage
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.ChatFontScale
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ProcessStepArg
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.WorkspaceIsolationMode
import com.nexusai.app.model.WorktreeLocationMode
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.BotPersistence
import com.nexusai.app.state.ChatPersistence
import com.nexusai.app.ui.chat.TimelineSegment
import com.nexusai.app.ui.chat.buildMessageTimelineSegments
import com.nexusai.app.ui.chat.computeTraceHeaderPresentation
import com.nexusai.app.ui.chat.resolveBottomStreamingHint
import com.nexusai.app.ui.chat.resolveEffectiveStepStatus
import com.nexusai.app.ui.chat.resolveEffectiveToolKind
import com.nexusai.app.ui.chat.resolveStepActionTitle
import com.nexusai.app.ui.chat.resolveStreamingAssistantId
import com.nexusai.app.ui.chat.summarizeToolGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ToolTimelineRedesignTest {

    @Test
    fun resolveStreamingAssistantIdNotHijackedByHistoricalBlankMessage() {
        // Reproduces the exact screenshot bug:
        // An older assistant message has empty text, while the active turn already streamed a sentence ending in ":".
        val oldBlank = ChatMessage(id = "asst_old_blank", isUser = false, text = "", timestamp = "11:20")
        val activeTurn = ChatMessage(
            id = "asst_live",
            isUser = false,
            text = "开始。先确认 G4 会跳过 Flow 已经出好的镜头，免得两边重复出：",
            timestamp = "11:31",
        )
        val baseSession = ChatSession(
            id = "sess_bug",
            title = "Flow 测试",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude Opus 5.5",
            updatedAt = "进行中",
            isRunning = true,
            activeMessageId = "asst_live",
            messages = mutableListOf(
                ChatMessage(id = "u_1", isUser = true, text = "之前的问题", timestamp = "11:20"),
                oldBlank,
                ChatMessage(id = "u_2", isUser = true, text = "可", timestamp = "11:31"),
                activeTurn,
            ),
        )

        // 1. Authoritative activeMessageId wins immediately
        assertEquals("asst_live", resolveStreamingAssistantId(baseSession))

        // 2. Even when activeMessageId is null (older daemon), fallback picks tail assistant message, NEVER oldBlank!
        assertEquals("asst_live", resolveStreamingAssistantId(baseSession.copy(activeMessageId = null)))

        // 3. When session is NOT running, returns null even if activeMessageId was stale
        assertNull(resolveStreamingAssistantId(baseSession.copy(isRunning = false)))
    }

    @Test
    fun buildMessageTimelineSegmentsInterleavesUnicodeTextAndLegacyFallback() {
        val part1 = "开始。先确认 G4 会跳过 Flow 🎬："
        val part2 = "\n接下来继续执行构建检查："
        val part3 = "\n全部完成！"
        val fullText = "  \n$part1$part2$part3"
        val off1 = part1.codePointCount(0, part1.length)
        val off2 = (part1 + part2).codePointCount(0, (part1 + part2).length)

        val steps = listOf(
            BotProcessStep(
                title = "读取配置",
                command = "",
                durationLabel = "0.2s",
                outputLog = "",
                uid = "s_legacy",
                status = "completed",
                toolKind = "read",
                afterTextOffset = null,
            ),
            BotProcessStep(
                title = "调用工具 · mcp__flow__list_shots",
                command = "",
                durationLabel = "1.2s",
                outputLog = "",
                uid = "s_mcp_1",
                status = "completed",
                toolKind = "mcp",
                toolName = "mcp__flow__list_shots",
                target = "list shots",
                durationMs = 1200L,
                afterTextOffset = off1,
            ),
            BotProcessStep(
                title = "调用工具 · mcp__flow__get_status",
                command = "",
                durationLabel = "0.8s",
                outputLog = "",
                uid = "s_mcp_2",
                status = "completed",
                toolKind = "mcp",
                toolName = "mcp__flow__get_status",
                target = "get status",
                durationMs = 800L,
                afterTextOffset = off1,
            ),
            BotProcessStep(
                title = "终端命令",
                command = "go test ./...",
                durationLabel = "运行中",
                outputLog = "",
                uid = "s_sh_1",
                status = "running",
                toolKind = "shell",
                afterTextOffset = off2,
            ),
        )

        val plan = buildMessageTimelineSegments(
            msgId = "m_1",
            displayedText = fullText,
            steps = steps,
            isStreaming = true,
        )

        assertTrue(plan.hasInlineTools)
        assertEquals(1, plan.legacyTopSteps.size)
        assertEquals("s_legacy", plan.legacyTopSteps[0].uid)
        assertEquals(5, plan.segments.size)

        val seg0 = plan.segments[0] as TimelineSegment.TextChunk
        val seg1 = plan.segments[1] as TimelineSegment.ToolGroup
        val seg2 = plan.segments[2] as TimelineSegment.TextChunk
        val seg3 = plan.segments[3] as TimelineSegment.ToolGroup
        val seg4 = plan.segments[4] as TimelineSegment.TextChunk

        assertEquals(part1, seg0.text)
        assertEquals(2, seg1.steps.size)
        assertEquals(listOf("s_mcp_1", "s_mcp_2"), seg1.steps.map { it.uid })
        assertEquals(part2.trim(), seg2.text)
        assertEquals(1, seg3.steps.size)
        assertEquals("s_sh_1", seg3.steps[0].uid)
        assertEquals(part3.trim(), seg4.text)
    }

    @Test
    fun summarizeToolGroupAndBottomHintMatchLiveAndSettledPhases() {
        val runningMcp = BotProcessStep(
            title = "调用工具 · mcp__flow__list_shots",
            command = "",
            durationLabel = "运行中",
            outputLog = "",
            uid = "u1",
            status = "running",
            toolKind = "mcp",
            toolName = "mcp__flow__list_shots",
            target = "list shots",
            afterTextOffset = 10,
        )
        val completedRead = BotProcessStep(
            title = "调用工具 · Read",
            command = "",
            durationLabel = "0.4s",
            outputLog = "",
            uid = "u2",
            status = "completed",
            toolKind = "read",
            toolName = "Read",
            target = "~/repo/App.kt",
            durationMs = 450L,
            afterTextOffset = 10,
        )

        assertEquals("mcp", resolveEffectiveToolKind(runningMcp))
        assertEquals("running", resolveEffectiveStepStatus(runningMcp, parentIsStreaming = true))
        // Once parent stops streaming, orphan running status settles visually to completed
        assertEquals("completed", resolveEffectiveStepStatus(runningMcp, parentIsStreaming = false))
        assertTrue(resolveStepActionTitle(runningMcp).contains("Flow"))

        // While an inline tool is running, bottom hint is hidden (inline card is the live indicator)
        assertNull(
            resolveBottomStreamingHint(
                isStreaming = true,
                displayedText = "开始检查：",
                thinkingRaw = "",
                steps = listOf(completedRead, runningMcp),
                hasInlineTools = true,
            ),
        )

        // Once tools complete and turn is still streaming, phase-aware bottom hint appears
        val postToolHint = resolveBottomStreamingHint(
            isStreaming = true,
            displayedText = "开始检查：",
            thinkingRaw = "",
            steps = listOf(completedRead, runningMcp.copy(status = "completed")),
            hasInlineTools = true,
        )
        assertNotNull(postToolHint)
        assertTrue(postToolHint!!.isNotBlank())

        // Settled group summary aggregates semantically
        val settledSummary = summarizeToolGroup(
            steps = listOf(completedRead, runningMcp.copy(status = "completed")),
            parentIsStreaming = false,
        )
        assertTrue("Expected semantic summary mentioning Flow, got: $settledSummary", settledSummary.contains("Flow"))
    }

    @Test
    fun leadingPreTextToolsMergeIntoSingleUnifiedTopTraceBarWithoutDoubleStacking() {
        val answer = "根据目前的全球区服订阅追踪数据，土耳其区最便宜。"
        val webSteps = (1..6).map { idx ->
            BotProcessStep(
                title = "联网检索",
                command = "web_search query$idx",
                durationLabel = "4.4s",
                outputLog = "",
                uid = "web_$idx",
                status = "completed",
                toolKind = "web",
                toolName = "web_search",
                target = "Google AI Ultra price $idx",
                durationMs = if (idx == 6) 4600L else 4400L,
                afterTextOffset = 0,
            )
        }

        val plan = buildMessageTimelineSegments(
            msgId = "m_unified",
            displayedText = answer,
            steps = webSteps,
            isStreaming = false,
        )
        // All 6 offset-0 web searches absorb into top trace so no second tool card stacks under Thinking
        assertEquals(false, plan.hasInlineTools)
        assertEquals(6, plan.legacyTopSteps.size)
        assertEquals(1, plan.segments.size)
        assertTrue(plan.segments[0] is TimelineSegment.TextChunk)
        assertEquals(answer, (plan.segments[0] as TimelineSegment.TextChunk).text)

        val header = computeTraceHeaderPresentation(
            isStreaming = false,
            msgText = answer,
            thinkingRaw = "先对比各国 Apple App Store 定价与汇率。",
            steps = plan.legacyTopSteps,
        )
        assertEquals("已思考 · 联网 6 次", header.title)
        assertEquals("26.6s", header.rightMeta)
        assertEquals(false, header.isFatalError)

        // Hybrid turn: leading offset-0 web search merges into top trace, while mid-text bash stays inline
        val intro = "我已查完定价，现在运行脚本核对汇率："
        val outro = "\n核对完毕。"
        val midBash = BotProcessStep(
            title = "终端命令",
            command = "python3 fx.py",
            durationLabel = "0.5s",
            outputLog = "ok",
            uid = "sh_mid",
            status = "completed",
            toolKind = "shell",
            durationMs = 500L,
            afterTextOffset = intro.codePointCount(0, intro.length),
        )
        val hybridPlan = buildMessageTimelineSegments(
            msgId = "m_hybrid",
            displayedText = intro + outro,
            steps = listOf(webSteps.first(), midBash),
            isStreaming = false,
        )
        assertTrue(hybridPlan.hasInlineTools)
        assertEquals(listOf("web_1"), hybridPlan.legacyTopSteps.map { it.uid })
        assertEquals(3, hybridPlan.segments.size)
        assertTrue(hybridPlan.segments[0] is TimelineSegment.TextChunk)
        assertTrue(hybridPlan.segments[1] is TimelineSegment.ToolGroup)
        assertEquals(listOf("sh_mid"), (hybridPlan.segments[1] as TimelineSegment.ToolGroup).steps.map { it.uid })
        assertTrue(hybridPlan.segments[2] is TimelineSegment.TextChunk)

        // Live streaming with leading running step hides duplicate bottom hint
        val runningLeading = webSteps.first().copy(status = "running", durationLabel = "运行中", durationMs = 0L)
        assertNull(
            resolveBottomStreamingHint(
                isStreaming = true,
                displayedText = "",
                thinkingRaw = "思考中",
                steps = listOf(runningLeading),
                hasInlineTools = false,
            ),
        )
    }

    @Test
    fun wireCodecAndPersistenceRoundTripToolTimelineFields() {
        val richStep = BotProcessStep(
            title = "调用 Flow",
            command = "mcp__flow__list_shots",
            durationLabel = "1.4s",
            outputLog = """{"ok":true}""",
            isWarning = false,
            uid = "toolu_wire_1",
            status = "completed",
            toolKind = "mcp",
            toolName = "mcp__flow__list_shots",
            target = "list shots",
            argsSummary = listOf(
                ProcessStepArg("project", "video_v2"),
                ProcessStepArg("limit", "6"),
            ),
            startedAtMs = 1733184000000L,
            durationMs = 1420L,
            afterTextOffset = 24,
        )

        val session = ChatSession(
            id = "sess_wire_rt",
            title = "Wire RoundTrip",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude Opus 5.5",
            updatedAt = "刚刚",
            isRunning = true,
            activeMessageId = "asst_rt_1",
            messages = mutableListOf(
                ChatMessage(
                    id = "asst_rt_1",
                    isUser = false,
                    text = "开始执行工具调用，请稍候查看实时进度：",
                    timestamp = "11:31",
                    processSteps = listOf(richStep),
                ),
            ),
        )

        // 1. WireCodec round-trip
        val encodedJson = MiloWireCodec.encodeSession(session)
        val decodedSess = MiloWireCodec.decodeSession(encodedJson)
        assertEquals("asst_rt_1", decodedSess.activeMessageId)
        assertEquals(1, decodedSess.messages[0].processSteps.size)
        val decodedStep = decodedSess.messages[0].processSteps[0]
        assertEquals("completed", decodedStep.status)
        assertEquals("mcp", decodedStep.toolKind)
        assertEquals("mcp__flow__list_shots", decodedStep.toolName)
        assertEquals("list shots", decodedStep.target)
        assertEquals(2, decodedStep.argsSummary.size)
        assertEquals(ProcessStepArg("project", "video_v2"), decodedStep.argsSummary[0])
        assertEquals(1733184000000L, decodedStep.startedAtMs)
        assertEquals(1420L, decodedStep.durationMs)
        assertEquals(24, decodedStep.afterTextOffset)

        // 2. ChatPersistence v12 round-trip
        val chatSnap = ChatPersistence.Snapshot(
            projects = emptyList(),
            sessions = listOf(session),
            scheduledTasks = emptyList(),
            activeSessionId = session.id,
            lastStandaloneSessionId = session.id,
            themeMode = ThemeMode.DARK,
            chatFontScale = ChatFontScale.STANDARD,
            codeWordWrap = true,
            defaultWorkspaceIsolation = WorkspaceIsolationMode.LOCAL,
            defaultProjectsRootPath = "~/Projects",
            worktreeLocationMode = WorktreeLocationMode.SIBLING_DIR,
            defaultBranchPrefix = "milo/",
            autoInitGitOnCreate = true,
            autoPullBeforeWorktree = false,
            hapticsEnabled = true,
            notifyOnApprovalRequired = true,
            notifyOnTaskComplete = true,
            keepBackgroundStreamAlive = true,
            defaultProviderName = "Claude",
            defaultModelName = "Claude Opus 5.5",
            defaultReasoningEffort = ReasoningEffort.MEDIUM,
            defaultModelPermission = ModelPermission.APPROVAL,
            defaultFastMode = false,
            appLanguage = AppLanguage.ZH_CN,
        )
        val chatOut = ByteArrayOutputStream()
        ChatPersistence.saveToStream(chatOut, chatSnap)
        val loadedChat = ChatPersistence.loadFromStream(ByteArrayInputStream(chatOut.toByteArray()))
        assertNotNull(loadedChat)
        val loadedStep = loadedChat!!.sessions[0].messages[0].processSteps[0]
        assertEquals(richStep.status, loadedStep.status)
        assertEquals(richStep.toolKind, loadedStep.toolKind)
        assertEquals(richStep.toolName, loadedStep.toolName)
        assertEquals(richStep.target, loadedStep.target)
        assertEquals(richStep.argsSummary, loadedStep.argsSummary)
        assertEquals(richStep.startedAtMs, loadedStep.startedAtMs)
        assertEquals(richStep.durationMs, loadedStep.durationMs)
        assertEquals(richStep.afterTextOffset, loadedStep.afterTextOffset)

        // 3. BotPersistence v10 round-trip
        val bot = BotContact(
            id = "bot_1",
            name = "测试助手",
            roleTag = "测试",
            category = "研发",
            model = "Claude Opus 5.5",
            avatarColor = 0xFF4F46E5.toInt(),
            avatarGlyph = "B",
            isStarred = false,
            statusText = "在线",
        )
        val conv = BotConversation(
            botId = "bot_1",
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bb_1",
                    isFromUser = false,
                    text = "完成",
                    timestamp = "刚刚",
                    processSteps = listOf(richStep),
                ),
            ),
            id = "bconv_1",
            title = "测试助手",
        )
        val botOut = ByteArrayOutputStream()
        BotPersistence.saveToStream(botOut, listOf(bot), listOf(conv))
        val loadedBot = BotPersistence.loadFromStream(ByteArrayInputStream(botOut.toByteArray()))
        assertNotNull(loadedBot)
        val loadedBotStep = loadedBot!!.second[0].messages[0].processSteps[0]
        assertEquals(richStep.toolKind, loadedBotStep.toolKind)
        assertEquals(richStep.argsSummary, loadedBotStep.argsSummary)
        assertEquals(richStep.durationMs, loadedBotStep.durationMs)
        assertEquals(richStep.afterTextOffset, loadedBotStep.afterTextOffset)
    }

    @Test
    fun syntheticThoughtUsageStepsAreFilteredFromTimelineAndLegacyTrace() {
        val reply = "确实，谷歌最狠的就是全套生态绑一起。"
        val syntheticEnd = BotProcessStep(
            title = "模型内部深度思考",
            command = "已消耗 90 thought tokens",
            durationLabel = "已完成",
            outputLog = "",
            uid = "agy_thought_usage",
            status = "completed",
            afterTextOffset = reply.codePointCount(0, reply.length),
        )
        val syntheticLegacyNoUid = BotProcessStep(
            title = "模型内部深度思考",
            command = "已消耗 110 thought tokens",
            durationLabel = "已完成",
            outputLog = "",
            uid = "",
            afterTextOffset = null,
        )
        val planOnlySynthetic = buildMessageTimelineSegments(
            msgId = "m_agy_clean",
            displayedText = reply,
            steps = listOf(syntheticEnd, syntheticLegacyNoUid),
            isStreaming = false,
        )
        assertEquals(false, planOnlySynthetic.hasInlineTools)
        assertTrue(planOnlySynthetic.legacyTopSteps.isEmpty())
        assertEquals(1, planOnlySynthetic.segments.size)
        assertEquals(reply, (planOnlySynthetic.segments[0] as TimelineSegment.TextChunk).text)

        // Real tool steps alongside a historical synthetic thought-usage step remain intact
        val realSearch = BotProcessStep(
            title = "联网检索",
            command = "web_search gemini",
            durationLabel = "1.2s",
            outputLog = "",
            uid = "web_real_1",
            status = "completed",
            toolKind = "web",
            toolName = "web_search",
            afterTextOffset = 0,
        )
        val mixedPlan = buildMessageTimelineSegments(
            msgId = "m_agy_mixed",
            displayedText = reply,
            steps = listOf(realSearch, syntheticEnd),
            isStreaming = false,
        )
        assertEquals(false, mixedPlan.hasInlineTools)
        assertEquals(listOf("web_real_1"), mixedPlan.legacyTopSteps.map { it.uid })
        assertEquals(1, mixedPlan.segments.size)
    }

    @Test
    fun traceCardsRenderFullWidthImmediatelyWithoutShortToLongPillJump() {
        fun readSrc(rel: String): String {
            val direct = java.io.File("src/main/java/com/nexusai/app/$rel")
            val fromRoot = java.io.File("app/src/main/java/com/nexusai/app/$rel")
            val file = listOf(direct, fromRoot).firstOrNull { it.isFile }
                ?: error("Android source not found: $rel")
            return file.readText()
        }

        val reasoningSrc = readSrc("ui/chat/ReasoningTraceCardView.kt")
        val timelineSrc = readSrc("ui/chat/ToolTimelineComponents.kt")

        // Never regress back to shrink-wrapped AdaptivePillHeaderRow or WRAP_CONTENT header rows
        assertTrue(!reasoningSrc.contains("AdaptivePillHeaderRow"))
        assertTrue(!timelineSrc.contains("AdaptivePillHeaderRow"))
        assertTrue(reasoningSrc.contains("addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))"))
        assertTrue(timelineSrc.contains("addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))"))
        // Title slot takes weighted remaining width so duration & chevron stay right-pinned at constant full width
        assertTrue(reasoningSrc.contains("LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)"))
        assertTrue(timelineSrc.contains("LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)"))
    }
}
