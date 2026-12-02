package com.nexusai.app.ui.panel

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.AppTheme
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.PinnableTile
import com.nexusai.app.model.ProviderSubscriptionState
import com.nexusai.app.model.QuotaSnapshot
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.ensureReadableAccentArgb
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.PullDownRevealLayout

/**
 * Tab 3: Quiet luxury Bento Panel with Obsidian quota card,
 * Tibo drag-to-dock tiles (Projects, Chief of Staff, Scheduled Tasks, Mini-Programs & Studios),
 * and pull-down Plugins drawer.
 */
class PanelTabView(
    context: Context,
    private val onStartTileDrag: (tile: PinnableTile, view: View, rawX: Float, rawY: Float) -> Unit,
    private val onTileClick: (PinnableTile) -> Unit,
) : FrameLayout(context) {

    private var topSafeInsetPx = 0
    private var bottomSafeInsetPx = 0
    private var pullGripView: View? = null

    var onDarkShelfVisibilityChanged: (() -> Unit)? = null
    val isDarkShelfOpen: Boolean get() = pullRevealLayout.isDarkShelfVisible
    private var lastDarkShelfVisible = false
    private var activeTileTouchCount = 0
    private var pendingMainRebuild = false
    private var lastMainPanelSig = ""
    private var lastPluginVaultSig = ""

    private val pullRevealLayout = PullDownRevealLayout(context)
    private val pluginVaultView = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(14f), dp(16f), dp(12f))
    }

    private val scrollView = ScrollView(context).apply {
        isFillViewport = true
        clipToPadding = false
    }
    private val mainCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(10f), dp(16f), dp(24f))
    }

    init {
        scrollView.addView(mainCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        pullRevealLayout.hintIdleText = "下拉打开插件库"
        pullRevealLayout.hintReadyText = "松手打开插件库"
        pullRevealLayout.onOffsetChanged = { _, fraction ->
            pullGripView?.alpha = (1f - fraction * 2.5f).coerceIn(0f, 1f)
            val darkVis = pullRevealLayout.isDarkShelfVisible
            if (darkVis != lastDarkShelfVisible) {
                lastDarkShelfVisible = darkVis
                onDarkShelfVisibilityChanged?.invoke()
            }
        }
        pullRevealLayout.onOpenStateChanged = {
            lastDarkShelfVisible = pullRevealLayout.isDarkShelfVisible
            onDarkShelfVisibilityChanged?.invoke()
        }
        pullRevealLayout.setRevealContent(pluginVaultView)
        pullRevealLayout.setContent(scrollView) { scrollView }

        addView(pullRevealLayout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        render()
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            pullRevealLayout.topSafeInsetPx = topPx
            applyScrollPaddings()
        }
    }

    fun updateBottomSafeInset(bottomPx: Int) {
        if (bottomSafeInsetPx != bottomPx) {
            bottomSafeInsetPx = bottomPx
            applyScrollPaddings()
        }
    }

    private fun applyScrollPaddings() {
        mainCol.setPadding(
            dp(16f),
            topSafeInsetPx + dp(10f),
            dp(16f),
            bottomSafeInsetPx.coerceAtLeast(dp(24f)),
        )
        pluginVaultView.setPadding(dp(16f), topSafeInsetPx + dp(14f), dp(16f), dp(18f))
    }

    fun closePluginPullIfOpen(): Boolean {
        if (pullRevealLayout.isOpen) {
            pullRevealLayout.close(true)
            return true
        }
        return false
    }

    fun render() {
        val p = AppStore.palette
        pullRevealLayout.isPullEnabled = true
        pullRevealLayout.applyTheme()
        scrollView.setBackgroundColor(p.bgPrimary)

        rebuildPluginVault()
        rebuildMainPanel()
    }

    private fun rebuildPluginVault() {
        val p = AppStore.palette
        val sig = buildString {
            append(p.isDark).append('|').append(p.miniShelfBg).append('|').append(p.accent).append('|')
            AppStore.plugins.forEach { pl ->
                append(pl.id).append(':').append(pl.isEnabled).append(',')
            }
        }
        if (sig == lastPluginVaultSig && pluginVaultView.childCount > 0) return
        lastPluginVaultSig = sig
        pluginVaultView.removeAllViews()
        pluginVaultView.setBackgroundColor(p.miniShelfBg)

        val headRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headRow.addView(
            TextView(context).apply {
                text = "扩展插件"
                textSize = 14.5f
                typeface = fontMedium
                setTextColor(AppTheme.Dark.textPrimary)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        headRow.addView(
            TextView(context).apply {
                text = "收起"
                textSize = 12f
                typeface = fontMedium
                setTextColor(AppTheme.Dark.textSecondary)
                setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                setOnClickListener { pullRevealLayout.close(true) }
            },
        )
        pluginVaultView.addView(
            headRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10f)
            },
        )

        val pluginRowsCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(4f))
        }
        AppStore.plugins.forEach { plugin ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
                background = roundedBg(0x14FFFFFF, dpF(14f))
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = plugin.name
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(AppTheme.Dark.textPrimary)
                    },
                )
                addView(
                    TextView(context).apply {
                        text = plugin.description
                        textSize = 11.5f
                        typeface = fontRegular
                        setTextColor(AppTheme.Dark.textSecondary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
            }
            val accentTint = ensureReadableAccentArgb(p.accent, isDarkTheme = true)
            val toggle = SwitchCompat(context).apply {
                var isBindingSwitch = true
                thumbTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(0xFFFFFFFF.toInt(), 0xFFD4D4D8.toInt()),
                )
                trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(accentTint, 0x3DFFFFFF),
                )
                isChecked = plugin.isEnabled
                isBindingSwitch = false
                setOnCheckedChangeListener { _, checked ->
                    if (!isBindingSwitch) {
                        val current = AppStore.plugins.firstOrNull { it.id == plugin.id }?.isEnabled
                        if (current != null && current != checked) {
                            HapticsEngine.selectionTick(this)
                            AppStore.togglePlugin(plugin.id)
                        }
                    }
                }
            }
            row.addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(toggle)
            pluginRowsCol.addView(
                row,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6f)
                },
            )
        }
        val maxListH = ((resources.displayMetrics.heightPixels * 0.50f).toInt()).coerceIn(dp(220f), dp(460f))
        val pluginScroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxListH, MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(16f))
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(pluginRowsCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        pluginVaultView.addView(
            pluginScroll,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }

    private fun computeMainPanelSignature(): String {
        val p = AppStore.palette
        return buildString {
            append(p.isDark).append('|').append(p.accent).append('|')
            append(AppStore.quota).append('|')
            AppStore.providerSubscriptions.forEach { s ->
                append(s).append(';')
            }
            append('|').append(AppStore.projects.size)
            append('|').append(AppStore.scheduledTasks.size).append(':').append(AppStore.scheduledTasks.count { it.isEnabled })
            append('|').append(AppStore.chiefUnreadCount()).append(':').append(AppStore.chiefRunState().name)
            append('|').append(AppStore.miniPrograms.size)
            append('|')
            AppStore.pinnableTiles.forEach { t ->
                append(t.id).append(':').append(t.title).append(':').append(t.subtitle).append(':').append(t.accentColor).append(':').append(AppStore.isTilePinned(t)).append(',')
            }
            append('|')
            AppStore.dockItems.forEach { d -> append(d.id).append(',') }
        }
    }

    private fun rebuildMainPanel() {
        if (activeTileTouchCount > 0) {
            pendingMainRebuild = true
            return
        }
        val sig = computeMainPanelSignature()
        if (sig == lastMainPanelSig && mainCol.childCount > 0) {
            return
        }
        lastMainPanelSig = sig
        val p = AppStore.palette
        mainCol.removeAllViews()

        // 0. Whisper-quiet pull pill at top
        val pullGripHitbox = FrameLayout(context).apply {
            contentDescription = "展开扩展插件抽屉"
            setPadding(dp(24f), dp(8f), dp(24f), dp(14f))
            alpha = if (pullRevealLayout.isOpen) 0f else 1f
            setOnClickListener {
                if (pullRevealLayout.isOpen) pullRevealLayout.close(true) else pullRevealLayout.open(true)
            }
            addView(
                View(context).apply {
                    background = roundedBg(p.borderStrong, dpF(2f))
                },
                LayoutParams(dp(34f), dp(4f), Gravity.CENTER),
            )
        }
        pullGripView = pullGripHitbox
        mainCol.addView(
            pullGripHitbox,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )

        // 1. Clean Header Row
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            TextView(context).apply {
                text = "面板"
                textSize = 24f
                typeface = fontSemibold
                setTextColor(p.textPrimary)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )

        val pluginBtn = FrameLayout(context).apply {
            contentDescription = "扩展插件"
            background = roundedBg(p.bgSurface, dpF(22f))
            applySoftShadow(this, 2f)
            addView(
                ImageView(context).apply {
                    layoutParams = LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.PLUGIN, p.textPrimary, dpF(1.85f)))
                },
            )
            setOnClickListener {
                if (pullRevealLayout.isOpen) pullRevealLayout.close(true) else pullRevealLayout.open(true)
            }
        }

        val themeBtn = FrameLayout(context).apply {
            contentDescription = "切换深浅色主题"
            background = roundedBg(p.bgSurface, dpF(22f))
            applySoftShadow(this, 2f)
            addView(
                ImageView(context).apply {
                    layoutParams = LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.THEME_TOGGLE, p.textPrimary, dpF(1.85f)))
                },
            )
            setOnClickListener { AppStore.toggleDarkMode() }
            setOnLongClickListener {
                HapticsEngine.confirmAction(it)
                AppStore.syncSystemDarkMode(
                    AppStore.isNightModeConfig(context.resources.configuration.uiMode),
                )
                AppStore.setThemeMode(ThemeMode.SYSTEM)
                MiloToast.show(context, "主题已设为跟随系统")
                true
            }
        }

        headerRow.addView(pluginBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginEnd = dp(8f) })
        headerRow.addView(themeBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        mainCol.addView(
            headerRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16f)
            },
        )

        // 2. Obsidian Hero Quota Card
        mainCol.addView(
            buildHeroQuotaCard(),
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(18f)
            },
        )

        // 3. Draggable Bento Section Header
        val gridHead = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        gridHead.addView(
            TextView(context).apply {
                text = "固定到底栏"
                textSize = 14f
                typeface = fontMedium
                setTextColor(p.textPrimary)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        gridHead.addView(
            TextView(context).apply {
                text = "长按卡片直接拖拽"
                textSize = 11.5f
                typeface = fontRegular
                setTextColor(p.textMuted)
            },
        )
        mainCol.addView(
            gridHead,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10f)
            },
        )

        // 5. 2-Column Bento Cards
        val rows = AppStore.pinnableTiles.chunked(2)
        rows.forEach { pair ->
            val rowLayout = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { idx, tile ->
                rowLayout.addView(
                    buildDraggableTileCard(tile),
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx == 0) marginEnd = dp(10f)
                    },
                )
            }
            if (pair.size == 1) {
                rowLayout.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            }
            mainCol.addView(
                rowLayout,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10f)
                },
            )
        }
    }

    private fun buildHeroQuotaCard(): View {
        val p = AppStore.palette
        val q = AppStore.quota
        val pres = buildHeroQuotaCardPresentation(q, AppStore.providerSubscriptions)

        val heroSurface = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (p.isDark) {
                intArrayOf(0xFF242632.toInt(), 0xFF16171F.toInt())
            } else {
                intArrayOf(0xFF1D1F28.toInt(), 0xFF121318.toInt())
            },
        ).apply {
            cornerRadius = dpF(22f)
            setStroke(
                dp(1f).coerceAtLeast(1),
                if (p.isDark) 0x24FFFFFF else 0x1EFFFFFF,
            )
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(16f), dp(18f), dp(15f))
            background = heroSurface
            applySoftShadow(this, 8f)
            isClickable = true
            isFocusable = true
            contentDescription = "剩余额度 ${pres.remainingPercent}%，轻触查看订阅详情"
            setOnClickListener {
                HapticsEngine.selectionTick(it)
                AppStore.openSettings(SettingsRoute.SUBSCRIPTIONS)
            }
        }

        // 1. Clean Top Header Row (no concatenated multi-plan overflow)
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(
            TextView(context).apply {
                text = "剩余额度"
                textSize = 12.5f
                typeface = fontMedium
                includeFontPadding = false
                setTextColor(0xA8FFFFFF.toInt())
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        val actionPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(4.5f), dp(8f), dp(4.5f))
            background = roundedBg(0x16FFFFFF, dpF(999f), dp(0.75f).coerceAtLeast(1), 0x1EFFFFFF)
        }
        actionPill.addView(
            TextView(context).apply {
                text = pres.headerBadge
                textSize = 11f
                typeface = fontMedium
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(0xDEFFFFFF.toInt())
            },
        )
        actionPill.addView(
            ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(11f), dp(11f)).apply {
                    marginStart = dp(3f)
                }
                setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, 0x99FFFFFF.toInt(), dpF(1.8f)))
            },
        )
        topRow.addView(actionPill)
        card.addView(topRow)

        // 2. Hero Percentage + Single-Line Non-Duplicate Subtitle
        val numRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val pctString = "${pres.remainingPercent}%"
        val pctSpan = SpannableString(pctString).apply {
            setSpan(RelativeSizeSpan(0.56f), pctString.length - 1, pctString.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(0x9EFFFFFF.toInt()), pctString.length - 1, pctString.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        numRow.addView(
            TextView(context).apply {
                text = pctSpan
                textSize = 38f
                typeface = fontSemibold
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                letterSpacing = -0.025f
                setTextColor(0xFFFFFFFF.toInt())
            },
        )
        if (pres.subtitle.isNotBlank()) {
            numRow.addView(
                TextView(context).apply {
                    text = pres.subtitle
                    textSize = 12f
                    typeface = fontRegular
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(0x8AFFFFFF.toInt())
                },
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(10f)
                    bottomMargin = dp(5f)
                },
            )
        }
        card.addView(
            numRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )

        // 3. Per-Provider Breakdown Well (multi-sub) OR Single Clean Progress Bar
        if (pres.providerRows.isNotEmpty()) {
            val breakdownWell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(0x0DFFFFFF, dpF(14f), dp(0.75f).coerceAtLeast(1), 0x14FFFFFF)
            }
            pres.providerRows.forEachIndexed { idx, row ->
                val rowView = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                rowView.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f)).apply {
                            marginEnd = dp(8f)
                        }
                        setImageDrawable(ProviderLogoDrawable(row.provider, 0xFFF4F4F7.toInt()))
                    },
                )
                val labelBox = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                labelBox.addView(
                    TextView(context).apply {
                        text = row.provider
                        textSize = 12.5f
                        typeface = fontMedium
                        includeFontPadding = false
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(0xF2FFFFFF.toInt())
                    },
                )
                if (row.tierLabel.isNotBlank()) {
                    labelBox.addView(
                        TextView(context).apply {
                            text = row.tierLabel
                            textSize = 11f
                            typeface = fontRegular
                            includeFontPadding = false
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(0x78FFFFFF.toInt())
                        },
                        LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = dp(6f)
                        },
                    )
                }
                rowView.addView(
                    labelBox,
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(8f)
                    },
                )

                val rowPct = row.remainingPercent.coerceIn(0, 100)
                val barFillColor = when {
                    rowPct <= 20 -> AppTheme.Dark.danger
                    rowPct <= 45 -> AppTheme.Dark.warning
                    else -> 0xEBFFFFFF.toInt()
                }
                val pctTextColor = when {
                    rowPct <= 20 -> 0xFFFF6961.toInt()
                    rowPct <= 45 -> 0xFFFBBF24.toInt()
                    else -> 0xF2FFFFFF.toInt()
                }
                val visualPct = when {
                    rowPct <= 0 -> 0f
                    rowPct < 8 -> 8f
                    else -> rowPct.toFloat()
                }
                val miniTrack = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    weightSum = 100f
                    background = roundedBg(0x1CFFFFFF, dpF(999f))
                    if (visualPct > 0f) {
                        addView(
                            View(context).apply { background = roundedBg(barFillColor, dpF(999f)) },
                            LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, visualPct),
                        )
                    }
                    if (visualPct < 100f) {
                        addView(
                            View(context),
                            LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 100f - visualPct),
                        )
                    }
                }
                rowView.addView(
                    miniTrack,
                    LinearLayout.LayoutParams(dp(52f), dp(4.5f)).apply {
                        marginEnd = dp(8f)
                    },
                )
                rowView.addView(
                    TextView(context).apply {
                        text = "${rowPct}%"
                        textSize = 12.5f
                        typeface = fontSemibold
                        fontFeatureSettings = "tnum"
                        includeFontPadding = false
                        maxLines = 1
                        minWidth = dp(34f)
                        gravity = Gravity.END
                        setTextColor(pctTextColor)
                    },
                )
                breakdownWell.addView(
                    rowView,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) topMargin = dp(9f)
                    },
                )
            }
            card.addView(
                breakdownWell,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(12f)
                    bottomMargin = dp(13f)
                },
            )
        } else {
            val pct = pres.remainingPercent.coerceIn(0, 100)
            val fillColor = when {
                pct <= 20 -> AppTheme.Dark.danger
                pct <= 45 -> AppTheme.Dark.warning
                else -> 0xF2FFFFFF.toInt()
            }
            val pctF = pct.toFloat()
            val barTrack = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 100f
                background = roundedBg(0x1CFFFFFF, dpF(999f))
                if (pctF > 0f) {
                    addView(
                        View(context).apply { background = roundedBg(fillColor, dpF(999f)) },
                        LinearLayout.LayoutParams(0, dp(6f), pctF),
                    )
                }
                if (pctF < 100f) {
                    addView(
                        View(context),
                        LinearLayout.LayoutParams(0, dp(6f), 100f - pctF),
                    )
                }
            }
            card.addView(
                barTrack,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(6f)).apply {
                    topMargin = dp(12f)
                    bottomMargin = dp(14f)
                },
            )
            card.addView(
                View(context).apply { setBackgroundColor(0x16FFFFFF) },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)),
            )
        }

        // 4. Bottom 3 Summary Metrics
        val metricsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            if (pres.providerRows.isEmpty()) {
                setPadding(0, dp(12f), 0, 0)
            }
        }
        listOf(
            "在线通道" to "${q.fastRequestsRemaining}/${q.fastRequestsTotal}",
            "累计 Token" to q.tokenBalanceLabel,
            "本机生图" to "${q.drawingCredits} 次",
        ).forEach { (label, value) ->
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                addView(
                    TextView(context).apply {
                        text = value
                        textSize = 15f
                        typeface = fontSemibold
                        fontFeatureSettings = "tnum"
                        includeFontPadding = false
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(0xF5FFFFFF.toInt())
                    },
                )
                addView(
                    TextView(context).apply {
                        text = label
                        textSize = 11f
                        typeface = fontRegular
                        includeFontPadding = false
                        maxLines = 1
                        setTextColor(0x7AFFFFFF.toInt())
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(3f)
                    },
                )
            }
            metricsRow.addView(col)
        }
        card.addView(metricsRow)
        return card
    }

    private fun resolveTileSubtitle(tile: PinnableTile): String = when (tile.targetId) {
        "feat_projects" -> {
            val count = AppStore.projects.size
            if (count == 0) "管理项目与代码仓库" else "$count 个项目 · 工作区总览"
        }
        "feat_chief" -> {
            val unread = AppStore.chiefUnreadCount()
            when (AppStore.chiefRunState()) {
                BotRunState.RUNNING -> "正在推进工单 · 点击查看"
                BotRunState.APPROVAL_PAUSED, BotRunState.QUESTION_PENDING, BotRunState.TAKEOVER_REQUIRED -> "有待处理事项 · 点击查看"
                else -> if (unread > 0) "$unread 条未读 · 多引擎总控" else "多引擎总控与任务派发"
            }
        }
        "feat_scheduled_tasks" -> {
            val activeTasks = AppStore.scheduledTasks.count { it.isEnabled }
            "$activeTasks 个运行中 · 共 ${AppStore.scheduledTasks.size} 个"
        }
        "feat_miniprograms" -> "${AppStore.miniPrograms.size} 款轻工具 · 即用即走"
        else -> tile.subtitle
    }

    private fun buildDraggableTileCard(tile: PinnableTile): View {
        val p = AppStore.palette
        val isPinned = AppStore.isTilePinned(tile)

        val card = DraggableTileCard(context) { touching ->
            if (touching) {
                activeTileTouchCount += 1
            } else {
                activeTileTouchCount = (activeTileTouchCount - 1).coerceAtLeast(0)
                if (activeTileTouchCount == 0 && pendingMainRebuild) {
                    pendingMainRebuild = false
                    post { rebuildMainPanel() }
                }
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            background = roundedBg(p.bgSurface, dpF(20f))
            applySoftShadow(this, 3f)
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val readableTileAccent = ensureReadableAccentArgb(tile.accentColor, p.isDark)
        val iconHolder = FrameLayout(context).apply {
            val softTint = (readableTileAccent and 0x00FFFFFF) or (if (p.isDark) 0x26000000 else 0x16000000)
            background = roundedBg(softTint, dpF(12f))
            addView(
                ImageView(context).apply {
                    layoutParams = LayoutParams(dp(19f), dp(19f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(tile.icon, readableTileAccent, dpF(1.9f)))
                },
            )
        }

        val pinAction = FrameLayout(context).apply {
            contentDescription = if (isPinned) "已固定「${tile.title}」，点击移出" else "固定「${tile.title}」到底栏"
            minimumWidth = dp(40f)
            minimumHeight = dp(34f)
            if (isPinned) {
                addView(
                    TextView(context).apply {
                        text = "已固定"
                        textSize = 10.5f
                        typeface = fontMedium
                        gravity = Gravity.CENTER
                        setTextColor(p.bgSurface)
                        setPadding(dp(9f), dp(4.5f), dp(9f), dp(4.5f))
                        background = roundedBg(p.textPrimary, dpF(11f))
                    },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
                )
            } else {
                addView(
                    ImageView(context).apply {
                        layoutParams = LayoutParams(dp(15f), dp(15f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(AppIcon.PIN, p.textMuted, dpF(1.75f)))
                    },
                )
            }
            setOnClickListener {
                if (isPinned) {
                    AppStore.unpinDockItem("dock_${tile.targetId}")
                    Toast.makeText(context, "已从底栏移出「${tile.title}」", Toast.LENGTH_SHORT).show()
                } else {
                    val ok = AppStore.pinTileToDock(tile, AppStore.dockItems.size)
                    if (ok) {
                        Toast.makeText(context, "已固定「${tile.title}」到底栏", Toast.LENGTH_SHORT).show()
                    } else {
                        HapticsEngine.destructiveWarning(it)
                        MiloToast.show(context, "底栏已满，请先取消固定其他工具")
                    }
                }
            }
        }

        topRow.addView(iconHolder, LinearLayout.LayoutParams(dp(38f), dp(38f)))
        topRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        topRow.addView(pinAction)

        card.addView(topRow)
        card.addView(
            TextView(context).apply {
                text = tile.title
                textSize = 15f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14f)
            },
        )
        card.addView(
            TextView(context).apply {
                text = resolveTileSubtitle(tile)
                textSize = 11.5f
                typeface = fontRegular
                setTextColor(p.textMuted)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2f)
            },
        )

        card.setOnClickListener { onTileClick(tile) }
        card.setOnLongClickListener {
            card.releaseTouchIfHeld()
            onStartTileDrag(tile, card, card.lastRawX, card.lastRawY)
            true
        }

        return card
    }

    private class DraggableTileCard(
        context: Context,
        private val onTouchStateChanged: (Boolean) -> Unit,
    ) : LinearLayout(context) {
        var lastRawX = 0f
            private set
        var lastRawY = 0f
            private set
        private var touchDown = false

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    if (!touchDown) {
                        touchDown = true
                        onTouchStateChanged(true)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (touchDown) {
                        touchDown = false
                        onTouchStateChanged(false)
                    }
                }
            }
            return super.dispatchTouchEvent(ev)
        }

        fun releaseTouchIfHeld() {
            if (touchDown) {
                touchDown = false
                onTouchStateChanged(false)
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            if (touchDown) {
                touchDown = false
                onTouchStateChanged(false)
            }
        }
    }
}

