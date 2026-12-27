package com.nexusai.app.ui.bot

import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.ShimmerTextView
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.BotRunState
import com.nexusai.app.state.AppStore
import java.util.Locale
import kotlin.math.max
import kotlin.math.sin

private object ReduceMotionCache {
    @Volatile
    private var cachedValue: Boolean = false

    @Volatile
    private var lastRefreshNs: Long = 0L

    @Volatile
    private var observerRegistered: Boolean = false

    private val lock = Any()
    private const val FALLBACK_TTL_NS = 30_000_000_000L

    fun isEnabled(context: Context): Boolean {
        if (observerRegistered && lastRefreshNs > 0L) {
            return cachedValue
        }
        val nowNs = System.nanoTime()
        if (lastRefreshNs > 0L && (nowNs - lastRefreshNs) in 0L until FALLBACK_TTL_NS) {
            return cachedValue
        }
        return refreshAndRegister(context, nowNs)
    }

    private fun readSystemValue(context: Context): Boolean = try {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    } catch (_: Throwable) {
        false
    }

    private fun refreshAndRegister(context: Context, nowNs: Long): Boolean {
        val appCtx = context.applicationContext ?: context
        val value = readSystemValue(appCtx)
        cachedValue = value
        lastRefreshNs = if (nowNs == 0L) 1L else nowNs
        if (!observerRegistered) {
            synchronized(lock) {
                if (!observerRegistered) {
                    try {
                        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
                        val resolver = appCtx.contentResolver
                        if (uri != null && resolver != null) {
                            val looper = Looper.getMainLooper()
                            val handler = if (looper != null) Handler(looper) else null
                            val observer = object : ContentObserver(handler) {
                                override fun onChange(selfChange: Boolean) {
                                    cachedValue = readSystemValue(appCtx)
                                    val t = System.nanoTime()
                                    lastRefreshNs = if (t == 0L) 1L else t
                                }
                            }
                            resolver.registerContentObserver(uri, false, observer)
                            observerRegistered = true
                        }
                    } catch (_: Throwable) {
                        // Keep TTL fallback in tests or restricted contexts
                    }
                }
            }
        }
        return value
    }
}

internal fun isReduceMotionEnabled(context: Context): Boolean = try {
    ReduceMotionCache.isEnabled(context)
} catch (_: Throwable) {
    false
}

internal fun extractBotThinkingSnippet(thinkingRaw: String, maxChars: Int = 28): String {
    val lastLine = thinkingRaw
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .lastOrNull()
        ?: return ""
    val cleaned = lastLine
        .replace("**", "")
        .replace("`", "")
        .trim()
    return if (cleaned.length <= maxChars) cleaned else cleaned.take(maxChars - 1) + "…"
}

/**
 * Low-power, zero-allocation 3-dot staggered IM typing indicator synced to Choreographer.
 * Automatically releases frame callbacks on detach.
 */
internal class BotTypingDotsView(
    context: Context,
    private val dotDiameterDp: Float = 6f,
) : View(context), Choreographer.FrameCallback {

    var tintColor: Int = 0xFF868686.toInt()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var running = false
    private var startNanos = 0L
    private var elapsedSec = 0.0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val d = dpF(dotDiameterDp)
        val gap = dpF(max(4f, dotDiameterDp * 0.72f))
        val w = (d * 3f + gap * 2f + dpF(4f)).toInt()
        val h = (d + dpF(7f)).toInt()
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isShown) startAnim()
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isShown && isAttachedToWindow) {
            startAnim()
        } else {
            stopAnim()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown && isAttachedToWindow) {
            startAnim()
        } else {
            stopAnim()
        }
    }

    private fun startAnim() {
        if (running || !isShown || isReduceMotionEnabled(context)) return
        running = true
        startNanos = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun stopAnim() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running || !isAttachedToWindow || !isShown || isReduceMotionEnabled(context)) {
            running = false
            return
        }
        if (startNanos == 0L) startNanos = frameTimeNanos
        elapsedSec = (frameTimeNanos - startNanos) / 1_000_000_000.0
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDraw(canvas: Canvas) {
        val reduce = isReduceMotionEnabled(context)
        val r = dpF(dotDiameterDp) * 0.5f
        val gap = dpF(max(4f, dotDiameterDp * 0.72f))
        val totalW = r * 6f + gap * 2f
        val startX = (width - totalW) * 0.5f + r
        val baseY = height * 0.5f + dpF(1f)
        val maxLift = dpF(2.8f)

        for (i in 0..2) {
            val phase = elapsedSec * 5.2 - i * 0.72
            val wave = if (reduce) 0.5 else max(0.0, sin(phase))
            val alpha = ((0.34 + 0.62 * wave) * 255.0).toInt().coerceIn(0, 255)
            val lift = if (reduce) 0f else (wave * maxLift).toFloat()
            dotPaint.color = ColorUtils.setAlphaComponent(tintColor, alpha)
            canvas.drawCircle(startX + i * (r * 2f + gap), baseY - lift, r, dotPaint)
        }
    }
}

