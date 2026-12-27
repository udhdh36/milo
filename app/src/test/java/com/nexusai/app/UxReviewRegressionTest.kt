package com.nexusai.app

import com.nexusai.app.model.*
import com.nexusai.app.runtime.*
import com.nexusai.app.state.*
import com.nexusai.app.ui.chat.ChatQueuePresentationMath
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UxReviewRegressionTest {

    private fun withIsolatedStore(block: () -> Unit) {
        val savedSessions = AppStore.sessions.map { it.copy(messages = it.messages.toMutableList()) }
        val savedProjects = AppStore.projects.map { it.copy() }
        val savedDevices = AppStore.connectedDevices.map { it.copy() }
        val savedBots = AppStore.bots.map { it.copy() }
        val savedBotConvs = AppStore.botConversations.map { it.copy() }
        val savedTasks = AppStore.scheduledTasks.map { it.copy() }
        val savedActiveId = AppStore.activeSessionId
        val savedRemote = AppStore.isRemoteConnected
        val savedMidTurn = AppStore.midTurnSendMode
        MiloRemoteClient.clearInMemorySessionForTests()
        AppStore.clearHostWorkspaceCacheForTests()
        AppStore.clearHostSwitchProgressForTests()
        try {
            block()
        } finally {
            MiloRemoteClient.clearInMemorySessionForTests()
            AppStore.clearHostWorkspaceCacheForTests()
            AppStore.clearHostSwitchProgressForTests()
            AppStore.isRemoteConnected = savedRemote
            AppStore.setMidTurnSendMode(savedMidTurn)
            AppStore.consumeLastToastMessage()
            AppStore.sessions.apply { clear(); addAll(savedSessions) }
            AppStore.projects.apply { clear(); addAll(savedProjects) }
            AppStore.connectedDevices.apply { clear(); addAll(savedDevices) }
            AppStore.bots.apply { clear(); addAll(savedBots) }
            AppStore.botConversations.apply { clear(); addAll(savedBotConvs) }
            AppStore.scheduledTasks.apply { clear(); addAll(savedTasks) }
            if (savedSessions.any { it.id == savedActiveId }) {
                AppStore.selectSession(savedActiveId, allowArchived = true)
            }
        }
    }

    private fun makeSnapshot(
        serverId: String,
        rev: Long,
        sessions: List<ChatSession>,
        hosts: List<ConnectedDevice>,
        projects: List<ProjectItem> = emptyList(),
    ): WireSnapshotPayload {
        val json = JSONObject().apply {
            put("rev", rev)
            put("hostInfo", JSONObject().put("serverId", serverId))
            put("sessions", JSONArray().apply { sessions.forEach { put(MiloWireCodec.encodeSession(it)) } })
            put("projects", JSONArray().apply { projects.forEach { put(MiloWireCodec.encodeProject(it)) } })
        }
        return MiloWireCodec.decodeSnapshot(json).copy(connectedHosts = hosts)
    }

    @Test
    fun sameHostReconnectPreservesDeltaMessagesAndDraftAndCrossHostIsolates() = withIsolatedStore {
        val hostA = "srv_host_a"
        val hostB = "srv_host_b"
        val hostC = "srv_host_c_uncached"
        val hosts = listOf(
            ConnectedDevice(hostA, "Host-A", "macOS", "6ms", true, HostOsKind.MACOS),
            ConnectedDevice(hostB, "Host-B", "Linux", "12ms", false, HostOsKind.LINUX),
            ConnectedDevice(hostC, "Host-C", "Linux", "20ms", false, HostOsKind.LINUX),
        )
        val sessA = ChatSession("sess_demo", "月报", null, "今天", "Sonnet", "10:31", messages = mutableListOf())
        AppStore.applyRemoteSnapshot(makeSnapshot(hostA, 10L, listOf(sessA), hosts))

        // Delta rev 11 adds 2 messages and user types a draft before disconnect + re-tap same host.
        val updatedA = sessA.copy(
            messageSeq = 2,
            messages = mutableListOf(
                ChatMessage("user_1", true, "检查", "10:30"),
                ChatMessage("asst_1", false, "完成", "10:31"),
            ),
        )
        AppStore.applyRemoteDelta(
            MiloWireCodec.decodeDelta(
                JSONObject()
                    .put("kind", "sessionUpsert")
                    .put("rev", 11L)
                    .put("session", MiloWireCodec.encodeSession(updatedA)),
            ),
        )
        AppStore.updateComposerDraftText(sessA.id, null, "下一条")

        AppStore.isRemoteConnected = false
        assertTrue(AppStore.selectHostDevice(hostA))

        val rowAfterSameHost = AppStore.sessions.single { it.id == sessA.id }
        assertEquals(2, rowAfterSameHost.messages.size)
        assertTrue("messageSeq must not regress", rowAfterSameHost.messageSeq >= 2)
        assertEquals("下一条", rowAfterSameHost.draftText)

        // Switching to an uncached host C must isolate Host A's sessions so nothing leaks across hosts.
        assertTrue(AppStore.selectHostDevice(hostC))
        assertTrue("Uncached Host C must not expose Host A sessions", AppStore.sessions.none { it.id == sessA.id })

        // Load Host B with its own two sessions and pick sess_b2 + draft.
        val sessB1 = ChatSession("sess_b1", "B1", null, "今天", "Sonnet", "11:00", messages = mutableListOf())
        val sessB2 = ChatSession("sess_b2", "B2", null, "今天", "Sonnet", "11:05", messages = mutableListOf())
        val hostsB = hosts.map { it.copy(isCurrent = it.id == hostB) }
        AppStore.applyRemoteSnapshot(makeSnapshot(hostB, 5L, listOf(sessB1, sessB2), hostsB))
        AppStore.selectSession(sessB2.id)
        AppStore.updateComposerDraftText(sessB2.id, null, "HostB草稿")

        // Round-trip Host B -> Host A -> Host B preserves each host's independent session selection & drafts.
        assertTrue(AppStore.selectHostDevice(hostA))
        assertEquals(sessA.id, AppStore.activeSessionId)
        assertEquals("下一条", AppStore.sessions.single { it.id == sessA.id }.draftText)
        assertTrue(AppStore.sessions.none { it.id == sessB2.id })

        assertTrue(AppStore.selectHostDevice(hostB))
        assertEquals(sessB2.id, AppStore.activeSessionId)
        assertEquals("HostB草稿", AppStore.sessions.single { it.id == sessB2.id }.draftText)
        assertTrue(AppStore.sessions.none { it.id == sessA.id })
    }

    @Test
    fun hostSwitchTimeoutNeverReportsDone() = withIsolatedStore {
        val hostA = "srv_timeout_a"
        val hosts = listOf(ConnectedDevice(hostA, "Timeout-Host", "macOS", "8ms", true, HostOsKind.MACOS))
        val sessA = ChatSession("sess_t", "T", null, "今天", "Sonnet", "10:00", messages = mutableListOf())
        AppStore.applyRemoteSnapshot(makeSnapshot(hostA, 1L, listOf(sessA), hosts))

        AppStore.isRemoteConnected = true
        AppStore.hostSwitchProgress = HostSwitchProgress(
            active = true,
            targetHostId = hostA,
            targetHostName = "Timeout-Host",
            phase = HostSwitchPhase.SYNCING,
            progress = 64,
            detail = "正在同步 Timeout-Host 工作区…",
            isInstantHotSwap = true,
            seq = 42L,
        )
        AppStore.handleHostSwitchTimeout(42L, "Timeout-Host")
        assertEquals(HostSwitchPhase.FAILED, AppStore.hostSwitchProgress.phase)
        assertTrue(AppStore.hostSwitchProgress.detail.contains("超时"))

        AppStore.hostSwitchProgress = HostSwitchProgress(
            active = true,
            targetHostId = hostA,
            targetHostName = "Timeout-Host",
            phase = HostSwitchPhase.CONNECTING,
            progress = 20,
            detail = "正在连接 Timeout-Host…",
            isInstantHotSwap = false,
            seq = 43L,
        )
        AppStore.handleHostSwitchTimeout(43L, "Timeout-Host")
        assertEquals(HostSwitchPhase.FAILED, AppStore.hostSwitchProgress.phase)
        assertTrue(AppStore.hostSwitchProgress.detail.contains("超时"))
    }

    @Test
    fun globalSearchArchivedHitStaysSelectedReadOnlyAcrossDeltaAndSnapshot() = withIsolatedStore {
        val host = "srv_archive_host"
        val hosts = listOf(ConnectedDevice(host, "Mac", "macOS", "5ms", true, HostOsKind.MACOS))
        val regular = ChatSession(
            id = "sess_monthly",
            title = "月报",
            projectId = null,
            groupLabel = "今天",
            modelName = "Sonnet",
            updatedAt = "10:31",
            messages = mutableListOf(ChatMessage("m_reg", false, "普通月报内容", "10:31")),
        )
        val archived = ChatSession(
            id = "sess_atlas",
            title = "Atlas 设计记录",
            projectId = null,
            groupLabel = "上周",
            modelName = "Sonnet",
            updatedAt = "上周",
            isArchived = true,
            messages = mutableListOf(
                ChatMessage("u_atlas", true, "请整理 Atlas 架构", "上周"),
                ChatMessage("a_atlas", false, "Atlas 核心方案说明", "上周"),
            ),
        )
        AppStore.applyRemoteSnapshot(makeSnapshot(host, 20L, listOf(regular, archived), hosts))

        // Open archived hit from global search with query bound to sess_atlas.
        AppStore.setPendingInChatSearch(archived.id, "atlas")
        AppStore.selectSession(archived.id, allowArchived = true)

        assertEquals(archived.id, AppStore.activeSession().id)
        assertTrue("Opening archived session must NOT auto-unarchive it", AppStore.activeSession().isArchived)
        assertNull("Bound search query must not leak to another session", AppStore.consumePendingInChatSearchFor(regular.id))
        assertEquals("atlas", AppStore.consumePendingInChatSearchFor(archived.id))

        // Unrelated delta on another session must NOT kick user out of archived session.
        val updatedRegular = regular.copy(
            messageSeq = 5,
            messages = mutableListOf(ChatMessage("m_reg2", false, "月报更新", "10:35")),
        )
        AppStore.applyRemoteDelta(
            MiloWireCodec.decodeDelta(
                JSONObject()
                    .put("kind", "sessionUpsert")
                    .put("rev", 21L)
                    .put("session", MiloWireCodec.encodeSession(updatedRegular)),
            ),
        )
        assertEquals(archived.id, AppStore.activeSession().id)
        assertTrue(AppStore.activeSession().isArchived)

        // Full snapshot refresh must also preserve explicitly viewed archived session as read-only.
        AppStore.applyRemoteSnapshot(makeSnapshot(host, 22L, listOf(updatedRegular, archived), hosts))
        assertEquals(archived.id, AppStore.activeSession().id)
        assertTrue(AppStore.activeSession().isArchived)

        // Archived session must block send, regenerate, edit, and delete.
        assertFalse(AppStore.sendChatMessage("试图发送给归档会话", targetSessionId = archived.id))
        assertFalse(AppStore.canRegenerateAssistantMessage(archived, "a_atlas"))
        assertFalse(AppStore.regenerateAssistantMessage(archived.id, "a_atlas"))
        assertFalse(AppStore.editAndResendUserMessage(archived.id, "u_atlas", "篡改"))
        assertFalse(AppStore.deleteChatMessage(archived.id, "a_atlas"))
        assertEquals(2, AppStore.sessions.single { it.id == archived.id }.messages.size)
        val seq = AppStore.activeSession().messageSeq
        AppStore.toggleSessionArchived(archived.id)
        assertEquals(seq, AppStore.rootStandaloneSession().messageSeq)
        assertTrue(AppStore.canRegenerateAssistantMessage(AppStore.rootStandaloneSession(), "a_atlas"))
    }

    @Test
    fun restoringViewedArchiveKeepsComposerAndMessagesOnThatChat() = withIsolatedStore {
        val host = "srv_restore"
        val hosts = listOf(ConnectedDevice(host, "Mac", "macOS", "5ms", true, HostOsKind.MACOS))
        val regular = ChatSession("monthly", "月报", null, "今天", "Sonnet", "10:31", messages = mutableListOf())
        val archived = regular.copy(id = "atlas", isArchived = true, messages = mutableListOf(
            ChatMessage("atlas_msg", false, "周五交付。", "10:01"),
        ))
        val restored = archived.copy(isArchived = false)
        fun openArchive(rev: Long) {
            AppStore.applyRemoteSnapshot(makeSnapshot(host, rev, listOf(regular, archived), hosts))
            AppStore.selectSession(regular.id)
            AppStore.selectSession(archived.id, allowArchived = true)
            assertEquals(regular.id, AppStore.rootStandaloneSession().id)
        }
        fun assertRestored() {
            assertNull(AppStore.explicitlyViewingArchivedSessionId)
            assertEquals(archived.id, AppStore.activeSessionId)
            assertEquals(archived.id, AppStore.currentLastStandaloneSessionId())
            assertEquals("atlas_msg", AppStore.rootStandaloneSession().messages.single().id)
            assertFalse(AppStore.activeSession().isArchived)
        }

        openArchive(1)
        AppStore.toggleSessionArchived(archived.id)
        assertRestored()

        openArchive(2)
        AppStore.applyRemoteDelta(MiloWireCodec.decodeDelta(JSONObject()
            .put("kind", "sessionUpsert").put("rev", 3L)
            .put("session", MiloWireCodec.encodeSession(restored))))
        assertRestored()

        openArchive(4)
        AppStore.applyRemoteSnapshot(makeSnapshot(host, 5L, listOf(regular, restored), hosts))
        assertRestored()

        // A restore from settings must not hijack another open chat.
        openArchive(6)
        AppStore.selectSession(regular.id)
        AppStore.toggleSessionArchived(archived.id)
        assertEquals(regular.id, AppStore.activeSessionId)
        assertEquals(regular.id, AppStore.rootStandaloneSession().id)
    }

    @Test
    fun offlineRemoteSendQueueAndSteerPreserveDraftAndAttachmentsWithoutFalseSuccess() = withIsolatedStore {
        val host = "srv_offline_send"
        val hosts = listOf(ConnectedDevice(host, "Mac", "macOS", "5ms", true, HostOsKind.MACOS))
        val proj = ProjectItem("proj_off", "DemoProj", "main", "Demo", 0xFF171717.toInt(), workspacePath = "~/Demo")
        val runningSess = ChatSession(
            id = "sess_run",
            title = "运行中会话",
            projectId = null,
            groupLabel = "今天",
            modelName = "Sonnet",
            updatedAt = "进行中",
            isRunning = true,
            messages = mutableListOf(
                ChatMessage("u1", true, "先执行任务", "10:00"),
                ChatMessage("a1", false, "处理中…", "10:00"),
            ),
        )
        AppStore.applyRemoteSnapshot(makeSnapshot(host, 10L, listOf(runningSess), hosts, projects = listOf(proj)))
        val att = ComposerAttachment("att_1", AttachmentKind.IMAGE, "shot.png", "file:///shot.png")
        AppStore.updateComposerDraftText(runningSess.id, null, "离线草稿")
        AppStore.updateComposerAttachments(runningSess.id, null, listOf(att))
        AppStore.updateComposerDraftText(runningSess.id, proj.id, "项目草稿")
        AppStore.updateComposerAttachments(runningSess.id, proj.id, listOf(att))

        // Simulate disconnect mid-turn.
        AppStore.isRemoteConnected = false

        // Queue while disconnected must NOT fake-append to queuedPrompts or clear draft/attachments.
        assertFalse(AppStore.sendChatMessage("离线草稿", attachments = listOf(att), behavior = "queue", targetSessionId = runningSess.id))
        val afterQueue = AppStore.sessions.single { it.id == runningSess.id }
        assertTrue(afterQueue.queuedPrompts.isEmpty())
        assertEquals("离线草稿", afterQueue.draftText)
        assertEquals(1, afterQueue.stagedAttachments.size)

        // Steer while disconnected must also reject and preserve draft/attachments.
        assertFalse(AppStore.sendChatMessage("离线草稿", attachments = listOf(att), behavior = "steer", targetSessionId = runningSess.id))
        assertEquals(2, AppStore.sessions.single { it.id == runningSess.id }.messages.size)
        assertEquals("离线草稿", AppStore.sessions.single { it.id == runningSess.id }.draftText)

        // Project new chat while disconnected must preserve project overview draft & attachments.
        assertNull(AppStore.startNewChatInProject(proj.id, "项目草稿", listOf(att)))
        assertEquals("项目草稿", AppStore.getComposerDraftText(runningSess.id, proj.id))
        assertEquals(1, AppStore.getComposerAttachments(runningSess.id, proj.id).size)

        val idx = AppStore.sessions.indexOfFirst { it.id == runningSess.id }
        val queued = AppStore.sessions[idx].copy(queuedPrompts = listOf(BotQueuedPrompt("q", "待执行", "10:33")))
        AppStore.sessions[idx] = queued
        val messages = queued.messages.toList()
        assertFalse(AppStore.removeSessionQueuedPrompt(queued.id, "q"))
        assertFalse(AppStore.promoteSessionQueuedPromptToSteer(queued.id, "q"))
        assertFalse(AppStore.editAndResendUserMessage(queued.id, "u1", "离线重发"))
        assertFalse(AppStore.regenerateAssistantMessage(queued.id, "a1"))
        assertEquals(queued, AppStore.sessions[idx])
        assertEquals(messages, AppStore.sessions[idx].messages)
    }

    @Test
    fun queueActionRequiresAcknowledgementForTheSpecificOperation() {
        val result = JSONObject().put("promoted", false).put("removed", true)
        val reply = JSONObject().put("ok", true).put("result", result)
        assertFalse(AppStore.queueActionAccepted(null, promote = true))
        assertFalse(AppStore.queueActionAccepted(reply, promote = true))
        assertTrue(AppStore.queueActionAccepted(reply, promote = false))
        result.put("promoted", true)
        assertTrue(AppStore.queueActionAccepted(reply, promote = true))
        assertFalse(AppStore.queueActionAccepted(reply.put("ok", false), promote = true))
    }

    @Test
    fun regenerateRejectsOrphanAssistantAndAllowsAttachmentOnlyPrompt() = withIsolatedStore {
        val orphanSess = ChatSession(
            id = "sess_orphan_regen",
            title = "Orphan",
            projectId = null,
            groupLabel = "今天",
            modelName = "Sonnet",
            updatedAt = "刚刚",
            messages = mutableListOf(ChatMessage("a_only", false, "no user prompt before me", "刚刚")),
        )
        val attOnlySess = ChatSession(
            id = "sess_att_regen",
            title = "AttOnly",
            projectId = null,
            groupLabel = "今天",
            modelName = "Sonnet",
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage("u_att", true, "", "刚刚", attachments = listOf(ComposerAttachment("att_x", AttachmentKind.IMAGE, "a.png"))),
                ChatMessage("a_att", false, "old reply", "刚刚"),
            ),
        )
        AppStore.sessions.add(0, orphanSess)
        AppStore.sessions.add(0, attOnlySess)

        assertFalse(AppStore.canRegenerateAssistantMessage(orphanSess, "a_only"))
        assertFalse(AppStore.regenerateAssistantMessage(orphanSess.id, "a_only"))
        assertEquals("no user prompt before me", AppStore.sessions.first { it.id == orphanSess.id }.messages[0].text)

        assertTrue(AppStore.canRegenerateAssistantMessage(attOnlySess, "a_att"))
        assertTrue(AppStore.regenerateAssistantMessage(attOnlySess.id, "a_att"))
    }

    @Test
    fun collapsibleQueueShowsFirstItemByDefaultAndExpandsAllItems() {
        val items = (1..5).map { i ->
            BotQueuedPrompt(id = "q_$i", text = "排队任务 $i", createdAt = "刚刚")
        }
        val collapsed = ChatQueuePresentationMath.visibleItems(items, expanded = false)
        assertEquals(1, collapsed.size)
        assertEquals("q_1", collapsed[0].id)
        assertEquals("查看全部 5 条", ChatQueuePresentationMath.toggleLabel(5, expanded = false, isEnglish = false))
        assertEquals("View all 5", ChatQueuePresentationMath.toggleLabel(5, expanded = false, isEnglish = true))

        val expanded = ChatQueuePresentationMath.visibleItems(items, expanded = true)
        assertEquals(5, expanded.size)
        assertEquals("q_5", expanded[4].id)
        assertEquals("收起队列", ChatQueuePresentationMath.toggleLabel(5, expanded = true, isEnglish = false))
        assertEquals("Collapse queue", ChatQueuePresentationMath.toggleLabel(5, expanded = true, isEnglish = true))

        assertNull(ChatQueuePresentationMath.toggleLabel(1, expanded = false, isEnglish = false))
        assertEquals(1, ChatQueuePresentationMath.visibleItems(items.take(1), expanded = false).size)
    }
}
