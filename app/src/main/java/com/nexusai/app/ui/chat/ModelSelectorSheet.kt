package com.nexusai.app.ui.chat

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.SessionModelConfig
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover
import kotlin.math.roundToInt

/**
 * Computes each slot's width inside the provider bar so 1..4 providers fill the bar
 * evenly and >4 providers align cleanly to 4 visible columns per viewport width.
 */
internal fun computeProviderSlotWidthPx(
    innerTrackWidthPx: Int,
    providerCount: Int,
    maxVisibleSlots: Int = 4,
): Int {
    if (innerTrackWidthPx <= 0 || providerCount <= 0) return 0
    val visibleCols = providerCount.coerceIn(1, maxVisibleSlots.coerceAtLeast(1))
    return innerTrackWidthPx / visibleCols
}

/**
 * Anchored spring popover & reusable embedded selector card for choosing Model Provider,
 * Model, Reasoning Effort, Fast mode, and Permission.
 */
object ModelSelectorSheet {

    fun show(
        context: Context,
        anchorView: View,
        targetSessionId: String? = null,
        onDismiss: (() -> Unit)? = null,
    ) {
        val initCfg = AppStore.currentSessionModelConfig(targetSessionId)
        AnchoredPopover.show(
            context = context,
            anchorView = anchorView,
            preferredWidthDp = 316f,
            onDismiss = onDismiss,
        ) { _ ->
            buildCardInternal(
                context = context,
                initialConfig = initCfg,
                scrollable = true,
            ) { prov, mdl, eff, perm, fast ->
                AppStore.setActiveSessionModelConfig(
                    providerName = prov,
                    modelName = mdl,
                    effort = eff,
                    permission = perm,
                    fastMode = fast,
                    targetSessionId = targetSessionId,
                )
                AppStore.currentSessionModelConfig(targetSessionId)
            }
        }
    }

    fun showForConfig(
        context: Context,
        anchorView: View,
        initialConfig: SessionModelConfig,
        onDismiss: (() -> Unit)? = null,
        onConfigSelected: (
            providerName: String,
            modelName: String,
            effort: ReasoningEffort,
            permission: ModelPermission,
            fastMode: Boolean,
        ) -> SessionModelConfig,
    ) {
        AnchoredPopover.show(
            context = context,
            anchorView = anchorView,
            preferredWidthDp = 316f,
            onDismiss = onDismiss,
        ) { _ ->
            buildCardInternal(
                context = context,
                initialConfig = initialConfig,
                scrollable = true,
                onConfigSelected = onConfigSelected,
            )
        }
    }

    fun buildEmbeddedCard(
        context: Context,
        initialConfig: SessionModelConfig,
        onConfigSelected: (
            providerName: String,
            modelName: String,
            effort: ReasoningEffort,
            permission: ModelPermission,
            fastMode: Boolean,
        ) -> SessionModelConfig,
    ): View = buildCardInternal(
        context = context,
        initialConfig = initialConfig,
        scrollable = false,
        onConfigSelected = onConfigSelected,
    )