internal data class HeroQuotaProviderRow(
    val provider: String,
    val tierLabel: String,
    val remainingPercent: Int,
)

internal data class HeroQuotaCardPresentation(
    val headerBadge: String,
    val remainingPercent: Int,
    val subtitle: String,
    val providerRows: List<HeroQuotaProviderRow>,
)

private val LEGACY_PROVIDER_PCT_REGEX = Regex("^(.+?)\\s+(\\d{1,3})%$")

internal fun compactSubscriptionTier(provider: String, planLabel: String): String {
    val raw = planLabel.trim()
    if (raw.isEmpty() || raw in setOf("未登录", "未安装", "未配置")) return ""
    val prov = provider.trim()
    if (prov.isNotEmpty() && raw.equals(prov, ignoreCase = true)) return ""
    val stripped = if (prov.isNotEmpty() && raw.startsWith(prov, ignoreCase = true)) {
        raw.substring(prov.length).trimStart(' ', '-', '·', '/')
    } else {
        raw
    }
    return stripped.trim()
}

private fun primaryWindowResetLabel(sub: ProviderSubscriptionState): String {
    var bestReset = ""
    var bestPct = 101
    for (win in sub.quotaWindows) {
        val label = win.resetLabel.trim()
        if (label.isEmpty() || label == "待刷新") continue
        if (win.remainingPercent < bestPct || bestReset.isEmpty()) {
            bestPct = win.remainingPercent
            bestReset = label
        }
    }
    return bestReset.ifEmpty { "实时窗口计量" }
}

