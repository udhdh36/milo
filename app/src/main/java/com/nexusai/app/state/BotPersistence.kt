package com.nexusai.app.state

import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotBubbleReaction
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotDiffFile
import com.nexusai.app.model.BotForwardRecord
import com.nexusai.app.model.BotGroupTopic
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.ProcessStepArg
import com.nexusai.app.model.BotProactiveMode
import com.nexusai.app.model.BotQuestionCard
import com.nexusai.app.model.BotQueuedPrompt
import com.nexusai.app.model.BotReplyQuote
import com.nexusai.app.model.BotReplyRhythm
import com.nexusai.app.model.BotRoleKind
import com.nexusai.app.model.BotRunDiffCard
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.BotSideChat
import com.nexusai.app.model.BotTakeoverCard
import com.nexusai.app.model.BotTicketItem
import com.nexusai.app.model.BotTicketStatus
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.GroupDiscussionMode
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ReasoningEffort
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
 * Lightweight, dependency-free atomic binary persistence for Bot contacts, long-term MEMORY.md,
 * direct/dispatcher/group conversations, side chats, topics, tickets, drafts, and queued prompts.
 *
 * Uses pure java.io streams so serialization behaves identically on Android and in JVM unit tests.
 */
object BotPersistence {
    private const val MAGIC = 0x4D424F54 // "MBOT"
    private const val VERSION = 13
    private const val FILE_NAME = "bot_workspace_v1.bin"

    @Volatile
    private var targetFile: File? = null

    @Volatile
    private var suppressSave: Boolean = false

