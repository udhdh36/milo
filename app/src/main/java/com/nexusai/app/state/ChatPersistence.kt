package com.nexusai.app.state

import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.model.AppLanguage
import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotDiffFile
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.ProcessStepArg
import com.nexusai.app.model.BotQueuedPrompt
import com.nexusai.app.model.BotReplyQuote
import com.nexusai.app.model.BotRunDiffCard
import com.nexusai.app.model.ChatFontScale
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.DockBarItem
import com.nexusai.app.model.DockItemKind
import com.nexusai.app.model.HapticConnectStyle
import com.nexusai.app.model.MidTurnSendMode
import com.nexusai.app.model.MiniProgramScheme
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ProjectItem
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.ScheduledTaskItem
import com.nexusai.app.model.SubAgentStatus
import com.nexusai.app.model.TaskRepeatCadence
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.UserBubblePreset
import com.nexusai.app.model.WorkspaceIsolationMode
import com.nexusai.app.model.WorktreeLocationMode
import android.os.Handler
import android.os.Looper
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dependency-free atomic binary persistence for the 「会话」 workspace:
 * projects, chat sessions (including subagents, drafts, staged attachments, locks, pins, archives),
 * scheduled tasks, and user preferences.
 */
object ChatPersistence {
    private const val MAGIC = 0x4D434854 // "MCHT"
    private const val VERSION = 15
    private const val FILE_NAME = "chat_workspace_v1.bin"

    data class Snapshot(
        val projects: List<ProjectItem>,
        val sessions: List<ChatSession>,
        val scheduledTasks: List<ScheduledTaskItem>,
        val activeSessionId: String,
        val lastStandaloneSessionId: String,
        val themeMode: ThemeMode,
        val chatFontScale: ChatFontScale,
        val codeWordWrap: Boolean,
        val defaultWorkspaceIsolation: WorkspaceIsolationMode,
        val defaultProjectsRootPath: String,
        val worktreeLocationMode: WorktreeLocationMode,
        val defaultBranchPrefix: String,
        val autoInitGitOnCreate: Boolean,
        val autoPullBeforeWorktree: Boolean,
        val hapticsEnabled: Boolean,
        val notifyOnApprovalRequired: Boolean,
        val notifyOnTaskComplete: Boolean,
        val keepBackgroundStreamAlive: Boolean,
        val defaultProviderName: String,
        val defaultModelName: String,
        val defaultReasoningEffort: ReasoningEffort,
        val defaultModelPermission: ModelPermission,
        val defaultFastMode: Boolean,
        val midTurnSendMode: MidTurnSendMode = MidTurnSendMode.QUEUE,
        val userBubblePreset: UserBubblePreset = UserBubblePreset.OBSIDIAN,
        val customUserBubbleColor: Int = 0xFF2563EB.toInt(),
        val hasUserExplicitDefaultModel: Boolean = false,
        val hasUserExplicitDefaultPermission: Boolean = false,
        val dockItems: List<DockBarItem> = emptyList(),
        val miniProgramScheme: MiniProgramScheme = MiniProgramScheme.DUAL_ACTIVE,
        val pluginEnabledStates: Map<String, Boolean> = emptyMap(),
        val showOtherDevices: Boolean = false,
        val appLanguage: AppLanguage = AppLanguage.ZH_CN,
        val themeOverrideSystemIsDark: Boolean? = null,
        val hapticConnectStyle: HapticConnectStyle = HapticConnectStyle.MAGNETIC,
    )

    @Volatile
    private var targetFile: File? = null

    @Volatile
    private var suppressSave: Boolean = false

