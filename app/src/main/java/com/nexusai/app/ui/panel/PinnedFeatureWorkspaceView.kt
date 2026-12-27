package com.nexusai.app.ui.panel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.core.L
import com.nexusai.app.core.LiquidGlassFrameLayout
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloSpeechController
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.applyLiquidGlass
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.PinnableTile
import com.nexusai.app.model.ensureReadableAccentArgb
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.ProjectOverviewView
import com.nexusai.app.ui.chat.ProjectsHubView
import com.nexusai.app.ui.chat.ScheduledTasksView
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog
import com.nexusai.app.ui.miniprogram.localizeMiniProgramCategory
import com.nexusai.app.ui.miniprogram.localizedCategory
import com.nexusai.app.ui.miniprogram.localizedName
import com.nexusai.app.ui.miniprogram.localizedSummary
import java.io.File
import java.io.FileOutputStream

/**
 * Clean workspace rendered when tapping a pinned custom tab on the Primary Bottom Bar,
 * or previewing an unpinned Panel card (Mini-Programs, Scheduled Tasks, Projects, Studios).
 */
class PinnedFeatureWorkspaceView(
    context: Context,
    private val onSendToChat: (String) -> Unit,
    private val onUnpinSelf: (String) -> Unit,
    private val onOpenDrawer: () -> Unit = {},
    private val onBackFromPreview: () -> Unit = {},
    private val onPinFromPreview: (PinnableTile) -> Unit = {},
) : LinearLayout(context) {

    var isFrozenForExit: Boolean = false

    private var currentDockId: String = ""
    private var currentTargetId: String = ""
    private var currentPreviewTile: PinnableTile? = null
    private var selectedMiniCategory = "全部"
    private var selectedStyle = "极简玻璃拟态"
    private var selectedRatio = "1:1"
    private var artSeed = 1
    private var generatedImageFile: File? = null
    private var generatedBitmap: Bitmap? = null
    private val speechController by lazy { MiloSpeechController(context) }
    private var voiceStudioActive = false
    private var voiceStopRequested = false
    private var liveVoicePartial = ""
    private var voiceActionBtnRef: TextView? = null
    private var voiceStatusTitleRef: TextView? = null
    private var selectedSandboxLang = "python"
    private var isGeneratingImage = false
    private var isEvaluatingSandbox = false
    private var isRunningResearch = false
    private var lastBoundDark: Boolean? = null
    private var lastBoundEnglish: Boolean? = null
    private var topSafeInsetPx = 0
    private var bottomSafeInsetPx = 0
    private var lastImeBottomPx = 0
    private var voiceStatusText: String? = null
    private var voiceTranscriptText: String? = null

    private fun defaultVoiceStatusText(): String = L("实时双工语音工作台", "Live Duplex Voice Studio")
    private fun defaultVoiceTranscriptText(): String = L(
        "点击下方「开始语音对话」，识别后将调用 AI 并语音朗读回复。",
        "Tap \"Start Voice Chat\" below. Speech is transcribed, sent to AI, and read aloud.",
    )

    private val headerBar = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14f), dp(8f), dp(14f), dp(6f))
        clipChildren = false
        clipToPadding = false
    }
    private val backIcon = ImageView(context)
    private val backBtn = LiquidGlassFrameLayout(context).apply {
        visibility = View.VISIBLE
        contentDescription = L("打开会话列表", "Open sidebar")
        addView(backIcon, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
    }
    private val titleView = TextView(context).apply {
        textSize = MiloTypography.TITLE
        typeface = fontSemibold
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val addActionIcon = ImageView(context)
    private val addActionBtn = FrameLayout(context).apply {
        visibility = View.GONE
        addView(addActionIcon, FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
    }
    private val unpinChip = TextView(context).apply {
        text = L("移出底栏", "Unpin")
        textSize = 12f
        typeface = fontMedium
        gravity = Gravity.CENTER
        setPadding(dp(11f), dp(6f), dp(11f), dp(6f))
    }

    private val contentContainer = FrameLayout(context)
    private val scrollView = ScrollView(context).apply {
        clipToPadding = false
        DisplayRefreshRateHelper.applyHighFrameRate(this)
    }
    private val body = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(16f), dp(6f), dp(16f), dp(24f))
    }
    private val embeddedProjectsHubView = ProjectsHubView(context).apply {
        embeddedInWorkspace = true
        visibility = View.GONE
    }
    private val embeddedScheduledTasksView = ScheduledTasksView(context).apply {
        embeddedInWorkspace = true
        visibility = View.GONE
    }
    private val embeddedProjectOverviewView = ProjectOverviewView(
        context = context,
        onCollapseComposer = { clearEmbeddedFocusAndHideIme() },
    ).apply {
        embeddedInWorkspace = true
        visibility = View.GONE
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        headerBar.addView(backBtn, LayoutParams(dp(40f), dp(40f)).apply { marginEnd = dp(10f) })
        headerBar.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerBar.addView(addActionBtn, LayoutParams(dp(40f), dp(40f)).apply { marginEnd = dp(8f) })
        headerBar.addView(unpinChip)

        backBtn.setOnClickListener {
            clearEmbeddedFocusAndHideIme()
            if (currentPreviewTile != null) {
                onBackFromPreview()
            } else {
                onOpenDrawer()
            }
        }

        addActionBtn.setOnClickListener {
            when (currentTargetId) {
                "feat_projects" -> {
                    embeddedProjectsHubView.clearSearchFocusAndHideIme()
                    MonochromeDialog.showCreateProject(context) { name, desc ->
                        val proj = AppStore.createProject(
                            name = name,
                            subtitle = desc,
                            fromProjectsHub = false,
                            preserveCurrentDock = true,
                        )
                        MiloToast.show(context, L("已创建项目「${proj.name}」", "Created project \"${proj.name}\""))
                    }
                }
                "feat_scheduled_tasks" -> {
                    MonochromeDialog.showScheduledTaskEditor(context) { title, prompt, cadence, timeLabel, targetSessionId ->
                        val task = AppStore.createScheduledTask(title, prompt, cadence, timeLabel, targetSessionId)
                        MiloToast.show(context, L("已创建定时任务「${task.title}」", "Created scheduled task \"${task.title}\""))
                    }
                }
                else -> {
                    if (AppStore.projects.any { it.id == currentTargetId }) {
                        AppStore.openOrReuseBlankProjectSession(currentTargetId)
                    }
                }
            }
        }

        unpinChip.setOnClickListener {
            val preview = currentPreviewTile
            if (preview != null) {
                onPinFromPreview(preview)
            } else if (currentDockId.isNotEmpty()) {
                onUnpinSelf(currentDockId)
            }
        }

        scrollView.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentContainer.addView(scrollView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        contentContainer.addView(embeddedProjectsHubView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        contentContainer.addView(embeddedScheduledTasksView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        contentContainer.addView(embeddedProjectOverviewView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(headerBar)
        addView(contentContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        DisplayRefreshRateHelper.applyHighFrameRate(this)
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            headerBar.setPadding(dp(14f), topPx + dp(8f), dp(14f), dp(6f))
        }
    }

    fun updateBottomSafeInset(bottomPx: Int) {
        updateBottomAndImeInsets(bottomPx, lastImeBottomPx)
    }

    fun updateBottomAndImeInsets(navDockBottomPx: Int, imeBottomPx: Int) {
        if (bottomSafeInsetPx != navDockBottomPx || lastImeBottomPx != imeBottomPx) {
            bottomSafeInsetPx = navDockBottomPx
            lastImeBottomPx = imeBottomPx
            val effectiveBottom = maxOf(navDockBottomPx, imeBottomPx).coerceAtLeast(dp(24f))
            body.setPadding(dp(16f), dp(6f), dp(16f), effectiveBottom)
            embeddedProjectsHubView.updateImeAndBottomInsets(navDockBottomPx, imeBottomPx)
            embeddedScheduledTasksView.updateBottomPadding(effectiveBottom)
            embeddedProjectOverviewView.updateBottomPadding(effectiveBottom)
        }
    }

    fun hasDismissibleEmbeddedSearch(): Boolean =
        currentTargetId == "feat_projects" && embeddedProjectsHubView.hasDismissibleSearch()

    fun dismissEmbeddedSearchIfNeeded(): Boolean {
        if (hasDismissibleEmbeddedSearch()) {
            embeddedProjectsHubView.resetSearch()
            return true
        }
        return false
    }

    fun clearEmbeddedFocusAndHideIme() {
        embeddedProjectsHubView.clearSearchFocusAndHideIme()
        val focused = findFocus()
        if (focused != null) {
            focused.clearFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(focused.windowToken, 0)
        } else {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    fun prepareForExit() {
        clearEmbeddedFocusAndHideIme()
        stopVoiceAndTtsSilently()
    }

    fun bind(
        dockId: String,
        targetId: String,
        title: String,
        previewTile: PinnableTile? = null,
    ) {
        if (isFrozenForExit) return
        val p = AppStore.palette
        val curEnglish = MiloL10n.isEnglish
        val boundProject = if (previewTile == null) AppStore.projects.firstOrNull { it.id == targetId } else null
        val isEmbeddedList = targetId == "feat_projects" || targetId == "feat_scheduled_tasks" || boundProject != null
        val sameFeatureAndTheme =
            currentDockId == dockId &&
                currentTargetId == targetId &&
                (isEmbeddedList || body.childCount > 0) &&
                lastBoundDark == p.isDark &&
                lastBoundEnglish == curEnglish
        currentDockId = dockId
        currentTargetId = targetId
        currentPreviewTile = previewTile
        lastBoundDark = p.isDark
        lastBoundEnglish = curEnglish

        val headerBg = if (isEmbeddedList) p.bgChat else p.bgPrimary
        setBackgroundColor(headerBg)
        headerBar.setBackgroundColor(headerBg)
        titleView.text = boundProject?.name ?: MiloL10n.localize(title)
        titleView.setTextColor(p.textPrimary)

        val isPreview = previewTile != null
        backBtn.visibility = View.VISIBLE
        backBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS_DP), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION_DP)
        if (isPreview) {
            backBtn.contentDescription = L("返回面板", "Back to panel")
            backIcon.setImageDrawable(AppIconDrawable(AppIcon.BACK, p.textPrimary, dpF(1.9f)))
        } else {
            backBtn.contentDescription = L("打开会话列表", "Open sidebar")
            backIcon.setImageDrawable(AppIconDrawable(AppIcon.SIDEBAR, p.textPrimary, dpF(1.9f)))
        }

        val showAddAction = when (targetId) {
            "feat_projects" -> AppStore.projects.isNotEmpty()
            "feat_scheduled_tasks" -> AppStore.scheduledTasks.isNotEmpty()
            else -> boundProject != null
        }
        addActionBtn.visibility = if (showAddAction) View.VISIBLE else View.GONE
        if (showAddAction) {
            addActionBtn.contentDescription = when {
                targetId == "feat_projects" -> L("新建项目", "New project")
                targetId == "feat_scheduled_tasks" -> L("新建定时任务", "New scheduled task")
                else -> L("新建项目对话", "New project chat")
            }
            addActionBtn.background = roundedBg(p.bgSurface, dpF(20f))
            addActionBtn.applyPressFeedback(p, isCircle = true)
            addActionIcon.setImageDrawable(AppIconDrawable(AppIcon.PLUS, p.textPrimary, dpF(1.95f)))
        }

        val isPinned = AppStore.dockItems.any { it.id == dockId && !it.isCore }
        if (isPreview) {
            unpinChip.visibility = View.VISIBLE
            unpinChip.text = L("固定到底栏", "Pin to Dock")
            unpinChip.setTextColor(p.bgSurface)
            unpinChip.background = roundedBg(p.textPrimary, dpF(14f))
            unpinChip.applyPressFeedback(p, cornerRadiusDp = 14f, onDarkSurface = !p.isDark)
        } else {
            unpinChip.visibility = if (isPinned) View.VISIBLE else View.GONE
            unpinChip.text = L("移出底栏", "Unpin")
            unpinChip.setTextColor(p.textSecondary)
            unpinChip.background = roundedBg(p.bgSurface, dpF(14f))
            unpinChip.applyPressFeedback(p, cornerRadiusDp = 14f)
        }

        scrollView.visibility = if (isEmbeddedList) View.GONE else View.VISIBLE
        embeddedProjectsHubView.visibility = if (targetId == "feat_projects") View.VISIBLE else View.GONE
        embeddedScheduledTasksView.visibility = if (targetId == "feat_scheduled_tasks") View.VISIBLE else View.GONE
        embeddedProjectOverviewView.visibility = if (boundProject != null) View.VISIBLE else View.GONE

        if (targetId == "feat_projects") {
            embeddedProjectsHubView.refresh()
        } else {
            embeddedProjectsHubView.clearSearchFocusAndHideIme()
        }
        if (targetId == "feat_scheduled_tasks") {
            embeddedScheduledTasksView.refresh()
        }
        if (boundProject != null) {
            embeddedProjectOverviewView.bind(boundProject)
        }

        if (sameFeatureAndTheme) {
            return
        }

        if (currentTargetId != "feat_voice") {
            stopVoiceAndTtsSilently()
        }
        voiceActionBtnRef = null
        voiceStatusTitleRef = null
        body.removeAllViews()
        when {
            boundProject != null -> Unit
            targetId == "feat_projects" || targetId == "feat_scheduled_tasks" -> Unit
            targetId == "feat_miniprograms" -> buildMiniProgramsStudio()
            targetId == "feat_drawing" -> buildDrawingStudio()
            targetId == "feat_voice" -> buildVoiceStudio()
            targetId == "feat_sandbox" -> buildSandboxStudio()
            else -> buildResearchStudio(title)
        }
    }

    private fun buildMiniProgramsStudio() {
        val p = AppStore.palette
        val categories = buildList {
            add("全部")
            AppStore.miniPrograms.forEach { mp ->
                if (mp.category !in this) add(mp.category)
            }
        }
        if (selectedMiniCategory !in categories) {
            selectedMiniCategory = "全部"
        }

        val filterRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val listHost = LinearLayout(context).apply { orientation = VERTICAL }
        val chipRefs = mutableListOf<Pair<String, TextView>>()

        fun renderFilteredMiniPrograms() {
            val pal = AppStore.palette
            chipRefs.forEach { (cat, tv) ->
                val selected = cat == selectedMiniCategory
                tv.typeface = if (selected) fontMedium else fontRegular
                tv.setTextColor(if (selected) pal.bgSurface else pal.textSecondary)
                tv.background = roundedBg(if (selected) pal.textPrimary else pal.bgSurface, dpF(15f))
            }
            listHost.removeAllViews()
            val items = AppStore.miniPrograms.filter {
                selectedMiniCategory == "全部" || it.category == selectedMiniCategory
            }
            items.forEach { mp ->
                val readableAccent = ensureReadableAccentArgb(mp.accentColor, pal.isDark)
                val softTint = (readableAccent and 0x00FFFFFF) or (if (pal.isDark) 0x26000000 else 0x16000000)
                val mpName = mp.localizedName()
                val mpCategory = mp.localizedCategory()
                val mpSummary = mp.localizedSummary()
                val card = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    contentDescription = L("$mpName，$mpSummary", "$mpName, $mpSummary")
                    setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
                    background = roundedBg(pal.bgSurface, dpF(18f))
                    applySoftShadow(this, 3f)
                    setOnClickListener {
                        AppStore.openMiniProgram(mp)
                    }
                }
                val iconBox = FrameLayout(context).apply {
                    background = roundedBg(softTint, dpF(13f))
                    addView(
                        ImageView(context).apply {
                            layoutParams = FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER)
                            setImageDrawable(AppIconDrawable(mp.icon, readableAccent, dpF(1.9f)))
                        },
                    )
                }
                card.addView(iconBox, LayoutParams(dp(42f), dp(42f)).apply { marginEnd = dp(13f) })

                val infoCol = LinearLayout(context).apply { orientation = VERTICAL }
                val titleRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                titleRow.addView(
                    TextView(context).apply {
                        text = mpName
                        textSize = 15f
                        typeface = fontMedium
                        setTextColor(pal.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
                titleRow.addView(
                    TextView(context).apply {
                        text = mpCategory
                        textSize = MiloTypography.BADGE
                        typeface = fontRegular
                        setTextColor(pal.textMuted)
                        setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
                        background = roundedBg(pal.bgElevated, dpF(9f))
                    },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(7f)
                    },
                )
                infoCol.addView(titleRow)
                infoCol.addView(
                    TextView(context).apply {
                        text = mpSummary
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(pal.textSecondary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(3f)
                    },
                )
                card.addView(infoCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
                card.addView(
                    ImageView(context).apply {
                        layoutParams = LayoutParams(dp(16f), dp(16f))
                        setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, pal.textMuted, dpF(1.85f)))
                    },
                )
                listHost.addView(
                    card,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(10f)
                    },
                )
            }
        }

        categories.forEach { cat ->
            val chip = TextView(context).apply {
                text = localizeMiniProgramCategory(cat)
                textSize = 12.5f
                setPadding(dp(13f), dp(7f), dp(13f), dp(7f))
                setOnClickListener {
                    selectedMiniCategory = cat
                    renderFilteredMiniPrograms()
                }
            }
            chipRefs.add(cat to chip)
            filterRow.addView(
                chip,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8f)
                },
            )
        }

        val filterScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            addView(filterRow, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        body.addView(
            filterScroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14f)
            },
        )
        body.addView(listHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        renderFilteredMiniPrograms()
    }

    private fun stopVoiceAndTtsSilently() {
        val wasListening = voiceStudioActive || voiceStopRequested
        voiceStudioActive = false
        voiceStopRequested = false
        liveVoicePartial = ""
        if (wasListening) {
            speechController.cancelListening()
        }
        speechController.stopSpeaking()
        voiceActionBtnRef?.text = L("开始语音对话", "Start Voice Chat")
        if (wasListening) {
            voiceStatusText = null
            voiceStatusTitleRef?.text = defaultVoiceStatusText()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) {
            stopVoiceAndTtsSilently()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        voiceStudioActive = false
        voiceStopRequested = false
        liveVoicePartial = ""
        voiceActionBtnRef = null
        voiceStatusTitleRef = null
        speechController.release()
    }

    private fun buildDrawingStudio() {
        val p = AppStore.palette

        val artCanvas = ProceduralArtCanvasView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(228f))
            seed = artSeed
            visibility = if (generatedBitmap == null) View.VISIBLE else View.GONE
        }
        val realArtImage = ImageView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(228f))
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = if (generatedBitmap != null) View.VISIBLE else View.GONE
            generatedBitmap?.let { setImageBitmap(it) }
        }
        val canvasCard = FrameLayout(context).apply {
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            background = roundedBg(p.bgSurface, dpF(22f))
            applySoftShadow(this, 4f)
            addView(artCanvas)
            addView(realArtImage)
        }
        body.addView(canvasCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(14f) })

        val styleRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val styleChips = mutableListOf<Pair<String, TextView>>()
        fun refreshStyleChips() {
            val pal = AppStore.palette
            styleChips.forEach { (style, tv) ->
                val selected = style == selectedStyle
                tv.typeface = if (selected) fontMedium else fontRegular
                tv.setTextColor(if (selected) pal.bgSurface else pal.textSecondary)
                tv.background = roundedBg(if (selected) pal.textPrimary else pal.bgSurface, dpF(14f))
            }
        }
        val styleOptions = listOf(
            "极简玻璃拟态" to L("极简玻璃拟态", "Minimal Glass"),
            "暗夜光影" to L("暗夜光影", "Noir Lighting"),
            "建筑线稿" to L("建筑线稿", "Architectural Sketch"),
        )
        fun displayStyleLabel(key: String): String = styleOptions.firstOrNull { it.first == key }?.second ?: key
        styleOptions.forEach { (style, label) ->
            val chip = TextView(context).apply {
                text = label
                textSize = 12.5f
                setPadding(dp(13f), dp(7f), dp(13f), dp(7f))
                setOnClickListener {
                    selectedStyle = style
                    artSeed += 1
                    artCanvas.seed = artSeed
                    artCanvas.invalidate()
                    refreshStyleChips()
                }
            }
            styleChips.add(style to chip)
            styleRow.addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8f) })
        }
        refreshStyleChips()
        body.addView(styleRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })

        val ratioRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val ratioChips = mutableListOf<Pair<String, TextView>>()
        fun refreshRatioChips() {
            val pal = AppStore.palette
            ratioChips.forEach { (ratio, tv) ->
                val selected = ratio == selectedRatio
                tv.typeface = if (selected) fontMedium else fontRegular
                tv.setTextColor(if (selected) pal.textPrimary else pal.textMuted)
                tv.background = roundedBg(if (selected) pal.bgSurface else pal.bgElevated, dpF(12f))
            }
        }
        listOf("1:1", "16:9", "9:16").forEach { ratio ->
            val chip = TextView(context).apply {
                text = ratio
                textSize = 12f
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                setOnClickListener {
                    selectedRatio = ratio
                    refreshRatioChips()
                }
            }
            ratioChips.add(ratio to chip)
            ratioRow.addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8f) })
        }
        refreshRatioChips()
        body.addView(ratioRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12f) })

        val promptInput = EditText(context).apply {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                isAutoHandwritingEnabled = false
            }
            hint = L("描述你想创作的画面…", "Describe what you want to create…")
            AppStore.consumePendingDrawingPrompt()?.let { preset ->
                setText(preset)
                setSelection(preset.length)
            }
            textSize = 15f
            typeface = fontRegular
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            minLines = 2
            setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
            background = roundedBg(p.bgSurface, dpF(18f))
        }
        applySoftShadow(promptInput, 2f)
        body.addView(promptInput, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(14f) })

        val btnRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val renderBtn = TextView(context).apply {
            text = L("真实渲染生成", "Render Image")
            textSize = 14.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            background = roundedBg(p.textPrimary, dpF(16f))
            setOnClickListener { btn ->
                if (isGeneratingImage) return@setOnClickListener
                val prompt = promptInput.text?.toString()?.trim()?.ifEmpty { L("极简玻璃拟态建筑概念", "Minimal glass architectural concept") } ?: L("概念图", "Concept art")
                if (!MiloRemoteClient.isConnected) {
                    MiloToast.show(context, L("请先在「设置 → 主机」配对电脑以生成真实图像", "Pair a host computer in Settings → Hosts first to render images"))
                    return@setOnClickListener
                }
                isGeneratingImage = true
                (btn as TextView).text = L("生成中…", "Generating…")
                AppStore.generateStudioImageAsync(prompt, selectedStyle, selectedRatio) { res ->
                    if (res == null) {
                        isGeneratingImage = false
                        btn.text = L("真实渲染生成", "Render Image")
                        MiloToast.show(context, L("图像生成失败，请检查宿主机连接", "Image generation failed. Check host connection"))
                        return@generateStudioImageAsync
                    }
                    val (_, dlUrl, engine) = res
                    Thread {
                        val bytes = MiloRemoteClient.downloadAttachmentBytes(dlUrl)
                        val dir = File(context.filesDir, "attachments").apply { mkdirs() }
                        val outFile = if (bytes != null) {
                            File(dir, "studio_${System.currentTimeMillis()}.png").also { f ->
                                FileOutputStream(f).use { it.write(bytes) }
                            }
                        } else {
                            null
                        }
                        val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                        post {
                            isGeneratingImage = false
                            btn.text = L("真实渲染生成", "Render Image")
                            if (bmp != null && outFile != null) {
                                generatedBitmap = bmp
                                generatedImageFile = outFile
                                artCanvas.visibility = View.GONE
                                realArtImage.visibility = View.VISIBLE
                                realArtImage.setImageBitmap(bmp)
                                MiloToast.show(context, L("已生成图像（$engine）", "Image generated ($engine)"))
                            } else {
                                MiloToast.show(context, L("图片下载失败", "Failed to download image"))
                            }
                        }
                    }.start()
                }
            }
        }
        val sendBtn = TextView(context).apply {
            text = L("发到会话", "Send to Chat")
            textSize = 14f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            background = roundedBg(p.bgSurface, dpF(16f))
            setOnClickListener {
                val prompt = promptInput.text?.toString()?.trim()?.ifEmpty { L("极简玻璃拟态概念图", "Minimal glass concept art") } ?: L("概念图", "Concept art")
                val styleLabel = displayStyleLabel(selectedStyle)
                val imgFile = generatedImageFile
                if (imgFile != null && imgFile.exists()) {
                    val att = ComposerAttachment(
                        id = "studio_${System.currentTimeMillis()}",
                        kind = AttachmentKind.IMAGE,
                        name = imgFile.name,
                        uriString = Uri.fromFile(imgFile).toString(),
                    )
                    AppStore.sendChatMessage(
                        L("【AI 绘画】风格：$styleLabel · 比例：$selectedRatio · $prompt", "[AI Drawing] Style: $styleLabel · Ratio: $selectedRatio · $prompt"),
                        listOf(att),
                    )
                    AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
                    MiloToast.show(context, L("图像与描述已发到当前会话", "Image and prompt sent to chat"))
                } else {
                    onSendToChat(L("【AI 绘画】风格：$styleLabel · 比例：$selectedRatio · 描述：$prompt", "[AI Drawing] Style: $styleLabel · Ratio: $selectedRatio · Prompt: $prompt"))
                }
            }
        }
        btnRow.addView(renderBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.4f).apply { marginEnd = dp(8f) })
        btnRow.addView(sendBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        body.addView(btnRow)
    }

    private fun buildVoiceStudio() {
        val p = AppStore.palette
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20f), dp(24f), dp(20f), dp(24f))
            background = roundedBg(p.bgSurface, dpF(22f))
            applySoftShadow(this, 3f)
        }
        val statusTitle = TextView(context).apply {
            text = if (voiceStudioActive) L("正在聆听你的提问…", "Listening for your question…") else (voiceStatusText ?: defaultVoiceStatusText())
            textSize = 17f
            typeface = fontMedium
            setTextColor(p.textPrimary)
        }
        voiceStatusTitleRef = statusTitle
        val transcriptBox = TextView(context).apply {
            text = voiceTranscriptText ?: defaultVoiceTranscriptText()
            textSize = 13.5f
            typeface = fontRegular
            setTextColor(p.textSecondary)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = roundedBg(p.bgElevated, dpF(14f))
        }
        val actionBtn = TextView(context).apply {
            text = if (voiceStudioActive) L("停止收音并提问", "Stop & Ask") else L("开始语音对话", "Start Voice Chat")
            textSize = 14.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            background = roundedBg(p.textPrimary, dpF(16f))
        }
        voiceActionBtnRef = actionBtn

        fun dispatchVoiceQuestion(questionRaw: String) {
            val finalText = questionRaw.trim()
            voiceStudioActive = false
            voiceStopRequested = false
            liveVoicePartial = ""
            actionBtn.text = L("继续语音对话", "Continue Voice Chat")
            if (finalText.isBlank()) {
                voiceStatusText = L("未识别到语音", "No speech detected")
                statusTitle.text = voiceStatusText
                return
            }
            voiceStatusText = L("AI 思考并合成语音中…", "Thinking & preparing voice reply…")
            voiceTranscriptText = L("你：$finalText\n\nMilo：正在生成回答…", "You: $finalText\n\nMilo: Generating reply…")
            statusTitle.text = voiceStatusText
            transcriptBox.text = voiceTranscriptText
            AppStore.runQuickLLMAsync("chat", finalText) { (ok, answer, _) ->
                if (!isAttachedToWindow || visibility != View.VISIBLE) return@runQuickLLMAsync
                voiceStatusText = if (ok) L("双工播报中", "Speaking reply") else L("调用失败", "Request failed")
                voiceTranscriptText = L("你：$finalText\n\nMilo：$answer", "You: $finalText\n\nMilo: $answer")
                statusTitle.text = voiceStatusText
                transcriptBox.text = voiceTranscriptText
                if (ok && answer.isNotBlank()) {
                    speechController.speak(answer) {
                        if (isAttachedToWindow) {
                            voiceStatusText = L("播报完成", "Finished speaking")
                            statusTitle.text = voiceStatusText
                        }
                    }
                }
            }
        }

        actionBtn.setOnClickListener {
            if (voiceStudioActive) {
                voiceStudioActive = false
                voiceStopRequested = true
                actionBtn.text = L("正在转写…", "Transcribing…")
                voiceStatusText = L("正在转写并提问…", "Transcribing & asking…")
                statusTitle.text = voiceStatusText
                speechController.stopListening()
                return@setOnClickListener
            }
            if (voiceStopRequested) return@setOnClickListener
            com.nexusai.app.MainActivity.ensurePermission(context, android.Manifest.permission.RECORD_AUDIO) { granted ->
                if (!granted) {
                    MiloToast.show(context, L("需要麦克风权限", "Microphone permission required"))
                    return@ensurePermission
                }
                speechController.stopSpeaking()
                voiceStudioActive = true
                voiceStopRequested = false
                liveVoicePartial = ""
                actionBtn.text = L("停止收音并提问", "Stop & Ask")
                voiceStatusText = L("正在聆听…", "Listening…")
                statusTitle.text = voiceStatusText
                speechController.startListening(
                    onPartial = { partial ->
                        if (partial.isNotBlank()) {
                            liveVoicePartial = partial
                            voiceTranscriptText = L("你：$partial", "You: $partial")
                            transcriptBox.text = voiceTranscriptText
                        }
                    },
                    onFinal = { finalText ->
                        dispatchVoiceQuestion(finalText.ifBlank { liveVoicePartial })
                    },
                    onError = { err ->
                        val fallback = if (voiceStopRequested) liveVoicePartial else ""
                        if (fallback.isNotBlank()) {
                            dispatchVoiceQuestion(fallback)
                        } else {
                            voiceStudioActive = false
                            voiceStopRequested = false
                            liveVoicePartial = ""
                            actionBtn.text = L("开始语音对话", "Start Voice Chat")
                            voiceStatusText = err
                            statusTitle.text = err
                        }
                    },
                )
            }
        }
        val stopTtsBtn = TextView(context).apply {
            text = L("静音打断朗读", "Stop Speaking")
            textSize = 13f
            typeface = fontMedium
            setTextColor(p.textSecondary)
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = roundedBg(p.bgElevated, dpF(12f))
            setOnClickListener { speechController.stopSpeaking() }
        }
        card.addView(statusTitle)
        card.addView(transcriptBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f); bottomMargin = dp(14f) })
        card.addView(actionBtn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        card.addView(stopTtsBtn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        body.addView(card)
    }

    private fun buildSandboxStudio() {
        val p = AppStore.palette
        val defaultSnippets = mapOf(
            "python" to "import platform, sys\nprint('Python', sys.version.split()[0], 'on', platform.machine())\nprint(sum(i * i for i in range(1, 11)))",
            "bash" to "uname -srm && pwd && ls -1 | head -n 8",
            "node" to "console.log('Node', process.version, process.arch, new Date().toISOString())",
            "swift" to "print(\"Swift sandbox ok: \\((1...10).reduce(0, +))\")",
        )
        val langRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val langViews = mutableListOf<Pair<String, TextView>>()
        lateinit var codeInput: EditText
        fun refreshLangs() {
            langViews.forEach { (lang, tv) ->
                val sel = lang == selectedSandboxLang
                tv.setTextColor(if (sel) p.bgSurface else p.textSecondary)
                tv.background = roundedBg(if (sel) p.textPrimary else p.bgSurface, dpF(12f))
            }
        }
        listOf("python", "bash", "node", "swift").forEachIndexed { idx, lang ->
            val tv = TextView(context).apply {
                text = lang
                textSize = 12f
                typeface = fontMedium
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                setOnClickListener {
                    selectedSandboxLang = lang
                    refreshLangs()
                    codeInput.setText(defaultSnippets[lang] ?: "")
                }
            }
            langViews.add(lang to tv)
            langRow.addView(tv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { if (idx > 0) marginStart = dp(8f) })
        }
        refreshLangs()

        codeInput = EditText(context).apply {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                isAutoHandwritingEnabled = false
            }
            setText(defaultSnippets[selectedSandboxLang] ?: "")
            textSize = 12.5f
            typeface = android.graphics.Typeface.MONOSPACE
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
            setTextColor(p.codeText)
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            background = roundedBg(p.codeBg, dpF(16f))
        }
        val outCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = roundedBg(p.bgSurface, dpF(16f))
        }
        val elapsedTv = TextView(context).apply {
            textSize = 11.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textMuted)
        }
        val elapsedRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(AppIcon.CLOCK, p.textMuted, dpF(1.7f)))
                },
                LayoutParams(dp(12f), dp(12f)).apply { marginEnd = dp(5f) },
            )
            addView(elapsedTv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        val outBox = TextView(context).apply {
            text = L("点击「运行代码」将在宿主机安全沙盒真实执行并返回 stdout/stderr", "Tap \"Run Code\" to execute in the host sandbox and view stdout/stderr")
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textSecondary)
            setTextIsSelectable(true)
        }
        outCard.addView(elapsedRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4f) })
        outCard.addView(outBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        var lastElapsedMs: Long? = null
        val btnRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val runBtn = TextView(context).apply {
            text = L("运行代码", "Run Code")
            textSize = 14f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = roundedBg(p.textPrimary, dpF(16f))
            setOnClickListener { btn ->
                if (isEvaluatingSandbox) return@setOnClickListener
                val code = codeInput.text?.toString().orEmpty()
                if (!MiloRemoteClient.isConnected) {
                    MiloToast.show(context, L("请先在「设置 → 主机」配对电脑以执行代码沙盒", "Pair a host computer in Settings → Hosts first to run code"))
                    return@setOnClickListener
                }
                isEvaluatingSandbox = true
                (btn as TextView).text = L("执行中…", "Running…")
                Thread {
                    val res = MiloRemoteClient.evalSandboxBlocking(selectedSandboxLang, code)
                    post {
                        isEvaluatingSandbox = false
                        btn.text = L("运行代码", "Run Code")
                        if (res == null) {
                            lastElapsedMs = null
                            elapsedRow.visibility = View.GONE
                            outBox.text = L("沙盒无响应，请确认宿主机在线", "Sandbox did not respond. Check that the host is online")
                            outBox.setTextColor(p.danger)
                        } else {
                            lastElapsedMs = res.second
                            elapsedTv.text = "${res.second} ms"
                            elapsedRow.visibility = View.VISIBLE
                            outBox.text = res.first.ifBlank { L("(无标准输出)", "(no stdout)") }
                            outBox.setTextColor(p.textPrimary)
                        }
                    }
                }.start()
            }
        }
        val sendBtn = TextView(context).apply {
            text = L("发到会话", "Send to Chat")
            textSize = 14f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = roundedBg(p.bgSurface, dpF(16f))
            setOnClickListener {
                val elapsedPrefix = lastElapsedMs?.let { "(${it} ms)\n" }.orEmpty()
                onSendToChat(
                    L(
                        "【沙盒执行 · $selectedSandboxLang】\n```$selectedSandboxLang\n${codeInput.text}\n```\n输出：\n$elapsedPrefix${outBox.text}",
                        "[Sandbox · $selectedSandboxLang]\n```$selectedSandboxLang\n${codeInput.text}\n```\nOutput:\n$elapsedPrefix${outBox.text}",
                    ),
                )
            }
        }
        btnRow.addView(runBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.3f).apply { marginEnd = dp(8f) })
        btnRow.addView(sendBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        body.addView(langRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        body.addView(codeInput, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        body.addView(btnRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        body.addView(outCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildResearchStudio(title: String) {
        val p = AppStore.palette
        val localizedTitle = MiloL10n.localize(title)
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(18f), dp(18f), dp(18f), dp(18f))
            background = roundedBg(p.bgSurface, dpF(20f))
            applySoftShadow(this, 3f)
        }
        val topicInput = EditText(context).apply {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                isAutoHandwritingEnabled = false
            }
            hint = L("输入你要深度检索与分析的技术主题…", "Enter a technical topic for deep research & analysis…")
            textSize = 14.5f
            typeface = fontRegular
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedBg(p.bgElevated, dpF(14f))
        }
        val reportBox = TextView(context).apply {
            text = L(
                "$localizedTitle 已就绪。输入研究课题后，将汇总结构化分析报告，并可直接发送至会话继续推进。",
                "$localizedTitle is ready. Enter a topic to generate a structured brief and send it to Chat.",
            )
            textSize = 13f
            typeface = fontRegular
            setTextColor(p.textSecondary)
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = roundedBg(p.bgElevated, dpF(14f))
            setTextIsSelectable(true)
        }
        val btnRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val researchBtn = TextView(context).apply {
            text = L("生成研究报告", "Generate Brief")
            textSize = 14f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = roundedBg(p.textPrimary, dpF(14f))
            setOnClickListener { btn ->
                if (isRunningResearch) return@setOnClickListener
                val topic = topicInput.text?.toString()?.trim().orEmpty()
                if (topic.isEmpty()) {
                    MiloToast.show(context, L("请输入研究主题", "Please enter a research topic"))
                    return@setOnClickListener
                }
                isRunningResearch = true
                (btn as TextView).text = L("研究中…", "Researching…")
                AppStore.runQuickLLMAsync("research", topic) { (ok, report, _) ->
                    isRunningResearch = false
                    btn.text = L("生成研究报告", "Generate Brief")
                    reportBox.text = report
                    reportBox.setTextColor(if (ok) p.textPrimary else p.danger)
                }
            }
        }
        val sendBtn = TextView(context).apply {
            text = L("发到会话", "Send to Chat")
            textSize = 14f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = roundedBg(p.bgElevated, dpF(14f))
            setOnClickListener {
                onSendToChat(L("【深度研究 · ${topicInput.text}】\n\n${reportBox.text}", "[Deep Research · ${topicInput.text}]\n\n${reportBox.text}"))
            }
        }
        btnRow.addView(researchBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.3f).apply { marginEnd = dp(8f) })
        btnRow.addView(sendBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        card.addView(topicInput, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        card.addView(btnRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12f) })
        card.addView(reportBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        body.addView(card)
    }
}

private class ProceduralArtCanvasView(context: Context) : View(context) {
    var seed: Int = 1
        set(value) {
            if (field != value) {
                field = value
                updateShader()
            }
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val palettes = listOf(
        intArrayOf(0xFF181826.toInt(), 0xFF6366F1.toInt(), 0xFFEC4899.toInt()),
        intArrayOf(0xFF171717.toInt(), 0xFF0F766E.toInt(), 0xFFF59E0B.toInt()),
        intArrayOf(0xFF1F1633.toInt(), 0xFF8B5CF6.toInt(), 0xFF38BDF8.toInt()),
    )
    private var cachedShader: LinearGradient? = null

    private fun updateShader() {
        if (width <= 0 || height <= 0) {
            cachedShader = null
            return
        }
        val colors = palettes[(seed - 1).mod(palettes.size)]
        cachedShader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), colors[0], colors[1], Shader.TileMode.CLAMP)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateShader()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val colors = palettes[(seed - 1).mod(palettes.size)]

        paint.shader = cachedShader
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, dpF(16f), dpF(16f), paint)

        paint.shader = null
        paint.color = colors[2]
        paint.alpha = 165
        val cx = w * (0.35f + ((seed * 19) % 30) / 100f)
        val cy = h * (0.35f + ((seed * 23) % 30) / 100f)
        canvas.drawCircle(cx, cy, h * 0.27f, paint)

        paint.color = 0x38FFFFFF
        canvas.drawCircle(w - cx * 0.7f, h * 0.68f, h * 0.17f, paint)

        paint.color = 0xD8FFFFFF.toInt()
        paint.textSize = dpF(11.5f)
        paint.typeface = fontMedium
        canvas.drawText("Artwork #$seed", dpF(16f), h - dpF(16f), paint)
    }
}