/**
 * Three-stage IM presence bubble for Bot chats:
 * - Stage A/B (0..2.5s without tools/thinking): compact 3-dot liquid breathing capsule.
 * - Stage C (thinking / tool activity / > 2.5s): sleek single-line humanized activity pill
 *   with tabular live elapsed timer and tap-to-expand reasoning/steps.
 */
internal class BotLivePresenceView(context: Context) : LinearLayout(context) {

    private val dotsView = BotTypingDotsView(context, dotDiameterDp = 5.8f)
    private val statusTv = ShimmerTextView(context).apply {
        textSize = 13.5f
        typeface = fontMedium
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        visibility = View.GONE
    }
    private val timerTv = TextView(context).apply {
        textSize = 11.5f
        typeface = fontRegular
        fontFeatureSettings = "tnum"
        maxLines = 1
        includeFontPadding = false
        visibility = View.GONE
    }
    private val chevronIv = ImageView(context).apply {
        visibility = View.GONE
    }

    private var boundCreatedAtMs: Long = 0L
    private var boundActivityLabel: String = ""
    private var boundThinkingText: String = ""
    private var boundProcessStepsCount: Int = 0
    private var boundCanExpand: Boolean = false
    private var boundIsExpanded: Boolean = false
    private var boundMaxWidthPx: Int = 0
    private var onToggleTrace: (() -> Unit)? = null
    private var lastBgKey: Long = Long.MIN_VALUE
    private var lastChevronKey: Long = Long.MIN_VALUE

