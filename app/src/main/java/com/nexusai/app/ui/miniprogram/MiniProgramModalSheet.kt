package com.nexusai.app.ui.miniprogram

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.MiniProgramItem
import com.nexusai.app.model.ensureReadableAccentArgb
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.MiloToast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

internal fun MiniProgramItem.localizedName(): String {
    if (!MiloL10n.isEnglish) return name
    return when (id) {
        "mp_prompt" -> if (name == "提示词工坊") "Prompt Studio" else MiloL10n.localize(name)
        "mp_token" -> if (name == "Token估算") "Token Estimator" else MiloL10n.localize(name)
        "mp_translate" -> if (name == "翻译润色") "Translate & Polish" else MiloL10n.localize(name)
        "mp_json" -> if (name == "JSON 整理") "JSON Formatter" else MiloL10n.localize(name)
        "mp_regex" -> if (name == "正则助手") "Regex Helper" else MiloL10n.localize(name)
        "mp_api" -> if (name == "接口速测") "API Tester" else MiloL10n.localize(name)
        "mp_sketch" -> if (name == "灵感白板") "Sketch Board" else MiloL10n.localize(name)
        "mp_todo" -> if (name == "待办卡片") "Todo Card" else MiloL10n.localize(name)
        else -> MiloL10n.localize(name)
    }
}

internal fun localizeMiniProgramCategory(category: String): String {
    if (!MiloL10n.isEnglish) return category
    return when (category) {
        "全部" -> "All"
        "创作" -> "Creative"
        "效率" -> "Productivity"
        "语言" -> "Language"
        "工具" -> "Utilities"
        "研发" -> "Engineering"
        "灵感" -> "Ideas"
        "协作" -> "Collaboration"
        else -> MiloL10n.localize(category)
    }
}

internal fun MiniProgramItem.localizedCategory(): String = localizeMiniProgramCategory(category)

internal fun MiniProgramItem.localizedSummary(): String {
    if (!MiloL10n.isEnglish) return summary
    return when (id) {
        "mp_prompt" -> if (summary == "常用指令模板") "Reusable prompt templates" else MiloL10n.localize(summary)
        "mp_token" -> if (summary == "实时字符与成本估算") "Live character & cost estimator" else MiloL10n.localize(summary)
        "mp_translate" -> if (summary == "多语互译与语气改写") "Multilingual translation & tone polish" else MiloL10n.localize(summary)
        "mp_json" -> if (summary == "结构化预览与校验") "Structured preview & validation" else MiloL10n.localize(summary)
        "mp_regex" -> if (summary == "自然语言生成正则") "Test & build regex patterns" else MiloL10n.localize(summary)
        "mp_api" -> if (summary == "单次请求与响应预览") "Quick HTTP request & response" else MiloL10n.localize(summary)
        "mp_sketch" -> if (summary == "草图与速记卡片") "Quick sketch & visual notes" else MiloL10n.localize(summary)
        "mp_todo" -> if (summary == "生成可勾选的待办清单") "Interactive checklist card" else MiloL10n.localize(summary)
        else -> MiloL10n.localize(summary)
    }
}

/**
 * Full-screen right-to-left pushed Mini-Program page with back button & [ ··· | ⊙ ] capsule bar.
 */
