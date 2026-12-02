package com.nexusai.app.ui.miniprogram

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
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.core.topRoundedBg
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

/**
 * WeChat Mini-Program modal sheet with clean [ ··· | ⊙ ] capsule bar.
 */
class MiniProgramModalSheet(
    context: Context,
    private val onSendPromptToChat: (String) -> Unit,
    private val onSendPromptToBot: ((conversationId: String, prompt: String, miniProgramTag: String) -> Unit)? = null,
    private val onDismiss: () -> Unit,
) : FrameLayout(context) {

    private val slideSpring = ChoreographerSpringAnimator(
        stiffness = 460f,
        dampingRatio = 0.94f,
        onUpdate = { pos ->
            sheetCard.translationY = pos
            val maxShift = (context.resources.displayMetrics.heightPixels * 0.76f).coerceAtLeast(1f)
            scrim.alpha = (1f - (pos / maxShift)).coerceIn(0f, 1f)
        },
    )
    private var lastShownId: String? = null
    private var lastShownThemeDark: Boolean? = null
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
        setPadding(dp(18f), dp(14f), dp(14f), dp(12f))
    }

    private val badgeContainer = FrameLayout(context)
    private val badgeIcon = ImageView(context)
    private val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val titleView = TextView(context).apply {
        textSize = 16.5f
        typeface = fontSemibold
    }
    private val subtitleView = TextView(context).apply {
        textSize = 11.5f
        typeface = fontRegular
    }

    private val capsuleBar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
    }
    private val moreDotsBtn = FrameLayout(context).apply {
        setPadding(dp(5f), dp(3f), dp(5f), dp(3f))
        contentDescription = "更多选项"
    }
    private val moreDotsIcon = ImageView(context)
    private val capsuleSplit = View(context)
    private val closeCircleBtn = FrameLayout(context).apply {
        setPadding(dp(5f), dp(3f), dp(4f), dp(3f))
        contentDescription = "关闭小程序"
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

        badgeContainer.addView(badgeIcon, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))

        moreDotsBtn.addView(moreDotsIcon, LayoutParams(dp(17f), dp(17f), Gravity.CENTER))
        moreDotsBtn.setOnClickListener { anchor ->
            val item = currentItem ?: return@setOnClickListener
            HapticsEngine.selectionTick(anchor)
            showMoreMenuPopover(anchor, item)
        }

        closeCircleBtn.addView(closeCircleIcon, LayoutParams(dp(17f), dp(17f), Gravity.CENTER))
        closeCircleBtn.setOnClickListener { onDismiss() }

        capsuleBar.addView(moreDotsBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4f) })
        capsuleBar.addView(capsuleSplit, LinearLayout.LayoutParams(dp(0.75f).coerceAtLeast(1), dp(13f)).apply { marginEnd = dp(4f) })
        capsuleBar.addView(closeCircleBtn)

        titleCol.addView(titleView)
        titleCol.addView(subtitleView)

        topBar.addView(badgeContainer, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginEnd = dp(10f) })
        topBar.addView(titleCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(capsuleBar)

        bodyScroll.addView(bodyCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        sheetCard.addView(topBar)
        sheetCard.addView(headerDivider)
        sheetCard.addView(bodyScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        applySoftShadow(sheetCard, 20f)

        val maxHeight = (context.resources.displayMetrics.heightPixels * 0.76f).toInt()
        addView(
            sheetCard,
            LayoutParams(LayoutParams.MATCH_PARENT, maxHeight, Gravity.BOTTOM),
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
                            setOnClickListener {
                                HapticsEngine.selectionTick(it)
                                dismiss()
                                onTap()
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                    )
                }
                addAction("重置 / 清空内容") {
                    rebuildBody(item)
                    MiloToast.show(context, "已清空「${item.name}」当前输入")
                }
                addAction("查看功能说明") {
                    MiloToast.show(context, "${item.name}：${item.summary}")
                }
                addView(
                    makeDivider(context, p.border),
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)).apply {
                        topMargin = dp(2f)
                        bottomMargin = dp(2f)
                    },
                )
                addAction("关闭小程序", isDanger = true) {
                    onDismiss()
                }
            }
        }
    }

    fun updateSystemInsets(topInsetPx: Int, bottomInsetPx: Int) {
        lastTopInsetPx = topInsetPx
        lastBottomInsetPx = bottomInsetPx
        val lp = sheetCard.layoutParams as LayoutParams
        val screenH = context.resources.displayMetrics.heightPixels
        val safeTop = topInsetPx + dp(20f)
        val imeLikelyOpen = bottomInsetPx > dp(110f)
        val availableH = (screenH - safeTop - bottomInsetPx).coerceAtLeast(dp(220f))
        val desiredH = if (imeLikelyOpen) {
            availableH
        } else {
            (screenH * 0.76f).toInt().coerceAtMost(availableH)
        }
        var changed = false
        if (lp.height != desiredH) {
            lp.height = desiredH
            changed = true
        }
        if (lp.topMargin != safeTop) {
            lp.topMargin = safeTop
            changed = true
        }
        if (lp.bottomMargin != bottomInsetPx) {
            lp.bottomMargin = bottomInsetPx
            changed = true
        }
        if (changed) {
            sheetCard.layoutParams = lp
        }
        sheetCard.setPadding(0, 0, 0, 0)
    }

    fun show(item: MiniProgramItem) {
        val p = AppStore.palette
        isSheetOpen = true
        currentItem = item
        sheetCard.background = topRoundedBg(p.bgSurface, dpF(26f))
        headerDivider.setBackgroundColor(p.border)

        val readableAccent = ensureReadableAccentArgb(item.accentColor, p.isDark)
        val softTint = (readableAccent and 0x00FFFFFF) or if (p.isDark) 0x26000000 else 0x16000000
        badgeContainer.background = roundedBg(softTint, dpF(12f))
        badgeIcon.setImageDrawable(AppIconDrawable(item.icon, readableAccent, dpF(1.85f)))
        titleView.text = item.name
        titleView.setTextColor(p.textPrimary)
        subtitleView.text = "${item.category} · ${item.summary}"
        subtitleView.setTextColor(p.textMuted)

        capsuleBar.background = roundedBg(p.bgElevated, dpF(16f))
        moreDotsIcon.setImageDrawable(AppIconDrawable(AppIcon.MORE_DOTS, p.textPrimary, dpF(1.8f)))
        capsuleSplit.setBackgroundColor(p.borderStrong)
        closeCircleIcon.setImageDrawable(AppIconDrawable(AppIcon.CLOSE_CIRCLE, p.textPrimary, dpF(1.85f)))

        val needsRebuild = lastShownId != item.id || lastShownThemeDark != p.isDark
        val isNewModal = lastShownId != item.id
        if (needsRebuild) {
            lastShownId = item.id
            lastShownThemeDark = p.isDark
            rebuildBody(item)
        }
        if (isNewModal) {
            val startY = context.resources.displayMetrics.heightPixels * 0.48f
            sheetCard.translationY = startY
            slideSpring.animateTo(startY, 0f)
        }
    }

    fun resetClosedState() {
        isSheetOpen = false
        currentItem = null
        lastShownId = null
        lastShownThemeDark = null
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

        when (item.id) {
            "mp_token" -> buildTokenCalculator(item)
            "mp_prompt" -> buildPromptWorkshop(item)
            "mp_translate" -> buildTranslateTool(item)
            "mp_json" -> buildJsonFormatter(item)
            "mp_regex" -> buildRegexHelper(item)
            "mp_api" -> buildApiTester(item)
            "mp_sketch" -> buildSketchBoard(item)
            "mp_todo" -> buildTodoCard(item)
            else -> buildGenericMiniApp(item)
        }

        val fromBot = isBotContextActive()
        val footerBtn = TextView(context).apply {
            text = if (fromBot) "将结果发回当前 Bot 对话" else "将结果发送到主会话"
            textSize = 14f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
            background = roundedBg(p.textPrimary, dpF(16f))
            setOnClickListener {
                HapticsEngine.confirmAction(it)
                dispatchMiniProgramOutput("我使用了「${item.name}」(${item.summary})，请继续处理。", item.name)
                onDismiss()
            }
        }
        bodyCol.addView(
            footerBtn,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18f) },
        )
    }

    private fun buildTokenCalculator(item: MiniProgramItem) {
        val p = AppStore.palette
        val statsText = TextView(context).apply {
            text = "字符 0  ·  Token 0  ·  约 \$0.0000"
            textSize = 13f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.bgElevated, dpF(14f))
        }
        val input = EditText(context).apply {
            hint = "输入或粘贴文本以估算上下文消耗…"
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
                    statsText.text = "字符 ${str.length}  ·  Token $estTokens  ·  约 \$${String.format(Locale.ROOT, "%.4f", estCost)}"
                }
            },
        )
        val sendStatsBtn = TextView(context).apply {
            text = "将文本与估算发送至对话"
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener {
                val txt = input.text?.toString()?.trim().orEmpty()
                if (txt.isEmpty()) {
                    MiloToast.show(context, "请先输入文本")
                    return@setOnClickListener
                }
                HapticsEngine.confirmAction(it)
                dispatchMiniProgramOutput("${statsText.text}\n\n$txt", item.name)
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
            "代码架构梳理" to "请从模块化、耦合度与可测试性三个维度给出当前工程改进清单。",
            "极简设计审查" to "核对字号对比度、圆角层次与留白比例，剔除冗余线框。",
            "快速周报整理" to "将本周主要进展整理为「已完成 / 进行中 / 下周计划」三段摘要。",
        )
        templates.forEach { (title, promptBody) ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                background = roundedBg(p.bgElevated, dpF(16f))
                setOnClickListener {
                    HapticsEngine.confirmAction(it)
                    dispatchMiniProgramOutput(promptBody, item.name)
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
            hint = "输入你想优化的原始提示词…"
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
            text = "AI 专业润色并回传"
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
                    MiloToast.show(context, "请先输入提示词草稿")
                    return@setOnClickListener
                }
                isOptimizing = true
                btn.isEnabled = false
                HapticsEngine.confirmAction(btn)
                (btn as TextView).text = "润色中…"
                AppStore.runQuickLLMAsync("prompt", raw) { (ok, out, _) ->
                    isOptimizing = false
                    btn.isEnabled = true
                    btn.text = "AI 专业润色并回传"
                    if (!isSheetOpen || lastShownId != item.id) return@runQuickLLMAsync
                    if (ok && out.isNotBlank()) {
                        customInput.setText(out)
                        dispatchMiniProgramOutput(out, item.name)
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
        listOf("English", "简体中文", "日本語", "技术文档风格").forEachIndexed { idx, lang ->
            val tv = TextView(context).apply {
                text = lang
                textSize = 12f
                typeface = fontMedium
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    targetLang = lang
                    refreshLangs()
                }
            }
            langPills.add(lang to tv)
            langRow.addView(tv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { if (idx > 0) marginStart = dp(6f) })
        }
        refreshLangs()

        val srcInput = EditText(context).apply {
            hint = "粘贴要翻译或润色的文本…"
            textSize = 14f
            typeface = fontRegular
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(14f))
        }
        val resultText = TextView(context).apply {
            text = "翻译结果将显示在此处"
            textSize = 13.5f
            typeface = fontRegular
            setTextColor(p.textSecondary)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(14f))
            setTextIsSelectable(true)
        }
        var isTranslating = false
        val runBtn = TextView(context).apply {
            text = "翻译并润色"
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
                    MiloToast.show(context, "请输入要翻译的内容")
                    return@setOnClickListener
                }
                isTranslating = true
                btn.isEnabled = false
                HapticsEngine.confirmAction(btn)
                (btn as TextView).text = "翻译中…"
                AppStore.runQuickLLMAsync("translate", raw, targetLang) { (ok, out, _) ->
                    isTranslating = false
                    btn.isEnabled = true
                    btn.text = "翻译并润色"
                    if (!isSheetOpen || lastShownId != item.id) return@runQuickLLMAsync
                    resultText.text = out
                    resultText.setTextColor(if (ok) p.textPrimary else p.danger)
                }
            }
        }
        val sendBtn = TextView(context).apply {
            text = "回传结果到对话"
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.bgElevated, dpF(14f))
            setOnClickListener {
                val res = resultText.text?.toString().orEmpty()
                if (res.isBlank() || res == "翻译结果将显示在此处") {
                    MiloToast.show(context, "暂无可回传的结果")
                    return@setOnClickListener
                }
                dispatchMiniProgramOutput(res, item.name)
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
            text = "粘贴 JSON 自动校验与格式化"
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
                statusText.text = if (pretty) "JSON 校验通过（已美化）" else "JSON 校验通过（已压缩）"
                statusText.setTextColor(p.accent)
            } catch (e: Throwable) {
                statusText.text = "语法错误：${e.message ?: "无效 JSON"}"
                statusText.setTextColor(p.danger)
            }
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(
            TextView(context).apply {
                text = "美化缩进"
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
                text = "单行压缩"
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
                text = "发到对话"
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.bgElevated, dpF(12f))
                setOnClickListener {
                    val txt = input.text?.toString()?.trim().orEmpty()
                    if (txt.isNotEmpty()) {
                        dispatchMiniProgramOutput("```json\n$txt\n```", item.name)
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
            hint = "正则表达式（例如：\\b\\d{4}-\\d{2}-\\d{2}\\b）"
            textSize = 13.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
        }
        val sampleInput = EditText(context).apply {
            hint = "待匹配测试文本…"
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
            text = "实时匹配结果"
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
                resultView.text = "请输入正则表达式"
                return
            }
            if (pat.length > 512 || sample.length > 16_384) {
                resultView.text = "表达式或测试文本过长（上限 512 / 16384 字符）"
                resultView.setTextColor(p.warning)
                return
            }
            try {
                val deadlineNs = System.nanoTime() + 180_000_000L
                val guardedSample = object : CharSequence {
                    override val length: Int get() = sample.length
                    override fun get(index: Int): Char {
                        if ((index and 63) == 0 && System.nanoTime() > deadlineNs) {
                            throw java.util.concurrent.TimeoutException("正则匹配超时（可能存在灾难性回溯）")
                        }
                        return sample[index]
                    }
                    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
                        sample.subSequence(startIndex, endIndex)
                    override fun toString(): String = sample
                }
                val matches = Regex(pat).findAll(guardedSample).take(32).toList()
                if (matches.isEmpty()) {
                    resultView.text = "0 处匹配"
                } else {
                    resultView.text = buildString {
                        appendLine("命中 ${matches.size} 处：")
                        matches.take(8).forEachIndexed { i, m ->
                            appendLine("[${i + 1}] \"${m.value}\" (${m.range.first}..${m.range.last})")
                        }
                    }.trim()
                }
                resultView.setTextColor(p.textPrimary)
            } catch (e: java.util.concurrent.TimeoutException) {
                resultView.text = e.message ?: "正则匹配超时"
                resultView.setTextColor(p.warning)
            } catch (e: Throwable) {
                resultView.text = "正则语法错误：${e.message}"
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
            text = "将正则发送至对话"
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener {
                val pat = patternInput.text?.toString()?.trim().orEmpty()
                if (pat.isNotEmpty()) {
                    dispatchMiniProgramOutput("正则：`$pat`\n结果：\n${resultView.text}", item.name)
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
                    HapticsEngine.selectionTick(it)
                    method = m
                    refreshMethods()
                }
            }
            methodPills.add(m to tv)
            methodRow.addView(tv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { if (idx > 0) marginStart = dp(6f) })
        }
        refreshMethods()

        val urlInput = EditText(context).apply {
            hint = "https://httpbin.org/get 或宿主机 http://127.0.0.1:8787/v1/health"
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
        }
        val bodyInput = EditText(context).apply {
            hint = "请求 JSON Body（POST/PUT 可选）"
            textSize = 12.5f
            typeface = android.graphics.Typeface.MONOSPACE
            minLines = 2
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
        }
        val respView = TextView(context).apply {
            text = "响应状态码与返回体将在此显示"
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textSecondary)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(12f))
            setTextIsSelectable(true)
        }
        var isApiInFlight = false
        val sendBtn = TextView(context).apply {
            text = "发送 HTTP 请求"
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
                    MiloToast.show(context, "请输入 URL")
                    return@setOnClickListener
                }
                isApiInFlight = true
                btn.isEnabled = false
                HapticsEngine.confirmAction(btn)
                (btn as TextView).text = "请求中…"
                AppStore.executeHTTPProxyAsync(method, url, bodyInput.text?.toString().orEmpty()) { (code, body, ms) ->
                    isApiInFlight = false
                    btn.isEnabled = true
                    btn.text = "发送 HTTP 请求"
                    if (!isSheetOpen || lastShownId != item.id) return@executeHTTPProxyAsync
                    respView.text = "HTTP $code · ${ms}ms\n\n$body"
                    respView.setTextColor(if (code in 200..299) p.textPrimary else p.danger)
                }
            }
        }
        val shareBtn = TextView(context).apply {
            text = "将响应发送至对话"
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.bgElevated, dpF(14f))
            setOnClickListener {
                dispatchMiniProgramOutput("接口速测 $method ${urlInput.text}\n\n${respView.text}", item.name)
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
                text = "撤销"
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
                text = "清空"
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
                text = "生成图片发送"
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
                    c.drawColor(if (p.isDark) Color.parseColor("#18181B") else Color.WHITE)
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
                    if (!isBotContextActive()) {
                        AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
                        AppStore.sendChatMessage("请帮我分析这张灵感白板草图：", listOf(att))
                    } else {
                        val botId = AppStore.activeBotConversationId!!
                        AppStore.sendBotConversationMessage(
                            conversationId = botId,
                            text = "请帮我分析这张灵感白板草图：",
                            miniProgramTag = item.name,
                            attachments = listOf(att),
                        )
                    }
                    MiloToast.show(context, "白板草图已作为图片附件发送")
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
                        text = "删除"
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
            hint = "新增待办事项…"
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
                text = "添加"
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
            text = "将待办清单回传至对话"
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener {
                if (list.isEmpty()) {
                    MiloToast.show(context, "暂无待办条目")
                    return@setOnClickListener
                }
                val md = list.joinToString("\n") { (t, d) -> "- [${if (d) "x" else " "}] $t" }
                dispatchMiniProgramOutput("待办清单：\n$md", item.name)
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
        card.addView(
            TextView(context).apply {
                text = "${item.name}已就绪"
                textSize = 15f
                typeface = fontMedium
                setTextColor(p.textPrimary)
            },
        )
        card.addView(
            TextView(context).apply {
                text = "${item.summary} · 即开即用，不占用主导航位置。"
                textSize = 13f
                typeface = fontRegular
                setTextColor(p.textSecondary)
                setLineSpacing(dpF(3f), 1f)
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
        )
        card.addView(
            TextView(context).apply {
                text = "刷新状态"
                textSize = 12f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                background = roundedBg(p.bgSurface, dpF(10f))
                setOnClickListener {
                    MiloToast.show(context, "已同步")
                }
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        bodyCol.addView(card)
    }
}
