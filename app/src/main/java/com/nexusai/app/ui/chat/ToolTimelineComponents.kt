package com.nexusai.app.ui.chat

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloTypography
import kotlin.math.roundToInt
import com.nexusai.app.core.ReasoningOrbitalView
import com.nexusai.app.core.ReasoningVisualState
import com.nexusai.app.core.ShimmerTextView
import com.nexusai.app.core.ThemePalette
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ProcessStepArg
import com.nexusai.app.ui.bot.BotSheets

/**
 * Resolves the authoritative streaming assistant message ID for a running session.
 * Never scans arbitrary historical blank messages, preventing completed/running UI state conflicts.
 */
internal fun resolveStreamingAssistantId(session: ChatSession): String? {
    if (!session.isRunning) return null
    val explicit = session.activeMessageId?.trim().orEmpty()
    if (explicit.isNotEmpty() && session.messages.any { !it.isUser && it.id == explicit }) {
        return explicit
    }
    return session.messages.lastOrNull()?.takeIf { !it.isUser }?.id
}

internal fun resolveEffectiveToolKind(step: BotProcessStep): String {
    val raw = step.toolKind.trim().lowercase()
    if (raw.isNotEmpty() && raw != "tool") return raw
    val rawTitle = step.title.trim()
    val n = step.toolName.trim().ifEmpty {
        rawTitle.removePrefix("调用工具 · ").removePrefix("内置工具 · ").trim()
    }.lowercase()
    val t = rawTitle.lowercase()
    val c = step.command.trim().lowercase()
    return when {
        n == "todowrite" || n == "todo_write" || t.contains("执行计划") -> "plan"
        n in setOf("agent", "task", "invoke_subagent", "delegate_subagent", "delegate_subagents") ||
            n.contains("subagent") || t.contains("子代理") || t.contains("委派") -> "subagent"
        n.startsWith("mcp__") || n.startsWith("mcp_") ||
            t.startsWith("调用工具 · mcp_") || t.startsWith("调用工具 · mcp__") -> "mcp"
        n in setOf("bash", "run_command", "run_shell", "shell", "terminal", "exec", "command_execution") ||
            t.contains("终端命令") || t.contains("执行命令") || t.contains("命令执行") ||
            c.startsWith("run_command ") || c.startsWith("bash ") -> "shell"
        n in setOf("read", "read_file", "view_file", "list_dir", "list_files", "ls") ||
            t.contains("读取文件") || t.contains("查看文件") ||
            c.startsWith("read_file ") -> "read"
        n in setOf("edit", "write", "multiedit", "notebookedit", "edit_file", "write_file", "file_change") ||
            t.contains("文件变更") || t.contains("编辑文件") || t.contains("写入文件") -> "edit"
        n in setOf("grep", "glob", "grep_search", "find_by_name", "search_files", "search_code") ||
            t.contains("检索代码") || t.contains("搜索文件") -> "search"
        n in setOf("websearch", "webfetch", "web_search", "web_fetch", "search_web", "fetch_url") ||
            n.contains("browser") || t.contains("检索网页") || t.contains("联网") -> "web"
        else -> "tool"
    }
}

internal fun resolveEffectiveStepStatus(step: BotProcessStep, parentIsStreaming: Boolean): String {
    val explicit = step.status.trim().lowercase()
    val resolved = when (explicit) {
        "running", "in_progress", "pending", "active" -> "running"
        "blocked", "rejected", "denied", "waiting", "approval", "paused" -> "blocked"
        "failed", "error", "cancelled", "canceled" -> "failed"
        "completed", "done", "success" -> if (step.isWarning) "failed" else "completed"
        else -> {
            val dl = step.durationLabel.trim().lowercase()
            when {
                step.title.contains("已拦截") || step.title.contains("已阻止") -> "blocked"
                dl in setOf("运行中", "执行中", "running", "in_progress", "pending") -> "running"
                dl in setOf("失败", "异常", "已中断", "未就绪", "failed", "error") -> "failed"
                dl in setOf("已拦截", "已拒绝", "blocked", "rejected") -> "blocked"
                step.isWarning -> "failed"
                else -> "completed"
            }
        }
    }
    if (!parentIsStreaming && resolved == "running") {
        return if (step.isWarning) "failed" else "completed"
    }
    return resolved
}

internal fun iconForToolKind(toolKind: String): AppIcon = when (toolKind) {
    "shell" -> AppIcon.CODE
    "read" -> AppIcon.FILE
    "edit" -> AppIcon.EDIT
    "search" -> AppIcon.SEARCH
    "web" -> AppIcon.GLOBE
    "mcp" -> AppIcon.PLUGIN
    "subagent" -> AppIcon.FORK
    "plan" -> AppIcon.PLAN
    else -> AppIcon.ZAP
}

internal fun sanitizeSingleLineStepTitle(raw: String, maxChars: Int = 96): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    var firstLine = ""
    for (part in trimmed.split('\n', '\r')) {
        val collapsed = part.trim().replace(Regex("\\s+"), " ")
        if (collapsed.isNotEmpty()) {
            firstLine = collapsed
            break
        }
    }
    if (firstLine.isEmpty()) {
        firstLine = trimmed.replace(Regex("\\s+"), " ")
    }
    return if (maxChars > 1 && firstLine.length > maxChars) {
        firstLine.take(maxChars - 1).trimEnd() + "…"
    } else {
        firstLine
    }
}

internal fun resolveStepActionTitle(step: BotProcessStep): String {
    val kind = resolveEffectiveToolKind(step)
    val rawTitle = sanitizeSingleLineStepTitle(step.title, maxChars = 96)
    val isGenericTitle = rawTitle.isEmpty() ||
        rawTitle.startsWith("调用工具 · ") ||
        rawTitle.startsWith("内置工具 · ") ||
        rawTitle == "调用工具" ||
        rawTitle == "终端命令执行" ||
        rawTitle == "命令执行" ||
        rawTitle == "执行命令"

    if (!isGenericTitle) {
        return MiloL10n.localize(rawTitle)
    }
    return when (kind) {
        "shell" -> L("终端命令", "Command")
        "read" -> L("读取文件", "Read file")
        "edit" -> L("编辑文件", "Edit file")
        "search" -> L("检索代码", "Search")
        "web" -> L("联网检索", "Web search")
        "subagent" -> L("委派子代理", "Subagent")
        "plan" -> L("执行计划", "Plan")
        "mcp" -> {
            val pretty = extractMcpServerLabel(step.toolName.ifBlank { rawTitle.removePrefix("调用工具 · ") })
            if (pretty.isNotEmpty()) L("调用 $pretty", "Call $pretty") else L("扩展工具", "Extension")
        }
        else -> {
            val cleanName = step.toolName.trim().ifEmpty { rawTitle.removePrefix("调用工具 · ").removePrefix("内置工具 · ") }
            if (cleanName.isNotEmpty()) L("调用 $cleanName", "Call $cleanName") else L("调用工具", "Tool")
        }
    }
}