    private val tickHandler = Handler(Looper.getMainLooper())
    private var tickScheduled = false
    private val tickRunnable = object : Runnable {
        override fun run() {
            tickScheduled = false
            if (!isAttachedToWindow || !isShown) return
            refreshStageVisuals()
            scheduleTick()
        }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(44f)
        setPadding(dp(14f), dp(10f), dp(14f), dp(10f))

        addView(dotsView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(
            statusTv,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8f)
            },
        )
        addView(
            timerTv,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8f)
            },
        )
        addView(
            chevronIv,
            LayoutParams(dp(13f), dp(13f)).apply {
                marginStart = dp(4f)
            },
        )
        setOnClickListener { v ->
            if (boundCanExpand) {
                onToggleTrace?.invoke()
            }
        }
    }

    fun bind(
        createdAtMs: Long,
        activityLabel: String?,
        thinkingText: String?,
        processStepsCount: Int,
        canExpandTrace: Boolean,
        maxWidthPx: Int,
        isExpanded: Boolean = false,
        onToggleTrace: () -> Unit,
    ) {
        this.boundCreatedAtMs = createdAtMs
        this.boundActivityLabel = activityLabel?.trim().orEmpty()
        this.boundThinkingText = thinkingText?.trim().orEmpty()
        this.boundProcessStepsCount = processStepsCount
        this.boundCanExpand = canExpandTrace
        this.boundIsExpanded = isExpanded
        this.boundMaxWidthPx = maxWidthPx
        this.onToggleTrace = onToggleTrace
        isClickable = canExpandTrace
        isFocusable = canExpandTrace
        refreshStageVisuals()
        if (isAttachedToWindow) {
            scheduleTick()
        }
    }

    private fun refreshStageVisuals() {
        val p = AppStore.palette
        val nowMs = System.currentTimeMillis()
        val elapsedSec = if (boundCreatedAtMs > 0L) max(0.0, (nowMs - boundCreatedAtMs) / 1000.0) else 0.0
        val snippet = extractBotThinkingSnippet(boundThinkingText)
        val showActivityStage = boundActivityLabel.isNotEmpty() ||
            snippet.isNotEmpty() ||
            boundProcessStepsCount > 0 ||
            elapsedSec >= 2.5

        val bgKey = (p.botBubbleIn.toLong() shl 33) xor
            (if (showActivityStage) 1L else 0L)
        if (bgKey != lastBgKey) {
            lastBgKey = bgKey
            background = roundedBg(
                fillColor = p.botBubbleIn,
                radiusPx = dpF(18f),
            )
            elevation = 0f
        }

        if (!showActivityStage) {
            dotsView.tintColor = p.textSecondary
            statusTv.setShimmerState(false, p.textPrimary, p.textPrimary)
            statusTv.visibility = View.GONE
            timerTv.visibility = View.GONE
            chevronIv.visibility = View.GONE
            alpha = if (elapsedSec < 0.22 && !isReduceMotionEnabled(context)) 0.68f else 1f
            contentDescription = L("对方正在输入", "Typing")
        } else {
            alpha = 1f
            dotsView.tintColor = p.accent
            val label = when {
                boundActivityLabel.isNotEmpty() -> MiloL10n.localize(boundActivityLabel)
                snippet.isNotEmpty() -> L("正在想 · $snippet", "Thinking · $snippet")
                boundProcessStepsCount > 0 -> L("正在处理第 $boundProcessStepsCount 步…", "Working on step $boundProcessStepsCount…")
                else -> L("正在梳理思路…", "Organizing thoughts…")
            }
            statusTv.visibility = View.VISIBLE
            statusTv.text = label
            val shimmerBase = ColorUtils.blendARGB(p.textMuted, p.textSecondary, 0.45f)
            val shimmerHighlight = ColorUtils.blendARGB(p.textSecondary, p.textPrimary, 0.72f)
            statusTv.setShimmerState(!isReduceMotionEnabled(context), shimmerBase, shimmerHighlight)
            if (boundMaxWidthPx > 0) {
                statusTv.maxWidth = (boundMaxWidthPx - dp(92f)).coerceAtLeast(dp(110f))
            }
            if (elapsedSec >= 1.5) {
                timerTv.visibility = View.VISIBLE
                timerTv.text = String.format(Locale.ROOT, "%.1fs", elapsedSec)
                timerTv.setTextColor(p.textMuted)
            } else {
                timerTv.visibility = View.GONE
            }
            if (boundCanExpand) {
                chevronIv.visibility = View.VISIBLE
                val chevronKey = (p.textMuted.toLong() shl 1) xor (if (boundIsExpanded) 1L else 0L)
                if (chevronKey != lastChevronKey) {
                    lastChevronKey = chevronKey
                    val icon = if (boundIsExpanded) AppIcon.CHEVRON_DOWN else AppIcon.CHEVRON_RIGHT
                    chevronIv.setImageDrawable(AppIconDrawable(icon, p.textMuted, dpF(1.8f)))
                }
                contentDescription = if (boundIsExpanded) {
                    L("$label，点按收起思考与执行过程", "$label, tap to collapse thinking & steps")
                } else {
                    L("$label，点按展开思考与执行过程", "$label, tap to expand thinking & steps")
                }
            } else {
                chevronIv.visibility = View.GONE
                contentDescription = label
            }
        }
    }

    private fun scheduleTick() {
        if (tickScheduled || !isAttachedToWindow || !isShown) return
        tickScheduled = true
        tickHandler.postDelayed(tickRunnable, 250L)
    }

    fun stopTick() {
        tickScheduled = false
        tickHandler.removeCallbacks(tickRunnable)
        dotsView.stopAnim()
        val p = AppStore.palette
        statusTv.setShimmerState(false, p.textPrimary, p.textPrimary)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshStageVisuals()
        if (isShown) scheduleTick()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isShown && isAttachedToWindow) {
            refreshStageVisuals()
            scheduleTick()
        } else {
            tickScheduled = false
            tickHandler.removeCallbacks(tickRunnable)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown && isAttachedToWindow) {
            refreshStageVisuals()
            scheduleTick()
        } else {
            tickScheduled = false
            tickHandler.removeCallbacks(tickRunnable)
        }
    }

    override fun onDetachedFromWindow() {
        stopTick()
        super.onDetachedFromWindow()
    }
}

/**
 * Resolves a rich, contextual status emoji displayed right after the Bot's name while a turn is active,
 * and returns null once the turn finishes (IDLE / SCHEDULED_WATCH) so the emoji disappears cleanly.
 */
