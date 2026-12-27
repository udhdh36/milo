package com.nexusai.app

import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ChatSubPage
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.SlashCommandId
import com.nexusai.app.model.SubAgentStatus
import com.nexusai.app.model.TaskRepeatCadence
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.ChatPersistence
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.chat.ChatScrollMath
import com.nexusai.app.ui.chat.MdBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ChatTabBugFixesTest {

    @Test
    fun standaloneSubagentPushesWorkspaceAndMarksNeedsReviewCompletedOnView() {
        val origSa2 = AppStore.sessions.first { it.id == "sa_seed_2" }
        try {
            AppStore.selectSession("sess_free_multi")
            assertFalse(AppStore.isPushedSubPageActive)
            assertEquals("sess_free_multi", AppStore.rootStandaloneSession().id)

            // Selecting standalone child subagent enters pushed workspace without overwriting rootStandaloneSession
            AppStore.selectSession("sa_seed_2")
            assertTrue(AppStore.isPushedSubPageActive)
            assertTrue(AppStore.willPopExitPushedStack())
            assertEquals("sess_free_multi", AppStore.rootStandaloneSession().id)

            // Viewing NEEDS_REVIEW subagent transitions it to COMPLETED so archiveFinishedSubagents can clean it up
            val viewed = AppStore.sessions.first { it.id == "sa_seed_2" }
            assertEquals(SubAgentStatus.COMPLETED, viewed.subagentStatus)

            // Navigating back pops cleanly to parent standalone session
            assertTrue(AppStore.navigateBackWithinChatTab())
            assertEquals("sess_free_multi", AppStore.activeSessionId)
            assertFalse(AppStore.isPushedSubPageActive)
        } finally {
            val idx = AppStore.sessions.indexOfFirst { it.id == "sa_seed_2" }
            if (idx >= 0) AppStore.sessions[idx] = origSa2
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun lockedSessionBlocksClearCompactEditDeleteAndRegenerate() {
        val sess = AppStore.createSession(title = "锁定保护测试", projectId = null)
        try {
            AppStore.selectSession(sess.id)
            for (i in 1..6) {
                AppStore.sendChatMessage("测试消息轮次 $i，补充足够的上下文长度以便验证压缩拦截逻辑是否生效。")
            }
            val msgCountBefore = AppStore.activeSession().messages.size
            assertTrue(msgCountBefore >= 12)

            assertTrue(AppStore.toggleSessionLocked(sess.id))

            // /clear and clearSessionMessages blocked when locked
            val clearOutcome = AppStore.executeSlashCommand("/clear", targetSessionId = sess.id, viewingProjectOverride = null)
            assertNotNull(clearOutcome)
            assertEquals(SlashCommandId.CLEAR, clearOutcome!!.commandId)
            assertEquals(msgCountBefore, AppStore.activeSession().messages.size)
            assertFalse(AppStore.clearSessionMessages(sess.id))

            // /compact and compactActiveSessionContext blocked when locked
            assertEquals(0, AppStore.compactActiveSessionContext(sess.id))
            val compactOutcome = AppStore.executeSlashCommand("/compact", targetSessionId = sess.id, viewingProjectOverride = null)
            assertNotNull(compactOutcome)
            assertEquals(msgCountBefore, AppStore.activeSession().messages.size)

            // Edit, regenerate, and delete message blocked when locked
            val firstUser = AppStore.activeSession().messages.first { it.isUser }
            val lastAi = AppStore.activeSession().messages.last { !it.isUser }
            assertFalse(AppStore.editAndResendUserMessage(sess.id, firstUser.id, "试图篡改已锁定消息"))
            assertFalse(AppStore.regenerateAssistantMessage(sess.id, lastAi.id))
            assertFalse(AppStore.deleteChatMessage(sess.id, firstUser.id))

            // Unlocking restores normal edit/regenerate/clear
            assertFalse(AppStore.toggleSessionLocked(sess.id))
            assertTrue(AppStore.regenerateAssistantMessage(sess.id, lastAi.id))
            assertTrue(AppStore.editAndResendUserMessage(sess.id, firstUser.id, "解锁后正常重发"))
            assertEquals(2, AppStore.activeSession().messages.size)
            assertTrue(AppStore.clearSessionMessages(sess.id))
            assertTrue(AppStore.activeSession().messages.isEmpty())
        } finally {
            if (AppStore.sessions.firstOrNull { it.id == sess.id }?.isLocked == true) {
                AppStore.toggleSessionLocked(sess.id)
            }
            AppStore.deleteSession(sess.id)
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun scheduledIntentDoesNotHijackTechnicalQuestionsAndOnceTaskCompletes() {
        val sess = AppStore.createSession(title = "新对话", projectId = null)
        val initialTasks = AppStore.scheduledTasks.size
        try {
            AppStore.selectSession(sess.id)
            // Technical question mentioning "定时器" with question mark must NOT create a scheduled task
            AppStore.sendChatMessage("帮我排查这段 Android 定时器内存泄漏的原因？")
            assertEquals(initialTasks, AppStore.scheduledTasks.size)

            // Custom rename must not be overwritten by subsequent sendChatMessage
            AppStore.renameSession(sess.id, "自定义固定标题")
            AppStore.sendChatMessage("继续分析 HandlerThread 生命周期")
            assertEquals("自定义固定标题", AppStore.activeSession().title)
            assertTrue(AppStore.activeSession().hasCustomTitle)

            // ONCE scheduled task auto-disables after running once
            val onceTask = AppStore.createScheduledTask(
                title = "一次性检查",
                prompt = "输出构建摘要",
                cadence = TaskRepeatCadence.ONCE,
                timeLabel = "19:30",
                targetSessionId = sess.id,
            )
            assertTrue(onceTask.isEnabled)
            assertNotNull(AppStore.runScheduledTaskNow(onceTask.id))
            val updatedOnce = AppStore.scheduledTasks.first { it.id == onceTask.id }
            assertFalse(updatedOnce.isEnabled)
            assertEquals("单次已完成", updatedOnce.nextRunLabel)
            AppStore.deleteScheduledTask(onceTask.id)
        } finally {
            AppStore.deleteSession(sess.id)
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun draftsStopGenerationDeleteProjectAndProviderGuardWorkCleanly() {
        val proj = AppStore.createProject(name = "临时待删项目", subtitle = "验证活跃会话回退")
        val projSess = AppStore.createSession(title = "项目运行中会话", projectId = proj.id)
        try {
            // Per-session & per-project drafts stay isolated
            AppStore.updateComposerDraftText(sessionId = null, viewingProjId = proj.id, text = "项目概览草稿")
            AppStore.updateComposerDraftText(sessionId = projSess.id, viewingProjId = null, text = "会话内部草稿")
            assertEquals("项目概览草稿", AppStore.getComposerDraftText(null, proj.id))
            assertEquals("会话内部草稿", AppStore.getComposerDraftText(projSess.id, null))

            // Stop generation clears running flags on session
            val idx = AppStore.sessions.indexOfFirst { it.id == projSess.id }
            AppStore.sessions[idx] = AppStore.sessions[idx].copy(isRunning = true)
            assertTrue(AppStore.isSessionOrChildRunning(AppStore.sessions[idx]))
            assertTrue(AppStore.stopSessionGeneration(projSess.id))
            assertFalse(AppStore.sessions.first { it.id == projSess.id }.isRunning)

            // Deleting a project while actively viewing a session inside it falls back cleanly to standalone chat
            AppStore.selectSession(projSess.id)
            AppStore.sendChatMessage("写一条非空消息使会话迁移至独立列表")
            assertTrue(AppStore.isPushedSubPageActive)
            AppStore.deleteProject(proj.id)
            assertEquals(ChatSubPage.CHAT, AppStore.chatSubPage)
            assertNull(AppStore.viewingProjectId)
            assertFalse(AppStore.isPushedSubPageActive)

            // Provider subscription guard keeps at least 1 provider enabled
            val origStates = AppStore.providerSubscriptions.map { it.provider to it.isEnabled }
            try {
                AppStore.providerSubscriptions.forEach { sub ->
                    if (sub.isEnabled) {
                        AppStore.toggleProviderSubscription(sub.provider)
                    }
                }
                assertTrue(AppStore.providerSubscriptions.count { it.isEnabled } >= 1)
            } finally {
                origStates.forEach { (prov, wanted) ->
                    val cur = AppStore.providerSubscriptions.first { it.provider == prov }.isEnabled
                    if (cur != wanted) AppStore.toggleProviderSubscription(prov)
                }
            }
        } finally {
            AppStore.deleteSession(projSess.id)
            if (AppStore.projects.any { it.id == proj.id }) {
                AppStore.deleteProject(proj.id)
            }
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun chatPersistenceRoundTripSanitizesStuckRunningSessionsAndPreservesDrafts() {
        val tempSess = AppStore.createSession(title = "持久化测试会话", projectId = null)
        try {
            AppStore.renameSession(tempSess.id, "重命名持久化")
            AppStore.updateComposerDraftText(
                sessionId = tempSess.id,
                viewingProjId = null,
                text = "未发送的草稿内容",
            )
            AppStore.updateComposerAttachments(
                sessionId = tempSess.id,
                viewingProjId = null,
                attachments = listOf(
                    ComposerAttachment(
                        id = "att_persist_1",
                        kind = AttachmentKind.FILE,
                        name = "spec.md",
                        uriString = "content://test/spec.md",
                    ),
                ),
            )
            val idx = AppStore.sessions.indexOfFirst { it.id == tempSess.id }
            AppStore.sessions[idx] = AppStore.sessions[idx].copy(
                isRunning = true,
                messages = mutableListOf(ChatMessage("u1", isUser = true, text = "保存前正在生成", timestamp = "刚刚")),
            )

            val out = ByteArrayOutputStream()
            ChatPersistence.saveToStream(out, ChatPersistence.captureCurrentSnapshot())
            val bytes = out.toByteArray()
            assertTrue(bytes.isNotEmpty())

            val restored = ChatPersistence.loadFromStream(ByteArrayInputStream(bytes))
            assertNotNull(restored)
            val restoredSess = restored!!.sessions.firstOrNull { it.id == tempSess.id }
            assertNotNull(restoredSess)
            // Non-seed session stuck in isRunning=true must sanitize to isRunning=false on cold restore
            assertFalse(restoredSess!!.isRunning)
            assertEquals("重命名持久化", restoredSess.title)
            assertTrue(restoredSess.hasCustomTitle)
            assertEquals("未发送的草稿内容", restoredSess.draftText)
            assertEquals(1, restoredSess.stagedAttachments.size)
            assertEquals("spec.md", restoredSess.stagedAttachments.first().name)
        } finally {
            AppStore.deleteSession(tempSess.id)
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun markdownHeadingsAndSearchStrippingHandleExtendedSyntax() {
        val blocks = ChatMarkdownRenderer.tokenizeBlocks("#### 四级标题\n正文 **加粗 `code`** 与 [文档](https://example.com)")
        assertEquals(2, blocks.size)
        assertTrue(blocks[0] is MdBlock.Heading)
        assertEquals(4, (blocks[0] as MdBlock.Heading).level)

        val stripped = ChatMarkdownRenderer.stripMarkdownForSearch("阅读 **重要 `命令`** 详见 [官方指南](https://example.com)")
        assertEquals("阅读 重要 命令 详见 官方指南", stripped)
    }

    @Test
    fun sanitizeSessionReplayDuplicatesAndPersistencePeelMultiTurnReplay() {
        val t1 = "第一轮针对 iOS App 开发的收费说明、免费本地调试方案以及 Apple Developer 会员费用详情介绍。"
        val t2 = "第二轮围绕苹果抽成机制、欧盟 DMA 政策变化以及开发者反馈渠道进行进一步分析说明。"
        val t3 = "第三轮结合跨平台分发成本和审核流程周期给出的具体可行性建议总结。"
        val th1 = "First turn extended chain-of-thought reasoning trace analysis."
        val th2 = "Second turn fresh reasoning trace for follow-up question."

        val corrupted = ChatSession(
            id = "sess_replay_test",
            title = "重复历史修复测试",
            projectId = null,
            groupLabel = "今天",
            modelName = "Gemini 4 Neon",
            updatedAt = "刚刚",
            providerName = "Antigravity",
            messages = mutableListOf(
                ChatMessage(id = "u1", isUser = true, text = "Q1", timestamp = "10:00"),
                ChatMessage(
                    id = "a1",
                    isUser = false,
                    text = t1,
                    timestamp = "10:00",
                    thinkingText = th1,
                    processSteps = listOf(
                        BotProcessStep(title = "Read", command = "read", durationLabel = "0.1s", outputLog = "ok", isWarning = false, uid = "step_1"),
                        BotProcessStep(title = "思考", command = "100 tok", durationLabel = "已完成", outputLog = "", isWarning = false, uid = "agy_thought_usage"),
                    ),
                ),
                ChatMessage(id = "u2", isUser = true, text = "Q2", timestamp = "10:01"),
                ChatMessage(
                    id = "a2",
                    isUser = false,
                    text = t1 + t2,
                    timestamp = "10:01",
                    thinkingText = th1 + th2,
                    processSteps = listOf(
                        BotProcessStep(title = "Read", command = "read", durationLabel = "0.1s", outputLog = "ok", isWarning = false, uid = "step_1"),
                        BotProcessStep(title = "Bash", command = "ls", durationLabel = "0.2s", outputLog = "ok", isWarning = false, uid = "step_2"),
                        BotProcessStep(title = "思考", command = "200 tok", durationLabel = "已完成", outputLog = "", isWarning = false, uid = "agy_thought_usage"),
                    ),
                ),
                ChatMessage(id = "u3", isUser = true, text = "Q3", timestamp = "10:02"),
                ChatMessage(
                    id = "a3",
                    isUser = false,
                    text = t1 + t2 + "\n" + t3,
                    timestamp = "10:02",
                    thinkingText = th1 + th2,
                    processSteps = listOf(
                        BotProcessStep(title = "Read", command = "read", durationLabel = "0.1s", outputLog = "ok", isWarning = false, uid = "step_1"),
                        BotProcessStep(title = "Bash", command = "ls", durationLabel = "0.2s", outputLog = "ok", isWarning = false, uid = "step_2"),
                    ),
                ),
            ),
        )

        val cleaned = AppStore.sanitizeSessionReplayDuplicates(corrupted)
        assertEquals(t1, cleaned.messages[1].text)
        assertEquals(t2, cleaned.messages[3].text)
        assertEquals(t3, cleaned.messages[5].text)
        assertEquals(th1, cleaned.messages[1].thinkingText)
        assertEquals(th2, cleaned.messages[3].thinkingText)
        assertNull(cleaned.messages[5].thinkingText)
        assertEquals(listOf("step_2", "agy_thought_usage"), cleaned.messages[3].processSteps.map { it.uid })
        assertTrue(cleaned.messages[5].processSteps.isEmpty())

        // Short (<40 code points) shared opening must NOT be falsely stripped
        val shortSess = corrupted.copy(
            id = "sess_short_safe",
            messages = mutableListOf(
                ChatMessage(id = "su1", isUser = true, text = "hi", timestamp = "10:00"),
                ChatMessage(id = "sa1", isUser = false, text = "好的，没问题。", timestamp = "10:00"),
                ChatMessage(id = "su2", isUser = true, text = "next", timestamp = "10:01"),
                ChatMessage(id = "sa2", isUser = false, text = "好的，没问题。下面继续讨论下一个方案。", timestamp = "10:01"),
            ),
        )
        assertEquals(
            "好的，没问题。下面继续讨论下一个方案。",
            AppStore.sanitizeSessionReplayDuplicates(shortSess).messages[3].text,
        )

        // Binary persistence loadFromStream also repairs corrupted history on cold boot
        val tempSess = AppStore.createSession(title = "Persist Replay Test", projectId = null)
        try {
            val idx = AppStore.sessions.indexOfFirst { it.id == tempSess.id }
            AppStore.sessions[idx] = corrupted.copy(id = tempSess.id)
            val out = ByteArrayOutputStream()
            ChatPersistence.saveToStream(out, ChatPersistence.captureCurrentSnapshot())
            val restored = ChatPersistence.loadFromStream(ByteArrayInputStream(out.toByteArray()))
            assertNotNull(restored)
            val restoredSess = restored!!.sessions.first { it.id == tempSess.id }
            assertEquals(t2, restoredSess.messages[3].text)
            assertEquals(t3, restoredSess.messages[5].text)
        } finally {
            AppStore.deleteSession(tempSess.id)
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun nativeSubagentProviderSessionIdWireRoundTripAndConversationLinkJump() {
        val parent = AppStore.createSession(title = "原生多代理父会话", projectId = null)
        val childId = "sa_native_conv_test_1"
        val convUuid = "ad67f343-b068-4554-bcd2-154692279edc"
        try {
            val childJson = org.json.JSONObject().apply {
                put("id", childId)
                put("title", "中文新闻调研 Neon")
                put("groupLabel", "今天")
                put("modelName", "Gemini 4 Neon")
                put("providerName", "Antigravity")
                put("updatedAt", "进行中")
                put("parentSessionId", parent.id)
                put("subagentStatus", "RUNNING")
                put("subagentRoleBadge", "中文新闻调研 Neon")
                put("isolationBadge", "并行子代理")
                put("isRunning", true)
                put("providerSessionId", convUuid)
                put("messages", org.json.JSONArray())
            }
            val decoded = com.nexusai.app.runtime.MiloWireCodec.decodeSession(childJson)
            assertEquals(convUuid, decoded.providerSessionId)
            assertEquals(parent.id, decoded.parentSessionId)
            assertEquals(SubAgentStatus.RUNNING, decoded.subagentStatus)
            assertEquals(convUuid, com.nexusai.app.runtime.MiloWireCodec.encodeSession(decoded).optString("providerSessionId"))

            AppStore.sessions.add(0, decoded)
            val subs = AppStore.subagentsForParent(parent.id)
            assertEquals(1, subs.size)
            assertEquals("1 个运行中", AppStore.buildSubagentPillSegments(subs).first().text)

            // Markdown search stripping handles conversation:// links cleanly
            val stripped = ChatMarkdownRenderer.stripMarkdownForSearch("1. **中文调研**（[查看对话](conversation://$convUuid)）")
            assertEquals("1. 中文调研（查看对话）", stripped)

            // Tapping conversation:// link navigates into the spawned subagent session
            AppStore.selectSession(parent.id)
            assertTrue(AppStore.openConversationLink("conversation://$convUuid"))
            assertEquals(childId, AppStore.activeSessionId)
            assertTrue(AppStore.isPushedSubPageActive)

            // Binary persistence v9 round-trips providerSessionId
            val out = ByteArrayOutputStream()
            ChatPersistence.saveToStream(out, ChatPersistence.captureCurrentSnapshot())
            val restored = ChatPersistence.loadFromStream(ByteArrayInputStream(out.toByteArray()))
            assertNotNull(restored)
            val restoredChild = restored!!.sessions.firstOrNull { it.id == childId }
            assertNotNull(restoredChild)
            assertEquals(convUuid, restoredChild!!.providerSessionId)
        } finally {
            AppStore.sessions.removeAll { it.id == childId }
            AppStore.deleteSession(parent.id)
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun failedSubagentRedDotClearsOnViewAndArchiveSyncsToDaemon() {
        val parent = AppStore.createSession(title = "失败子代理红点测试", projectId = null)
        val childId = "sa_failed_reddot_test_1"
        val proj = AppStore.createProject(name = "红点同步测试项目", subtitle = "验证置顶与移动同步")
        val recordedRpcs = mutableListOf<Pair<String, org.json.JSONObject>>()
        try {
            AppStore.selectSession("sess_home")
            val failedChild = ChatSession(
                id = childId,
                title = "盲审 · GPT-6.2-Sol",
                projectId = null,
                groupLabel = "今天",
                modelName = "GPT-6.2-Sol",
                updatedAt = "出错",
                messages = mutableListOf(),
                providerName = "ChatGPT",
                parentSessionId = parent.id,
                subagentStatus = SubAgentStatus.FAILED,
                hasUnreadCompletion = true,
                sectionName = "重要调研",
            )
            AppStore.sessions.add(0, failedChild)

            // Wire round-trip preserves desktop sectionName so mobile upserts don't wipe it
            val wireEncoded = com.nexusai.app.runtime.MiloWireCodec.encodeSession(failedChild)
            assertEquals("重要调研", wireEncoded.optString("sectionName"))
            assertEquals("重要调研", com.nexusai.app.runtime.MiloWireCodec.decodeSession(wireEncoded).sectionName)

            // 1. Unread FAILED child triggers red dot while parent is not actively viewed
            assertEquals(
                com.nexusai.app.model.ActivityIndicatorState.FAILED,
                AppStore.sessionActivityState(AppStore.sessions.first { it.id == parent.id }),
            )

            // 2. Opening parent clears the FAILED child's unread flag, sends session.markRead,
            //    and keeps red dot gone even after switching away — while preserving FAILED status for the pill
            AppStore.remoteRpcObserverForTest = { method, params -> recordedRpcs.add(method to params) }
            AppStore.selectSession(parent.id)
            assertFalse(AppStore.sessions.first { it.id == childId }.hasUnreadCompletion)
            assertEquals(SubAgentStatus.FAILED, AppStore.sessions.first { it.id == childId }.subagentStatus)
            assertEquals(
                com.nexusai.app.model.ActivityIndicatorState.NONE,
                AppStore.sessionActivityState(AppStore.sessions.first { it.id == parent.id }),
            )
            assertTrue(
                recordedRpcs.any { (m, p) -> m == "session.markRead" && p.optString("sessionId") == parent.id },
            )
            assertEquals(
                "1 个失败",
                AppStore.buildSubagentPillSegments(AppStore.subagentsForParent(parent.id)).first().text,
            )

            // Switch away: red dot must NOT come back
            AppStore.selectSession("sess_home")
            assertEquals(
                com.nexusai.app.model.ActivityIndicatorState.NONE,
                AppStore.sessionActivityState(AppStore.sessions.first { it.id == parent.id }),
            )

            // 3. Metadata edits & archive ALL sync to daemon via session.upsert / project.update
            recordedRpcs.clear()
            assertTrue(AppStore.toggleSessionPinned(parent.id))
            assertTrue(recordedRpcs.any { (m, p) -> m == "session.upsert" && p.optString("id") == parent.id && p.optBoolean("isPinned") })

            recordedRpcs.clear()
            assertTrue(AppStore.renameSession(parent.id, "已重命名会话"))
            assertTrue(recordedRpcs.any { (m, p) -> m == "session.upsert" && p.optString("id") == parent.id && p.optString("title") == "已重命名会话" })

            recordedRpcs.clear()
            assertTrue(AppStore.moveSessionToProject(parent.id, proj.id))
            assertTrue(recordedRpcs.any { (m, p) -> m == "session.upsert" && p.optString("id") == parent.id && p.optString("projectId") == proj.id })
            assertTrue(recordedRpcs.any { (m, p) -> m == "session.upsert" && p.optString("id") == childId && p.optString("projectId") == proj.id })

            recordedRpcs.clear()
            assertTrue(AppStore.toggleSessionLocked(parent.id))
            assertTrue(recordedRpcs.any { (m, p) -> m == "session.upsert" && p.optString("id") == parent.id && p.optBoolean("isLocked") })
            assertFalse(AppStore.toggleSessionLocked(parent.id))

            recordedRpcs.clear()
            assertTrue(AppStore.toggleProjectPinned(proj.id))
            assertTrue(recordedRpcs.any { (m, p) -> m == "project.update" && p.optString("id") == proj.id && p.optBoolean("isPinned") })

            // Archiving a single subagent syncs isArchived=true to daemon
            recordedRpcs.clear()
            assertTrue(AppStore.archiveSubagent(childId))
            assertTrue(AppStore.sessions.first { it.id == childId }.isArchived)
            assertTrue(
                recordedRpcs.any { (m, p) ->
                    m == "session.upsert" && p.optString("id") == childId && p.optBoolean("isArchived")
                },
            )

            // Restore child, then archive parent: both parent and child sync isArchived=true and clear isPinned/hasUnreadCompletion
            assertFalse(AppStore.toggleSessionArchived(childId))
            recordedRpcs.clear()
            assertTrue(AppStore.toggleSessionArchived(parent.id))
            assertTrue(AppStore.sessions.first { it.id == parent.id }.isArchived)
            assertFalse(AppStore.sessions.first { it.id == parent.id }.isPinned)
            assertTrue(AppStore.sessions.first { it.id == childId }.isArchived)
            assertTrue(
                recordedRpcs.any { (m, p) ->
                    m == "session.upsert" && p.optString("id") == parent.id && p.optBoolean("isArchived") && !p.optBoolean("isPinned")
                },
            )
            assertTrue(
                recordedRpcs.any { (m, p) ->
                    m == "session.upsert" && p.optString("id") == childId && p.optBoolean("isArchived")
                },
            )
        } finally {
            AppStore.remoteRpcObserverForTest = null
            AppStore.sessions.removeAll { it.id == childId }
            AppStore.deleteSession(parent.id)
            if (AppStore.projects.any { it.id == proj.id }) {
                AppStore.deleteProject(proj.id)
            }
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun selectTextFormatterStripsAllMarkdownSymbolsAndPreservesCodeMathGlobsAndIdentifiers() {
        val sample = """
            ### 修复总结 ###

            已完成 **核心修复**、***重点校验***、__下划线粗体__ 与 _斜体_，含 `BotSheets.kt` 与 ``a `b` c``。
            保护数学 2**10 = 1024、2 * 3 = 6、通配符 *.go 与 **/*.tmp、标识符 foo_bar_baz 与 __init__，以及 \*转义星号\* 和 [步骤1](已完成)。
            参见 [官方文档](https://example.com/docs)、[源码](app/src/main/java/BotSheets.kt) 与 ![架构图](/v1/attachments/arch.png)。

            - [x] 已完成任务
            + [ ] 待办任务
            + 加号列表项
            1. 第一步

            > 引用提示<br/>第二行

            - - -

            | 端侧 | 表达式 | 状态 |
            | - | :-: | - |
            | Android | `a | b` | **已修复** |
            | Linux | A \| B | 已同步 |

            ````markdown
            ```kotlin
            val x = 1
            ```
            ````

            ~~~sh
            echo "hello"
            ~~~
        """.trimIndent()

        // 1. Block tokenizer handles 4-backtick fences, tilde fences, spaced rules, trailing heading hashes, + lists & escaped pipes
        val blocks = ChatMarkdownRenderer.tokenizeBlocks(sample)
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 3 && it.text == "修复总结" })
        assertTrue(blocks.any { it is MdBlock.DividerBlock })
        assertTrue(blocks.any { it is MdBlock.ListItemBlock && it.isChecklist && !it.isChecked && it.text == "待办任务" })
        assertTrue(blocks.any { it is MdBlock.ListItemBlock && !it.isChecklist && it.text == "加号列表项" })
        assertTrue(blocks.any { it is MdBlock.CodeBlock && it.language == "markdown" && it.code.contains("```kotlin") })
        assertTrue(blocks.any { it is MdBlock.CodeBlock && it.language == "sh" && it.code == """echo "hello"""" })
        val table = blocks.filterIsInstance<MdBlock.TableBlock>().single()
        assertEquals(listOf("Android", "`a | b`", "**已修复**"), table.rows[1])
        assertEquals(listOf("Linux", "A | B", "已同步"), table.rows[2])

        // 2. Select Text plain output contains zero raw Markdown syntax noise
        val selectable = ChatMarkdownRenderer.formatSelectablePlainText(sample)
        assertFalse("Heading hashes must not leak: $selectable", selectable.contains("###"))
        assertFalse("Horizontal rule must not leak: $selectable", selectable.contains("- - -"))
        assertFalse("Table separator must not leak: $selectable", selectable.contains("| - |"))
        assertFalse("Tilde fence must not leak: $selectable", selectable.contains("~~~"))
        assertFalse("4-backtick fence must not leak: $selectable", selectable.contains("````"))
        assertFalse("Checklist syntax must not leak: $selectable", selectable.contains("- [x]"))
        assertFalse("Checklist syntax must not leak: $selectable", selectable.contains("+ [ ]"))
        assertFalse("HTML br must not leak: $selectable", selectable.contains("<br"))
        assertFalse("Relative link markdown syntax must not leak: $selectable", selectable.contains("[源码]("))
        assertFalse("Image markdown syntax must not leak: $selectable", selectable.contains("![架构图]"))
        assertFalse("Bold/italic markers must not leak: $selectable", selectable.contains("**核心修复**"))
        assertFalse("Bold-italic markers must not leak: $selectable", selectable.contains("***重点校验***"))
        assertFalse("Underscore bold must not leak: $selectable", selectable.contains("__下划线粗体__"))
        assertFalse("Underscore italic must not leak: $selectable", selectable.contains("_斜体_"))
        assertFalse("Quote prefix must not leak: $selectable", selectable.contains("> 引用提示"))

        // 3. Real readable content, code contents, math, globs, and identifiers are preserved accurately
        assertTrue(selectable.contains("修复总结"))
        assertTrue(selectable.contains("已完成 核心修复、重点校验、下划线粗体 与 斜体，含 BotSheets.kt 与 a `b` c。"))
        assertTrue(selectable.contains("2**10 = 1024"))
        assertTrue(selectable.contains("2 * 3 = 6"))
        assertTrue(selectable.contains("*.go"))
        assertTrue(selectable.contains("**/*.tmp"))
        assertTrue(selectable.contains("foo_bar_baz"))
        assertTrue(selectable.contains("__init__"))
        assertTrue(selectable.contains("*转义星号*"))
        assertTrue(selectable.contains("[步骤1](已完成)"))
        assertTrue(selectable.contains("官方文档"))
        assertTrue(selectable.contains("源码"))
        assertTrue(selectable.contains("架构图"))
        assertTrue(selectable.contains("引用提示\n第二行"))
        assertTrue(selectable.contains("Android   a | b   已修复"))
        assertTrue(selectable.contains("Linux   A | B   已同步"))
        assertTrue(selectable.contains("val x = 1"))
        assertTrue(selectable.contains("""echo "hello""""))

        // 4. Bot bubble plain text & preview also strip block/inline markdown cleanly
        val botBubble = com.nexusai.app.model.BotChatBubble(
            id = "b_md_clean_1",
            isFromUser = false,
            text = "### 日报\n- **进展**：已完成 [详情](https://example.com)<br/>补充说明\n---\n| A | B |\n|---|---|\n| 1 | 2 |",
            timestamp = "刚刚",
        )
        val plain = AppStore.botBubblePlainText(botBubble)
        assertFalse(plain.contains("###"))
        assertFalse(plain.contains("---"))
        assertFalse(plain.contains("|"))
        assertFalse(plain.contains("<br"))
        assertFalse(plain.contains("https://example.com"))
        assertTrue(plain.contains("日报"))
        assertTrue(plain.contains("进展：已完成 详情"))
    }

    @Test
    fun imeOpenLiftScaleAvoidsOcclusionAtBottomAndPreservesHistoryReadingOffset() {
        // 1. Long list pinned at bottom (!canScrollDown, freeSpace = 0): full 1:1 lift so zero tail content is occluded
        assertEquals(
            1.0f,
            ChatScrollMath.computeImeOpenLiftScale(
                targetDeltaPx = 900,
                itemCount = 12,
                canScrollDown = false,
                distanceFromBottomPx = 0,
                nearBottomThresholdPx = 108,
                freeSpaceAboveRestComposerPx = 0,
            ),
            0.0001f,
        )

        // 2. Long list within near-bottom tolerance (canScrollDown = true, dist = 60px <= 108px): full 1:1 lift
        assertEquals(
            1.0f,
            ChatScrollMath.computeImeOpenLiftScale(
                targetDeltaPx = 900,
                itemCount = 12,
                canScrollDown = true,
                distanceFromBottomPx = 60,
                nearBottomThresholdPx = 108,
            ),
            0.0001f,
        )

        // 3. Long list scrolled up reading history (canScrollDown = true, dist = 420px > 108px): 0f lift keeps top reading anchor stable
        assertEquals(
            0.0f,
            ChatScrollMath.computeImeOpenLiftScale(
                targetDeltaPx = 900,
                itemCount = 12,
                canScrollDown = true,
                distanceFromBottomPx = 420,
                nearBottomThresholdPx = 108,
            ),
            0.0001f,
        )

        // 4. Short list with ample blank space above composer: 0f lift so top messages stay put
        assertEquals(
            0.0f,
            ChatScrollMath.computeImeOpenLiftScale(
                targetDeltaPx = 900,
                itemCount = 2,
                canScrollDown = false,
                distanceFromBottomPx = 0,
                nearBottomThresholdPx = 108,
                freeSpaceAboveRestComposerPx = 1200,
            ),
            0.0001f,
        )

        // 5. Medium list / send-stage turn with partial blank space: glides through free space and lifts exact overlap
        assertEquals(
            2f / 3f,
            ChatScrollMath.computeImeOpenLiftScale(
                targetDeltaPx = 900,
                itemCount = 4,
                canScrollDown = false,
                distanceFromBottomPx = 0,
                nearBottomThresholdPx = 108,
                freeSpaceAboveRestComposerPx = 300,
            ),
            0.0001f,
        )

        // 6. Empty list or zero target delta returns 0f safely
        assertEquals(
            0.0f,
            ChatScrollMath.computeImeOpenLiftScale(
                targetDeltaPx = 0,
                itemCount = 8,
                canScrollDown = false,
                distanceFromBottomPx = 0,
                nearBottomThresholdPx = 108,
            ),
            0.0001f,
        )
        assertEquals(
            0.0f,
            ChatScrollMath.computeImeOpenLiftScale(
                targetDeltaPx = 900,
                itemCount = 0,
                canScrollDown = false,
                distanceFromBottomPx = 0,
                nearBottomThresholdPx = 108,
            ),
            0.0001f,
        )
    }
}