private fun extractMcpServerLabel(raw: String): String {
    val s = raw.trim()
    val lower = s.lowercase()
    val srv = when {
        lower.startsWith("mcp__") -> s.substring(5).substringBefore("__", "")
        lower.startsWith("mcp_") -> s.substring(4).substringBefore("_", "")
        else -> ""
    }.trim()
    if (srv.isEmpty()) return ""
    return srv.split('-', '_', ' ')
        .filter { it.isNotEmpty() }
        .joinToString(" ") { part ->
            if (part.length <= 2) part.uppercase() else part.replaceFirstChar { it.uppercaseChar() }
        }
}

internal fun resolveStepTargetText(step: BotProcessStep): String {
    val explicit = step.target.trim()
    if (explicit.isNotEmpty()) return explicit
    val kind = resolveEffectiveToolKind(step)
    val cleaned = cleanProcessCommandPreview(step.command, maxChars = 64)
    if (cleaned.isEmpty()) return ""
    val tool = step.toolName.trim()
    val stripped = if (tool.isNotEmpty() && cleaned.startsWith("$tool ", ignoreCase = true)) {
        cleaned.substring(tool.length).trim()
    } else if (tool.isNotEmpty() && cleaned.equals(tool, ignoreCase = true)) {
        ""
    } else {
        cleaned
    }
    return if (kind == "shell") cleaned else stripped
}

internal fun formatDurationMsCompact(ms: Long): String {
    if (ms <= 0L) return ""
    if (ms < 1000L) return "${ms}ms"
    if (ms < 60_000L) return String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
    val secs = ms / 1000L
    return "${secs / 60}m ${secs % 60}s"
}