internal fun buildHeroQuotaCardPresentation(
    quota: QuotaSnapshot,
    subscriptions: List<ProviderSubscriptionState>,
): HeroQuotaCardPresentation {
    val clampedPct = quota.remainingPercent.coerceIn(0, 100)
    val windowedSubs = subscriptions.filter { it.isEnabled && it.authenticated && it.hasQuotaWindow }
    val enabledReady = subscriptions.count { it.isEnabled && it.authenticated }

    if (windowedSubs.size >= 2) {
        return HeroQuotaCardPresentation(
            headerBadge = "订阅详情",
            remainingPercent = clampedPct,
            subtitle = "${windowedSubs.size} 项订阅均值",
            providerRows = windowedSubs.map { sub ->
                HeroQuotaProviderRow(
                    provider = sub.provider,
                    tierLabel = compactSubscriptionTier(sub.provider, sub.planLabel),
                    remainingPercent = sub.windowRemainingPercent.coerceIn(0, 100),
                )
            },
        )
    }

    if (windowedSubs.size == 1) {
        val single = windowedSubs.first()
        return HeroQuotaCardPresentation(
            headerBadge = single.planLabel.trim().ifEmpty { single.provider }.ifEmpty { "订阅详情" },
            remainingPercent = clampedPct,
            subtitle = primaryWindowResetLabel(single),
            providerRows = emptyList(),
        )
    }

    if (enabledReady > 0) {
        return HeroQuotaCardPresentation(
            headerBadge = "按需通道",
            remainingPercent = clampedPct,
            subtitle = "无固定时间窗上限",
            providerRows = emptyList(),
        )
    }

    if (subscriptions.isEmpty()) {
        val countdownParts = quota.resetCountdown.split("·").map { it.trim() }.filter { it.isNotEmpty() }
        val parsed = countdownParts.mapNotNull { part ->
            val m = LEGACY_PROVIDER_PCT_REGEX.matchEntire(part) ?: return@mapNotNull null
            val prov = m.groupValues[1].trim()
            val pct = m.groupValues[2].toIntOrNull()?.coerceIn(0, 100) ?: return@mapNotNull null
            prov to pct
        }
        if (parsed.size >= 2 && parsed.size == countdownParts.size) {
            val planParts = quota.planName.split("·").map { it.trim() }.filter { it.isNotEmpty() }
            val rows = parsed.mapIndexed { idx, (prov, pct) ->
                val tier = if (planParts.size == parsed.size) {
                    compactSubscriptionTier(prov, planParts[idx])
                } else {
                    ""
                }
                HeroQuotaProviderRow(provider = prov, tierLabel = tier, remainingPercent = pct)
            }
            return HeroQuotaCardPresentation(
                headerBadge = "订阅详情",
                remainingPercent = clampedPct,
                subtitle = "${rows.size} 项订阅均值",
                providerRows = rows,
            )
        }
    }

    val rawPlan = quota.planName.trim()
    val safeBadge = when {
        subscriptions.isNotEmpty() -> "去配置"
        rawPlan.isEmpty() || rawPlan.contains("·") -> "订阅详情"
        else -> rawPlan
    }
    val rawSubtitle = quota.resetCountdown.trim()
    val safeSubtitle = when {
        rawSubtitle.isEmpty() && subscriptions.isNotEmpty() -> "请先登录 CLI 或配置 API Key"
        else -> rawSubtitle
    }
    return HeroQuotaCardPresentation(
        headerBadge = safeBadge,
        remainingPercent = clampedPct,
        subtitle = safeSubtitle,
        providerRows = emptyList(),
    )
}