class MiniProgramModalSheet(
    context: Context,
    private val onSendPromptToChat: (String) -> Unit,
    private val onSendPromptToBot: ((conversationId: String, prompt: String, miniProgramTag: String) -> Unit)? = null,
    private val onDismiss: () -> Unit,
) : FrameLayout(context) {

    private val slideSpring = ChoreographerSpringAnimator(
        stiffness = MiloMotion.SPRING_SHEET_STIFFNESS,
        dampingRatio = MiloMotion.SPRING_SHEET_DAMPING,
        onUpdate = { pos ->
            sheetCard.translationX = pos
            val maxShift = context.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
            scrim.alpha = (1f - (pos / maxShift)).coerceIn(0f, 1f)
        },
    )
    private var exitAnimator: ValueAnimator? = null
    private var isDismissing: Boolean = false
    private var lastShownId: String? = null
    private var lastShownThemeDark: Boolean? = null
    private var lastShownEnglish: Boolean? = null
    private var currentItem: MiniProgramItem? = null
    private var isSheetOpen: Boolean = false
    private var lastTopInsetPx: Int = 0
    private var lastBottomInsetPx: Int = 0

    private val scrim = View(context).apply {
        setBackgroundColor(0x66000000)
        setOnClickListener { onDismiss() }
    }

    private val sheetCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setOnClickListener { /* absorb clicks */ }
    }

    private val topBar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10f), dp(10f), dp(14f), dp(10f))
    }

    private val backBtn = FrameLayout(context).apply {
        contentDescription = L("返回", "Back")
    }
    private val backBtnCircle = FrameLayout(context)
    private val backBtnIcon = ImageView(context)
    private val badgeContainer = FrameLayout(context)
    private val badgeIcon = ImageView(context)
    private val titleView = TextView(context).apply {
        textSize = MiloTypography.TITLE
        typeface = fontSemibold
    }

    private val capsuleBar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2f), 0, dp(2f), 0)
    }
    private val moreDotsBtn = FrameLayout(context).apply {
        minimumWidth = dp(44f)
        minimumHeight = dp(44f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        contentDescription = L("更多选项", "More options")
    }
    private val moreDotsIcon = ImageView(context)
    private val capsuleSplit = View(context)
    private val closeCircleBtn = FrameLayout(context).apply {
        minimumWidth = dp(44f)
        minimumHeight = dp(44f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        contentDescription = L("关闭小程序", "Close mini app")
    }
    private val closeCircleIcon = ImageView(context)
    private val headerDivider = makeDivider(context, 0x12000000)

    private val bodyScroll = ScrollView(context)
    private val bodyCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18f), dp(14f), dp(18f), dp(22f))
    }

    init {
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        backBtnCircle.addView(backBtnIcon, LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
        backBtn.addView(backBtnCircle, LayoutParams(dp(40f), dp(40f), Gravity.CENTER))
        backBtn.setOnClickListener { onDismiss() }

        badgeContainer.addView(badgeIcon, LayoutParams(dp(17f), dp(17f), Gravity.CENTER))

        moreDotsBtn.addView(moreDotsIcon, LayoutParams(dp(17f), dp(17f), Gravity.CENTER))
        moreDotsBtn.setOnClickListener { anchor ->
            val item = currentItem ?: return@setOnClickListener
            showMoreMenuPopover(anchor, item)
        }

        closeCircleBtn.addView(closeCircleIcon, LayoutParams(dp(17f), dp(17f), Gravity.CENTER))
        closeCircleBtn.setOnClickListener { onDismiss() }

        capsuleBar.addView(moreDotsBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4f) })
        capsuleBar.addView(capsuleSplit, LinearLayout.LayoutParams(dp(0.75f).coerceAtLeast(1), dp(13f)).apply { marginEnd = dp(4f) })
        capsuleBar.addView(closeCircleBtn)

        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginEnd = dp(6f) })
        topBar.addView(badgeContainer, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { marginEnd = dp(9f) })
        topBar.addView(titleView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(capsuleBar)

        bodyScroll.addView(bodyCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        sheetCard.addView(topBar)
        sheetCard.addView(headerDivider)
        sheetCard.addView(bodyScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        applySoftShadow(sheetCard, 20f)

        addView(
            sheetCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
    }

    private fun showMoreMenuPopover(anchor: View, item: MiniProgramItem) {
        val p = AppStore.palette
        AnchoredPopover.show(context, anchor, preferredWidthDp = 180f) { dismiss ->
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
                fun addAction(label: String, isDanger: Boolean = false, onTap: () -> Unit) {
                    addView(
                        TextView(context).apply {
                            text = label
                            textSize = 13.5f
                            typeface = fontMedium
                            setTextColor(if (isDanger) p.danger else p.textPrimary)
                            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                            applyPressFeedback(p, cornerRadiusDp = 10f)
                            setOnClickListener {
                                dismiss()
                                onTap()
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                    )
                }
                addAction(L("重置 / 清空内容", "Reset / Clear")) {
                    rebuildBody(item)
                    val mpName = item.localizedName()
                    MiloToast.show(context, L("已清空「$mpName」当前输入", "Cleared \"$mpName\" input"))
                }
                addAction(L("查看功能说明", "About")) {
                    val mpName = item.localizedName()
                    val mpSummary = item.localizedSummary()
                    MiloToast.show(context, L("$mpName：$mpSummary", "$mpName: $mpSummary"))
                }
                addView(
                    makeDivider(context, p.border),
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)).apply {
                        topMargin = dp(2f)
                        bottomMargin = dp(2f)
                    },
                )
                addAction(L("关闭小程序", "Close Mini App"), isDanger = true) {
                    onDismiss()
                }
            }
        }
    }

    fun updateSystemInsets(topInsetPx: Int, bottomInsetPx: Int) {
        lastTopInsetPx = topInsetPx
        lastBottomInsetPx = bottomInsetPx
        sheetCard.setPadding(0, topInsetPx, 0, bottomInsetPx)
    }

    fun show(item: MiniProgramItem) {
        val p = AppStore.palette
        exitAnimator?.cancel()
        exitAnimator = null
        isDismissing = false
        isSheetOpen = true
        currentItem = item
        sheetCard.setBackgroundColor(p.bgChat)
        headerDivider.setBackgroundColor(p.border)
        backBtn.contentDescription = L("返回", "Back")
        backBtn.applyPressFeedback(p, isCircle = true)
        backBtnCircle.background = roundedBg(p.bgSurface, dpF(20f), dp(0.6f).coerceAtLeast(1), p.borderStrong)
        backBtnIcon.setImageDrawable(AppIconDrawable(AppIcon.ARROW_LEFT, p.textPrimary, dpF(1.9f)))

        val readableAccent = ensureReadableAccentArgb(item.accentColor, p.isDark)
        val softTint = (readableAccent and 0x00FFFFFF) or if (p.isDark) 0x26000000 else 0x16000000
        badgeContainer.background = roundedBg(softTint, dpF(11f))
        badgeIcon.setImageDrawable(AppIconDrawable(item.icon, readableAccent, dpF(1.85f)))
        titleView.text = item.localizedName()
        titleView.setTextColor(p.textPrimary)

        capsuleBar.background = roundedBg(p.bgElevated, dpF(16f))
        moreDotsBtn.contentDescription = L("更多选项", "More options")
        moreDotsBtn.applyPressFeedback(p, isCircle = true)
        moreDotsIcon.setImageDrawable(AppIconDrawable(AppIcon.MORE_DOTS, p.textPrimary, dpF(1.8f)))
        capsuleSplit.setBackgroundColor(p.borderStrong)
        closeCircleBtn.contentDescription = L("关闭小程序", "Close mini app")
        closeCircleBtn.applyPressFeedback(p, isCircle = true)
        closeCircleIcon.setImageDrawable(AppIconDrawable(AppIcon.CLOSE_CIRCLE, p.textPrimary, dpF(1.85f)))

        val curEnglish = MiloL10n.isEnglish
        val needsRebuild = lastShownId != item.id || lastShownThemeDark != p.isDark || lastShownEnglish != curEnglish
        val isNewModal = lastShownId != item.id
        if (needsRebuild) {
            lastShownId = item.id
            lastShownThemeDark = p.isDark
            lastShownEnglish = curEnglish
            rebuildBody(item)
        }
        if (isNewModal) {
            if (ValueAnimator.areAnimatorsEnabled()) {
                val startX = context.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(dpF(360f))
                sheetCard.translationY = 0f
                sheetCard.translationX = startX
                scrim.alpha = 0f
                slideSpring.animateTo(startX, 0f)
            } else {
                sheetCard.translationY = 0f
                sheetCard.translationX = 0f
                scrim.alpha = 1f
            }
        }
    }

    fun dismissAnimated(onHidden: (() -> Unit)? = null) {
        if (visibility != View.VISIBLE) {
            resetClosedState()
            onHidden?.invoke()
            return
        }
        if (isDismissing) return
        isDismissing = true
        slideSpring.stop()
        exitAnimator?.cancel()
        val maxShift = (sheetCard.width.takeIf { it > 0 }?.toFloat()
            ?: context.resources.displayMetrics.widthPixels.toFloat()).coerceAtLeast(dpF(320f))
        if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow) {
            resetClosedState()
            visibility = View.GONE
            onHidden?.invoke()
            return
        }
        val startX = sheetCard.translationX
        val startAlpha = scrim.alpha
        exitAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MiloMotion.SHEET_EXIT_MS
            interpolator = MiloMotion.EASE_OUT
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                sheetCard.translationX = startX + (maxShift - startX) * f
                scrim.alpha = startAlpha * (1f - f)
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    private var canceled = false
                    override fun onAnimationCancel(animation: Animator) {
                        canceled = true
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        exitAnimator = null
                        if (!canceled && isDismissing) {
                            resetClosedState()
                            visibility = View.GONE
                            onHidden?.invoke()
                        }
                    }
                },
            )
            start()
        }
    }

    fun resetClosedState() {
        exitAnimator?.cancel()
        exitAnimator = null
        isDismissing = false
        isSheetOpen = false
        currentItem = null
        lastShownId = null
        lastShownThemeDark = null
        lastShownEnglish = null
        slideSpring.stop()
    }

    private fun isBotContextActive(): Boolean =
        AppStore.isBotChatForeground && AppStore.activeBotConversationId != null

    private fun dispatchMiniProgramOutput(prompt: String, mpName: String) {
        val botConvId = AppStore.activeBotConversationId
        if (isBotContextActive() && botConvId != null && onSendPromptToBot != null) {
            onSendPromptToBot.invoke(botConvId, prompt, mpName)
        } else {
            onSendPromptToChat(prompt)
        }
    }

    private fun rebuildBody(item: MiniProgramItem) {
        val p = AppStore.palette
        bodyCol.removeAllViews()

        val isSpecialized = when (item.id) {
            "mp_token" -> { buildTokenCalculator(item); true }
            "mp_prompt" -> { buildPromptWorkshop(item); true }
            "mp_translate" -> { buildTranslateTool(item); true }
            "mp_json" -> { buildJsonFormatter(item); true }
            "mp_regex" -> { buildRegexHelper(item); true }
            "mp_api" -> { buildApiTester(item); true }
            "mp_sketch" -> { buildSketchBoard(item); true }
            "mp_todo" -> { buildTodoCard(item); true }
            else -> { buildGenericMiniApp(item); false }
        }

        if (!isSpecialized) {
            val fromBot = isBotContextActive()
            val footerBtn = TextView(context).apply {
                text = if (fromBot) L("将结果发回当前 Bot 对话", "Send Result to Current Bot") else L("将结果发送到主会话", "Send Result to Main Chat")
                textSize = 14f
                typeface = fontMedium
                setTextColor(p.bgSurface)
                gravity = Gravity.CENTER
                setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
                background = roundedBg(p.textPrimary, dpF(16f))
                setOnClickListener {
                    val mpName = item.localizedName()
                    val mpSummary = item.localizedSummary()
                    dispatchMiniProgramOutput(
                        L("我使用了「$mpName」($mpSummary)，请继续处理。", "I used \"$mpName\" ($mpSummary). Please continue."),
                        mpName,
                    )
                    onDismiss()
                }
            }
            bodyCol.addView(
                footerBtn,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18f) },
            )
        }
    }

    private fun buildTokenCalculator(item: MiniProgramItem) {
        val p = AppStore.palette
        val statsText = TextView(context).apply {
            text = L("字符 0  ·  Token 0  ·  约 \$0.0000", "0 chars  ·  0 tokens  ·  ~\$0.0000")
            textSize = 13f
            typeface = fontMedium
            fontFeatureSettings = "tnum"
            setTextColor(p.textPrimary)
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.bgElevated, dpF(14f))
        }
        val input = EditText(context).apply {
            hint = L("输入或粘贴文本以估算上下文消耗…", "Type or paste text to estimate context usage…")
            textSize = 14.5f
            typeface = fontRegular
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = roundedBg(p.bgElevated, dpF(14f))
        }
        input.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val str = s?.toString().orEmpty()
                    val estTokens = NativePhysicsEngine.estimateTokens(str)
                    val estCost = estTokens * 0.000003
                    val costFmt = String.format(Locale.ROOT, "%.4f", estCost)
                    statsText.text = L("字符 ${str.length}  ·  Token $estTokens  ·  约 \$$costFmt", "${str.length} chars  ·  $estTokens tokens  ·  ~\$$costFmt")
                }
            },
        )
        val sendStatsBtn = TextView(context).apply {
            text = L("将文本与估算发送至对话", "Send Text & Estimate to Chat")
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener {
                val txt = input.text?.toString()?.trim().orEmpty()
                if (txt.isEmpty()) {
                    MiloToast.show(context, L("请先输入文本", "Please enter some text first"))
                    return@setOnClickListener
                }
                dispatchMiniProgramOutput("${statsText.text}\n\n$txt", item.localizedName())
                onDismiss()
            }
        }
        bodyCol.addView(statsText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        bodyCol.addView(input, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12f) })
        bodyCol.addView(sendStatsBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildPromptWorkshop(item: MiniProgramItem) {
        val p = AppStore.palette
        val templates = listOf(
            L("代码架构梳理", "Architecture Audit") to L(
                "请从模块化、耦合度与可测试性三个维度给出当前工程改进清单。",
                "Review this project's modularity, coupling, and testability and provide a prioritized improvement checklist.",
            ),
            L("极简设计审查", "Minimalist UI Review") to L(
                "核对字号对比度、圆角层次与留白比例，剔除冗余线框。",
                "Audit typography contrast, corner-radius hierarchy, and whitespace balance, removing redundant borders.",
            ),
            L("快速周报整理", "Weekly Update Summary") to L(
                "将本周主要进展整理为「已完成 / 进行中 / 下周计划」三段摘要。",
                "Summarize this week's progress into three sections: Completed, In Progress, and Next Week.",
            ),
        )
        templates.forEach { (title, promptBody) ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                background = roundedBg(p.bgElevated, dpF(16f))
                setOnClickListener {
                    dispatchMiniProgramOutput(promptBody, item.localizedName())
                    onDismiss()
                }
            }
            card.addView(
                TextView(context).apply {
                    text = title
                    textSize = 14f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                },
            )
            card.addView(
                TextView(context).apply {
                    text = promptBody
                    textSize = 12.5f
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
            )
            bodyCol.addView(card, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        }

        val customInput = EditText(context).apply {
            hint = L("输入你想优化的原始提示词…", "Enter your draft prompt to refine…")
            textSize = 14f
            typeface = fontRegular
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(14f))
        }
        var isOptimizing = false
        val optimizeBtn = TextView(context).apply {
            text = L("AI 专业润色并回传", "Polish with AI & Send")
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener { btn ->
                if (isOptimizing) return@setOnClickListener
                val raw = customInput.text?.toString()?.trim().orEmpty()
                if (raw.isEmpty()) {
                    MiloToast.show(context, L("请先输入提示词草稿", "Please enter a draft prompt"))
                    return@setOnClickListener
                }
                isOptimizing = true
                btn.isEnabled = false
                (btn as TextView).text = L("润色中…", "Polishing…")
                AppStore.runQuickLLMAsync("prompt", raw) { (ok, out, _) ->
                    isOptimizing = false
                    btn.isEnabled = true
                    btn.text = L("AI 专业润色并回传", "Polish with AI & Send")
                    if (!isSheetOpen || lastShownId != item.id) return@runQuickLLMAsync
                    if (ok && out.isNotBlank()) {
                        customInput.setText(out)
                        dispatchMiniProgramOutput(out, item.localizedName())
                        onDismiss()
                    } else {
                        MiloToast.show(context, out)
                    }
                }
            }
        }
        bodyCol.addView(customInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f); bottomMargin = dp(8f) })
        bodyCol.addView(optimizeBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildTranslateTool(item: MiniProgramItem) {
        val p = AppStore.palette
        var targetLang = "English"
        val langRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val langPills = mutableListOf<Pair<String, TextView>>()
        fun refreshLangs() {
            langPills.forEach { (lang, view) ->
                val sel = lang == targetLang
                view.setTextColor(if (sel) p.bgSurface else p.textSecondary)
                view.background = roundedBg(if (sel) p.textPrimary else p.bgElevated, dpF(10f))
            }
        }
        val langOptions = listOf(
            "English" to "English",
            "简体中文" to "简体中文",
            "日本語" to "日本語",
            "技术文档风格" to L("技术文档风格", "Tech Docs Style"),
        )
        langOptions.forEachIndexed { idx, (langKey, langLabel) ->
            val tv = TextView(context).apply {
                text = langLabel
                textSize = 12f
                typeface = fontMedium
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                setOnClickListener {
                    targetLang = langKey
                    refreshLangs()
                }
            }
            langPills.add(langKey to tv)
            langRow.addView(tv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { if (idx > 0) marginStart = dp(6f) })
        }
        refreshLangs()

        val srcInput = EditText(context).apply {
            hint = L("粘贴要翻译或润色的文本…", "Paste text to translate or polish…")
            textSize = 14f
            typeface = fontRegular
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(14f))
        }
        val placeholderResult = L("翻译结果将显示在此处", "Translation will appear here")
        val resultText = TextView(context).apply {
            text = placeholderResult
            textSize = 13.5f
            typeface = fontRegular
            setTextColor(p.textSecondary)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(14f))
            setTextIsSelectable(true)
        }
        var isTranslating = false
        val runBtn = TextView(context).apply {
            text = L("翻译并润色", "Translate & Polish")
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener { btn ->
                if (isTranslating) return@setOnClickListener
                val raw = srcInput.text?.toString()?.trim().orEmpty()
                if (raw.isEmpty()) {
                    MiloToast.show(context, L("请输入要翻译的内容", "Please enter text to translate"))
                    return@setOnClickListener
                }
                isTranslating = true
                btn.isEnabled = false
                (btn as TextView).text = L("翻译中…", "Translating…")
                AppStore.runQuickLLMAsync("translate", raw, targetLang) { (ok, out, _) ->
                    isTranslating = false
                    btn.isEnabled = true
                    btn.text = L("翻译并润色", "Translate & Polish")
                    if (!isSheetOpen || lastShownId != item.id) return@runQuickLLMAsync
                    resultText.text = out
                    resultText.setTextColor(if (ok) p.textPrimary else p.danger)
                }
            }
        }
        val sendBtn = TextView(context).apply {
            text = L("回传结果到对话", "Send Translation to Chat")
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.bgElevated, dpF(14f))
            setOnClickListener {
                val res = resultText.text?.toString().orEmpty()
                if (res.isBlank() || res == placeholderResult) {
                    MiloToast.show(context, L("暂无可回传的结果", "No result to send yet"))
                    return@setOnClickListener
                }
                dispatchMiniProgramOutput(res, item.localizedName())
                onDismiss()
            }
        }
        bodyCol.addView(langRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        bodyCol.addView(srcInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        bodyCol.addView(runBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        bodyCol.addView(resultText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        bodyCol.addView(sendBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildJsonFormatter(item: MiniProgramItem) {
        val p = AppStore.palette
        val statusText = TextView(context).apply {
            text = L("粘贴 JSON 自动校验与格式化", "Paste JSON to validate and format")
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(p.textSecondary)
        }
        val input = EditText(context).apply {
            hint = "{\"key\":\"value\"}"
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(14f))
        }
        fun transform(pretty: Boolean) {
            val raw = input.text?.toString()?.trim().orEmpty()
            if (raw.isEmpty()) return
            try {
                val formatted = if (raw.startsWith("[")) {
                    val arr = JSONArray(raw)
                    if (pretty) arr.toString(2) else arr.toString()
                } else {
                    val obj = JSONObject(raw)
                    if (pretty) obj.toString(2) else obj.toString()
                }
                input.setText(formatted)
                statusText.text = if (pretty) L("JSON 校验通过（已美化）", "Valid JSON (formatted)") else L("JSON 校验通过（已压缩）", "Valid JSON (minified)")
                statusText.setTextColor(p.accent)
            } catch (e: Throwable) {
                val errDetail = e.message ?: L("无效 JSON", "Invalid JSON")
                statusText.text = L("语法错误：$errDetail", "Syntax error: $errDetail")
                statusText.setTextColor(p.danger)
            }
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(
            TextView(context).apply {
                text = L("美化缩进", "Pretty Print")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.bgSurface)
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.textPrimary, dpF(12f))
                setOnClickListener { transform(true) }
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
        )
        row.addView(
            TextView(context).apply {
                text = L("单行压缩", "Minify")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.bgElevated, dpF(12f))
                setOnClickListener { transform(false) }
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
        )
        row.addView(
            TextView(context).apply {
                text = L("发到对话", "Send to Chat")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.bgElevated, dpF(12f))
                setOnClickListener {
                    val txt = input.text?.toString()?.trim().orEmpty()
                    if (txt.isNotEmpty()) {
                        dispatchMiniProgramOutput("```json\n$txt\n```", item.localizedName())
                        onDismiss()
                    }
                }
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        bodyCol.addView(statusText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        bodyCol.addView(input, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        bodyCol.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildRegexHelper(item: MiniProgramItem) {
        val p = AppStore.palette
        val patternInput = EditText(context).apply {
            hint = L("正则表达式（例如：\\b\\d{4}-\\d{2}-\\d{2}\\b）", "Regex pattern (e.g. \\b\\d{4}-\\d{2}-\\d{2}\\b)")
            textSize = 13.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
        }
        val sampleInput = EditText(context).apply {
            hint = L("待匹配测试文本…", "Sample text to match…")
            textSize = 13.5f
            typeface = fontRegular
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
        }
        val resultView = TextView(context).apply {
            text = L("实时匹配结果", "Live match results")
            textSize = 12.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textSecondary)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
        }
        fun evalRegex() {
            val pat = patternInput.text?.toString().orEmpty()
            val sample = sampleInput.text?.toString().orEmpty()
            if (pat.isEmpty()) {
                resultView.text = L("请输入正则表达式", "Enter a regex pattern")
                return
            }
            if (pat.length > 512 || sample.length > 16_384) {
                resultView.text = L("表达式或测试文本过长（上限 512 / 16384 字符）", "Pattern or sample text too long (max 512 / 16384 chars)")
                resultView.setTextColor(p.warning)
                return
            }
            try {
                val deadlineNs = System.nanoTime() + 180_000_000L
                val stepCounter = intArrayOf(0)
                fun wrapGuarded(seq: CharSequence): CharSequence = object : CharSequence {
                    override val length: Int get() = seq.length
                    override fun get(index: Int): Char {
                        val step = ++stepCounter[0]
                        if ((step and 255) == 0 && System.nanoTime() > deadlineNs) {
                            throw java.util.concurrent.TimeoutException(L("正则匹配超时（可能存在灾难性回溯）", "Regex match timed out (possible catastrophic backtracking)"))
                        }
                        return seq[index]
                    }
                    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
                        wrapGuarded(seq.subSequence(startIndex, endIndex))
                    override fun toString(): String = seq.toString()
                }
                val guardedSample = wrapGuarded(sample)
                val matches = Regex(pat).findAll(guardedSample).take(32).toList()
                if (matches.isEmpty()) {
                    resultView.text = L("0 处匹配", "0 matches")
                } else {
                    resultView.text = buildString {
                        appendLine(L("命中 ${matches.size} 处：", "${matches.size} match(es):"))
                        matches.take(8).forEachIndexed { i, m ->
                            appendLine("[${i + 1}] \"${m.value}\" (${m.range.first}..${m.range.last})")
                        }
                    }.trim()
                }
                resultView.setTextColor(p.textPrimary)
            } catch (e: java.util.concurrent.TimeoutException) {
                resultView.text = e.message ?: L("正则匹配超时", "Regex match timed out")
                resultView.setTextColor(p.warning)
            } catch (e: Throwable) {
                resultView.text = L("正则语法错误：${e.message}", "Regex syntax error: ${e.message}")
                resultView.setTextColor(p.danger)
            }
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = evalRegex()
        }
        patternInput.addTextChangedListener(watcher)
        sampleInput.addTextChangedListener(watcher)
        val genBtn = TextView(context).apply {
            text = L("将正则发送至对话", "Send Regex to Chat")
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener {
                val pat = patternInput.text?.toString()?.trim().orEmpty()
                if (pat.isNotEmpty()) {
                    dispatchMiniProgramOutput(
                        L("正则：`$pat`\n结果：\n${resultView.text}", "Regex: `$pat`\nResult:\n${resultView.text}"),
                        item.localizedName(),
                    )
                    onDismiss()
                }
            }
        }
        bodyCol.addView(patternInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        bodyCol.addView(sampleInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        bodyCol.addView(resultView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        bodyCol.addView(genBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildApiTester(item: MiniProgramItem) {
        val p = AppStore.palette
        var method = "GET"
        val methodRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val methodPills = mutableListOf<Pair<String, TextView>>()
        fun refreshMethods() {
            methodPills.forEach { (m, tv) ->
                val sel = m == method
                tv.setTextColor(if (sel) p.bgSurface else p.textSecondary)
                tv.background = roundedBg(if (sel) p.textPrimary else p.bgElevated, dpF(9f))
            }
        }
        listOf("GET", "POST", "PUT", "DELETE").forEachIndexed { idx, m ->
            val tv = TextView(context).apply {
                text = m
                textSize = 12f
                typeface = fontSemibold
                setPadding(dp(11f), dp(6f), dp(11f), dp(6f))
                setOnClickListener {
                    method = m
                    refreshMethods()
                }
            }
            methodPills.add(m to tv)
            methodRow.addView(tv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { if (idx > 0) marginStart = dp(6f) })
        }
        refreshMethods()

        val urlInput = EditText(context).apply {
            hint = L("https://httpbin.org/get 或宿主机 http://127.0.0.1:8787/v1/health", "https://httpbin.org/get or host http://127.0.0.1:8787/v1/health")
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
        }
        val bodyInput = EditText(context).apply {
            hint = L("请求 JSON Body（POST/PUT 可选）", "Request JSON body (optional for POST/PUT)")
            textSize = 12.5f
            typeface = android.graphics.Typeface.MONOSPACE
            minLines = 2
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
        }
        val respView = TextView(context).apply {
            text = L("响应状态码与返回体将在此显示", "Status code and response body will appear here")
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textSecondary)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
            setTextIsSelectable(true)
        }
        var isApiInFlight = false
        val sendBtn = TextView(context).apply {
            text = L("发送 HTTP 请求", "Send HTTP Request")
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener { btn ->
                if (isApiInFlight) return@setOnClickListener
                val url = urlInput.text?.toString()?.trim().orEmpty()
                if (url.isBlank()) {
                    MiloToast.show(context, L("请输入 URL", "Please enter a URL"))
                    return@setOnClickListener
                }
                isApiInFlight = true
                btn.isEnabled = false
                (btn as TextView).text = L("请求中…", "Sending…")
                AppStore.executeHTTPProxyAsync(method, url, bodyInput.text?.toString().orEmpty()) { (code, body, ms) ->
                    isApiInFlight = false
                    btn.isEnabled = true
                    btn.text = L("发送 HTTP 请求", "Send HTTP Request")
                    if (!isSheetOpen || lastShownId != item.id) return@executeHTTPProxyAsync
                    respView.text = "HTTP $code · ${ms}ms\n\n$body"
                    respView.setTextColor(if (code in 200..299) p.textPrimary else p.danger)
                }
            }
        }
        val shareBtn = TextView(context).apply {
            text = L("将响应发送至对话", "Send Response to Chat")
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.bgElevated, dpF(14f))
            setOnClickListener {
                dispatchMiniProgramOutput(
                    L("接口速测 $method ${urlInput.text}\n\n${respView.text}", "API Test $method ${urlInput.text}\n\n${respView.text}"),
                    item.localizedName(),
                )
                onDismiss()
            }
        }
        bodyCol.addView(methodRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        bodyCol.addView(urlInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        bodyCol.addView(bodyInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        bodyCol.addView(sendBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        bodyCol.addView(respView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        bodyCol.addView(shareBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildSketchBoard(item: MiniProgramItem) {
        val p = AppStore.palette
        val strokes = mutableListOf<Path>()
        var activePath: Path? = null
        val boardView = object : View(context) {
            private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = dpF(3.2f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = p.textPrimary
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                parent?.requestDisallowInterceptTouchEvent(true)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        activePath = Path().apply { moveTo(event.x, event.y) }.also { strokes.add(it) }
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        activePath?.lineTo(event.x, event.y)
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        activePath = null
                        return true
                    }
                }
                return super.onTouchEvent(event)
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                strokes.forEach { canvas.drawPath(it, strokePaint) }
            }
        }.apply {
            background = roundedBg(p.bgElevated, dpF(16f), dp(1f), p.border)
        }

        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(
            TextView(context).apply {
                text = L("撤销", "Undo")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.bgElevated, dpF(12f))
                setOnClickListener {
                    if (strokes.isNotEmpty()) {
                        strokes.removeAt(strokes.lastIndex)
                        boardView.invalidate()
                    }
                }
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
        )
        btnRow.addView(
            TextView(context).apply {
                text = L("清空", "Clear")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.bgElevated, dpF(12f))
                setOnClickListener {
                    strokes.clear()
                    boardView.invalidate()
                }
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
        )
        btnRow.addView(
            TextView(context).apply {
                text = L("生成图片发送", "Export & Send")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.bgSurface)
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.textPrimary, dpF(12f))
                setOnClickListener {
                    if (boardView.width <= 0 || boardView.height <= 0) return@setOnClickListener
                    val bmp = Bitmap.createBitmap(boardView.width, boardView.height, Bitmap.Config.ARGB_8888)
                    val c = Canvas(bmp)
                    c.drawColor(if (p.isDark) Color.parseColor("#181818") else Color.WHITE)
                    boardView.draw(c)
                    val dir = File(context.filesDir, "attachments").apply { mkdirs() }
                    val file = File(dir, "sketch_${System.currentTimeMillis()}.png")
                    FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                    val att = ComposerAttachment(
                        id = "sketch_${System.currentTimeMillis()}",
                        kind = AttachmentKind.IMAGE,
                        name = file.name,
                        uriString = android.net.Uri.fromFile(file).toString(),
                    )
                    val sketchPrompt = L("请帮我分析这张灵感白板草图：", "Please analyze this whiteboard sketch:")
                    if (!isBotContextActive()) {
                        AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
                        AppStore.sendChatMessage(sketchPrompt, listOf(att))
                    } else {
                        val botId = AppStore.activeBotConversationId!!
                        AppStore.sendBotConversationMessage(
                            conversationId = botId,
                            text = sketchPrompt,
                            miniProgramTag = item.localizedName(),
                            attachments = listOf(att),
                        )
                    }
                    MiloToast.show(context, L("白板草图已作为图片附件发送", "Sketch sent as image attachment"))
                    onDismiss()
                }
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.3f),
        )
        bodyCol.addView(boardView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(220f)).apply { bottomMargin = dp(10f) })
        bodyCol.addView(btnRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildTodoCard(item: MiniProgramItem) {
        val p = AppStore.palette
        val prefs = context.getSharedPreferences("milo_mp_todo", Context.MODE_PRIVATE)
        val raw = prefs.getString("items", "[]") ?: "[]"
        val list = mutableListOf<Pair<String, Boolean>>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(obj.optString("title") to obj.optBoolean("done"))
            }
        }
        fun saveTodos() {
            val arr = JSONArray()
            list.forEach { (t, d) ->
                arr.put(JSONObject().apply { put("title", t); put("done", d) })
            }
            prefs.edit().putString("items", arr.toString()).apply()
        }
        val itemsCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun rebuildRows() {
            itemsCol.removeAllViews()
            list.forEachIndexed { idx, (title, done) ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                    background = roundedBg(p.bgElevated, dpF(12f))
                    setOnClickListener {
                        list[idx] = title to !done
                        saveTodos()
                        rebuildRows()
                    }
                }
                row.addView(
                    TextView(context).apply {
                        text = if (done) "☑ $title" else "☐ $title"
                        textSize = 13.5f
                        typeface = if (done) fontRegular else fontMedium
                        setTextColor(if (done) p.textMuted else p.textPrimary)
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                row.addView(
                    TextView(context).apply {
                        text = L("删除", "Delete")
                        textSize = 11.5f
                        typeface = fontRegular
                        setTextColor(p.danger)
                        setOnClickListener {
                            list.removeAt(idx)
                            saveTodos()
                            rebuildRows()
                        }
                    },
                )
                itemsCol.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6f) })
            }
        }
        rebuildRows()

        val addRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val newInput = EditText(context).apply {
            hint = L("新增待办事项…", "Add a to-do item…")
            textSize = 14f
            typeface = fontRegular
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
        }
        addRow.addView(newInput, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
        addRow.addView(
            TextView(context).apply {
                text = L("添加", "Add")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.bgSurface)
                setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
                background = roundedBg(p.textPrimary, dpF(12f))
                setOnClickListener {
                    val t = newInput.text?.toString()?.trim().orEmpty()
                    if (t.isNotEmpty()) {
                        list.add(t to false)
                        saveTodos()
                        newInput.setText("")
                        rebuildRows()
                    }
                }
            },
        )
        val sendTodoBtn = TextView(context).apply {
            text = L("将待办清单回传至对话", "Send Checklist to Chat")
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener {
                if (list.isEmpty()) {
                    MiloToast.show(context, L("暂无待办条目", "No to-do items yet"))
                    return@setOnClickListener
                }
                val md = list.joinToString("\n") { (t, d) -> "- [${if (d) "x" else " "}] $t" }
                dispatchMiniProgramOutput(L("待办清单：\n$md", "To-Do List:\n$md"), item.localizedName())
                onDismiss()
            }
        }
        bodyCol.addView(addRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        bodyCol.addView(itemsCol, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bodyCol.addView(sendTodoBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
    }

    private fun buildGenericMiniApp(item: MiniProgramItem) {
        val p = AppStore.palette
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
            background = roundedBg(p.bgElevated, dpF(16f))
        }
        val mpName = item.localizedName()
        val mpSummary = item.localizedSummary()
        card.addView(
            TextView(context).apply {
                text = L("${mpName}已就绪", "$mpName Ready")
                textSize = 15f
                typeface = fontMedium
                setTextColor(p.textPrimary)
            },
        )
        card.addView(
            TextView(context).apply {
                text = mpSummary
                textSize = 13f
                typeface = fontRegular
                setTextColor(p.textSecondary)
                setLineSpacing(dpF(3f), 1f)
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
        )
        card.addView(
            TextView(context).apply {
                text = L("刷新状态", "Refresh Status")
                textSize = 12f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                background = roundedBg(p.bgSurface, dpF(10f))
                setOnClickListener {
                    MiloToast.show(context, L("已同步", "Synced"))
                }
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        bodyCol.addView(card)
    }

    override fun onDetachedFromWindow() {
        slideSpring.stop()
        exitAnimator?.cancel()
        exitAnimator = null
        super.onDetachedFromWindow()
    }
}
