package com.nexusai.app.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.ThemePalette
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold

/**
 * Pure display formatter for subscription tier labels, quota window titles, and compact
 * reset countdowns. Works identically for both new concise daemon payloads and legacy cached strings.
 */
object QuotaDisplayFormatter {
    private val rxSecReset = Regex("""^(\d+)\s*秒后重置$""")
    private val rxMinReset = Regex("""^(\d+)\s*分钟后重置$""")
    private val rxHourReset = Regex("""^(\d+)\s*小时后重置$""")
    private val rxHourMinReset = Regex("""^(\d+)\s*小时\s*(\d+)\s*分(?:钟)?后重置$""")
    private val rxDayReset = Regex("""^(\d+)\s*天后重置$""")
    private val rxDayHourReset = Regex("""^(\d+)\s*天\s*(\d+)\s*小时后重置$""")

    private val brandPrefixes = listOf(
        "google one ai ",
        "google ai ",
        "google ",
        "antigravity ",
        "chatgpt ",
        "openai ",
        "claude ",
        "anthropic ",
        "opencode ",
        "deepseek ",
        "codex ",
        "gemini ",
        "ollama ",
    )

    fun compactPlanTier(provider: String, rawPlan: String): String {
        var s = rawPlan.trim()
        if (s.isEmpty()) return ""
        // Strip mobile-direct suffix if present on fallback entries
        if (s.contains(" · ")) {
            val left = s.substringBefore(" · ").trim()
            if (left.isNotEmpty()) s = left
        }
        when (s.lowercase()) {
            "api key 按需", "api key on-demand" -> return "API"
            "cli 已登录", "cli signed in", "codex cli", "gemini cli" -> return "CLI"
            "本地 ollama", "local ollama", "本地", "local" -> return L("本地", "Local")
            "byom 自定义", "custom byom" -> return "BYOM"
            "opencode 免费", "opencode free", "免费", "free" -> return L("免费", "Free")
        }
        val provTrim = provider.trim()
        val prefixes = buildList {
            if (provTrim.isNotEmpty()) add("${provTrim.lowercase()} ")
            addAll(brandPrefixes)
        }
        while (true) {
            val lower = s.lowercase()
            var stripped = false
            for (pref in prefixes) {
                if (lower.startsWith(pref) && s.length > pref.length) {
                    s = s.substring(pref.length).trim()
                    stripped = true
                    break
                }
            }
            if (!stripped) break
        }
        if (provTrim.isNotEmpty() && s.equals(provTrim, ignoreCase = true)) {
            return ""
        }
        return when (s.lowercase()) {
            "free", "免费" -> L("免费", "Free")
            else -> MiloL10n.localize(s)
        }
    }

    fun compactWindowLabel(windowId: String, rawLabel: String): String {
        return when (windowId.trim().lowercase()) {
            "5h" -> L("5 小时", "5h")
            "weekly" -> L("每周", "Weekly")
            "opus_weekly" -> L("Opus 周", "Opus Weekly")
            "sonnet_weekly" -> L("Sonnet 周", "Sonnet Weekly")
            "gemini_5h" -> "Gemini 5h"
            "gemini_weekly" -> L("Gemini 周", "Gemini Weekly")
            "3p_weekly" -> L("Claude/GPT 周", "Claude/GPT Weekly")
            "3p_5h" -> "Claude/GPT 5h"
            else -> {
                val trimmed = rawLabel.trim()
                when (trimmed) {
                    "5 小时余量", "5小时余量", "5 小时", "5h Remaining" -> L("5 小时", "5h")
                    "周余量", "每周", "Weekly Remaining" -> L("每周", "Weekly")
                    "Gemini 5 小时", "Gemini 5小时", "Gemini 5h" -> "Gemini 5h"
                    "Gemini 周余量", "Gemini 周", "Gemini Weekly" -> L("Gemini 周", "Gemini Weekly")
                    "Claude/GPT 周余量", "Claude/GPT 周", "Claude/GPT Weekly" -> L("Claude/GPT 周", "Claude/GPT Weekly")
                    "Opus 周余量", "Opus 周", "Opus Weekly" -> L("Opus 周", "Opus Weekly")
                    "Sonnet 周余量", "Sonnet 周", "Sonnet Weekly" -> L("Sonnet 周", "Sonnet Weekly")
                    else -> {
                        val stripped = trimmed
                            .removeSuffix("余量")
                            .removeSuffix(" Remaining")
                            .trim()
                        MiloL10n.localize(if (stripped.isNotEmpty()) stripped else trimmed)
                    }
                }
            }
        }
    }

    fun compactResetCountdown(rawReset: String): String {
        val trimmed = rawReset.trim()
        if (trimmed.isEmpty()) return ""
        when (trimmed.lowercase()) {
            "即将重置", "resetting soon", "待刷新", "pending refresh" -> return ""
        }
        if (trimmed.startsWith("Resets in ", ignoreCase = true)) {
            return trimmed.substring("Resets in ".length).trim()
        }
        rxSecReset.matchEntire(trimmed)?.let { return "${it.groupValues[1]}s" }
        rxMinReset.matchEntire(trimmed)?.let { return "${it.groupValues[1]}m" }
        rxHourReset.matchEntire(trimmed)?.let { return "${it.groupValues[1]}h" }
        rxHourMinReset.matchEntire(trimmed)?.let { return "${it.groupValues[1]}h ${it.groupValues[2]}m" }
        rxDayReset.matchEntire(trimmed)?.let { return "${it.groupValues[1]}d" }
        rxDayHourReset.matchEntire(trimmed)?.let { return "${it.groupValues[1]}d ${it.groupValues[2]}h" }
        return MiloL10n.localize(trimmed)
    }

