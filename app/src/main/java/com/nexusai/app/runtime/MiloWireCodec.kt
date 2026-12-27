package com.nexusai.app.runtime

import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotBubbleReaction
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotProactiveMode
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotDiffFile
import com.nexusai.app.model.BotForwardRecord
import com.nexusai.app.model.BotGroupTopic
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.ProcessStepArg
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
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.ConnectedDevice
import com.nexusai.app.model.GroupDiscussionMode
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.model.MidTurnSendMode
import com.nexusai.app.model.ModelOption
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ProjectItem
import com.nexusai.app.model.ProviderSubscriptionState
import com.nexusai.app.model.ProviderUsageStats
import com.nexusai.app.model.QuotaSnapshot
import com.nexusai.app.model.QuotaWindowItem
import com.nexusai.app.model.UsagePeriodMetrics
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.ScheduledTaskItem
import com.nexusai.app.model.StudioArtwork
import com.nexusai.app.model.SubAgentStatus
import com.nexusai.app.model.TaskRepeatCadence
import com.nexusai.app.model.WorkspaceScript
import com.nexusai.app.model.GitStatusSummary
import com.nexusai.app.model.PullRequestSummary
import com.nexusai.app.model.ProviderUserConfig
import com.nexusai.app.model.PluginExtension
import com.nexusai.app.model.WorktreeLocationMode
import com.nexusai.app.model.WorkspaceIsolationMode
import org.json.JSONArray
import org.json.JSONObject

data class WireExecutionSettings(
    val defaultWorkspaceIsolation: WorkspaceIsolationMode,
    val defaultProjectsRootPath: String,
    val worktreeLocationMode: WorktreeLocationMode,
    val defaultBranchPrefix: String,
    val autoInitGitOnCreate: Boolean,
    val autoPullBeforeWorktree: Boolean,
    val midTurnSendMode: MidTurnSendMode = MidTurnSendMode.QUEUE,
    val defaultProviderName: String? = null,
    val defaultModelName: String? = null,
    val defaultReasoningEffort: ReasoningEffort? = null,
    val defaultModelPermission: ModelPermission? = null,
    val defaultFastMode: Boolean? = null,
    val appLanguage: String? = null,
)

data class WirePairedDeviceItem(
    val deviceId: String,
    val deviceName: String,
    val platform: String = "",
    val osKind: HostOsKind = HostOsKind.MACOS,
    val status: String = "APPROVED",
    val safetyFingerprint: String = "",
    val transport: String = "",
    val approvalCode: String = "",
)

data class WireSnapshotPayload(
    val rev: Long,
    val stateHash: String,
    val serverId: String,
    val hostName: String,
    val endpoints: List<String>,
    val projects: List<ProjectItem>,
    val sessions: List<ChatSession>,
    val bots: List<BotContact>,
    val botConversations: List<BotConversation>,
    val scheduledTasks: List<ScheduledTaskItem>,
    val providerSubscriptions: List<ProviderSubscriptionState>,
    val modelCatalog: List<ModelOption> = emptyList(),
    val quota: QuotaSnapshot?,
    val connectedHosts: List<ConnectedDevice>,
    val hostEndpoints: Map<String, String>,
    val settings: WireExecutionSettings?,
    val plugins: List<PluginExtension>? = null,
    val studioArtworks: List<StudioArtwork>? = null,
    val providerConfigs: Map<String, ProviderUserConfig> = emptyMap(),
    val hostPublicKey: String = "",
    val pairingOfferUri: String = "",
    val tailscaleEndpoints: List<String> = emptyList(),
    val tunnelUrl: String = "",
    val tunnelStatus: String = "",
    val relayUrl: String = "",
    val requireDeviceApproval: Boolean = false,
    val pairedDevices: List<WirePairedDeviceItem> = emptyList(),
    val hostVersion: String = "",
)

data class WireDeltaPayload(
    val rev: Long,
    val kind: String,
    val session: ChatSession?,
    val sessions: List<ChatSession>,
    val deletedSessionId: String?,
    val sessionId: String?,
    val messageId: String?,
    val textAppend: String?,
    val textReplace: String? = null,
    val project: ProjectItem?,
    val deletedProjectId: String?,
    val bot: BotContact?,
    val deletedBotId: String?,
    val botConv: BotConversation?,
    val deletedBotConvId: String?,
    val botConvId: String?,
    val topicId: String?,
    val sideChatId: String?,
    val bubbleId: String?,
    val processStep: BotProcessStep?,
    val attachment: ComposerAttachment? = null,
    val scheduledTask: ScheduledTaskItem?,
    val deletedTaskId: String?,
    val providerSubscriptions: List<ProviderSubscriptionState>?,
    val modelCatalog: List<ModelOption>? = null,
    val connectedHosts: List<ConnectedDevice>?,
    val hostEndpoints: Map<String, String>,
    val quota: QuotaSnapshot?,
    val plugins: List<PluginExtension>? = null,
    val studioArtwork: StudioArtwork? = null,
    val studioArtworks: List<StudioArtwork>? = null,
    val deletedArtworkId: String? = null,
    val providerConfigs: Map<String, ProviderUserConfig>? = null,
    val settings: WireExecutionSettings? = null,
    val pairingOfferUri: String? = null,
    val tunnelUrl: String? = null,
    val tunnelStatus: String? = null,
    val relayUrl: String? = null,
    val pairedDevices: List<WirePairedDeviceItem>? = null,
    val activityLabel: String? = null,
    val liveStatusText: String? = null,
    val liveEmoji: String? = null,
    val liveAction: String? = null,
    val liveEye: String? = null,
)

object MiloWireCodec {

    fun parseHexColor(hex: String?, fallback: Int = 0xFF1F6F58.toInt()): Int {
        val clean = hex?.trim()?.removePrefix("#") ?: return fallback
        return runCatching {
            when (clean.length) {
                6 -> (0xFF000000L or clean.toLong(16)).toInt()
                8 -> clean.toLong(16).toInt()
                else -> fallback
            }
        }.getOrDefault(fallback)
    }

    fun toHexColor(color: Int): String = String.format("#%06X", color and 0xFFFFFF)