internal fun formatStepDurationLabel(
    step: BotProcessStep,
    parentIsStreaming: Boolean,
    nowWallMs: Long = System.currentTimeMillis(),
): String {
    val status = resolveEffectiveStepStatus(step, parentIsStreaming)
    if (status == "running") {
        val elapsedSec = if (step.startedAtMs > 0L) {
            ((nowWallMs - step.startedAtMs) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }
        return if (elapsedSec >= 15L) {
            L("仍在执行 · ${elapsedSec}s", "Still running · ${elapsedSec}s")
        } else {
            "${elapsedSec}s"
        }
    }
    if (step.durationMs > 0L) {
        return formatDurationMsCompact(step.durationMs)
    }
    val raw = step.durationLabel.trim()
    val lower = raw.lowercase()
    return when {
        raw.isEmpty() || raw == "已完成" || raw == "完成" || raw == "运行中" || raw == "执行中" ||
            lower == "completed" || lower == "done" || lower == "running" -> ""
        lower == "exit 0" -> ""
        else -> MiloL10n.localize(raw)
    }
}

internal fun summarizeToolGroup(
    steps: List<BotProcessStep>,
    parentIsStreaming: Boolean,
    maxBuckets: Int = 3,
): String {
    if (steps.isEmpty()) return L("执行过程", "Steps")
    val runningSteps = steps.filter { resolveEffectiveStepStatus(it, parentIsStreaming) == "running" }
    if (runningSteps.isNotEmpty()) {
        return if (runningSteps.size > 1) {
            L("${runningSteps.size} 个工具并行运行中", "${runningSteps.size} tools running")
        } else {
            val active = runningSteps.last()
            val action = resolveStepActionTitle(active)
            if (steps.size > 1) {
                L("正在$action · 第 ${steps.size} 步", "$action · Step ${steps.size}")
            } else {
                L("正在$action", "$action…")
            }
        }
    }

    if (steps.size == 1) {
        val st = steps.first()
        val action = resolveStepActionTitle(st)
        val target = resolveStepTargetText(st)
        val clippedTarget = if (target.length > 26) target.take(25) + "…" else target
        return if (clippedTarget.isNotEmpty() && !action.contains(clippedTarget, ignoreCase = true)) {
            "$action · $clippedTarget"
        } else {
            action
        }
    }

    if (!parentIsStreaming && steps.all(::isSuccessfulRead)) return readSummary(steps.size)

    // Aggregate multiple steps into natural semantic counts.
    val counts = LinkedHashMap<String, Int>()
    for (st in steps) {
        val kind = resolveEffectiveToolKind(st)
        val bucketKey = when (kind) {
            "read" -> "read"
            "edit" -> "edit"
            "shell" -> "shell"
            "search" -> "search"
            "web" -> "web"
            "subagent" -> "subagent"
            "plan" -> "plan"
            "mcp" -> "mcp:" + resolveStepActionTitle(st)
            else -> "tool"
        }
        counts[bucketKey] = (counts[bucketKey] ?: 0) + 1
    }

    val parts = counts.entries.take(maxBuckets.coerceAtLeast(1)).map { (k, c) ->
        when {
            k == "read" -> L("读取 $c 个文件", "Read $c file${if (c > 1) "s" else ""}")
            k == "edit" -> L("编辑 $c 个文件", "Edited $c file${if (c > 1) "s" else ""}")
            k == "shell" -> L("运行 $c 条命令", "Ran $c cmd${if (c > 1) "s" else ""}")
            k == "search" -> L("检索 $c 次", "$c search${if (c > 1) "es" else ""}")
            k == "web" -> L("联网 $c 次", "$c web lookup${if (c > 1) "s" else ""}")
            k == "subagent" -> L("委派 $c 个子代理", "$c subagent${if (c > 1) "s" else ""}")
            k == "plan" -> L("更新计划", "Updated plan")
            k.startsWith("mcp:") -> {
                val label = k.removePrefix("mcp:")
                if (c > 1) L("$label ($c 次)", "$label ($c)") else label
            }
            else -> L("调用工具 $c 次", "$c tool call${if (c > 1) "s" else ""}")
        }
    }
    return parts.joinToString(" · ")
}

internal fun isSyntheticThoughtUsageStep(step: BotProcessStep): Boolean {
    val uid = step.uid.trim()
    if (uid.equals("agy_thought_usage", ignoreCase = true)) return true
    val title = step.title.trim()
    val cmd = step.command.trim()
    return (title == "模型内部深度思考" || title.equals("Internal deep thinking", ignoreCase = true)) &&
        cmd.contains("thought tokens", ignoreCase = true)
}

internal fun filterDisplayProcessSteps(steps: List<BotProcessStep>): List<BotProcessStep> {
    if (steps.none { isSyntheticThoughtUsageStep(it) }) return steps
    return steps.filterNot { isSyntheticThoughtUsageStep(it) }
}

internal fun resolveBottomStreamingHint(
    isStreaming: Boolean,
    displayedText: String,
    thinkingRaw: String,
    steps: List<BotProcessStep>,
    hasInlineTools: Boolean,
): String? {
    if (!isStreaming) return null
    val visibleSteps = filterDisplayProcessSteps(steps)
    val hasRunningStep = visibleSteps.any { resolveEffectiveStepStatus(it, parentIsStreaming = true) == "running" }
    // When a tool card (inline or unified leading trace) is actively running, the card itself is the live indicator.
    if (hasRunningStep && (hasInlineTools || displayedText.isBlank())) return null
    if (displayedText.isBlank()) {
        // Post-tool synthesis before first prose token arrives
        if (visibleSteps.isNotEmpty()) {
            return if (thinkingRaw.isNotEmpty()) {
                L("正在整理结果并思考…", "Reviewing output & thinking…")
            } else {
                L("正在整理结果…", "Synthesizing output…")
            }
        }
        // Top quiet inline status row already handles initial wait and live thinking — avoid double-stacking!
        return null
    }
    // Only show a calm synthesis hint after mid-text inline tools settle and we are waiting for follow-up prose.
    if (hasInlineTools && visibleSteps.isNotEmpty() && !hasRunningStep) {
        return if (thinkingRaw.isNotEmpty()) {
            L("正在整理结果并继续思考…", "Processing results & thinking…")
        } else {
            L("正在整理结果…", "Synthesizing…")
        }
    }
    // While prose is actively flowing, the streaming text itself is the cleanest indicator — no bouncing footer.
    return null
}

internal sealed class TimelineSegment {
    data class TextChunk(val text: String) : TimelineSegment()
    data class ToolGroup(val groupKey: String, val steps: List<BotProcessStep>) : TimelineSegment()
}

internal data class MessageTimelinePlan(
    val hasInlineTools: Boolean,
    val legacyTopSteps: List<BotProcessStep>,
    val segments: List<TimelineSegment>,
)

internal fun sliceByCodePoints(text: String, startCp: Int, endCp: Int): String {
    if (text.isEmpty() || startCp >= endCp) return ""
    val totalCp = text.codePointCount(0, text.length)
    val safeStart = startCp.coerceIn(0, totalCp)
    val safeEnd = endCp.coerceIn(safeStart, totalCp)
    if (safeStart >= safeEnd) return ""
    val startIdx = text.offsetByCodePoints(0, safeStart)
    val endIdx = text.offsetByCodePoints(0, safeEnd)
    return text.substring(startIdx, endIdx)
}

internal fun buildMessageTimelineSegments(
    msgId: String,
    displayedText: String,
    steps: List<BotProcessStep>,
    isStreaming: Boolean,
    fullTextLengthCodePoints: Int = displayedText.codePointCount(0, displayedText.length),
): MessageTimelinePlan {
    val visibleSteps = filterDisplayProcessSteps(steps)
    val inlineSteps = visibleSteps.filter { it.afterTextOffset != null }
    val legacySteps = visibleSteps.filter { it.afterTextOffset == null }
    if (inlineSteps.isEmpty()) {
        val segs = if (displayedText.isNotEmpty()) listOf(TimelineSegment.TextChunk(displayedText)) else emptyList()
        return MessageTimelinePlan(
            hasInlineTools = false,
            legacyTopSteps = legacySteps,
            segments = segs,
        )
    }

    // Account for any leading whitespace trimmed when daemon measured afterTextOffset.
    val leadTrimmed = displayedText.trimStart(' ', '\t', '\r', '\n')
    val displayedCp = leadTrimmed.codePointCount(0, leadTrimmed.length)
    val effectiveMaxCp = if (isStreaming) displayedCp else maxOf(displayedCp, fullTextLengthCodePoints)

    // Group consecutive inline steps that occur at the same text position (or separated only by whitespace).
    val segments = mutableListOf<TimelineSegment>()
    var cursorCp = 0
    var groupIndex = 0
    val pendingGroup = mutableListOf<BotProcessStep>()

    fun flushGroup() {
        if (pendingGroup.isEmpty()) return
        val key = "$msgId#tg_$groupIndex"
        groupIndex++
        segments.add(TimelineSegment.ToolGroup(key, pendingGroup.toList()))
        pendingGroup.clear()
    }

    for (st in inlineSteps) {
        val rawOffset = (st.afterTextOffset ?: 0).coerceAtLeast(0)
        // If typing pacer hasn't reached this tool's offset yet, hold off revealing later steps until text arrives.
        if (isStreaming && rawOffset > displayedCp && displayedCp < fullTextLengthCodePoints) {
            continue
        }
        val clampedOffset = rawOffset.coerceIn(cursorCp, effectiveMaxCp)
        val between = sliceByCodePoints(leadTrimmed, cursorCp, clampedOffset)
        if (between.isNotBlank()) {
            flushGroup()
            segments.add(TimelineSegment.TextChunk(between.trim()))
            cursorCp = clampedOffset
        } else if (clampedOffset > cursorCp) {
            cursorCp = clampedOffset
        }
        pendingGroup.add(st)
    }
    flushGroup()

    val tail = sliceByCodePoints(leadTrimmed, cursorCp, displayedCp)
    if (tail.isNotBlank()) {
        segments.add(TimelineSegment.TextChunk(tail.trim()))
    }

    // Leading tool calls executed before any non-blank answer prose belong with Thinking
    // inside the single unified top trace bar so two bars never stack back-to-back.
    val topSteps = legacySteps.toMutableList()
    val firstSeg = segments.firstOrNull()
    if (firstSeg is TimelineSegment.ToolGroup) {
        topSteps.addAll(firstSeg.steps)
        segments.removeAt(0)
    }

    val hasMidTextInlineTools = segments.any { it is TimelineSegment.ToolGroup }
    val finalSegments = if (hasMidTextInlineTools) {
        segments
    } else if (displayedText.isNotEmpty()) {
        listOf(TimelineSegment.TextChunk(displayedText))
    } else {
        emptyList()
    }

    return MessageTimelinePlan(
        hasInlineTools = hasMidTextInlineTools,
        legacyTopSteps = topSteps,
        segments = finalSegments,
    )
}

internal fun buildProcessArgsChipsRow(context: Context, args: List<ProcessStepArg>, palette: ThemePalette): View {
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val chipBg = ColorUtils.blendARGB(palette.bgChat, palette.bgSurface, if (palette.isDark) 0.72f else 0.92f)
    args.take(3).forEachIndexed { idx, arg ->
        val chip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6.5f), dp(2.5f), dp(6.5f), dp(2.5f))
            background = roundedBg(chipBg, dpF(6f), dp(0.5f).coerceAtLeast(1), palette.border)
        }
        chip.addView(
            TextView(context).apply {
                text = arg.key
                textSize = MiloTypography.BADGE
                typeface = fontRegular
                setTextColor(palette.textMuted)
                includeFontPadding = false
                maxLines = 1
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = context.dp(4f)
            },
        )
        chip.addView(
            TextView(context).apply {
                text = arg.value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, MiloTypography.BADGE)
                typeface = Typeface.MONOSPACE
                setTextColor(palette.textPrimary)
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        row.addView(
            chip,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (idx > 0) marginStart = context.dp(5f)
            },
        )
    }
    return HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    }
}