    private val saveExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "milo-chat-persistence").apply { isDaemon = true }
    }
    private val mainHandler: Handler? = runCatching {
        Looper.getMainLooper()?.let { Handler(it) }
    }.getOrNull()
    private val scheduleLock = Any()
    private var pendingTask: ScheduledFuture<*>? = null
    private val dirty = AtomicBoolean(false)
    private var mainDebounceScheduled = false

    private val debouncedCaptureRunnable = Runnable {
        synchronized(scheduleLock) {
            mainDebounceScheduled = false
        }
        captureAndEnqueueWriteIfDirty()
    }

    fun init(filesDir: File) {
        val file = File(filesDir, FILE_NAME)
        targetFile = file
        if (!file.exists() || file.length() <= 0L) return
        val loaded = try {
            FileInputStream(file).use { fis ->
                loadFromStream(BufferedInputStream(fis, 64 * 1024))
            }
        } catch (_: Throwable) {
            null
        } ?: return
        suppressSave = true
        try {
            AppStore.restorePersistedChatState(loaded)
        } finally {
            suppressSave = false
        }
    }

    internal fun <T> withTempTargetFileForTests(file: File, block: () -> T): T {
        val prev = targetFile
        val prevDirty = dirty.get()
        targetFile = file
        dirty.set(false)
        return try {
            block()
        } finally {
            synchronized(scheduleLock) {
                pendingTask?.cancel(false)
                pendingTask = null
            }
            dirty.set(prevDirty)
            targetFile = prev
        }
    }

    internal fun isDirtyForTests(): Boolean = dirty.get()

    /**
     * Marks chat state dirty and schedules a single debounced snapshot capture.
     * Avoids synchronously deep-copying all sessions/messages on the main thread before debounce fires.
     */
    fun scheduleSave(delayMs: Long = 280L) {
        val file = targetFile ?: return
        if (suppressSave) return
        dirty.set(true)
        val h = mainHandler
        if (h != null) {
            synchronized(scheduleLock) {
                h.removeCallbacks(debouncedCaptureRunnable)
                mainDebounceScheduled = true
                h.postDelayed(debouncedCaptureRunnable, delayMs)
            }
        } else {
            synchronized(scheduleLock) {
                pendingTask?.cancel(false)
                pendingTask = saveExecutor.schedule({
                    if (!dirty.getAndSet(false)) return@schedule
                    val snapshot = captureCurrentSnapshot()
                    writeAtomically(file, snapshot)
                }, delayMs, TimeUnit.MILLISECONDS)
            }
        }
    }

    /** Captures any pending dirty state immediately (e.g., Activity.onStop) and writes atomically on disk thread. */
    fun flushNow() {
        val h = mainHandler
        synchronized(scheduleLock) {
            if (h != null && mainDebounceScheduled) {
                h.removeCallbacks(debouncedCaptureRunnable)
                mainDebounceScheduled = false
            }
            pendingTask?.cancel(false)
            pendingTask = null
        }
        captureAndEnqueueWriteIfDirty()
    }

    private fun captureAndEnqueueWriteIfDirty() {
        val file = targetFile ?: return
        if (suppressSave || !dirty.getAndSet(false)) return
        val snapshot = captureCurrentSnapshot()
        saveExecutor.execute {
            writeAtomically(file, snapshot)
        }
    }

    fun captureCurrentSnapshot(): Snapshot {
        val projectsSnap = ArrayList(AppStore.projects)
        val sessionsSnap = ArrayList<ChatSession>(AppStore.sessions.size).apply {
            for (s in AppStore.sessions) {
                val msgsSnap = ArrayList<ChatMessage>(s.messages.size)
                for (m in s.messages) {
                    // ChatMessage fields (including attachments, processSteps, runDiffCard) are deeply immutable vals;
                    // only BotApprovalCard carries a mutable `decision` var.
                    msgsSnap.add(
                        if (m.approvalCard == null) m else m.copy(approvalCard = m.approvalCard.copy()),
                    )
                }
                val queuedSnap = if (s.queuedPrompts.isEmpty()) {
                    emptyList()
                } else {
                    s.queuedPrompts.map { qp -> qp.copy(replyQuote = qp.replyQuote?.copy()) }
                }
                add(
                    s.copy(
                        messages = msgsSnap,
                        stagedAttachments = if (s.stagedAttachments.isEmpty()) emptyList() else ArrayList(s.stagedAttachments),
                        queuedPrompts = queuedSnap,
                    ),
                )
            }
        }
        val tasksSnap = ArrayList(AppStore.scheduledTasks)
        return Snapshot(
            projects = projectsSnap,
            sessions = sessionsSnap,
            scheduledTasks = tasksSnap,
            activeSessionId = AppStore.activeSessionId,
            lastStandaloneSessionId = AppStore.currentLastStandaloneSessionId(),
            themeMode = AppStore.themeMode,
            chatFontScale = AppStore.chatFontScale,
            codeWordWrap = AppStore.codeWordWrap,
            defaultWorkspaceIsolation = AppStore.defaultWorkspaceIsolation,
            defaultProjectsRootPath = AppStore.defaultProjectsRootPath,
            worktreeLocationMode = AppStore.worktreeLocationMode,
            defaultBranchPrefix = AppStore.defaultBranchPrefix,
            autoInitGitOnCreate = AppStore.autoInitGitOnCreate,
            autoPullBeforeWorktree = AppStore.autoPullBeforeWorktree,
            hapticsEnabled = AppStore.hapticsEnabled,
            notifyOnApprovalRequired = AppStore.notifyOnApprovalRequired,
            notifyOnTaskComplete = AppStore.notifyOnTaskComplete,
            keepBackgroundStreamAlive = AppStore.keepBackgroundStreamAlive,
            defaultProviderName = AppStore.defaultProviderName,
            defaultModelName = AppStore.defaultModelName,
            defaultReasoningEffort = AppStore.defaultReasoningEffort,
            defaultModelPermission = AppStore.defaultModelPermission,
            defaultFastMode = AppStore.defaultFastMode,
            midTurnSendMode = AppStore.midTurnSendMode,
            userBubblePreset = AppStore.userBubblePreset,
            customUserBubbleColor = AppStore.customUserBubbleColor,
            hasUserExplicitDefaultModel = AppStore.hasUserExplicitDefaultModel,
            hasUserExplicitDefaultPermission = AppStore.hasUserExplicitDefaultPermission,
            dockItems = AppStore.dockItems.map { it.copy() },
            miniProgramScheme = AppStore.miniProgramScheme,
            pluginEnabledStates = AppStore.plugins.associate { it.id to it.isEnabled },
            showOtherDevices = AppStore.showOtherDevices,
            appLanguage = AppStore.appLanguage,
            themeOverrideSystemIsDark = AppStore.themeOverrideSystemIsDark,
            hapticConnectStyle = AppStore.hapticConnectStyle,
        )
    }

    private fun writeAtomically(file: File, snapshot: Snapshot) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            FileOutputStream(tmp).use { fos ->
                val bos = BufferedOutputStream(fos, 64 * 1024)
                saveToStream(bos, snapshot)
                bos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Throwable) {
                }
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    fun saveToStream(out: OutputStream, snap: Snapshot) {
        val dos = DataOutputStream(out)
        dos.writeInt(MAGIC)
        dos.writeInt(VERSION)

        dos.writeInt(snap.projects.size)
        for (p in snap.projects) {
            dos.writeLongString(p.id)
            dos.writeLongString(p.name)
            dos.writeLongString(p.branch)
            dos.writeLongString(p.subtitle)
            dos.writeInt(p.accentColor)
            dos.writeBoolean(p.isPinned)
            dos.writeLongString(p.workspacePath)
            dos.writeNullableString(p.sectionName)
        }

        dos.writeInt(snap.sessions.size)
        for (s in snap.sessions) {
            writeSession(dos, s)
        }

        dos.writeInt(snap.scheduledTasks.size)
        for (t in snap.scheduledTasks) {
            dos.writeLongString(t.id)
            dos.writeLongString(t.sessionId)
            dos.writeLongString(t.title)
            dos.writeLongString(t.prompt)
            dos.writeLongString(t.cadence.name)
            dos.writeLongString(t.timeLabel)
            dos.writeLongString(t.modelName)
            dos.writeBoolean(t.isEnabled)
            dos.writeLongString(t.nextRunLabel)
            dos.writeNullableString(t.lastRunLabel)
        }

        dos.writeLongString(snap.activeSessionId)
        dos.writeLongString(snap.lastStandaloneSessionId)
        dos.writeLongString(snap.themeMode.name)
        dos.writeLongString(snap.chatFontScale.name)
        dos.writeBoolean(snap.codeWordWrap)
        dos.writeLongString(snap.defaultWorkspaceIsolation.name)
        dos.writeLongString(snap.defaultProjectsRootPath)
        dos.writeLongString(snap.worktreeLocationMode.name)
        dos.writeLongString(snap.defaultBranchPrefix)
        dos.writeBoolean(snap.autoInitGitOnCreate)
        dos.writeBoolean(snap.autoPullBeforeWorktree)
        dos.writeBoolean(snap.hapticsEnabled)
        dos.writeBoolean(snap.notifyOnApprovalRequired)
        dos.writeBoolean(snap.notifyOnTaskComplete)
        dos.writeBoolean(snap.keepBackgroundStreamAlive)
        dos.writeLongString(snap.defaultProviderName)
        dos.writeLongString(snap.defaultModelName)
        dos.writeLongString(snap.defaultReasoningEffort.name)
        dos.writeLongString(snap.defaultModelPermission.name)
        dos.writeBoolean(snap.defaultFastMode)
        dos.writeLongString(snap.midTurnSendMode.name)
        dos.writeLongString(snap.userBubblePreset.name)
        dos.writeInt(snap.customUserBubbleColor)
        dos.writeBoolean(snap.hasUserExplicitDefaultModel)
        dos.writeBoolean(snap.hasUserExplicitDefaultPermission)
        // v7: persisted dock pins/order, mini-program scheme, plugin toggles, and showOtherDevices
        dos.writeInt(snap.dockItems.size)
        for (item in snap.dockItems) {
            dos.writeLongString(item.id)
            dos.writeLongString(item.title)
            dos.writeLongString(item.icon.name)
            dos.writeLongString(item.kind.name)
            dos.writeInt(item.accentColor)
            dos.writeLongString(item.targetId)
        }
        dos.writeLongString(snap.miniProgramScheme.name)
        dos.writeInt(snap.pluginEnabledStates.size)
        for ((k, v) in snap.pluginEnabledStates) {
            dos.writeLongString(k)
            dos.writeBoolean(v)
        }
        dos.writeBoolean(snap.showOtherDevices)
        // v11: persisted app language preference
        dos.writeLongString(snap.appLanguage.name)
        // v13: OS dark-mode baseline recorded when manual LIGHT/DARK override was set
        dos.writeByte(
            when (snap.themeOverrideSystemIsDark) {
                null -> -1
                false -> 0
                true -> 1
            },
        )
        // v14: persisted model-connected haptic feel style
        dos.writeLongString(snap.hapticConnectStyle.name)
        dos.flush()
    }

    fun loadFromStream(inp: InputStream): Snapshot? {
        val dis = DataInputStream(inp)
        if (dis.readInt() != MAGIC) return null
        val version = dis.readInt()
        if (version !in 1..VERSION) return null

        val projCount = dis.readInt().coerceIn(0, 2_000)
        val projects = ArrayList<ProjectItem>(projCount)
        repeat(projCount) {
            projects.add(
                ProjectItem(
                    id = dis.readLongString(),
                    name = dis.readLongString(),
                    branch = dis.readLongString(),
                    subtitle = dis.readLongString(),
                    accentColor = dis.readInt(),
                    isPinned = dis.readBoolean(),
                    workspacePath = dis.readLongString(),
                    sectionName = if (version >= 10) dis.readNullableString() else null,
                ),
            )
        }

        val sessCount = dis.readInt().coerceIn(0, 5_000)
        val sessions = ArrayList<ChatSession>(sessCount)
        repeat(sessCount) {
            sessions.add(AppStore.sanitizeSessionReplayDuplicates(readSession(dis, version)))
        }
        if (sessions.isEmpty()) return null

        val taskCount = dis.readInt().coerceIn(0, 2_000)
        val tasks = ArrayList<ScheduledTaskItem>(taskCount)
        repeat(taskCount) {
            val id = dis.readLongString()
            val sessionId = dis.readLongString()
            val title = dis.readLongString()
            val prompt = dis.readLongString()
            val cadName = dis.readLongString()
            val timeLabel = dis.readLongString()
            val modelName = dis.readLongString()
            val isEnabled = dis.readBoolean()
            val nextRunLabel = dis.readLongString()
            val lastRunLabel = dis.readNullableString()
            tasks.add(
                ScheduledTaskItem(
                    id = id,
                    sessionId = sessionId,
                    title = title,
                    prompt = prompt,
                    cadence = TaskRepeatCadence.entries.firstOrNull { it.name == cadName } ?: TaskRepeatCadence.DAILY,
                    timeLabel = timeLabel,
                    modelName = modelName,
                    isEnabled = isEnabled,
                    nextRunLabel = nextRunLabel,
                    lastRunLabel = lastRunLabel,
                ),
            )
        }

        val activeSessionId = dis.readLongString()
        val lastStandaloneSessionId = dis.readLongString()
        val themeName = dis.readLongString()
        val scaleName = dis.readLongString()
        val codeWordWrap = dis.readBoolean()
        val isoName = dis.readLongString()
        val rootPath = dis.readLongString()
        val wtName = dis.readLongString()
        val branchPrefix = dis.readLongString()
        val autoInit = dis.readBoolean()
        val autoPull = dis.readBoolean()
        val haptics = dis.readBoolean()
        val notifyAppr = dis.readBoolean()
        val notifyDone = dis.readBoolean()
        val keepAlive = dis.readBoolean()
        val defProv = dis.readLongString()
        val defModel = dis.readLongString()
        val defEffortName = dis.readLongString()
        val defPermName = dis.readLongString()
        val defFast = dis.readBoolean()
        val midTurnModeName = if (version >= 2) dis.readLongString() else "QUEUE"
        val bubblePresetName = if (version >= 3) dis.readLongString() else UserBubblePreset.OBSIDIAN.name
        val customBubbleColor = if (version >= 3) dis.readInt() else 0xFF2563EB.toInt()

        val cleanDefProv = defProv.ifBlank { "Claude" }
        val cleanDefModel = defModel.ifBlank { "Claude 4.6 Opus" }
        val resolvedDefPerm = ModelPermission.entries.firstOrNull { it.name == defPermName }
            ?: ModelPermission.AUTO_EDIT
        val hasExplicitModel = if (version >= 5) {
            dis.readBoolean()
        } else {
            cleanDefProv != "Claude" || cleanDefModel != "Claude 4.6 Opus"
        }
        val hasExplicitPerm = if (version >= 5) {
            dis.readBoolean()
        } else {
            defPermName.isNotBlank() && resolvedDefPerm != ModelPermission.AUTO_EDIT
        }

        val loadedDockItems = if (version >= 7) {
            val dockCount = dis.readInt().coerceIn(0, 16)
            buildList(dockCount) {
                repeat(dockCount) {
                    val dId = dis.readLongString()
                    val dTitle = dis.readLongString()
                    val dIconName = dis.readLongString()
                    val dKindName = dis.readLongString()
                    val dAccent = dis.readInt()
                    val dTargetId = dis.readLongString()
                    val dIcon = AppIcon.entries.firstOrNull { it.name == dIconName } ?: AppIcon.PANEL
                    val dKind = DockItemKind.entries.firstOrNull { it.name == dKindName } ?: DockItemKind.PINNED_FEATURE
                    add(
                        DockBarItem(
                            id = dId,
                            title = dTitle,
                            icon = dIcon,
                            kind = dKind,
                            accentColor = dAccent,
                            targetId = dTargetId,
                        ),
                    )
                }
            }
        } else {
            emptyList()
        }
        val loadedScheme = if (version >= 7) {
            val schemeName = dis.readLongString()
            MiniProgramScheme.entries.firstOrNull { it.name == schemeName } ?: MiniProgramScheme.DUAL_ACTIVE
        } else {
            MiniProgramScheme.DUAL_ACTIVE
        }
        val loadedPlugins = if (version >= 7) {
            val pCount = dis.readInt().coerceIn(0, 200)
            LinkedHashMap<String, Boolean>(pCount).apply {
                repeat(pCount) {
                    val pid = dis.readLongString()
                    val enabled = dis.readBoolean()
                    put(pid, enabled)
                }
            }
        } else {
            emptyMap()
        }
        val loadedShowOtherDevices = if (version >= 7) dis.readBoolean() else false
        val loadedAppLanguage = if (version >= 11) {
            val langName = dis.readLongString()
            AppLanguage.entries.firstOrNull { it.name == langName } ?: AppLanguage.ZH_CN
        } else {
            AppLanguage.ZH_CN
        }
        val loadedThemeOverrideBaseline: Boolean? = if (version >= 13) {
            when (dis.readByte().toInt()) {
                0 -> false
                1 -> true
                else -> null
            }
        } else {
            null
        }

        val loadedHapticConnectStyle = if (version >= 14) {
            val styleName = dis.readLongString()
            HapticConnectStyle.entries.firstOrNull { it.name == styleName } ?: HapticConnectStyle.MAGNETIC
        } else {
            HapticConnectStyle.MAGNETIC
        }

        HapticsEngine.isEnabled = haptics
        HapticsEngine.connectStyle = loadedHapticConnectStyle

        return Snapshot(
            projects = projects,
            sessions = sessions,
            scheduledTasks = tasks,
            activeSessionId = activeSessionId,
            lastStandaloneSessionId = lastStandaloneSessionId,
            themeMode = ThemeMode.entries.firstOrNull { it.name == themeName } ?: ThemeMode.SYSTEM,
            chatFontScale = ChatFontScale.entries.firstOrNull { it.name == scaleName } ?: ChatFontScale.STANDARD,
            codeWordWrap = codeWordWrap,
            defaultWorkspaceIsolation = WorkspaceIsolationMode.entries.firstOrNull { it.name == isoName }
                ?: WorkspaceIsolationMode.WORKTREE,
            defaultProjectsRootPath = rootPath.ifBlank { "~/Workspace" },
            worktreeLocationMode = WorktreeLocationMode.entries.firstOrNull { it.name == wtName }
                ?: WorktreeLocationMode.CENTRAL_CACHE,
            defaultBranchPrefix = branchPrefix.ifBlank { "feat/" },
            autoInitGitOnCreate = autoInit,
            autoPullBeforeWorktree = autoPull,
            hapticsEnabled = haptics,
            notifyOnApprovalRequired = notifyAppr,
            notifyOnTaskComplete = notifyDone,
            keepBackgroundStreamAlive = keepAlive,
            defaultProviderName = cleanDefProv,
            defaultModelName = cleanDefModel,
            defaultReasoningEffort = ReasoningEffort.entries.firstOrNull { it.name == defEffortName }
                ?: ReasoningEffort.HIGH,
            defaultModelPermission = resolvedDefPerm,
            defaultFastMode = defFast,
            midTurnSendMode = MidTurnSendMode.entries.firstOrNull { it.name == midTurnModeName }
                ?: MidTurnSendMode.QUEUE,
            userBubblePreset = UserBubblePreset.entries.firstOrNull { it.name == bubblePresetName }
                ?: UserBubblePreset.OBSIDIAN,
            customUserBubbleColor = customBubbleColor or 0xFF000000.toInt(),
            hasUserExplicitDefaultModel = hasExplicitModel,
            hasUserExplicitDefaultPermission = hasExplicitPerm,
            dockItems = loadedDockItems,
            miniProgramScheme = loadedScheme,
            pluginEnabledStates = loadedPlugins,
            showOtherDevices = loadedShowOtherDevices,
            appLanguage = loadedAppLanguage,
            themeOverrideSystemIsDark = loadedThemeOverrideBaseline,
            hapticConnectStyle = loadedHapticConnectStyle,
        )
    }

    private fun writeSession(dos: DataOutputStream, s: ChatSession) {
        dos.writeLongString(s.id)
        dos.writeLongString(s.title)
        dos.writeNullableString(s.projectId)
        dos.writeLongString(s.groupLabel)
        dos.writeLongString(s.modelName)
        dos.writeLongString(s.updatedAt)
        dos.writeInt(s.messages.size)
        for (m in s.messages) {
            dos.writeLongString(m.id)
            dos.writeBoolean(m.isUser)
            dos.writeLongString(m.text)
            dos.writeLongString(m.timestamp)
            dos.writeNullableString(m.codeSnippet)
            dos.writeNullableString(m.codeLanguage)
            dos.writeNullableString(m.modelTag)
            writeAttachmentList(dos, m.attachments)
            dos.writeNullableString(m.providerName)
            dos.writeNullableString(m.modelName)
            dos.writeNullableString(m.effortLabel)
            dos.writeNullableString(m.thinkingText)
            dos.writeInt(m.processSteps.size)
            for (st in m.processSteps) {
                dos.writeLongString(st.title)
                dos.writeLongString(st.command)
                dos.writeLongString(st.durationLabel)
                dos.writeLongString(st.outputLog)
                dos.writeBoolean(st.isWarning)
                dos.writeLongString(st.uid)
                // v12: structured tool metadata & inline text offset
                dos.writeLongString(st.status)
                dos.writeLongString(st.toolKind)
                dos.writeLongString(st.toolName)
                dos.writeLongString(st.target)
                dos.writeInt(st.argsSummary.size)
                for (arg in st.argsSummary) {
                    dos.writeLongString(arg.key)
                    dos.writeLongString(arg.value)
                }
                dos.writeLong(st.startedAtMs)
                dos.writeLong(st.durationMs)
                dos.writeInt(st.afterTextOffset ?: -1)
            }
            // v8: persist approvalCard & runDiffCard on ChatMessage
            val ac = m.approvalCard
            if (ac == null) {
                dos.writeBoolean(false)
            } else {
                dos.writeBoolean(true)
                dos.writeLongString(ac.id)
                dos.writeLongString(ac.title)
                dos.writeLongString(ac.hostName)
                dos.writeLongString(ac.commandPreview)
                dos.writeLongString(ac.riskLabel)
                dos.writeLongString(ac.decision.name)
            }
            val dc = m.runDiffCard
            if (dc == null) {
                dos.writeBoolean(false)
            } else {
                dos.writeBoolean(true)
                dos.writeLongString(dc.summary)
                dos.writeInt(dc.files.size)
                for (f in dc.files) {
                    dos.writeLongString(f.path)
                    dos.writeInt(f.additions)
                    dos.writeInt(f.deletions)
                    dos.writeLongString(f.diffSnippet)
                }
            }
        }
        dos.writeLongString(s.providerName)
        dos.writeLongString(s.reasoningEffort.name)
        dos.writeLongString(s.permission.name)
        dos.writeBoolean(s.fastMode)
        dos.writeBoolean(s.planMode)
        dos.writeBoolean(s.multiAgentMode)
        dos.writeNullableString(s.forkedFromLabel)
        dos.writeInt(s.compactedTokensSaved)
        dos.writeBoolean(s.isPinned)
        dos.writeBoolean(s.isArchived)
        dos.writeBoolean(s.isLocked)
        dos.writeBoolean(s.isRunning)
        dos.writeBoolean(s.hasUnreadCompletion)
        dos.writeNullableString(s.parentSessionId)
        dos.writeLongString(s.subagentStatus.name)
        dos.writeNullableString(s.subagentRoleBadge)
        dos.writeNullableString(s.isolationBadge)
        dos.writeInt(s.diffAdded)
        dos.writeInt(s.diffRemoved)
        dos.writeNullableString(s.durationLabel)
        dos.writeLongString(s.draftText)
        writeAttachmentList(dos, s.stagedAttachments)
        dos.writeBoolean(s.hasCustomTitle)
        dos.writeInt(s.messageSeq)
        dos.writeInt(s.queuedPrompts.size)
        for (q in s.queuedPrompts) {
            dos.writeLongString(q.id)
            dos.writeLongString(q.text)
            dos.writeLongString(q.createdAt)
            dos.writeBoolean(q.isLockedDispatched)
            dos.writeNullableString(q.bubbleId)
            dos.writeNullableString(q.topicId)
            dos.writeNullableString(q.sideChatId)
            writeAttachmentList(dos, q.attachments)
            val rq = q.replyQuote
            if (rq == null) {
                dos.writeBoolean(false)
            } else {
                dos.writeBoolean(true)
                dos.writeLongString(rq.bubbleId)
                dos.writeLongString(rq.senderName)
                dos.writeLongString(rq.excerpt)
            }
        }
        dos.writeLong(s.updatedAtMs)
        dos.writeNullableString(s.providerSessionId)
        dos.writeNullableString(s.worktreeStrategy)
        dos.writeNullableString(s.sectionName)
    }

    private fun readSession(dis: DataInputStream, version: Int): ChatSession {
        val id = dis.readLongString()
        val title = dis.readLongString()
        val projectId = dis.readNullableString()
        val groupLabel = dis.readLongString()
        val modelName = dis.readLongString()
        val updatedAt = dis.readLongString()
        val msgCount = dis.readInt().coerceIn(0, 20_000)
        val msgs = ArrayList<ChatMessage>(msgCount)
        repeat(msgCount) {
            val mid = dis.readLongString()
            val isUser = dis.readBoolean()
            val text = dis.readLongString()
            val ts = dis.readLongString()
            val snippet = dis.readNullableString()
            val lang = dis.readNullableString()
            val tag = dis.readNullableString()
            val atts = readAttachmentList(dis, version)
            val prov = dis.readNullableString()
            val mdl = dis.readNullableString()
            val eff = dis.readNullableString()
            val thinkingText = if (version >= 2) dis.readNullableString() else null
            val steps = if (version >= 2) {
                val sc = dis.readInt().coerceIn(0, 500)
                List(sc) {
                    val sTitle = dis.readLongString()
                    val sCmd = dis.readLongString()
                    val sDur = dis.readLongString()
                    val sOut = dis.readLongString()
                    val sWarn = dis.readBoolean()
                    val sUid = dis.readLongString()
                    if (version >= 12) {
                        val sStatus = dis.readLongString()
                        val sKind = dis.readLongString()
                        val sTool = dis.readLongString()
                        val sTarget = dis.readLongString()
                        val argCount = dis.readInt().coerceIn(0, 16)
                        val sArgs = List(argCount) {
                            ProcessStepArg(dis.readLongString(), dis.readLongString())
                        }
                        val sStarted = dis.readLong()
                        val sDurMs = dis.readLong()
                        val rawOffset = dis.readInt()
                        BotProcessStep(
                            title = sTitle,
                            command = sCmd,
                            durationLabel = sDur,
                            outputLog = sOut,
                            isWarning = sWarn,
                            uid = sUid,
                            status = sStatus,
                            toolKind = sKind,
                            toolName = sTool,
                            target = sTarget,
                            argsSummary = sArgs,
                            startedAtMs = sStarted,
                            durationMs = sDurMs,
                            afterTextOffset = rawOffset.takeIf { it >= 0 },
                        )
                    } else {
                        BotProcessStep(
                            title = sTitle,
                            command = sCmd,
                            durationLabel = sDur,
                            outputLog = sOut,
                            isWarning = sWarn,
                            uid = sUid,
                        )
                    }
                }
            } else {
                emptyList()
            }
            val approvalCard = if (version >= 8 && dis.readBoolean()) {
                val aid = dis.readLongString()
                val atitle = dis.readLongString()
                val ahost = dis.readLongString()
                val acmd = dis.readLongString()
                val arisk = dis.readLongString()
                val adec = dis.readLongString()
                BotApprovalCard(
                    id = aid,
                    title = atitle,
                    hostName = ahost,
                    commandPreview = acmd,
                    riskLabel = arisk,
                    decision = ApprovalDecision.entries.firstOrNull { it.name == adec } ?: ApprovalDecision.PENDING,
                )
            } else {
                null
            }
            val runDiffCard = if (version >= 8 && dis.readBoolean()) {
                val summary = dis.readLongString()
                val fCount = dis.readInt().coerceIn(0, 500)
                val files = ArrayList<BotDiffFile>(fCount)
                repeat(fCount) {
                    files.add(
                        BotDiffFile(
                            path = dis.readLongString(),
                            additions = dis.readInt(),
                            deletions = dis.readInt(),
                            diffSnippet = dis.readLongString(),
                        ),
                    )
                }
                BotRunDiffCard(summary = summary, files = files)
            } else {
                null
            }
            msgs.add(
                ChatMessage(
                    id = mid,
                    isUser = isUser,
                    text = text,
                    timestamp = ts,
                    codeSnippet = snippet,
                    codeLanguage = lang,
                    modelTag = tag,
                    attachments = atts,
                    providerName = prov,
                    modelName = mdl,
                    effortLabel = eff,
                    processSteps = steps,
                    approvalCard = approvalCard,
                    runDiffCard = runDiffCard,
                    thinkingText = thinkingText,
                ),
            )
        }
        val providerName = dis.readLongString()
        val effortName = dis.readLongString()
        val permName = dis.readLongString()
        val fastMode = dis.readBoolean()
        val planMode = dis.readBoolean()
        val multiAgentMode = dis.readBoolean()
        val forkedFromLabel = dis.readNullableString()
        val compactedSaved = dis.readInt()
        val isPinned = dis.readBoolean()
        val isArchived = dis.readBoolean()
        val isLocked = dis.readBoolean()
        val rawRunning = dis.readBoolean()
        val hasUnread = dis.readBoolean()
        val parentSessionId = dis.readNullableString()
        val subStatusName = dis.readLongString()
        val roleBadge = dis.readNullableString()
        val isoBadge = dis.readNullableString()
        val diffAdded = dis.readInt()
        val diffRemoved = dis.readInt()
        val durationLabel = dis.readNullableString()
        val draftText = dis.readLongString()
        val stagedAtts = readAttachmentList(dis, version)
        val hasCustomTitle = dis.readBoolean()
        val messageSeq = dis.readInt()
        val queuedPrompts = if (version >= 2) {
            val qc = dis.readInt().coerceIn(0, 200)
            List(qc) {
                val qId = dis.readLongString()
                val qText = dis.readLongString()
                val qCreated = dis.readLongString()
                val qLocked = dis.readBoolean()
                val qBubbleId = dis.readNullableString()
                val qTopicId = if (version >= 10) dis.readNullableString() else null
                val qSideChatId = if (version >= 15) dis.readNullableString() else null
                val qAtts = readAttachmentList(dis, version)
                val qReplyQuote = if (version >= 15 && dis.readBoolean()) {
                    BotReplyQuote(
                        bubbleId = dis.readLongString(),
                        senderName = dis.readLongString(),
                        excerpt = dis.readLongString(),
                    )
                } else {
                    null
                }
                BotQueuedPrompt(
                    id = qId,
                    text = qText,
                    createdAt = qCreated,
                    isLockedDispatched = qLocked,
                    bubbleId = qBubbleId,
                    topicId = qTopicId,
                    sideChatId = qSideChatId,
                    attachments = qAtts,
                    replyQuote = qReplyQuote,
                )
            }
        } else {
            emptyList()
        }
        val updatedAtMs = if (version >= 4) dis.readLong() else 0L
        val providerSessionId = if (version >= 9) dis.readNullableString() else null
        val worktreeStrategy = if (version >= 10) dis.readNullableString() else null
        val sectionName = if (version >= 10) dis.readNullableString() else null

        val rawSubStatus = SubAgentStatus.entries.firstOrNull { it.name == subStatusName } ?: SubAgentStatus.COMPLETED
        // Sanitize interrupted runs on cold boot so sessions never spin indefinitely after process death
        val safeRunning = false
        if (rawRunning) {
            for (mi in msgs.indices) {
                val ac = msgs[mi].approvalCard
                if (ac != null && ac.decision == ApprovalDecision.PENDING) {
                    msgs[mi] = msgs[mi].copy(approvalCard = ac.copy(decision = ApprovalDecision.REJECTED))
                }
            }
        }
        val safeSubStatus = if (rawSubStatus == SubAgentStatus.RUNNING) {
            SubAgentStatus.NEEDS_REVIEW
        } else {
            rawSubStatus
        }

        return ChatSession(
            id = id,
            title = title,
            projectId = projectId,
            groupLabel = groupLabel,
            modelName = modelName,
            updatedAt = if (updatedAt == "进行中") (if (rawRunning) "已中断" else "刚刚") else updatedAt,
            updatedAtMs = updatedAtMs,
            messages = msgs,
            providerName = providerName,
            reasoningEffort = ReasoningEffort.entries.firstOrNull { it.name == effortName } ?: ReasoningEffort.HIGH,
            permission = ModelPermission.entries.firstOrNull { it.name == permName } ?: ModelPermission.AUTO_EDIT,
            fastMode = fastMode,
            planMode = planMode,
            multiAgentMode = multiAgentMode,
            forkedFromLabel = forkedFromLabel,
            compactedTokensSaved = compactedSaved,
            isPinned = isPinned,
            isArchived = isArchived,
            isLocked = isLocked,
            isRunning = safeRunning,
            hasUnreadCompletion = hasUnread,
            parentSessionId = parentSessionId,
            subagentStatus = safeSubStatus,
            subagentRoleBadge = roleBadge,
            isolationBadge = isoBadge,
            diffAdded = diffAdded,
            diffRemoved = diffRemoved,
            durationLabel = durationLabel,
            draftText = draftText,
            stagedAttachments = stagedAtts,
            hasCustomTitle = hasCustomTitle,
            messageSeq = messageSeq,
            queuedPrompts = queuedPrompts,
            providerSessionId = providerSessionId,
            worktreeStrategy = worktreeStrategy,
            sectionName = sectionName,
        )
    }

    private fun writeAttachmentList(dos: DataOutputStream, list: List<ComposerAttachment>) {
        dos.writeInt(list.size)
        for (a in list) {
            dos.writeLongString(a.id)
            dos.writeLongString(a.kind.name)
            dos.writeLongString(a.name)
            dos.writeNullableString(a.uriString)
            dos.writeNullableString(a.remotePath)
            dos.writeNullableString(a.mimeType)
            dos.writeLong(a.sizeBytes ?: -1L)
        }
    }

    private fun readAttachmentList(dis: DataInputStream, version: Int = VERSION): List<ComposerAttachment> {
        val count = dis.readInt().coerceIn(0, 500)
        val list = ArrayList<ComposerAttachment>(count)
        repeat(count) {
            val id = dis.readLongString()
            val kindName = dis.readLongString()
            val name = dis.readLongString()
            val uri = dis.readNullableString()
            val remotePath = if (version >= 6) dis.readNullableString() else null
            val mimeType = if (version >= 6) dis.readNullableString() else null
            val sizeBytes = if (version >= 6) dis.readLong().takeIf { it >= 0L } else null
            list.add(
                ComposerAttachment(
                    id = id,
                    kind = AttachmentKind.entries.firstOrNull { it.name == kindName } ?: AttachmentKind.FILE,
                    name = name,
                    uriString = uri,
                    remotePath = remotePath,
                    mimeType = mimeType,
                    sizeBytes = sizeBytes,
                ),
            )
        }
        return list
    }

    private fun DataOutputStream.writeNullableString(value: String?) {
        if (value == null) {
            writeBoolean(false)
        } else {
            writeBoolean(true)
            writeLongString(value)
        }
    }

    private fun DataInputStream.readNullableString(): String? =
        if (readBoolean()) readLongString() else null

    private fun DataOutputStream.writeLongString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readLongString(): String {
        val len = readInt().coerceIn(0, 8 * 1024 * 1024)
        if (len == 0) return ""
        val bytes = ByteArray(len)
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }
}