    private fun optNullableString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val s = obj.optString(key, "")
        return s.ifEmpty { null }
    }

    fun decodeSnapshot(json: JSONObject): WireSnapshotPayload {
        val hostInfo = json.optJSONObject("hostInfo")
        val endpoints = mutableListOf<String>()
        hostInfo?.optJSONArray("endpoints")?.let { arr ->
            for (i in 0 until arr.length()) {
                val e = arr.optString(i)
                if (e.isNotBlank()) endpoints.add(e)
            }
        }
        val tailscaleEndpoints = mutableListOf<String>()
        hostInfo?.optJSONArray("tailscaleEndpoints")?.let { arr ->
            for (i in 0 until arr.length()) {
                val e = arr.optString(i)
                if (e.isNotBlank()) tailscaleEndpoints.add(e)
            }
        }
        val pairedDevices = decodePairedDevices(hostInfo?.optJSONArray("pairedDevices")) ?: emptyList()

        val projArr = json.optJSONArray("projects")
        val projects = mutableListOf<ProjectItem>()
        if (projArr != null) {
            for (i in 0 until projArr.length()) {
                projArr.optJSONObject(i)?.let { projects.add(decodeProject(it)) }
            }
        }

        val sessArr = json.optJSONArray("sessions")
        val sessions = mutableListOf<ChatSession>()
        if (sessArr != null) {
            for (i in 0 until sessArr.length()) {
                sessArr.optJSONObject(i)?.let { sessions.add(decodeSession(it)) }
            }
        }

        val botArr = json.optJSONArray("bots")
        val bots = mutableListOf<BotContact>()
        if (botArr != null) {
            for (i in 0 until botArr.length()) {
                botArr.optJSONObject(i)?.let { bots.add(decodeBot(it)) }
            }
        }

        val bcArr = json.optJSONArray("botConversations")
        val botConvs = mutableListOf<BotConversation>()
        if (bcArr != null) {
            for (i in 0 until bcArr.length()) {
                bcArr.optJSONObject(i)?.let { botConvs.add(decodeBotConversation(it)) }
            }
        }

        val stArr = json.optJSONArray("scheduledTasks")
        val tasks = mutableListOf<ScheduledTaskItem>()
        if (stArr != null) {
            for (i in 0 until stArr.length()) {
                stArr.optJSONObject(i)?.let { tasks.add(decodeScheduledTask(it)) }
            }
        }

        val psArr = json.optJSONArray("providerSubscriptions")
        val subs = mutableListOf<ProviderSubscriptionState>()
        if (psArr != null) {
            for (i in 0 until psArr.length()) {
                psArr.optJSONObject(i)?.let { subs.add(decodeSubscription(it)) }
            }
        }

        val mcArr = json.optJSONArray("modelCatalog")
        val catalog = mutableListOf<ModelOption>()
        if (mcArr != null) {
            for (i in 0 until mcArr.length()) {
                mcArr.optJSONObject(i)?.let { catalog.add(decodeModelOption(it)) }
            }
        }

        val chArr = json.optJSONArray("connectedHosts")
        val hosts = mutableListOf<ConnectedDevice>()
        val epMap = mutableMapOf<String, String>()
        if (chArr != null) {
            for (i in 0 until chArr.length()) {
                chArr.optJSONObject(i)?.let { obj ->
                    val d = decodeConnectedHost(obj)
                    hosts.add(d)
                    val ep = obj.optString("endpoint", "")
                    if (ep.isNotBlank()) epMap[d.id] = ep
                }
            }
        }

        val quota = json.optJSONObject("quota")?.let { q ->
            QuotaSnapshot(
                planName = q.optString("planName", "LOCAL HOST"),
                remainingPercent = q.optInt("remainingPercent", 100),
                fastRequestsRemaining = q.optInt("fastRequestsRemaining", 0),
                fastRequestsTotal = q.optInt("fastRequestsTotal", 0),
                tokenBalanceLabel = q.optString("tokenBalanceLabel", "0"),
                drawingCredits = q.optInt("drawingCredits", 0),
                resetCountdown = q.optString("resetCountdown", "实时计量"),
                tokensUsed = q.optLong("tokensUsed", 0L),
            )
        }

        val plugins = json.optJSONArray("plugins")?.let { arr ->
            MutableList(arr.length()) { idx -> decodePlugin(arr.getJSONObject(idx)) }
        }
        val studioArtworks = json.optJSONArray("studioArtworks")?.let { arr ->
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(decodeStudioArtwork(it)) }
                }
            }
        }
        val provCfgs = decodeProviderConfigs(json.optJSONObject("providerConfigs")) ?: emptyMap()

        val settings = json.optJSONObject("settings")?.let { decodeExecutionSettings(it) }

        return WireSnapshotPayload(
            rev = json.optLong("rev", 0L),
            stateHash = json.optString("stateHash", ""),
            serverId = hostInfo?.optString("serverId", "") ?: "",
            hostName = hostInfo?.optString("name", "") ?: "",
            endpoints = endpoints,
            projects = projects,
            sessions = sessions,
            bots = bots,
            botConversations = botConvs,
            scheduledTasks = tasks,
            providerSubscriptions = subs,
            modelCatalog = catalog,
            quota = quota,
            connectedHosts = hosts,
            hostEndpoints = epMap,
            settings = settings,
            plugins = plugins,
            studioArtworks = studioArtworks,
            providerConfigs = provCfgs,
            hostPublicKey = hostInfo?.optString("hostPublicKey", "")?.takeIf { it.isNotBlank() }
                ?: hostInfo?.optString("pubKey", "")
                ?: "",
            pairingOfferUri = hostInfo?.optString("pairingOfferUri", "") ?: "",
            tailscaleEndpoints = tailscaleEndpoints,
            tunnelUrl = hostInfo?.optString("tunnelUrl", "") ?: "",
            tunnelStatus = hostInfo?.optString("tunnelStatus", "") ?: "",
            relayUrl = hostInfo?.optString("relayUrl", "") ?: "",
            requireDeviceApproval = hostInfo?.optBoolean("requireDeviceApproval", false) ?: false,
            pairedDevices = pairedDevices,
            hostVersion = hostInfo?.optString("version", "") ?: "",
        )
    }

    private fun decodePairedDevices(arr: JSONArray?): List<WirePairedDeviceItem>? {
        if (arr == null) return null
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    WirePairedDeviceItem(
                        deviceId = o.optString("deviceId", ""),
                        deviceName = o.optString("deviceName", ""),
                        platform = o.optString("platform", ""),
                        osKind = runCatching { HostOsKind.valueOf(o.optString("osKind", "ANDROID").uppercase()) }.getOrDefault(HostOsKind.MACOS),
                        status = o.optString("status", "APPROVED"),
                        safetyFingerprint = o.optString("safetyFingerprint", ""),
                        transport = o.optString("transport", ""),
                        approvalCode = o.optString("approvalCode", ""),
                    ),
                )
            }
        }
    }

    fun decodeDelta(obj: JSONObject): WireDeltaPayload {
        val multiSess = mutableListOf<ChatSession>()
        obj.optJSONArray("sessions")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { multiSess.add(decodeSession(it)) }
            }
        }
        val subs = obj.optJSONArray("providerSubscriptions")?.let { arr ->
            MutableList(arr.length()) { idx -> decodeSubscription(arr.getJSONObject(idx)) }
        }
        val catalog = obj.optJSONArray("modelCatalog")?.let { arr ->
            MutableList(arr.length()) { idx -> decodeModelOption(arr.getJSONObject(idx)) }
        }
        val epMap = mutableMapOf<String, String>()
        val hosts = obj.optJSONArray("connectedHosts")?.let { arr ->
            MutableList(arr.length()) { idx ->
                val item = arr.getJSONObject(idx)
                val d = decodeConnectedHost(item)
                val ep = item.optString("endpoint", "")
                if (ep.isNotBlank()) epMap[d.id] = ep
                d
            }
        }
        val quota = obj.optJSONObject("quota")?.let { q ->
            QuotaSnapshot(
                planName = q.optString("planName", "LOCAL HOST"),
                remainingPercent = q.optInt("remainingPercent", 100),
                fastRequestsRemaining = q.optInt("fastRequestsRemaining", 0),
                fastRequestsTotal = q.optInt("fastRequestsTotal", 0),
                tokenBalanceLabel = q.optString("tokenBalanceLabel", "0"),
                drawingCredits = q.optInt("drawingCredits", 0),
                resetCountdown = q.optString("resetCountdown", "实时计量"),
                tokensUsed = q.optLong("tokensUsed", 0L),
            )
        }
        val plugins = obj.optJSONArray("plugins")?.let { arr ->
            MutableList(arr.length()) { idx -> decodePlugin(arr.getJSONObject(idx)) }
        }
        val studioArtwork = obj.optJSONObject("studioArtwork")?.let { decodeStudioArtwork(it) }
        val studioArtworks = obj.optJSONArray("studioArtworks")?.let { arr ->
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(decodeStudioArtwork(it)) }
                }
            }
        }
        val provCfgs = decodeProviderConfigs(obj.optJSONObject("providerConfigs"))
        val settings = obj.optJSONObject("settings")?.let { decodeExecutionSettings(it) }

        return WireDeltaPayload(
            rev = obj.optLong("rev", 0L),
            kind = obj.optString("kind", ""),
            session = obj.optJSONObject("session")?.let { decodeSession(it) },
            sessions = multiSess,
            deletedSessionId = optNullableString(obj, "deletedSessionId"),
            sessionId = optNullableString(obj, "sessionId"),
            messageId = optNullableString(obj, "messageId"),
            textAppend = optNullableString(obj, "textAppend"),
            textReplace = if (obj.has("textReplace") && !obj.isNull("textReplace")) obj.optString("textReplace", "") else null,
            project = obj.optJSONObject("project")?.let { decodeProject(it) },
            deletedProjectId = optNullableString(obj, "deletedProjectId"),
            bot = obj.optJSONObject("bot")?.let { decodeBot(it) },
            deletedBotId = optNullableString(obj, "deletedBotId"),
            botConv = obj.optJSONObject("botConv")?.let { decodeBotConversation(it) },
            deletedBotConvId = optNullableString(obj, "deletedBotConvId"),
            botConvId = optNullableString(obj, "botConvId"),
            topicId = optNullableString(obj, "topicId"),
            sideChatId = optNullableString(obj, "sideChatId"),
            bubbleId = optNullableString(obj, "bubbleId"),
            processStep = obj.optJSONObject("processStep")?.let { decodeProcessStep(it) },
            attachment = obj.optJSONObject("attachment")?.let { decodeAttachment(it) },
            scheduledTask = obj.optJSONObject("scheduledTask")?.let { decodeScheduledTask(it) },
            deletedTaskId = optNullableString(obj, "deletedTaskId"),
            providerSubscriptions = subs,
            modelCatalog = catalog,
            connectedHosts = hosts,
            hostEndpoints = epMap,
            quota = quota,
            plugins = plugins,
            studioArtwork = studioArtwork,
            studioArtworks = studioArtworks,
            deletedArtworkId = optNullableString(obj, "deletedArtworkId"),
            providerConfigs = provCfgs,
            settings = settings,
            pairingOfferUri = optNullableString(obj, "pairingOfferUri") ?: obj.optJSONObject("hostInfo")?.let { optNullableString(it, "pairingOfferUri") },
            tunnelUrl = optNullableString(obj, "tunnelUrl") ?: obj.optJSONObject("hostInfo")?.let { optNullableString(it, "tunnelUrl") },
            tunnelStatus = optNullableString(obj, "tunnelStatus") ?: obj.optJSONObject("hostInfo")?.let { optNullableString(it, "tunnelStatus") },
            relayUrl = optNullableString(obj, "relayUrl") ?: obj.optJSONObject("hostInfo")?.let { optNullableString(it, "relayUrl") },
            pairedDevices = decodePairedDevices(obj.optJSONArray("pairedDevices")) ?: decodePairedDevices(obj.optJSONObject("hostInfo")?.optJSONArray("pairedDevices")),
            activityLabel = optNullableString(obj, "activityLabel"),
            liveStatusText = if (obj.has("liveStatusText") && !obj.isNull("liveStatusText")) obj.optString("liveStatusText", "") else null,
            liveEmoji = if (obj.has("liveEmoji") && !obj.isNull("liveEmoji")) obj.optString("liveEmoji", "") else null,
            liveAction = if (obj.has("liveAction") && !obj.isNull("liveAction")) obj.optString("liveAction", "") else null,
            liveEye = if (obj.has("liveEye") && !obj.isNull("liveEye")) obj.optString("liveEye", "") else null,
        )
    }

    fun decodeStudioArtwork(o: JSONObject): StudioArtwork = StudioArtwork(
        id = o.optString("id", "art_${System.currentTimeMillis()}"),
        prompt = o.optString("prompt", ""),
        style = o.optString("style", ""),
        ratio = o.optString("ratio", "1:1"),
        fileName = o.optString("fileName", ""),
        downloadPath = o.optString("downloadPath", ""),
        localPath = optNullableString(o, "localPath"),
        providerUsed = optNullableString(o, "providerUsed"),
        createdAtMs = o.optLong("createdAtMs", 0L),
    )

    fun decodeProject(o: JSONObject): ProjectItem = ProjectItem(
        id = o.optString("id"),
        name = o.optString("name"),
        branch = o.optString("branch", "main"),
        subtitle = o.optString("subtitle", ""),
        accentColor = parseHexColor(o.optString("accentColor", "#1F6F58")),
        isPinned = o.optBoolean("isPinned", false),
        workspacePath = o.optString("workspacePath", ""),
        sectionName = optNullableString(o, "sectionName"),
    )

    fun encodeProject(p: ProjectItem): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("name", p.name)
        put("branch", p.branch)
        put("subtitle", p.subtitle)
        put("accentColor", toHexColor(p.accentColor))
        put("isPinned", p.isPinned)
        put("workspacePath", p.workspacePath)
        if (!p.sectionName.isNullOrBlank()) put("sectionName", p.sectionName)
    }

    fun decodeAttachment(o: JSONObject): ComposerAttachment {
        val rawSize = if (o.has("sizeBytes") && !o.isNull("sizeBytes")) o.optLong("sizeBytes", 0L) else 0L
        return ComposerAttachment(
            id = o.optString("id"),
            kind = runCatching { AttachmentKind.valueOf(o.optString("kind", "FILE")) }.getOrDefault(AttachmentKind.FILE),
            name = o.optString("name", ""),
            uriString = optNullableString(o, "uriString"),
            remotePath = optNullableString(o, "remotePath"),
            mimeType = optNullableString(o, "mimeType"),
            sizeBytes = rawSize.takeIf { it > 0L },
        )
    }

    fun encodeAttachment(a: ComposerAttachment): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("kind", a.kind.name)
        put("name", a.name)
        if (a.uriString != null) put("uriString", a.uriString)
        if (a.remotePath != null) put("remotePath", a.remotePath)
        if (a.mimeType != null) put("mimeType", a.mimeType)
        if (a.sizeBytes != null && a.sizeBytes > 0L) put("sizeBytes", a.sizeBytes)
    }

    fun decodeAttachments(arr: JSONArray?): List<ComposerAttachment> {
        if (arr == null) return emptyList()
        return List(arr.length()) { idx -> decodeAttachment(arr.getJSONObject(idx)) }
    }

    fun decodeChatMessage(o: JSONObject): ChatMessage {
        val steps = mutableListOf<BotProcessStep>()
        o.optJSONArray("processSteps")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { steps.add(decodeProcessStep(it)) }
        }
        return ChatMessage(
            id = o.optString("id"),
            isUser = o.optBoolean("isUser", false),
            text = o.optString("text", ""),
            timestamp = o.optString("timestamp", "刚刚"),
            codeSnippet = optNullableString(o, "codeSnippet"),
            codeLanguage = optNullableString(o, "codeLanguage"),
            modelTag = optNullableString(o, "modelTag"),
            attachments = decodeAttachments(o.optJSONArray("attachments")),
            providerName = optNullableString(o, "providerName"),
            modelName = optNullableString(o, "modelName"),
            effortLabel = optNullableString(o, "effortLabel"),
            processSteps = steps,
            approvalCard = decodeApprovalCard(o.optJSONObject("approvalCard")),
            runDiffCard = decodeRunDiffCard(o.optJSONObject("runDiffCard")),
            thinkingText = optNullableString(o, "thinkingText"),
        )
    }

    fun encodeChatMessage(m: ChatMessage): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("isUser", m.isUser)
        put("text", m.text)
        put("timestamp", m.timestamp)
        if (m.codeSnippet != null) put("codeSnippet", m.codeSnippet)
        if (m.codeLanguage != null) put("codeLanguage", m.codeLanguage)
        if (m.modelTag != null) put("modelTag", m.modelTag)
        put("attachments", JSONArray().apply { m.attachments.forEach { put(encodeAttachment(it)) } })
        if (m.providerName != null) put("providerName", m.providerName)
        if (m.modelName != null) put("modelName", m.modelName)
        if (m.effortLabel != null) put("effortLabel", m.effortLabel)
        if (m.processSteps.isNotEmpty()) put("processSteps", JSONArray().apply { m.processSteps.forEach { put(encodeProcessStep(it)) } })
        m.approvalCard?.let { put("approvalCard", encodeApprovalCard(it)) }
        m.runDiffCard?.let { put("runDiffCard", encodeRunDiffCard(it)) }
        if (!m.thinkingText.isNullOrEmpty()) put("thinkingText", m.thinkingText)
    }

    fun decodeSession(o: JSONObject): ChatSession {
        val msgs = mutableListOf<ChatMessage>()
        o.optJSONArray("messages")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { msgs.add(decodeChatMessage(it)) }
            }
        }
        val queued = mutableListOf<BotQueuedPrompt>()
        o.optJSONArray("queuedPrompts")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { qp ->
                    val rq = qp.optJSONObject("replyQuote")?.let {
                        BotReplyQuote(it.optString("bubbleId"), it.optString("senderName"), it.optString("excerpt"))
                    }
                    queued.add(
                        BotQueuedPrompt(
                            id = qp.optString("id"),
                            text = qp.optString("text"),
                            createdAt = qp.optString("createdAt", "刚刚"),
                            isLockedDispatched = qp.optBoolean("isLockedDispatched", false),
                            bubbleId = optNullableString(qp, "bubbleId"),
                            topicId = optNullableString(qp, "topicId"),
                            sideChatId = optNullableString(qp, "sideChatId"),
                            attachments = decodeAttachments(qp.optJSONArray("attachments")),
                            replyQuote = rq,
                        ),
                    )
                }
            }
        }
        return ChatSession(
            id = o.optString("id"),
            title = o.optString("title", "新对话"),
            projectId = optNullableString(o, "projectId"),
            groupLabel = o.optString("groupLabel", "今天"),
            modelName = o.optString("modelName", "Claude 4.6 Opus"),
            updatedAt = o.optString("updatedAt", "刚刚"),
            updatedAtMs = o.optLong("updatedAtMs", 0L),
            messages = msgs,
            providerName = o.optString("providerName", "Claude"),
            reasoningEffort = runCatching { ReasoningEffort.valueOf(o.optString("reasoningEffort", "HIGH")) }.getOrDefault(ReasoningEffort.HIGH),
            permission = runCatching { ModelPermission.valueOf(o.optString("permission", "AUTO_EDIT")) }.getOrDefault(ModelPermission.AUTO_EDIT),
            fastMode = o.optBoolean("fastMode", false),
            planMode = o.optBoolean("planMode", false),
            multiAgentMode = o.optBoolean("multiAgentMode", false),
            forkedFromLabel = optNullableString(o, "forkedFromLabel"),
            compactedTokensSaved = o.optInt("compactedTokensSaved", 0),
            isPinned = o.optBoolean("isPinned", false),
            isArchived = o.optBoolean("isArchived", false),
            isLocked = o.optBoolean("isLocked", false),
            isRunning = o.optBoolean("isRunning", false),
            activeMessageId = optNullableString(o, "activeMessageId"),
            hasUnreadCompletion = o.optBoolean("hasUnreadCompletion", false),
            parentSessionId = optNullableString(o, "parentSessionId"),
            subagentStatus = runCatching { SubAgentStatus.valueOf(o.optString("subagentStatus", "COMPLETED")) }.getOrDefault(SubAgentStatus.COMPLETED),
            subagentRoleBadge = optNullableString(o, "subagentRoleBadge"),
            isolationBadge = optNullableString(o, "isolationBadge"),
            diffAdded = o.optInt("diffAdded", 0),
            diffRemoved = o.optInt("diffRemoved", 0),
            durationLabel = optNullableString(o, "durationLabel"),
            draftText = o.optString("draftText", ""),
            stagedAttachments = decodeAttachments(o.optJSONArray("stagedAttachments")),
            hasCustomTitle = o.optBoolean("hasCustomTitle", false),
            messageSeq = o.optInt("messageSeq", 0),
            worktreeStrategy = optNullableString(o, "worktreeStrategy"),
            queuedPrompts = queued,
            providerSessionId = optNullableString(o, "providerSessionId"),
            sectionName = optNullableString(o, "sectionName"),
        )
    }

    fun encodeSession(s: ChatSession): JSONObject = JSONObject().apply {
        put("id", s.id)
        put("title", s.title)
        if (s.projectId != null) put("projectId", s.projectId)
        put("groupLabel", s.groupLabel)
        put("modelName", s.modelName)
        put("updatedAt", s.updatedAt)
        if (s.updatedAtMs > 0L) put("updatedAtMs", s.updatedAtMs)
        put("messages", JSONArray().apply { s.messages.forEach { put(encodeChatMessage(it)) } })
        put("providerName", s.providerName)
        put("reasoningEffort", s.reasoningEffort.name)
        put("permission", s.permission.name)
        put("fastMode", s.fastMode)
        put("planMode", s.planMode)
        put("multiAgentMode", s.multiAgentMode)
        if (s.forkedFromLabel != null) put("forkedFromLabel", s.forkedFromLabel)
        put("compactedTokensSaved", s.compactedTokensSaved)
        put("isPinned", s.isPinned)
        put("isArchived", s.isArchived)
        put("isLocked", s.isLocked)
        put("isRunning", s.isRunning)
        if (s.activeMessageId != null) put("activeMessageId", s.activeMessageId)
        put("hasUnreadCompletion", s.hasUnreadCompletion)
        if (s.parentSessionId != null) put("parentSessionId", s.parentSessionId)
        put("subagentStatus", s.subagentStatus.name)
        if (s.subagentRoleBadge != null) put("subagentRoleBadge", s.subagentRoleBadge)
        if (s.isolationBadge != null) put("isolationBadge", s.isolationBadge)
        put("diffAdded", s.diffAdded)
        put("diffRemoved", s.diffRemoved)
        if (s.durationLabel != null) put("durationLabel", s.durationLabel)
        put("draftText", "")
        put("stagedAttachments", JSONArray().apply { s.stagedAttachments.forEach { put(encodeAttachment(it)) } })
        put("hasCustomTitle", s.hasCustomTitle)
        put("messageSeq", s.messageSeq)
        if (s.sectionName != null) put("sectionName", s.sectionName)
        if (s.worktreeStrategy != null) put("worktreeStrategy", s.worktreeStrategy)
        if (!s.providerSessionId.isNullOrEmpty()) put("providerSessionId", s.providerSessionId)
        if (s.queuedPrompts.isNotEmpty()) {
            put("queuedPrompts", JSONArray().apply {
                s.queuedPrompts.forEach { q ->
                    put(JSONObject().apply {
                        put("id", q.id); put("text", q.text); put("createdAt", q.createdAt)
                        put("isLockedDispatched", q.isLockedDispatched)
                        if (q.bubbleId != null) put("bubbleId", q.bubbleId)
                        if (q.topicId != null) put("topicId", q.topicId)
                        if (q.sideChatId != null) put("sideChatId", q.sideChatId)
                        put("attachments", JSONArray().apply { q.attachments.forEach { put(encodeAttachment(it)) } })
                        q.replyQuote?.let { put("replyQuote", encodeReplyQuote(it)) }
                    })
                }
            })
        }
    }

    fun decodeProcessStep(o: JSONObject): BotProcessStep {
        val args = mutableListOf<ProcessStepArg>()
        o.optJSONArray("argsSummary")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { ao ->
                    val k = ao.optString("key", "")
                    val v = ao.optString("value", "")
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        args.add(ProcessStepArg(key = k, value = v))
                    }
                }
            }
        }
        val offset = if (o.has("afterTextOffset") && !o.isNull("afterTextOffset")) {
            o.optInt("afterTextOffset", -1).takeIf { it >= 0 }
        } else {
            null
        }
        return BotProcessStep(
            title = o.optString("title", ""),
            command = o.optString("command", ""),
            durationLabel = o.optString("durationLabel", ""),
            outputLog = o.optString("outputLog", ""),
            isWarning = o.optBoolean("isWarning", false),
            uid = o.optString("uid", ""),
            status = o.optString("status", ""),
            toolKind = o.optString("toolKind", ""),
            toolName = o.optString("toolName", ""),
            target = o.optString("target", ""),
            argsSummary = args,
            startedAtMs = o.optLong("startedAtMs", 0L),
            durationMs = o.optLong("durationMs", 0L),
            afterTextOffset = offset,
        )
    }

    fun encodeProcessStep(st: BotProcessStep): JSONObject = JSONObject().apply {
        put("title", st.title)
        put("command", st.command)
        put("durationLabel", st.durationLabel)
        put("outputLog", st.outputLog)
        put("isWarning", st.isWarning)
        if (st.uid.isNotEmpty()) put("uid", st.uid)
        if (st.status.isNotEmpty()) put("status", st.status)
        if (st.toolKind.isNotEmpty()) put("toolKind", st.toolKind)
        if (st.toolName.isNotEmpty()) put("toolName", st.toolName)
        if (st.target.isNotEmpty()) put("target", st.target)
        if (st.argsSummary.isNotEmpty()) {
            put(
                "argsSummary",
                JSONArray().apply {
                    st.argsSummary.forEach { a ->
                        put(JSONObject().apply { put("key", a.key); put("value", a.value) })
                    }
                },
            )
        }
        if (st.startedAtMs > 0L) put("startedAtMs", st.startedAtMs)
        if (st.durationMs > 0L) put("durationMs", st.durationMs)
        if (st.afterTextOffset != null) put("afterTextOffset", st.afterTextOffset)
    }

    fun encodeApprovalCard(a: BotApprovalCard): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("title", a.title)
        put("hostName", a.hostName)
        put("commandPreview", a.commandPreview)
        put("riskLabel", a.riskLabel)
        put("decision", a.decision.name)
    }

    fun encodeRunDiffCard(rd: BotRunDiffCard): JSONObject = JSONObject().apply {
        put("summary", rd.summary)
        put(
            "files",
            JSONArray().apply {
                rd.files.forEach { f ->
                    put(
                        JSONObject().apply {
                            put("path", f.path)
                            put("additions", f.additions)
                            put("deletions", f.deletions)
                            put("diffSnippet", f.diffSnippet)
                        },
                    )
                }
            },
        )
    }

    fun decodeApprovalCard(a: JSONObject?): BotApprovalCard? = a?.let {
        BotApprovalCard(
            id = it.optString("id"),
            title = it.optString("title"),
            hostName = it.optString("hostName"),
            commandPreview = it.optString("commandPreview"),
            riskLabel = it.optString("riskLabel"),
            decision = runCatching { ApprovalDecision.valueOf(it.optString("decision", "PENDING")) }.getOrDefault(ApprovalDecision.PENDING),
        )
    }

    fun decodeRunDiffCard(rd: JSONObject?): BotRunDiffCard? = rd?.let {
        val files = mutableListOf<BotDiffFile>()
        it.optJSONArray("files")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { f ->
                    files.add(
                        BotDiffFile(
                            path = f.optString("path"),
                            additions = f.optInt("additions", 0),
                            deletions = f.optInt("deletions", 0),
                            diffSnippet = f.optString("diffSnippet", ""),
                        ),
                    )
                }
            }
        }
        BotRunDiffCard(summary = it.optString("summary"), files = files)
    }

    fun decodeBotBubble(o: JSONObject): BotChatBubble {
        val steps = mutableListOf<BotProcessStep>()
        o.optJSONArray("processSteps")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { steps.add(decodeProcessStep(it)) }
        }
        val reactions = mutableListOf<BotBubbleReaction>()
        o.optJSONArray("reactions")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { r ->
                    val emoji = r.optString("emoji", "")
                    if (emoji.isNotEmpty()) {
                        reactions.add(
                            BotBubbleReaction(
                                emoji = emoji,
                                actorId = r.optString("actorId", ""),
                                isFromUser = r.optBoolean("isFromUser", false),
                                createdAtMs = r.optLong("createdAtMs", 0L),
                            ),
                        )
                    }
                }
            }
        }
        val approval = decodeApprovalCard(o.optJSONObject("approvalCard"))
        val question = o.optJSONObject("questionCard")?.let { q ->
            val opts = mutableListOf<String>()
            q.optJSONArray("options")?.let { arr -> for (i in 0 until arr.length()) opts.add(arr.optString(i)) }
            BotQuestionCard(
                id = q.optString("id"),
                question = q.optString("question"),
                options = opts,
                selectedOption = optNullableString(q, "selectedOption"),
            )
        }
        val runDiff = decodeRunDiffCard(o.optJSONObject("runDiffCard"))
        val takeover = o.optJSONObject("takeoverCard")?.let { tk ->
            BotTakeoverCard(
                id = tk.optString("id"),
                title = tk.optString("title"),
                hostName = tk.optString("hostName"),
                detail = tk.optString("detail"),
                isResolved = tk.optBoolean("isResolved", false),
                kind = tk.optString("kind", ""),
                sessionId = tk.optString("sessionId", ""),
                pageUrl = tk.optString("pageUrl", ""),
                pageTitle = tk.optString("pageTitle", ""),
                viewportMode = tk.optString("viewportMode", "MOBILE").ifBlank { "MOBILE" },
                viewportWidth = tk.optInt("viewportWidth", 390).coerceIn(280, 1920),
                viewportHeight = tk.optInt("viewportHeight", 760).coerceIn(320, 2400),
                previewBase64 = tk.optString("previewBase64", ""),
            )
        }
        val quote = o.optJSONObject("replyQuote")?.let { rq ->
            BotReplyQuote(
                bubbleId = rq.optString("bubbleId"),
                senderName = rq.optString("senderName"),
                excerpt = rq.optString("excerpt"),
            )
        }
        val forward = o.optJSONObject("forwardRecord")?.let { fw ->
            val lines = mutableListOf<String>()
            fw.optJSONArray("lines")?.let { arr -> for (i in 0 until arr.length()) lines.add(arr.optString(i)) }
            BotForwardRecord(title = fw.optString("title"), lines = lines)
        }
        val idStr = o.optString("id")
        val ts = o.optString("timestamp", "刚刚")
        val created = o.optLong("createdAtMs", 0L)
        val resolvedCreatedAtMs = when {
            created > 0L -> created
            else -> {
                val fromId = com.nexusai.app.core.SessionTimeFormatter.extractEpochMsFromId(idStr)
                if (fromId > 0L) {
                    fromId
                } else {
                    val fromRaw = com.nexusai.app.core.SessionTimeFormatter.parseRawTimestampMs(ts)
                    if (fromRaw > 0L) {
                        fromRaw
                    } else if (ts.isNotBlank() && ts != "刚刚" && ts != "进行中") {
                        com.nexusai.app.model.BotTimeFormat.parseLabelToMillis(ts)
                    } else {
                        0L
                    }
                }
            }
        }
        return BotChatBubble(
            id = idStr,
            isFromUser = o.optBoolean("isFromUser", false),
            text = o.optString("text", ""),
            timestamp = ts,
            miniProgramTag = optNullableString(o, "miniProgramTag"),
            speakerBotId = optNullableString(o, "speakerBotId"),
            engineBadge = optNullableString(o, "engineBadge"),
            deliveryStatus = runCatching { BotDeliveryStatus.valueOf(o.optString("deliveryStatus", "REPLIED")) }.getOrDefault(BotDeliveryStatus.REPLIED),
            thinkingText = optNullableString(o, "thinkingText"),
            activityLabel = optNullableString(o, "activityLabel"),
            reactions = reactions,
            processSteps = steps,
            isProcessExpanded = o.optBoolean("isProcessExpanded", false),
            approvalCard = approval,
            questionCard = question,
            runDiffCard = runDiff,
            takeoverCard = takeover,
            isContextResetMarker = o.optBoolean("isContextResetMarker", false),
            attachments = decodeAttachments(o.optJSONArray("attachments")),
            replyQuote = quote,
            forwardRecord = forward,
            proactiveKind = optNullableString(o, "proactiveKind"),
            createdAtMs = resolvedCreatedAtMs,
        )
    }

    fun encodeBotBubble(b: BotChatBubble): JSONObject = JSONObject().apply {
        put("id", b.id)
        put("isFromUser", b.isFromUser)
        put("text", b.text)
        put("timestamp", b.timestamp)
        if (b.miniProgramTag != null) put("miniProgramTag", b.miniProgramTag)
        if (b.speakerBotId != null) put("speakerBotId", b.speakerBotId)
        if (b.engineBadge != null) put("engineBadge", b.engineBadge)
        put("deliveryStatus", b.deliveryStatus.name)
        if (!b.thinkingText.isNullOrEmpty()) put("thinkingText", b.thinkingText)
        if (!b.activityLabel.isNullOrEmpty()) put("activityLabel", b.activityLabel)
        if (b.reactions.isNotEmpty()) {
            put(
                "reactions",
                JSONArray().apply {
                    b.reactions.forEach { r ->
                        put(
                            JSONObject().apply {
                                put("emoji", r.emoji)
                                put("actorId", r.actorId)
                                put("isFromUser", r.isFromUser)
                                put("createdAtMs", r.createdAtMs)
                            },
                        )
                    }
                },
            )
        }
        put("processSteps", JSONArray().apply { b.processSteps.forEach { put(encodeProcessStep(it)) } })
        put("isProcessExpanded", b.isProcessExpanded)
        b.approvalCard?.let { a -> put("approvalCard", encodeApprovalCard(a)) }
        b.questionCard?.let { q ->
            put(
                "questionCard",
                JSONObject().apply {
                    put("id", q.id)
                    put("question", q.question)
                    put("options", JSONArray(q.options))
                    if (q.selectedOption != null) put("selectedOption", q.selectedOption)
                },
            )
        }
        b.runDiffCard?.let { rd -> put("runDiffCard", encodeRunDiffCard(rd)) }
        b.takeoverCard?.let { tk ->
            put(
                "takeoverCard",
                JSONObject().apply {
                    put("id", tk.id)
                    put("title", tk.title)
                    put("hostName", tk.hostName)
                    put("detail", tk.detail)
                    put("isResolved", tk.isResolved)
                    if (tk.kind.isNotEmpty()) put("kind", tk.kind)
                    if (tk.sessionId.isNotEmpty()) put("sessionId", tk.sessionId)
                    if (tk.pageUrl.isNotEmpty()) put("pageUrl", tk.pageUrl)
                    if (tk.pageTitle.isNotEmpty()) put("pageTitle", tk.pageTitle)
                    if (tk.viewportMode.isNotEmpty()) put("viewportMode", tk.viewportMode)
                    if (tk.viewportWidth > 0) put("viewportWidth", tk.viewportWidth)
                    if (tk.viewportHeight > 0) put("viewportHeight", tk.viewportHeight)
                    if (!tk.isResolved && tk.previewBase64.isNotEmpty() && tk.previewBase64.length <= 96 * 1024) {
                        put("previewBase64", tk.previewBase64)
                    }
                },
            )
        }
        put("isContextResetMarker", b.isContextResetMarker)
        put("attachments", JSONArray().apply { b.attachments.forEach { put(encodeAttachment(it)) } })
        b.replyQuote?.let { rq -> put("replyQuote", encodeReplyQuote(rq)) }
        b.forwardRecord?.let { fw ->
            put(
                "forwardRecord",
                JSONObject().apply {
                    put("title", fw.title)
                    put("lines", JSONArray(fw.lines))
                },
            )
        }
        if (!b.proactiveKind.isNullOrBlank()) put("proactiveKind", b.proactiveKind)
        put("createdAtMs", b.createdAtMs)
    }

    fun encodeReplyQuote(rq: BotReplyQuote): JSONObject = JSONObject().apply {
        put("bubbleId", rq.bubbleId)
        put("senderName", rq.senderName)
        put("excerpt", rq.excerpt)
    }

    fun decodeBot(o: JSONObject): BotContact {
        val skills = mutableListOf<String>().apply {
            o.optJSONArray("skills")?.let { a -> for (i in 0 until a.length()) add(a.optString(i)) }
        }
        val memories = mutableListOf<String>().apply {
            o.optJSONArray("memories")?.let { a -> for (i in 0 until a.length()) add(a.optString(i)) }
        }
        val peers = mutableListOf<String>().apply {
            o.optJSONArray("authorizedPeerIds")?.let { a -> for (i in 0 until a.length()) add(a.optString(i)) }
        }
        val parsedRoleKind = runCatching { BotRoleKind.valueOf(o.optString("roleKind", "SPECIALIST")) }.getOrDefault(BotRoleKind.SPECIALIST)
        val botId = o.optString("id")
        val defaultPM = if (parsedRoleKind == BotRoleKind.DISPATCHER || botId == "bot_chief") BotProactiveMode.SMART else BotProactiveMode.OFF
        val rawPM = o.optString("proactiveMode", "").trim().uppercase()
        val parsedPM = if (rawPM.isNotEmpty()) runCatching { BotProactiveMode.valueOf(rawPM) }.getOrDefault(defaultPM) else defaultPM
        val rawDailyLimit = o.optInt("proactiveDailyLimit", 0)
        val parsedDailyLimit = if (rawDailyLimit > 0) rawDailyLimit.coerceIn(1, 12) else 2
        val parsedQuiet = o.optString("proactiveQuietHours", "").trim().ifEmpty { "22:30-08:30" }
        return BotContact(
            id = botId,
            name = o.optString("name"),
            roleTag = o.optString("roleTag", ""),
            category = o.optString("category", ""),
            model = o.optString("model", "Claude 4.6 Opus"),
            avatarColor = parseHexColor(o.optString("avatarColor", "#171922"), 0xFF171922.toInt()),
            avatarGlyph = o.optString("avatarGlyph", "M"),
            isStarred = o.optBoolean("isStarred", false),
            statusText = o.optString("statusText", "在线"),
            handle = o.optString("handle", "@bot"),
            hostId = o.optString("hostId", "dev_macbook_host"),
            providerName = o.optString("providerName", "Claude"),
            fallbackModel = o.optString("fallbackModel", "GPT-5.4 Pro"),
            effort = runCatching { ReasoningEffort.valueOf(o.optString("effort", "HIGH")) }.getOrDefault(ReasoningEffort.HIGH),
            permission = runCatching { ModelPermission.valueOf(o.optString("permission", "APPROVAL")) }.getOrDefault(ModelPermission.APPROVAL),
            roleKind = parsedRoleKind,
            workspacePath = o.optString("workspacePath", "~/Workspace"),
            runState = runCatching { BotRunState.valueOf(o.optString("runState", "IDLE")) }.getOrDefault(BotRunState.IDLE),
            skills = skills,
            memories = memories,
            cronLabel = optNullableString(o, "cronLabel"),
            authorizedPeerIds = peers,
            avatarStyle = runCatching { BotAvatarStyle.valueOf(o.optString("avatarStyle", "")) }.getOrDefault(BotAvatarStyle.entries.first()),
            soulPrompt = o.optString("soulPrompt", ""),
            fastMode = o.optBoolean("fastMode", false),
            memoryMarkdown = o.optString("memoryMarkdown", ""),
            autoUpdateMemory = o.optBoolean("autoUpdateMemory", true),
            memoryUpdatedAt = o.optString("memoryUpdatedAt", "实时同步"),
            replyRhythm = runCatching { BotReplyRhythm.valueOf(o.optString("replyRhythm", "EFFICIENT").uppercase()) }.getOrDefault(BotReplyRhythm.EFFICIENT),
            proactiveMode = parsedPM,
            proactiveDailyLimit = parsedDailyLimit,
            proactiveScoutProvider = o.optString("proactiveScoutProvider", "").trim(),
            proactiveScoutModel = o.optString("proactiveScoutModel", "").trim(),
            proactiveScoutEffort = runCatching {
                ReasoningEffort.valueOf(o.optString("proactiveScoutEffort", "LOW").trim().uppercase())
            }.getOrDefault(ReasoningEffort.LOW),
            proactiveScoutPermission = runCatching {
                ModelPermission.valueOf(o.optString("proactiveScoutPermission", "READ_ONLY").trim().uppercase())
            }.getOrDefault(ModelPermission.READ_ONLY),
            proactiveScoutFastMode = o.optBoolean("proactiveScoutFastMode", false),
            proactiveQuietHours = parsedQuiet,
            proactiveFocus = o.optString("proactiveFocus", "").trim(),
            proactiveTodaySent = o.optInt("proactiveTodaySent", 0).coerceAtLeast(0),
            proactiveLastSentAtMs = o.optLong("proactiveLastSentAtMs", 0L).coerceAtLeast(0L),
            proactiveLastStatus = o.optString("proactiveLastStatus", "").trim(),
        )
    }

    fun encodeBot(b: BotContact): JSONObject = JSONObject().apply {
        put("id", b.id)
        put("name", b.name)
        put("roleTag", b.roleTag)
        put("category", b.category)
        put("model", b.model)
        put("avatarColor", toHexColor(b.avatarColor))
        put("avatarGlyph", b.avatarGlyph)
        put("isStarred", b.isStarred)
        put("statusText", b.statusText)
        put("handle", b.handle)
        put("hostId", b.hostId)
        put("providerName", b.providerName)
        put("fallbackModel", b.fallbackModel)
        put("effort", b.effort.name)
        put("permission", b.permission.name)
        put("roleKind", b.roleKind.name)
        put("workspacePath", b.workspacePath)
        put("runState", b.runState.name)
        put("skills", JSONArray(b.skills))
        put("memories", JSONArray(b.memories))
        if (b.cronLabel != null) put("cronLabel", b.cronLabel)
        put("authorizedPeerIds", JSONArray(b.authorizedPeerIds))
        put("avatarStyle", b.avatarStyle.name)
        put("soulPrompt", b.soulPrompt)
        put("fastMode", b.fastMode)
        put("memoryMarkdown", b.memoryMarkdown)
        put("autoUpdateMemory", b.autoUpdateMemory)
        put("memoryUpdatedAt", b.memoryUpdatedAt)
        put("replyRhythm", b.replyRhythm.name)
        put("proactiveMode", b.proactiveMode.name)
        put("proactiveDailyLimit", b.proactiveDailyLimit.coerceIn(1, 12))
        put("proactiveScoutProvider", b.proactiveScoutProvider)
        put("proactiveScoutModel", b.proactiveScoutModel)
        put("proactiveScoutEffort", b.proactiveScoutEffort.name)
        put("proactiveScoutPermission", b.proactiveScoutPermission.name)
        put("proactiveScoutFastMode", b.proactiveScoutFastMode)
        put("proactiveQuietHours", b.proactiveQuietHours)
        put("proactiveFocus", b.proactiveFocus)
        put("proactiveTodaySent", b.proactiveTodaySent)
        put("proactiveLastSentAtMs", b.proactiveLastSentAtMs)
        put("proactiveLastStatus", b.proactiveLastStatus)
    }

    fun decodeBotConversation(o: JSONObject): BotConversation {
        val msgs = mutableListOf<BotChatBubble>()
        o.optJSONArray("messages")?.let { arr -> for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { msgs.add(decodeBotBubble(it)) } }
        val members = mutableListOf<String>()
        o.optJSONArray("memberBotIds")?.let { arr -> for (i in 0 until arr.length()) members.add(arr.optString(i)) }
        val topics = mutableListOf<BotGroupTopic>()
        o.optJSONArray("topics")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { t ->
                    val tMsgs = mutableListOf<BotChatBubble>()
                    t.optJSONArray("messages")?.let { ma -> for (j in 0 until ma.length()) ma.optJSONObject(j)?.let { tMsgs.add(decodeBotBubble(it)) } }
                    topics.add(
                        BotGroupTopic(
                            id = t.optString("id"),
                            title = t.optString("title"),
                            messages = tMsgs,
                            draftText = t.optString("draftText", ""),
                            hasUnread = t.optBoolean("hasUnread", false),
                        ),
                    )
                }
            }
        }
        val sideChats = mutableListOf<BotSideChat>()
        o.optJSONArray("sideChats")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { sc ->
                    val sMsgs = mutableListOf<BotChatBubble>()
                    sc.optJSONArray("messages")?.let { ma -> for (j in 0 until ma.length()) ma.optJSONObject(j)?.let { sMsgs.add(decodeBotBubble(it)) } }
                    sideChats.add(
                        BotSideChat(
                            id = sc.optString("id"),
                            title = sc.optString("title"),
                            messages = sMsgs,
                            draftText = sc.optString("draftText", ""),
                            soulPrompt = sc.optString("soulPrompt", ""),
                            hasUnread = sc.optBoolean("hasUnread", false),
                        ),
                    )
                }
            }
        }
        val tickets = mutableListOf<BotTicketItem>()
        o.optJSONArray("tickets")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { tk ->
                    tickets.add(
                        BotTicketItem(
                            id = tk.optString("id"),
                            title = tk.optString("title"),
                            engineName = tk.optString("engineName"),
                            status = runCatching { BotTicketStatus.valueOf(tk.optString("status", "QUEUED").uppercase()) }.getOrDefault(BotTicketStatus.QUEUED),
                            summary = tk.optString("summary"),
                        ),
                    )
                }
            }
        }
        val queued = mutableListOf<BotQueuedPrompt>()
        o.optJSONArray("queuedPrompts")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { qp ->
                    val rq = qp.optJSONObject("replyQuote")?.let {
                        BotReplyQuote(it.optString("bubbleId"), it.optString("senderName"), it.optString("excerpt"))
                    }
                    queued.add(
                        BotQueuedPrompt(
                            id = qp.optString("id"),
                            text = qp.optString("text"),
                            createdAt = qp.optString("createdAt", "刚刚"),
                            isLockedDispatched = qp.optBoolean("isLockedDispatched", false),
                            bubbleId = optNullableString(qp, "bubbleId"),
                            topicId = optNullableString(qp, "topicId"),
                            sideChatId = optNullableString(qp, "sideChatId"),
                            attachments = decodeAttachments(qp.optJSONArray("attachments")),
                            replyQuote = rq,
                        ),
                    )
                }
            }
        }
        return BotConversation(
            botId = o.optString("botId"),
            unreadCount = o.optInt("unreadCount", 0),
            lastTime = o.optString("lastTime", "刚刚"),
            messages = msgs,
            id = o.optString("id"),
            title = o.optString("title"),
            kind = runCatching { BotConvKind.valueOf(o.optString("kind", "DIRECT")) }.getOrDefault(BotConvKind.DIRECT),
            memberBotIds = members,
            hostId = o.optString("hostId", "dev_macbook_host"),
            projectId = optNullableString(o, "projectId"),
            isPinned = o.optBoolean("isPinned", false),
            isMuted = o.optBoolean("isMuted", false),
            runState = runCatching { BotRunState.valueOf(o.optString("runState", "IDLE")) }.getOrDefault(BotRunState.IDLE),
            liveStatusText = optNullableString(o, "liveStatusText"),
            liveEmoji = optNullableString(o, "liveEmoji"),
            liveAction = optNullableString(o, "liveAction"),
            liveEye = optNullableString(o, "liveEye"),
            discussionMode = runCatching { GroupDiscussionMode.valueOf(o.optString("discussionMode", "MENTION_ONLY")) }.getOrDefault(GroupDiscussionMode.MENTION_ONLY),
            topics = topics,
            activeTopicId = optNullableString(o, "activeTopicId"),
            tickets = tickets,
            queuedPrompts = queued,
            draftText = o.optString("draftText", ""),
            sessionModelOverride = optNullableString(o, "sessionModelOverride"),
            sessionEffortOverride = optNullableString(o, "sessionEffortOverride")?.let { runCatching { ReasoningEffort.valueOf(it) }.getOrNull() },
            orderSeq = o.optInt("orderSeq", 100),
            soulPrompt = o.optString("soulPrompt", ""),
            hasCustomTitle = o.optBoolean("hasCustomTitle", false),
            sideChats = sideChats,
            activeSideChatId = optNullableString(o, "activeSideChatId"),
            sessionProviderOverride = optNullableString(o, "sessionProviderOverride"),
            sessionPermissionOverride = optNullableString(o, "sessionPermissionOverride")?.let { runCatching { ModelPermission.valueOf(it) }.getOrNull() },
            sessionFastModeOverride = if (o.has("sessionFastModeOverride") && !o.isNull("sessionFastModeOverride")) o.optBoolean("sessionFastModeOverride") else null,
            readSeq = o.optLong("readSeq", 0L),
            lastReadBubbleId = o.optString("lastReadBubbleId", ""),
            messageSeq = o.optLong("messageSeq", 0L),
            updatedAtMs = o.optLong("updatedAtMs", 0L),
        )
    }

    fun encodeBotConversation(c: BotConversation): JSONObject = JSONObject().apply {
        put("botId", c.botId)
        put("unreadCount", c.unreadCount)
        put("lastTime", c.lastTime)
        if (c.updatedAtMs > 0L) put("updatedAtMs", c.updatedAtMs)
        put("messages", JSONArray().apply { c.messages.forEach { put(encodeBotBubble(it)) } })
        put("id", c.id)
        put("title", c.title)
        put("kind", c.kind.name)
        put("memberBotIds", JSONArray(c.memberBotIds))
        put("hostId", c.hostId)
        if (c.projectId != null) put("projectId", c.projectId)
        put("isPinned", c.isPinned)
        put("isMuted", c.isMuted)
        put("runState", c.runState.name)
        if (!c.liveStatusText.isNullOrEmpty()) put("liveStatusText", c.liveStatusText)
        if (!c.liveEmoji.isNullOrEmpty()) put("liveEmoji", c.liveEmoji)
        if (!c.liveAction.isNullOrEmpty()) put("liveAction", c.liveAction)
        if (!c.liveEye.isNullOrEmpty()) put("liveEye", c.liveEye)
        put("discussionMode", c.discussionMode.name)
        put("topics", JSONArray().apply {
            c.topics.forEach { t ->
                put(JSONObject().apply {
                    put("id", t.id); put("title", t.title); put("draftText", ""); put("hasUnread", t.hasUnread)
                    put("messages", JSONArray().apply { t.messages.forEach { put(encodeBotBubble(it)) } })
                })
            }
        })
        if (c.activeTopicId != null) put("activeTopicId", c.activeTopicId)
        put("tickets", JSONArray().apply {
            c.tickets.forEach { tk ->
                put(JSONObject().apply {
                    put("id", tk.id); put("title", tk.title); put("engineName", tk.engineName)
                    put("status", tk.status.name); put("summary", tk.summary)
                })
            }
        })
        put("queuedPrompts", JSONArray().apply {
            c.queuedPrompts.forEach { q ->
                put(JSONObject().apply {
                    put("id", q.id); put("text", q.text); put("createdAt", q.createdAt)
                    put("isLockedDispatched", q.isLockedDispatched)
                    if (q.bubbleId != null) put("bubbleId", q.bubbleId)
                    if (q.topicId != null) put("topicId", q.topicId)
                    if (q.sideChatId != null) put("sideChatId", q.sideChatId)
                    put("attachments", JSONArray().apply { q.attachments.forEach { put(encodeAttachment(it)) } })
                    q.replyQuote?.let { put("replyQuote", encodeReplyQuote(it)) }
                })
            }
        })
        put("draftText", "")
        if (c.sessionModelOverride != null) put("sessionModelOverride", c.sessionModelOverride)
        if (c.sessionEffortOverride != null) put("sessionEffortOverride", c.sessionEffortOverride!!.name)
        put("orderSeq", c.orderSeq)
        put("soulPrompt", c.soulPrompt)
        put("hasCustomTitle", c.hasCustomTitle)
        put("sideChats", JSONArray().apply {
            c.sideChats.forEach { sc ->
                put(JSONObject().apply {
                    put("id", sc.id); put("title", sc.title); put("draftText", "")
                    put("soulPrompt", sc.soulPrompt); put("hasUnread", sc.hasUnread)
                    put("messages", JSONArray().apply { sc.messages.forEach { put(encodeBotBubble(it)) } })
                })
            }
        })
        if (c.activeSideChatId != null) put("activeSideChatId", c.activeSideChatId)
        if (c.sessionProviderOverride != null) put("sessionProviderOverride", c.sessionProviderOverride)
        if (c.sessionPermissionOverride != null) put("sessionPermissionOverride", c.sessionPermissionOverride!!.name)
        if (c.sessionFastModeOverride != null) put("sessionFastModeOverride", c.sessionFastModeOverride)
        if (c.readSeq > 0L) put("readSeq", c.readSeq)
        if (c.lastReadBubbleId.isNotEmpty()) put("lastReadBubbleId", c.lastReadBubbleId)
        if (c.messageSeq > 0L) put("messageSeq", c.messageSeq)
    }

    fun decodeScheduledTask(o: JSONObject): ScheduledTaskItem = ScheduledTaskItem(
        id = o.optString("id"),
        sessionId = o.optString("sessionId"),
        title = o.optString("title"),
        prompt = o.optString("prompt"),
        cadence = runCatching { TaskRepeatCadence.valueOf(o.optString("cadence", "DAILY")) }.getOrDefault(TaskRepeatCadence.DAILY),
        timeLabel = o.optString("timeLabel", "09:00"),
        modelName = o.optString("modelName", "Claude 4.6 Opus"),
        isEnabled = o.optBoolean("isEnabled", true),
        nextRunLabel = o.optString("nextRunLabel", ""),
        lastRunLabel = optNullableString(o, "lastRunLabel"),
    )

    fun encodeScheduledTask(t: ScheduledTaskItem): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("sessionId", t.sessionId)
        put("title", t.title)
        put("prompt", t.prompt)
        put("cadence", t.cadence.name)
        put("timeLabel", t.timeLabel)
        put("modelName", t.modelName)
        put("isEnabled", t.isEnabled)
        put("nextRunLabel", t.nextRunLabel)
        if (t.lastRunLabel != null) put("lastRunLabel", t.lastRunLabel)
    }

    fun decodeModelOption(o: JSONObject): ModelOption {
        val arr = o.optJSONArray("supportedEfforts")
        val efforts = mutableListOf<ReasoningEffort>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val raw = arr.optString(i).trim().uppercase()
                ReasoningEffort.entries.firstOrNull { it.name == raw }?.let { efforts.add(it) }
            }
        }
        val explicitEmpty = arr != null && arr.length() == 0
        val resolvedEfforts = when {
            explicitEmpty -> emptyList()
            efforts.isEmpty() -> emptyList()
            else -> efforts
        }
        val rawDef = o.optString("defaultEffort", if (explicitEmpty) "NONE" else "HIGH").trim().uppercase()
        val parsedDef = ReasoningEffort.entries.firstOrNull { it.name == rawDef }
        val defEff = if (resolvedEfforts.isEmpty()) {
            parsedDef ?: ReasoningEffort.NONE
        } else {
            parsedDef?.takeIf { it in resolvedEfforts } ?: resolvedEfforts.first()
        }
        return ModelOption(
            provider = o.optString("provider", "ChatGPT"),
            name = o.optString("name", ""),
            tag = o.optString("tag", ""),
            contextWindowTokens = o.optInt("contextWindowTokens", 200_000),
            supportedEfforts = resolvedEfforts,
            defaultEffort = defEff,
            supportsFastMode = o.optBoolean("supportsFastMode", false),
            fastModeHint = optNullableString(o, "fastModeHint") ?: "",
            slug = optNullableString(o, "slug"),
        ).sanitized(preserveExplicitEmpty = explicitEmpty)
    }

    private fun decodeUsagePeriod(o: JSONObject?): UsagePeriodMetrics {
        if (o == null) return UsagePeriodMetrics()
        return UsagePeriodMetrics(
            tokens = o.optLong("tokens", 0L).coerceAtLeast(0L),
            costUsd = o.optDouble("costUsd", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0,
        )
    }

    fun decodeSubscription(o: JSONObject): ProviderSubscriptionState {
        val installed = o.optBoolean("installed", true)
        val windows = mutableListOf<QuotaWindowItem>()
        o.optJSONArray("quotaWindows")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                windows.add(
                    QuotaWindowItem(
                        id = item.optString("id", "win_$i"),
                        label = item.optString("label", ""),
                        shortLabel = item.optString("shortLabel", ""),
                        remainingPercent = item.optInt("remainingPercent", 100),
                        resetLabel = item.optString("resetLabel", ""),
                    ),
                )
            }
        }
        val usageStats = o.optJSONObject("usageStats")?.let { u ->
            ProviderUsageStats(
                today = decodeUsagePeriod(u.optJSONObject("today")),
                week = decodeUsagePeriod(u.optJSONObject("week")),
                month = decodeUsagePeriod(u.optJSONObject("month")),
                total = decodeUsagePeriod(u.optJSONObject("total")),
            )
        }
        return ProviderSubscriptionState(
            provider = o.optString("provider"),
            cliLabel = o.optString("cliLabel"),
            planLabel = o.optString("planLabel"),
            windowRemainingPercent = o.optInt("windowRemainingPercent", 100),
            windowResetLabel = o.optString("windowResetLabel", "实时同步"),
            isEnabled = o.optBoolean("isEnabled", true),
            authenticated = o.optBoolean("authenticated", installed),
            hasQuotaWindow = o.optBoolean("hasQuotaWindow", false),
            versionLabel = o.optString("versionLabel", ""),
            authDetail = o.optString("authDetail", ""),
            quotaWindows = windows,
            hasApiKey = o.optBoolean("hasApiKey", false),
            baseUrl = o.optString("baseUrl", ""),
            authMode = o.optString("authMode", ""),
            cliDisplayName = o.optString("cliDisplayName", ""),
            latestVersion = o.optString("latestVersion", ""),
            updateStatus = o.optString("updateStatus", ""),
            usageStats = usageStats,
            balanceLabel = o.optString("balanceLabel", ""),
        )
    }

    fun decodePlugin(o: JSONObject): PluginExtension {
        val id = o.optString("id")
        val accent = when (id) {
            "pl_mcp_gh" -> 0xFF1F6F58.toInt()
            "pl_figma" -> 0xFFBE185D.toInt()
            "pl_notion" -> 0xFF4338CA.toInt()
            "pl_rag" -> 0xFF0F766E.toInt()
            "pl_browser" -> 0xFF2B6CB0.toInt()
            "pl_code_exec" -> 0xFF334155.toInt()
            "pl_memory" -> 0xFF6D28D9.toInt()
            "pl_bot_schedule" -> 0xFFB45309.toInt()
            else -> 0xFF0F766E.toInt()
        }
        return PluginExtension(
            id = id,
            name = o.optString("name"),
            description = o.optString("description"),
            category = o.optString("category", "通用"),
            isEnabled = o.optBoolean("isEnabled", false),
            accentColor = parseHexColor(optNullableString(o, "accentColor"), accent),
        )
    }

    fun decodeProviderConfigs(o: JSONObject?): Map<String, ProviderUserConfig>? {
        if (o == null) return null
        val out = mutableMapOf<String, ProviderUserConfig>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = o.optJSONObject(k) ?: continue
            val custom = mutableListOf<String>()
            v.optJSONArray("customModels")?.let { a -> for (i in 0 until a.length()) custom.add(a.optString(i)) }
            out[k] = ProviderUserConfig(
                provider = v.optString("provider", k),
                baseUrl = v.optString("baseUrl", ""),
                defaultModel = v.optString("defaultModel", ""),
                customModels = custom,
                hasApiKey = v.optBoolean("hasApiKey", false),
            )
        }
        return out
    }

    fun decodeWorkspaceScript(o: JSONObject): WorkspaceScript {
        val recentLogs = o.optJSONArray("recentLogs")?.let { arr ->
            buildString {
                for (i in 0 until arr.length()) {
                    if (i > 0) append('\n')
                    append(arr.optString(i, ""))
                }
            }
        }.orEmpty()
        return WorkspaceScript(
            id = o.optString("id"),
            name = o.optString("name"),
            command = o.optString("command"),
            category = o.optString("category", "").ifBlank { o.optString("icon", "dev").ifBlank { "dev" } },
            isRunning = o.optBoolean("isRunning", false) || o.optString("status", "").equals("running", ignoreCase = true),
            pid = o.optInt("pid", 0),
            lastOutput = o.optString("lastOutput", "").ifBlank { recentLogs },
        )
    }

    fun decodeGitStatus(o: JSONObject): GitStatusSummary {
        val brs = mutableListOf<String>()
        o.optJSONArray("branches")?.let { a -> for (i in 0 until a.length()) brs.add(a.optString(i)) }
        return GitStatusSummary(
            branch = o.optString("branch", "main"),
            ahead = o.optInt("ahead", 0),
            behind = o.optInt("behind", 0),
            dirtyCount = o.optInt("dirtyCount", 0),
            branches = brs,
            hasGhCli = o.optBoolean("hasGhCli", false),
        )
    }

    fun decodePullRequest(o: JSONObject): PullRequestSummary = PullRequestSummary(
        number = o.optInt("number", 0),
        title = o.optString("title"),
        state = o.optString("state", "OPEN"),
        headRefName = o.optString("headRefName", "").ifBlank { o.optString("branch", "") },
        url = o.optString("url", ""),
        author = o.optString("author", ""),
    )

    fun decodeConnectedHost(o: JSONObject): ConnectedDevice = ConnectedDevice(
        id = o.optString("id"),
        name = o.optString("name"),
        platform = o.optString("platform", "macOS"),
        statusLabel = o.optString("statusLabel", "在线"),
        isCurrent = o.optBoolean("isCurrent", false),
        osKind = runCatching { HostOsKind.valueOf(o.optString("osKind", "MACOS")) }.getOrDefault(HostOsKind.MACOS),
    )

    private fun decodeExecutionSettings(st: JSONObject): WireExecutionSettings = WireExecutionSettings(
        defaultWorkspaceIsolation = runCatching {
            WorkspaceIsolationMode.valueOf(st.optString("defaultWorkspaceIsolation", "WORKTREE"))
        }.getOrDefault(WorkspaceIsolationMode.WORKTREE),
        defaultProjectsRootPath = st.optString("defaultProjectsRootPath", "~/Workspace"),
        worktreeLocationMode = runCatching {
            WorktreeLocationMode.valueOf(st.optString("worktreeLocationMode", "CENTRAL_CACHE"))
        }.getOrDefault(WorktreeLocationMode.CENTRAL_CACHE),
        defaultBranchPrefix = st.optString("defaultBranchPrefix", "feat/"),
        autoInitGitOnCreate = st.optBoolean("autoInitGitOnCreate", true),
        autoPullBeforeWorktree = st.optBoolean("autoPullBeforeWorktree", true),
        midTurnSendMode = runCatching {
            MidTurnSendMode.valueOf(st.optString("midTurnSendMode", "QUEUE").uppercase())
        }.getOrDefault(MidTurnSendMode.QUEUE),
        defaultProviderName = optNullableString(st, "defaultProviderName")?.trim()?.takeIf { it.isNotEmpty() },
        defaultModelName = optNullableString(st, "defaultModelName")?.trim()?.takeIf { it.isNotEmpty() },
        defaultReasoningEffort = optNullableString(st, "defaultReasoningEffort")
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.isNotEmpty() }
            ?.let { raw -> ReasoningEffort.entries.firstOrNull { it.name == raw } },
        defaultModelPermission = optNullableString(st, "defaultModelPermission")
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.isNotEmpty() }
            ?.let { raw -> ModelPermission.entries.firstOrNull { it.name == raw } },
        defaultFastMode = if (st.has("defaultFastMode") && !st.isNull("defaultFastMode")) {
            st.optBoolean("defaultFastMode")
        } else {
            null
        },
        appLanguage = optNullableString(st, "appLanguage")?.trim()?.uppercase()?.takeIf { it.isNotEmpty() },
    )
}