/**
 * Shared Quiet-Luxury vertical timeline step renderer used by both the unified top trace card
 * and mid-response inline tool groups so step rows share identical visual grammar everywhere.
 */
internal fun shouldShowInlineTarget(kind: String, actionLabel: String, targetText: String): Boolean {
    if (kind == "shell") return false
    val target = targetText.trim()
    val action = actionLabel.trim()
    if (target.isEmpty()) return false
    if (action.isEmpty()) return true
    val normAction = action.lowercase()
    val normTarget = target.lowercase()
    if (normAction.contains(normTarget) || normTarget.contains(normAction)) return false
    val strippedTarget = normTarget
        .trim('"', '\'', '`')
        .replace("~/", "")
        .trimStart('/')
    if (strippedTarget.isNotEmpty() && normAction.contains(strippedTarget)) return false
    val cleanCore = strippedTarget.trim('.', '…', ' ')
    if (cleanCore.length >= 8 && normAction.contains(cleanCore.take(12))) return false
    if (action.length > 24) return false
    return true
}

// Keep the original steps intact for the log. Only settled, explicitly identified reads
// may share a preview. An intervening warning, approval or other tool ends the run.
private val successfulReadStatuses = setOf("completed", "done", "success")
private val directoryTools = setOf("list_dir", "list_directory", "list_files", "ls")

internal fun isSuccessfulRead(step: BotProcessStep): Boolean =
    !step.isWarning && step.status.trim().lowercase() in successfulReadStatuses &&
        resolveEffectiveToolKind(step) == "read" && step.target.isNotBlank() &&
        step.toolName.trim().lowercase() !in directoryTools

internal fun timelineRuns(steps: List<BotProcessStep>, streaming: Boolean): List<IntRange> = buildList {
    var start = 0
    while (start < steps.size) {
        var end = start + 1
        if (!streaming && isSuccessfulRead(steps[start])) {
            while (end < steps.size && isSuccessfulRead(steps[end])) end++
        }
        add(start until end)
        start = end
    }
}

internal fun readSummary(count: Int) = L("已读取 $count 个文件", "Read $count files")

internal fun executionLogSubtitle(steps: List<BotProcessStep>): String {
    if (steps.isEmpty()) return L("思考过程", "Thinking")
    val count = steps.size
    val label = L("$count 步", if (count == 1) "1 step" else "$count steps")
    if (steps.any { it.durationMs <= 0L || resolveEffectiveStepStatus(it, true) == "running" }) return label
    val ms = steps.sumOf { it.durationMs }
    val duration = formatDurationMsCompact(ms)
    return "$label · " + if (ms in 1000L until 60_000L) L("${duration.removeSuffix("s")} 秒", duration) else duration
}

private fun LinearLayout.addReadPreview(
    reads: List<BotProcessStep>,
    showHeading: Boolean,
    palette: ThemePalette,
) {
    if (showHeading) addView(TextView(context).apply {
        text = readSummary(reads.size)
        textSize = 12f
        typeface = fontMedium
        setTextColor(palette.textPrimary)
        setPadding(dp(24f), dp(7f), 0, dp(2f))
    })
    val paths = reads.map { it.target.trim() }
    val names = paths.map { it.substringAfterLast('/').substringAfterLast('\\').ifBlank { it } }
    val counts = names.groupingBy { it }.eachCount()
    fun fileRow(index: Int) = TextView(context).apply {
        val name = names[index]
        text = if (counts[name] == 1) name else paths[index]
        contentDescription = paths[index]
        textSize = 12f
        typeface = Typeface.MONOSPACE
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
        setTextColor(palette.textSecondary)
        setPadding(dp(1f), dp(4f), dp(4f), dp(4f))
        val check = AppIconDrawable(AppIcon.CHECK, palette.success, dpF(1.7f)).apply {
            setBounds(0, 0, dp(14f), dp(14f))
        }
        compoundDrawablePadding = dp(9f)
        setCompoundDrawablesRelative(check, null, null, null)
    }
    addView(fileRow(0))
    addView(fileRow(1))
    val remaining = reads.size - 2
    if (remaining <= 0) return
    val more = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }
    val expand = L("展开其余 $remaining 个文件", if (remaining == 1) "Show 1 more file" else "Show $remaining more files")
    addView(TextView(context).apply {
        text = expand
        textSize = 13f
        typeface = fontMedium
        setTextColor(palette.textSecondary)
        setPadding(dp(24f), 0, dp(8f), 0)
        minHeight = dp(44f)
        gravity = Gravity.CENTER_VERTICAL
        setOnClickListener {
            val opening = more.visibility != View.VISIBLE
            if (opening && more.childCount == 0) {
                for (i in 2 until paths.size) more.addView(fileRow(i))
            }
            more.visibility = if (opening) View.VISIBLE else View.GONE
            text = if (opening) L("收起文件列表", "Collapse file list") else expand
            ensureLayoutChainReachesRoot(this@addReadPreview, forceRootSchedule = true)
        }
    })
    addView(more)
}