fun resolveBotPresenceEmoji(
    runState: BotRunState,
    liveStatusText: String?,
    activityLabel: String?,
    hasThinking: Boolean,
    hasStreamingText: Boolean,
    hasProcessSteps: Boolean,
    liveEmoji: String? = null,
): String? = when (runState) {
    BotRunState.IDLE, BotRunState.SCHEDULED_WATCH -> null
    BotRunState.APPROVAL_PAUSED -> liveEmoji?.takeIf { it.isNotBlank() } ?: "✋"
    BotRunState.QUESTION_PENDING -> liveEmoji?.takeIf { it.isNotBlank() } ?: "❓"
    BotRunState.TAKEOVER_REQUIRED -> liveEmoji?.takeIf { it.isNotBlank() } ?: "🤝"
    BotRunState.RUNNING -> {
        liveEmoji?.trim()?.takeIf { it.isNotEmpty() } ?: run {
            val phrase = listOfNotNull(activityLabel, liveStatusText)
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
            if (hasStreamingText && activityLabel.isNullOrBlank()) {
                "⌨️"
            } else {
                botPresenceEmojiForPhrase(phrase, hasThinking = hasThinking, hasProcessSteps = hasProcessSteps)
            }
        }
    }
}

fun botPresenceEmojiForPhrase(
    phrase: String,
    hasThinking: Boolean = false,
    hasProcessSteps: Boolean = false,
): String {
    val s = phrase.lowercase(Locale.ROOT)
    return when {
        s.contains("正在输入") || s.contains("回复") || s.contains("typing") || s.contains("replying") -> "⌨️"
        s == "已读" || s.contains("已读") || s == "seen" -> "👀"
        s.contains("长期记忆") || s.contains("画像") || s.contains("memory") -> "🗂️"
        s.contains("技能") || s.contains("扩展工具") || s.contains("mcp") || s.contains("skill") || s.contains("plugin") -> "🧩"
        s.contains("盲审") || s.contains("辩论") || s.contains("debate") || s.contains("review") -> "⚖️"
        s.contains("协作") || s.contains("队友") || s.contains("协同") || s.contains("teammate") || s.contains("collaborat") -> "🤝"
        s.contains("浏览器") || s.contains("browser") -> "🖥️"
        s.contains("配图") || s.contains("生成图") || s.contains("image") || s.contains("draw") -> "🎨"
        s.contains("回滚") || s.contains("快照") || s.contains("rollback") || s.contains("snapshot") -> "⏪"
        s.contains("定时") || s.contains("例程") || s.contains("schedule") || s.contains("cron") -> "⏰"
        s.contains("本机") || s.contains("日历") || s.contains("备忘") || s.contains("calendar") || s.contains("reminder") -> "📅"
        s.contains("查资料") || s.contains("联网") || s.contains("网页") || s.contains("web") || s.contains("brows") -> "🌐"
        s.contains("测试") || s.contains("test") -> "🧪"
        s.contains("构建") || s.contains("编译") || s.contains("打包") || s.contains("build") || s.contains("compil") -> "⚙️"
        s.contains("变更") || s.contains("git") || s.contains("diff") -> "🔀"
        s.contains("修改") || s.contains("编辑") || s.contains("写入") || s.contains("edit") || s.contains("write") || s.contains("modify") -> "✍️"
        s.contains("翻看") || s.contains("读取") || s.contains("查看") || s.contains("read") -> "📖"
        s.contains("检索") || s.contains("搜索") || s.contains("查找") || s.contains("search") || s.contains("grep") -> "🔍"
        s.contains("执行命令") || s.contains("终端") || s.contains("shell") || s.contains("命令") || s.contains("command") || s.contains("terminal") -> "⚡"
        s.contains("拆解") || s.contains("派单") || s.contains("工单") || s.contains("协调") || s.contains("汇总") || s.contains("dispatch") || s.contains("ticket") -> "🤝"
        s.contains("等待") || s.contains("确认") || s.contains("waiting") || s.contains("approval") || s.contains("confirm") -> "✋"
        s.contains("思考") || s.contains("梳理") || s.contains("分析") || s.contains("规划") || s.contains("think") || s.contains("organiz") || s.contains("analyz") || s.contains("plan") -> "🤔"
        s.contains("推进") || s.contains("处理") || s.contains("working") || s.contains("running") -> "⚡"
        hasThinking -> "🧠"
        hasProcessSteps -> "⚡"
        else -> "⌨️"
    }
}