    private val saveExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "milo-bot-persistence").apply { isDaemon = true }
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
            AppStore.restorePersistedBotState(loaded.first, loaded.second)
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
     * Marks bot state dirty and schedules a single debounced snapshot capture.
     * Avoids deep-copying all bot conversations synchronously on the main thread before debounce fires.
     */
    fun scheduleSave(delayMs: Long = 260L) {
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
                    val snapshot = snapshotCurrentState()
                    writeAtomically(file, snapshot.first, snapshot.second)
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
        val snapshot = snapshotCurrentState()
        saveExecutor.execute {
            writeAtomically(file, snapshot.first, snapshot.second)
        }
    }

    private fun writeAtomically(file: File, bots: List<BotContact>, convs: List<BotConversation>) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            FileOutputStream(tmp).use { fos ->
                val bos = BufferedOutputStream(fos, 64 * 1024)
                saveToStream(bos, bots, convs)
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

    private fun snapshotCurrentState(): Pair<List<BotContact>, List<BotConversation>> {
        val botsSnap = AppStore.bots.map { b ->
            b.copy(
                skills = b.skills.toMutableList(),
                memories = b.memories.toMutableList(),
                authorizedPeerIds = b.authorizedPeerIds.toMutableList(),
            )
        }
        val convsSnap = AppStore.botConversations.map { c ->
            c.copy(
                messages = c.messages.map { snapshotBubble(it) }.toMutableList(),
                memberBotIds = c.memberBotIds.toList(),
                topics = c.topics.map { t ->
                    t.copy(messages = t.messages.map { snapshotBubble(it) }.toMutableList())
                }.toMutableList(),
                tickets = c.tickets.map { it.copy() }.toMutableList(),
                queuedPrompts = c.queuedPrompts.map { qp ->
                    qp.copy(
                        attachments = qp.attachments.toList(),
                        replyQuote = qp.replyQuote?.copy(),
                    )
                }.toMutableList(),
                sideChats = c.sideChats.map { s ->
                    s.copy(messages = s.messages.map { snapshotBubble(it) }.toMutableList())
                }.toMutableList(),
            )
        }
        return botsSnap to convsSnap
    }

    private fun snapshotBubble(b: BotChatBubble): BotChatBubble {
        // BotProcessStep, ComposerAttachment, BotBubbleReaction, BotRunDiffCard, and BotForwardRecord
        // are deeply immutable vals; only approval/question/takeover cards carry mutable vars.
        if (b.approvalCard == null && b.questionCard == null && b.takeoverCard == null) {
            return b
        }
        return b.copy(
            approvalCard = b.approvalCard?.copy(),
            questionCard = b.questionCard?.copy(options = b.questionCard.options.toList()),
            takeoverCard = b.takeoverCard?.copy(),
        )
    }

    fun saveToStream(out: OutputStream, bots: List<BotContact>, convs: List<BotConversation>) {
        val dos = DataOutputStream(out)
        dos.writeInt(MAGIC)
        dos.writeInt(VERSION)

        dos.writeInt(bots.size)
        for (b in bots) {
            writeBot(dos, b)
        }

        dos.writeInt(convs.size)
        for (c in convs) {
            writeConversation(dos, c)
        }
        dos.flush()
    }

    fun loadFromStream(inp: InputStream): Pair<List<BotContact>, List<BotConversation>>? {
        val dis = DataInputStream(inp)
        val magic = dis.readInt()
        if (magic != MAGIC) return null
        val version = dis.readInt()
        if (version !in 1..VERSION) return null

        val botCount = dis.readInt().coerceIn(0, 2_000)
        val bots = ArrayList<BotContact>(botCount)
        repeat(botCount) {
            bots.add(readBot(dis, version))
        }

        val convCount = dis.readInt().coerceIn(0, 5_000)
        val convs = ArrayList<BotConversation>(convCount)
        repeat(convCount) {
            convs.add(readConversation(dis, version))
        }
        if (bots.isEmpty()) return null
        return bots to convs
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

    /** Avoids DataOutputStream.writeUTF's 64 KB limit for long Markdown / logs. */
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

    private fun writeStringList(dos: DataOutputStream, list: List<String>) {
        dos.writeInt(list.size)
        for (s in list) dos.writeLongString(s)
    }

    private fun readStringList(dis: DataInputStream): MutableList<String> {
        val count = dis.readInt().coerceIn(0, 10_000)
        val list = ArrayList<String>(count)
        repeat(count) { list.add(dis.readLongString()) }
        return list
    }

    private fun writeBot(dos: DataOutputStream, b: BotContact) {
        dos.writeLongString(b.id)
        dos.writeLongString(b.name)
        dos.writeLongString(b.roleTag)
        dos.writeLongString(b.category)
        dos.writeLongString(b.model)
        dos.writeInt(b.avatarColor)
        dos.writeLongString(b.avatarGlyph)
        dos.writeBoolean(b.isStarred)
        dos.writeLongString(b.statusText)
        dos.writeLongString(b.handle)
        dos.writeLongString(b.hostId)
        dos.writeLongString(b.providerName)
        dos.writeLongString(b.fallbackModel)
        dos.writeLongString(b.effort.name)
        dos.writeLongString(b.permission.name)
        dos.writeLongString(b.roleKind.name)
        dos.writeLongString(b.workspacePath)
        dos.writeLongString(b.runState.name)
        writeStringList(dos, b.skills)
        writeStringList(dos, b.memories)
        dos.writeNullableString(b.cronLabel)
        writeStringList(dos, b.authorizedPeerIds)
        dos.writeLongString(b.avatarStyle.name)
        dos.writeLongString(b.soulPrompt)
        dos.writeBoolean(b.fastMode)
        dos.writeLongString(b.memoryMarkdown)
        dos.writeBoolean(b.autoUpdateMemory)
        dos.writeLongString(b.memoryUpdatedAt)
        dos.writeLongString(b.replyRhythm.name)
        dos.writeLongString(b.proactiveMode.name)
        dos.writeInt(b.proactiveDailyLimit.coerceIn(1, 12))
        dos.writeLongString(b.proactiveScoutProvider)
        dos.writeLongString(b.proactiveScoutModel)
        dos.writeLongString(b.proactiveScoutEffort.name)
        dos.writeLongString(b.proactiveScoutPermission.name)
        dos.writeBoolean(b.proactiveScoutFastMode)
        dos.writeLongString(b.proactiveQuietHours)
        dos.writeLongString(b.proactiveFocus)
        dos.writeInt(b.proactiveTodaySent.coerceAtLeast(0))
        dos.writeLong(b.proactiveLastSentAtMs.coerceAtLeast(0L))
        dos.writeLongString(b.proactiveLastStatus)
    }

    private fun readBot(dis: DataInputStream, version: Int = VERSION): BotContact {
        val id = dis.readLongString()
        val name = dis.readLongString()
        val roleTag = dis.readLongString()
        val category = dis.readLongString()
        val model = dis.readLongString()
        val avatarColor = dis.readInt()
        val avatarGlyph = dis.readLongString()
        val isStarred = dis.readBoolean()
        val statusText = dis.readLongString()
        val handle = dis.readLongString()
        val hostId = dis.readLongString()
        val providerName = dis.readLongString()
        val fallbackModel = dis.readLongString()
        val effortName = dis.readLongString()
        val permName = dis.readLongString()
        val roleKindName = dis.readLongString()
        val workspacePath = dis.readLongString()
        val runStateName = dis.readLongString()
        val skills = readStringList(dis)
        val memories = readStringList(dis)
        val cronLabel = dis.readNullableString()
        val authorizedPeers = readStringList(dis)
        val styleName = dis.readLongString()
        val soulPrompt = dis.readLongString()
        val fastMode = dis.readBoolean()
        val memoryMarkdown = dis.readLongString()
        val autoUpdateMemory = dis.readBoolean()
        val memoryUpdatedAt = dis.readLongString()
        val replyRhythmName = if (version >= 4) dis.readLongString() else BotReplyRhythm.EFFICIENT.name
        val parsedRoleKind = BotRoleKind.entries.firstOrNull { it.name == roleKindName } ?: BotRoleKind.SPECIALIST
        val defaultPM = if (parsedRoleKind == BotRoleKind.DISPATCHER || id == "bot_chief") BotProactiveMode.SMART else BotProactiveMode.OFF
        val proactiveMode = if (version >= 8) {
            val raw = dis.readLongString()
            BotProactiveMode.entries.firstOrNull { it.name == raw } ?: defaultPM
        } else {
            defaultPM
        }
        val proactiveDailyLimit = if (version >= 8) dis.readInt().coerceIn(1, 12) else 2
        val proactiveScoutProvider = if (version >= 8) dis.readLongString() else ""
        val proactiveScoutModel = if (version >= 8) dis.readLongString() else ""
        val proactiveScoutEffort = if (version >= 9) {
            val raw = dis.readLongString()
            ReasoningEffort.entries.firstOrNull { it.name == raw } ?: ReasoningEffort.LOW
        } else {
            ReasoningEffort.LOW
        }
        val proactiveScoutPermission = if (version >= 9) {
            val raw = dis.readLongString()
            ModelPermission.entries.firstOrNull { it.name == raw } ?: ModelPermission.READ_ONLY
        } else {
            ModelPermission.READ_ONLY
        }
        val proactiveScoutFastMode = if (version >= 9) dis.readBoolean() else false
        val proactiveQuietHours = if (version >= 8) dis.readLongString().ifBlank { "22:30-08:30" } else "22:30-08:30"
        val proactiveFocus = if (version >= 12) dis.readLongString() else ""
        val proactiveTodaySent = if (version >= 12) dis.readInt().coerceAtLeast(0) else 0
        val proactiveLastSentAtMs = if (version >= 12) dis.readLong().coerceAtLeast(0L) else 0L
        val proactiveLastStatus = if (version >= 12) dis.readLongString() else ""

        val parsedRunState = BotRunState.entries.firstOrNull { it.name == runStateName } ?: BotRunState.IDLE
        val safeRunState = if (parsedRunState == BotRunState.RUNNING) {
            if (!cronLabel.isNullOrBlank()) BotRunState.SCHEDULED_WATCH else BotRunState.IDLE
        } else {
            parsedRunState
        }

        return BotContact(
            id = id,
            name = name,
            roleTag = roleTag,
            category = category,
            model = model,
            avatarColor = avatarColor,
            avatarGlyph = avatarGlyph,
            isStarred = isStarred,
            statusText = statusText,
            handle = handle,
            hostId = hostId,
            providerName = providerName,
            fallbackModel = fallbackModel,
            effort = ReasoningEffort.entries.firstOrNull { it.name == effortName } ?: ReasoningEffort.HIGH,
            permission = ModelPermission.entries.firstOrNull { it.name == permName } ?: ModelPermission.APPROVAL,
            roleKind = parsedRoleKind,
            workspacePath = workspacePath,
            runState = safeRunState,
            skills = skills,
            memories = memories,
            cronLabel = cronLabel,
            authorizedPeerIds = authorizedPeers,
            avatarStyle = BotAvatarStyle.entries.firstOrNull { it.name == styleName } ?: BotAvatarStyle.entries.first(),
            soulPrompt = soulPrompt,
            fastMode = fastMode,
            memoryMarkdown = memoryMarkdown,
            autoUpdateMemory = autoUpdateMemory,
            memoryUpdatedAt = memoryUpdatedAt,
            replyRhythm = BotReplyRhythm.entries.firstOrNull { it.name == replyRhythmName } ?: BotReplyRhythm.EFFICIENT,
            proactiveMode = proactiveMode,
            proactiveDailyLimit = proactiveDailyLimit,
            proactiveScoutProvider = proactiveScoutProvider,
            proactiveScoutModel = proactiveScoutModel,
            proactiveScoutEffort = proactiveScoutEffort,
            proactiveScoutPermission = proactiveScoutPermission,
            proactiveScoutFastMode = proactiveScoutFastMode,
            proactiveQuietHours = proactiveQuietHours,
            proactiveFocus = proactiveFocus,
            proactiveTodaySent = proactiveTodaySent,
            proactiveLastSentAtMs = proactiveLastSentAtMs,
            proactiveLastStatus = proactiveLastStatus,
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
            val remotePath = if (version >= 3) dis.readNullableString() else null
            val mimeType = if (version >= 3) dis.readNullableString() else null
            val sizeBytes = if (version >= 3) dis.readLong().takeIf { it >= 0L } else null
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

    private fun writeReplyQuote(dos: DataOutputStream, q: BotReplyQuote?) {
        if (q == null) {
            dos.writeBoolean(false)
        } else {
            dos.writeBoolean(true)
            dos.writeLongString(q.bubbleId)
            dos.writeLongString(q.senderName)
            dos.writeLongString(q.excerpt)
        }
    }

    private fun readReplyQuote(dis: DataInputStream): BotReplyQuote? =
        if (!dis.readBoolean()) null else BotReplyQuote(
            bubbleId = dis.readLongString(),
            senderName = dis.readLongString(),
            excerpt = dis.readLongString(),
        )

    private fun writeBubbleList(dos: DataOutputStream, list: List<BotChatBubble>) {
        dos.writeInt(list.size)
        for (b in list) writeBubble(dos, b)
    }

    private fun readBubbleList(dis: DataInputStream, version: Int = VERSION): MutableList<BotChatBubble> {
        val count = dis.readInt().coerceIn(0, 20_000)
        val list = ArrayList<BotChatBubble>(count)
        repeat(count) { list.add(readBubble(dis, version)) }
        return list
    }

    private fun writeBubble(dos: DataOutputStream, b: BotChatBubble) {
        dos.writeLongString(b.id)
        dos.writeBoolean(b.isFromUser)
        dos.writeLongString(b.text)
        dos.writeLongString(b.timestamp)
        dos.writeNullableString(b.miniProgramTag)
        dos.writeNullableString(b.speakerBotId)
        dos.writeNullableString(b.engineBadge)
        dos.writeLongString(b.deliveryStatus.name)

        dos.writeInt(b.processSteps.size)
        for (step in b.processSteps) {
            dos.writeLongString(step.title)
            dos.writeLongString(step.command)
            dos.writeLongString(step.durationLabel)
            dos.writeLongString(step.outputLog)
            dos.writeBoolean(step.isWarning)
            dos.writeLongString(step.uid)
            dos.writeLongString(step.status)
            dos.writeLongString(step.toolKind)
            dos.writeLongString(step.toolName)
            dos.writeLongString(step.target)
            dos.writeInt(step.argsSummary.size)
            for (arg in step.argsSummary) {
                dos.writeLongString(arg.key)
                dos.writeLongString(arg.value)
            }
            dos.writeLong(step.startedAtMs)
            dos.writeLong(step.durationMs)
            dos.writeInt(step.afterTextOffset ?: -1)
        }
        dos.writeBoolean(b.isProcessExpanded)

        val ac = b.approvalCard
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

        val qc = b.questionCard
        if (qc == null) {
            dos.writeBoolean(false)
        } else {
            dos.writeBoolean(true)
            dos.writeLongString(qc.id)
            dos.writeLongString(qc.question)
            writeStringList(dos, qc.options)
            dos.writeNullableString(qc.selectedOption)
        }

        val dc = b.runDiffCard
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

        val tc = b.takeoverCard
        if (tc == null) {
            dos.writeBoolean(false)
        } else {
            dos.writeBoolean(true)
            dos.writeLongString(tc.id)
            dos.writeLongString(tc.title)
            dos.writeLongString(tc.hostName)
            dos.writeLongString(tc.detail)
            dos.writeBoolean(tc.isResolved)
            dos.writeLongString(tc.kind)
            dos.writeLongString(tc.sessionId)
            dos.writeLongString(tc.pageUrl)
            dos.writeLongString(tc.pageTitle)
            dos.writeLongString(tc.viewportMode)
            dos.writeInt(tc.viewportWidth)
            dos.writeInt(tc.viewportHeight)
            val safePreview = if (!tc.isResolved && tc.previewBase64.length <= 96 * 1024) tc.previewBase64 else ""
            dos.writeLongString(safePreview)
        }

        dos.writeBoolean(b.isContextResetMarker)
        writeAttachmentList(dos, b.attachments)
        writeReplyQuote(dos, b.replyQuote)

        val fr = b.forwardRecord
        if (fr == null) {
            dos.writeBoolean(false)
        } else {
            dos.writeBoolean(true)
            dos.writeLongString(fr.title)
            writeStringList(dos, fr.lines)
        }
        dos.writeLong(b.createdAtMs)
        dos.writeNullableString(b.thinkingText)
        dos.writeInt(b.reactions.size)
        for (r in b.reactions) {
            dos.writeLongString(r.emoji)
            dos.writeLongString(r.actorId)
            dos.writeBoolean(r.isFromUser)
            dos.writeLong(r.createdAtMs)
        }
        dos.writeNullableString(b.proactiveKind)
    }

    private fun readBubble(dis: DataInputStream, version: Int = VERSION): BotChatBubble {
        val id = dis.readLongString()
        val isFromUser = dis.readBoolean()
        val text = dis.readLongString()
        val timestamp = dis.readLongString()
        val miniProgramTag = dis.readNullableString()
        val speakerBotId = dis.readNullableString()
        val engineBadge = dis.readNullableString()
        val statusName = dis.readLongString()

        val stepCount = dis.readInt().coerceIn(0, 200)
        val steps = ArrayList<BotProcessStep>(stepCount)
        repeat(stepCount) {
            val sTitle = dis.readLongString()
            val sCmd = dis.readLongString()
            val sDur = dis.readLongString()
            val sOut = dis.readLongString()
            val sWarn = dis.readBoolean()
            val sUid = if (version >= 2) dis.readLongString() else ""
            if (version >= 10) {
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
                steps.add(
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
                    ),
                )
            } else {
                steps.add(
                    BotProcessStep(
                        title = sTitle,
                        command = sCmd,
                        durationLabel = sDur,
                        outputLog = sOut,
                        isWarning = sWarn,
                        uid = sUid,
                    ),
                )
            }
        }
        val isProcessExpanded = dis.readBoolean()

        val approvalCard = if (!dis.readBoolean()) null else {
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
        }

        val questionCard = if (!dis.readBoolean()) null else {
            BotQuestionCard(
                id = dis.readLongString(),
                question = dis.readLongString(),
                options = readStringList(dis),
                selectedOption = dis.readNullableString(),
            )
        }

        val runDiffCard = if (!dis.readBoolean()) null else {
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
        }

        val takeoverCard = if (!dis.readBoolean()) null else {
            val tid = dis.readLongString()
            val ttitle = dis.readLongString()
            val thost = dis.readLongString()
            val tdetail = dis.readLongString()
            val tresolved = dis.readBoolean()
            val tkind = if (version >= 5) dis.readLongString() else ""
            val tsession = if (version >= 5) dis.readLongString() else ""
            val turl = if (version >= 5) dis.readLongString() else ""
            val tpageTitle = if (version >= 5) dis.readLongString() else ""
            val tvpMode = if (version >= 5) dis.readLongString().ifBlank { "MOBILE" } else "MOBILE"
            val tvpW = if (version >= 5) dis.readInt().coerceIn(280, 1920) else 390
            val tvpH = if (version >= 5) dis.readInt().coerceIn(320, 2400) else 760
            val tpreview = if (version >= 5) dis.readLongString() else ""
            BotTakeoverCard(
                id = tid,
                title = ttitle,
                hostName = thost,
                detail = tdetail,
                isResolved = tresolved,
                kind = tkind,
                sessionId = tsession,
                pageUrl = turl,
                pageTitle = tpageTitle,
                viewportMode = tvpMode,
                viewportWidth = tvpW,
                viewportHeight = tvpH,
                previewBase64 = tpreview,
            )
        }

        val isContextResetMarker = dis.readBoolean()
        val attachments = readAttachmentList(dis, version)
        val replyQuote = readReplyQuote(dis)
        val forwardRecord = if (!dis.readBoolean()) null else {
            BotForwardRecord(
                title = dis.readLongString(),
                lines = readStringList(dis),
            )
        }
        val createdAtMs = dis.readLong()
        val thinkingText = if (version >= 4) dis.readNullableString() else null
        val reactions = if (version >= 4) {
            val rCount = dis.readInt().coerceIn(0, 64)
            val list = ArrayList<BotBubbleReaction>(rCount)
            repeat(rCount) {
                list.add(
                    BotBubbleReaction(
                        emoji = dis.readLongString(),
                        actorId = dis.readLongString(),
                        isFromUser = dis.readBoolean(),
                        createdAtMs = dis.readLong(),
                    ),
                )
            }
            list
        } else {
            emptyList()
        }
        val proactiveKind = if (version >= 8) dis.readNullableString() else null

        val parsedDelivery = BotDeliveryStatus.entries.firstOrNull { it.name == statusName } ?: BotDeliveryStatus.REPLIED
        val safeDelivery = when (parsedDelivery) {
            BotDeliveryStatus.REPLYING -> BotDeliveryStatus.REPLIED
            BotDeliveryStatus.SENDING -> BotDeliveryStatus.SENT
            else -> parsedDelivery
        }

        return BotChatBubble(
            id = id,
            isFromUser = isFromUser,
            text = text,
            timestamp = timestamp,
            miniProgramTag = miniProgramTag,
            speakerBotId = speakerBotId,
            engineBadge = engineBadge,
            deliveryStatus = safeDelivery,
            thinkingText = thinkingText,
            activityLabel = null,
            reactions = reactions.filter { r ->
                r.isFromUser || !(r.emoji == "👀" && (parsedDelivery == BotDeliveryStatus.SENDING || parsedDelivery == BotDeliveryStatus.REPLYING))
            },
            processSteps = steps,
            isProcessExpanded = isProcessExpanded,
            approvalCard = approvalCard,
            questionCard = questionCard,
            runDiffCard = runDiffCard,
            takeoverCard = takeoverCard,
            isContextResetMarker = isContextResetMarker,
            attachments = attachments,
            replyQuote = replyQuote,
            forwardRecord = forwardRecord,
            proactiveKind = proactiveKind,
            createdAtMs = if (createdAtMs > 0L) createdAtMs else com.nexusai.app.core.SessionTimeFormatter.extractEpochMsFromId(id),
        )
    }

    private fun writeConversation(dos: DataOutputStream, c: BotConversation) {
        dos.writeLongString(c.botId)
        dos.writeInt(c.unreadCount)
        dos.writeLongString(c.lastTime)
        writeBubbleList(dos, c.messages)
        dos.writeLongString(c.id)
        dos.writeLongString(c.title)
        dos.writeLongString(c.kind.name)
        writeStringList(dos, c.memberBotIds)
        dos.writeLongString(c.hostId)
        dos.writeNullableString(c.projectId)
        dos.writeBoolean(c.isPinned)
        dos.writeBoolean(c.isMuted)
        dos.writeLongString(c.runState.name)
        dos.writeLongString(c.discussionMode.name)

        dos.writeInt(c.topics.size)
        for (t in c.topics) {
            dos.writeLongString(t.id)
            dos.writeLongString(t.title)
            writeBubbleList(dos, t.messages)
            dos.writeLongString(t.draftText)
            dos.writeBoolean(t.hasUnread)
        }
        dos.writeNullableString(c.activeTopicId)

        dos.writeInt(c.tickets.size)
        for (tk in c.tickets) {
            dos.writeLongString(tk.id)
            dos.writeLongString(tk.title)
            dos.writeLongString(tk.engineName)
            dos.writeLongString(tk.status.name)
            dos.writeLongString(tk.summary)
        }

        dos.writeInt(c.queuedPrompts.size)
        for (qp in c.queuedPrompts) {
            dos.writeLongString(qp.id)
            dos.writeLongString(qp.text)
            dos.writeLongString(qp.createdAt)
            dos.writeBoolean(qp.isLockedDispatched)
            dos.writeNullableString(qp.bubbleId)
            dos.writeNullableString(qp.topicId)
            dos.writeNullableString(qp.sideChatId)
            writeAttachmentList(dos, qp.attachments)
            writeReplyQuote(dos, qp.replyQuote)
        }

        dos.writeLongString(c.draftText)
        dos.writeNullableString(c.sessionModelOverride)
        dos.writeNullableString(c.sessionEffortOverride?.name)
        dos.writeInt(c.orderSeq)
        dos.writeLongString(c.soulPrompt)
        dos.writeBoolean(c.hasCustomTitle)

        dos.writeInt(c.sideChats.size)
        for (s in c.sideChats) {
            dos.writeLongString(s.id)
            dos.writeLongString(s.title)
            writeBubbleList(dos, s.messages)
            dos.writeLongString(s.draftText)
            dos.writeLongString(s.soulPrompt)
            dos.writeBoolean(s.hasUnread)
        }
        dos.writeNullableString(c.activeSideChatId)
        dos.writeNullableString(c.sessionProviderOverride)
        dos.writeNullableString(c.sessionPermissionOverride?.name)
        val fastOvr = c.sessionFastModeOverride
        dos.writeByte(when (fastOvr) { null -> 0; true -> 1; false -> 2 })
        dos.writeLong(c.readSeq)
        dos.writeLongString(c.lastReadBubbleId)
        dos.writeLong(c.messageSeq)
        dos.writeLong(c.updatedAtMs)
    }

    private fun readConversation(dis: DataInputStream, version: Int = VERSION): BotConversation {
        val botId = dis.readLongString()
        val unreadCount = dis.readInt()
        val lastTime = dis.readLongString()
        val messages = readBubbleList(dis, version)
        val id = dis.readLongString()
        val title = dis.readLongString()
        val kindName = dis.readLongString()
        val memberBotIds = readStringList(dis)
        val hostId = dis.readLongString()
        val projectId = dis.readNullableString()
        val isPinned = dis.readBoolean()
        val isMuted = dis.readBoolean()
        val runStateName = dis.readLongString()
        val modeName = dis.readLongString()

        val topicCount = dis.readInt().coerceIn(0, 500)
        val topics = ArrayList<BotGroupTopic>(topicCount)
        repeat(topicCount) {
            topics.add(
                BotGroupTopic(
                    id = dis.readLongString(),
                    title = dis.readLongString(),
                    messages = readBubbleList(dis, version),
                    draftText = dis.readLongString(),
                    hasUnread = dis.readBoolean(),
                ),
            )
        }
        val activeTopicId = dis.readNullableString()

        val ticketCount = dis.readInt().coerceIn(0, 1_000)
        val tickets = ArrayList<BotTicketItem>(ticketCount)
        repeat(ticketCount) {
            val tkId = dis.readLongString()
            val tkTitle = dis.readLongString()
            val tkEngine = dis.readLongString()
            val tkStatus = dis.readLongString()
            val tkSummary = dis.readLongString()
            tickets.add(
                BotTicketItem(
                    id = tkId,
                    title = tkTitle,
                    engineName = tkEngine,
                    status = BotTicketStatus.entries.firstOrNull { it.name == tkStatus } ?: BotTicketStatus.QUEUED,
                    summary = tkSummary,
                ),
            )
        }

        val qpCount = dis.readInt().coerceIn(0, 500)
        val queuedPrompts = ArrayList<BotQueuedPrompt>(qpCount)
        repeat(qpCount) {
            queuedPrompts.add(
                BotQueuedPrompt(
                    id = dis.readLongString(),
                    text = dis.readLongString(),
                    createdAt = dis.readLongString(),
                    isLockedDispatched = dis.readBoolean(),
                    bubbleId = dis.readNullableString(),
                    topicId = if (version >= 7) dis.readNullableString() else null,
                    sideChatId = dis.readNullableString(),
                    attachments = readAttachmentList(dis, version),
                    replyQuote = readReplyQuote(dis),
                ),
            )
        }

        val draftText = dis.readLongString()
        val sessionModelOverride = dis.readNullableString()
        val effortOvrName = dis.readNullableString()
        val orderSeq = dis.readInt()
        val soulPrompt = dis.readLongString()
        val hasCustomTitle = dis.readBoolean()

        val sideCount = dis.readInt().coerceIn(0, 500)
        val sideChats = ArrayList<BotSideChat>(sideCount)
        repeat(sideCount) {
            sideChats.add(
                BotSideChat(
                    id = dis.readLongString(),
                    title = dis.readLongString(),
                    messages = readBubbleList(dis, version),
                    draftText = dis.readLongString(),
                    soulPrompt = dis.readLongString(),
                    hasUnread = dis.readBoolean(),
                ),
            )
        }
        val activeSideChatId = dis.readNullableString()
        val sessionProviderOverride = dis.readNullableString()
        val permOvrName = dis.readNullableString()
        val fastByte = dis.readByte().toInt()
        val fastOvr = when (fastByte) {
            1 -> true
            2 -> false
            else -> null
        }
        val readSeq = if (version >= 6) dis.readLong() else 0L
        val lastReadBubbleId = if (version >= 6) dis.readLongString() else ""
        val messageSeq = when {
            version >= 13 -> dis.readLong()
            version >= 7 -> dis.readInt().toLong()
            else -> 0L
        }
        val rawUpdatedAtMs = if (version >= 11) dis.readLong() else 0L

        val parsedConvRunState = BotRunState.entries.firstOrNull { it.name == runStateName } ?: BotRunState.IDLE
        val safeConvRunState = if (parsedConvRunState == BotRunState.RUNNING) BotRunState.IDLE else parsedConvRunState

        val conv = BotConversation(
            botId = botId,
            unreadCount = unreadCount,
            lastTime = lastTime,
            messages = messages,
            id = id,
            title = title,
            kind = BotConvKind.entries.firstOrNull { it.name == kindName } ?: BotConvKind.DIRECT,
            memberBotIds = memberBotIds,
            hostId = hostId,
            projectId = projectId,
            isPinned = isPinned,
            isMuted = isMuted,
            runState = safeConvRunState,
            discussionMode = GroupDiscussionMode.entries.firstOrNull { it.name == modeName } ?: GroupDiscussionMode.MENTION_ONLY,
            topics = topics,
            activeTopicId = activeTopicId,
            tickets = tickets,
            queuedPrompts = queuedPrompts,
            draftText = draftText,
            sessionModelOverride = sessionModelOverride,
            sessionEffortOverride = effortOvrName?.let { n -> ReasoningEffort.entries.firstOrNull { it.name == n } },
            orderSeq = orderSeq,
            soulPrompt = soulPrompt,
            hasCustomTitle = hasCustomTitle,
            sideChats = sideChats,
            activeSideChatId = activeSideChatId,
            sessionProviderOverride = sessionProviderOverride,
            sessionPermissionOverride = permOvrName?.let { n -> ModelPermission.entries.firstOrNull { it.name == n } },
            sessionFastModeOverride = fastOvr,
            readSeq = readSeq,
            lastReadBubbleId = lastReadBubbleId,
            messageSeq = messageSeq,
            updatedAtMs = rawUpdatedAtMs,
        )
        if (conv.updatedAtMs <= 0L) {
            val backfilled = com.nexusai.app.core.SessionTimeFormatter.resolveBotConversationUpdatedAtMs(conv)
            if (backfilled > 0L) conv.updatedAtMs = backfilled
        }
        return conv
    }
}