internal fun populateTimelineStepsInto(
    context: Context,
    stepsContainer: LinearLayout,
    steps: List<BotProcessStep>,
    isLive: Boolean,
    parentIsStreaming: Boolean,
    isFatalError: Boolean,
    palette: ThemePalette,
    liveClockViews: MutableList<Pair<TextView, BotProcessStep>>,
    collapseMiddleWhenSettled: Boolean = false,
    onExpandAllSteps: (() -> Unit)? = null,
    onOpenFullLog: (() -> Unit)? = null,
) {
    stepsContainer.removeAllViews()
    liveClockViews.clear()

    val runs = timelineRuns(steps, parentIsStreaming)
    // Never hide a warning, approval or live step in the middle of a long list.
    val collapse = collapseMiddleWhenSettled && runs.size > 7 &&
        runs.subList(2, runs.size - 4).all { run ->
            val step = steps[run.first]
            !step.isWarning && resolveEffectiveStepStatus(step, true) == "completed"
        }
    val displayItems = if (collapse) runs.take(2) + runs.takeLast(4) else runs
    displayItems.forEachIndexed { idx, range ->
        if (collapse && idx == 2) {
            val count = range.first - runs[1].last - 1
            stepsContainer.addView(TextView(context).apply {
                text = if (onExpandAllSteps != null) {
                    L("展开中间 $count 步", "Show $count more steps")
                } else {
                    L("另有 $count 步，见完整日志", "$count more steps in full log")
                }
                textSize = 12f
                typeface = fontMedium
                setTextColor(palette.textSecondary)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24f), dp(4f), dp(4f), dp(4f))
                if (onExpandAllSteps != null) {
                    minHeight = dp(44f)
                    setOnClickListener { onExpandAllSteps() }
                }
            })
        }
        if (range.last > range.first) {
            stepsContainer.addReadPreview(steps.subList(range.first, range.last + 1), runs.size > 1, palette)
            return@forEachIndexed
        }
        val step = steps[range.first]
        val isLast = idx == displayItems.lastIndex
        val status = resolveEffectiveStepStatus(step, parentIsStreaming)
        val isStepRunning = status == "running"
        val isStepFailed = status == "failed"
        val isStepBlocked = status == "blocked"
        val kind = resolveEffectiveToolKind(step)

        val itemRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            if (idx > 0) setPadding(0, dp(7f), 0, 0)
        }

        // Left timeline rail: status indicator + vertical connecting hairline
        val railCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(2f), 0, 0)
        }
        val indicatorView: View = if (isStepRunning) {
            ReasoningOrbitalView(context).apply {
                bind(ReasoningVisualState.STREAMING, palette)
            }
        } else {
            val showDanger = isStepFailed && (isFatalError || !step.isWarning || step.status.equals("failed", ignoreCase = true) || step.status.equals("error", ignoreCase = true))
            val badgeBgColor = when {
                showDanger -> ColorUtils.setAlphaComponent(palette.danger, 40)
                isStepBlocked || isStepFailed -> ColorUtils.setAlphaComponent(palette.warning, 44)
                else -> ColorUtils.setAlphaComponent(palette.success, 34)
            }
            val badgeTextColor = when {
                showDanger -> palette.danger
                isStepBlocked || isStepFailed -> palette.warning
                else -> palette.success
            }
            TextView(context).apply {
                text = when {
                    showDanger -> "✕"
                    isStepBlocked || isStepFailed -> "!"
                    else -> "✓"
                }
                textSize = MiloTypography.BADGE
                typeface = fontSemibold
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(badgeTextColor)
                background = roundedBg(badgeBgColor, dpF(7f))
            }
        }
        railCol.addView(indicatorView, LinearLayout.LayoutParams(context.dp(14f), context.dp(14f)))
        if (!isLast) {
            railCol.addView(
                View(context).apply {
                    setBackgroundColor(palette.border)
                },
                LinearLayout.LayoutParams(context.dp(1f).coerceAtLeast(1), 0, 1f).apply {
                    topMargin = context.dp(4f)
                },
            )
        }
        itemRow.addView(
            railCol,
            LinearLayout.LayoutParams(context.dp(16f), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginEnd = context.dp(8f) },
        )

        // Right step content column
        val bodyCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Top row: [semantic icon] [action title (never crushed)] [target mono (ellipsized)] [duration]
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val mutedCompletedInLive = isLive && !isStepRunning && !isStepFailed && !isStepBlocked
        topRow.addView(
            ImageView(context).apply {
                setImageDrawable(
                    AppIconDrawable(
                        iconForToolKind(kind),
                        if (mutedCompletedInLive) palette.textMuted else palette.textSecondary,
                        dpF(1.65f),
                    ),
                )
            },
            LinearLayout.LayoutParams(context.dp(13f), context.dp(13f)).apply { marginEnd = context.dp(5f) },
        )

        val actionLabel = resolveStepActionTitle(step)
        val targetText = resolveStepTargetText(step)
        val showInlineTarget = shouldShowInlineTarget(kind, actionLabel, targetText)

        topRow.addView(
            TextView(context).apply {
                text = actionLabel
                textSize = 12f
                typeface = if (mutedCompletedInLive) fontRegular else fontMedium
                setTextColor(
                    when {
                        isStepFailed && isFatalError -> palette.danger
                        isStepFailed -> palette.textSecondary
                        isStepBlocked -> palette.warning
                        mutedCompletedInLive -> palette.textSecondary
                        else -> palette.textPrimary
                    },
                )
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(
                if (showInlineTarget) LinearLayout.LayoutParams.WRAP_CONTENT else 0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                if (showInlineTarget) 0f else 1f,
            ).apply { marginEnd = context.dp(6f) },
        )

        if (showInlineTarget) {
            topRow.addView(
                TextView(context).apply {
                    text = targetText
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.MONOSPACE
                    setTextColor(palette.textMuted)
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(6f) },
            )
        }

        val rawDur = formatStepDurationLabel(step, parentIsStreaming)
        val durLabel = when {
            isStepFailed && !isFatalError && (rawDur == "失败" || rawDur.equals("Failed", ignoreCase = true)) ->
                L("未命中", "No match")
            else -> rawDur
        }
        val durTv = TextView(context).apply {
            text = durLabel
            textSize = 11f
            typeface = if (isStepRunning) fontMedium else fontRegular
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setTextColor(
                when {
                    isStepFailed && isFatalError -> palette.danger
                    isStepFailed || isStepBlocked -> palette.warning
                    isStepRunning -> palette.textPrimary
                    else -> palette.textMuted
                },
            )
        }
        if (isStepRunning) {
            liveClockViews.add(durTv to step)
        }
        if (durTv.text.isNotEmpty() || isStepRunning) {
            topRow.addView(durTv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        bodyCol.addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Details: hide verbose details for completed steps while live to keep the live card compact;
        // show details for active running step OR any step when user explicitly expanded a settled group.
        val showDetails = isStepRunning || !isLive || isStepFailed || isStepBlocked
        if (showDetails) {
            if (kind == "shell") {
                val cmd = cleanProcessCommandPreview(step.command.ifBlank { targetText }, maxChars = 140)
                if (cmd.isNotEmpty()) {
                    bodyCol.addView(
                        TextView(context).apply {
                            text = "$ $cmd"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                            typeface = Typeface.MONOSPACE
                            setTextColor(palette.codeText)
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(dp(8f), dp(4.5f), dp(8f), dp(4.5f))
                            background = roundedBg(palette.codeBg, dpF(7f))
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = context.dp(4f)
                        },
                    )
                }
            } else if (step.argsSummary.isNotEmpty()) {
                bodyCol.addView(
                    buildProcessArgsChipsRow(context, step.argsSummary, palette),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = context.dp(4f)
                    },
                )
            }

            if (step.outputLog.isNotBlank() && (!isLive || isStepFailed || isStepBlocked)) {
                val trimmedOut = step.outputLog.trim()
                bodyCol.addView(
                    TextView(context).apply {
                        text = trimmedOut
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        typeface = Typeface.MONOSPACE
                        setTextColor(if (isStepFailed && isFatalError) palette.danger else palette.textSecondary)
                        maxLines = 3
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(2f), dp(3f), 0, 0)
                        if (onOpenFullLog != null) {
                            contentDescription = L("点按查看完整日志", "Tap to view full log")
                            setOnClickListener { onOpenFullLog() }
                        }
                    },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
                )
            }
        }

        itemRow.addView(bodyCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        stepsContainer.addView(itemRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    ensureLayoutChainReachesRoot(stepsContainer, forceRootSchedule = false)
}

/**
 * Quiet-Luxury inline tool timeline card (used for mid-response tools that occur after answer prose):
 * - Always spans full message column width from initial run through completion so the header never
 *   jumps horizontally between short and long widths.
 * - When expanded (or while live): reveals the vertical step timeline inside the same rounded card.
 */
internal class InlineToolGroupCardView(context: Context) : LinearLayout(context) {

    var onToggleExpand: ((groupKey: String, currentlyExpanded: Boolean, isLiveGroup: Boolean) -> Unit)? = null

    private val cardBgDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpF(13f)
    }

    private val headerRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(44f)
        setPadding(dp(12f), dp(8.5f), dp(12f), dp(8.5f))
        isClickable = true
        isFocusable = true
    }
    private val headerOrbital = ReasoningOrbitalView(context)
    private val headerTitleTv = ShimmerTextView(context).apply {
        textSize = 12.5f
        typeface = fontMedium
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val headerMetaTv = TextView(context).apply {
        textSize = 11.5f
        typeface = fontMedium
        fontFeatureSettings = "tnum"
        includeFontPadding = false
        maxLines = 1
    }
    private val headerChevron = ImageView(context)

    private val bodyHost = AccordionRevealContainer(context)
    private val bodyWrap = LinearLayout(context).apply {
        orientation = VERTICAL
    }
    private val headerBodyDivider = View(context)
    private val stepsCard = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(12f), dp(10f), dp(12f), dp(11f))
    }
    private val stepsContainer = LinearLayout(context).apply {
        orientation = VERTICAL
    }
    private val logLinkTv = TextView(context).apply {
        text = L("查看完整日志", "View full log")
        textSize = 13f
        typeface = fontMedium
        minHeight = dp(44f)
        gravity = Gravity.CENTER_VERTICAL
        compoundDrawablePadding = dp(3f)
        setPadding(dp(23f), 0, dp(8f), 0)
    }

    private var boundGroupKey: String = ""
    private var showAllSteps: Boolean = false
    private var boundSteps: List<BotProcessStep> = emptyList()
    private var boundAllStepsForSheet: List<BotProcessStep> = emptyList()
    private var boundThinkingForSheet: String? = null
    private var boundIsLive: Boolean = false
    private var boundIsExpanded: Boolean = false
    private var boundHasError: Boolean = false
    private var boundParentStreaming: Boolean = false
    private var boundPalette: ThemePalette? = null
    private var lastBodySig: String? = null
    private var animFraction: Float = 0f

    private val accordionSpring = ChoreographerSpringAnimator(
        stiffness = MiloMotion.SPRING_ACCORDION_STIFFNESS,
        dampingRatio = MiloMotion.SPRING_ACCORDION_DAMPING,
        onUpdate = { pos ->
            applyAccordionFraction((pos / MiloMotion.SPRING_NORM_SCALE).coerceIn(0f, 1f))
        },
        onSettle = {
            applyAccordionFraction(if (boundIsExpanded) 1f else 0f)
        },
    )

    private val liveClockViews = mutableListOf<Pair<TextView, BotProcessStep>>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var clockScheduled = false
    private val clockRunnable = Runnable {
        clockScheduled = false
        if (!isAttachedToWindow || !isShown || !boundIsLive) return@Runnable
        updateLiveClocks()
        scheduleClockTick()
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        background = cardBgDrawable

        headerRow.addView(
            headerOrbital,
            LayoutParams(dp(12f), dp(12f)).apply { marginEnd = dp(8f) },
        )
        headerRow.addView(
            headerTitleTv,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
        )
        headerRow.addView(
            headerMetaTv,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(7f) },
        )
        headerRow.addView(
            headerChevron,
            LayoutParams(dp(11f), dp(11f)),
        )
        headerRow.setOnTouchListener { v, ev ->
            if (!v.isClickable) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .alpha(0.72f)
                        .setDuration(MiloMotion.PRESS_DOWN_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .alpha(1f)
                        .setDuration(MiloMotion.PRESS_UP_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .start()
                }
            }
            false
        }
        headerRow.setOnClickListener { _ ->
            onToggleExpand?.invoke(boundGroupKey, boundIsExpanded, boundIsLive)
        }

        logLinkTv.setOnClickListener { _ ->
            BotSheets.showProcessLogSheet(context, boundAllStepsForSheet, boundThinkingForSheet)
        }

        stepsCard.addView(stepsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        stepsCard.addView(logLinkTv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        bodyWrap.addView(
            headerBodyDivider,
            LayoutParams(LayoutParams.MATCH_PARENT, 1).apply {
                marginStart = dp(12f)
                marginEnd = dp(12f)
            },
        )
        bodyWrap.addView(
            stepsCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        bodyHost.addView(
            bodyWrap,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(bodyHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        applyAccordionFraction(0f)
    }

    private fun applyCardSurfaceForFraction(fraction: Float) {
        val palette = boundPalette ?: return
        val clamped = fraction.coerceIn(0f, 1f)
        val expandedFill = ColorUtils.blendARGB(
            palette.bgChat,
            palette.bgElevated,
            if (palette.isDark) 0.42f else 0.46f,
        )
        val fillAlpha = (255f * clamped).roundToInt().coerceIn(0, 255)
        val cardFill = if (fillAlpha == 0) 0x00000000 else ColorUtils.setAlphaComponent(expandedFill, fillAlpha)
        val cardStroke = when {
            boundHasError -> ColorUtils.setAlphaComponent(palette.warning, 82)
            clamped > 0.005f -> {
                val maxA = if (palette.isDark) 96 else 78
                ColorUtils.setAlphaComponent(palette.borderStrong, (maxA * clamped).roundToInt().coerceIn(0, 255))
            }
            else -> 0x00000000
        }
        cardBgDrawable.setColor(cardFill)
        cardBgDrawable.setStroke(if (cardStroke == 0) 0 else dp(0.55f).coerceAtLeast(1), cardStroke)
    }

    private fun applyAccordionFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        animFraction = clamped
        bodyHost.setRevealFraction(clamped, expanding = boundIsExpanded)
        headerChevron.rotation = clamped * 180f
        applyCardSurfaceForFraction(clamped)
    }

    fun bind(
        groupKey: String,
        steps: List<BotProcessStep>,
        allMessageSteps: List<BotProcessStep>,
        thinkingText: String?,
        parentIsStreaming: Boolean,
        isExpanded: Boolean,
        palette: ThemePalette,
    ) {
        val groupChanged = boundGroupKey != groupKey
        val wasExpanded = boundIsExpanded
        if (groupChanged) {
            showAllSteps = false
            lastBodySig = null
        }
        boundGroupKey = groupKey
        boundSteps = steps
        boundAllStepsForSheet = allMessageSteps
        boundThinkingForSheet = thinkingText?.takeIf { it.isNotBlank() }
        boundParentStreaming = parentIsStreaming
        boundPalette = palette

        val isLive = parentIsStreaming && steps.any { resolveEffectiveStepStatus(it, parentIsStreaming = true) == "running" }
        val hasError = !isLive && steps.any {
            val st = resolveEffectiveStepStatus(it, parentIsStreaming = false)
            st == "failed" || st == "blocked"
        }
        boundIsLive = isLive
        boundIsExpanded = isExpanded
        boundHasError = hasError

        headerBodyDivider.setBackgroundColor(ColorUtils.setAlphaComponent(palette.border, 120))

        val visualState = when {
            isLive -> ReasoningVisualState.STREAMING
            hasError -> ReasoningVisualState.ERROR
            else -> ReasoningVisualState.COMPLETED
        }
        headerOrbital.bind(visualState, palette)

        val summaryTitle = summarizeToolGroup(steps, parentIsStreaming)
        headerTitleTv.text = summaryTitle
        val titleBaseColor = when {
            hasError -> palette.warning
            isLive -> ColorUtils.blendARGB(palette.textMuted, palette.textSecondary, 0.45f)
            isExpanded -> palette.textPrimary
            else -> ColorUtils.blendARGB(palette.textPrimary, palette.textSecondary, 0.30f)
        }
        val titleHighlightColor = ColorUtils.blendARGB(palette.textSecondary, palette.textPrimary, 0.72f)
        headerTitleTv.setShimmerState(isLive && !hasError, titleBaseColor, titleHighlightColor)
        headerMetaTv.setTextColor(if (isLive) palette.textPrimary else palette.textMuted)
        headerChevron.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_DOWN, palette.textMuted, dpF(1.75f)))
        headerRow.contentDescription = buildString {
            append(summaryTitle)
            append(if (isExpanded) L("，已展开", ", expanded") else L("，点按展开", ", tap to expand"))
        }

        if (isExpanded || animFraction > 0.005f) {
            val sig = buildBodySignature(steps, isLive, parentIsStreaming, palette) + "|all=$showAllSteps"
            if (lastBodySig != sig || (steps.isNotEmpty() && (stepsContainer.childCount == 0 || stepsContainer.visibility != View.VISIBLE))) {
                lastBodySig = sig
                stepsContainer.visibility = if (steps.isNotEmpty()) View.VISIBLE else View.GONE
                populateTimelineStepsInto(
                    context = context,
                    stepsContainer = stepsContainer,
                    steps = steps,
                    isLive = isLive,
                    parentIsStreaming = parentIsStreaming,
                    isFatalError = hasError,
                    palette = palette,
                    liveClockViews = liveClockViews,
                    collapseMiddleWhenSettled = !showAllSteps,
                    onExpandAllSteps = {
                        showAllSteps = true
                        lastBodySig = null
                        bind(
                            groupKey = boundGroupKey,
                            steps = boundSteps,
                            allMessageSteps = boundAllStepsForSheet,
                            thinkingText = boundThinkingForSheet,
                            parentIsStreaming = boundParentStreaming,
                            isExpanded = boundIsExpanded,
                            palette = palette,
                        )
                    },
                    onOpenFullLog = {
                        val sheetSteps = if (boundAllStepsForSheet.isNotEmpty()) boundAllStepsForSheet else boundSteps
                        BotSheets.showProcessLogSheet(context, sheetSteps, boundThinkingForSheet)
                    },
                )
                val showLog = steps.isNotEmpty()
                logLinkTv.visibility = if (showLog) View.VISIBLE else View.GONE
                logLinkTv.text = L("查看完整日志", "View full log")
                logLinkTv.contentDescription = L("查看完整日志", "View full log")
                logLinkTv.setTextColor(palette.textSecondary)
                val chev = AppIconDrawable(AppIcon.CHEVRON_RIGHT, palette.textSecondary, dpF(1.75f)).apply {
                    setBounds(0, 0, dp(11f), dp(11f))
                }
                logLinkTv.setCompoundDrawablesRelative(null, null, chev, null)
                bodyHost.invalidateMeasuredContent()
            } else if (steps.isNotEmpty() && hasUnlaidOutVisibleDescendant(stepsContainer)) {
                bodyHost.invalidateMeasuredContent()
            }
        } else {
            liveClockViews.clear()
        }

        val targetFraction = if (isExpanded) 1f else 0f
        if (groupChanged) {
            bodyHost.invalidateMeasuredContent()
            accordionSpring.snapTo(targetFraction * MiloMotion.SPRING_NORM_SCALE)
        } else if (wasExpanded != isExpanded) {
            if (ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow && isShown) {
                accordionSpring.animateTo(
                    startPos = animFraction * MiloMotion.SPRING_NORM_SCALE,
                    targetPos = targetFraction * MiloMotion.SPRING_NORM_SCALE,
                    initialVelocity = accordionSpring.currentVelocity,
                )
            } else {
                accordionSpring.snapTo(targetFraction * MiloMotion.SPRING_NORM_SCALE)
            }
        } else if (!accordionSpring.isRunning && kotlin.math.abs(animFraction - targetFraction) > 0.005f) {
            accordionSpring.snapTo(targetFraction * MiloMotion.SPRING_NORM_SCALE)
        } else {
            applyCardSurfaceForFraction(animFraction)
        }

        updateLiveClocks()
        if (isLive) {
            scheduleClockTick()
        } else {
            cancelClockTick()
        }
    }

    private fun buildBodySignature(
        steps: List<BotProcessStep>,
        isLive: Boolean,
        parentIsStreaming: Boolean,
        palette: ThemePalette,
    ): String = buildString {
        append(isLive).append('|').append(parentIsStreaming).append('|')
            .append(palette.isDark).append('|').append(palette.accent).append('|')
            .append(MiloL10n.isEnglish).append('|').append(steps.size)
        for (st in steps) {
            append('#').append(st.uid).append(':').append(st.title).append(':')
                .append(st.status).append(':').append(st.toolKind).append(':')
                .append(st.toolName).append(':').append(st.isWarning).append(':')
                .append(st.target).append(':').append(st.command).append(':')
                .append(st.durationLabel).append(':').append(st.durationMs).append(':')
                .append(st.outputLog.hashCode()).append(':').append(st.argsSummary.hashCode())
        }
    }

    private fun updateLiveClocks() {
        val nowMs = System.currentTimeMillis()
        if (boundIsLive) {
            val earliestStart = boundSteps.mapNotNull { it.startedAtMs.takeIf { ts -> ts > 0L } }.minOrNull() ?: 0L
            val sec = if (earliestStart > 0L) ((nowMs - earliestStart) / 1000L).coerceAtLeast(0L) else 0L
            val headTxt = if (sec >= 15L) L("仍在执行 · ${sec}s", "Still running · ${sec}s") else "${sec}s"
            headerMetaTv.visibility = View.VISIBLE
            if (headerMetaTv.text?.toString() != headTxt) {
                headerMetaTv.text = headTxt
            }
            for ((tv, step) in liveClockViews) {
                val txt = formatStepDurationLabel(step, parentIsStreaming = true, nowWallMs = nowMs)
                if (tv.text?.toString() != txt) {
                    tv.text = txt
                }
            }
        } else {
            val totalMs = boundSteps.sumOf { it.durationMs.coerceAtLeast(0L) }
            val metaTxt = if (totalMs > 0L) {
                formatDurationMsCompact(totalMs)
            } else {
                boundSteps.lastOrNull()?.let { formatStepDurationLabel(it, parentIsStreaming = false, nowWallMs = nowMs) }.orEmpty()
            }
            if (metaTxt.isEmpty()) {
                headerMetaTv.visibility = View.GONE
            } else {
                headerMetaTv.visibility = View.VISIBLE
                if (headerMetaTv.text?.toString() != metaTxt) {
                    headerMetaTv.text = metaTxt
                }
            }
        }
    }

    private fun scheduleClockTick() {
        if (clockScheduled || !isAttachedToWindow || !boundIsLive) return
        clockScheduled = true
        mainHandler.postDelayed(clockRunnable, 1000L)
    }

    private fun cancelClockTick() {
        if (clockScheduled) {
            clockScheduled = false
            mainHandler.removeCallbacks(clockRunnable)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val targetFraction = if (boundIsExpanded) 1f else 0f
        if (!accordionSpring.isRunning && kotlin.math.abs(animFraction - targetFraction) > 0.005f) {
            accordionSpring.snapTo(targetFraction * MiloMotion.SPRING_NORM_SCALE)
        }
        if (boundIsExpanded && bodyHost.visibility == View.VISIBLE) {
            ensureLayoutChainReachesRoot(bodyHost, forceRootSchedule = false)
        }
        if (boundIsLive) {
            updateLiveClocks()
            scheduleClockTick()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelClockTick()
        if (accordionSpring.isRunning) {
            accordionSpring.stop()
            applyAccordionFraction(if (boundIsExpanded) 1f else 0f)
        }
        headerRow.animate().cancel()
        headerRow.alpha = 1f
    }
}
