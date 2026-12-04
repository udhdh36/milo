package com.nexusai.app.ui.chat

import android.content.ClipboardManager
import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.HostOsLogoDrawable
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.AppLanguage
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.ChatFontScale
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.model.MiniProgramScheme
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.PinnableKind
import com.nexusai.app.model.PinnableTile
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.UserBubblePreset
import com.nexusai.app.model.WorktreeLocationMode
import com.nexusai.app.model.WorkspaceIsolationMode
import com.nexusai.app.model.bubbleNeedsContrastOutline
import com.nexusai.app.model.computeBubbleRelativeLuminance
import com.nexusai.app.model.formatBubbleHexColor
import com.nexusai.app.MainActivity
import com.nexusai.app.runtime.MiloHostDiscovery
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.runtime.NearbyHostCandidate
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog
import com.nexusai.app.ui.components.QuotaDisplayFormatter
import com.nexusai.app.ui.components.QuotaWindowBarView
import java.util.EnumMap

/**
 * Multi-level native Settings suite (Level-1 clean directory -> Level-2 category pages ->
 * Level-3 detail pickers) tailored for a mobile passthrough client of personal host CLI subscriptions.
 */
class SettingsView(context: Context) : FrameLayout(context) {

    private var topSafeInsetPx = 0
    private var lastNavBottom = 0
    private var currentRoute: SettingsRoute = SettingsRoute.ROOT
    private val savedScrollByRoute = EnumMap<SettingsRoute, Int>(SettingsRoute::class.java)
    private var nearbyHosts: List<NearbyHostCandidate> = emptyList()
    private var isScanningNearby = false
    private var lastNearbyScanAtMs = 0L
    private var advancedConnectionExpanded = false