    /**
     * Session-style embedded card for selecting a Bot's background Scout model,
     * reasoning effort, execution permission, and Fast lane:
     * Permission segmented bar + Reasoning Effort & Fast row + Auto Fast toggle card
     * + Provider segmented bar (with monochrome logos) + Elevated model list card.
     */
    fun buildEmbeddedScoutCard(
        context: Context,
        currentScoutProvider: String,
        currentScoutModel: String,
        currentScoutEffort: ReasoningEffort,
        currentScoutPermission: ModelPermission,
        currentScoutFastMode: Boolean,
        fallbackProvider: String = "",
        onScoutConfigChanged: (
            providerName: String,
            modelName: String,
            effort: ReasoningEffort,
            permission: ModelPermission,
            fastMode: Boolean,
        ) -> Unit,
    ): View {
        val p = AppStore.palette
        val initialProviders = AppStore.configuredProvidersForSelector()
        var isAuto = currentScoutModel.isBlank()
        var chosenProvider = currentScoutProvider.trim()
        var chosenModel = currentScoutModel.trim()
        var chosenEffort = currentScoutEffort
        var chosenPermission = currentScoutPermission
        var chosenFastMode = currentScoutFastMode
        var activeTabProvider = when {
            chosenProvider.isNotEmpty() && chosenProvider in initialProviders -> chosenProvider
            chosenModel.isNotEmpty() -> AppStore.modelCatalog
                .firstOrNull { it.name == chosenModel }
                ?.provider
                ?.takeIf { it in initialProviders }
                ?: fallbackProvider.takeIf { it in initialProviders }
                ?: initialProviders.firstOrNull().orEmpty()
            fallbackProvider in initialProviders -> fallbackProvider
            else -> initialProviders.firstOrNull().orEmpty()
        }
        var savedProviderScrollX = 0

        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                p.bgSurface,
                context.dpF(20f),
                context.dp(0.5f).coerceAtLeast(1),
                p.borderStrong,
            )
            setPadding(context.dp(12f), context.dp(12f), context.dp(12f), context.dp(12f))
        }
        applySoftShadow(rootCard, 2f)

        fun emitChange() {
            onScoutConfigChanged(
                if (isAuto) "" else chosenProvider,
                if (isAuto) "" else chosenModel,
                chosenEffort,
                chosenPermission,
                chosenFastMode,
            )
        }

        fun rebuildScoutCard() {
            rootCard.removeAllViews()

            // 1. Execution Permission Segmented Bar (identical to session ModelSelectorSheet)
            val topPermissionTrack = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
            }
            ModelPermission.entries.forEach { perm ->
                val isSelected = perm == chosenPermission
                val pill = TextView(context).apply {
                    text = perm.label
                    textSize = 12.5f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = if (isSelected) fontMedium else fontRegular
                    gravity = Gravity.CENTER
                    setTextColor(if (isSelected) p.textPrimary else p.textMuted)
                    setPadding(context.dp(3f), context.dp(7.5f), context.dp(3f), context.dp(7.5f))
                    background = if (isSelected) roundedBg(p.segmentedActiveBg, context.dpF(9f)) else null
                    setOnClickListener {
                        HapticsEngine.selectionTick(it)
                        chosenPermission = perm
                        emitChange()
                        rebuildScoutCard()
                    }
                }
                topPermissionTrack.addView(
                    pill,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            rootCard.addView(
                topPermissionTrack,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = context.dp(10f)
                },
            )

            // 2. Reasoning Effort & Fast Toggle Row (identical to session ModelSelectorSheet)
            val currentOpt = if (isAuto) null else AppStore.modelOptionFor(chosenProvider, chosenModel)
            val supportedEfforts = if (isAuto) {
                listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH)
            } else {
                currentOpt?.supportedEfforts
                    ?: listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH)
            }
            val effortAndFastRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val effortTrack = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
            }
            if (supportedEfforts.isEmpty()) {
                effortTrack.addView(
                    TextView(context).apply {
                        text = L("内置自适应思考档位", "Built-in adaptive thinking")
                        textSize = 12.5f
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = fontMedium
                        gravity = Gravity.CENTER
                        setTextColor(p.textMuted)
                        setPadding(context.dp(8f), context.dp(7.5f), context.dp(8f), context.dp(7.5f))
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            } else {
                val effortProviderForLabel = if (isAuto) activeTabProvider else chosenProvider
                supportedEfforts.forEach { effort ->
                    val isSelected = effort == chosenEffort
                    val pill = TextView(context).apply {
                        text = effort.labelForProvider(effortProviderForLabel)
                        textSize = 12.5f
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = if (isSelected) fontMedium else fontRegular
                        gravity = Gravity.CENTER
                        setTextColor(if (isSelected) p.textPrimary else p.textMuted)
                        setPadding(context.dp(3f), context.dp(7.5f), context.dp(3f), context.dp(7.5f))
                        background = if (isSelected) roundedBg(p.segmentedActiveBg, context.dpF(9f)) else null
                        setOnClickListener {
                            HapticsEngine.thinkingEffortStep(it, effort)
                            chosenEffort = effort
                            emitChange()
                            rebuildScoutCard()
                        }
                    }
                    effortTrack.addView(
                        pill,
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                }
            }
            effortAndFastRow.addView(
                effortTrack,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )

            if (isAuto || currentOpt?.supportsFastMode == true) {
                val fastTrack = FrameLayout(context).apply {
                    setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                    background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
                }
                val fastPill = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(context.dp(8f), context.dp(7.5f), context.dp(9f), context.dp(7.5f))
                    background = if (chosenFastMode) {
                        roundedBg(
                            fillColor = p.segmentedActiveBg,
                            radiusPx = context.dpF(9f),
                            strokeWidthPx = context.dp(1f),
                            strokeColor = ColorUtils.setAlphaComponent(p.accent, 110),
                        )
                    } else {
                        null
                    }
                }
                fastPill.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(13f), context.dp(13f)).apply {
                            marginEnd = context.dp(3.5f)
                        }
                        setImageDrawable(
                            AppIconDrawable(
                                AppIcon.ZAP,
                                if (chosenFastMode) p.accent else p.textMuted,
                                context.dpF(1.85f),
                            ),
                        )
                    },
                )
                fastPill.addView(
                    TextView(context).apply {
                        text = "Fast"
                        textSize = 12.5f
                        isSingleLine = true
                        typeface = if (chosenFastMode) fontSemibold else fontRegular
                        setTextColor(if (chosenFastMode) p.accent else p.textMuted)
                    },
                )
                fastTrack.addView(
                    fastPill,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
                fastTrack.setOnClickListener {
                    chosenFastMode = !chosenFastMode
                    if (chosenFastMode) {
                        HapticsEngine.confirmAction(it)
                    } else {
                        HapticsEngine.selectionTick(it)
                    }
                    emitChange()
                    rebuildScoutCard()
                }
                effortAndFastRow.addView(
                    fastTrack,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = context.dp(6f)
                    },
                )
            }
            rootCard.addView(
                effortAndFastRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = context.dp(10f)
                },
            )

            // 3. Auto Fast (Recommended) card row
            val autoRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(12f), context.dp(10.5f), context.dp(12f), context.dp(10.5f))
                background = if (isAuto) {
                    roundedBg(
                        p.bgElevated,
                        context.dpF(14f),
                        context.dp(1f).coerceAtLeast(1),
                        p.accent,
                    )
                } else {
                    roundedBg(p.bgElevated, context.dpF(14f))
                }
                setOnClickListener {
                    HapticsEngine.confirmAction(it)
                    isAuto = true
                    chosenProvider = ""
                    chosenModel = ""
                    emitChange()
                    rebuildScoutCard()
                }
            }
            autoRow.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)).apply {
                        marginEnd = context.dp(10f)
                    }
                    setImageDrawable(
                        AppIconDrawable(
                            AppIcon.SPARKLE,
                            if (isAuto) p.accent else p.textMuted,
                            context.dpF(1.8f),
                        ),
                    )
                },
            )
            val autoTextCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            autoTextCol.addView(
                TextView(context).apply {
                    text = L("自动轻量（推荐）", "Auto Fast (Recommended)")
                    textSize = 14.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = if (isAuto) fontSemibold else fontMedium
                    setTextColor(p.textPrimary)
                },
            )
            autoTextCol.addView(
                TextView(context).apply {
                    text = L("自动优选最快轻量模型做侦察，最省 Token", "Automatically picks fastest lightweight model")
                    textSize = 11f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(1.5f) },
            )
            autoRow.addView(
                autoTextCol,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            if (isAuto) {
                autoRow.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)).apply {
                            marginStart = context.dp(8f)
                        }
                        setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.textPrimary, context.dpF(2.1f)))
                    },
                )
            }
            rootCard.addView(
                autoRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = context.dp(10f)
                },
            )

            // 4. Provider Segmented Bar (identical layout to session ModelSelectorSheet)
            val activeProviders = AppStore.configuredProvidersForSelector()
            if (activeProviders.isNotEmpty() && activeTabProvider !in activeProviders) {
                activeTabProvider = activeProviders.first()
            }
            val scrollableProviders = activeProviders.size > 4
            val providerTrack = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                if (!scrollableProviders) {
                    setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                    background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
                }
            }
            activeProviders.forEach { provider ->
                val isSelectedTab = provider == activeTabProvider
                val isProviderEnabled = AppStore.isProviderEnabled(provider)
                val tab = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    alpha = if (isProviderEnabled || isSelectedTab) 1f else 0.48f
                    setPadding(context.dp(2f), context.dp(6f), context.dp(2f), context.dp(6f))
                    background = if (isSelectedTab) roundedBg(p.segmentedActiveBg, context.dpF(9f)) else null
                    addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(context.dp(15f), context.dp(15f)).apply {
                                bottomMargin = context.dp(3f)
                            }
                            setImageDrawable(
                                ProviderLogoDrawable(
                                    provider = provider,
                                    monochromeColor = if (isSelectedTab) p.textPrimary else p.textMuted,
                                ),
                            )
                        },
                    )
                    addView(
                        TextView(context).apply {
                            text = provider
                            textSize = 12f
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                            typeface = if (isSelectedTab) fontMedium else fontRegular
                            gravity = Gravity.CENTER
                            setTextColor(if (isSelectedTab) p.textPrimary else p.textMuted)
                        },
                    )
                    setOnClickListener {
                        if (!isProviderEnabled) {
                            HapticsEngine.destructiveWarning(it)
                            Toast.makeText(
                                context,
                                L("「$provider」通道已停用，可在设置中重新启用", "\"$provider\" is disabled. Re-enable it in Settings"),
                                Toast.LENGTH_SHORT,
                            ).show()
                            return@setOnClickListener
                        }
                        HapticsEngine.selectionTick(it)
                        activeTabProvider = provider
                        rebuildScoutCard()
                    }
                }
                providerTrack.addView(
                    tab,
                    if (scrollableProviders) {
                        LinearLayout.LayoutParams(
                            context.dp(74f),
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    } else {
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    },
                )
            }
            if (scrollableProviders) {
                val hScroll = object : HorizontalScrollView(context) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val barWidthPx = MeasureSpec.getSize(widthMeasureSpec)
                        val innerW = (barWidthPx - paddingLeft - paddingRight).coerceAtLeast(0)
                        if (innerW > 0 && providerTrack.childCount > 0) {
                            val slotW = computeProviderSlotWidthPx(innerW, providerTrack.childCount, 4)
                            if (slotW > 0) {
                                for (i in 0 until providerTrack.childCount) {
                                    val child = providerTrack.getChildAt(i)
                                    val lp = child.layoutParams
                                    if (lp.width != slotW) {
                                        lp.width = slotW
                                        child.layoutParams = lp
                                    }
                                }
                            }
                        }
                        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    }
                }.apply {
                    isHorizontalScrollBarEnabled = false
                    isFillViewport = true
                    setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                    background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
                    setOnScrollChangeListener { _, scrollX, _, _, _ ->
                        savedProviderScrollX = scrollX
                    }
                    addView(
                        providerTrack,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                }
                val selectedIdx = activeProviders.indexOf(activeTabProvider).coerceAtLeast(0)
                hScroll.post {
                    if (savedProviderScrollX > 0) {
                        hScroll.scrollTo(savedProviderScrollX, 0)
                    } else if (selectedIdx >= 4) {
                        val child = providerTrack.getChildAt(selectedIdx)
                        if (child != null) {
                            val targetX = (child.right - (hScroll.width - hScroll.paddingLeft - hScroll.paddingRight)).coerceAtLeast(0)
                            savedProviderScrollX = targetX
                            hScroll.scrollTo(targetX, 0)
                        }
                    }
                }
                rootCard.addView(
                    hScroll,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = context.dp(10f)
                    },
                )
            } else if (activeProviders.isNotEmpty()) {
                rootCard.addView(
                    providerTrack,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = context.dp(10f)
                    },
                )
            }

            // 5. Models Card under Selected Provider (identical rows to session ModelSelectorSheet)
            val modelCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgElevated, context.dpF(14f))
            }
            val modelsForProvider = AppStore.modelCatalog.filter { it.provider == activeTabProvider }
            modelsForProvider.forEachIndexed { idx, opt ->
                val isSelected = !isAuto &&
                    opt.name == chosenModel &&
                    (chosenProvider.isBlank() || chosenProvider == opt.provider)
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(12f), context.dp(11.5f), context.dp(12f), context.dp(11.5f))
                    setOnClickListener {
                        HapticsEngine.confirmAction(it)
                        val prevProv = chosenProvider
                        val prevMdl = chosenModel
                        isAuto = false
                        chosenProvider = opt.provider
                        chosenModel = opt.name
                        chosenEffort = AppStore.resolveEffortForModelSwitch(
                            providerName = opt.provider,
                            modelName = opt.name,
                            fromProvider = prevProv,
                            fromModel = prevMdl,
                            currentEffort = chosenEffort,
                        )
                        chosenFastMode = chosenFastMode && opt.supportsFastMode
                        emitChange()
                        rebuildScoutCard()
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)).apply {
                            marginEnd = context.dp(10f)
                        }
                        setImageDrawable(ProviderLogoDrawable(opt.provider, p.textPrimary))
                    },
                )
                val nameCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                }
                nameCol.addView(
                    TextView(context).apply {
                        text = opt.name
                        textSize = 15f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = if (isSelected) fontSemibold else fontMedium
                        setTextColor(p.textPrimary)
                    },
                )
                nameCol.addView(
                    TextView(context).apply {
                        val tagStr = MiloL10n.localize(opt.tag)
                        val ctxStr = AppStore.formatTokenCount(opt.contextWindowTokens)
                        text = if (tagStr.isBlank()) ctxStr else "$tagStr · $ctxStr"
                        textSize = 11f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = context.dp(1.5f) },
                )
                row.addView(
                    nameCol,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (isSelected) {
                    row.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(context.dp(16f), context.dp(16f))
                            setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.textPrimary, context.dpF(2.1f)))
                        },
                    )
                }
                modelCard.addView(row)
                if (idx < modelsForProvider.lastIndex) {
                    modelCard.addView(makeDivider(context, p.border, startMarginDp = 12f))
                }
            }
            if (modelsForProvider.isNotEmpty()) {
                rootCard.addView(
                    modelCard,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
        }

        rebuildScoutCard()
        return rootCard
    }

    private fun buildCardInternal(
        context: Context,
        initialConfig: SessionModelConfig,
        scrollable: Boolean,
        onConfigSelected: (
            providerName: String,
            modelName: String,
            effort: ReasoningEffort,
            permission: ModelPermission,
            fastMode: Boolean,
        ) -> SessionModelConfig,
    ): View {
        val initialProviders = AppStore.configuredProvidersForSelector()
        var selectedProvider = initialConfig.providerName
        var selectedModel = initialConfig.modelName
        var selectedEffort = initialConfig.reasoningEffort
        var selectedPermission = initialConfig.permission
        var selectedFastMode = initialConfig.fastMode
        var savedProviderScrollX = 0
        if (initialProviders.isNotEmpty() && selectedProvider !in initialProviders) {
            selectedProvider = initialProviders.first()
            val firstOpt = AppStore.modelCatalog.firstOrNull { it.provider == selectedProvider }
            if (firstOpt != null) {
                selectedModel = firstOpt.name
                selectedEffort = AppStore.coerceEffortForModel(selectedProvider, selectedModel, selectedEffort)
                selectedFastMode = selectedFastMode && firstOpt.supportsFastMode
            }
        }

        val p = AppStore.palette
        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                p.bgSurface,
                context.dpF(if (scrollable) 22f else 20f),
                context.dp(0.5f).coerceAtLeast(1),
                p.borderStrong,
            )
            setPadding(0, context.dp(12f), 0, context.dp(12f))
        }
        applySoftShadow(rootCard, if (scrollable) 16f else 2f)

        val topPermissionTrack = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
            background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
        }
        rootCard.addView(
            topPermissionTrack,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = context.dp(12f)
                marginEnd = context.dp(12f)
                bottomMargin = context.dp(if (scrollable) 8f else 10f)
            },
        )

        val contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val scrollView: ScrollView?
        val scrollBarTrack: FrameLayout?
        val scrollBarThumb: View?

        if (scrollable) {
            val scroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                setPadding(context.dp(12f), 0, context.dp(12f), 0)
                clipToPadding = false
            }
            scroll.addView(
                contentCol,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            val track = FrameLayout(context).apply {
                background = roundedBg(p.segmentedTrackBg, context.dpF(2f))
                visibility = View.INVISIBLE
            }
            val thumb = View(context).apply {
                background = roundedBg(
                    ColorUtils.setAlphaComponent(p.textSecondary, if (p.isDark) 175 else 135),
                    context.dpF(2f),
                )
            }
            track.addView(
                thumb,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, context.dp(28f)),
            )
            val scrollFrame = FrameLayout(context)
            scrollFrame.addView(
                scroll,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
            scrollFrame.addView(
                track,
                FrameLayout.LayoutParams(
                    context.dp(3f),
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.END,
                ).apply {
                    marginEnd = context.dp(4.5f)
                    topMargin = context.dp(2f)
                    bottomMargin = context.dp(6f)
                },
            )
            rootCard.addView(
                scrollFrame,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
            )
            scrollView = scroll
            scrollBarTrack = track
            scrollBarThumb = thumb
        } else {
            contentCol.setPadding(context.dp(12f), 0, context.dp(12f), 0)
            rootCard.addView(
                contentCol,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            scrollView = null
            scrollBarTrack = null
            scrollBarThumb = null
        }

        fun updateScrollIndicator() {
            val scroll = scrollView ?: return
            val track = scrollBarTrack ?: return
            val thumb = scrollBarThumb ?: return
            val viewportH = scroll.height
            val contentH = contentCol.height
            val scrollRange = contentH - viewportH
            if (viewportH <= 0 || scrollRange <= context.dp(2f)) {
                track.visibility = View.INVISIBLE
                return
            }
            track.visibility = View.VISIBLE
            val trackH = track.height.let { if (it > 0) it else viewportH }
            val thumbH = ((viewportH.toFloat() / contentH.toFloat()) * trackH)
                .roundToInt()
                .coerceIn(context.dp(24f), (trackH - context.dp(10f)).coerceAtLeast(context.dp(16f)))
            val lp = thumb.layoutParams
            if (lp.height != thumbH) {
                lp.height = thumbH
                thumb.layoutParams = lp
            }
            val fraction = (scroll.scrollY.toFloat() / scrollRange.toFloat()).coerceIn(0f, 1f)
            thumb.translationY = fraction * (trackH - thumbH).coerceAtLeast(0)
        }

        if (scrollView != null) {
            scrollView.setOnScrollChangeListener { _, _, _, _, _ -> updateScrollIndicator() }
            scrollView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateScrollIndicator() }
            contentCol.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateScrollIndicator() }
        }

        fun applySelection() {
            val synced = onConfigSelected(
                selectedProvider,
                selectedModel,
                selectedEffort,
                selectedPermission,
                selectedFastMode,
            )
            selectedProvider = synced.providerName
            selectedModel = synced.modelName
            selectedEffort = synced.reasoningEffort
            selectedPermission = synced.permission
            selectedFastMode = synced.fastMode
        }

        fun rebuildHeaderPermissions() {
            topPermissionTrack.removeAllViews()
            ModelPermission.entries.forEach { perm ->
                val isSelected = perm == selectedPermission
                val pill = TextView(context).apply {
                    text = perm.label
                    textSize = if (scrollable) 12f else 12.5f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = if (isSelected) fontMedium else fontRegular
                    gravity = Gravity.CENTER
                    setTextColor(if (isSelected) p.textPrimary else p.textMuted)
                    setPadding(context.dp(3f), context.dp(if (scrollable) 6.5f else 7.5f), context.dp(3f), context.dp(if (scrollable) 6.5f else 7.5f))
                    background = if (isSelected) roundedBg(p.segmentedActiveBg, context.dpF(9f)) else null
                    setOnClickListener {
                        HapticsEngine.selectionTick(it)
                        selectedPermission = perm
                        applySelection()
                        rebuildHeaderPermissions()
                    }
                }
                topPermissionTrack.addView(
                    pill,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
        }

        fun rebuildBody() {
            val prevScrollY = scrollView?.scrollY ?: 0
            contentCol.removeAllViews()

            val currentOpt = AppStore.modelOptionFor(selectedProvider, selectedModel)

            // 1. Thinking Effort & Fast Toggle (directly below permission bar, above provider logos)
            val effortAndFastRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val effortTrack = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
            }
            val supportedEfforts = currentOpt?.supportedEfforts
                ?: listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH)
            if (supportedEfforts.isEmpty()) {
                val adaptiveLabel = TextView(context).apply {
                    text = L("内置自适应思考档位", "Built-in adaptive thinking")
                    textSize = if (scrollable) 12f else 12.5f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = fontMedium
                    gravity = Gravity.CENTER
                    setTextColor(p.textMuted)
                    setPadding(
                        context.dp(8f),
                        context.dp(if (scrollable) 6.5f else 7.5f),
                        context.dp(8f),
                        context.dp(if (scrollable) 6.5f else 7.5f),
                    )
                }
                effortTrack.addView(
                    adaptiveLabel,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            } else {
                supportedEfforts.forEach { effort ->
                    val isSelected = effort == selectedEffort
                    val pill = TextView(context).apply {
                        text = effort.labelForProvider(selectedProvider)
                        textSize = if (scrollable) 12f else 12.5f
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = if (isSelected) fontMedium else fontRegular
                        gravity = Gravity.CENTER
                        setTextColor(if (isSelected) p.textPrimary else p.textMuted)
                        setPadding(context.dp(3f), context.dp(if (scrollable) 6.5f else 7.5f), context.dp(3f), context.dp(if (scrollable) 6.5f else 7.5f))
                        background = if (isSelected) roundedBg(p.segmentedActiveBg, context.dpF(9f)) else null
                        setOnClickListener {
                            HapticsEngine.thinkingEffortStep(it, effort)
                            selectedEffort = effort
                            applySelection()
                            rebuildBody()
                        }
                    }
                    effortTrack.addView(
                        pill,
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                }
            }
            effortAndFastRow.addView(
                effortTrack,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )

            if (currentOpt?.supportsFastMode == true) {
                val fastTrack = FrameLayout(context).apply {
                    setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                    background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
                }
                val fastPill = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(context.dp(8f), context.dp(if (scrollable) 6.5f else 7.5f), context.dp(9f), context.dp(if (scrollable) 6.5f else 7.5f))
                    background = if (selectedFastMode) {
                        roundedBg(
                            fillColor = p.segmentedActiveBg,
                            radiusPx = context.dpF(9f),
                            strokeWidthPx = context.dp(1f),
                            strokeColor = ColorUtils.setAlphaComponent(p.accent, 110),
                        )
                    } else {
                        null
                    }
                }
                fastPill.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(13f), context.dp(13f)).apply {
                            marginEnd = context.dp(3.5f)
                        }
                        setImageDrawable(
                            AppIconDrawable(
                                AppIcon.ZAP,
                                if (selectedFastMode) p.accent else p.textMuted,
                                context.dpF(1.85f),
                            ),
                        )
                    },
                )
                fastPill.addView(
                    TextView(context).apply {
                        text = "Fast"
                        textSize = if (scrollable) 12f else 12.5f
                        isSingleLine = true
                        typeface = if (selectedFastMode) fontSemibold else fontRegular
                        setTextColor(if (selectedFastMode) p.accent else p.textMuted)
                    },
                )
                fastTrack.addView(
                    fastPill,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
                fastTrack.setOnClickListener {
                    selectedFastMode = !selectedFastMode
                    if (selectedFastMode) {
                        HapticsEngine.confirmAction(it)
                    } else {
                        HapticsEngine.selectionTick(it)
                    }
                    applySelection()
                    rebuildBody()
                }
                effortAndFastRow.addView(
                    fastTrack,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = context.dp(6f)
                    },
                )
            }
            contentCol.addView(
                effortAndFastRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = context.dp(10f)
                },
            )

            // 2. Provider Segmented Bar (configured providers only; 1..4 divide full track evenly, >4 scroll horizontally with 4 visible columns)
            val activeProviders = AppStore.configuredProvidersForSelector()
            if (activeProviders.isNotEmpty() && selectedProvider !in activeProviders) {
                selectedProvider = activeProviders.first()
                val firstOpt = AppStore.modelCatalog.firstOrNull { it.provider == selectedProvider }
                if (firstOpt != null) {
                    selectedModel = firstOpt.name
                    selectedEffort = AppStore.coerceEffortForModel(selectedProvider, selectedModel, selectedEffort)
                    selectedFastMode = selectedFastMode && firstOpt.supportsFastMode
                }
            }
            val scrollableProviders = activeProviders.size > 4
            val providerTrack = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                if (!scrollableProviders) {
                    setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                    background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
                }
            }
            activeProviders.forEach { provider ->
                val isSelected = provider == selectedProvider
                val isProviderEnabled = AppStore.isProviderEnabled(provider)
                val tab = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    alpha = if (isProviderEnabled || isSelected) 1f else 0.48f
                    setPadding(context.dp(2f), context.dp(6f), context.dp(2f), context.dp(6f))
                    background = if (isSelected) roundedBg(p.segmentedActiveBg, context.dpF(9f)) else null
                    addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(context.dp(15f), context.dp(15f)).apply {
                                bottomMargin = context.dp(3f)
                            }
                            setImageDrawable(
                                ProviderLogoDrawable(
                                    provider = provider,
                                    monochromeColor = if (isSelected) p.textPrimary else p.textMuted,
                                ),
                            )
                        },
                    )
                    addView(
                        TextView(context).apply {
                            text = provider
                            textSize = if (scrollable) 11f else 12f
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                            typeface = if (isSelected) fontMedium else fontRegular
                            gravity = Gravity.CENTER
                            setTextColor(if (isSelected) p.textPrimary else p.textMuted)
                        },
                    )
                    setOnClickListener {
                        if (!isProviderEnabled) {
                            HapticsEngine.destructiveWarning(it)
                            Toast.makeText(
                                context,
                                L("「$provider」通道已停用，可在设置中重新启用", "\"$provider\" is disabled. Re-enable it in Settings"),
                                Toast.LENGTH_SHORT,
                            ).show()
                            return@setOnClickListener
                        }
                        HapticsEngine.selectionTick(it)
                        val prevProvider = selectedProvider
                        val prevModel = selectedModel
                        selectedProvider = provider
                        val firstModel = AppStore.modelCatalog.firstOrNull { opt -> opt.provider == provider }
                        if (firstModel != null && (prevProvider != provider || AppStore.modelCatalog.none { opt -> opt.provider == provider && opt.name == selectedModel })) {
                            selectedModel = firstModel.name
                            selectedEffort = AppStore.resolveEffortForModelSwitch(
                                providerName = provider,
                                modelName = firstModel.name,
                                fromProvider = prevProvider,
                                fromModel = prevModel,
                                currentEffort = selectedEffort,
                            )
                            selectedFastMode = selectedFastMode && firstModel.supportsFastMode
                        }
                        applySelection()
                        rebuildBody()
                    }
                }
                providerTrack.addView(
                    tab,
                    if (scrollableProviders) {
                        LinearLayout.LayoutParams(
                            context.dp(74f),
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    } else {
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    },
                )
            }
            if (scrollableProviders) {
                val hScroll = object : HorizontalScrollView(context) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val barWidthPx = MeasureSpec.getSize(widthMeasureSpec)
                        val innerW = (barWidthPx - paddingLeft - paddingRight).coerceAtLeast(0)
                        if (innerW > 0 && providerTrack.childCount > 0) {
                            val slotW = computeProviderSlotWidthPx(innerW, providerTrack.childCount, 4)
                            if (slotW > 0) {
                                for (i in 0 until providerTrack.childCount) {
                                    val child = providerTrack.getChildAt(i)
                                    val lp = child.layoutParams
                                    if (lp.width != slotW) {
                                        lp.width = slotW
                                        child.layoutParams = lp
                                    }
                                }
                            }
                        }
                        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    }
                }.apply {
                    isHorizontalScrollBarEnabled = false
                    isFillViewport = true
                    setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                    background = roundedBg(p.segmentedTrackBg, context.dpF(12f))
                    setOnScrollChangeListener { _, scrollX, _, _, _ ->
                        savedProviderScrollX = scrollX
                    }
                    addView(
                        providerTrack,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                }
                val selectedIdx = activeProviders.indexOf(selectedProvider).coerceAtLeast(0)
                hScroll.post {
                    if (savedProviderScrollX > 0) {
                        hScroll.scrollTo(savedProviderScrollX, 0)
                    } else if (selectedIdx >= 4) {
                        val child = providerTrack.getChildAt(selectedIdx)
                        if (child != null) {
                            val targetX = (child.right - (hScroll.width - hScroll.paddingLeft - hScroll.paddingRight)).coerceAtLeast(0)
                            savedProviderScrollX = targetX
                            hScroll.scrollTo(targetX, 0)
                        }
                    }
                }
                contentCol.addView(
                    hScroll,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = context.dp(10f)
                    },
                )
            } else {
                contentCol.addView(
                    providerTrack,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = context.dp(10f)
                    },
                )
            }

            // 3. Models under selected provider
            val modelCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgElevated, context.dpF(14f))
            }
            val modelsForProvider = AppStore.modelCatalog.filter { it.provider == selectedProvider }
            modelsForProvider.forEachIndexed { idx, opt ->
                val isSelected = opt.name == selectedModel
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(12f), context.dp(if (scrollable) 9.5f else 11.5f), context.dp(12f), context.dp(if (scrollable) 9.5f else 11.5f))
                    setOnClickListener {
                        HapticsEngine.confirmAction(it)
                        val prevProvider = selectedProvider
                        val prevModel = selectedModel
                        selectedModel = opt.name
                        selectedEffort = AppStore.resolveEffortForModelSwitch(
                            providerName = selectedProvider,
                            modelName = opt.name,
                            fromProvider = prevProvider,
                            fromModel = prevModel,
                            currentEffort = selectedEffort,
                        )
                        selectedFastMode = selectedFastMode && opt.supportsFastMode
                        applySelection()
                        rebuildBody()
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)).apply {
                            marginEnd = context.dp(10f)
                        }
                        setImageDrawable(ProviderLogoDrawable(opt.provider, p.textPrimary))
                    },
                )
                val nameCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                }
                nameCol.addView(
                    TextView(context).apply {
                        text = opt.name
                        textSize = if (scrollable) 14f else 15f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = if (isSelected) fontSemibold else fontMedium
                        setTextColor(p.textPrimary)
                    },
                )
                nameCol.addView(
                    TextView(context).apply {
                        text = "${MiloL10n.localize(opt.tag)} · ${AppStore.formatTokenCount(opt.contextWindowTokens)}"
                        textSize = 11f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = context.dp(1.5f) },
                )
                row.addView(
                    nameCol,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (isSelected) {
                    row.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(context.dp(16f), context.dp(16f))
                            setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.textPrimary, context.dpF(2.1f)))
                        },
                    )
                }
                modelCard.addView(row)
                if (idx < modelsForProvider.lastIndex) {
                    modelCard.addView(makeDivider(context, p.border, startMarginDp = 12f))
                }
            }
            contentCol.addView(
                modelCard,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            if (scrollView != null) {
                if (prevScrollY > 0) {
                    scrollView.post {
                        scrollView.scrollTo(0, prevScrollY)
                        updateScrollIndicator()
                    }
                } else {
                    scrollView.post { updateScrollIndicator() }
                }
            }
        }

        rebuildHeaderPermissions()
        rebuildBody()
        return rootCard
    }
}
