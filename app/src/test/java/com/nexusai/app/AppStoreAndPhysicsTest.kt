package com.nexusai.app

import com.nexusai.app.core.AppTheme
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.PinyinIndexer
import com.nexusai.app.core.SessionTimeFormatter
import com.nexusai.app.core.buildSmoothEdgeFadeStops
import com.nexusai.app.core.buildTopAtmosphericGradientStops
import com.nexusai.app.core.computeAutoFitTextSizeSp
import com.nexusai.app.core.computeTopAtmosphericAlpha
import com.nexusai.app.model.ActivityIndicatorState
import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotAvatarCategory
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotOverlayForm
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotQueuedPrompt
import com.nexusai.app.model.BotReplyQuote
import com.nexusai.app.model.BotRoleKind
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.BotSubTab
import com.nexusai.app.model.BotTicketStatus
import com.nexusai.app.model.ChatFontScale
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ChatSubPage
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.DockItemKind
import com.nexusai.app.model.GroupDiscussionMode
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.model.MidTurnSendMode
import com.nexusai.app.model.MiniProgramScheme
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.PinnableKind
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotDiffFile
import com.nexusai.app.model.BotGroupTopic
import com.nexusai.app.model.BotRunDiffCard
import com.nexusai.app.model.BotSideChat
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.SearchBotScopeFilter
import com.nexusai.app.model.SearchCategory
import com.nexusai.app.model.SearchFilterOptions
import com.nexusai.app.model.SearchImageScopeFilter
import com.nexusai.app.model.SearchImageSource
import com.nexusai.app.model.SearchToolKind
import com.nexusai.app.model.SearchToolScopeFilter
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.model.StudioArtwork
import com.nexusai.app.model.SlashCommandId
import com.nexusai.app.model.SubAgentStatus
import com.nexusai.app.model.TaskRepeatCadence
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.UserBubblePreset
import com.nexusai.app.model.WorkspaceIsolationMode
import com.nexusai.app.model.WorktreeLocationMode
import com.nexusai.app.model.bubbleNeedsContrastOutline
import com.nexusai.app.model.computeContrastingBubbleTextColor
import com.nexusai.app.model.formatBubbleHexColor
import com.nexusai.app.model.parseBubbleHexColor
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.ChatPersistence
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.chat.ChatScrollMath
import com.nexusai.app.ui.chat.MdBlock
import com.nexusai.app.ui.chat.MdRenderUnit
import com.nexusai.app.ui.chat.cleanProcessCommandPreview
import com.nexusai.app.ui.chat.computeModelCardTargetHeightPx
import com.nexusai.app.ui.chat.computeProviderSlotWidthPx
import com.nexusai.app.ui.chat.computeTraceHeaderPresentation
import com.nexusai.app.ui.chat.extractLatestThinkingSnippet
import com.nexusai.app.ui.chat.formatStreamingStepSummary
import com.nexusai.app.ui.chat.resolveBottomStreamingHint
import com.nexusai.app.ui.chat.resolveEffectiveProcessExpanded
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStoreAndPhysicsTest {

    @Test
    fun springPhysicsConvergesToTarget() {
        var pos = 0f
        var vel = 0f
        repeat(180) {
            val next = NativePhysicsEngine.stepSpring(
                currentPos = pos,
                targetPos = 240f,
                currentVel = vel,
                stiffness = 400f,
                dampingRatio = 0.9f,
                dtSec = 1f / 120f,
            )
            pos = next.position
            vel = next.velocity
        }
        assertEquals(240f, pos, 0.5f)
        assertEquals(0f, vel, 1.0f)
    }

    @Test
    fun pullDotsAndDockSlotResolutionWorkAccurately() {
        val dotsIdle = NativePhysicsEngine.computePullDots(0f, 100f)
        assertEquals(0f, dotsIdle.dampedOffsetPx, 0.01f)
        assertEquals(0f, dotsIdle.dotSpread, 0.01f)

        val dotsReady = NativePhysicsEngine.computePullDots(120f, 100f)
        assertTrue(dotsReady.dampedOffsetPx > 90f)
        assertEquals(1f, dotsReady.dotSpread, 0.01f)

        // Outside dock bounds returns -1
        assertEquals(
            -1,
            NativePhysicsEngine.resolveDockSlot(
                fingerX = 200f,
                fingerY = 400f,
                dockLeft = 50f,
                dockTop = 900f,
                dockRight = 450f,
                dockBottom = 980f,
                currentCount = 3,
                maxCount = 6,
            ),
        )

        // Inside dock center resolves slot index cleanly
        val slot = NativePhysicsEngine.resolveDockSlot(
            fingerX = 250f,
            fingerY = 940f,
            dockLeft = 50f,
            dockTop = 900f,
            dockRight = 450f,
            dockBottom = 980f,
            currentCount = 3,
            maxCount = 6,
        )
        assertEquals(2, slot)

        // Full dock returns -2
        assertEquals(
            -2,
            NativePhysicsEngine.resolveDockSlot(
                fingerX = 250f,
                fingerY = 940f,
                dockLeft = 50f,
                dockTop = 900f,
                dockRight = 450f,
                dockBottom = 980f,
                currentCount = 6,
                maxCount = 6,
            ),
        )
    }

    @Test
    fun fuzzySearchSupportsEnglishAndCjk() {
        assertTrue(NativePhysicsEngine.fuzzyScore("new", "new-app-ai") > 0)
        assertTrue(NativePhysicsEngine.fuzzyScore("绘画", "AI 极速绘画工作台") > 0)
        assertEquals(-1, NativePhysicsEngine.fuzzyScore("xyz", "new-app-ai"))
    }

    @Test
    fun projectAndProjectlessSessionsAndBotContactsWork() {
        val initialSessions = AppStore.sessions.size
        val freeSession = AppStore.createSession(projectId = null, title = "临时无项目对话")
        assertEquals(initialSessions + 1, AppStore.sessions.size)
        assertEquals(null, freeSession.projectId)

        val project = AppStore.createProject("unit-test-proj")
        assertEquals(project.id, AppStore.viewingProjectId)

        // Start a brand-new chat directly from the Project Overview composer
        val createdChat = AppStore.startNewChatInProject(project.id, "初始化项目接口规范")
        assertNotNull(createdChat)
        assertEquals(null, AppStore.viewingProjectId)
        assertEquals(project.id, AppStore.activeSession().projectId)
        assertEquals(2, AppStore.activeSession().messages.size)
        assertTrue(AppStore.canPopToProjectOverview())

        // Pressing back from any session inside a project pops up to Project Overview
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(project.id, AppStore.viewingProjectId)
        assertFalse(AppStore.canPopToProjectOverview())
        // Pressing back from direct Project Overview exits pushed stack to Root Standalone Chat
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertFalse(AppStore.isPushedSubPageActive)
        assertTrue(AppStore.lastExitWasBack)
        assertFalse(AppStore.navigateBackWithinChatTab())

        // Re-entering a session from Project Overview can pop back up again
        AppStore.selectSession(createdChat!!.id)
        assertEquals(null, AppStore.viewingProjectId)
        assertTrue(AppStore.canPopToProjectOverview())
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(project.id, AppStore.viewingProjectId)

        // Switching to a standalone session cannot pop to project overview
        AppStore.selectSession(freeSession.id)
        assertFalse(AppStore.canPopToProjectOverview())
        assertFalse(AppStore.isPushedSubPageActive)
        assertFalse(AppStore.navigateBackWithinChatTab())

        val initialBotCount = AppStore.bots.size
        val createdBot = AppStore.createBot("测试巡检 Bot", "自动化检查", "Claude 4.6 Opus")
        assertEquals(initialBotCount + 1, AppStore.bots.size)
        assertNotNull(AppStore.botConversations.firstOrNull { it.botId == createdBot.id })

        AppStore.selectBotSubTab(BotSubTab.CONTACTS)
        assertEquals(BotSubTab.CONTACTS, AppStore.activeBotSubTab)
        AppStore.selectBotSubTab(BotSubTab.MESSAGES)
        assertEquals(BotSubTab.MESSAGES, AppStore.activeBotSubTab)
    }

    @Test
    fun tiboDragPinAndUnpinProtectsCoreTabs() {
        val drawingTile = AppStore.pinnableTiles.first { it.id == "tile_drawing" }
        val pinned = AppStore.pinTileToDock(drawingTile, insertIndex = 1)
        assertTrue(pinned)
        assertEquals("dock_${drawingTile.targetId}", AppStore.dockItems[1].id)
        assertEquals(DockItemKind.PINNED_FEATURE, AppStore.dockItems[1].kind)

        // Core tabs cannot be unpinned
        assertFalse(AppStore.unpinDockItem(AppStore.CORE_CHAT_ID))
        assertFalse(AppStore.unpinDockItem(AppStore.CORE_BOT_ID))
        assertFalse(AppStore.unpinDockItem(AppStore.CORE_PANEL_ID))

        // Custom pinned tab can be unpinned
        assertTrue(AppStore.unpinDockItem("dock_${drawingTile.targetId}"))

        // Mini-program scheme switching
        AppStore.setMiniProgramScheme(MiniProgramScheme.SCHEME_1_BOT_PULL)
        assertEquals(MiniProgramScheme.SCHEME_1_BOT_PULL, AppStore.miniProgramScheme)
        AppStore.setMiniProgramScheme(MiniProgramScheme.SCHEME_2_PANEL_FIXED)
        assertEquals(MiniProgramScheme.SCHEME_2_PANEL_FIXED, AppStore.miniProgramScheme)
        AppStore.setMiniProgramScheme(MiniProgramScheme.DUAL_ACTIVE)

        AppStore.setActiveSessionModelConfig(
            "ChatGPT",
            "GPT-5.4 Pro",
            ReasoningEffort.MAX,
            ModelPermission.FULL_ACCESS,
        )
        assertEquals("ChatGPT", AppStore.activeSession().providerName)
        assertEquals("GPT-5.4 Pro", AppStore.activeSession().modelName)
        assertEquals(ReasoningEffort.MAX, AppStore.activeSession().reasoningEffort)
        assertEquals(ModelPermission.FULL_ACCESS, AppStore.activeSession().permission)
        assertEquals(ModelPermission.FULL_ACCESS, AppStore.currentSessionModelConfig().permission)
        // Per-session overrides must NOT overwrite global system defaults
        assertEquals(ModelPermission.AUTO_EDIT, AppStore.defaultModelPermission)

        AppStore.setDefaultPermission(ModelPermission.FULL_ACCESS)
        val inheritedSess = AppStore.createSession(projectId = null, title = "权限继承测试")
        assertEquals(ModelPermission.FULL_ACCESS, inheritedSess.permission)
        AppStore.setDefaultPermission(ModelPermission.AUTO_EDIT)
        AppStore.setActiveSessionModelConfig(
            "ChatGPT",
            "GPT-5.4 Pro",
            ReasoningEffort.MAX,
            ModelPermission.READ_ONLY,
        )
        assertEquals(ModelPermission.READ_ONLY, AppStore.activeSession().permission)
        assertTrue(AppStore.deleteSession(inheritedSess.id))
        AppStore.setActiveSessionModelConfig(
            "Claude",
            "Claude 4.6 Opus",
            ReasoningEffort.HIGH,
            ModelPermission.AUTO_EDIT,
        )
    }

    @Test
    fun contextWindowAndSessionForkingWorkAccurately() {
        AppStore.selectSession("sess_1")
        AppStore.setActiveSessionModel("Claude 4.6 Opus")
        val baseBreakdown = AppStore.computeContextBreakdown(AppStore.activeSession(), "")
        assertEquals(200_000, baseBreakdown.maxTokens)
        assertEquals("200K", AppStore.formatTokenCount(baseBreakdown.maxTokens))
        assertTrue(baseBreakdown.usedTokens > 0)

        val draftBreakdown = AppStore.computeContextBreakdown(AppStore.activeSession(), "检查当前上下文窗口余量")
        assertTrue(draftBreakdown.draftTokens > 0)
        assertTrue(draftBreakdown.usedTokens >= baseBreakdown.usedTokens)

        AppStore.setActiveSessionModel("Gemini 3.1 Pro")
        assertEquals(1_000_000, AppStore.computeContextBreakdown().maxTokens)
        assertEquals("1M", AppStore.formatTokenCount(1_000_000))

        val saved = AppStore.compactActiveSessionContext()
        assertTrue(saved > 0)
        assertTrue(AppStore.computeContextBreakdown().usedTokens < draftBreakdown.usedTokens)

        val forkedSame = AppStore.forkSessionFromMessage(
            sourceSessionId = "sess_1",
            upToMessageId = "m1",
            targetProjectId = "proj_nexus",
        )
        assertEquals("proj_nexus", forkedSame.projectId)
        assertEquals(1, forkedSame.messages.size)
        assertEquals(forkedSame.id, AppStore.activeSessionId)
        assertNotNull(forkedSame.forkedFromLabel)

        val forkedOther = AppStore.forkSessionFromMessage(
            sourceSessionId = "sess_1",
            upToMessageId = "m2",
            targetProjectId = "proj_t3",
        )
        assertEquals("proj_t3", forkedOther.projectId)
        assertEquals(2, forkedOther.messages.size)
        assertEquals(forkedOther.id, AppStore.activeSessionId)

        val initialProjects = AppStore.projects.size
        val (newProj, forkedNewProj) = AppStore.forkSessionToNewProject(
            sourceSessionId = "sess_1",
            upToMessageId = "m2",
            newProjectName = "fork-lab",
        )
        assertEquals(initialProjects + 1, AppStore.projects.size)
        assertEquals("fork-lab", newProj.name)
        assertEquals(newProj.id, forkedNewProj.projectId)
        assertEquals(2, forkedNewProj.messages.size)
        assertEquals(forkedNewProj.id, AppStore.activeSessionId)
    }

    @Test
    fun sessionAndProjectContextMenuActionsWorkAccurately() {
        AppStore.selectSession("sess_1")
        val targetSess = AppStore.createSession(projectId = null, title = "上下文菜单测试会话")

        // Pin & unpin session
        assertFalse(AppStore.activeSession().isPinned)
        assertTrue(AppStore.toggleSessionPinned(targetSess.id))
        assertTrue(AppStore.activeSession().isPinned)
        assertFalse(AppStore.toggleSessionPinned(targetSess.id))
        assertFalse(AppStore.activeSession().isPinned)

        // Rename session
        assertTrue(AppStore.renameSession(targetSess.id, "重命名后的会话"))
        assertEquals("重命名后的会话", AppStore.activeSession().title)

        // Move standalone session into project and remove back to standalone
        assertTrue(AppStore.moveSessionToProject(targetSess.id, "proj_nexus"))
        assertEquals("proj_nexus", AppStore.activeSession().projectId)
        assertTrue(AppStore.moveSessionToProject(targetSess.id, null))
        assertEquals(null, AppStore.activeSession().projectId)

        // Locked chat cannot be deleted until unlocked
        assertTrue(AppStore.toggleSessionLocked(targetSess.id))
        assertFalse(AppStore.deleteSession(targetSess.id))
        assertFalse(AppStore.toggleSessionLocked(targetSess.id))

        // Archive and restore session
        assertTrue(AppStore.toggleSessionArchived(targetSess.id))
        assertTrue(AppStore.archivedSessions().any { it.id == targetSess.id })
        assertFalse(AppStore.toggleSessionArchived(targetSess.id))
        assertFalse(AppStore.archivedSessions().any { it.id == targetSess.id })

        // Unlocked session deletes cleanly
        assertTrue(AppStore.deleteSession(targetSess.id))
        assertFalse(AppStore.sessions.any { it.id == targetSess.id })

        // Project pin, details update & delete migrates inner sessions safely
        val tempProj = AppStore.createProject("temp-menu-proj")
        val innerSess = AppStore.createSession(projectId = tempProj.id, title = "项目内测试会话")
        assertTrue(AppStore.toggleProjectPinned(tempProj.id))
        assertTrue(AppStore.projects.first { it.id == tempProj.id }.isPinned)
        assertEquals(tempProj.id, AppStore.projects.sortedByDescending { it.isPinned }.first().id)

        AppStore.updateProjectDetails(tempProj.id, "renamed-menu-proj", "更新后的项目说明")
        val updatedProj = AppStore.projects.first { it.id == tempProj.id }
        assertEquals("renamed-menu-proj", updatedProj.name)
        assertEquals("更新后的项目说明", updatedProj.subtitle)

        AppStore.updateProjectDetails(tempProj.id, "renamed-menu-proj", "")
        assertEquals("", AppStore.projects.first { it.id == tempProj.id }.subtitle)

        assertTrue(AppStore.deleteProject(tempProj.id))
        assertFalse(AppStore.projects.any { it.id == tempProj.id })
        assertEquals(null, AppStore.sessions.first { it.id == innerSess.id }.projectId)

        // Standalone sessions keep pinned items first in-place
        val sortedStandalone = AppStore.sessions.filter { it.projectId == null && !it.isArchived }
            .sortedByDescending { it.isPinned }
        assertTrue(sortedStandalone.first().isPinned)
    }

    @Test
    fun projectsHubAndScheduledTasksFlowWorksAccurately() {
        // Navigating Chat -> ProjectsHub -> ProjectOverview -> Chat -> Back stack unwinds cleanly
        AppStore.selectSession("sess_1")
        assertEquals(ChatSubPage.CHAT, AppStore.chatSubPage)

        AppStore.openProjectsHub()
        assertEquals(ChatSubPage.PROJECTS_HUB, AppStore.chatSubPage)
        assertTrue(AppStore.canPopWithinChatTab())

        AppStore.openProjectOverview("proj_nexus")
        assertEquals(ChatSubPage.PROJECT_OVERVIEW, AppStore.chatSubPage)
        assertEquals("proj_nexus", AppStore.viewingProjectId)
        assertTrue(AppStore.returnToProjectsHubOnBack)
        assertTrue(AppStore.canPopWithinChatTab())

        val createdChat = AppStore.startNewChatInProject("proj_nexus", "在总览内新建对话")
        assertNotNull(createdChat)
        assertEquals(ChatSubPage.CHAT, AppStore.chatSubPage)
        assertTrue(AppStore.canPopToProjectOverview())

        // Back 1: Chat -> ProjectOverview
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(ChatSubPage.PROJECT_OVERVIEW, AppStore.chatSubPage)
        assertEquals("proj_nexus", AppStore.viewingProjectId)

        // Back 2: ProjectOverview -> ProjectsHub
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(ChatSubPage.PROJECTS_HUB, AppStore.chatSubPage)

        // Back 3: ProjectsHub -> exits pushed stack to Root Standalone Chat (leaving drawer state intact)
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(ChatSubPage.CHAT, AppStore.chatSubPage)
        assertFalse(AppStore.isPushedSubPageActive)
        assertTrue(AppStore.lastExitWasBack)

        // openOrReuseBlankStandaloneSession reuses existing blank standalone session
        val blank1 = AppStore.openOrReuseBlankStandaloneSession()
        val countBeforeReuse = AppStore.sessions.size
        val blank2 = AppStore.openOrReuseBlankStandaloneSession()
        assertEquals(blank1.id, blank2.id)
        assertEquals(countBeforeReuse, AppStore.sessions.size)

        // Scheduled tasks CRUD, session binding, instant in-session execution & cleanup
        AppStore.openScheduledTasks()
        assertEquals(ChatSubPage.SCHEDULED_TASKS, AppStore.chatSubPage)
        assertTrue(AppStore.canPopWithinChatTab())

        val initialTaskCount = AppStore.scheduledTasks.size
        val sess1MsgsBefore = AppStore.sessions.first { it.id == "sess_1" }.messages.size
        val boundTask = AppStore.createScheduledTask(
            title = "每日构建巡检",
            prompt = "检查构建与测试状态并汇总",
            cadence = TaskRepeatCadence.DAILY,
            timeLabel = "09:00",
            targetSessionId = "sess_1",
        )
        assertEquals(initialTaskCount + 1, AppStore.scheduledTasks.size)
        assertEquals("sess_1", boundTask.sessionId)
        assertTrue(AppStore.scheduledTasksForSession("sess_1").any { it.id == boundTask.id })
        assertTrue(boundTask.isEnabled)

        assertFalse(AppStore.toggleScheduledTask(boundTask.id))
        assertEquals("已暂停", AppStore.scheduledTasks.first { it.id == boundTask.id }.nextRunLabel)
        assertTrue(AppStore.toggleScheduledTask(boundTask.id))

        assertTrue(
            AppStore.updateScheduledTask(
                taskId = boundTask.id,
                title = "工作日构建巡检",
                prompt = "汇总工作日关键提交与单元测试结果",
                cadence = TaskRepeatCadence.WEEKDAYS,
                timeLabel = "09:30",
                targetSessionId = "sess_1",
            ),
        )
        assertEquals("工作日构建巡检", AppStore.scheduledTasks.first { it.id == boundTask.id }.title)

        // Running the task appends directly into bound session "sess_1"
        val executedSess = AppStore.runScheduledTaskNow(boundTask.id)
        assertNotNull(executedSess)
        assertEquals("sess_1", executedSess!!.id)
        assertEquals(ChatSubPage.CHAT, AppStore.chatSubPage)
        assertEquals("sess_1", AppStore.activeSessionId)
        assertEquals(sess1MsgsBefore + 2, executedSess.messages.size)

        // Auto-created dedicated session binding (targetSessionId = null) pauses if deleted
        val dedicatedTask = AppStore.createScheduledTask(
            title = "独立自动周报",
            prompt = "整理本周产出",
            cadence = TaskRepeatCadence.WEEKLY,
            timeLabel = "18:00",
            targetSessionId = null,
        )
        assertNotNull(AppStore.boundSessionForTask(dedicatedTask))
        assertTrue(AppStore.deleteSession(dedicatedTask.sessionId))
        val pausedAfterDelete = AppStore.scheduledTasks.first { it.id == dedicatedTask.id }
        assertFalse(pausedAfterDelete.isEnabled)
        assertEquals("原对话已删除", pausedAfterDelete.nextRunLabel)

        // Setting a scheduled task directly inside any chat session auto-categorizes it into 定时任务
        AppStore.selectSession("sess_1")
        AppStore.sendChatMessage("每天早上 08:30 汇总核心架构进展")
        val autoTask = AppStore.scheduledTasks.first()
        assertEquals("sess_1", autoTask.sessionId)
        assertEquals(TaskRepeatCadence.DAILY, autoTask.cadence)
        assertEquals("08:30", autoTask.timeLabel)
        assertTrue(autoTask.isEnabled)
        assertTrue(AppStore.deleteScheduledTask(autoTask.id))

        assertTrue(AppStore.deleteScheduledTask(dedicatedTask.id))
        assertTrue(AppStore.deleteScheduledTask(boundTask.id))
        assertEquals(initialTaskCount, AppStore.scheduledTasks.size)
    }

    @Test
    fun workspaceCategorizedSearchWorksAccurately() {
        assertEquals(
            listOf("全部", "聊天", "Bot", "图像", "文档", "项目", "任务", "小程序", "工具"),
            SearchCategory.entries.map { it.label }
        )

        // Empty query returns matching items for each selected category
        val allResult = AppStore.searchWorkspace("", SearchCategory.ALL)
        assertTrue(allResult.projects.isNotEmpty())
        assertTrue(allResult.scheduledTasks.isNotEmpty())
        assertTrue(allResult.sessions.isNotEmpty())
        assertTrue(allResult.bots.isNotEmpty())
        assertTrue(allResult.miniPrograms.isNotEmpty())
        assertTrue(allResult.tools.isNotEmpty())

        val projectsOnly = AppStore.searchWorkspace("", SearchCategory.PROJECTS)
        assertTrue(projectsOnly.projects.isNotEmpty())
        assertTrue(projectsOnly.scheduledTasks.isEmpty())
        assertTrue(projectsOnly.sessions.isEmpty())
        assertTrue(projectsOnly.tools.isEmpty())

        val tasksOnly = AppStore.searchWorkspace("", SearchCategory.TASKS)
        assertTrue(tasksOnly.projects.isEmpty())
        assertTrue(tasksOnly.scheduledTasks.isNotEmpty())
        assertTrue(tasksOnly.sessions.isEmpty())
        assertTrue(tasksOnly.miniPrograms.isEmpty())

        val miniAppsOnly = AppStore.searchWorkspace("", SearchCategory.MINI_PROGRAMS)
        assertTrue(miniAppsOnly.miniPrograms.isNotEmpty())
        assertTrue(miniAppsOnly.scheduledTasks.isEmpty())
        assertTrue(miniAppsOnly.tools.isEmpty())

        // Tools must strictly exclude the 4 dedicated-tab targets (no logical overlap)
        val toolsOnly = AppStore.searchWorkspace("", SearchCategory.TOOLS)
        val studioTargetIds = toolsOnly.tools.mapNotNull { it.tile?.targetId }.toSet()
        assertFalse("feat_projects" in studioTargetIds)
        assertFalse("feat_chief" in studioTargetIds)
        assertFalse("feat_scheduled_tasks" in studioTargetIds)
        assertFalse("feat_miniprograms" in studioTargetIds)
        assertTrue("feat_drawing" in studioTargetIds)
        assertTrue(toolsOnly.tools.any { it.kind == SearchToolKind.PLUGIN })

        // Query filtering works inside each category
        val filteredTask = AppStore.searchWorkspace("简报", SearchCategory.TASKS)
        assertTrue(filteredTask.scheduledTasks.any { it.title.contains("简报") })
        assertTrue(filteredTask.projects.isEmpty())

        val filteredProject = AppStore.searchWorkspace("new-app-ai", SearchCategory.PROJECTS)
        assertTrue(filteredProject.projects.any { it.name.contains("new-app-ai", ignoreCase = true) })
        assertTrue(filteredProject.scheduledTasks.isEmpty())

        // Pinyin initials matching works (e.g. mlz -> 幕僚长 -> MLZ)
        assertTrue(PinyinIndexer.initialsKey("幕僚长").contains("MLZ"))
        val pinyinBot = AppStore.searchWorkspace("mlz", SearchCategory.BOTS)
        assertTrue(pinyinBot.bots.any { it.name.contains("幕僚长") })

        // Studio artwork + chat image attachment deduplication (prefers AI 绘画 metadata)
        val savedArtworks = AppStore.studioArtworks.toList()
        val savedSessions = AppStore.sessions.toList()
        val savedConvs = AppStore.botConversations.toList()
        try {
            val sharedRemote = "/v1/attachments/test_cyber_cat_dedup.png"
            AppStore.recordStudioArtworkLocal(
                StudioArtwork(
                    id = "art_test_dedup",
                    prompt = "赛博朋克雨夜猫测试",
                    style = "电影感",
                    ratio = "16:9",
                    fileName = "test_cyber_cat_dedup.png",
                    downloadPath = sharedRemote,
                    createdAtMs = 99_999_000L
                )
            )
            AppStore.sessions.add(
                0,
                ChatSession(
                    id = "sess_search_test_media",
                    title = "媒体与文档检索测试",
                    projectId = null,
                    groupLabel = "今天",
                    modelName = "Claude 4.6 Opus",
                    updatedAt = "刚刚",
                    messages = mutableListOf(
                        ChatMessage(
                            id = "msg_search_media_1",
                            isUser = true,
                            text = "附件包含雨夜猫图片和架构白皮书",
                            timestamp = "刚刚",
                            attachments = listOf(
                                ComposerAttachment(
                                    id = "att_img_dup",
                                    kind = AttachmentKind.IMAGE,
                                    name = "test_cyber_cat_dedup.png",
                                    remotePath = sharedRemote
                                ),
                                ComposerAttachment(
                                    id = "att_doc_pdf",
                                    kind = AttachmentKind.FILE,
                                    name = "milo_architecture_spec.pdf",
                                    mimeType = "application/pdf"
                                )
                            ),
                            runDiffCard = BotRunDiffCard(
                                summary = "search engine update",
                                files = listOf(
                                    BotDiffFile(
                                        path = "app/src/GlobalSearchEngine.kt",
                                        additions = 42,
                                        deletions = 5,
                                        diffSnippet = "+fun searchWorkspace()"
                                    )
                                )
                            )
                        )
                    )
                )
            )
            val conv = AppStore.botConversations.first()
            val topicCopy = conv.topics.toMutableList()
            topicCopy.add(
                BotGroupTopic(
                    id = "topic_search_test",
                    title = "量子压测专题",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bubble_topic_hit",
                            isFromUser = false,
                            text = "量子压测吞吐达到 9980 QPS",
                            timestamp = "刚刚",
                            createdAtMs = 88_888_000L
                        )
                    )
                )
            )
            val sideCopy = conv.sideChats.toMutableList()
            sideCopy.add(
                BotSideChat(
                    id = "side_search_test",
                    title = "私密复盘分支",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bubble_side_hit",
                            isFromUser = false,
                            text = "私密复盘记录：零回归通过",
                            timestamp = "刚刚",
                            createdAtMs = 88_889_000L
                        )
                    )
                )
            )
            AppStore.botConversations[0] = conv.copy(topics = topicCopy, sideChats = sideCopy)

            val imgHits = AppStore.searchWorkspace("雨夜猫", SearchCategory.IMAGES)
            assertEquals(1, imgHits.images.size)
            assertEquals(SearchImageSource.STUDIO_ARTWORK, imgHits.images.first().source)

            val imgConvOnly = AppStore.searchWorkspace(
                "雨夜猫",
                SearchCategory.IMAGES,
                SearchFilterOptions(imageScope = SearchImageScopeFilter.CONVERSATION_ONLY)
            )
            assertEquals(1, imgConvOnly.images.size)
            assertEquals(SearchImageSource.CHAT_ATTACHMENT, imgConvOnly.images.first().source)

            val docPdf = AppStore.searchWorkspace("milo_architecture_spec.pdf", SearchCategory.DOCUMENTS)
            assertEquals(1, docPdf.documents.size)
            assertEquals("PDF", docPdf.documents.first().extensionBadge)

            val docDiff = AppStore.searchWorkspace("GlobalSearchEngine.kt", SearchCategory.DOCUMENTS)
            assertEquals(1, docDiff.documents.size)

            val botTopicHit = AppStore.searchWorkspace("9980 QPS", SearchCategory.BOTS)
            assertTrue(botTopicHit.botMessages.any { it.topicId == "topic_search_test" && it.bubbleId == "bubble_topic_hit" })

            val botSideHit = AppStore.searchWorkspace("零回归通过", SearchCategory.BOTS)
            assertTrue(botSideHit.botMessages.any { it.sideChatId == "side_search_test" && it.bubbleId == "bubble_side_hit" })

            val botContactsOnly = AppStore.searchWorkspace(
                "9980 QPS",
                SearchCategory.BOTS,
                SearchFilterOptions(botScope = SearchBotScopeFilter.CONTACTS_ONLY)
            )
            assertTrue(botContactsOnly.botMessages.isEmpty())

            val toolStudiosOnly = AppStore.searchWorkspace(
                "",
                SearchCategory.TOOLS,
                SearchFilterOptions(toolScope = SearchToolScopeFilter.STUDIOS_ONLY)
            )
            assertTrue(toolStudiosOnly.tools.all { it.kind == SearchToolKind.STUDIO })

            // Recent searches dedup & cap
            AppStore.clearRecentSearches()
            repeat(10) { i -> AppStore.recordRecentSearch("query_$i") }
            assertEquals(8, AppStore.recentSearches.size)
            assertEquals("query_9", AppStore.recentSearches.first())
            AppStore.recordRecentSearch("QUERY_5")
            assertEquals("QUERY_5", AppStore.recentSearches.first())
            assertEquals(8, AppStore.recentSearches.size)
            AppStore.removeRecentSearch("query_5")
            assertFalse(AppStore.recentSearches.any { it.equals("query_5", ignoreCase = true) })
            AppStore.clearRecentSearches()
            assertTrue(AppStore.recentSearches.isEmpty())

            // Drawing studio prompt handoff
            AppStore.openDrawingStudioWithPrompt("极简瓷白建筑")
            assertEquals("极简瓷白建筑", AppStore.consumePendingDrawingPrompt())
            assertEquals(null, AppStore.consumePendingDrawingPrompt())
        } finally {
            AppStore.studioArtworks.clear()
            AppStore.studioArtworks.addAll(savedArtworks)
            AppStore.sessions.clear()
            AppStore.sessions.addAll(savedSessions)
            AppStore.botConversations.clear()
            AppStore.botConversations.addAll(savedConvs)
        }

        // Source-level invariants: Panel minimalist search pill & Drawer unified global search
        val repoRoot = java.io.File(System.getProperty("user.dir") ?: ".").let { cwd ->
            if (java.io.File(cwd, "src/main/java").exists()) cwd else java.io.File(cwd, "app")
        }
        val panelSrc = java.io.File(repoRoot, "src/main/java/com/nexusai/app/ui/panel/PanelTabView.kt").readText()
        assertTrue(panelSrc.contains("L(\"搜索\", \"Search\")"))
        assertTrue(panelSrc.contains("onOpenGlobalSearch"))

        val drawerSrc = java.io.File(repoRoot, "src/main/java/com/nexusai/app/ui/chat/SessionDrawerView.kt").readText()
        assertTrue(drawerSrc.contains("onOpenGlobalSearch"))
        assertFalse(drawerSrc.contains("searchHeaderContainer"))

        // Connected devices list and signOutOtherDevices preserve current device
        val savedDevices = AppStore.connectedDevices.toList()
        assertTrue(savedDevices.any { it.isCurrent })
        if (savedDevices.size > 1) {
            val removed = AppStore.signOutOtherDevices()
            assertEquals(savedDevices.size - 1, removed)
            assertEquals(1, AppStore.connectedDevices.size)
            assertTrue(AppStore.connectedDevices.first().isCurrent)
            AppStore.connectedDevices.clear()
            AppStore.connectedDevices.addAll(savedDevices)
        }
    }

    @Test
    fun providerSpecificModelCapabilitiesAndEffortHapticsWork() {
        assertEquals(listOf("Claude", "ChatGPT", "Antigravity", "DeepSeek"), AppStore.providers)

        // Product-specific model capabilities & Fast mode availability
        val opus = AppStore.modelOptionFor("Claude", "Claude 4.6 Opus")!!
        assertTrue(opus.supportsFastMode)
        assertEquals(listOf("低", "中", "高", "最高"), opus.supportedEfforts.map { it.labelForProvider("Claude") })

        val gpt54 = AppStore.modelOptionFor("ChatGPT", "GPT-5.4")!!
        assertTrue(gpt54.supportsFastMode)
        assertEquals("超高", ReasoningEffort.XHIGH.labelForProvider("ChatGPT"))
        assertEquals("最高", ReasoningEffort.MAX.labelForProvider("Claude"))
        assertEquals("极限", ReasoningEffort.ULTRA.labelForProvider("Antigravity"))

        val neon = AppStore.modelOptionFor("Antigravity", "Gemini 4 Neon")!!
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            neon.supportedEfforts,
        )
        assertEquals(ReasoningEffort.HIGH, neon.defaultEffort)

        val orchestrator = AppStore.modelOptionFor("Antigravity", "Orchestrator (Carbon)")!!
        assertTrue(orchestrator.supportedEfforts.isEmpty())
        assertEquals(ReasoningEffort.NONE, AppStore.coerceEffortForModel("Antigravity", "Orchestrator (Carbon)", ReasoningEffort.HIGH))
        assertEquals("", AppStore.formattedEffortLabel("Antigravity", "Orchestrator (Carbon)", ReasoningEffort.HIGH))

        val decodedOrch = com.nexusai.app.runtime.MiloWireCodec.decodeModelOption(
            org.json.JSONObject(
                """{"provider":"Antigravity","slug":"gemini-pro-orchestrator","name":"Orchestrator (Carbon)","tag":"多智能体编排","contextWindowTokens":1000000,"supportedEfforts":[],"defaultEffort":"NONE"}""",
            ),
        )
        assertTrue(decodedOrch.supportedEfforts.isEmpty())
        assertEquals(ReasoningEffort.NONE, decodedOrch.defaultEffort)

        val decodedNeon = com.nexusai.app.runtime.MiloWireCodec.decodeModelOption(
            org.json.JSONObject(
                """{"provider":"Antigravity","slug":"gemini-4-neon","name":"Gemini 4 Neon","tag":"旗舰推理","contextWindowTokens":1000000,"supportedEfforts":["LOW","MEDIUM","HIGH","XHIGH"],"defaultEffort":"HIGH"}""",
            ),
        )
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            decodedNeon.supportedEfforts,
        )

        // Regression for 11425.jpg: poisoned empty supportedEfforts on Gemini 4 Carbon (or any tunable model)
        // must heal to canonical efforts and never render as adaptive-only emptyList()
        val decodedPoisonedCarbon = com.nexusai.app.runtime.MiloWireCodec.decodeModelOption(
            org.json.JSONObject(
                """{"provider":"Antigravity","slug":"gemini-4-carbon","name":"Gemini 4 Carbon","tag":"AGY CLI","contextWindowTokens":1000000,"supportedEfforts":[],"defaultEffort":"NONE"}""",
            ),
        )
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            decodedPoisonedCarbon.supportedEfforts,
        )
        assertEquals(ReasoningEffort.HIGH, decodedPoisonedCarbon.defaultEffort)
        assertEquals(
            ReasoningEffort.HIGH,
            AppStore.coerceEffortForModel("Antigravity", "Gemini 4 Carbon", ReasoningEffort.NONE),
        )
        val decodedOrchWithLiveTiers = com.nexusai.app.runtime.MiloWireCodec.decodeModelOption(
            org.json.JSONObject(
                """{"provider":"Antigravity","slug":"gemini-pro-orchestrator-neon","name":"Orchestrator (Neon)","tag":"多智能体编排","contextWindowTokens":1000000,"supportedEfforts":["LOW","MEDIUM","HIGH","XHIGH"],"defaultEffort":"HIGH"}""",
            ),
        )
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            decodedOrchWithLiveTiers.supportedEfforts,
        )
        val decodedOpenCodeNoEffort = com.nexusai.app.runtime.MiloWireCodec.decodeModelOption(
            org.json.JSONObject(
                """{"provider":"OpenCode","slug":"opencode/big-pickle","name":"Big Pickle","tag":"OpenCode","contextWindowTokens":200000,"supportedEfforts":[],"defaultEffort":"NONE"}""",
            ),
        )
        assertTrue(decodedOpenCodeNoEffort.supportedEfforts.isEmpty())
        assertEquals(ReasoningEffort.NONE, decodedOpenCodeNoEffort.defaultEffort)

        val decodedClaudeFable = com.nexusai.app.runtime.MiloWireCodec.decodeModelOption(
            org.json.JSONObject(
                """{"provider":"Claude","slug":"claude-fable-5-2","name":"Claude Fable 5.2","tag":"支持极速","contextWindowTokens":1000000,"supportedEfforts":["LOW","MEDIUM","HIGH","XHIGH","MAX"],"defaultEffort":"HIGH","supportsFastMode":true}""",
            ),
        )
        assertEquals(1_000_000, decodedClaudeFable.contextWindowTokens)
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH, ReasoningEffort.MAX),
            decodedClaudeFable.supportedEfforts,
        )
        assertTrue(decodedClaudeFable.supportsFastMode)
        assertEquals("提供商与用量", com.nexusai.app.model.SettingsRoute.SUBSCRIPTIONS.title)

        assertEquals(
            ReasoningEffort.MEDIUM,
            AppStore.resolveEffortForModelSwitch(
                providerName = "Antigravity",
                modelName = "Gemini 4 Hydrogen",
                fromProvider = "Antigravity",
                fromModel = "Gemini 4 Neon",
                currentEffort = ReasoningEffort.XHIGH,
            ),
        )
        assertEquals(
            ReasoningEffort.NONE,
            AppStore.resolveEffortForModelSwitch(
                providerName = "Antigravity",
                modelName = "Orchestrator (Carbon)",
                fromProvider = "Antigravity",
                fromModel = "Gemini 4 Neon",
                currentEffort = ReasoningEffort.XHIGH,
            ),
        )
        assertEquals(
            ReasoningEffort.XHIGH,
            AppStore.resolveEffortForModelSwitch(
                providerName = "Antigravity",
                modelName = "Gemini 4 Neon",
                fromProvider = "Antigravity",
                fromModel = "Gemini 4 Neon",
                currentEffort = ReasoningEffort.XHIGH,
            ),
        )
        assertEquals("Gemini 4 Neon" to ReasoningEffort.LOW, AppStore.normalizeLegacyModelName("Antigravity", "Gemini 4 Neon (Low)"))

        val o3Pro = AppStore.modelOptionFor("ChatGPT", "o3-pro")!!
        assertFalse(o3Pro.supportsFastMode)

        val geminiFlash = AppStore.modelOptionFor("Antigravity", "Gemini 3.1 Flash")!!
        assertTrue(ReasoningEffort.MINIMAL in geminiFlash.supportedEfforts)
        assertFalse(geminiFlash.supportsFastMode)

        // Enabling Fast + MAX on GPT-5.4, then switching to Haiku coerces effort & disables Fast mode
        AppStore.selectSession("sess_1")
        AppStore.setActiveSessionModelConfig(
            providerName = "Antigravity",
            modelName = "Orchestrator (Carbon)",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.AUTO_EDIT,
        )
        var cfg = AppStore.currentSessionModelConfig("sess_1")
        assertEquals(ReasoningEffort.NONE, cfg.reasoningEffort)
        assertEquals("Orchestrator (Carbon)", AppStore.composerModelTriggerText(cfg))

        AppStore.setActiveSessionModelConfig(
            providerName = "ChatGPT",
            modelName = "GPT-5.4",
            effort = ReasoningEffort.MAX,
            permission = ModelPermission.FULL_ACCESS,
            fastMode = true,
        )
        cfg = AppStore.currentSessionModelConfig("sess_1")
        assertEquals(ReasoningEffort.MAX, cfg.reasoningEffort)
        assertEquals("GPT-5.4 · 最高", AppStore.composerModelTriggerText(cfg))
        assertTrue(cfg.fastMode)

        AppStore.setActiveSessionModel("Claude 4.5 Haiku")
        cfg = AppStore.currentSessionModelConfig("sess_1")
        assertEquals("Claude", cfg.providerName)
        assertEquals(ReasoningEffort.MEDIUM, cfg.reasoningEffort)
        assertFalse(cfg.fastMode)
        assertEquals(ModelPermission.FULL_ACCESS, cfg.permission)

        // Thinking effort levels have strictly ascending haptic intensity
        val specs = ReasoningEffort.entries.sortedBy { it.levelIndex }.map { HapticsEngine.effortIntensitySpec(it) }
        for (i in 1 until specs.size) {
            assertTrue(specs[i].primitiveScale > specs[i - 1].primitiveScale)
            assertTrue(specs[i].durationMs > specs[i - 1].durationMs)
            assertTrue(specs[i].amplitude > specs[i - 1].amplitude)
        }

        // Restore clean session defaults
        AppStore.setActiveSessionModelConfig(
            providerName = "Claude",
            modelName = "Claude 4.6 Opus",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.AUTO_EDIT,
            fastMode = false,
        )
    }

    @Test
    fun composerPlusMenuPlanModeAndAttachmentsWork() {
        AppStore.selectSession("sess_1")
        AppStore.setSessionPlanMode(false, targetSessionId = "sess_1")
        assertFalse(AppStore.currentSessionModelConfig("sess_1").planMode)

        // Toggling Plan Mode updates session & default inheritance
        assertTrue(AppStore.toggleSessionPlanMode("sess_1"))
        assertTrue(AppStore.currentSessionModelConfig("sess_1").planMode)
        val inheritedPlanSess = AppStore.createSession(projectId = null, title = "计划继承测试")
        assertTrue(inheritedPlanSess.planMode)

        // Sending attachments + prompt in Plan Mode persists attachments & plan-step reply
        val sampleAttachments = listOf(
            ComposerAttachment("att_1", AttachmentKind.IMAGE, "layout_preview.png"),
            ComposerAttachment("att_2", AttachmentKind.FILE, "architecture_spec.md"),
            ComposerAttachment("att_3", AttachmentKind.CAMERA_PHOTO, "拍照_012500.jpg"),
        )
        val beforeCount = inheritedPlanSess.messages.size
        AppStore.sendChatMessage("拆分模块并生成执行计划", sampleAttachments)
        assertEquals(beforeCount + 2, inheritedPlanSess.messages.size)
        val userMsg = inheritedPlanSess.messages[inheritedPlanSess.messages.size - 2]
        val assistantMsg = inheritedPlanSess.messages.last()
        assertEquals(3, userMsg.attachments.size)
        assertEquals(AttachmentKind.CAMERA_PHOTO, userMsg.attachments[2].kind)
        assertTrue(assistantMsg.text.contains("计划模式"))
        assertTrue(assistantMsg.text.contains("layout_preview.png"))
        assertTrue(assistantMsg.modelTag?.contains("计划") == true)

        // Attachments-only message (empty text) still creates valid user + assistant exchange & derives title
        val attachOnlySess = AppStore.createSession(projectId = null)
        AppStore.sendChatMessage("", listOf(ComposerAttachment("att_only", AttachmentKind.FILE, "design_tokens.json")))
        assertEquals(2, attachOnlySess.messages.size)
        assertEquals("design_tokens.json", AppStore.activeSession().title)

        // Cleanup state
        AppStore.setSessionPlanMode(false, targetSessionId = "sess_1")
        AppStore.deleteSession(inheritedPlanSess.id)
        AppStore.deleteSession(attachOnlySess.id)
        AppStore.selectSession("sess_1")
    }

    @Test
    fun slashCommandMatchingAndExecutionWorkAccurately() {
        // Empty "/" lists all commands; prefixes & Chinese titles filter accurately; space hides palette
        val allCmds = AppStore.matchSlashCommands("/")
        assertEquals(SlashCommandId.entries.size, allCmds.size)

        val planMatched = AppStore.matchSlashCommands("/pl")
        assertEquals(SlashCommandId.PLAN, planMatched.first())

        val chineseMatched = AppStore.matchSlashCommands("/压缩")
        assertTrue(SlashCommandId.COMPACT in chineseMatched)

        assertTrue(AppStore.matchSlashCommands("/plan 需要分解任务").isEmpty())
        assertTrue(AppStore.matchSlashCommands("普通消息 /plan").isEmpty())

        // Execute slash commands against active session
        AppStore.selectSession("sess_1")
        AppStore.setSessionPlanMode(false, targetSessionId = "sess_1")

        // /plan toggles Plan Mode ON, then OFF
        val planOn = AppStore.executeSlashCommand("/plan", targetSessionId = "sess_1", viewingProjectOverride = null)!!
        assertEquals(SlashCommandId.PLAN, planOn.commandId)
        assertTrue(AppStore.currentSessionModelConfig("sess_1").planMode)

        val planOff = AppStore.executeSlashCommand("/plan", targetSessionId = "sess_1", viewingProjectOverride = null)!!
        assertEquals(SlashCommandId.PLAN, planOff.commandId)
        assertFalse(AppStore.currentSessionModelConfig("sess_1").planMode)

        // /model switches model directly when argument matches
        val modelOutcome = AppStore.executeSlashCommand("/model Gemini 3.1 Flash", targetSessionId = "sess_1", viewingProjectOverride = null)!!
        assertEquals(SlashCommandId.MODEL, modelOutcome.commandId)
        assertEquals("Gemini 3.1 Flash", AppStore.currentSessionModelConfig("sess_1").modelName)

        // /fast toggles Fast mode (and reports unsupported on Gemini 3.1 Flash, works on Claude 4.6 Opus)
        val fastUnsupported = AppStore.executeSlashCommand("/fast", targetSessionId = "sess_1", viewingProjectOverride = null)!!
        assertTrue(fastUnsupported.feedback?.contains("不支持") == true)

        AppStore.executeSlashCommand("/model Claude 4.6 Opus", targetSessionId = "sess_1", viewingProjectOverride = null)
        val fastOn = AppStore.executeSlashCommand("/fast", targetSessionId = "sess_1", viewingProjectOverride = null)!!
        assertTrue(AppStore.currentSessionModelConfig("sess_1").fastMode)
        assertEquals("已开启 Fast 模式", fastOn.feedback)

        // /plan <goal> enables Plan Mode and immediately sends message
        val tempSess = AppStore.createSession(projectId = null, title = "Slash测试")
        val beforeMsgs = tempSess.messages.size
        AppStore.executeSlashCommand("/plan 整理发布检查清单", targetSessionId = tempSess.id, viewingProjectOverride = null)
        assertEquals(beforeMsgs + 2, tempSess.messages.size)
        assertTrue(tempSess.messages.last().text.contains("计划模式"))

        // /compact releases tokens on non-empty session
        val compactOutcome = AppStore.executeSlashCommand("/compact", targetSessionId = tempSess.id, viewingProjectOverride = null)!!
        assertTrue(compactOutcome.feedback?.contains("已压缩上下文") == true)

        // /fork creates a forked session and /clear empties its messages
        val forkedOutcome = AppStore.executeSlashCommand("/fork", targetSessionId = tempSess.id, viewingProjectOverride = null)!!
        assertEquals(SlashCommandId.FORK, forkedOutcome.commandId)
        val forkedId = AppStore.activeSessionId
        assertTrue(forkedId != tempSess.id)

        val clearOutcome = AppStore.executeSlashCommand("/clear", targetSessionId = forkedId, viewingProjectOverride = null)!!
        assertEquals("已清空当前对话", clearOutcome.feedback)
        assertTrue(AppStore.sessions.first { it.id == forkedId }.messages.isEmpty())

        // /new opens blank standalone session
        val newOutcome = AppStore.executeSlashCommand("/new", targetSessionId = forkedId, viewingProjectOverride = null)!!
        assertEquals(SlashCommandId.NEW, newOutcome.commandId)
        val blankNewId = AppStore.activeSessionId
        if (blankNewId != tempSess.id &&
            blankNewId != forkedId &&
            blankNewId != "sess_home" &&
            AppStore.sessions.first { it.id == blankNewId }.messages.isEmpty()
        ) {
            AppStore.deleteSession(blankNewId)
        }

        // Cleanup & restore defaults
        AppStore.deleteSession(forkedId)
        AppStore.deleteSession(tempSess.id)
        AppStore.selectSession("sess_1")
        AppStore.setActiveSessionModelConfig(
            providerName = "Claude",
            modelName = "Claude 4.6 Opus",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.AUTO_EDIT,
            fastMode = false,
            planMode = false,
        )
    }

    @Test
    fun settingsHostSubscriptionsAndMarkdownTokenizerWorkAccurately() {
        // 1. Multi-level settings navigation (Level 1 -> Level 2 -> Level 3) & Predictive Back stack
        AppStore.openSettings()
        assertEquals(ChatSubPage.SETTINGS, AppStore.chatSubPage)
        assertEquals(SettingsRoute.ROOT, AppStore.settingsRoute)
        assertEquals(0, AppStore.settingsRoute.depth)
        assertTrue(AppStore.isPushedSubPageActive)
        assertTrue(AppStore.willPopExitPushedStack())

        AppStore.openSettingsRoute(SettingsRoute.EXECUTION)
        assertEquals(SettingsRoute.EXECUTION, AppStore.settingsRoute)
        assertEquals(1, AppStore.settingsRoute.depth)
        assertFalse(AppStore.willPopExitPushedStack())

        AppStore.openSettingsRoute(SettingsRoute.DEFAULT_MODEL)
        assertEquals(SettingsRoute.DEFAULT_MODEL, AppStore.settingsRoute)
        assertEquals(2, AppStore.settingsRoute.depth)
        assertFalse(AppStore.willPopExitPushedStack())

        val prevProvider = AppStore.defaultProviderName
        val prevModel = AppStore.defaultModelName
        val prevEffort = AppStore.defaultReasoningEffort
        val prevFast = AppStore.defaultFastMode
        AppStore.setDefaultModelSelection("ChatGPT", "GPT-5.4 Pro", ReasoningEffort.MAX, fastMode = true)
        assertEquals("ChatGPT", AppStore.defaultProviderName)
        assertEquals("GPT-5.4 Pro", AppStore.defaultModelName)
        assertEquals(ReasoningEffort.MAX, AppStore.defaultReasoningEffort)
        assertTrue(AppStore.defaultFastMode)

        // Pop 3 levels sequentially back to root chat
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(ChatSubPage.SETTINGS, AppStore.chatSubPage)
        assertEquals(SettingsRoute.EXECUTION, AppStore.settingsRoute)
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(ChatSubPage.SETTINGS, AppStore.chatSubPage)
        assertEquals(SettingsRoute.ROOT, AppStore.settingsRoute)
        assertTrue(AppStore.willPopExitPushedStack())
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(ChatSubPage.CHAT, AppStore.chatSubPage)
        assertTrue(AppStore.lastExitWasBack)

        // Deep link to Level-3 archived sessions and pop sequentially back to chat
        AppStore.openSettings(SettingsRoute.ARCHIVED_SESSIONS)
        assertEquals(ChatSubPage.SETTINGS, AppStore.chatSubPage)
        assertEquals(SettingsRoute.ARCHIVED_SESSIONS, AppStore.settingsRoute)
        assertEquals(2, AppStore.settingsRoute.depth)
        assertFalse(AppStore.willPopExitPushedStack())
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(SettingsRoute.DATA_STORAGE, AppStore.settingsRoute)
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(SettingsRoute.ROOT, AppStore.settingsRoute)
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(ChatSubPage.CHAT, AppStore.chatSubPage)

        // 2. Host device switching, pairing & CLI subscription passthrough
        assertEquals("连接电脑", SettingsRoute.HOSTS.title)
        val savedHosts = AppStore.connectedDevices.toList()
        assertEquals(listOf("My-Mac", "Dev-Server", "Home-NAS"), savedHosts.map { it.name })
        assertEquals(listOf("6ms", "18ms", "34ms"), savedHosts.map { it.statusLabel })
        assertEquals(HostOsKind.MACOS, savedHosts[0].osKind)
        assertEquals(HostOsKind.LINUX, savedHosts[1].osKind)

        assertTrue(AppStore.selectHostDevice("dev_ubuntu_dev"))
        assertEquals("dev_ubuntu_dev", AppStore.connectedDevices.first { it.isCurrent }.id)

        val paired = AppStore.addHostDevice("Mac-Mini-Server", "100.64.0.8", HostOsKind.MACOS)
        assertTrue(paired.isCurrent)
        assertEquals("Mac-Mini-Server", AppStore.connectedDevices.first { it.isCurrent }.name)
        assertEquals(HostOsKind.MACOS, paired.osKind)
        assertEquals("12ms", paired.statusLabel)

        val claudeInitial = AppStore.providerSubscriptions.first { it.provider == "Claude" }.isEnabled
        assertEquals(!claudeInitial, AppStore.toggleProviderSubscription("Claude"))
        assertEquals(claudeInitial, AppStore.toggleProviderSubscription("Claude"))
        assertEquals(AppStore.providerSubscriptions.count { it.isEnabled }, AppStore.refreshHostSubscriptions())

        AppStore.connectedDevices.clear()
        AppStore.connectedDevices.addAll(savedHosts)
        AppStore.clearHostSwitchProgressForTests()

        // 3. Appearance, reading, workspace isolation & haptics settings
        AppStore.syncSystemDarkMode(true)
        AppStore.setThemeMode(ThemeMode.SYSTEM)
        assertTrue(AppStore.isDarkMode)
        AppStore.setThemeMode(ThemeMode.LIGHT)
        assertFalse(AppStore.isDarkMode)

        AppStore.setChatFontScale(ChatFontScale.LARGE)
        assertEquals(ChatFontScale.LARGE, AppStore.chatFontScale)
        AppStore.setCodeWordWrap(false)
        assertFalse(AppStore.codeWordWrap)
        AppStore.setDefaultWorkspaceIsolation(WorkspaceIsolationMode.LOCAL)
        assertEquals(WorkspaceIsolationMode.LOCAL, AppStore.defaultWorkspaceIsolation)
        AppStore.setHapticsEnabled(false)
        assertFalse(HapticsEngine.isEnabled)
        AppStore.setHapticsEnabled(true)
        assertTrue(HapticsEngine.isEnabled)
        assertTrue(AppStore.clearMobileLocalCache())
        assertEquals("0 MB", AppStore.localCacheSizeLabel)

        // 4. Markdown block tokenizer parses headings, lists, checklists, tables, quotes, dividers & fenced code
        val mdSample = """
            ## 架构概览

            > 保持渲染零重排与对称留白

            - [x] **Model Logo Header**
            - [ ] 待接入后台心跳
            1. 先解析代码块
            2. 再渲染行内 `Spannable`

            | 字段 | 说明 |
            | --- | --- |
            | `modelName` | 模型展示名 |

            ---

            ```kotlin
            val ready = true
            ```
        """.trimIndent()
        val blocks = ChatMarkdownRenderer.tokenizeBlocks(mdSample)
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 2 })
        assertTrue(blocks.any { it is MdBlock.QuoteBlock })
        assertTrue(blocks.any { it is MdBlock.ListItemBlock && it.isChecklist && it.isChecked })
        assertTrue(blocks.any { it is MdBlock.ListItemBlock && it.isOrdered && it.marker == "1." })
        assertTrue(blocks.any { it is MdBlock.TableBlock && it.rows.size == 2 })
        assertTrue(blocks.any { it is MdBlock.DividerBlock })
        assertTrue(blocks.any { it is MdBlock.CodeBlock && it.language == "kotlin" })

        // 5. Project management settings, default save path & per-project config navigation
        AppStore.setDefaultProjectsRootPath("~/Projects/AI/")
        assertEquals("~/Projects/AI", AppStore.defaultProjectsRootPath)
        AppStore.setWorktreeLocationMode(WorktreeLocationMode.SIBLING_DIR)
        assertEquals(WorktreeLocationMode.SIBLING_DIR, AppStore.worktreeLocationMode)
        AppStore.setDefaultBranchPrefix("ai/")
        assertEquals("ai/", AppStore.defaultBranchPrefix)
        AppStore.setAutoInitGitOnCreate(false)
        assertFalse(AppStore.autoInitGitOnCreate)
        AppStore.setAutoPullBeforeWorktree(false)
        assertFalse(AppStore.autoPullBeforeWorktree)

        val managedProj = AppStore.createProjectRecordOnly("agent-core", "测试托管项目")
        assertEquals("~/Projects/AI/agent-core", managedProj.workspacePath)
        assertTrue(AppStore.updateProjectWorkspacePath(managedProj.id, "/srv/repos/agent-core/"))
        assertTrue(AppStore.updateProjectBranch(managedProj.id, "develop"))
        val editedProj = AppStore.projects.first { it.id == managedProj.id }
        assertEquals("/srv/repos/agent-core", editedProj.workspacePath)
        assertEquals("develop", editedProj.branch)

        AppStore.openSettingsRoute(SettingsRoute.PROJECT_MANAGEMENT)
        assertEquals(SettingsRoute.PROJECT_MANAGEMENT, AppStore.settingsRoute)
        AppStore.openSettingsProjectDetail(managedProj.id)
        assertEquals(SettingsRoute.PROJECT_DETAIL, AppStore.settingsRoute)
        assertEquals("agent-core", AppStore.activeSettingsTitle())
        assertTrue(AppStore.deleteProject(managedProj.id))
        assertEquals(SettingsRoute.PROJECT_MANAGEMENT, AppStore.settingsRoute)
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(SettingsRoute.ROOT, AppStore.settingsRoute)
        assertTrue(AppStore.navigateBackWithinChatTab())
        assertEquals(ChatSubPage.CHAT, AppStore.chatSubPage)

        // 6. Bottom dock visibility state safety across standalone deletion & tab switching
        val extraStandalone = AppStore.createSession(projectId = null, title = "待归档独立对话")
        assertFalse(AppStore.isPushedSubPageActive)
        assertTrue(AppStore.toggleSessionArchived(extraStandalone.id))
        assertFalse(AppStore.isPushedSubPageActive)
        assertTrue(AppStore.deleteSession(extraStandalone.id))
        assertFalse(AppStore.isPushedSubPageActive)

        AppStore.selectSession("sess_1")
        assertTrue(AppStore.isPushedSubPageActive)
        AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
        assertFalse(AppStore.isPushedSubPageActive)
        assertEquals(null, AppStore.activeSession().projectId)

        // Restore defaults cleanly
        AppStore.setDefaultProjectsRootPath("~/Workspace")
        AppStore.setWorktreeLocationMode(WorktreeLocationMode.CENTRAL_CACHE)
        AppStore.setDefaultBranchPrefix("feat/")
        AppStore.setAutoInitGitOnCreate(true)
        AppStore.setAutoPullBeforeWorktree(true)
        AppStore.setDefaultModelSelection(prevProvider, prevModel, prevEffort, fastMode = prevFast)
        AppStore.syncSystemDarkMode(false)
        AppStore.setChatFontScale(ChatFontScale.STANDARD)
        AppStore.setCodeWordWrap(true)
        AppStore.setDefaultWorkspaceIsolation(WorkspaceIsolationMode.WORKTREE)
    }

    @Test
    fun botWorkspaceV1AndCppPhysicsKernelsWorkAccurately() {
        // 1. C++20 / fallback Segmented Pill liquid stretch physics
        val trackW = 208f
        val pad = 4f
        val cellW = (trackW - 2f * pad) / 2f
        val pillStart = NativePhysicsEngine.computeSegmentedPill(0f, trackW, pad, 2)
        val pillMid = NativePhysicsEngine.computeSegmentedPill(0.5f, trackW, pad, 2)
        val pillEnd = NativePhysicsEngine.computeSegmentedPill(1f, trackW, pad, 2)
        assertEquals(pad, pillStart.leftPx, 0.05f)
        assertEquals(cellW, pillStart.widthPx, 0.05f)
        assertTrue(pillMid.widthPx > cellW + 5f)
        assertEquals(pad + cellW, pillEnd.leftPx, 0.05f)
        assertEquals(cellW, pillEnd.widthPx, 0.05f)

        for (progress in listOf(0f, 0.5f, 1f)) {
            val pillPacked = NativePhysicsEngine.computeSegmentedPillPacked(progress, trackW, pad, 2)
            val pillUnpacked = NativePhysicsEngine.computeSegmentedPill(progress, trackW, pad, 2)
            assertEquals(pillUnpacked.leftPx, NativePhysicsEngine.unpackPillLeft(pillPacked), 0.001f)
            assertEquals(pillUnpacked.widthPx, NativePhysicsEngine.unpackPillWidth(pillPacked), 0.001f)

            val stackPacked = NativePhysicsEngine.computeParallaxStackPacked(progress, 1000f, false)
            val stackUnpacked = NativePhysicsEngine.computeParallaxStack(progress, 1000f, false)
            assertEquals(stackUnpacked.overTxPx, NativePhysicsEngine.unpackParallaxOverTx(stackPacked), 0.01f)
            assertEquals(stackUnpacked.underTxPx, NativePhysicsEngine.unpackParallaxUnderTx(stackPacked, 1000f), 0.01f)
            assertEquals(stackUnpacked.scrimAlpha, NativePhysicsEngine.unpackParallaxScrimAlpha(stackPacked), 0.001f)
            assertEquals(stackUnpacked.shadowAlpha, NativePhysicsEngine.unpackParallaxShadowAlpha(stackPacked), 0.001f)
        }

        // 2. Parallax stack, Voice 8-bar packing, and Conversation priority ranking
        val stackMid = NativePhysicsEngine.computeParallaxStack(0.5f, 1000f, false)
        assertEquals(-140f, stackMid.underTxPx, 0.5f)
        assertEquals(500f, stackMid.overTxPx, 0.5f)
        assertTrue(stackMid.shadowAlpha > 0.5f)

        val wavePacked = NativePhysicsEngine.packVoiceWave8(1.2f, 0.9f)
        for (i in 0 until 8) {
            val f = NativePhysicsEngine.unpackVoiceBarFraction(wavePacked, i)
            assertTrue(f in 0.05f..1.0f)
        }

        val scorePinned = NativePhysicsEngine.rankBotConversation(true, BotRunState.IDLE.code, 0, 0, 100)
        val scoreApproval = NativePhysicsEngine.rankBotConversation(false, BotRunState.APPROVAL_PAUSED.code, 1, 0, 100)
        val scoreRunning = NativePhysicsEngine.rankBotConversation(false, BotRunState.RUNNING.code, 0, 0, 100)
        val scoreIdle = NativePhysicsEngine.rankBotConversation(false, BotRunState.IDLE.code, 0, 0, 100)
        assertTrue(scorePinned > scoreApproval)
        assertTrue(scoreApproval > scoreRunning)
        assertTrue(scoreRunning > scoreIdle)

        // 3. One Bot -> Multiple Isolated Conversations & /reset preserves UI messages
        val conv1 = AppStore.startNewConversationWithBot("bot_arch", "隔离会话A")!!
        val conv2 = AppStore.startNewConversationWithBot("bot_arch", "隔离会话B")!!
        assertTrue(conv1.id != conv2.id)
        AppStore.sendBotConversationMessage(conv1.id, "只发给会话A")
        assertTrue(conv1.messages.any { it.text.contains("只发给会话A") })
        assertFalse(conv2.messages.any { it.text.contains("只发给会话A") })

        val msgCountBeforeReset = conv1.messages.size
        AppStore.resetBotConversationContext(conv1.id)
        assertEquals(msgCountBeforeReset + 1, conv1.messages.size)
        assertTrue(conv1.messages.last().isContextResetMarker)

        // 4. Multi-Bot Group Discussion Modes (MENTION_ONLY vs PARALLEL) & Topics
        val grp = AppStore.createBotGroup(
            title = "单元测试协同群",
            memberBotIds = listOf("bot_arch", "bot_ui", "bot_git"),
            mode = GroupDiscussionMode.MENTION_ONLY,
        )
        assertEquals(BotConvKind.GROUP, grp.kind)
        val countBeforeUnmentioned = grp.activeMessages().size
        AppStore.sendBotConversationMessage(grp.id, "普通记录，不点名")
        assertEquals(countBeforeUnmentioned + 1, grp.activeMessages().size)

        AppStore.setGroupDiscussionMode(grp.id, GroupDiscussionMode.PARALLEL)
        val countBeforeParallel = grp.activeMessages().size
        AppStore.sendBotConversationMessage(grp.id, "并行评估方案")
        // 1 user message + 3 parallel member replies = +4
        assertEquals(countBeforeParallel + 4, grp.activeMessages().size)

        val topic2 = AppStore.createGroupTopic(grp.id, "专项话题")!!
        AppStore.updateBotConversationDraft(grp.id, "话题2草稿")
        assertEquals("话题2草稿", grp.currentDraft())
        AppStore.selectGroupTopic(grp.id, grp.topics.first().id)
        assertEquals("", grp.currentDraft())
        AppStore.selectGroupTopic(grp.id, topic2.id)
        assertEquals("话题2草稿", grp.currentDraft())

        // 5. Dispatcher (幕僚长) ticket splitting & acceptance
        val chiefBot = AppStore.createBot(
            name = "测试幕僚长",
            roleTag = "总控",
            model = "Claude 4.6 Opus",
            roleKind = BotRoleKind.DISPATCHER,
        )
        val chiefConv = AppStore.botConversations.first { it.botId == chiefBot.id }
        AppStore.sendBotConversationMessage(chiefConv.id, "重构测试套件")
        assertTrue(chiefConv.tickets.any { it.status == BotTicketStatus.WAITING_ACCEPTANCE })
        val pendingTk = chiefConv.tickets.first { it.status == BotTicketStatus.WAITING_ACCEPTANCE }
        assertTrue(AppStore.acceptDispatcherTicket(chiefConv.id, pendingTk.id))
        assertEquals(BotTicketStatus.DONE, pendingTk.status)

        // 6. Approval Pause Card & Prompt Queue management
        val gitConv = AppStore.botConversations.first { it.id == "bconv_git_pr" }
        val apprBubble = gitConv.messages.first { it.approvalCard != null }
        assertEquals(ApprovalDecision.PENDING, apprBubble.approvalCard!!.decision)
        assertTrue(AppStore.resolveBotApproval(gitConv.id, apprBubble.id, approve = true))
        assertEquals(ApprovalDecision.APPROVED, apprBubble.approvalCard!!.decision)
        assertEquals(BotRunState.IDLE, gitConv.runState)

        val archConv = AppStore.botConversations.first { it.id == "bconv_arch_perf" }
        archConv.runState = BotRunState.RUNNING
        val prevQ = archConv.queuedPrompts.size
        AppStore.sendBotConversationMessage(archConv.id, "排入队列的任务3", asSteer = false)
        assertEquals(prevQ + 1, archConv.queuedPrompts.size)
        val addedPrompt = archConv.queuedPrompts.last()
        assertTrue(AppStore.editQueuedPrompt(archConv.id, addedPrompt.id, "修改后的队列任务3"))
        assertEquals("修改后的队列任务3", addedPrompt.text)
        assertTrue(AppStore.cancelQueuedPrompt(archConv.id, addedPrompt.id))
        assertEquals(prevQ, archConv.queuedPrompts.size)

        // 7. Full Bot navigation stack state transitions (Tab <-> Chat <-> Profile) & clean preview
        assertFalse(gitConv.cleanPreviewBody().contains("**"))
        assertFalse(gitConv.lastPreview.startsWith("["))

        // 7a. Tab -> Chat -> Back
        AppStore.openBotConversation("bconv_arch_perf", fromProfile = false)
        assertTrue(AppStore.isBotPushedActive)
        assertTrue(AppStore.isBotChatForeground)
        assertTrue(AppStore.willBotPopExitPushedStack())
        assertTrue(AppStore.navigateBackInBotStack())
        assertFalse(AppStore.isBotPushedActive)

        // 7b. Tab -> Profile -> Back
        AppStore.openBotProfile("bot_ui", fromChat = false)
        assertTrue(AppStore.isBotProfileForeground)
        assertTrue(AppStore.willBotPopExitPushedStack())
        assertTrue(AppStore.navigateBackInBotStack())
        assertFalse(AppStore.isBotPushedActive)

        // 7c. Tab -> Chat -> Profile -> Back -> Back
        AppStore.openBotConversation("bconv_git_pr", fromProfile = false)
        assertTrue(AppStore.isBotChatForeground)
        AppStore.openBotProfile("bot_git", fromChat = true)
        assertTrue(AppStore.isBotProfileForeground)
        assertTrue(AppStore.canPopInnerBotStack())
        assertTrue(AppStore.navigateBackInBotStack())
        assertTrue(AppStore.isBotChatForeground)
        assertEquals("bconv_git_pr", AppStore.activeBotConversationId)
        assertTrue(AppStore.lastBotExitWasBack)
        assertTrue(AppStore.navigateBackInBotStack())
        assertFalse(AppStore.isBotPushedActive)

        // 7d. Tab -> Profile -> startNewConversationWithBot(fromProfile = true) -> Back -> Back
        AppStore.openBotProfile("bot_ui", fromChat = false)
        val profileNewConv = AppStore.startNewConversationWithBot("bot_ui", "档案直开测试", fromProfile = true)!!
        assertTrue(AppStore.isBotChatForeground)
        assertTrue(AppStore.canPopInnerBotStack())
        assertTrue(AppStore.navigateBackInBotStack())
        assertTrue(AppStore.isBotProfileForeground)
        assertEquals("bot_ui", AppStore.viewingBotProfileId)
        assertTrue(AppStore.navigateBackInBotStack())
        assertFalse(AppStore.isBotPushedActive)

        // Clean up temporary created conversations/bots
        AppStore.botConversations.removeAll { it.id in setOf(conv1.id, conv2.id, grp.id, chiefConv.id, profileNewConv.id) }
        AppStore.bots.removeAll { it.id == chiefBot.id }

        // 8. WeChat-style Pinyin A-Z / # sorting, showOtherDevices setting, dock un-stacking & BotAvatarStyle
        assertEquals("C", PinyinIndexer.initialBucket("产品搭档"))
        assertEquals("D", PinyinIndexer.initialBucket("代码架构师"))
        assertEquals("M", PinyinIndexer.initialBucket("幕僚长 · 总控"))
        assertEquals("P", PinyinIndexer.initialBucket("PR 审查助手"))
        assertEquals("R", PinyinIndexer.initialBucket("日报总结官"))
        assertEquals("S", PinyinIndexer.initialBucket("数据优化师"))
        assertEquals("S", PinyinIndexer.initialBucket("视觉设计导师"))
        assertEquals("Y", PinyinIndexer.initialBucket("运维值班官"))
        assertEquals("#", PinyinIndexer.initialBucket("123-测试"))

        val mixedOrder = listOf("123", "运维值班官", "产品搭档", "PR 审查助手", "代码架构师", "幕僚长 · 总控", "日报总结官", "数据优化师")
            .sortedBy { PinyinIndexer.sortKey(it) }
        assertEquals(
            listOf("产品搭档", "代码架构师", "幕僚长 · 总控", "PR 审查助手", "日报总结官", "数据优化师", "运维值班官", "123"),
            mixedOrder,
        )

        // Every Bot has a valid distinct BotAvatarStyle and distinct curated Grokbot/OpenBot palette color
        assertTrue(AppStore.bots.all { it.avatarStyle in BotAvatarStyle.entries })
        assertEquals(8, AppStore.bots.map { it.avatarStyle }.toSet().size)
        assertEquals(8, AppStore.bots.map { it.avatarColor }.toSet().size)

        // 50 borderless cute-animal Grokbot avatar catalog & updateBotAvatar
        assertEquals(50, BotAvatarStyle.entries.size)
        assertEquals(50, BotAvatarStyle.entries.map { it.label }.toSet().size)
        assertEquals(5, BotAvatarCategory.entries.size)
        assertTrue(
            BotAvatarCategory.entries.all { cat ->
                BotAvatarStyle.entries.count { it.category == cat } == 10
            },
        )
        val archOrig = AppStore.botById("bot_arch")!!
        assertTrue(AppStore.updateBotAvatar("bot_arch", BotAvatarStyle.UNICORN_PUFF, 0xFF9333EA.toInt()))
        val archUpdated = AppStore.botById("bot_arch")!!
        assertEquals(BotAvatarStyle.UNICORN_PUFF, archUpdated.avatarStyle)
        assertEquals(0xFF9333EA.toInt(), archUpdated.avatarColor)
        assertTrue(AppStore.updateBotAvatar("bot_arch", archOrig.avatarStyle, archOrig.avatarColor))

        // showOtherDevices defaults to false -> only current host contacts/conversations are returned
        AppStore.setShowOtherDevices(false)
        assertFalse(AppStore.showOtherDevices)
        val curHostId = AppStore.currentHostId()
        val localOnlyContacts = AppStore.filteredBotContacts("")
        assertTrue(localOnlyContacts.isNotEmpty())
        assertTrue(localOnlyContacts.all { it.hostId == curHostId })
        val localBuckets = localOnlyContacts.map { PinyinIndexer.initialBucket(it.name) }
        assertEquals(localBuckets.sorted(), localBuckets)

        val localOnlyConvs = AppStore.sortedBotConversations()
        assertFalse(localOnlyConvs.any { it.id == "bconv_git_pr" })

        // Toggling showOtherDevices = true reveals all 8 contacts in A-Z order and remote conversations
        AppStore.setShowOtherDevices(true)
        assertTrue(AppStore.showOtherDevices)
        val allSortedContacts = AppStore.filteredBotContacts("")
        assertEquals(AppStore.bots.size, allSortedContacts.size)
        val allBuckets = allSortedContacts.map { PinyinIndexer.initialBucket(it.name) }
        assertEquals(allBuckets.sorted(), allBuckets)
        assertTrue(AppStore.sortedBotConversations().any { it.id == "bconv_git_pr" })

        // Opening a conversation while on Contacts sub-tab preserves activeBotSubTab (no background snap)
        AppStore.selectBotSubTab(BotSubTab.CONTACTS)
        AppStore.openBotConversation("bconv_arch_perf", fromProfile = false)
        assertEquals(BotSubTab.CONTACTS, AppStore.activeBotSubTab)
        AppStore.navigateBackInBotStack()
        AppStore.selectBotSubTab(BotSubTab.MESSAGES)

        // Video attachment flow in Bot direct chat
        val vidConv = AppStore.botConversations.first { it.id == "bconv_ui_design" }
        val vidBefore = vidConv.messages.size
        AppStore.sendBotConversationMessage(
            conversationId = vidConv.id,
            text = "",
            attachments = listOf(ComposerAttachment("vid_test", AttachmentKind.VIDEO, "demo_scroll.mp4")),
        )
        assertEquals(vidBefore + 2, vidConv.messages.size)
        val sentVidBubble = vidConv.messages[vidBefore]
        assertEquals(1, sentVidBubble.attachments.size)
        assertEquals(AttachmentKind.VIDEO, sentVidBubble.attachments.first().kind)
        while (vidConv.messages.size > vidBefore) {
            vidConv.messages.removeAt(vidConv.messages.lastIndex)
        }

        // Tapping Bot dock item while inside a pushed Bot chat/profile cleanly pops to Bot root
        AppStore.openBotConversation("bconv_arch_perf", fromProfile = false)
        assertTrue(AppStore.isBotPushedActive)
        AppStore.selectDockItem(AppStore.CORE_BOT_ID)
        assertFalse(AppStore.isBotPushedActive)

        // 9. BotProfileView config integrity: primary/fallback non-collision & schedule toggle
        val profBotBefore = AppStore.botById("bot_ui")!!
        val altFallback = AppStore.availableModels.first { it != profBotBefore.model }
        assertTrue(AppStore.updateBotProfileConfig("bot_ui", fallbackModel = altFallback))
        assertTrue(AppStore.updateBotProfileConfig("bot_ui", model = altFallback))
        val updatedUiBot = AppStore.botById("bot_ui")!!
        assertEquals(altFallback, updatedUiBot.model)
        assertTrue(updatedUiBot.model != updatedUiBot.fallbackModel)

        assertTrue(AppStore.updateBotProfileConfig("bot_ui", cronLabel = "每天 18:00 日终总结"))
        assertEquals("每天 18:00 日终总结", AppStore.botById("bot_ui")!!.cronLabel)
        assertTrue(AppStore.updateBotProfileConfig("bot_ui", cronLabel = ""))
        assertTrue(AppStore.botById("bot_ui")!!.cronLabel.isNullOrBlank())

        AppStore.updateBotProfileConfig(
            "bot_ui",
            model = profBotBefore.model,
            fallbackModel = profBotBefore.fallbackModel,
            cronLabel = profBotBefore.cronLabel ?: "",
        )

        // 10. conversationDisplayName shows Bot name on non-group chats & group title on groups, with unique seeded Bot feeds
        val archPerfConv = AppStore.botConversations.first { it.id == "bconv_arch_perf" }
        assertEquals("代码架构师", AppStore.conversationDisplayName(archPerfConv))
        val chiefMainConv = AppStore.botConversations.first { it.id == "bconv_chief_main" }
        assertEquals("幕僚长", AppStore.conversationDisplayName(chiefMainConv))
        val groupArchConv = AppStore.botConversations.first { it.id == "bconv_group_arch" }
        assertEquals("new-app-ai 架构评议群", AppStore.conversationDisplayName(groupArchConv))
        val nonGroupBotIds = AppStore.botConversations.filter { it.kind != BotConvKind.GROUP }.map { it.botId }
        assertEquals(nonGroupBotIds.distinct().size, nonGroupBotIds.size)

        // 11. SOUL.md ("这个助手要帮你做什么？") across bots, edits, natural prompt creation & isolated conversations
        assertTrue(AppStore.bots.all { it.soulPrompt.isNotBlank() })
        val origUiSoul = AppStore.botById("bot_ui")!!.soulPrompt
        assertTrue(AppStore.updateBotSoulPrompt("bot_ui", "专注极简视觉规范与交互呼吸感打磨"))
        assertEquals("专注极简视觉规范与交互呼吸感打磨", AppStore.botById("bot_ui")!!.soulPrompt)

        val soulBot = AppStore.createBotFromNaturalPrompt("帮我每日 18:00 巡检构建并出简报")
        assertEquals("帮我每日 18:00 巡检构建并出简报", soulBot.soulPrompt)

        val customConv = AppStore.startNewConversationWithBot(
            botId = "bot_ui",
            title = "SOUL 测试会话",
            soulPrompt = "专攻列表 120Hz 滚动优化",
        )!!
        assertEquals("专攻列表 120Hz 滚动优化", customConv.soulPrompt)

        AppStore.botConversations.removeAll { it.id == customConv.id || it.botId == soulBot.id }
        AppStore.bots.removeAll { it.id == soulBot.id }
        AppStore.updateBotSoulPrompt("bot_ui", origUiSoul)

        // 12. Merged Bot Model & Permission config + Muse-style auto-updating MEMORY.md
        val origUiBot = AppStore.botById("bot_ui")!!
        val origUiConv = AppStore.botConversations.first { it.id == "bconv_ui_design" }
        val origUiMsgCount = origUiConv.messages.size
        assertTrue(AppStore.bots.all { it.memoryMarkdown.startsWith("# MEMORY.md") && it.autoUpdateMemory })

        assertTrue(
            AppStore.updateBotProfileConfig(
                botId = "bot_ui",
                providerName = "ChatGPT",
                model = "GPT-5.4 Pro",
                effort = ReasoningEffort.MAX,
                permission = ModelPermission.FULL_ACCESS,
                fastMode = true,
            ),
        )
        val mergedUiBot = AppStore.botById("bot_ui")!!
        assertEquals("ChatGPT", mergedUiBot.providerName)
        assertEquals("GPT-5.4 Pro", mergedUiBot.model)
        assertEquals(ReasoningEffort.MAX, mergedUiBot.effort)
        assertEquals(ModelPermission.FULL_ACCESS, mergedUiBot.permission)
        assertTrue(mergedUiBot.fastMode)

        assertTrue(
            AppStore.updateBotProfileConfig(
                botId = "bot_ui",
                providerName = "DeepSeek",
                model = "DeepSeek R2",
                effort = ReasoningEffort.HIGH,
                fastMode = true,
            ),
        )
        assertFalse(AppStore.botById("bot_ui")!!.fastMode)

        AppStore.sendBotConversationMessage("bconv_ui_design", "后续所有卡片统一保留 0.5dp 发丝线描边")
        val autoMemBot = AppStore.botById("bot_ui")!!
        assertEquals("刚刚自动更新", autoMemBot.memoryUpdatedAt)
        assertTrue(autoMemBot.memoryMarkdown.contains("## 近期自动沉淀"))
        assertTrue(autoMemBot.memoryMarkdown.contains("- 后续所有卡片统一保留 0.5dp 发丝线描边"))

        val mdWhenAutoDisabled = autoMemBot.memoryMarkdown
        assertTrue(AppStore.setBotAutoUpdateMemory("bot_ui", false))
        AppStore.sendBotConversationMessage("bconv_ui_design", "关闭自动更新后不应追加该条记录")
        assertEquals(mdWhenAutoDisabled, AppStore.botById("bot_ui")!!.memoryMarkdown)

        assertTrue(
            AppStore.updateBotMemoryMarkdown(
                "bot_ui",
                "# MEMORY.md\n\n## 手动规则\n- 严格保持极简间距与克制色调",
            ),
        )
        val manualBot = AppStore.botById("bot_ui")!!
        assertEquals("刚刚手动保存", manualBot.memoryUpdatedAt)
        assertTrue(manualBot.memoryMarkdown.contains("- 严格保持极简间距与克制色调"))

        // Restore bot_ui and bconv_ui_design cleanly
        AppStore.setBotAutoUpdateMemory("bot_ui", true)
        AppStore.updateBotMemoryMarkdown("bot_ui", origUiBot.memoryMarkdown)
        val uiIdx = AppStore.bots.indexOfFirst { it.id == "bot_ui" }
        AppStore.bots[uiIdx] = origUiBot.copy()
        while (origUiConv.messages.size > origUiMsgCount) {
            origUiConv.messages.removeAt(origUiConv.messages.lastIndex)
        }
        origUiConv.lastTime = "11:20"

        // Restore clean defaults
        AppStore.setShowOtherDevices(false)
        AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
    }

    @Test
    fun sessionMultiAgentCollaborationAndSlashAgentsWorkAccurately() {
        // Pre-populated showcase session exposes 3 attached Paseo-style child subagent sessions
        val showcase = AppStore.sessions.firstOrNull { it.id == "sess_free_multi" }
        assertNotNull(showcase)
        assertTrue(showcase!!.multiAgentMode)
        val seedSubagents = AppStore.subagentsForParent("sess_free_multi")
        assertEquals(3, seedSubagents.size)
        assertEquals(1, AppStore.countFinishedSubagents(seedSubagents))

        val seedSegments = AppStore.buildSubagentPillSegments(seedSubagents)
        assertEquals(listOf("1 个运行中", "1 个待查看"), seedSegments.map { it.text })

        // Attached child subagents stay out of top-level global search until detached
        assertFalse(AppStore.searchWorkspace("性能热点").sessions.any { it.id == "sa_seed_1" })

        // /agents matches via slash command palette
        val matched = AppStore.matchSlashCommands("/ag")
        assertEquals(SlashCommandId.AGENTS, matched.first())

        // Toggling /agents flips multiAgentMode cleanly without leaking defaultMultiAgentMode to new sessions,
        // and ordinary prompts mentioning collaboration/multi-model keywords must NOT hijack into multi-agent mode.
        val savedDefMulti = AppStore.defaultMultiAgentMode
        val testSess = AppStore.createSession(projectId = null, title = "协同测试会话")
        assertFalse(AppStore.currentSessionModelConfig(testSess.id).multiAgentMode)
        val outcomeOn = AppStore.executeSlashCommand("/agents", targetSessionId = testSess.id, viewingProjectOverride = null)!!
        assertEquals(SlashCommandId.AGENTS, outcomeOn.commandId)
        assertTrue(AppStore.currentSessionModelConfig(testSess.id).multiAgentMode)
        assertEquals(savedDefMulti, AppStore.defaultMultiAgentMode)

        val unrelatedSess = AppStore.createSession(projectId = null, title = "普通新会话")
        assertFalse(AppStore.currentSessionModelConfig(unrelatedSess.id).multiAgentMode)
        AppStore.deleteSession(unrelatedSess.id)

        val outcomeOff = AppStore.executeSlashCommand("/agents", targetSessionId = testSess.id, viewingProjectOverride = null)!!
        assertEquals(SlashCommandId.AGENTS, outcomeOff.commandId)
        assertFalse(AppStore.currentSessionModelConfig(testSess.id).multiAgentMode)

        AppStore.selectSession(testSess.id)
        AppStore.sendChatMessage("这是一篇关于多模型协同、并行分工与交叉评审的想法，不要开多agent，请直接点评")
        assertEquals(0, AppStore.subagentsForParent(testSess.id).size)

        // Explicit /agents command with prompt enables multi-agent mode and spawns child subagents
        val explicitOutcome = AppStore.executeSlashCommand(
            "/agents 并行方案评审重构架构并做边界检查",
            targetSessionId = testSess.id,
            viewingProjectOverride = null,
        )!!
        assertEquals(SlashCommandId.AGENTS, explicitOutcome.commandId)
        assertTrue(AppStore.currentSessionModelConfig(testSess.id).multiAgentMode)
        val spawned = AppStore.subagentsForParent(testSess.id)
        assertEquals(3, spawned.size)
        assertEquals(2, AppStore.countFinishedSubagents(spawned))

        // Jumping into a subagent exposes parentSessionFor & follow-up completes pending review state
        val reviewChild = spawned[1]
        assertEquals(testSess.id, AppStore.parentSessionFor(reviewChild)?.id)
        AppStore.selectSession(reviewChild.id)
        AppStore.sendChatMessage("确认并继续完善边界测试")
        val completedChild = AppStore.sessions.first { it.id == reviewChild.id }
        assertEquals(com.nexusai.app.model.SubAgentStatus.COMPLETED, completedChild.subagentStatus)

        // Detaching unlinks subagent into a standalone top-level session
        val researchChild = spawned[0]
        assertTrue(AppStore.detachSubagent(researchChild.id))
        val detachedSess = AppStore.sessions.first { it.id == researchChild.id }
        assertEquals(null, detachedSess.parentSessionId)
        assertEquals(2, AppStore.subagentsForParent(testSess.id).size)

        // Archiving finished subagents clears them from the parent's composer track
        val archivedCount = AppStore.archiveFinishedSubagents(testSess.id)
        assertEquals(2, archivedCount)
        assertEquals(0, AppStore.subagentsForParent(testSess.id).size)

        // Cleanup
        AppStore.deleteSession(detachedSess.id)
        spawned.drop(1).forEach { AppStore.deleteSession(it.id) }
        AppStore.deleteSession(testSess.id)
        AppStore.selectSession("sess_home")
    }

    @Test
    fun projectAndSessionActivityIndicatorsRollUpAndClearOnRead() {
        AppStore.selectSession("sess_home")
        val sess2IdxOrig = AppStore.sessions.indexOfFirst { it.id == "sess_2" }
        val sess5IdxOrig = AppStore.sessions.indexOfFirst { it.id == "sess_5" }
        val origSess2 = AppStore.sessions[sess2IdxOrig]
        val origSess5 = AppStore.sessions[sess5IdxOrig]

        try {
            // 1. Project roll-up priority: proj_nexus has RUNNING (sess_2) + COMPLETED_DOT (sess_5) -> RUNNING
            assertEquals(ActivityIndicatorState.RUNNING, AppStore.sessionActivityState(AppStore.sessions.first { it.id == "sess_2" }))
            assertEquals(ActivityIndicatorState.COMPLETED_DOT, AppStore.sessionActivityState(AppStore.sessions.first { it.id == "sess_5" }))
            assertEquals(ActivityIndicatorState.RUNNING, AppStore.projectActivityState("proj_nexus"))
            assertEquals(ActivityIndicatorState.COMPLETED_DOT, AppStore.projectActivityState("proj_t3"))
            assertEquals(ActivityIndicatorState.NONE, AppStore.projectActivityState("proj_bot"))
            assertEquals(ActivityIndicatorState.RUNNING, AppStore.allProjectsActivityState())
            assertEquals(ActivityIndicatorState.RUNNING, AppStore.backgroundWorkspaceActivityState("sess_home"))

            // Parent standalone showcase rolls up its child subagent RUNNING state cleanly
            val freeMulti = AppStore.sessions.first { it.id == "sess_free_multi" }
            assertEquals(ActivityIndicatorState.RUNNING, AppStore.sessionActivityState(freeMulti))

            // 2. Completing background running session turns it into COMPLETED_DOT, shifting project to COMPLETED_DOT
            assertTrue(AppStore.completeRunningSession("sess_2"))
            assertEquals(ActivityIndicatorState.COMPLETED_DOT, AppStore.sessionActivityState(AppStore.sessions.first { it.id == "sess_2" }))
            assertEquals(ActivityIndicatorState.COMPLETED_DOT, AppStore.projectActivityState("proj_nexus"))

            // 3. Opening each completed session clears its unread completion dot cleanly
            AppStore.selectSession("sess_2")
            assertEquals(ActivityIndicatorState.NONE, AppStore.sessionActivityState(AppStore.sessions.first { it.id == "sess_2" }))
            assertEquals(ActivityIndicatorState.COMPLETED_DOT, AppStore.projectActivityState("proj_nexus"))

            AppStore.selectSession("sess_5")
            assertEquals(ActivityIndicatorState.NONE, AppStore.sessionActivityState(AppStore.sessions.first { it.id == "sess_5" }))
            assertEquals(ActivityIndicatorState.NONE, AppStore.projectActivityState("proj_nexus"))
        } finally {
            val s2Idx = AppStore.sessions.indexOfFirst { it.id == "sess_2" }
            if (s2Idx >= 0) AppStore.sessions[s2Idx] = origSess2
            val s5Idx = AppStore.sessions.indexOfFirst { it.id == "sess_5" }
            if (s5Idx >= 0) AppStore.sessions[s5Idx] = origSess5
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun botBubbleReplyStopAndCrudManagementWorkCleanly() {
        val tempBot = AppStore.createBot("临时测试助手", "脚本检查", "Claude 4.6 Opus")
        val tempBot2 = AppStore.createBot("备用助手", "辅助核对", "GPT-5.4 Pro")
        var createdGroupId: String? = null
        try {
            val directConv = AppStore.botConversations.first { it.kind != BotConvKind.GROUP && it.botId == tempBot.id }

            // 1. Reply quote persists cleanly on sent bubble
            val firstBubble = directConv.messages.first()
            AppStore.sendBotConversationMessage(
                conversationId = directConv.id,
                text = "按引用条目的边界执行",
                replyQuote = BotReplyQuote(
                    bubbleId = firstBubble.id,
                    senderName = tempBot.name,
                    excerpt = firstBubble.text.take(20),
                ),
            )
            val sentBubble = directConv.messages.last { it.isFromUser }
            assertEquals(firstBubble.id, sentBubble.replyQuote?.bubbleId)
            assertEquals(tempBot.name, sentBubble.replyQuote?.senderName)

            // 2. Stop running generation transitions RUNNING -> IDLE with stop marker
            directConv.runState = BotRunState.RUNNING
            assertTrue(AppStore.stopBotConversationRun(directConv.id))
            assertEquals(BotRunState.IDLE, directConv.runState)
            assertEquals("已停止生成", directConv.messages.last().text)
            assertTrue(directConv.messages.last().isContextResetMarker)
            assertFalse(AppStore.stopBotConversationRun(directConv.id))

            directConv.runState = BotRunState.APPROVAL_PAUSED
            directConv.messages.add(com.nexusai.app.model.BotChatBubble(
                "pending-stop", false, "", "now",
                approvalCard = com.nexusai.app.model.BotApprovalCard("card", "edit", "host", "edit", "low"),
            ))
            assertTrue(AppStore.stopBotConversationRun(directConv.id))
            assertEquals(BotRunState.IDLE, directConv.runState)
            assertEquals(ApprovalDecision.REJECTED, directConv.messages.first { it.id == "pending-stop" }.approvalCard?.decision)
            assertFalse(AppStore.resolveBotApproval(directConv.id, "pending-stop", true))

            // 3. Rename bot, toggle unread, rename conversation, clear messages
            assertTrue(AppStore.renameBot(tempBot.id, "重命名后助手"))
            assertEquals("重命名后助手", AppStore.botById(tempBot.id)?.name)
            assertFalse(AppStore.canDeleteBot("bot_chief"))
            assertTrue(AppStore.canDeleteBot(tempBot.id))

            assertTrue(AppStore.toggleBotConversationUnread(directConv.id))
            assertEquals(1, directConv.unreadCount)
            assertFalse(AppStore.toggleBotConversationUnread(directConv.id))
            assertEquals(0, directConv.unreadCount)

            assertTrue(AppStore.renameBotConversation(directConv.id, "专项对话A"))
            assertEquals("专项对话A", AppStore.conversationDisplayName(directConv))

            assertTrue(AppStore.clearBotConversationMessages(directConv.id))
            assertTrue(directConv.activeMessages().isEmpty())

            // 4. Group profile management, member edit, topic rename/delete & 3-step back navigation
            val grp = AppStore.createBotGroup(
                title = "CRUD 验收群",
                memberBotIds = listOf(tempBot.id, tempBot2.id),
                mode = GroupDiscussionMode.PARALLEL,
            )
            createdGroupId = grp.id
            AppStore.openBotGroupProfile(grp.id, fromChat = true)
            assertTrue(AppStore.isBotProfileForeground)
            assertEquals(grp.id, AppStore.viewingGroupProfileConvId)
            assertEquals(grp.id, AppStore.botReturnToChatIdOnProfileBack)

            AppStore.openBotProfile(tempBot2.id, fromChat = false)
            assertEquals(tempBot2.id, AppStore.viewingBotProfileId)
            assertEquals(grp.id, AppStore.botReturnToGroupProfileConvIdOnBack)
            assertFalse(AppStore.willBotPopExitPushedStack())

            // Back step 1: Member Profile -> Group Profile
            assertTrue(AppStore.navigateBackInBotStack())
            assertEquals(grp.id, AppStore.viewingGroupProfileConvId)
            assertEquals(null, AppStore.viewingBotProfileId)

            // Update group members, add/rename/delete group topics
            assertTrue(AppStore.updateGroupMembers(grp.id, listOf(tempBot2.id)))
            assertEquals(listOf(tempBot2.id), AppStore.botConversations.first { it.id == grp.id }.memberBotIds)
            assertFalse(AppStore.updateGroupMembers(grp.id, emptyList()))

            val topic2 = AppStore.createGroupTopic(grp.id, "临时话题")!!
            assertTrue(AppStore.renameGroupTopic(grp.id, topic2.id, "接口对齐"))
            assertEquals("接口对齐", grp.topics.first { it.id == topic2.id }.title)
            assertTrue(AppStore.deleteGroupTopic(grp.id, topic2.id))
            assertEquals(1, grp.topics.size)
            assertFalse(AppStore.deleteGroupTopic(grp.id, grp.topics.first().id))

            // Back step 2 -> Group Chat, Back step 3 -> Bot Tab
            assertTrue(AppStore.navigateBackInBotStack())
            assertEquals(grp.id, AppStore.activeBotConversationId)
            assertTrue(AppStore.navigateBackInBotStack())
            assertFalse(AppStore.isBotPushedActive)

            // 5. Delete bot removes bot & direct convs; delete group dissolves group
            assertTrue(AppStore.deleteBot(tempBot.id))
            assertEquals(null, AppStore.botById(tempBot.id))
            assertTrue(AppStore.botConversations.none { it.id == directConv.id })
            assertTrue(AppStore.deleteBotConversation(grp.id))
            assertTrue(AppStore.botConversations.none { it.id == grp.id })
            // 6. Pushed Create Bot & Create Group form overlay flows
            AppStore.openCreateBotPage()
            assertTrue(AppStore.isBotPushedActive)
            assertTrue(AppStore.isBotProfileForeground)
            assertEquals(BotOverlayForm.CREATE_BOT, AppStore.activeBotOverlayForm)
            assertTrue(AppStore.willBotPopExitPushedStack())
            assertTrue(AppStore.navigateBackInBotStack())
            assertFalse(AppStore.isBotPushedActive)
            assertEquals(null, AppStore.activeBotOverlayForm)

            AppStore.openCreateBotPage()
            val customCreated = AppStore.createBot(
                name = "全参数助手",
                roleTag = "调试验证",
                model = "GPT-5.4 Pro",
                providerName = "ChatGPT",
                effort = ReasoningEffort.MAX,
                fastMode = true,
                autoUpdateMemory = false,
            )
            assertEquals(ReasoningEffort.MAX, customCreated.effort)
            assertFalse(customCreated.autoUpdateMemory)
            AppStore.openBotChat(customCreated.id)
            assertEquals(null, AppStore.activeBotOverlayForm)
            assertTrue(AppStore.isBotChatForeground)
            assertTrue(AppStore.navigateBackInBotStack())
            assertTrue(AppStore.deleteBot(customCreated.id))

            AppStore.openCreateGroupPage()
            assertTrue(AppStore.isBotProfileForeground)
            assertEquals(BotOverlayForm.CREATE_GROUP, AppStore.activeBotOverlayForm)
            val createdViaForm = AppStore.createBotGroup(
                title = "表单独占群",
                memberBotIds = listOf("bot_chief", "bot_arch"),
                mode = GroupDiscussionMode.PARALLEL,
            )
            createdGroupId = createdViaForm.id
            assertEquals(null, AppStore.activeBotOverlayForm)
            assertEquals(createdViaForm.id, AppStore.activeBotConversationId)
            assertTrue(AppStore.deleteBotConversation(createdViaForm.id))
            createdGroupId = null
        } finally {
            createdGroupId?.let { gid -> AppStore.deleteBotConversation(gid) }
            if (AppStore.botById(tempBot.id) != null) AppStore.deleteBot(tempBot.id)
            if (AppStore.botById(tempBot2.id) != null) AppStore.deleteBot(tempBot2.id)
            AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
        }
    }

    @Test
    fun sessionThinkingProcessDeltasQueueSteerAndPersistenceRoundTrip() {
        val origMode = AppStore.midTurnSendMode
        val sess = AppStore.createSession(title = "AndroidProcessTest", projectId = null)
        AppStore.selectSession(sess.id)
        try {
            assertEquals(MidTurnSendMode.QUEUE, AppStore.midTurnSendMode)
            AppStore.setMidTurnSendMode(MidTurnSendMode.STEER)
            assertEquals(MidTurnSendMode.STEER, AppStore.midTurnSendMode)

            val settingsDelta = MiloWireCodec.decodeDelta(
                JSONObject(
                    """
                    {
                      "rev": 20,
                      "kind": "settings",
                      "settings": {
                        "defaultWorkspaceIsolation": "WORKTREE",
                        "defaultProjectsRootPath": "~/Workspace",
                        "worktreeLocationMode": "CENTRAL_CACHE",
                        "defaultBranchPrefix": "feat/",
                        "autoInitGitOnCreate": true,
                        "autoPullBeforeWorktree": true,
                        "midTurnSendMode": "QUEUE"
                      }
                    }
                    """.trimIndent(),
                ),
            )
            AppStore.applyRemoteDelta(settingsDelta)
            assertEquals(MidTurnSendMode.QUEUE, AppStore.midTurnSendMode)

            val si = AppStore.sessions.indexOfFirst { it.id == sess.id }
            val asstId = "msg_a_android_1"
            AppStore.sessions[si].messages.add(
                ChatMessage(
                    id = asstId,
                    isUser = false,
                    text = "",
                    timestamp = "刚刚",
                    providerName = "Antigravity",
                    modelName = "Gemini 4 Neon",
                ),
            )
            val seqBefore = AppStore.sessions[si].messageSeq
            val renderBefore = AppStore.sessions[si].renderRevision

            val t1 = MiloWireCodec.decodeDelta(
                JSONObject("""{"rev":21,"kind":"thinkingChunk","sessionId":"${sess.id}","messageId":"$asstId","textAppend":"第一步分析"}"""),
            )
            val t2 = MiloWireCodec.decodeDelta(
                JSONObject("""{"rev":22,"kind":"thinkingChunk","sessionId":"${sess.id}","messageId":"$asstId","textAppend":"->执行检查"}"""),
            )
            val p1 = MiloWireCodec.decodeDelta(
                JSONObject(
                    """{"rev":23,"kind":"sessionProcessStep","sessionId":"${sess.id}","messageId":"$asstId","processStep":{"uid":"tc_1","title":"执行命令 · git status","command":"run_command git status -sb","durationLabel":"运行中","outputLog":"","isWarning":false}}""",
                ),
            )
            val p2 = MiloWireCodec.decodeDelta(
                JSONObject(
                    """{"rev":24,"kind":"sessionProcessStep","sessionId":"${sess.id}","messageId":"$asstId","processStep":{"uid":"tc_1","title":"执行命令 · git status","command":"run_command","durationLabel":"完成","outputLog":"## main","isWarning":false}}""",
                ),
            )
            listOf(t1, t2, p1, p2).forEach { AppStore.applyRemoteDelta(it) }

            val afterSess = AppStore.sessions.first { it.id == sess.id }
            val afterMsg = afterSess.messages.first { it.id == asstId }
            assertEquals("第一步分析->执行检查", afterMsg.thinkingText)
            assertEquals(1, afterMsg.processSteps.size)
            assertEquals("run_command git status -sb", afterMsg.processSteps.first().command)
            assertEquals("完成", afterMsg.processSteps.first().durationLabel)
            assertEquals("## main", afterMsg.processSteps.first().outputLog)
            assertEquals(seqBefore, afterSess.messageSeq)
            assertTrue(afterSess.renderRevision >= renderBefore + 4)

            // Test MidTurnSendMode.QUEUE while running + promoteSessionQueuedPromptToSteer + removeSessionQueuedPrompt
            val liveIdx = AppStore.sessions.indexOfFirst { it.id == sess.id }
            AppStore.sessions[liveIdx] = AppStore.sessions[liveIdx].copy(isRunning = true)
            val msgCountBeforeQueue = AppStore.sessions[liveIdx].messages.size
            AppStore.sendChatMessage("排队追加跟进检查")
            val queuedSess = AppStore.sessions.first { it.id == sess.id }
            assertEquals(msgCountBeforeQueue, queuedSess.messages.size)
            assertEquals(1, queuedSess.queuedPrompts.size)
            assertEquals("排队追加跟进检查", queuedSess.queuedPrompts.first().text)

            // Wire codec round-trip preserves thinkingText, processSteps uid, queuedPrompts
            val encodedSess = MiloWireCodec.encodeSession(queuedSess)
            val decodedSess = MiloWireCodec.decodeSession(encodedSess)
            assertEquals("第一步分析->执行检查", decodedSess.messages.first { it.id == asstId }.thinkingText)
            assertEquals("tc_1", decodedSess.messages.first { it.id == asstId }.processSteps.first().uid)
            assertEquals(1, decodedSess.queuedPrompts.size)

            // Persistence v2 round-trip preserves midTurnSendMode, thinkingText, processSteps, queuedPrompts
            AppStore.setMidTurnSendMode(MidTurnSendMode.STEER)
            val snap = ChatPersistence.captureCurrentSnapshot()
            val baos = ByteArrayOutputStream()
            ChatPersistence.saveToStream(baos, snap)
            val restoredSnap = ChatPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))!!
            assertEquals(MidTurnSendMode.STEER, restoredSnap.midTurnSendMode)
            val restoredSess = restoredSnap.sessions.first { it.id == sess.id }
            assertEquals("第一步分析->执行检查", restoredSess.messages.first { it.id == asstId }.thinkingText)
            assertEquals("tc_1", restoredSess.messages.first { it.id == asstId }.processSteps.first().uid)
            assertEquals(1, restoredSess.queuedPrompts.size)

            // Promote queued prompt to steer
            val qpId = queuedSess.queuedPrompts.first().id
            assertTrue(AppStore.promoteSessionQueuedPromptToSteer(sess.id, qpId))
            val steeredSess = AppStore.sessions.first { it.id == sess.id }
            assertTrue(steeredSess.queuedPrompts.isEmpty())
            assertTrue(steeredSess.messages.any { it.isUser && it.text == "[引导当前任务] 排队追加跟进检查" })

            // Queue another & remove
            AppStore.setMidTurnSendMode(MidTurnSendMode.QUEUE)
            val idx2 = AppStore.sessions.indexOfFirst { it.id == sess.id }
            AppStore.sessions[idx2] = AppStore.sessions[idx2].copy(isRunning = true)
            AppStore.sendChatMessage("待移除的排队项")
            val qp2Id = AppStore.sessions.first { it.id == sess.id }.queuedPrompts.first().id
            assertTrue(AppStore.removeSessionQueuedPrompt(sess.id, qp2Id))
            assertTrue(AppStore.sessions.first { it.id == sess.id }.queuedPrompts.isEmpty())
        } finally {
            AppStore.deleteSession(sess.id)
            AppStore.setMidTurnSendMode(origMode)
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun configuredProvidersForSelectorFiltersUnconfiguredAndReconcilesDefaults() {
        val savedConfigs = AppStore.providerConfigs.toMap()
        val savedSubs = AppStore.providerSubscriptions.toList()
        val savedSessions = AppStore.sessions.toList()
        val savedDefaultProv = AppStore.defaultProviderName
        val savedDefaultModel = AppStore.defaultModelName
        val savedDefaultEffort = AppStore.defaultReasoningEffort
        val savedDefaultFast = AppStore.defaultFastMode
        val savedActiveId = AppStore.activeSessionId
        val blankSess = AppStore.createSession(projectId = null, title = "新对话")
        try {
            // Unconfigured cold state preserves default 4 providers fallback
            AppStore.providerConfigs = emptyMap()
            AppStore.providerSubscriptions.replaceAll { it.copy(authenticated = false, isEnabled = true) }
            assertEquals(AppStore.providers, AppStore.configuredProvidersForSelector())

            // Configuring only ChatGPT and Antigravity hides unconfigured providers
            AppStore.configureProvider(
                provider = "ChatGPT",
                apiKey = "sk-openai-test",
                baseUrl = "",
                defaultModel = "",
                customModels = emptyList(),
            )
            AppStore.configureProvider(
                provider = "Antigravity",
                apiKey = "sk-ag-test",
                baseUrl = "",
                defaultModel = "",
                customModels = emptyList(),
            )
            val selectable = AppStore.configuredProvidersForSelector()
            assertEquals(listOf("ChatGPT", "Antigravity"), selectable)

            // Default provider & blank sessions reconcile away from unconfigured Claude
            assertTrue(AppStore.defaultProviderName in selectable)
            val updatedBlank = AppStore.sessions.first { it.id == blankSess.id }
            assertTrue(updatedBlank.providerName in selectable)
        } finally {
            AppStore.deleteSession(blankSess.id)
            AppStore.providerConfigs = savedConfigs
            AppStore.providerSubscriptions.clear()
            AppStore.providerSubscriptions.addAll(savedSubs)
            AppStore.sessions.clear()
            AppStore.sessions.addAll(savedSessions)
            AppStore.setDefaultModelSelection(
                providerName = savedDefaultProv,
                modelName = savedDefaultModel,
                effort = savedDefaultEffort,
                fastMode = savedDefaultFast,
            )
            AppStore.selectSession(savedActiveId)
        }
    }

    @Test
    fun providerSelectorSlotWidthScalesProportionalForOneToFourAndScrollsBeyondFour() {
        assertEquals(800, computeProviderSlotWidthPx(innerTrackWidthPx = 800, providerCount = 1))
        assertEquals(400, computeProviderSlotWidthPx(innerTrackWidthPx = 800, providerCount = 2))
        assertEquals(266, computeProviderSlotWidthPx(innerTrackWidthPx = 800, providerCount = 3))
        assertEquals(200, computeProviderSlotWidthPx(innerTrackWidthPx = 800, providerCount = 4))
        assertEquals(200, computeProviderSlotWidthPx(innerTrackWidthPx = 800, providerCount = 5))
        assertEquals(200, computeProviderSlotWidthPx(innerTrackWidthPx = 800, providerCount = 6))
        assertEquals(0, computeProviderSlotWidthPx(innerTrackWidthPx = 0, providerCount = 2))
        assertEquals(0, computeProviderSlotWidthPx(innerTrackWidthPx = 800, providerCount = 0))
    }

    @Test
    fun modelSelectorCardHeightClampsScrollablePopoversAndPreservesEmbeddedNaturalHeight() {
        assertEquals(180, computeModelCardTargetHeightPx(naturalContentHeightPx = 180, maxAllowedHeightPx = 320, scrollable = true))
        assertEquals(320, computeModelCardTargetHeightPx(naturalContentHeightPx = 640, maxAllowedHeightPx = 320, scrollable = true))
        assertEquals(640, computeModelCardTargetHeightPx(naturalContentHeightPx = 640, maxAllowedHeightPx = 320, scrollable = false))
        assertEquals(220, computeModelCardTargetHeightPx(naturalContentHeightPx = 220, maxAllowedHeightPx = Int.MAX_VALUE, scrollable = true))
        assertEquals(0, computeModelCardTargetHeightPx(naturalContentHeightPx = -10, maxAllowedHeightPx = 320, scrollable = true))
    }

    @Test
    fun autoFitComposerModelLabelShrinksToAvoidOverflow() {
        val shortSize = computeAutoFitTextSizeSp(
            text = "GPT-5.4",
            availableWidthPx = 220f,
            maxSp = 12.5f,
            minSp = 9.0f,
        ) { sp -> 7 * sp * 1.4f }
        assertEquals(12.5f, shortSize, 0.01f)

        val mediumLongText = "Claude Sonnet 4.6 Extended"
        val mediumSize = computeAutoFitTextSizeSp(
            text = mediumLongText,
            availableWidthPx = 290f,
            maxSp = 12.5f,
            minSp = 9.0f,
        ) { sp -> mediumLongText.length * sp * 1.0f }
        assertTrue(mediumSize < 12.5f)
        assertTrue(mediumSize >= 9.0f)
        assertTrue(mediumLongText.length * mediumSize <= 290.05f)

        val ultraLongSize = computeAutoFitTextSizeSp(
            text = "Ultra-Long-Enterprise-Custom-Model-Identifier-v9",
            availableWidthPx = 120f,
            maxSp = 12.5f,
            minSp = 9.0f,
        ) { sp -> 50 * sp * 1.5f }
        assertEquals(9.0f, ultraLongSize, 0.01f)
    }

    @Test
    fun smoothEdgeFadeStopsAreC2MonotonicFromZeroToPlateau() {
        val baseColor = 0xFF123456.toInt()
        val (topColors, topStops) = buildSmoothEdgeFadeStops(
            baseColor = baseColor,
            maxAlpha = 0.95f,
            invertDirection = false,
            steps = 16,
        )
        assertEquals(16, topColors.size)
        assertEquals(16, topStops.size)
        assertEquals(0f, topStops.first(), 0.0001f)
        assertEquals(1f, topStops.last(), 0.0001f)
        assertEquals(0, (topColors.last() ushr 24) and 0xFF)
        assertTrue(((topColors.first() ushr 24) and 0xFF) >= 240)
        for (i in 1 until topColors.size) {
            assertTrue(topStops[i] > topStops[i - 1])
            val prevAlpha = (topColors[i - 1] ushr 24) and 0xFF
            val currAlpha = (topColors[i] ushr 24) and 0xFF
            assertTrue(currAlpha <= prevAlpha)
            assertEquals(0x123456, topColors[i] and 0x00FFFFFF)
        }

        val (botColors, botStops) = buildSmoothEdgeFadeStops(
            baseColor = baseColor,
            maxAlpha = 0.92f,
            invertDirection = true,
            steps = 16,
        )
        assertEquals(16, botColors.size)
        assertEquals(0, (botColors.first() ushr 24) and 0xFF)
        assertTrue(((botColors.last() ushr 24) and 0xFF) >= 230)
        for (i in 1 until botColors.size) {
            assertTrue(botStops[i] > botStops[i - 1])
            val prevAlpha = (botColors[i - 1] ushr 24) and 0xFF
            val currAlpha = (botColors[i] ushr 24) and 0xFF
            assertTrue(currAlpha >= prevAlpha)
        }
    }

    @Test
    fun userBubbleColorDefaultsToBlackSupportsPresetsCustomHexAndPersistence() {
        val savedPreset = AppStore.userBubblePreset
        val savedCustom = AppStore.customUserBubbleColor
        val savedTheme = AppStore.themeMode
        try {
            // New ChatGPT neutral palette defaults for canvas, voice circle, and user chat bubble
            AppStore.setThemeMode(ThemeMode.LIGHT)
            assertEquals(UserBubblePreset.OBSIDIAN, AppStore.userBubblePreset)
            assertEquals(0xFFF9F9F9.toInt(), AppTheme.Light.bgChat)
            assertEquals(0xFFF3F3F3.toInt(), AppTheme.Light.botBubbleIn)
            assertEquals(0xFFFFFFFF.toInt(), AppTheme.Light.composerBg)
            assertEquals(0xFF212121.toInt(), AppTheme.Dark.bgChat)
            assertEquals(0xFF2A2A2A.toInt(), AppTheme.Dark.botBubbleIn)
            assertEquals(0xFF303030.toInt(), AppTheme.Dark.composerBg)
            assertEquals(0xFF0D0D0D.toInt(), AppTheme.Light.voiceCircleBg)
            assertEquals(0xFF171717.toInt(), AppTheme.Dark.voiceCircleBg)
            assertEquals(0xFF171717.toInt(), AppStore.palette.userChatBubble)
            assertEquals(0xFFFFFFFF.toInt(), AppStore.palette.userChatBubbleText)
            assertTrue(AppStore.palette.userChatBubble != AppStore.palette.bgChat)

            // Preset switching updates both primary chat and Bot out bubbles
            AppStore.setUserBubblePreset(UserBubblePreset.OCEAN_BLUE)
            assertEquals(UserBubblePreset.OCEAN_BLUE.lightFill, AppStore.palette.userChatBubble)
            assertEquals(UserBubblePreset.OCEAN_BLUE.lightFill, AppStore.palette.wechatBubbleOut)
            assertEquals(0xFFFFFFFF.toInt(), AppStore.palette.userChatBubbleText)

            // Custom hex parsing + automatic contrasting ink
            val warmCream = parseBubbleHexColor("#FDE68A")!!
            assertEquals("#FDE68A", formatBubbleHexColor(warmCream))
            assertNull(parseBubbleHexColor("#12G456"))
            assertNull(parseBubbleHexColor("-12345"))
            AppStore.setCustomUserBubbleColor(warmCream)
            assertEquals(UserBubblePreset.CUSTOM, AppStore.userBubblePreset)
            assertEquals(warmCream, AppStore.palette.userChatBubble)
            assertEquals(0xFF0D0D0D.toInt(), AppStore.palette.userChatBubbleText)

            val deepSlate = parseBubbleHexColor("1E293B")!!
            assertEquals(0xFFFFFFFF.toInt(), computeContrastingBubbleTextColor(deepSlate))
            assertTrue(bubbleNeedsContrastOutline(0xFFFFFFFF.toInt(), AppTheme.Light.bgChat))
            assertFalse(bubbleNeedsContrastOutline(0xFF171717.toInt(), AppTheme.Light.bgChat))

            // Persistence v3 round-trip preserves preset and custom color
            AppStore.setCustomUserBubbleColor(deepSlate)
            val snap = ChatPersistence.captureCurrentSnapshot()
            val baos = ByteArrayOutputStream()
            ChatPersistence.saveToStream(baos, snap)
            val restored = ChatPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))!!
            assertEquals(UserBubblePreset.CUSTOM, restored.userBubblePreset)
            assertEquals(deepSlate, restored.customUserBubbleColor)
        } finally {
            AppStore.setThemeMode(savedTheme)
            AppStore.setCustomUserBubbleColor(savedCustom)
            AppStore.setUserBubblePreset(savedPreset)
        }
    }

    @Test
    fun streamingPacerSurrogateSafetyAndIncrementalMarkdownPrefixReuseWork() {
        val emojiStream = "\uD83D\uDE80\uD83D\uDD25\u2728 流式输出测试 \uD83D\uDC68\u200D\uD83D\uDCBB\uD83C\uDFAF"
        var cursor = 0
        var steps = 0
        while (cursor < emojiStream.length && steps < 64) {
            val next = ChatScrollMath.computeNextStreamCursor(cursor, emojiStream, dtMs = 8.33f)
            assertTrue("Expected monotonic advance from $cursor, got $next", next > cursor)
            assertTrue("Expected cursor <= length, got $next", next <= emojiStream.length)
            if (next < emojiStream.length) {
                assertFalse(
                    "Split UTF-16 high surrogate at $next in '$emojiStream'",
                    Character.isHighSurrogate(emojiStream[next - 1]),
                )
            }
            cursor = next
            steps++
        }
        assertEquals(emojiStream.length, cursor)

        // Large backlog should catch up substantially faster than tiny 1-char steps
        val largeTarget = "A".repeat(320)
        val fastStep = ChatScrollMath.computeNextStreamCursor(0, largeTarget, dtMs = 8.33f)
        val tinyTarget = "A".repeat(6)
        val gentleStep = ChatScrollMath.computeNextStreamCursor(0, tinyTarget, dtMs = 8.33f)
        assertTrue("Expected fast catch-up for large backlog ($fastStep > $gentleStep)", fastStep > gentleStep)

        // Incremental Markdown prefix reuse keeps finished blocks intact and invalidates only tail block
        val oldMd = "# Title\n\n```kotlin\nval x = 1\n```\n\nFirst line"
        val grownTailMd = "# Title\n\n```kotlin\nval x = 1\n```\n\nFirst line growing more words"
        val addedBlockMd = "# Title\n\n```kotlin\nval x = 1\n```\n\nFirst line growing more words\n\n## Next"
        val changedHeadMd = "# Changed Title\n\n```kotlin\nval x = 1\n```\n\nFirst line growing more words"

        val oldBlocks = ChatMarkdownRenderer.tokenizeBlocks(oldMd)
        val grownBlocks = ChatMarkdownRenderer.tokenizeBlocks(grownTailMd)
        val addedBlocks = ChatMarkdownRenderer.tokenizeBlocks(addedBlockMd)
        val changedHeadBlocks = ChatMarkdownRenderer.tokenizeBlocks(changedHeadMd)

        assertEquals(3, oldBlocks.size)
        assertEquals(2, ChatMarkdownRenderer.computeReusableMarkdownPrefixCount(oldBlocks, grownBlocks))
        assertEquals(3, ChatMarkdownRenderer.computeReusableMarkdownPrefixCount(grownBlocks, addedBlocks))
        assertEquals(addedBlocks.size, ChatMarkdownRenderer.computeReusableMarkdownPrefixCount(addedBlocks, addedBlocks))
        assertEquals(0, ChatMarkdownRenderer.computeReusableMarkdownPrefixCount(oldBlocks, changedHeadBlocks))
    }

    @Test
    fun topAtmosphericFadeZeroPlateauAndGentleSlopeWork() {
        assertEquals(1f, computeTopAtmosphericAlpha(0f), 1e-4f)
        assertEquals(0f, computeTopAtmosphericAlpha(1f), 1e-4f)
        val mid = computeTopAtmosphericAlpha(0.5f)
        assertTrue("Expected soft mid atmospheric alpha in 0.38..0.52, got $mid", mid in 0.38f..0.52f)

        val (colors, stops) = buildTopAtmosphericGradientStops(
            baseColor = 0xFFFFFFFF.toInt(),
            maxAlpha = 1f,
            topSolidFraction = 0f,
            steps = 64,
        )
        assertEquals(64, colors.size)
        assertEquals(64, stops.size)
        assertEquals(255, (colors.first() ushr 24) and 0xFF)
        assertEquals(0, (colors.last() ushr 24) and 0xFF)

        val alphaAt8 = (colors[8] ushr 24) and 0xFF
        assertTrue("Expected zero flat top plateau at stop 8 (<250), got $alphaAt8", alphaAt8 < 250)

        for (i in 1 until colors.size) {
            val prev = (colors[i - 1] ushr 24) and 0xFF
            val cur = (colors[i] ushr 24) and 0xFF
            assertTrue("Expected monotonic non-increasing alpha at $i ($prev -> $cur)", cur <= prev)
            assertTrue("Expected gentle per-step drop <= 12 at $i ($prev -> $cur)", prev - cur <= 12)
        }

        // Cross-stack parity gate: Chat, BotChatDetail, BotTab, BotProfile, and PanelTab must keep
        // zero solid top plateau (topSolidPx == 0f) so the C-infinity curve starts continuously from
        // y=0 (top bezel) down to topPx+height (exact v2.35.10 atmospheric fade).
        fun readUiFile(relPath: String): String = sequenceOf(
            java.io.File("src/main/java/com/nexusai/app/$relPath"),
            java.io.File("app/src/main/java/com/nexusai/app/$relPath"),
        ).first { it.exists() }.readText()

        val sessionTabSrc = readUiFile("ui/chat/SessionTabView.kt")
        assertFalse("SessionTabView must not add an opaque topSolidPx wall over status bar", sessionTabSrc.contains("topScrimView.topSolidPx = topPx.toFloat()"))
        val botChatSrc = readUiFile("ui/bot/BotChatDetailView.kt")
        assertFalse("BotChatDetailView must not add an opaque topSolidPx wall over status bar", botChatSrc.contains("topScrim.topSolidPx = topSafeInsetPx.toFloat()"))
        val panelTabSrc = readUiFile("ui/panel/PanelTabView.kt")
        assertTrue("PanelTabView must keep zero solid top plateau", panelTabSrc.contains("topScrim.topSolidPx = 0f"))
        assertFalse("PanelTabView must not add an opaque topSolidPx wall", panelTabSrc.contains("topScrim.topSolidPx = topPx.toFloat()"))
        assertFalse("PanelTabView must not add an extra +dp(50f) opaque plateau below status bar", panelTabSrc.contains("topScrim.topSolidPx = (topPx + dp(50f))"))
        val botTabSrc = readUiFile("ui/bot/BotTabView.kt")
        assertFalse("BotTabView must not add an opaque topSolidPx wall over status bar", botTabSrc.contains("topScrim.topSolidPx = topPx.toFloat()"))
        val botProfileSrc = readUiFile("ui/bot/BotProfileView.kt")
        assertFalse("BotProfileView must not add an opaque topSolidPx wall over status bar", botProfileSrc.contains("topScrim.topSolidPx = topPx.toFloat()"))
    }

    @Test
    fun markdownProseRunsMergeForCrossBlockSelectionAndSplitOnRichCards() {
        val sample = listOf(
            "## 凤凰木的寓意",
            "- 象征青春与离别",
            "1. 盛花期在毕业季",
            "> 叶如飞凰之羽，花若丹凤之冠。",
            "所以也被称为“毕业之花”。",
            "```kotlin\nprintln(\"Phoenix\")\n```",
            "- [x] 已收录",
            "---",
            "| 项目 | 说明 |\n| --- | --- |\n| 花期 | 夏季 |",
            "末尾说明段落。",
        ).joinToString("\n\n")

        val blocks = ChatMarkdownRenderer.tokenizeBlocks(sample)
        val units = ChatMarkdownRenderer.groupBlocksIntoRenderUnits(blocks)

        // Expected: [ProseRun(5 prose blocks), SingleBlock(Code), SingleBlock(Checklist), SingleBlock(Divider), SingleBlock(Table), ProseRun(1 tail)]
        assertEquals(6, units.size)
        val headProse = units[0] as? MdRenderUnit.ProseRun
        assertNotNull(headProse)
        assertEquals(5, headProse!!.blocks.size)
        assertTrue(headProse.blocks[0] is MdBlock.Heading)
        assertTrue(headProse.blocks[1] is MdBlock.ListItemBlock)
        assertTrue(headProse.blocks[2] is MdBlock.ListItemBlock)
        assertTrue(headProse.blocks[3] is MdBlock.QuoteBlock)
        assertTrue(headProse.blocks[4] is MdBlock.ParagraphBlock)

        assertTrue((units[1] as? MdRenderUnit.SingleBlock)?.block is MdBlock.CodeBlock)
        val checkUnit = (units[2] as? MdRenderUnit.SingleBlock)?.block as? MdBlock.ListItemBlock
        assertNotNull(checkUnit)
        assertTrue(checkUnit!!.isChecklist)
        assertTrue((units[3] as? MdRenderUnit.SingleBlock)?.block is MdBlock.DividerBlock)
        assertTrue((units[4] as? MdRenderUnit.SingleBlock)?.block is MdBlock.TableBlock)

        val tailProse = units[5] as? MdRenderUnit.ProseRun
        assertNotNull(tailProse)
        assertEquals(1, tailProse!!.blocks.size)
        assertTrue(tailProse.blocks[0] is MdBlock.ParagraphBlock)
    }

    @Test
    fun activeSessionNeverShowsUnreadDotAcrossLocalAndRemoteCompletions() {
        val origRemote = AppStore.isRemoteConnected
        val origActiveId = AppStore.activeSessionId
        val origSessions = AppStore.sessions.map { it.copy(messages = it.messages.toMutableList()) }
        val origProjects = AppStore.projects.toList()
        val origTiles = AppStore.pinnableTiles.toList()
        val origTasks = AppStore.scheduledTasks.toList()
        val origBots = AppStore.bots.toList()
        val origBotConvs = AppStore.botConversations.map { it.copy(messages = it.messages.toMutableList()) }
        val created = AppStore.createSession(projectId = null, title = "活跃会话未读测试")

        try {
            AppStore.selectSession(created.id)
            assertTrue(AppStore.isSessionActivelyViewed(created.id))

            // 1. Local completion of currently active standalone session must not set unread dot
            assertTrue(AppStore.completeRunningSession(created.id))
            val afterLocal = AppStore.sessions.first { it.id == created.id }
            assertFalse(afterLocal.hasUnreadCompletion)
            assertEquals(ActivityIndicatorState.NONE, AppStore.sessionActivityState(afterLocal))

            // 2. Remote sessionUpsert delta with hasUnreadCompletion=true must be suppressed & cleared while active
            val remoteDeltaJson = JSONObject().apply {
                put("rev", 99L)
                put("kind", "sessionUpsert")
                put(
                    "session",
                    MiloWireCodec.encodeSession(afterLocal.copy(hasUnreadCompletion = true, isRunning = false, updatedAt = "刚刚")),
                )
            }
            AppStore.applyRemoteDelta(MiloWireCodec.decodeDelta(remoteDeltaJson))
            val afterDelta = AppStore.sessions.first { it.id == created.id }
            assertFalse(afterDelta.hasUnreadCompletion)
            assertEquals(ActivityIndicatorState.NONE, AppStore.sessionActivityState(afterDelta))

            // 3. Even after switching away, the already-viewed session must not retroactively gain a dot
            AppStore.selectSession("sess_home")
            val afterSwitchAway = AppStore.sessions.first { it.id == created.id }
            assertFalse(afterSwitchAway.hasUnreadCompletion)
            assertEquals(ActivityIndicatorState.NONE, AppStore.sessionActivityState(afterSwitchAway))

            // 4. Remote snapshot arriving with hasUnreadCompletion=true on active project session also clears & suppresses dot
            AppStore.selectSession("sess_1")
            assertTrue(AppStore.isSessionActivelyViewed("sess_1"))
            val snapSessionsJson = org.json.JSONArray().apply {
                AppStore.sessions.forEach { s ->
                    val override = if (s.id == "sess_1") s.copy(hasUnreadCompletion = true) else s
                    put(MiloWireCodec.encodeSession(override))
                }
            }
            val snapJson = JSONObject().apply {
                put("rev", 0L)
                put("projects", org.json.JSONArray())
                put("sessions", snapSessionsJson)
            }
            AppStore.applyRemoteSnapshot(MiloWireCodec.decodeSnapshot(snapJson))
            val projSessAfterSnap = AppStore.sessions.first { it.id == "sess_1" }
            assertFalse(projSessAfterSnap.hasUnreadCompletion)
            assertEquals(ActivityIndicatorState.NONE, AppStore.sessionActivityState(projSessAfterSnap))

            // 5. Parent session with NEEDS_REVIEW child suppresses COMPLETED_DOT while parent is actively viewed,
            //    while preserving child NEEDS_REVIEW status until child itself is opened
            AppStore.sessions.clear()
            AppStore.sessions.addAll(origSessions.map { it.copy(messages = it.messages.toMutableList()) })
            val sa3Idx = AppStore.sessions.indexOfFirst { it.id == "sa_seed_3" }
            assertTrue(sa3Idx >= 0)
            AppStore.sessions[sa3Idx] = AppStore.sessions[sa3Idx].copy(
                isRunning = false,
                subagentStatus = SubAgentStatus.COMPLETED,
            )
            AppStore.selectSession("sess_free_multi")
            val parentViewed = AppStore.sessions.first { it.id == "sess_free_multi" }
            assertEquals(ActivityIndicatorState.NONE, AppStore.sessionActivityState(parentViewed))
            assertEquals(SubAgentStatus.NEEDS_REVIEW, AppStore.sessions.first { it.id == "sa_seed_2" }.subagentStatus)
        } finally {
            AppStore.clearHostWorkspaceCacheForTests()
            AppStore.isRemoteConnected = origRemote
            AppStore.projects.clear()
            AppStore.projects.addAll(origProjects)
            AppStore.pinnableTiles.clear()
            AppStore.pinnableTiles.addAll(origTiles)
            AppStore.scheduledTasks.clear()
            AppStore.scheduledTasks.addAll(origTasks)
            AppStore.bots.clear()
            AppStore.bots.addAll(origBots)
            AppStore.botConversations.clear()
            AppStore.botConversations.addAll(origBotConvs)
            AppStore.sessions.clear()
            AppStore.sessions.addAll(origSessions)
            AppStore.selectSession(origActiveId)
        }
    }

    @Test
    fun sessionTimeFormatterDisplaysRelativeTodayYesterdayAndSanitizesStaleRunning() {
        val zone = TimeZone.getTimeZone("Asia/Shanghai")
        val nowMs = Instant.parse("2026-11-30T17:30:00+08:00").toEpochMilli()

        fun makeSess(
            id: String = "sess_10",
            updatedAt: String = "刚刚",
            updatedAtMs: Long = 0L,
            messages: MutableList<ChatMessage> = mutableListOf(),
        ) = ChatSession(
            id = id,
            title = "时间格式测试",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = updatedAt,
            updatedAtMs = updatedAtMs,
            messages = messages,
        )

        // < 60s -> 刚刚
        assertEquals(
            "刚刚",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAtMs = nowMs - 25_000L),
                isRunning = false,
                nowMs = nowMs,
                zone = zone,
            ),
        )

        // 12 minutes ago -> 12分钟前
        assertEquals(
            "12分钟前",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAtMs = nowMs - 12L * 60_000L),
                isRunning = false,
                nowMs = nowMs,
                zone = zone,
            ),
        )

        // Earlier today -> 14:05 (without "今天" prefix)
        val today1405 = Instant.parse("2026-11-30T14:05:00+08:00").toEpochMilli()
        assertEquals(
            "14:05",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAtMs = today1405),
                isRunning = false,
                nowMs = nowMs,
                zone = zone,
            ),
        )

        // Yesterday -> 昨天 21:20
        val yesterday2120 = Instant.parse("2026-11-29T21:20:00+08:00").toEpochMilli()
        assertEquals(
            "昨天 21:20",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAtMs = yesterday2120),
                isRunning = false,
                nowMs = nowMs,
                zone = zone,
            ),
        )

        // Same year earlier -> 11月25日
        val nov25 = Instant.parse("2026-11-25T09:10:00+08:00").toEpochMilli()
        assertEquals(
            "11月25日",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAtMs = nov25),
                isRunning = false,
                nowMs = nowMs,
                zone = zone,
            ),
        )

        // Prior year -> 2025/12/18
        val dec18PrevYear = Instant.parse("2025-12-18T10:00:00+08:00").toEpochMilli()
        assertEquals(
            "2025/12/18",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAtMs = dec18PrevYear),
                isRunning = false,
                nowMs = nowMs,
                zone = zone,
            ),
        )

        // Legacy session backfill via embedded 13-digit epoch ms inside message ID
        val backfilled = makeSess(
            id = "sess_old",
            updatedAt = "刚刚",
            updatedAtMs = 0L,
            messages = mutableListOf(
                ChatMessage(id = "msg_a_2_$yesterday2120", isUser = false, text = "ok", timestamp = "刚刚"),
            ),
        )
        assertEquals(
            "昨天 21:20",
            SessionTimeFormatter.formatSessionSidebarTime(backfilled, isRunning = false, nowMs = nowMs, zone = zone),
        )

        // ISO-8601 updatedAt parsing -> 14:28 (without "今天" prefix)
        assertEquals(
            "14:28",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAt = "2026-11-30T14:28:20+08:00"),
                isRunning = false,
                nowMs = nowMs,
                zone = zone,
            ),
        )

        // Legacy "今天 09:15" label strips "今天 " prefix cleanly
        assertEquals(
            "09:15",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAt = "今天 09:15"),
                isRunning = false,
                nowMs = nowMs,
                zone = zone,
            ),
        )

        // Stale "进行中" when not running must be sanitized, whereas isRunning=true returns "进行中"
        assertEquals(
            "刚刚",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAt = "进行中"),
                isRunning = false,
                nowMs = nowMs,
                zone = zone,
            ),
        )
        assertEquals(
            "进行中",
            SessionTimeFormatter.formatSessionSidebarTime(
                makeSess(updatedAt = "刚刚", updatedAtMs = yesterday2120),
                isRunning = true,
                nowMs = nowMs,
                zone = zone,
            ),
        )

        // Persistence v4 round-trip preserves updatedAtMs & cleans stale "进行中" when not rawRunning
        val created = AppStore.createSession(projectId = null, title = "持久化时间戳测试")
        try {
            val cIdx = AppStore.sessions.indexOfFirst { it.id == created.id }
            assertTrue(cIdx >= 0)
            AppStore.sessions[cIdx] = AppStore.sessions[cIdx].copy(
                updatedAt = "进行中",
                updatedAtMs = yesterday2120,
                isRunning = false,
            )
            val snap = ChatPersistence.captureCurrentSnapshot()
            val baos = ByteArrayOutputStream()
            ChatPersistence.saveToStream(baos, snap)
            val restored = ChatPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))!!
            val restoredCreated = restored.sessions.first { it.id == created.id }
            assertEquals(yesterday2120, restoredCreated.updatedAtMs)
            assertEquals("刚刚", restoredCreated.updatedAt)
        } finally {
            AppStore.deleteSession(created.id)
            AppStore.selectSession("sess_home")
        }
    }

    @Test
    fun botConversationTimeFormatterPreventsStaleJustNowAndPreservesReadyState() {
        val zone = TimeZone.getTimeZone("Asia/Shanghai")
        val nowMs = Instant.parse("2026-12-04T03:40:00+08:00").toEpochMilli()
        val yesterday1100 = Instant.parse("2026-12-03T11:00:00+08:00").toEpochMilli()
        val today0115 = Instant.parse("2026-12-04T01:15:00+08:00").toEpochMilli()
        val dec01 = Instant.parse("2026-12-01T19:30:00+08:00").toEpochMilli()

        // 1. Historical Bot conversation whose raw lastTime was frozen at "刚刚" resolves real bubble time
        val chiefConv = BotConversation(
            botId = "bot_chief",
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                BotChatBubble(
                    id = "ba_1_$yesterday1100",
                    isFromUser = false,
                    text = "妥妥的！已经定好 今天上午11:00",
                    timestamp = "刚刚",
                    createdAtMs = yesterday1100,
                ),
            ),
        )
        assertEquals(
            "昨天 11:00",
            SessionTimeFormatter.formatBotConversationTime(chiefConv, nowMs = nowMs, zone = zone),
        )

        // 2. Group conversation resolves latest message across topics even when main messages list is empty
        val groupConv = BotConversation(
            botId = "bot_chief",
            unreadCount = 0,
            lastTime = "刚刚",
            kind = BotConvKind.GROUP,
            messages = mutableListOf(),
            topics = mutableListOf(
                BotGroupTopic(
                    id = "tp_1",
                    title = "闲聊",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bg_1_$today0115",
                            isFromUser = false,
                            text = "最终拍板的是你",
                            timestamp = "刚刚",
                            createdAtMs = today0115,
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            "01:15",
            SessionTimeFormatter.formatBotConversationTime(groupConv, nowMs = nowMs, zone = zone),
        )

        // 3. Wire decode with missing/zero createdAtMs recovers embedded epoch ms from ID (never stamps nowMs)
        val wireJson = org.json.JSONObject().apply {
            put("id", "bconv_pdf")
            put("botId", "bot_pdf")
            put("lastTime", "刚刚")
            put(
                "messages",
                org.json.JSONArray().put(
                    org.json.JSONObject().apply {
                        put("id", "ba_77_$dec01")
                        put("isFromUser", false)
                        put("text", "整篇文章翻来覆去")
                        put("timestamp", "刚刚")
                        put("createdAtMs", 0L)
                    },
                ),
            )
        }
        val decodedConv = MiloWireCodec.decodeBotConversation(wireJson)
        assertEquals(dec01, decodedConv.messages[0].createdAtMs)
        assertEquals(
            "12月1日",
            SessionTimeFormatter.formatBotConversationTime(decodedConv, nowMs = nowMs, zone = zone),
        )

        // 4. Empty seeded conversation with "就绪" or offline "未连接" preserves its status label
        val readyConv = BotConversation(
            botId = "bot_arch",
            unreadCount = 0,
            lastTime = "就绪",
            messages = mutableListOf(),
        )
        assertEquals("就绪", SessionTimeFormatter.formatBotConversationTime(readyConv, nowMs = nowMs, zone = zone))

        val offlineConv = BotConversation(
            botId = "bot_arch",
            unreadCount = 0,
            lastTime = "未连接",
            messages = mutableListOf(),
        )
        assertEquals("未连接", SessionTimeFormatter.formatBotConversationTime(offlineConv, nowMs = nowMs, zone = zone))

        // 5. BotPersistence v11 round-trip preserves updatedAtMs
        val persistConv = chiefConv.copy(id = "bconv_persist_ts", updatedAtMs = yesterday1100)
        val baos = ByteArrayOutputStream()
        com.nexusai.app.state.BotPersistence.saveToStream(baos, AppStore.bots.take(1), listOf(persistConv))
        val restored = com.nexusai.app.state.BotPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))!!
        assertEquals(yesterday1100, restored.second.first().updatedAtMs)
    }

    @Test
    fun traceHeaderSuppressesFalseFailureWhenAssistantRespondedNormally() {
        val exploratorySteps = listOf(
            BotProcessStep(
                title = "ls -la",
                command = "run_command ls -la",
                durationLabel = "已完成",
                outputLog = "ok",
                isWarning = false,
                uid = "s1",
            ),
            BotProcessStep(
                title = "File ~/.claude/history.jsonl",
                command = "read_file ~/.claude/history.jsonl",
                durationLabel = "失败",
                outputLog = "file does not exist",
                isWarning = true,
                uid = "s2",
            ),
        )

        // When model delivered a valid answer despite exploratory probe warning, header must NOT look like failed turn
        val answered = computeTraceHeaderPresentation(
            isStreaming = false,
            msgText = "虽然无法查看本地日志文件，但 RTX PRO 6000 渲染效果不佳常见有以下原因……",
            thinkingRaw = "分析渲染管线原因",
            steps = exploratorySteps,
        )
        assertFalse(answered.isFatalError)
        assertTrue(answered.hasStepWarning)
        assertEquals("已思考 · 运行 1 条命令 · 读取 1 个文件", answered.title)
        assertEquals("", answered.rightMeta)

        // When final answer is empty or is a fatal execution error prefix, header surfaces failure
        val failedEmpty = computeTraceHeaderPresentation(
            isStreaming = false,
            msgText = "",
            thinkingRaw = "",
            steps = exploratorySteps,
        )
        assertTrue(failedEmpty.isFatalError)
        assertEquals("失败", failedEmpty.rightMeta)

        val failedPrefix = computeTraceHeaderPresentation(
            isStreaming = false,
            msgText = "执行失败：exit status 1",
            thinkingRaw = "",
            steps = exploratorySteps,
        )
        assertTrue(failedPrefix.isFatalError)
        assertEquals("失败", failedPrefix.rightMeta)

        // Normal timed completed step preserves duration cleanly
        val timedOk = computeTraceHeaderPresentation(
            isStreaming = false,
            msgText = "已完成代码检查。",
            thinkingRaw = "",
            steps = listOf(
                BotProcessStep(
                    title = "go test ./...",
                    command = "go test ./...",
                    durationLabel = "0.42s",
                    outputLog = "PASS",
                    isWarning = false,
                    uid = "s3",
                ),
            ),
        )
        assertFalse(timedOk.isFatalError)
        assertEquals("0.42s", timedOk.rightMeta)
    }

    @Test
    fun reasoningTraceCommandCleaningThinkingSnippetsAndStreamingHeader() {
        // 1. Strip zsh/bash shell wrappers and user home paths
        assertEquals(
            "go clean -cache",
            cleanProcessCommandPreview("/bin/zsh -lc 'go clean -cache'"),
        )
        assertEquals(
            "du -sh \"~/Library/Caches\" \"~/Trash\" 2>/dev/null",
            cleanProcessCommandPreview(
                "/bin/zsh -lc 'du -sh \"\$HOME/Library/Caches\" \"\$HOME/Trash\" 2>/dev/null'",
            ),
        )
        assertEquals(
            "ls -la ~/Documents",
            cleanProcessCommandPreview("bash -c \"ls -la /Users/demo/Documents\""),
        )
        assertEquals(
            "git status -sb",
            cleanProcessCommandPreview("run_command git status -sb"),
        )
        val truncatedShell = cleanProcessCommandPreview(
            "/bin/zsh -lc 'for p in \"\$HOME/Library/Developer/Xcode/DerivedData\" \"\$HOME/Library/Logs\"",
            maxChars = 42,
        )
        assertFalse(truncatedShell.contains("/bin/zsh"))
        assertTrue(truncatedShell.startsWith("for p in \"~/Library/Developer"))
        assertTrue(truncatedShell.endsWith("…"))

        // 2. Extract latest non-empty thinking line without markdown symbols
        val snippet = extractLatestThinkingSnippet("## 第一步\n先检查 **缓存** 目录 `~/Library`\n\n```\n---")
        assertEquals("先检查 缓存 目录 ~/Library", snippet)

        // 3. Streaming summary formats generic shell titles into readable step summaries
        val step1 = BotProcessStep(
            title = "终端命令执行",
            command = "/bin/zsh -lc 'uv cache clean'",
            durationLabel = "运行中",
            outputLog = "",
            uid = "u1",
        )
        val step2 = BotProcessStep(
            title = "终端命令执行",
            command = "/bin/zsh -lc 'npm cache clean --force'",
            durationLabel = "exit 0",
            outputLog = "",
            uid = "u2",
        )
        assertEquals("终端命令 · uv cache clean", formatStreamingStepSummary(step1))

        val dupStep = BotProcessStep(
            title = "运行单元测试 · go test -race",
            command = "go test -race ./internal/server ./internal/orchestrator",
            durationLabel = "运行中",
            outputLog = "",
            uid = "u_dup",
        )
        val dupSummary = formatStreamingStepSummary(dupStep)
        assertTrue(dupSummary.startsWith("运行单元测试 · go test -race"))
        assertFalse("Should not duplicate command prefix: $dupSummary", dupSummary.contains("go test -race · go test -race"))

        // 4. Streaming header evolves across wait -> thinking -> steps -> completed without exit 0 noise
        val initialWait = computeTraceHeaderPresentation(
            isStreaming = true,
            msgText = "",
            thinkingRaw = "",
            steps = emptyList(),
        )
        assertEquals("思考中", initialWait.title)
        assertEquals("", initialWait.rightMeta)

        val thinkingCollapsed = computeTraceHeaderPresentation(
            isStreaming = true,
            msgText = "",
            thinkingRaw = "检查空间\n先统计 Homebrew 与 uv 缓存占用",
            steps = emptyList(),
            isExpanded = false,
        )
        assertEquals("思考 · 先统计 Homebrew 与 uv 缓存占用", thinkingCollapsed.title)
        assertEquals("", thinkingCollapsed.rightMeta)

        val thinkingExpanded = computeTraceHeaderPresentation(
            isStreaming = true,
            msgText = "",
            thinkingRaw = "检查空间\n先统计 Homebrew 与 uv 缓存占用",
            steps = emptyList(),
            isExpanded = true,
        )
        assertEquals("思考中", thinkingExpanded.title)

        // 5. Traces (thinking + tool calls) are always collapsed by default; expand only on explicit user tap
        assertFalse(
            "Pre-content wait must stay borderless collapsed",
            resolveEffectiveProcessExpanded(true, "", "", emptyList(), manuallyExpanded = false, manuallyCollapsedLive = false),
        )
        assertFalse(
            "Live thinking before prose must remain collapsed by default until tapped",
            resolveEffectiveProcessExpanded(true, "", "先分析上下文", emptyList(), manuallyExpanded = false, manuallyCollapsedLive = false),
        )
        assertFalse(
            "Running tool steps must remain collapsed by default until tapped",
            resolveEffectiveProcessExpanded(true, "", "先分析上下文", listOf(step1, step2), manuallyExpanded = false, manuallyCollapsedLive = false),
        )
        assertFalse(
            "Live thinking with prose must remain collapsed by default",
            resolveEffectiveProcessExpanded(true, "这是正文", "先分析上下文", emptyList(), manuallyExpanded = false, manuallyCollapsedLive = false),
        )
        assertFalse(
            "Manual live collapse must be respected",
            resolveEffectiveProcessExpanded(true, "", "先分析上下文", emptyList(), manuallyExpanded = false, manuallyCollapsedLive = true),
        )
        assertTrue(
            "Manual user tap while streaming must expand",
            resolveEffectiveProcessExpanded(true, "", "先分析上下文", listOf(step1, step2), manuallyExpanded = true, manuallyCollapsedLive = false),
        )
        assertTrue(
            "Manual expand after prose starts must be respected",
            resolveEffectiveProcessExpanded(true, "这是正文", "先分析上下文", emptyList(), manuallyExpanded = true, manuallyCollapsedLive = false),
        )
        assertNull(
            "Pre-content wait should not stack duplicate bottom status row",
            resolveBottomStreamingHint(true, "", "", emptyList(), hasInlineTools = false),
        )
        assertNull(
            "Actively flowing prose should not bounce a duplicate footer",
            resolveBottomStreamingHint(true, "正在流式输出的回答", "思路", emptyList(), hasInlineTools = false),
        )

        val runningSteps = computeTraceHeaderPresentation(
            isStreaming = true,
            msgText = "",
            thinkingRaw = "检查空间",
            steps = listOf(step1, step2),
        )
        assertEquals("终端命令 · npm cache clean --force", runningSteps.title)
        assertEquals("第 2 步", runningSteps.rightMeta)

        val completedExitZero = computeTraceHeaderPresentation(
            isStreaming = false,
            msgText = "已清理完成。",
            thinkingRaw = "检查空间",
            steps = listOf(step1, step2),
        )
        assertFalse(completedExitZero.isFatalError)
        assertEquals("已思考 · 运行 2 条命令", completedExitZero.title)
        assertEquals("", completedExitZero.rightMeta)
    }

    @Test
    fun defaultModelAndPermissionPersistIsolateFromSessionEditsAndSyncAcrossSnapshots() {
        val savedIsRemote = AppStore.isRemoteConnected
        val savedMidTurnMode = AppStore.midTurnSendMode
        val savedProjects = AppStore.projects.toList()
        val savedPinnableTiles = AppStore.pinnableTiles.toList()
        val savedDockItems = AppStore.dockItems.toList()
        val savedScheduledTasks = AppStore.scheduledTasks.toList()
        val savedBots = AppStore.bots.toList()
        val savedBotConvs = AppStore.botConversations.map { it.copy(messages = it.messages.toMutableList()) }
        val savedDevices = AppStore.connectedDevices.toList()
        val savedSubs = AppStore.providerSubscriptions.toList()
        val savedConfigs = AppStore.providerConfigs.toMap()
        val savedSessions = AppStore.sessions.map { it.copy(messages = it.messages.toMutableList()) }
        val savedActiveId = AppStore.activeSessionId
        val savedDefProv = AppStore.defaultProviderName
        val savedDefModel = AppStore.defaultModelName
        val savedDefEffort = AppStore.defaultReasoningEffort
        val savedDefPerm = AppStore.defaultModelPermission
        val savedDefFast = AppStore.defaultFastMode
        val savedDefPlan = AppStore.defaultPlanMode
        val savedDefMulti = AppStore.defaultMultiAgentMode
        val savedExpModel = AppStore.hasUserExplicitDefaultModel
        val savedExpPerm = AppStore.hasUserExplicitDefaultPermission
        var blankHomeId = savedActiveId
        try {
            // 1. Set explicit system defaults and verify untouched blank standalone session aligns immediately
            val blankHome = AppStore.openOrReuseBlankStandaloneSession()
            blankHomeId = blankHome.id
            AppStore.setDefaultModelSelection("ChatGPT", "GPT-5.4 Pro", ReasoningEffort.MAX, fastMode = true)
            AppStore.setDefaultPermission(ModelPermission.FULL_ACCESS)
            assertEquals("ChatGPT", AppStore.defaultProviderName)
            assertEquals("GPT-5.4 Pro", AppStore.defaultModelName)
            assertEquals(ReasoningEffort.MAX, AppStore.defaultReasoningEffort)
            assertEquals(ModelPermission.FULL_ACCESS, AppStore.defaultModelPermission)
            assertTrue(AppStore.hasUserExplicitDefaultModel)
            assertTrue(AppStore.hasUserExplicitDefaultPermission)

            val syncedBlankHome = AppStore.sessions.first { it.id == blankHome.id }
            assertEquals("ChatGPT", syncedBlankHome.providerName)
            assertEquals("GPT-5.4 Pro", syncedBlankHome.modelName)
            assertEquals(ModelPermission.FULL_ACCESS, syncedBlankHome.permission)

            // 2. Editing a specific session's model/permission/plan must NEVER overwrite global default model or permission
            val workSess = AppStore.createSession(projectId = null, title = "老会话")
            AppStore.sendChatMessage("先保留一条消息")
            AppStore.setActiveSessionModelConfig(
                providerName = "Claude",
                modelName = "Claude 4.6 Opus",
                effort = ReasoningEffort.LOW,
                permission = ModelPermission.READ_ONLY,
                targetSessionId = workSess.id,
                planMode = true,
            )
            AppStore.toggleSessionPlanMode(workSess.id)
            assertEquals("ChatGPT", AppStore.defaultProviderName)
            assertEquals("GPT-5.4 Pro", AppStore.defaultModelName)
            assertEquals(ReasoningEffort.MAX, AppStore.defaultReasoningEffort)
            assertEquals(ModelPermission.FULL_ACCESS, AppStore.defaultModelPermission)

            // 3. Changing defaults refreshes reused blank standalone & project sessions on "新对话"
            val sampleProjId = savedProjects.first().id
            val reusedBlank = AppStore.openOrReuseBlankStandaloneSession()
            val reusedProjBlank = AppStore.openOrReuseBlankProjectSession(sampleProjId)
            AppStore.setDefaultModelSelection("Antigravity", "Gemini 3.1 Pro", ReasoningEffort.HIGH, fastMode = false)
            AppStore.setDefaultPermission(ModelPermission.APPROVAL)
            val afterReuse = AppStore.openOrReuseBlankStandaloneSession()
            assertEquals(reusedBlank.id, afterReuse.id)
            assertEquals("Antigravity", afterReuse.providerName)
            assertEquals("Gemini 3.1 Pro", afterReuse.modelName)
            assertEquals(ModelPermission.APPROVAL, afterReuse.permission)

            val afterProjReuse = AppStore.openOrReuseBlankProjectSession(sampleProjId)
            assertEquals(reusedProjBlank.id, afterProjReuse.id)
            assertEquals("Antigravity", afterProjReuse.providerName)
            assertEquals("Gemini 3.1 Pro", afterProjReuse.modelName)
            assertEquals(ModelPermission.APPROVAL, afterProjReuse.permission)

            // 4. Persistence v5 round-trip preserves defaults & explicit flags when restored over changed in-memory defaults
            val baos = ByteArrayOutputStream()
            ChatPersistence.saveToStream(baos, ChatPersistence.captureCurrentSnapshot())
            val loaded = ChatPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))!!
            assertEquals("Antigravity", loaded.defaultProviderName)
            assertEquals("Gemini 3.1 Pro", loaded.defaultModelName)
            assertEquals(ModelPermission.APPROVAL, loaded.defaultModelPermission)
            assertTrue(loaded.hasUserExplicitDefaultModel)
            assertTrue(loaded.hasUserExplicitDefaultPermission)

            AppStore.setDefaultModelSelection("Claude", "Claude 4.6 Opus", ReasoningEffort.HIGH, fastMode = false)
            AppStore.setDefaultPermission(ModelPermission.READ_ONLY)
            AppStore.hasUserExplicitDefaultModel = false
            AppStore.hasUserExplicitDefaultPermission = false
            AppStore.restorePersistedChatState(loaded)
            assertEquals("Antigravity", AppStore.defaultProviderName)
            assertEquals("Gemini 3.1 Pro", AppStore.defaultModelName)
            assertEquals(ModelPermission.APPROVAL, AppStore.defaultModelPermission)
            assertTrue(AppStore.hasUserExplicitDefaultModel)
            assertTrue(AppStore.hasUserExplicitDefaultPermission)

            // 5. Partial remote snapshot (only Claude authenticated, no Antigravity yet, empty default in settings)
            // must NOT stomp user's explicit default model
            val snapJson = JSONObject(
                """
                {
                  "rev": 3,
                  "stateHash": "h1",
                  "hostInfo": { "serverId": "srv_1", "name": "Mac", "platform": "macOS", "osKind": "MACOS", "endpoints": [] },
                  "projects": [],
                  "sessions": [],
                  "bots": [],
                  "botConversations": [],
                  "scheduledTasks": [],
                  "providerSubscriptions": [
                    { "provider": "Claude", "cliLabel": "claude", "planLabel": "Max", "windowRemainingPercent": 100, "windowResetLabel": "", "isEnabled": true, "installed": true, "authenticated": true }
                  ],
                  "connectedHosts": [],
                  "settings": {
                    "defaultWorkspaceIsolation": "WORKTREE",
                    "defaultProjectsRootPath": "~/Workspace",
                    "worktreeLocationMode": "CENTRAL_CACHE",
                    "defaultBranchPrefix": "feat/",
                    "autoInitGitOnCreate": true,
                    "autoPullBeforeWorktree": true,
                    "midTurnSendMode": "QUEUE"
                  }
                }
                """.trimIndent(),
            )
            AppStore.applyRemoteSnapshot(MiloWireCodec.decodeSnapshot(snapJson))
            assertEquals("Antigravity", AppStore.defaultProviderName)
            assertEquals("Gemini 3.1 Pro", AppStore.defaultModelName)
            assertEquals(ModelPermission.APPROVAL, AppStore.defaultModelPermission)

            // 6. Remote snapshot with explicit settings syncs defaults cleanly
            val syncedSnapJson = JSONObject(
                """
                {
                  "rev": 4,
                  "stateHash": "h2",
                  "hostInfo": { "serverId": "srv_1", "name": "Mac", "platform": "macOS", "osKind": "MACOS", "endpoints": [] },
                  "projects": [],
                  "sessions": [],
                  "bots": [],
                  "botConversations": [],
                  "scheduledTasks": [],
                  "providerSubscriptions": [],
                  "connectedHosts": [],
                  "settings": {
                    "defaultWorkspaceIsolation": "WORKTREE",
                    "defaultProjectsRootPath": "~/Workspace",
                    "worktreeLocationMode": "CENTRAL_CACHE",
                    "defaultBranchPrefix": "feat/",
                    "autoInitGitOnCreate": true,
                    "autoPullBeforeWorktree": true,
                    "midTurnSendMode": "STEER",
                    "defaultProviderName": "ChatGPT",
                    "defaultModelName": "GPT-5.4",
                    "defaultReasoningEffort": "HIGH",
                    "defaultModelPermission": "FULL_ACCESS",
                    "defaultFastMode": true
                  }
                }
                """.trimIndent(),
            )
            AppStore.applyRemoteSnapshot(MiloWireCodec.decodeSnapshot(syncedSnapJson))
            assertEquals("ChatGPT", AppStore.defaultProviderName)
            assertEquals("GPT-5.4", AppStore.defaultModelName)
            assertEquals(ModelPermission.FULL_ACCESS, AppStore.defaultModelPermission)
            assertTrue(AppStore.defaultFastMode)
        } finally {
            AppStore.clearHostWorkspaceCacheForTests()
            AppStore.isRemoteConnected = savedIsRemote
            AppStore.setMidTurnSendMode(savedMidTurnMode)
            AppStore.projects.apply { clear(); addAll(savedProjects) }
            AppStore.pinnableTiles.apply { clear(); addAll(savedPinnableTiles) }
            AppStore.dockItems.apply { clear(); addAll(savedDockItems) }
            AppStore.scheduledTasks.apply { clear(); addAll(savedScheduledTasks) }
            AppStore.bots.apply { clear(); addAll(savedBots) }
            AppStore.botConversations.apply { clear(); addAll(savedBotConvs) }
            AppStore.connectedDevices.apply { clear(); addAll(savedDevices) }
            AppStore.providerSubscriptions.apply { clear(); addAll(savedSubs) }
            AppStore.providerConfigs = savedConfigs
            AppStore.resetModelCatalogForTests()
            AppStore.sessions.apply { clear(); addAll(savedSessions) }
            AppStore.setDefaultModelSelection(savedDefProv, savedDefModel, savedDefEffort, savedDefFast)
            AppStore.setDefaultPermission(savedDefPerm)
            if (AppStore.sessions.any { it.id == blankHomeId }) {
                AppStore.setSessionPlanMode(savedDefPlan, targetSessionId = blankHomeId)
                AppStore.setSessionMultiAgentMode(savedDefMulti, targetSessionId = blankHomeId)
            }
            AppStore.sessions.apply { clear(); addAll(savedSessions) }
            AppStore.hasUserExplicitDefaultModel = savedExpModel
            AppStore.hasUserExplicitDefaultPermission = savedExpPerm
            AppStore.selectSession(savedActiveId)
        }
    }

    @Test
    fun panelDockTilesIncludeProjectsChiefTasksAndMiniProgramsAndRouteCleanly() {
        val savedDock = AppStore.dockItems.toList()
        val savedActiveDock = AppStore.activeDockId
        val savedActiveSession = AppStore.activeSessionId
        try {
            val featureTargets = AppStore.pinnableTiles
                .filter { it.kind == PinnableKind.FEATURE }
                .map { it.targetId }
            assertTrue("feat_projects" in featureTargets)
            assertTrue("feat_chief" in featureTargets)
            assertTrue("feat_scheduled_tasks" in featureTargets)
            assertTrue("feat_miniprograms" in featureTargets)
            assertTrue("feat_drawing" in featureTargets)
            assertTrue("feat_voice" in featureTargets)
            assertTrue("feat_sandbox" in featureTargets)
            assertTrue("feat_research" in featureTargets)
            assertTrue(AppStore.miniPrograms.none { it.id == "mp_bench" })

            // Previewing an unpinned tile does not mutate dock items and tracks exit direction
            val mpTile = AppStore.pinnableTiles.first { it.targetId == "feat_miniprograms" }
            val dockSizeBefore = AppStore.dockItems.size
            AppStore.openPanelFeaturePreview(mpTile)
            assertEquals(AppStore.CORE_PANEL_ID, AppStore.activeDockId)
            assertEquals("feat_miniprograms", AppStore.previewFeatureTile?.targetId)
            assertFalse(AppStore.lastPanelPreviewExitWasBack)
            assertEquals(dockSizeBefore, AppStore.dockItems.size)
            assertTrue(AppStore.closePanelFeaturePreview())
            assertNull(AppStore.previewFeatureTile)
            assertTrue(AppStore.lastPanelPreviewExitWasBack)

            // Leaving preview via dock selection (e.g. pinning or sending to chat) clears back-exit flag
            AppStore.openPanelFeaturePreview(mpTile)
            assertFalse(AppStore.lastPanelPreviewExitWasBack)
            AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
            assertNull(AppStore.previewFeatureTile)
            assertFalse(AppStore.lastPanelPreviewExitWasBack)
            AppStore.selectDockItem(AppStore.CORE_PANEL_ID)

            // Pinning & selecting Mini-Programs and Scheduled Tasks
            val tasksTile = AppStore.pinnableTiles.first { it.targetId == "feat_scheduled_tasks" }
            assertTrue(AppStore.pinTileToDock(mpTile, AppStore.dockItems.size))
            assertTrue(AppStore.pinTileToDock(tasksTile, AppStore.dockItems.size))
            AppStore.selectDockItem("dock_feat_miniprograms")
            assertEquals("dock_feat_miniprograms", AppStore.activeDockId)
            AppStore.selectDockItem("dock_feat_scheduled_tasks")
            assertEquals("dock_feat_scheduled_tasks", AppStore.activeDockId)
            assertTrue(AppStore.unpinDockItem("dock_feat_miniprograms"))
            assertTrue(AppStore.unpinDockItem("dock_feat_scheduled_tasks"))

            // Pinning & selecting Projects preserves dock across opening & backing out of a project
            val projTile = AppStore.pinnableTiles.first { it.targetId == "feat_projects" }
            assertTrue(AppStore.pinTileToDock(projTile, AppStore.dockItems.size))
            AppStore.selectDockItem("dock_feat_projects")
            assertEquals("dock_feat_projects", AppStore.activeDockId)
            assertFalse(AppStore.isPushedWorkspaceDockActive())
            val firstProj = AppStore.projects.first()
            AppStore.openProjectOverview(firstProj.id, fromProjectsHub = false, preserveCurrentDock = true)
            assertEquals("dock_feat_projects", AppStore.activeDockId)
            assertTrue(AppStore.isPushedWorkspaceDockActive())
            assertTrue(AppStore.navigateBackWithinChatTab())
            assertEquals("dock_feat_projects", AppStore.activeDockId)
            assertFalse(AppStore.isPushedWorkspaceDockActive())
            assertTrue(AppStore.unpinDockItem("dock_feat_projects"))

            // Pinning & selecting Chief of Staff switches directly to a docked bottom-bar tab (no push overlay)
            val chiefTile = AppStore.pinnableTiles.first { it.targetId == "feat_chief" }
            val chiefConv = AppStore.resolveChiefConversation()!!
            chiefConv.unreadCount = 2
            assertTrue(AppStore.pinTileToDock(chiefTile, AppStore.dockItems.size))
            AppStore.selectDockItem(AppStore.CORE_PANEL_ID)
            AppStore.selectDockItem(AppStore.DOCK_CHIEF_ID)
            assertEquals(AppStore.DOCK_CHIEF_ID, AppStore.activeDockId)
            assertFalse("Pinned Chief tab must not trigger pushed overlay animation", AppStore.isBotPushedActive)
            assertTrue(AppStore.isDockedChiefTabActive)
            assertTrue(AppStore.isBotChatForeground)
            assertEquals(chiefConv.id, AppStore.activeBotConversationId)
            assertEquals(0, chiefConv.unreadCount)
            assertTrue(AppStore.isBotConversationActivelyViewed(chiefConv.id))

            // Opening Chief profile from docked tab preserves dock_feat_chief, and returning restores docked tab
            AppStore.openBotProfile(chiefConv.botId, fromChat = true)
            assertEquals(AppStore.DOCK_CHIEF_ID, AppStore.activeDockId)
            assertTrue(AppStore.isBotPushedActive)
            assertFalse(AppStore.isDockedChiefTabActive)
            AppStore.openBotConversation(chiefConv.id, fromProfile = true)
            assertEquals(AppStore.DOCK_CHIEF_ID, AppStore.activeDockId)
            assertFalse(AppStore.isBotPushedActive)
            assertTrue(AppStore.isDockedChiefTabActive)

            AppStore.openBotProfile(chiefConv.botId, fromChat = true)
            assertTrue(AppStore.navigateBackInBotStack())
            assertEquals(AppStore.DOCK_CHIEF_ID, AppStore.activeDockId)
            assertFalse(AppStore.isBotPushedActive)
            assertTrue(AppStore.isDockedChiefTabActive)

            // Unpinning active docked Chief tab returns to Panel
            assertTrue(AppStore.unpinDockItem(AppStore.DOCK_CHIEF_ID))
            assertEquals(AppStore.CORE_PANEL_ID, AppStore.activeDockId)
            assertFalse(AppStore.isDockedChiefTabActive)

            // Unpinned Chief preview from Panel still opens on pushed bot stack with back to Panel
            AppStore.openPanelFeaturePreview(chiefTile)
            assertTrue(AppStore.isBotPushedActive)
            assertEquals(AppStore.CORE_PANEL_ID, AppStore.activeDockId)
            assertTrue(AppStore.navigateBackInBotStack())
            assertFalse(AppStore.isBotPushedActive)
            assertEquals(AppStore.CORE_PANEL_ID, AppStore.activeDockId)
        } finally {
            AppStore.closePanelFeaturePreview()
            AppStore.dockItems.apply { clear(); addAll(savedDock) }
            AppStore.selectDockItem(savedActiveDock)
            AppStore.selectSession(savedActiveSession)
        }
    }

    @Test
    fun chiefAvatarStyleAndColorTracksLiveChiefBotAndFallback() {
        val savedBots = AppStore.bots.map { it.copy() }
        try {
            val chief = AppStore.resolveChiefBot()
            assertNotNull(chief)
            assertEquals(chief!!.avatarStyle to chief.avatarColor, AppStore.chiefAvatarStyleAndColor())

            AppStore.updateBotAvatar(chief.id, BotAvatarStyle.KITSUNE_FOX, 0xFF7357FF.toInt())
            assertEquals(BotAvatarStyle.KITSUNE_FOX to 0xFF7357FF.toInt(), AppStore.chiefAvatarStyleAndColor())

            AppStore.bots.clear()
            assertEquals(BotAvatarStyle.WISE_OWL to 0xFF171922.toInt(), AppStore.chiefAvatarStyleAndColor())
        } finally {
            AppStore.bots.clear()
            AppStore.bots.addAll(savedBots)
        }
    }

    @Test
    fun panelTilesOmitSubtitlesAndDockUsesChiefAvatarWithoutPinnedDot() {
        fun readSrc(rel: String): String {
            val direct = java.io.File("src/main/java/com/nexusai/app/$rel")
            val fromRoot = java.io.File("app/src/main/java/com/nexusai/app/$rel")
            val f = if (direct.exists()) direct else fromRoot
            assertTrue("Source file must exist: ${f.path}", f.exists())
            return f.readText()
        }

        val panelSrc = readSrc("ui/panel/PanelTabView.kt")
        assertTrue(panelSrc.contains("BotAvatarDrawable(chiefStyle, chiefColor)"))
        assertFalse("Panel tile cards must not render subtitles", panelSrc.contains("resolveTileSubtitle"))
        assertFalse("Panel tile cards must not render tile.subtitle", panelSrc.contains("MiloL10n.localize(tile.subtitle)"))
        assertTrue("Panel top bar must be fixed outside scrollView", panelSrc.contains("contentContainer.addView(floatingTopBar"))
        assertTrue("Panel top bar must render unified sidebar drawer icon", panelSrc.contains("AppIconDrawable(AppIcon.SIDEBAR, p.textPrimary"))
        assertFalse("Panel top bar must not render literal 面板 TextView title", panelSrc.contains("text = L(\"面板\", \"Panel\")"))
        assertFalse("Obsidian quota card must not render subscription average text", panelSrc.contains("项订阅均值"))
        assertFalse("Obsidian quota card must not render verbose 剩余额度 header", panelSrc.contains("L(\"剩余额度\", \"Remaining Quota\")"))
        assertFalse("Obsidian quota card must not render bottom token/lanes metrics", panelSrc.contains("L(\"累计 Token\", \"Total Tokens\")"))
        assertTrue("Obsidian quota card must select weekly remaining quota", panelSrc.contains("resolveWeeklyRemainingPercent(sub)"))

        val dockSrc = readSrc("ui/components/PrimaryBottomDockView.kt")
        assertTrue(dockSrc.contains("BotAvatarDrawable(chiefStyle, chiefColor)"))
        assertFalse("Dock tabs and drop targets must not render text", dockSrc.contains("TextView"))
        assertTrue("Icon-only dock tabs must have accessible labels", dockSrc.contains("contentDescription ="))
        assertTrue("Dock tabs must expose the selected state", dockSrc.contains("isSelected = isActive"))
        assertFalse("Pinned dock items must not render decorative top-right dots", dockSrc.contains("val dot = View(context)"))
        assertFalse("Pinned dock items must not render decorative 2.5dp radius dots", dockSrc.contains("dpF(2.5f)"))
        assertFalse("Pinned non-core dock items must not have fallback dot branch", dockSrc.contains("else if (!item.isCore)"))

        val dragSrc = readSrc("ui/components/TiboDragController.kt")
        assertTrue(dragSrc.contains("BotAvatarDrawable(chiefStyle, chiefColor)"))

        val mainSrc = readSrc("MainActivity.kt")
        assertTrue("MainActivity must mount dockedChiefChatView in screenHost with isDockedTab = true", mainSrc.contains("isDockedTab = true"))
        assertTrue("MainActivity must add dockedChiefChatView to screenHost", mainSrc.contains("screenHost.addView(dockedChiefChatView"))
    }

    @Test
    fun chiefRenameLegacyNormalizationAndBotFormsHandwritingGuard() {
        val savedBots = AppStore.bots.map { it.copy() }
        val savedConvs = AppStore.botConversations.map { it.copy() }
        try {
            // 1. Seeded chief bot uses "幕僚长" (never "幕僚长总控" or "幕僚长 · 总控")
            assertEquals("幕僚长", AppStore.botById("bot_chief")?.name)

            // 2. conversationDisplayName normalizes legacy non-custom chief titles while preserving custom titles
            val legacyConv = BotConversation(
                id = "bconv_legacy_chief_test",
                botId = "bot_missing_legacy",
                unreadCount = 0,
                lastTime = "刚刚",
                messages = mutableListOf(),
                title = "幕僚长总控",
                kind = BotConvKind.DISPATCHER,
                hasCustomTitle = false,
            )
            assertEquals("幕僚长", AppStore.conversationDisplayName(legacyConv))
            val legacyDotConv = legacyConv.copy(id = "bconv_legacy_dot_test", title = "幕僚长 · 总控")
            assertEquals("幕僚长", AppStore.conversationDisplayName(legacyDotConv))
            val customConv = legacyConv.copy(id = "bconv_custom_chief_test", title = "自定义调度室", hasCustomTitle = true)
            assertEquals("自定义调度室", AppStore.conversationDisplayName(customConv))

            // 3. Creating a DISPATCHER bot produces "幕僚长" welcome copy (never "幕僚长总控")
            val created = AppStore.createBot(
                name = "测试幕僚",
                roleTag = "总控",
                model = "Claude 4.6 Opus",
                soulPrompt = "全局协同",
                roleKind = BotRoleKind.DISPATCHER,
            )
            val createdConv = AppStore.botConversations.first { it.botId == created.id }
            val welcome = createdConv.messages.firstOrNull()?.text.orEmpty()
            assertTrue("Dispatcher welcome text must mention 幕僚长", welcome.contains("幕僚长"))
            assertFalse("Dispatcher welcome text must not mention 幕僚长总控", welcome.contains("幕僚长总控"))

            // 4. Static gate: BotProfileView EditTexts disable Android 14+ stylus auto-handwriting
            val direct = java.io.File("src/main/java/com/nexusai/app/ui/bot/BotProfileView.kt")
            val fromRoot = java.io.File("app/src/main/java/com/nexusai/app/ui/bot/BotProfileView.kt")
            val profileSrc = (if (direct.exists()) direct else fromRoot).readText()
            assertFalse("BotProfileView must not display 幕僚长总控", profileSrc.contains("幕僚长总控"))
            val editTextCount = Regex("""EditText\s*\(""").findAll(profileSrc).count()
            val handwritingGuardCount = Regex("""isAutoHandwritingEnabled\s*=\s*false""").findAll(profileSrc).count()
            assertTrue(
                "All EditText instances in BotProfileView ($editTextCount) should disable auto-handwriting ($handwritingGuardCount)",
                handwritingGuardCount >= editTextCount && editTextCount > 0,
            )
        } finally {
            AppStore.bots.clear()
            AppStore.bots.addAll(savedBots)
            AppStore.botConversations.clear()
            AppStore.botConversations.addAll(savedConvs)
        }
    }
}