    private val scrollView = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
    }

    private val listCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(68f), dp(16f), dp(40f))
    }

    init {
        scrollView.addView(
            listCol,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        addView(scrollView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bindRoute(SettingsRoute.ROOT, resetScroll = true)
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            updateBottomPadding(lastNavBottom)
        }
    }

    fun updateBottomPadding(bottomPx: Int) {
        lastNavBottom = bottomPx
        val safeTop = topSafeInsetPx + dp(68f)
        val safeBottom = bottomPx.coerceAtLeast(dp(36f))
        if (listCol.paddingTop != safeTop || listCol.paddingBottom != safeBottom) {
            listCol.setPadding(dp(16f), safeTop, dp(16f), safeBottom)
        }
    }

    fun refresh() {
        bindRoute(currentRoute, resetScroll = false)
    }

    fun bindRoute(route: SettingsRoute, resetScroll: Boolean = false) {
        if (currentRoute != route) {
            savedScrollByRoute[currentRoute] = scrollView.scrollY
            currentRoute = route
            if (route == SettingsRoute.HOSTS) {
                triggerNearbyHostScan(force = false)
            }
        } else {
            savedScrollByRoute[route] = if (resetScroll) 0 else scrollView.scrollY
        }
        rebuildContent()
        val targetY = if (resetScroll) 0 else (savedScrollByRoute[route] ?: 0)
        savedScrollByRoute[route] = targetY
        scrollView.scrollTo(0, targetY)
        if (targetY > 0) {
            scrollView.post { scrollView.scrollTo(0, targetY) }
        }
    }

    private fun triggerNearbyHostScan(force: Boolean) {
        val now = System.currentTimeMillis()
        if (isScanningNearby) return
        if (!force && now - lastNearbyScanAtMs < 5_000L && nearbyHosts.isNotEmpty()) return
        isScanningNearby = true
        lastNearbyScanAtMs = now
        Thread {
            val found = runCatching { MiloHostDiscovery.scanNearbyHosts(timeoutMs = 700) }
                .getOrDefault(emptyList())
            post {
                isScanningNearby = false
                nearbyHosts = found
                if (currentRoute == SettingsRoute.HOSTS) {
                    rebuildContent()
                }
            }
        }.start()
    }

    private fun friendlyMobileTransportLabel(): String {
        if (com.nexusai.app.runtime.MiloSshTunnelManager.isConnected &&
            AppStore.activeTransportLabel.contains("SSH", ignoreCase = true)
        ) {
            return "SSH"
        }
        val raw = AppStore.activeTransportLabel.trim()
        if (raw.isEmpty()) return ""
        return when {
            raw.contains("SSH", ignoreCase = true) -> "SSH"
            raw.contains("USB", ignoreCase = true) -> "USB"
            raw.contains("局域网") || raw.contains("LAN", ignoreCase = true) || raw.contains("Wi-Fi", ignoreCase = true) -> "Wi-Fi"
            else -> L("远程", "Remote")
        }
    }

    private var cachedClipboardOffer: Pair<String, com.nexusai.app.runtime.ParsedPairingOffer>? = null
    private var clipboardCheckedInHostsVisit: Boolean = false

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            clipboardCheckedInHostsVisit = false
        }
    }

    private fun readClipboardPairingOffer(): Pair<String, com.nexusai.app.runtime.ParsedPairingOffer>? {
        if (clipboardCheckedInHostsVisit) return cachedClipboardOffer
        clipboardCheckedInHostsVisit = true
        val cm = runCatching { context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager }.getOrNull()
        if (cm?.hasPrimaryClip() != true) {
            cachedClipboardOffer = null
            return null
        }
        val desc = cm.primaryClipDescription
        if (desc != null && !desc.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_PLAIN) && !desc.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_HTML)) {
            cachedClipboardOffer = null
            return null
        }
        val clip = runCatching { cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty() }
            .getOrDefault("")
        if (clip.isEmpty() || !MiloOfferCodec.isOfferInput(clip)) {
            cachedClipboardOffer = null
            return null
        }
        val parsed = MiloOfferCodec.parsePairingOffer(clip, rejectExpired = true)
        cachedClipboardOffer = if (parsed != null) clip to parsed else null
        return cachedClipboardOffer
    }

    private fun connectOfferOrEndpoint(raw: String) {
        val clean = raw.trim()
        if (clean.isEmpty()) return
        MiloToast.show(context, L("正在连接…", "Connecting…"))
        AppStore.connectHostOrOffer(
            hostOrUrl = clean,
            onPendingApproval = { hostName ->
                MiloToast.show(context, L("请在电脑「$hostName」上点「允许」", "Click \"Allow\" on \"$hostName\""))
            },
        ) { _, msg ->
            MiloToast.show(context, msg)
        }
    }

    private fun openManualAddressDialog(initialEndpoint: String = "") {
        MonochromeDialog.showManualAddressDialog(
            context = context,
            initialEndpoint = initialEndpoint,
        ) { endpoint ->
            connectOfferOrEndpoint(endpoint)
        }
    }

    private fun launchQrScannerAndConnect() {
        MainActivity.launchQrScanner { scanned ->
            connectOfferOrEndpoint(scanned)
        }
    }

    private fun rebuildContent() {
        val p = AppStore.palette
        setBackgroundColor(p.bgChat)
        listCol.removeAllViews()

        fun addSectionTitle(sectionTitle: String, topDp: Float = 16f) {
            listCol.addView(
                TextView(context).apply {
                    text = sectionTitle
                    textSize = 12f
                    typeface = fontSemibold
                    setTextColor(p.textMuted)
                    setPadding(dp(6f), dp(topDp), dp(6f), dp(7f))
                },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        }

        fun addSectionFooter(caption: String) {
            listCol.addView(
                TextView(context).apply {
                    text = caption
                    textSize = 12f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    setLineSpacing(dpF(3f), 1f)
                    setPadding(dp(6f), dp(8f), dp(6f), dp(2f))
                },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        }

        fun makeCard(): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                fillColor = p.bgSurface,
                radiusPx = dpF(18f),
                strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
        }

        fun addNavRow(
            card: LinearLayout,
            icon: AppIcon,
            rowTitle: String,
            valueLabel: String? = null,
            rowSubtitle: String? = null,
            showDividerAbove: Boolean = false,
            onClick: () -> Unit,
        ) {
            if (showDividerAbove) {
                card.addView(makeDivider(context, p.border, startMarginDp = 56f))
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    onClick()
                }
            }
            val iconTile = FrameLayout(context).apply {
                background = roundedBg(
                    fillColor = p.bgElevated,
                    radiusPx = dpF(8.5f),
                    strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                    strokeColor = p.border,
                )
                addView(
                    ImageView(context).apply {
                        layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(icon, p.textPrimary, dpF(1.8f)))
                    },
                )
            }
            row.addView(
                iconTile,
                LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(12f) },
            )
            val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(
                TextView(context).apply {
                    text = rowTitle
                    textSize = 15f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            if (!rowSubtitle.isNullOrBlank()) {
                textCol.addView(
                    TextView(context).apply {
                        text = rowSubtitle
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(2f)
                    },
                )
            }
            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (!valueLabel.isNullOrBlank()) {
                row.addView(
                    TextView(context).apply {
                        text = valueLabel
                        textSize = 13f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                        maxLines = 1
                        maxWidth = dp(148f)
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(8f), 0, dp(4f), 0)
                    },
                )
            }
            row.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f))
                    setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.9f)))
                },
            )
            card.addView(row)
        }

        fun addOptionCheckRow(
            card: LinearLayout,
            rowTitle: String,
            rowSubtitle: String? = null,
            selected: Boolean,
            providerLogo: String? = null,
            osLogo: HostOsKind? = null,
            rightBadge: String? = null,
            showDividerAbove: Boolean = false,
            onSelect: () -> Unit,
        ) {
            val hasLogoBadge = providerLogo != null || osLogo != null
            if (showDividerAbove) {
                card.addView(
                    makeDivider(
                        context,
                        p.border,
                        startMarginDp = if (hasLogoBadge) 55f else 14f,
                    ),
                )
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                setOnClickListener {
                    HapticsEngine.confirmAction(it)
                    onSelect()
                }
            }
            if (hasLogoBadge) {
                val logoBox = FrameLayout(context).apply {
                    background = roundedBg(
                        fillColor = p.bgElevated,
                        radiusPx = dpF(8.5f),
                        strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                        strokeColor = p.border,
                    )
                    addView(
                        ImageView(context).apply {
                            layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
                            setImageDrawable(
                                if (osLogo != null) {
                                    HostOsLogoDrawable(
                                        osLogo,
                                        if (selected) p.accent else p.textPrimary,
                                    )
                                } else {
                                    ProviderLogoDrawable(providerLogo!!, p.textPrimary)
                                },
                            )
                        },
                    )
                }
                row.addView(
                    logoBox,
                    LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(11f) },
                )
            }
            val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(
                TextView(context).apply {
                    text = rowTitle
                    textSize = 14.5f
                    typeface = if (selected) fontSemibold else fontMedium
                    setTextColor(p.textPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            if (!rowSubtitle.isNullOrBlank()) {
                textCol.addView(
                    TextView(context).apply {
                        text = rowSubtitle
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                        setLineSpacing(dpF(2f), 1f)
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(2f)
                    },
                )
            }
            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (!rightBadge.isNullOrBlank()) {
                row.addView(
                    TextView(context).apply {
                        text = rightBadge
                        textSize = 11f
                        typeface = fontMedium
                        setTextColor(if (selected) p.accent else p.textMuted)
                        background = roundedBg(
                            if (selected) ColorUtils.setAlphaComponent(p.accent, if (p.isDark) 34 else 20) else p.bgElevated,
                            dpF(7f),
                        )
                        setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = dp(8f)
                        marginEnd = dp(8f)
                    },
                )
            }
            if (selected) {
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(4f) }
                        setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.accent, dpF(2.15f)))
                    },
                )
            } else {
                row.addView(
                    View(context),
                    LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(4f) },
                )
            }
            card.addView(row)
        }

        fun addSwitchRow(
            card: LinearLayout,
            rowTitle: String,
            rowSubtitle: String? = null,
            checked: Boolean,
            showDividerAbove: Boolean = false,
            onToggle: (Boolean) -> Unit,
        ) {
            if (showDividerAbove) {
                card.addView(makeDivider(context, p.border, startMarginDp = 14f))
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                setOnClickListener {
                    val next = !checked
                    onToggle(next)
                    if (AppStore.hapticsEnabled) {
                        if (next) HapticsEngine.confirmAction(it) else HapticsEngine.selectionTick(it)
                    }
                }
            }
            val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(
                TextView(context).apply {
                    text = rowTitle
                    textSize = 14.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                },
            )
            if (!rowSubtitle.isNullOrBlank()) {
                textCol.addView(
                    TextView(context).apply {
                        text = rowSubtitle
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                        setLineSpacing(dpF(2f), 1f)
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(2f)
                    },
                )
            }
            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(buildTogglePill(checked))
            card.addView(row)
        }

        fun <T> addSegmentedRow(
            card: LinearLayout,
            blockTitle: String,
            items: List<Pair<T, String>>,
            selected: T,
            showDividerAbove: Boolean = false,
            onSelect: (T) -> Unit,
        ) {
            if (showDividerAbove) {
                card.addView(makeDivider(context, p.border, startMarginDp = 14f))
            }
            val wrap = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14f), dp(12f), dp(14f), dp(13f))
            }
            wrap.addView(
                TextView(context).apply {
                    text = blockTitle
                    textSize = 14.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(9f)
                },
            )
            val track = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
                background = roundedBg(p.segmentedTrackBg, dpF(11f))
            }
            items.forEach { (value, label) ->
                val isSelected = value == selected
                val pill = TextView(context).apply {
                    text = label
                    textSize = 12.5f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = if (isSelected) fontSemibold else fontRegular
                    gravity = Gravity.CENTER
                    setTextColor(if (isSelected) p.textPrimary else p.textMuted)
                    setPadding(dp(4f), dp(7f), dp(4f), dp(7f))
                    background = if (isSelected) roundedBg(p.segmentedActiveBg, dpF(8.5f)) else null
                    setOnClickListener {
                        HapticsEngine.selectionTick(it)
                        onSelect(value)
                    }
                }
                track.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            wrap.addView(track, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            card.addView(wrap)
        }

        fun addInfoRow(
            card: LinearLayout,
            keyLabel: String,
            valLabel: String,
            showDividerAbove: Boolean = false,
        ) {
            if (showDividerAbove) {
                card.addView(makeDivider(context, p.border, startMarginDp = 14f))
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14f), dp(12.5f), dp(14f), dp(12.5f))
            }
            row.addView(
                TextView(context).apply {
                    text = keyLabel
                    textSize = 14.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            row.addView(
                TextView(context).apply {
                    text = valLabel
                    textSize = 13f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            card.addView(row)
        }

        val activeHost = AppStore.connectedDevices.firstOrNull { it.isCurrent } ?: AppStore.connectedDevices.firstOrNull()

        when (currentRoute) {
            SettingsRoute.ROOT -> {
                addSectionTitle(L("通用与体验", "General"), topDp = 4f)
                val generalCard = makeCard()
                addNavRow(
                    card = generalCard,
                    icon = AppIcon.GLOBE,
                    rowTitle = L("语言", "Language"),
                    valueLabel = AppStore.appLanguage.label,
                ) { AppStore.openSettingsRoute(SettingsRoute.LANGUAGE) }
                addNavRow(
                    card = generalCard,
                    icon = AppIcon.THEME_TOGGLE,
                    rowTitle = L("外观与排版", "Appearance & Typography"),
                    valueLabel = AppStore.themeMode.label,
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.APPEARANCE) }
                addNavRow(
                    card = generalCard,
                    icon = AppIcon.ZAP,
                    rowTitle = L("通知与后台连接", "Notifications & Background"),
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.NOTIFICATIONS) }
                addNavRow(
                    card = generalCard,
                    icon = AppIcon.PANEL,
                    rowTitle = L("触感与功能入口", "Haptics & Shortcuts"),
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.INTERACTION) }
                listCol.addView(generalCard)

                addSectionTitle(L("代理与工作区", "Agents & Workspace"))
                val agentCard = makeCard()
                addNavRow(
                    card = agentCard,
                    icon = AppIcon.DEVICES,
                    rowTitle = L("连接电脑", "Connect Computer"),
                    valueLabel = if (AppStore.isRemoteConnected) (activeHost?.name ?: L("已连接", "Connected")) else L("未连接", "Disconnected"),
                ) { AppStore.openSettingsRoute(SettingsRoute.HOSTS) }
                addNavRow(
                    card = agentCard,
                    icon = AppIcon.USAGE,
                    rowTitle = L("提供商与用量", "Providers & Usage"),
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.SUBSCRIPTIONS) }
                addNavRow(
                    card = agentCard,
                    icon = AppIcon.FOLDER,
                    rowTitle = L("项目管理", "Projects"),
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.PROJECT_MANAGEMENT) }
                addNavRow(
                    card = agentCard,
                    icon = AppIcon.SPARKLE,
                    rowTitle = L("默认模型与执行偏好", "Models & Execution"),
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.EXECUTION) }
                listCol.addView(agentCard)

                addSectionTitle(L("数据与关于", "Data & About"))
                val aboutCard = makeCard()
                addNavRow(
                    card = aboutCard,
                    icon = AppIcon.ARCHIVE,
                    rowTitle = L("数据、归档与缓存", "Data, Archive & Cache"),
                ) { AppStore.openSettingsRoute(SettingsRoute.DATA_STORAGE) }
                addNavRow(
                    card = aboutCard,
                    icon = AppIcon.CODE,
                    rowTitle = L("关于 Milo", "About Milo"),
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.ABOUT) }
                listCol.addView(aboutCard)
            }

            SettingsRoute.LANGUAGE -> {
                addSectionTitle(L("界面语言", "Interface Language"), topDp = 4f)
                val langCard = makeCard()
                AppLanguage.entries.forEachIndexed { idx, lang ->
                    val badge = if (lang == AppLanguage.SYSTEM && AppStore.appLanguage == AppLanguage.SYSTEM) {
                        L("当前：${AppStore.effectiveLanguage.displayName}", "Active: ${AppStore.effectiveLanguage.displayName}")
                    } else {
                        null
                    }
                    addOptionCheckRow(
                        card = langCard,
                        rowTitle = lang.label,
                        selected = lang == AppStore.appLanguage,
                        rightBadge = badge,
                        showDividerAbove = idx > 0,
                    ) {
                        if (lang == AppLanguage.SYSTEM) {
                            val sysLocale = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                                !context.resources.configuration.locales.isEmpty
                            ) {
                                context.resources.configuration.locales.get(0)
                            } else {
                                java.util.Locale.getDefault()
                            }
                            AppStore.syncSystemLanguage(sysLocale)
                        }
                        AppStore.setAppLanguage(lang)
                    }
                }
                listCol.addView(langCard)
                addSectionFooter(
                    L(
                        "切换语言后全界面与通知提示会即时生效，同时自动同步给已连接的宿主机守护进程。",
                        "Changes apply immediately across the app and notifications, and sync with your connected host daemon.",
                    ),
                )
            }

            SettingsRoute.HOSTS -> {
                fun makeActionButton(
                    label: String,
                    icon: AppIcon?,
                    primary: Boolean,
                    desc: String,
                    onClick: () -> Unit,
                ): LinearLayout = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    contentDescription = desc
                    minimumHeight = dp(46f)
                    background = roundedBg(
                        fillColor = if (primary) p.accent else p.bgElevated,
                        radiusPx = dpF(12f),
                        strokeWidthPx = if (primary) 0 else dp(0.5f).coerceAtLeast(1),
                        strokeColor = p.border,
                    )
                    setPadding(dp(8f), dp(11f), dp(8f), dp(11f))
                    setOnClickListener {
                        HapticsEngine.selectionTick(it)
                        onClick()
                    }
                    val ink = if (primary) p.onAccent else p.textPrimary
                    if (icon != null) {
                        addView(
                            ImageView(context).apply {
                                layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(7f) }
                                setImageDrawable(AppIconDrawable(icon, ink, dpF(1.9f)))
                            },
                        )
                    }
                    addView(
                        TextView(context).apply {
                            text = label
                            textSize = 14f
                            typeface = fontSemibold
                            setTextColor(ink)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                }

                // 1. Connection status and actions
                val heroCard = makeCard()
                val isConnected = activeHost != null && AppStore.isRemoteConnected
                val statusRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16f), dp(15f), dp(16f), dp(14f))
                }
                val iconTile = FrameLayout(context).apply {
                    background = roundedBg(
                        fillColor = p.bgElevated,
                        radiusPx = dpF(11f),
                        strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                        strokeColor = p.border,
                    )
                    addView(
                        ImageView(context).apply {
                            layoutParams = FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER)
                            setImageDrawable(
                                if (isConnected) {
                                    HostOsLogoDrawable(activeHost!!.osKind, p.accent)
                                } else {
                                    AppIconDrawable(AppIcon.DEVICES, p.textSecondary, dpF(1.85f))
                                },
                            )
                        },
                    )
                }
                statusRow.addView(iconTile, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginEnd = dp(12f) })

                val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                infoCol.addView(
                    TextView(context).apply {
                        text = if (isConnected) activeHost!!.name else L("未连接电脑", "No Computer Connected")
                        textSize = 16f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
                val transportShort = if (isConnected) friendlyMobileTransportLabel() else ""
                val statusMetaRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                statusMetaRow.addView(
                    View(context).apply {
                        background = roundedBg(
                            if (isConnected) 0xFF10B981.toInt() else p.textMuted,
                            dpF(4f),
                        )
                    },
                    LinearLayout.LayoutParams(dp(7f), dp(7f)).apply { marginEnd = dp(6f) },
                )
                statusMetaRow.addView(
                    TextView(context).apply {
                        text = when {
                            isConnected && transportShort.isNotEmpty() -> L("已连接 · $transportShort", "Connected · $transportShort")
                            isConnected -> L("已连接", "Connected")
                            else -> L("未连接", "Disconnected")
                        }
                        textSize = 12.5f
                        typeface = fontRegular
                        setTextColor(p.textSecondary)
                    },
                )
                infoCol.addView(
                    statusMetaRow,
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(3f)
                    },
                )
                statusRow.addView(infoCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                heroCard.addView(statusRow)

                heroCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                val actionsRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
                }
                actionsRow.addView(
                    makeActionButton(L("扫码", "Scan QR"), AppIcon.CAMERA, primary = true, desc = L("扫码连接电脑", "Scan QR to pair computer")) {
                        launchQrScannerAndConnect()
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
                )
                actionsRow.addView(
                    makeActionButton(L("输地址", "Address"), null, primary = false, desc = L("手动输入电脑地址连接", "Enter host address manually")) {
                        openManualAddressDialog()
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
                )
                actionsRow.addView(
                    makeActionButton(L("SSH 登录", "SSH"), null, primary = false, desc = L("SSH 登录", "SSH Tunnel Login")) {
                        MonochromeDialog.showSshTunnelDialog(context) {
                            if (currentRoute == SettingsRoute.HOSTS) rebuildContent()
                        }
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                heroCard.addView(actionsRow)
                listCol.addView(heroCard)

                // 2. Smart Clipboard Banner (shown ONLY when clipboard holds a valid link)
                val clipOffer = readClipboardPairingOffer()
                if (clipOffer != null) {
                    val (clipRaw, parsedOffer) = clipOffer
                    val clipCard = makeCard()
                    val clipRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14f), dp(11f), dp(12f), dp(11f))
                    }
                    clipRow.addView(
                        View(context).apply { background = roundedBg(0xFF10B981.toInt(), dpF(4f)) },
                        LinearLayout.LayoutParams(dp(7f), dp(7f)).apply { marginEnd = dp(9f) },
                    )
                    clipRow.addView(
                        TextView(context).apply {
                            text = L("发现「${parsedOffer.name}」", "Found \"${parsedOffer.name}\"")
                            textSize = 14f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                    )
                    clipRow.addView(
                        TextView(context).apply {
                            text = L("一键连接", "Connect")
                            textSize = 12.5f
                            typeface = fontSemibold
                            setTextColor(p.onAccent)
                            background = roundedBg(p.accent, dpF(9f))
                            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
                            setOnClickListener {
                                HapticsEngine.confirmAction(it)
                                connectOfferOrEndpoint(clipRaw)
                            }
                        },
                    )
                    clipCard.addView(clipRow)
                    listCol.addView(
                        clipCard,
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(12f)
                        },
                    )
                }

                // 3. Nearby Computers (ALWAYS shown in every network so layout stays consistent)
                val nearbyHead = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(6f), dp(16f), dp(4f), dp(6f))
                }
                nearbyHead.addView(
                    TextView(context).apply {
                        text = L("附近电脑", "Nearby Computers")
                        textSize = 12f
                        typeface = fontSemibold
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                nearbyHead.addView(
                    TextView(context).apply {
                        text = if (isScanningNearby) L("搜索中…", "Scanning…") else L("刷新", "Refresh")
                        textSize = 12f
                        typeface = fontMedium
                        setTextColor(if (isScanningNearby) p.textMuted else p.accent)
                        contentDescription = L("刷新附近电脑", "Refresh nearby computers")
                        setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
                        setOnClickListener {
                            HapticsEngine.selectionTick(it)
                            triggerNearbyHostScan(force = true)
                            rebuildContent()
                        }
                    },
                )
                listCol.addView(nearbyHead)

                val nearbyCard = makeCard()
                if (nearbyHosts.isEmpty()) {
                    nearbyCard.addView(
                        TextView(context).apply {
                            text = if (isScanningNearby) L("正在搜索附近电脑…", "Searching nearby computers…") else L("暂未发现同 Wi-Fi 电脑", "No computers found on this Wi-Fi")
                            textSize = 13.5f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
                        },
                    )
                } else {
                    nearbyHosts.forEachIndexed { idx, host ->
                        if (idx > 0) {
                            nearbyCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
                        }
                        val row = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(14f), dp(12f), dp(12f), dp(12f))
                            setOnClickListener {
                                HapticsEngine.selectionTick(it)
                                connectOfferOrEndpoint(host.wsUrl)
                            }
                        }
                        val iconBox = FrameLayout(context).apply {
                            background = roundedBg(p.bgElevated, dpF(8.5f), dp(0.5f).coerceAtLeast(1), p.border)
                            addView(
                                ImageView(context).apply {
                                    layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
                                    setImageDrawable(HostOsLogoDrawable(host.osKind, p.textPrimary))
                                },
                            )
                        }
                        row.addView(iconBox, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { marginEnd = dp(11f) })
                        val tCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                        tCol.addView(
                            TextView(context).apply {
                                text = host.name
                                textSize = 14.5f
                                typeface = fontMedium
                                setTextColor(p.textPrimary)
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            },
                        )
                        val wifiSub = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        wifiSub.addView(
                            View(context).apply { background = roundedBg(0xFF10B981.toInt(), dpF(3.5f)) },
                            LinearLayout.LayoutParams(dp(6f), dp(6f)).apply { marginEnd = dp(5f) },
                        )
                        wifiSub.addView(
                            TextView(context).apply {
                                text = "Wi-Fi"
                                textSize = 12f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                        tCol.addView(
                            wifiSub,
                            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                topMargin = dp(2f)
                            },
                        )
                        row.addView(tCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                        row.addView(
                            TextView(context).apply {
                                text = L("连接", "Connect")
                                textSize = 12.5f
                                typeface = fontSemibold
                                setTextColor(p.textPrimary)
                                background = roundedBg(p.bgElevated, dpF(9f), dp(0.5f).coerceAtLeast(1), p.border)
                                setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
                            },
                        )
                        nearbyCard.addView(row)
                    }
                }
                listCol.addView(nearbyCard)

                // 4. Saved Computers (ALWAYS shown consistently when any host is saved)
                if (AppStore.connectedDevices.isNotEmpty()) {
                    addSectionTitle(L("我的电脑", "My Computers"))
                    val hostsCard = makeCard()
                    val sw = AppStore.hostSwitchProgress
                    AppStore.connectedDevices.forEachIndexed { idx, dev ->
                        val isWarm = !dev.isCurrent && com.nexusai.app.runtime.MiloRemoteClient.isHostHotStandby(dev.id)
                        val isSwitchingThis = sw.active &&
                            sw.targetHostId == dev.id &&
                            (sw.phase == com.nexusai.app.state.HostSwitchPhase.CONNECTING ||
                                sw.phase == com.nexusai.app.state.HostSwitchPhase.SYNCING)
                        addOptionCheckRow(
                            card = hostsCard,
                            rowTitle = dev.name,
                            selected = dev.isCurrent,
                            osLogo = dev.osKind,
                            rightBadge = when {
                                isSwitchingThis -> L("切换中 ${sw.progress}%", "Switching ${sw.progress}%")
                                dev.isCurrent && AppStore.isRemoteConnected -> L("已连接", "Connected")
                                dev.isCurrent -> L("当前", "Current")
                                isWarm -> L("秒切就绪", "Warm Ready")
                                else -> null
                            },
                            showDividerAbove = idx > 0,
                        ) {
                            if (!dev.isCurrent || !AppStore.isRemoteConnected) {
                                AppStore.selectHostDevice(dev.id)
                            }
                        }
                        if (isSwitchingThis) {
                            val barWrap = FrameLayout(context).apply {
                                background = roundedBg(
                                    ColorUtils.setAlphaComponent(p.textPrimary, if (p.isDark) 32 else 18),
                                    dpF(2f),
                                )
                            }
                            val fill = View(context).apply {
                                background = roundedBg(p.accent, dpF(2f))
                            }
                            val frac = (sw.progress / 100f).coerceIn(0.15f, 0.95f)
                            barWrap.addView(
                                fill,
                                FrameLayout.LayoutParams(0, dp(3f)).apply {
                                    gravity = Gravity.START
                                },
                            )
                            barWrap.post {
                                val w = barWrap.width
                                if (w > 0) {
                                    fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply {
                                        width = (w * frac).toInt().coerceAtLeast(dp(12f))
                                    }
                                    fill.requestLayout()
                                }
                            }
                            hostsCard.addView(
                                barWrap,
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(3f)).apply {
                                    marginStart = dp(55f)
                                    marginEnd = dp(14f)
                                    bottomMargin = dp(10f)
                                },
                            )
                        }
                    }
                    listCol.addView(hostsCard)
                }

                // 5. Collapsible Advanced Settings (consistent fixed items across ALL networks)
                val advCard = makeCard()
                val advHeader = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48f)
                    setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
                    setOnClickListener {
                        HapticsEngine.selectionTick(it)
                        advancedConnectionExpanded = !advancedConnectionExpanded
                        rebuildContent()
                    }
                }
                advHeader.addView(
                    TextView(context).apply {
                        text = L("高级设置", "Advanced Settings")
                        textSize = 14.5f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                advHeader.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f))
                        setImageDrawable(
                            AppIconDrawable(
                                if (advancedConnectionExpanded) AppIcon.CHEVRON_DOWN else AppIcon.CHEVRON_RIGHT,
                                p.textMuted,
                                dpF(1.9f),
                            ),
                        )
                    },
                )
                advCard.addView(advHeader)

                if (advancedConnectionExpanded) {
                    fun addAdvancedNavRow(
                        title: String,
                        valueText: String? = null,
                        onClick: () -> Unit,
                    ) {
                        advCard.addView(makeDivider(context, p.border, startMarginDp = 14f))
                        val row = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            minimumHeight = dp(46f)
                            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                            setOnClickListener {
                                HapticsEngine.selectionTick(it)
                                onClick()
                            }
                        }
                        row.addView(
                            TextView(context).apply {
                                text = title
                                textSize = 14.5f
                                typeface = fontMedium
                                setTextColor(p.textPrimary)
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            },
                            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                        )
                        if (!valueText.isNullOrBlank()) {
                            row.addView(
                                TextView(context).apply {
                                    text = valueText
                                    textSize = 13f
                                    typeface = fontRegular
                                    setTextColor(p.textMuted)
                                    maxLines = 1
                                    maxWidth = dp(140f)
                                    ellipsize = TextUtils.TruncateAt.END
                                    setPadding(dp(8f), 0, dp(6f), 0)
                                },
                            )
                        }
                        row.addView(
                            ImageView(context).apply {
                                layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f))
                                setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.75f)))
                            },
                        )
                        advCard.addView(row)
                    }

                    // 5.1 Manual IP / Tailscale direct entry
                    addAdvancedNavRow(title = L("手动输入地址（IP / Tailscale）", "Manual Address (IP / Tailscale)")) {
                        openManualAddressDialog()
                    }

                    // 5.2 Relay URL
                    addAdvancedNavRow(
                        title = L("中继地址", "Relay Server"),
                        valueText = AppStore.activeRelayUrl.ifBlank { L("未配置", "Not Set") },
                    ) {
                        MonochromeDialog.showTextValueEditorDialog(
                            context = context,
                            title = L("中继地址", "Relay Server"),
                            fieldLabel = L("自定义中继服务器", "Custom Relay URL"),
                            initialValue = AppStore.activeRelayUrl,
                            hintText = "wss://relay.example.com/v1/relay/host",
                            confirmLabel = L("保存", "Save"),
                        ) { urlVal ->
                            AppStore.configureRelay(urlVal) { ok ->
                                MiloToast.show(context, if (ok) L("已保存中继地址", "Relay URL saved") else L("保存失败", "Failed to save"))
                            }
                        }
                    }

                    // 5.3 Paste pairing link
                    addAdvancedNavRow(title = L("粘贴连接链接", "Paste Pairing Link")) {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                        if (!MiloOfferCodec.isOfferInput(clip)) {
                            MiloToast.show(context, L("剪贴板里没有找到连接链接", "No pairing link found in clipboard"))
                        } else {
                            connectOfferOrEndpoint(clip)
                        }
                    }

                    // 5.4 Cross-device visibility
                    addSwitchRow(
                        card = advCard,
                        rowTitle = L("显示其他电脑对话", "Show Chats from Other Hosts"),
                        checked = AppStore.showOtherDevices,
                        showDividerAbove = true,
                    ) { AppStore.setShowOtherDevices(it) }

                    // 5.5 Safety verification code
                    addInfoRow(
                        card = advCard,
                        keyLabel = L("安全码", "Safety Code"),
                        valLabel = AppStore.activeSafetyCode.ifBlank { L("未连接", "Not Connected") },
                        showDividerAbove = true,
                    )

                    if (AppStore.connectedDevices.any { !it.isCurrent }) {
                        advCard.addView(makeDivider(context, p.border, startMarginDp = 14f))
                        val removeRow = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            minimumHeight = dp(46f)
                            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                            setOnClickListener {
                                HapticsEngine.destructiveWarning(it)
                                MonochromeDialog.showConfirmDestructive(
                                    context = context,
                                    title = L("移除其他电脑", "Remove Other Computers"),
                                    message = L("将移除除当前外已保存的其他电脑记录。", "Remove all saved hosts except the current one."),
                                    confirmLabel = L("移除", "Remove"),
                                ) {
                                    val removed = AppStore.signOutOtherDevices()
                                    MiloToast.show(context, L("已移除 $removed 台其他电脑", "Removed $removed other host(s)"))
                                }
                            }
                        }
                        removeRow.addView(
                            TextView(context).apply {
                                text = L("移除其他电脑", "Remove Other Computers")
                                textSize = 14.5f
                                typeface = fontMedium
                                setTextColor(p.danger)
                            },
                        )
                        advCard.addView(removeRow)
                    }
                }
                listCol.addView(
                    advCard,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(16f)
                    },
                )
            }

            SettingsRoute.SUBSCRIPTIONS -> {
                fun triggerModelsAndUsageRefresh(anchor: View) {
                    if (AppStore.isRefreshingHostModels) return
                    HapticsEngine.confirmAction(anchor)
                    Toast.makeText(context, L("正在刷新模型列表与订阅用量…", "Refreshing models & usage…"), Toast.LENGTH_SHORT).show()
                    AppStore.refreshHostSubscriptionsAsync { ok, activeCount ->
                        post {
                            val totalModels = AppStore.modelCatalog.size
                            val msg = if (ok) {
                                L("已刷新 $activeCount 个启用通道 · 共 $totalModels 个可用模型", "Refreshed $activeCount channel(s) · $totalModels models")
                            } else {
                                L("未能连接宿主机，当前显示本地缓存", "Unable to reach host; showing local cache")
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                val isRefreshing = AppStore.isRefreshingHostModels
                val headerRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(6f), dp(4f), dp(4f), dp(7f))
                }
                headerRow.addView(
                    TextView(context).apply {
                        text = L("CLI 通道 · ${activeHost?.name ?: "主机"}", "CLI Providers · ${activeHost?.name ?: "Host"}")
                        textSize = 12f
                        typeface = fontSemibold
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                val headerRefreshBtn = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(32f)
                    alpha = if (isRefreshing) 0.55f else 1f
                    contentDescription = L("手动刷新模型列表与用量", "Refresh models and usage")
                    setPadding(dp(10f), dp(5.5f), dp(11f), dp(5.5f))
                    background = roundedBg(
                        fillColor = p.bgSurface,
                        radiusPx = dpF(10f),
                        strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                        strokeColor = p.borderStrong,
                    )
                    isEnabled = !isRefreshing
                    setOnClickListener { triggerModelsAndUsageRefresh(it) }
                }
                headerRefreshBtn.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(13.5f), dp(13.5f)).apply { marginEnd = dp(5f) }
                        setImageDrawable(AppIconDrawable(AppIcon.REFRESH, p.accent, dpF(1.85f)))
                    },
                )
                headerRefreshBtn.addView(
                    TextView(context).apply {
                        text = if (isRefreshing) L("刷新中…", "Refreshing…") else L("刷新模型", "Refresh Models")
                        textSize = 12f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                )
                headerRow.addView(headerRefreshBtn)
                listCol.addView(
                    headerRow,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
                val subsCard = makeCard()
                AppStore.providerSubscriptions.forEachIndexed { idx, sub ->
                    if (idx > 0) {
                        subsCard.addView(makeDivider(context, p.border, startMarginDp = 55f))
                    }
                    val rowCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                        setOnClickListener {
                            val wasEnabled = sub.isEnabled
                            val next = AppStore.toggleProviderSubscription(sub.provider)
                            if (wasEnabled && next) {
                                HapticsEngine.destructiveWarning(it)
                                Toast.makeText(context, L("至少需保留一个启用中的提供商", "At least one provider must stay enabled"), Toast.LENGTH_SHORT).show()
                            } else if (AppStore.hapticsEnabled) {
                                if (next) HapticsEngine.confirmAction(it) else HapticsEngine.selectionTick(it)
                            }
                        }
                    }
                    val topRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val logoBox = FrameLayout(context).apply {
                        background = roundedBg(
                            fillColor = p.bgElevated,
                            radiusPx = dpF(8.5f),
                            strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                            strokeColor = p.border,
                        )
                        addView(
                            ImageView(context).apply {
                                layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
                                setImageDrawable(ProviderLogoDrawable(sub.provider, p.textPrimary))
                            },
                        )
                    }
                    topRow.addView(
                        logoBox,
                        LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(11f) },
                    )
                    val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    val nameLine = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    nameLine.addView(
                        TextView(context).apply {
                            text = sub.provider
                            textSize = 14.5f
                            typeface = fontSemibold
                            setTextColor(p.textPrimary)
                        },
                    )
                    val tierText = QuotaDisplayFormatter.compactPlanTier(sub.provider, sub.planLabel)
                    if (tierText.isNotEmpty()) {
                        nameLine.addView(
                            TextView(context).apply {
                                text = tierText
                                textSize = 12.5f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            },
                            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                marginStart = dp(6f)
                            },
                        )
                    }
                    titleCol.addView(nameLine)
                    topRow.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    val pctColor = when {
                        !sub.authenticated || !sub.isEnabled -> p.textMuted
                        !sub.hasQuotaWindow -> p.textSecondary
                        sub.windowRemainingPercent <= 20 -> p.danger
                        sub.windowRemainingPercent <= 45 -> p.warning
                        else -> p.accent
                    }
                    val providerCfg = AppStore.providerConfigs[sub.provider]
                    val hasCustomCfg = providerCfg?.hasApiKey == true || !providerCfg?.baseUrl.isNullOrBlank()
                    val hasWindowBars = sub.authenticated && sub.hasQuotaWindow && sub.quotaWindows.isNotEmpty()
                    topRow.addView(
                        TextView(context).apply {
                            text = if (hasCustomCfg) L("已配置", "Configured") else L("配置Key", "API Key")
                            textSize = 11.5f
                            typeface = fontMedium
                            setTextColor(p.accent)
                            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                            background = roundedBg(p.bgElevated, dpF(8f), dp(0.5f).coerceAtLeast(1), p.border)
                            setOnClickListener {
                                HapticsEngine.selectionTick(it)
                                MonochromeDialog.showProviderConfigDialog(context, sub.provider)
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = if (hasWindowBars) 0 else dp(8f)
                        },
                    )
                    if (!hasWindowBars) {
                        topRow.addView(
                            TextView(context).apply {
                                text = when {
                                    !sub.authenticated -> L("未登录", "Signed Out")
                                    !sub.isEnabled -> L("已停用", "Disabled")
                                    !sub.hasQuotaWindow -> L("按需", "On-Demand")
                                    else -> "${sub.windowRemainingPercent}%"
                                }
                                textSize = 12.5f
                                typeface = fontSemibold
                                setTextColor(pctColor)
                            },
                        )
                    }
                    topRow.addView(buildTogglePill(sub.isEnabled))
                    rowCol.addView(topRow)

                    val barWrap = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(41f), dp(8f), 0, 0)
                    }
                    if (hasWindowBars) {
                        sub.quotaWindows.forEach { win ->
                            val bar = QuotaWindowBarView(
                                context = context,
                                palette = p,
                                label = QuotaDisplayFormatter.compactWindowLabel(win.id, win.label),
                                resetLabel = QuotaDisplayFormatter.compactResetCountdown(win.resetLabel),
                                remainingPercent = win.remainingPercent,
                                isEnabled = sub.isEnabled,
                                heightDp = 34f,
                            )
                            barWrap.addView(
                                bar,
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(34f)).apply {
                                    bottomMargin = dp(6f)
                                },
                            )
                        }
                        val verSuffix = if (sub.versionLabel.isNotBlank() && !sub.cliLabel.contains(sub.versionLabel)) " (${sub.versionLabel})" else ""
                        val detailSuffix = if (sub.authDetail.isNotBlank()) " · ${MiloL10n.localize(sub.authDetail)}" else ""
                        barWrap.addView(
                            TextView(context).apply {
                                text = "${MiloL10n.localize(sub.cliLabel)}$verSuffix$detailSuffix"
                                textSize = 11.5f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                    } else {
                        if (sub.authenticated && sub.hasQuotaWindow) {
                            val bar = QuotaWindowBarView(
                                context = context,
                                palette = p,
                                label = L("额度", "Quota"),
                                resetLabel = QuotaDisplayFormatter.compactResetCountdown(sub.windowResetLabel),
                                remainingPercent = sub.windowRemainingPercent,
                                isEnabled = sub.isEnabled,
                                heightDp = 34f,
                            )
                            barWrap.addView(
                                bar,
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(34f)).apply {
                                    bottomMargin = dp(6f)
                                },
                            )
                        }
                        val verSuffix = if (sub.versionLabel.isNotBlank() && !sub.cliLabel.contains(sub.versionLabel)) " (${sub.versionLabel})" else ""
                        val authBadge = MiloL10n.localize(if (sub.windowResetLabel.isNotBlank()) sub.windowResetLabel else sub.authDetail)
                        barWrap.addView(
                            TextView(context).apply {
                                text = if (authBadge.isNotBlank()) "${MiloL10n.localize(sub.cliLabel)}$verSuffix · $authBadge" else "${MiloL10n.localize(sub.cliLabel)}$verSuffix"
                                textSize = 11.5f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                    }
                    rowCol.addView(barWrap)
                    subsCard.addView(rowCol)
                }
                listCol.addView(subsCard)

                val refreshCard = makeCard()
                val syncRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48f)
                    alpha = if (isRefreshing) 0.55f else 1f
                    contentDescription = L("刷新模型列表与订阅用量", "Refresh Models & Usage")
                    setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
                    isEnabled = !isRefreshing
                    setOnClickListener { triggerModelsAndUsageRefresh(it) }
                }
                syncRow.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(8f) }
                        setImageDrawable(AppIconDrawable(AppIcon.REFRESH, p.accent, dpF(1.9f)))
                    },
                )
                syncRow.addView(
                    TextView(context).apply {
                        text = if (isRefreshing) {
                            L("正在重新探测模型与用量…", "Probing models & usage…")
                        } else {
                            L("刷新模型列表与订阅用量", "Refresh Models & Usage")
                        }
                        textSize = 14f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                syncRow.addView(
                    TextView(context).apply {
                        text = L("${AppStore.modelCatalog.size} 个模型", "${AppStore.modelCatalog.size} models")
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                )
                refreshCard.addView(syncRow)
                listCol.addView(
                    refreshCard,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(12f)
                    },
                )
                addSectionFooter(L("手机端直接复用宿主机已登录的 Claude Code、Codex 与 Antigravity CLI 会员订阅。", "Mobile reuses the Claude Code, Codex, and Antigravity CLI subscriptions signed in on your host."))
            }

            SettingsRoute.EXECUTION -> {
                addSectionTitle(L("模型与安全策略", "Models & Safety Policy"), topDp = 4f)
                val policyCard = makeCard()
                val defEffortLabel = AppStore.formattedEffortLabel(
                    AppStore.defaultProviderName,
                    AppStore.defaultModelName,
                    AppStore.defaultReasoningEffort,
                )
                addNavRow(
                    card = policyCard,
                    icon = AppIcon.SPARKLE,
                    rowTitle = L("默认模型与推理", "Default Model & Reasoning"),
                    valueLabel = if (defEffortLabel.isEmpty()) {
                        AppStore.defaultModelName
                    } else {
                        "${AppStore.defaultModelName} · $defEffortLabel"
                    },
                ) { AppStore.openSettingsRoute(SettingsRoute.DEFAULT_MODEL) }
                addNavRow(
                    card = policyCard,
                    icon = AppIcon.LOCK,
                    rowTitle = L("新会话默认权限", "Default Permission"),
                    valueLabel = AppStore.defaultModelPermission.label,
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.DEFAULT_PERMISSION) }
                listCol.addView(policyCard)

                addSectionTitle(L("会话运行中发送方式", "Mid-Turn Send Mode"))
                val midTurnCard = makeCard()
                val midTurnOptions = com.nexusai.app.model.MidTurnSendMode.entries
                midTurnOptions.forEachIndexed { idx, mode ->
                    addOptionCheckRow(
                        card = midTurnCard,
                        rowTitle = mode.label,
                        rowSubtitle = mode.hint,
                        selected = mode == AppStore.midTurnSendMode,
                        showDividerAbove = idx > 0,
                    ) { AppStore.setMidTurnSendMode(mode) }
                }
                listCol.addView(midTurnCard)

                addSectionTitle(L("代码工作区隔离", "Workspace Isolation"))
                val isoCard = makeCard()
                val isolationOptions = listOf(
                    WorkspaceIsolationMode.WORKTREE to L("为并行任务自动创建独立 Git Worktree，互不污染主分支", "Automatically isolate parallel tasks in separate Git worktrees"),
                    WorkspaceIsolationMode.LOCAL to L("直接在宿主机当前分支执行修改，适合单线快速迭代", "Edit directly on your current branch for fast single-thread iteration"),
                )
                isolationOptions.forEachIndexed { idx, (mode, desc) ->
                    addOptionCheckRow(
                        card = isoCard,
                        rowTitle = mode.label,
                        rowSubtitle = desc,
                        selected = mode == AppStore.defaultWorkspaceIsolation,
                        showDividerAbove = idx > 0,
                    ) { AppStore.setDefaultWorkspaceIsolation(mode) }
                }
                listCol.addView(isoCard)
                addSectionFooter(L("以上默认值仅作用于新发起的对话；已有会话仍可在输入框胶囊内单独切换。", "Defaults apply to new chats; existing threads can be switched independently in the composer."))
            }

            SettingsRoute.DEFAULT_MODEL -> {
                val activeOpt = AppStore.modelOptionFor(AppStore.defaultProviderName, AppStore.defaultModelName)
                val supportedEfforts = activeOpt?.supportedEfforts
                    ?: listOf(
                        com.nexusai.app.model.ReasoningEffort.LOW,
                        com.nexusai.app.model.ReasoningEffort.MEDIUM,
                        com.nexusai.app.model.ReasoningEffort.HIGH,
                    )

                addSectionTitle(L("默认推理强度", "Default Reasoning Effort"), topDp = 4f)
                val effortCard = makeCard()
                if (supportedEfforts.isEmpty()) {
                    addOptionCheckRow(
                        card = effortCard,
                        rowTitle = L("内置自适应思考档位", "Built-in Adaptive Reasoning"),
                        rowSubtitle = L("当前模型由引擎动态调控思考深度，无需手动设定", "Reasoning depth is automatically tuned by this model"),
                        selected = true,
                        showDividerAbove = false,
                    ) {}
                } else {
                    supportedEfforts.forEachIndexed { idx, effort ->
                        addOptionCheckRow(
                            card = effortCard,
                            rowTitle = effort.labelForProvider(AppStore.defaultProviderName),
                            rowSubtitle = effort.hint,
                            selected = effort == AppStore.defaultReasoningEffort,
                            showDividerAbove = idx > 0,
                        ) {
                            AppStore.setDefaultModelSelection(
                                providerName = AppStore.defaultProviderName,
                                modelName = AppStore.defaultModelName,
                                effort = effort,
                            )
                        }
                    }
                }
                if (activeOpt?.supportsFastMode == true) {
                    addSwitchRow(
                        card = effortCard,
                        rowTitle = L("Fast 极速输出通道", "Fast Mode"),
                        rowSubtitle = MiloL10n.localize(activeOpt.fastModeHint.ifEmpty { L("开启后优先分配低延迟算力通道", "Prioritize low-latency fast compute lane") }),
                        checked = AppStore.defaultFastMode,
                        showDividerAbove = true,
                    ) { next ->
                        AppStore.setDefaultModelSelection(
                            providerName = AppStore.defaultProviderName,
                            modelName = AppStore.defaultModelName,
                            fastMode = next,
                        )
                    }
                }
                listCol.addView(effortCard)

                AppStore.availableProviders().forEach { providerName ->
                    val models = AppStore.modelCatalog.filter { it.provider == providerName }
                    if (models.isNotEmpty()) {
                        addSectionTitle(providerName)
                        val groupCard = makeCard()
                        models.forEachIndexed { idx, opt ->
                            addOptionCheckRow(
                                card = groupCard,
                                rowTitle = opt.name,
                                rowSubtitle = MiloL10n.localize(opt.tag),
                                selected = opt.provider == AppStore.defaultProviderName && opt.name == AppStore.defaultModelName,
                                providerLogo = opt.provider,
                                rightBadge = AppStore.formatTokenCount(opt.contextWindowTokens),
                                showDividerAbove = idx > 0,
                            ) {
                                AppStore.setDefaultModelSelection(opt.provider, opt.name)
                            }
                        }
                        listCol.addView(groupCard)
                    }
                }
            }

            SettingsRoute.DEFAULT_PERMISSION -> {
                addSectionTitle(L("代理工具执行权限", "Agent Tool Permission"), topDp = 4f)
                val permCard = makeCard()
                ModelPermission.entries.forEachIndexed { idx, perm ->
                    addOptionCheckRow(
                        card = permCard,
                        rowTitle = perm.label,
                        rowSubtitle = perm.hint,
                        selected = perm == AppStore.defaultModelPermission,
                        showDividerAbove = idx > 0,
                    ) {
                        AppStore.setDefaultPermission(perm)
                    }
                }
                listCol.addView(permCard)
                addSectionFooter(L("控制宿主机 CLI 在修改文件、运行 Shell 命令或外部调用前是否需要手机端确认拦截。", "Controls whether host CLI tools require approval on mobile before editing files or running shell commands."))
            }

            SettingsRoute.APPEARANCE -> {
                addSectionTitle(L("主题模式", "Theme Mode"), topDp = 4f)
                val themeCard = makeCard()
                val themeRows = listOf(
                    ThemeMode.SYSTEM to L("自动跟随系统深浅色外观切换", "Automatically match system light or dark appearance"),
                    ThemeMode.LIGHT to L("浅灰画布搭配纯净白内容卡片", "Porcelain light canvas with crisp white cards"),
                    ThemeMode.DARK to L("柔和暗灰低眩光夜间对比度", "Obsidian low-glare dark contrast for night reading"),
                )
                themeRows.forEachIndexed { idx, (mode, desc) ->
                    val badge = if (mode == ThemeMode.SYSTEM && AppStore.themeMode == ThemeMode.SYSTEM) {
                        if (AppStore.isDarkMode) L("当前深色", "Now Dark") else L("当前浅色", "Now Light")
                    } else {
                        null
                    }
                    addOptionCheckRow(
                        card = themeCard,
                        rowTitle = mode.label,
                        rowSubtitle = desc,
                        selected = mode == AppStore.themeMode,
                        rightBadge = badge,
                        showDividerAbove = idx > 0,
                    ) {
                        if (mode == ThemeMode.SYSTEM) {
                            AppStore.syncSystemDarkMode(
                                AppStore.isNightModeConfig(context.resources.configuration.uiMode),
                            )
                        }
                        AppStore.setThemeMode(mode)
                    }
                }
                listCol.addView(themeCard)

                addSectionTitle(L("主题颜色", "Theme Accent"))
                val bubbleCard = makeCard()
                val currentHex = formatBubbleHexColor(p.userChatBubble)
                val previewCanvas = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundedBg(
                        fillColor = p.bgChat,
                        radiusPx = dpF(13f),
                        strokeWidthPx = dp(0.6f).coerceAtLeast(1),
                        strokeColor = p.borderStrong,
                    )
                    setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
                }
                val previewStatusRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 0, 0, dp(6f))
                }
                previewStatusRow.addView(
                    View(context).apply { background = roundedBg(p.accent, dpF(4f)) },
                    LinearLayout.LayoutParams(dp(8f), dp(8f)).apply { marginEnd = dp(6f) },
                )
                previewStatusRow.addView(
                    TextView(context).apply {
                        text = L("未读提醒 · 推理中", "Unread · Reasoning")
                        textSize = 12f
                        typeface = fontMedium
                        setTextColor(p.accent)
                        background = roundedBg(
                            fillColor = p.accentSoft,
                            radiusPx = dpF(10f),
                            strokeWidthPx = dp(0.6f).coerceAtLeast(1),
                            strokeColor = ColorUtils.setAlphaComponent(p.accent, 90),
                        )
                        setPadding(dp(8f), dp(2.5f), dp(8f), dp(2.5f))
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8f)
                    },
                )
                previewStatusRow.addView(
                    TextView(context).apply {
                        text = android.text.SpannableString(L("引用链接.swift", "ReferenceLink.swift")).apply {
                            setSpan(android.text.style.UnderlineSpan(), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        textSize = 12.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                )
                previewCanvas.addView(
                    previewStatusRow,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8f)
                    },
                )
                val userPreviewPill = TextView(context).apply {
                    text = L("我的发送气泡", "My Bubble")
                    textSize = 14f
                    typeface = fontRegular
                    setTextColor(p.userChatBubbleText)
                    setPadding(dp(13f), dp(8f), dp(13f), dp(8f))
                    background = if (bubbleNeedsContrastOutline(p.userChatBubble, p.bgChat)) {
                        roundedBg(p.userChatBubble, dpF(16f), dp(0.8f).coerceAtLeast(1), p.borderStrong)
                    } else {
                        roundedBg(p.userChatBubble, dpF(16f))
                    }
                }
                previewCanvas.addView(
                    userPreviewPill,
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        gravity = Gravity.END
                    },
                )
                bubbleCard.addView(
                    previewCanvas,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        setMargins(dp(14f), dp(14f), dp(14f), dp(8f))
                    },
                )

                val gridContainer = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10f), dp(2f), dp(10f), dp(8f))
                }
                UserBubblePreset.entries.chunked(4).forEachIndexed { rowIdx, rowPresets ->
                    val swatchRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    rowPresets.forEach { preset ->
                        val isSelected = preset == AppStore.userBubblePreset
                        val swatchFill = when (preset) {
                            UserBubblePreset.CUSTOM -> if (AppStore.userBubblePreset == UserBubblePreset.CUSTOM) {
                                AppStore.customUserBubbleColor or 0xFF000000.toInt()
                            } else {
                                AppStore.customUserBubbleColor
                            }
                            else -> if (p.isDark) preset.darkFill else preset.lightFill
                        }
                        val swatchCheckInk = if (computeBubbleRelativeLuminance(swatchFill) > 0.42) {
                            0xFF0D0D0D.toInt()
                        } else {
                            0xFFFFFFFF.toInt()
                        }
                        val cell = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER_HORIZONTAL
                            setPadding(dp(4f), dp(8f), dp(4f), dp(8f))
                            if (isSelected) {
                                background = roundedBg(
                                    fillColor = p.bgElevated,
                                    radiusPx = dpF(11f),
                                    strokeWidthPx = dp(0.8f).coerceAtLeast(1),
                                    strokeColor = p.borderStrong,
                                )
                            }
                            setOnClickListener {
                                HapticsEngine.selectionTick(it)
                                if (preset == UserBubblePreset.CUSTOM) {
                                    MonochromeDialog.showCustomBubbleColorDialog(
                                        context = context,
                                        initialColor = AppStore.palette.userChatBubble,
                                    ) { chosen ->
                                        AppStore.setCustomUserBubbleColor(chosen)
                                    }
                                } else {
                                    AppStore.setUserBubblePreset(preset)
                                }
                            }
                        }
                        val swatchRing = FrameLayout(context).apply {
                            background = roundedBg(
                                fillColor = swatchFill,
                                radiusPx = dpF(14f),
                                strokeWidthPx = if (isSelected) dp(1.8f).coerceAtLeast(1) else dp(0.75f).coerceAtLeast(1),
                                strokeColor = if (isSelected) p.textPrimary else p.borderStrong,
                            )
                            if (isSelected) {
                                addView(
                                    ImageView(context).apply {
                                        setImageDrawable(AppIconDrawable(AppIcon.CHECK, swatchCheckInk, dpF(2.1f)))
                                    },
                                    FrameLayout.LayoutParams(dp(14f), dp(14f), Gravity.CENTER),
                                )
                            }
                        }
                        cell.addView(
                            swatchRing,
                            LinearLayout.LayoutParams(dp(28f), dp(28f)).apply {
                                bottomMargin = dp(5f)
                            },
                        )
                        cell.addView(
                            TextView(context).apply {
                                text = preset.label
                                textSize = 11.5f
                                typeface = if (isSelected) fontSemibold else fontRegular
                                setTextColor(if (isSelected) p.textPrimary else p.textSecondary)
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                                gravity = Gravity.CENTER
                            },
                        )
                        swatchRow.addView(
                            cell,
                            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                                marginStart = dp(2f)
                                marginEnd = dp(2f)
                            },
                        )
                    }
                    gridContainer.addView(
                        swatchRow,
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            if (rowIdx > 0) topMargin = dp(4f)
                        },
                    )
                }
                bubbleCard.addView(gridContainer)

                bubbleCard.addView(makeDivider(context, p.border, startMarginDp = 14f))
                val customPickerRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                    setOnClickListener {
                        HapticsEngine.selectionTick(it)
                        MonochromeDialog.showCustomBubbleColorDialog(
                            context = context,
                            initialColor = AppStore.palette.userChatBubble,
                        ) { chosen ->
                            AppStore.setCustomUserBubbleColor(chosen)
                        }
                    }
                }
                val activeDot = View(context).apply {
                    background = roundedBg(
                        fillColor = p.userChatBubble,
                        radiusPx = dpF(9f),
                        strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                        strokeColor = p.borderStrong,
                    )
                }
                customPickerRow.addView(activeDot, LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(10f) })
                val customTitleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val activeTitle = if (AppStore.userBubblePreset == UserBubblePreset.OBSIDIAN) {
                    L("当前：曜石黑（默认）", "Active: Obsidian (Default)")
                } else {
                    L("当前：${AppStore.userBubblePreset.label}", "Active: ${AppStore.userBubblePreset.label}")
                }
                customTitleCol.addView(
                    TextView(context).apply {
                        text = L("自定义主题颜色", "Custom Theme Color")
                        textSize = 14.5f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                    },
                )
                customTitleCol.addView(
                    TextView(context).apply {
                        text = L("$activeTitle · 自动匹配文字反差", "$activeTitle · Auto text contrast")
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(1.5f)
                    },
                )
                customPickerRow.addView(customTitleCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                customPickerRow.addView(
                    TextView(context).apply {
                        text = currentHex
                        textSize = 11.5f
                        typeface = fontMedium
                        setTextColor(p.textSecondary)
                        background = roundedBg(p.bgElevated, dpF(7f))
                        setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8f)
                    },
                )
                customPickerRow.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f))
                        setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.9f)))
                    },
                )
                bubbleCard.addView(customPickerRow)
                listCol.addView(bubbleCard)

                addSectionTitle(L("会话阅读排版", "Chat Typography"))
                val readingCard = makeCard()
                val scaleFactor = AppStore.chatFontScale.scaleFactor
                val previewBox = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundedBg(p.bgElevated, dpF(13f))
                    setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                }
                previewBox.addView(
                    TextView(context).apply {
                        text = L("排版预览 · ${AppStore.chatFontScale.label}", "Preview · ${AppStore.chatFontScale.label}")
                        textSize = 11f
                        typeface = fontMedium
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(5f)
                    },
                )
                previewBox.addView(
                    TextView(context).apply {
                        text = ChatMarkdownRenderer.formatUserText(
                            context = context,
                            text = L(
                                "已应用 **${AppStore.chatFontScale.label}** 字号；行内代码 `git worktree` 与 Markdown 列表将按此比例缩放。",
                                "Applied **${AppStore.chatFontScale.label}** size; inline code `git worktree` and Markdown lists scale accordingly.",
                            ),
                            highlightQuery = null,
                            textColor = p.textPrimary,
                            scaleFactor = scaleFactor,
                        )
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * scaleFactor)
                        typeface = fontRegular
                        setTextColor(p.textPrimary)
                        setLineSpacing(dpF(4f), 1f)
                    },
                )
                readingCard.addView(
                    previewBox,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        setMargins(dp(14f), dp(14f), dp(14f), dp(4f))
                    },
                )
                addSegmentedRow(
                    card = readingCard,
                    blockTitle = L("会话正文字号", "Message Font Size"),
                    items = ChatFontScale.entries.map { it to it.label },
                    selected = AppStore.chatFontScale,
                ) { AppStore.setChatFontScale(it) }
                addSwitchRow(
                    card = readingCard,
                    rowTitle = L("代码块自动折行", "Wrap Code Blocks"),
                    checked = AppStore.codeWordWrap,
                    showDividerAbove = true,
                ) { AppStore.setCodeWordWrap(it) }
                listCol.addView(readingCard)
            }

            SettingsRoute.NOTIFICATIONS -> {
                addSectionTitle(L("任务推送提醒", "Task Notifications"), topDp = 4f)
                val pushCard = makeCard()
                addSwitchRow(
                    card = pushCard,
                    rowTitle = L("待审批提醒", "Approval Alerts"),
                    checked = AppStore.notifyOnApprovalRequired,
                ) { AppStore.setNotifyOnApprovalRequired(it) }
                addSwitchRow(
                    card = pushCard,
                    rowTitle = L("任务完成与异常提醒", "Completion & Error Alerts"),
                    checked = AppStore.notifyOnTaskComplete,
                    showDividerAbove = true,
                ) { AppStore.setNotifyOnTaskComplete(it) }
                listCol.addView(pushCard)

                addSectionTitle(L("连接保活", "Connection Keep-Alive"))
                val connCard = makeCard()
                addSwitchRow(
                    card = connCard,
                    rowTitle = L("后台流式保活", "Keep Background Stream Alive"),
                    checked = AppStore.keepBackgroundStreamAlive,
                ) { AppStore.setKeepBackgroundStreamAlive(it) }
                listCol.addView(connCard)
                addSectionFooter(L("关闭后台保活可降低驻留功耗；重新打开应用时会自动向宿主机补全断点输出。", "Disabling saves battery; reopening the app automatically resumes missed deltas from your host."))
            }

            SettingsRoute.INTERACTION -> {
                addSectionTitle(L("触觉反馈", "Haptics"), topDp = 4f)
                val hapticsCard = makeCard()
                addSwitchRow(
                    card = hapticsCard,
                    rowTitle = L("线性马达触觉反馈", "Haptic Feedback"),
                    checked = AppStore.hapticsEnabled,
                ) { enabled ->
                    AppStore.setHapticsEnabled(enabled)
                    if (enabled) HapticsEngine.confirmAction(this)
                }
                listCol.addView(hapticsCard)

                addSectionTitle(L("小程序唤起方式", "Mini-App Entry Layout"))
                val mpCard = makeCard()
                MiniProgramScheme.entries.forEachIndexed { idx, scheme ->
                    addOptionCheckRow(
                        card = mpCard,
                        rowTitle = scheme.label,
                        rowSubtitle = scheme.description,
                        selected = scheme == AppStore.miniProgramScheme,
                        showDividerAbove = idx > 0,
                    ) { AppStore.setMiniProgramScheme(scheme) }
                }
                listCol.addView(mpCard)
            }

            SettingsRoute.DATA_STORAGE -> {
                AppStore.refreshLocalCacheBytes()
                val archiveCount = AppStore.archivedSessions().size
                addSectionTitle(L("对话归档", "Archive"), topDp = 4f)
                val archiveCard = makeCard()
                addNavRow(
                    card = archiveCard,
                    icon = AppIcon.ARCHIVE,
                    rowTitle = L("已归档对话", "Archived Chats"),
                    valueLabel = L("$archiveCount 条会话", "$archiveCount threads"),
                ) { AppStore.openSettingsRoute(SettingsRoute.ARCHIVED_SESSIONS) }
                listCol.addView(archiveCard)

                addSectionTitle(L("手机本机存储", "On-Device Storage"))
                val cacheCard = makeCard()
                val cacheRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
                    setOnClickListener {
                        val cleared = AppStore.clearMobileLocalCache()
                        if (AppStore.hapticsEnabled) HapticsEngine.confirmAction(it)
                        Toast.makeText(
                            context,
                            if (cleared) L("已清理手机本地临时缓存（宿主机数据不受影响）", "Local cache cleared (host data untouched)") else L("当前暂无可清理的本地缓存", "No local cache to clear"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                cacheRow.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(17f), dp(17f)).apply { marginEnd = dp(10f) }
                        setImageDrawable(AppIconDrawable(AppIcon.TRASH, p.textSecondary, dpF(1.85f)))
                    },
                )
                val cacheCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                cacheCol.addView(
                    TextView(context).apply {
                        text = L("清理手机本地缓存", "Clear Local Cache")
                        textSize = 14.5f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                    },
                )
                cacheCol.addView(
                    TextView(context).apply {
                        text = L("仅清除图片缩略图与临时渲染缓存", "Clears only thumbnails and temporary render caches")
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                )
                cacheRow.addView(cacheCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                cacheRow.addView(
                    TextView(context).apply {
                        text = AppStore.localCacheSizeLabel
                        textSize = 13f
                        typeface = fontMedium
                        setTextColor(p.textMuted)
                    },
                )
                cacheCard.addView(cacheRow)
                listCol.addView(cacheCard)
                addSectionFooter(L("源码、工作区分支与完整会话记录均保存在个人电脑/宿主机上，手机端仅缓存临时视图索引。", "Source code, branches, and full histories live on your host computer; mobile stores only temporary caches."))
            }

            SettingsRoute.ARCHIVED_SESSIONS -> {
                val archived = AppStore.archivedSessions()
                addSectionTitle(L("已归档会话 (${archived.size})", "Archived Threads (${archived.size})"), topDp = 4f)
                val archivedCard = makeCard()
                if (archived.isEmpty()) {
                    archivedCard.addView(
                        TextView(context).apply {
                            text = L("暂无已归档对话\n在侧栏或会话右上角菜单归档的对话会收纳于此。", "No archived chats\nThreads you archive from the drawer or menu appear here.")
                            textSize = 13.5f
                            typeface = fontRegular
                            gravity = Gravity.CENTER
                            setTextColor(p.textMuted)
                            setLineSpacing(dpF(4f), 1f)
                            setPadding(dp(20f), dp(26f), dp(20f), dp(26f))
                        },
                    )
                } else {
                    archived.forEachIndexed { idx, sess ->
                        if (idx > 0) {
                            archivedCard.addView(makeDivider(context, p.border, startMarginDp = 14f))
                        }
                        val row = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                        }
                        val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                        infoCol.addView(
                            TextView(context).apply {
                                text = sess.title
                                textSize = 14.5f
                                typeface = fontMedium
                                setTextColor(p.textPrimary)
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            },
                        )
                        infoCol.addView(
                            TextView(context).apply {
                                val lockTag = if (sess.isLocked) L("已锁定 · ", "Locked · ") else ""
                                text = L("$lockTag${sess.groupLabel} · ${sess.messages.size} 条消息", "$lockTag${MiloL10n.localize(sess.groupLabel)} · ${sess.messages.size} msgs")
                                textSize = 12f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                        row.addView(infoCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        if (sess.isLocked) {
                            row.addView(
                                TextView(context).apply {
                                    text = L("解锁", "Unlock")
                                    textSize = 12f
                                    typeface = fontMedium
                                    setTextColor(p.textSecondary)
                                    background = roundedBg(p.bgElevated, dpF(8f), dp(0.5f).coerceAtLeast(1), p.border)
                                    setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
                                    setOnClickListener {
                                        HapticsEngine.confirmAction(it)
                                        AppStore.toggleSessionLocked(sess.id)
                                        Toast.makeText(context, L("已解除「${sess.title}」锁定", "Unlocked \"${sess.title}\""), Toast.LENGTH_SHORT).show()
                                    }
                                },
                                LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                ).apply { marginStart = dp(6f) },
                            )
                        }
                        row.addView(
                            TextView(context).apply {
                                text = L("恢复", "Restore")
                                textSize = 12f
                                typeface = fontMedium
                                setTextColor(p.accent)
                                background = roundedBg(
                                    ColorUtils.setAlphaComponent(p.accent, if (p.isDark) 34 else 20),
                                    dpF(8f),
                                )
                                setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                                setOnClickListener {
                                    HapticsEngine.confirmAction(it)
                                    AppStore.toggleSessionArchived(sess.id)
                                    Toast.makeText(context, L("已恢复「${sess.title}」", "Restored \"${sess.title}\""), Toast.LENGTH_SHORT).show()
                                }
                            },
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            ).apply { marginStart = dp(6f) },
                        )
                        row.addView(
                            TextView(context).apply {
                                text = L("删除", "Delete")
                                textSize = 12f
                                typeface = fontMedium
                                setTextColor(p.danger)
                                background = roundedBg(
                                    ColorUtils.setAlphaComponent(p.danger, if (p.isDark) 34 else 18),
                                    dpF(8f),
                                )
                                setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                                setOnClickListener {
                                    if (sess.isLocked) {
                                        HapticsEngine.destructiveWarning(it)
                                        Toast.makeText(context, L("该聊天已锁定，请先点击左侧「解锁」后再删除", "This thread is locked. Unlock it first before deleting."), Toast.LENGTH_SHORT).show()
                                    } else {
                                        HapticsEngine.destructiveWarning(it)
                                        MonochromeDialog.showConfirmDestructive(
                                            context = context,
                                            title = L("彻底删除「${sess.title}」？", "Delete \"${sess.title}\" Permanently?"),
                                            message = L("删除后无法恢复该归档对话中的消息记录。", "Messages in this archived thread cannot be recovered after deletion."),
                                            confirmLabel = L("彻底删除", "Delete Permanently"),
                                        ) {
                                            AppStore.deleteSession(sess.id)
                                            Toast.makeText(context, L("已彻底删除归档对话", "Archived thread deleted"), Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            ).apply { marginStart = dp(6f) },
                        )
                        archivedCard.addView(row)
                    }
                }
                listCol.addView(archivedCard)
            }

            SettingsRoute.PROJECT_MANAGEMENT -> {
                addSectionTitle(L("默认存储路径", "Default Storage Path"), topDp = 4f)
                val pathCard = makeCard()
                addNavRow(
                    card = pathCard,
                    icon = AppIcon.FOLDER,
                    rowTitle = L("新项目默认保存路径", "Default Projects Root"),
                    valueLabel = AppStore.defaultProjectsRootPath,
                    rowSubtitle = L("新建项目默认创建于 ${AppStore.defaultProjectsRootPath}/<项目名>", "New projects are created in ${AppStore.defaultProjectsRootPath}/<name>"),
                ) {
                    MonochromeDialog.showTextValueEditorDialog(
                        context = context,
                        title = L("新项目默认保存路径", "Default Projects Root"),
                        fieldLabel = L("宿主机工作区根目录", "Host Workspace Root"),
                        initialValue = AppStore.defaultProjectsRootPath,
                        hintText = L("例如：~/Workspace 或 /srv/repos", "e.g. ~/Workspace or /srv/repos"),
                        presets = listOf("~/Workspace", "~/Projects", "~/Documents", "~/Code", "/srv/repos"),
                    ) { newPath ->
                        AppStore.setDefaultProjectsRootPath(newPath)
                        Toast.makeText(
                            context,
                            L("默认保存路径已设为 ${AppStore.defaultProjectsRootPath}", "Default root set to ${AppStore.defaultProjectsRootPath}"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                addNavRow(
                    card = pathCard,
                    icon = AppIcon.FORK,
                    rowTitle = L("Worktree 目录位置", "Worktree Location"),
                    valueLabel = AppStore.worktreeLocationMode.label,
                    rowSubtitle = AppStore.worktreeLocationMode.pathHint,
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.WORKTREE_LOCATION) }
                listCol.addView(pathCard)

                addSectionTitle(L("仓库与分支策略", "Git & Branch Policy"))
                val gitCard = makeCard()
                addNavRow(
                    card = gitCard,
                    icon = AppIcon.CODE,
                    rowTitle = L("新分支命名前缀", "Branch Prefix"),
                    valueLabel = AppStore.defaultBranchPrefix,
                ) {
                    MonochromeDialog.showTextValueEditorDialog(
                        context = context,
                        title = L("新分支命名前缀", "Branch Prefix"),
                        fieldLabel = L("Git 分支前缀", "Git Branch Prefix"),
                        initialValue = AppStore.defaultBranchPrefix,
                        hintText = L("例如：feat/ 或 ai/", "e.g. feat/ or ai/"),
                        presets = listOf("feat/", "ai/", "dev/", "fix/", "task/"),
                    ) { prefix ->
                        AppStore.setDefaultBranchPrefix(prefix)
                        Toast.makeText(
                            context,
                            L("新分支前缀已设为 ${AppStore.defaultBranchPrefix}", "Branch prefix set to ${AppStore.defaultBranchPrefix}"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                addSwitchRow(
                    card = gitCard,
                    rowTitle = L("新建项目自动初始化 Git", "Auto-Init Git on New Project"),
                    rowSubtitle = L("在宿主机创建新项目时自动执行 git init 与初始提交", "Run git init & initial commit when creating projects"),
                    checked = AppStore.autoInitGitOnCreate,
                    showDividerAbove = true,
                ) { AppStore.setAutoInitGitOnCreate(it) }
                addSwitchRow(
                    card = gitCard,
                    rowTitle = L("检出前自动同步远端", "Auto-Pull Before Checkout"),
                    rowSubtitle = L("创建 Worktree 或新分支前自动拉取最新远端基准", "Pull latest remote baseline before creating a worktree"),
                    checked = AppStore.autoPullBeforeWorktree,
                    showDividerAbove = true,
                ) { AppStore.setAutoPullBeforeWorktree(it) }
                listCol.addView(gitCard)

                addSectionTitle(L("已托管项目 (${AppStore.projects.size})", "Managed Projects (${AppStore.projects.size})"))
                val projListCard = makeCard()
                AppStore.projects.forEachIndexed { idx, proj ->
                    if (idx > 0) {
                        projListCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
                    }
                    val resolvedPath = proj.workspacePath.ifBlank { AppStore.buildDefaultProjectPath(proj.name) }
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                        setOnClickListener {
                            HapticsEngine.selectionTick(it)
                            AppStore.openSettingsProjectDetail(proj.id)
                        }
                    }
                    val folderBox = FrameLayout(context).apply {
                        background = roundedBg(
                            fillColor = ColorUtils.setAlphaComponent(proj.accentColor, if (p.isDark) 42 else 22),
                            radiusPx = dpF(8.5f),
                        )
                        addView(
                            ImageView(context).apply {
                                layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
                                setImageDrawable(AppIconDrawable(AppIcon.FOLDER, proj.accentColor, dpF(1.85f)))
                            },
                        )
                    }
                    row.addView(
                        folderBox,
                        LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(12f) },
                    )
                    val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    infoCol.addView(
                        TextView(context).apply {
                            text = proj.name
                            textSize = 14.5f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                    infoCol.addView(
                        TextView(context).apply {
                            text = "$resolvedPath · ${proj.branch}"
                            textSize = 12f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.MIDDLE
                        },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(2f)
                        },
                    )
                    row.addView(infoCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    if (proj.isPinned) {
                        row.addView(
                            TextView(context).apply {
                                text = L("置顶", "Pinned")
                                textSize = 10.5f
                                typeface = fontMedium
                                setTextColor(p.textSecondary)
                                background = roundedBg(p.bgElevated, dpF(6f))
                                setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
                            },
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            ).apply {
                                marginStart = dp(6f)
                                marginEnd = dp(4f)
                            },
                        )
                    }
                    row.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).apply {
                                marginStart = dp(4f)
                            }
                            setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.9f)))
                        },
                    )
                    projListCard.addView(row)
                }
                if (AppStore.projects.isNotEmpty()) {
                    projListCard.addView(makeDivider(context, p.border, startMarginDp = 41f))
                }
                val createProjRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
                    setOnClickListener {
                        HapticsEngine.selectionTick(it)
                        MonochromeDialog.showCreateProject(context) { name, desc ->
                            val created = AppStore.createProjectRecordOnly(name = name, subtitle = desc)
                            Toast.makeText(
                                context,
                                L("已创建项目至 ${created.workspacePath}", "Created project at ${created.workspacePath}"),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
                createProjRow.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(17f), dp(17f)).apply { marginEnd = dp(10f) }
                        setImageDrawable(AppIconDrawable(AppIcon.PLUS, p.accent, dpF(2.0f)))
                    },
                )
                createProjRow.addView(
                    TextView(context).apply {
                        text = L("新建并托管项目", "Create & Manage Project")
                        textSize = 14.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                )
                projListCard.addView(createProjRow)
                listCol.addView(projListCard)
                addSectionFooter(L("所有项目均映射至宿主机本地路径；修改默认保存路径仅影响后续新建项目。", "All projects map to local paths on your host; changing the default root affects new projects only."))
            }

            SettingsRoute.WORKTREE_LOCATION -> {
                addSectionTitle(L("选择 Worktree 存储方案", "Choose Worktree Location"), topDp = 4f)
                val wtCard = makeCard()
                WorktreeLocationMode.entries.forEachIndexed { idx, mode ->
                    addOptionCheckRow(
                        card = wtCard,
                        rowTitle = mode.label,
                        rowSubtitle = "${mode.pathHint} · ${mode.description}",
                        selected = mode == AppStore.worktreeLocationMode,
                        showDividerAbove = idx > 0,
                    ) { AppStore.setWorktreeLocationMode(mode) }
                }
                listCol.addView(wtCard)
                addSectionFooter(L("变更后对后续新派发的 Worktree 隔离任务生效，已创建的 Worktree 路径保持不变。", "Applies to newly created worktrees; existing worktree paths stay unchanged."))
            }

            SettingsRoute.PROJECT_DETAIL -> {
                val proj = AppStore.editingSettingsProject()
                if (proj == null) {
                    val emptyCard = makeCard()
                    emptyCard.addView(
                        TextView(context).apply {
                            text = L("未找到该项目关联，可能已被移除。", "Project not found; it may have been removed.")
                            textSize = 14f
                            typeface = fontRegular
                            gravity = Gravity.CENTER
                            setTextColor(p.textMuted)
                            setPadding(dp(20f), dp(28f), dp(20f), dp(28f))
                        },
                    )
                    listCol.addView(emptyCard)
                } else {
                    val resolvedPath = proj.workspacePath.ifBlank { AppStore.buildDefaultProjectPath(proj.name) }
                    addSectionTitle(L("目录与分支", "Directory & Branch"), topDp = 4f)
                    val infoCard = makeCard()
                    addNavRow(
                        card = infoCard,
                        icon = AppIcon.EDIT,
                        rowTitle = L("项目名称与说明", "Name & Description"),
                        valueLabel = proj.name,
                        rowSubtitle = proj.subtitle,
                    ) {
                        MonochromeDialog.showEditProject(context, proj)
                    }
                    addNavRow(
                        card = infoCard,
                        icon = AppIcon.FOLDER,
                        rowTitle = L("宿主机保存路径", "Host Directory"),
                        valueLabel = L("修改", "Edit"),
                        rowSubtitle = resolvedPath,
                        showDividerAbove = true,
                    ) {
                        MonochromeDialog.showTextValueEditorDialog(
                            context = context,
                            title = L("宿主机保存路径", "Host Directory"),
                            fieldLabel = L("完整工作区路径", "Full Workspace Path"),
                            initialValue = resolvedPath,
                            hintText = AppStore.buildDefaultProjectPath(proj.name),
                            presets = listOf(
                                AppStore.buildDefaultProjectPath(proj.name),
                                "~/Workspace/${proj.name}",
                                "~/Projects/${proj.name}",
                            ),
                        ) { newPath ->
                            AppStore.updateProjectWorkspacePath(proj.id, newPath)
                            Toast.makeText(context, L("已更新项目保存路径", "Project directory updated"), Toast.LENGTH_SHORT).show()
                        }
                    }
                    addNavRow(
                        card = infoCard,
                        icon = AppIcon.FORK,
                        rowTitle = L("默认基准分支", "Default Base Branch"),
                        valueLabel = proj.branch,
                        showDividerAbove = true,
                    ) {
                        MonochromeDialog.showTextValueEditorDialog(
                            context = context,
                            title = L("默认基准分支", "Default Base Branch"),
                            fieldLabel = L("Git 分支名", "Git Branch Name"),
                            initialValue = proj.branch,
                            hintText = "main / master / develop",
                            presets = listOf("main", "master", "develop", "release"),
                        ) { br ->
                            if (AppStore.updateProjectBranch(proj.id, br)) {
                                Toast.makeText(context, L("基准分支已设为 ${br.trim()}", "Base branch set to ${br.trim()}"), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    listCol.addView(infoCard)

                    addSectionTitle(L("快捷入口与工作区", "Shortcuts & Workspace"))
                    val shortcutCard = makeCard()
                    addSwitchRow(
                        card = shortcutCard,
                        rowTitle = L("在项目列表中置顶", "Pin in Projects List"),
                        checked = proj.isPinned,
                    ) { AppStore.toggleProjectPinned(proj.id) }
                    val isDocked = AppStore.dockItems.any { it.targetId == proj.id }
                    addSwitchRow(
                        card = shortcutCard,
                        rowTitle = L("固定项目到底栏", "Pin Project to Dock"),
                        checked = isDocked,
                        showDividerAbove = true,
                    ) { enabled ->
                        if (enabled) {
                            val tile = PinnableTile(
                                id = "tile_${proj.id}",
                                title = proj.name,
                                subtitle = proj.subtitle.ifBlank { L("项目快捷入口 · ${proj.branch}", "Project shortcut · ${proj.branch}") },
                                badge = L("项目", "Project"),
                                icon = AppIcon.FOLDER,
                                accentColor = proj.accentColor,
                                kind = PinnableKind.PROJECT,
                                targetId = proj.id,
                            )
                            val ok = AppStore.pinTileToDock(tile, AppStore.dockItems.size)
                            if (!ok) {
                                Toast.makeText(
                                    context,
                                    L("底栏已满（最多 ${AppStore.MAX_DOCK_ITEMS} 项）", "Dock is full (max ${AppStore.MAX_DOCK_ITEMS} items)"),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        } else {
                            AppStore.unpinDockItem("dock_${proj.id}")
                        }
                    }
                    val sessCount = AppStore.sessions.count { it.projectId == proj.id && !it.isArchived && it.parentSessionId == null }
                    addNavRow(
                        card = shortcutCard,
                        icon = AppIcon.CHAT,
                        rowTitle = L("打开项目会话空间", "Open Project Workspace"),
                        valueLabel = L("$sessCount 个会话", "$sessCount chats"),
                        showDividerAbove = true,
                    ) { AppStore.openProjectOverview(proj.id, fromProjectsHub = false) }
                    listCol.addView(shortcutCard)

                    addSectionTitle(L("危险操作", "Danger Zone"))
                    val dangerCard = makeCard()
                    val removeRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
                        setOnClickListener {
                            HapticsEngine.destructiveWarning(it)
                            MonochromeDialog.showConfirmDestructive(
                                context = context,
                                title = L("移除「${proj.name}」关联？", "Remove \"${proj.name}\"?"),
                                message = L(
                                    "仅从应用列表移除项目映射，不会删除宿主机 $resolvedPath 中的代码或 Git 历史；原项目会话将安全迁回独立对话。",
                                    "Removes the project from Milo without deleting files or Git history in $resolvedPath. Threads move to standalone chats.",
                                ),
                                confirmLabel = L("移除关联", "Remove"),
                            ) {
                                AppStore.deleteProject(proj.id)
                                Toast.makeText(context, L("已移除项目「${proj.name}」关联", "Removed project \"${proj.name}\""), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    removeRow.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(17f), dp(17f)).apply { marginEnd = dp(10f) }
                            setImageDrawable(AppIconDrawable(AppIcon.TRASH, p.danger, dpF(1.85f)))
                        },
                    )
                    removeRow.addView(
                        TextView(context).apply {
                            text = L("移除项目关联", "Remove Project")
                            textSize = 14.5f
                            typeface = fontMedium
                            setTextColor(p.danger)
                        },
                    )
                    dangerCard.addView(removeRow)
                    listCol.addView(dangerCard)
                }
            }

            SettingsRoute.ABOUT -> {
                val brandCard = makeCard()
                val brandRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
                }
                val brandIconFrame = FrameLayout(context).apply {
                    background = android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        if (p.isDark) intArrayOf(0xFF22242E.toInt(), 0xFF111218.toInt())
                        else intArrayOf(0xFFFBFCFE.toInt(), 0xFFEEF0F6.toInt()),
                    ).apply {
                        cornerRadius = dpF(11f)
                        setStroke(
                            dp(1f),
                            if (p.isDark) 0x29FFFFFF else 0x17000000,
                        )
                    }
                    val pad = dp(3f)
                    setPadding(pad, pad, pad, pad)
                    addView(
                        ImageView(context).apply {
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            setImageDrawable(BotAvatarDrawable(BotAvatarStyle.WISE_OWL, 0xFF171922.toInt()))
                        },
                        FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
                    )
                }
                brandRow.addView(
                    brandIconFrame,
                    LinearLayout.LayoutParams(dp(48f), dp(48f)).apply { marginEnd = dp(14f) },
                )
                val brandCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                brandCol.addView(
                    TextView(context).apply {
                        text = "Milo"
                        textSize = 16f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                    },
                )
                brandCol.addView(
                    TextView(context).apply {
                        text = L("版本 v2.35.8 (Build 79)", "Version v2.35.8 (Build 79)")
                        textSize = 12.5f
                        typeface = fontRegular
                        setTextColor(p.textSecondary)
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(2f)
                    },
                )
                brandRow.addView(brandCol)
                brandCard.addView(brandRow)
                listCol.addView(
                    brandCard,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(4f)
                    },
                )

                addSectionTitle(L("系统与架构", "System & Architecture"))
                val specCard = makeCard()
                addInfoRow(
                    specCard,
                    L("连接模式", "Connection Mode"),
                    if (AppStore.isRemoteConnected) L("宿主机 E2EE 实时通道", "Host E2EE Live Channel") else L("待配对宿主机（支持本地 API Key 直连）", "Host Unpaired (Local API Key Ready)"),
                )
                addInfoRow(specCard, L("当前主机", "Active Host"), activeHost?.name ?: L("未配对", "Unpaired"), showDividerAbove = true)
                addInfoRow(specCard, L("动效与排版引擎", "Physics & Rendering"), L("C++20 弹簧引擎 · 原生 Markdown", "C++20 Spring Engine · Native Markdown"), showDividerAbove = true)
                addInfoRow(specCard, L("隐私与数据边界", "Privacy Boundary"), L("零第三方遥测 · 源码不出宿主", "Zero Telemetry · Source Code Stays on Host"), showDividerAbove = true)
                listCol.addView(specCard)
            }
        }
    }

    private fun buildTogglePill(checked: Boolean): View {
        val p = AppStore.palette
        val track = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42f), dp(24f)).apply { marginStart = dp(10f) }
            background = roundedBg(
                fillColor = if (checked) p.accent else p.segmentedTrackBg,
                radiusPx = dpF(12f),
            )
        }
        val thumb = View(context).apply {
            background = roundedBg(
                fillColor = if (checked) p.onAccent else p.textMuted,
                radiusPx = dpF(9f),
            )
            translationX = if (checked) dpF(18f) else 0f
        }
        track.addView(
            thumb,
            FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(3f)
            },
        )
        return track
    }
}