    fun compactTokens(tokens: Long): String {
        val t = tokens.coerceAtLeast(0L)
        return when {
            t >= 1_000_000_000L -> String.format(java.util.Locale.US, "%.2fB", t / 1_000_000_000.0)
            t >= 1_000_000L -> String.format(java.util.Locale.US, "%.2fM", t / 1_000_000.0)
            t >= 1_000L -> String.format(java.util.Locale.US, "%.1fK", t / 1_000.0)
            else -> t.toString()
        }
    }

    fun compactCostUSD(cost: Double): String {
        if (cost <= 0.0 || cost.isNaN()) return "$0.00"
        return if (cost < 0.01) {
            String.format(java.util.Locale.US, "$%.3f", cost)
        } else {
            String.format(java.util.Locale.US, "$%.2f", cost)
        }
    }
}

/**
 * Embedded-text quota pill bar with proportional soft-tinted fill behind left label,
 * optional compact reset countdown (omitted when empty), and right-aligned tabular percentage
 * contained inside the bar for clean full-width alignment across Settings and Usage Popover.
 */
class QuotaWindowBarView(
    context: Context,
    palette: ThemePalette,
    label: String,
    resetLabel: String,
    remainingPercent: Int,
    isEnabled: Boolean = true,
    heightDp: Float = 38f,
) : FrameLayout(context) {

    private val clampedPct = remainingPercent.coerceIn(0, 100)
    private val fillFraction = if (isEnabled) clampedPct / 100f else 0f
    private val cornerRadiusPx = dpF(10f)
    private val partialRightRadiusPx = dpF(8f)
    private val minFillWidthPx = dpF(10f)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = if (palette.isDark) {
            ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 14)
        } else {
            0xFFF1F1F1.toInt()
        }
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = when {
            !isEnabled -> ColorUtils.setAlphaComponent(palette.textMuted, if (palette.isDark) 30 else 22)
            clampedPct <= 20 -> ColorUtils.setAlphaComponent(palette.danger, if (palette.isDark) 58 else 38)
            clampedPct <= 45 -> ColorUtils.setAlphaComponent(palette.warning, if (palette.isDark) 56 else 40)
            else -> if (palette.isDark) {
                ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 28)
            } else {
                ColorUtils.setAlphaComponent(0xFF000000.toInt(), 22)
            }
        }
    }

    private val clipPath = Path()
    private val boundsRect = RectF()
    private val fillRect = RectF()

    init {
        setWillNotDraw(false)
        minimumHeight = dp(heightDp)

        val innerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13f), 0, dp(13f), 0)
        }
        innerRow.addView(
            TextView(context).apply {
                text = label
                textSize = 13.5f
                typeface = fontMedium
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (isEnabled) palette.textPrimary else palette.textMuted)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            },
        )
        if (resetLabel.isNotEmpty()) {
            innerRow.addView(
                TextView(context).apply {
                    text = resetLabel
                    textSize = 12.5f
                    typeface = fontRegular
                    fontFeatureSettings = "tnum"
                    includeFontPadding = false
                    maxLines = 1
                    setTextColor(
                        if (isEnabled) {
                            ColorUtils.setAlphaComponent(palette.textSecondary, 215)
                        } else {
                            ColorUtils.setAlphaComponent(palette.textMuted, 170)
                        },
                    )
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8f)
                },
            )
        }
        innerRow.addView(
            TextView(context).apply {
                text = "${clampedPct}%"
                textSize = 13.5f
                typeface = fontSemibold
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                gravity = Gravity.END
                minWidth = dp(42f)
                setTextColor(
                    when {
                        !isEnabled -> palette.textMuted
                        clampedPct <= 20 -> palette.danger
                        else -> palette.textPrimary
                    },
                )
            },
        )
        addView(innerRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(heightDp)))

        contentDescription = buildString {
            append(label)
            if (resetLabel.isNotEmpty()) {
                append(' ')
                append(resetLabel)
            }
            append(' ')
            append(clampedPct)
            append('%')
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        boundsRect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(boundsRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)

        val saveCount = canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRoundRect(boundsRect, cornerRadiusPx, cornerRadiusPx, trackPaint)
        if (fillFraction > 0f) {
            val fillW = (w * fillFraction).coerceIn(minFillWidthPx.coerceAtMost(w), w)
            val rightRadius = if (fillFraction >= 0.995f) cornerRadiusPx else partialRightRadiusPx
            fillRect.set(0f, 0f, fillW, h)
            canvas.drawRoundRect(fillRect, rightRadius, rightRadius, fillPaint)
        }
        canvas.restoreToCount(saveCount)
    }
}
