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
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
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
            else -> "远程"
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
        MiloToast.show(context, "正在连接…")
        AppStore.connectHostOrOffer(
            hostOrUrl = clean,
            onPendingApproval = { hostName ->
                MiloToast.show(context, "请在电脑「$hostName」上点「允许」")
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
                addSectionTitle("通用与体验", topDp = 4f)
                val generalCard = makeCard()
                addNavRow(
                    card = generalCard,
                    icon = AppIcon.THEME_TOGGLE,
                    rowTitle = "外观与排版",
                    valueLabel = AppStore.themeMode.label,
                ) { AppStore.openSettingsRoute(SettingsRoute.APPEARANCE) }
                addNavRow(
                    card = generalCard,
                    icon = AppIcon.ZAP,
                    rowTitle = "通知与后台连接",
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.NOTIFICATIONS) }
                addNavRow(
                    card = generalCard,
                    icon = AppIcon.PANEL,
                    rowTitle = "触感与功能入口",
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.INTERACTION) }
                listCol.addView(generalCard)

                addSectionTitle("代理与工作区")
                val agentCard = makeCard()
                addNavRow(
                    card = agentCard,
                    icon = AppIcon.DEVICES,
                    rowTitle = "连接电脑",
                    valueLabel = if (AppStore.isRemoteConnected) (activeHost?.name ?: "已连接") else "未连接",
                ) { AppStore.openSettingsRoute(SettingsRoute.HOSTS) }
                addNavRow(
                    card = agentCard,
                    icon = AppIcon.USAGE,
                    rowTitle = "提供商与订阅用量",
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.SUBSCRIPTIONS) }
                addNavRow(
                    card = agentCard,
                    icon = AppIcon.FOLDER,
                    rowTitle = "项目管理",
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.PROJECT_MANAGEMENT) }
                addNavRow(
                    card = agentCard,
                    icon = AppIcon.SPARKLE,
                    rowTitle = "默认模型与执行偏好",
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.EXECUTION) }
                listCol.addView(agentCard)

                addSectionTitle("数据与关于")
                val aboutCard = makeCard()
                addNavRow(
                    card = aboutCard,
                    icon = AppIcon.ARCHIVE,
                    rowTitle = "数据、归档与缓存",
                ) { AppStore.openSettingsRoute(SettingsRoute.DATA_STORAGE) }
                addNavRow(
                    card = aboutCard,
                    icon = AppIcon.CODE,
                    rowTitle = "关于 Milo",
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.ABOUT) }
                listCol.addView(aboutCard)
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
                        text = if (isConnected) activeHost!!.name else "未连接电脑"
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
                            isConnected && transportShort.isNotEmpty() -> "已连接 · $transportShort"
                            isConnected -> "已连接"
                            else -> "未连接"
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
                    makeActionButton("扫码", AppIcon.CAMERA, primary = true, desc = "扫码连接电脑") {
                        launchQrScannerAndConnect()
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
                )
                actionsRow.addView(
                    makeActionButton("输地址", null, primary = false, desc = "手动输入电脑地址连接") {
                        openManualAddressDialog()
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
                )
                actionsRow.addView(
                    makeActionButton("SSH 登录", null, primary = false, desc = "SSH 登录") {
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
                            text = "发现「${parsedOffer.name}」"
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
                            text = "一键连接"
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
                        text = "附近电脑"
                        textSize = 12f
                        typeface = fontSemibold
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                nearbyHead.addView(
                    TextView(context).apply {
                        text = if (isScanningNearby) "搜索中…" else "刷新"
                        textSize = 12f
                        typeface = fontMedium
                        setTextColor(if (isScanningNearby) p.textMuted else p.accent)
                        contentDescription = "刷新附近电脑"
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
                            text = if (isScanningNearby) "正在搜索附近电脑…" else "暂未发现同 Wi-Fi 电脑"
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
                                text = "连接"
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
                    addSectionTitle("我的电脑")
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
                                isSwitchingThis -> "切换中 ${sw.progress}%"
                                dev.isCurrent && AppStore.isRemoteConnected -> "已连接"
                                dev.isCurrent -> "当前"
                                isWarm -> "秒切就绪"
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
                        text = "高级设置"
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
                    addAdvancedNavRow(title = "手动输入地址（IP / Tailscale）") {
                        openManualAddressDialog()
                    }

                    // 5.2 Relay URL
                    addAdvancedNavRow(
                        title = "中继地址",
                        valueText = AppStore.activeRelayUrl.ifBlank { "未配置" },
                    ) {
                        MonochromeDialog.showTextValueEditorDialog(
                            context = context,
                            title = "中继地址",
                            fieldLabel = "自定义中继服务器",
                            initialValue = AppStore.activeRelayUrl,
                            hintText = "wss://relay.example.com/v1/relay/host",
                            confirmLabel = "保存",
                        ) { urlVal ->
                            AppStore.configureRelay(urlVal) { ok ->
                                MiloToast.show(context, if (ok) "已保存中继地址" else "保存失败")
                            }
                        }
                    }

                    // 5.3 Paste pairing link
                    addAdvancedNavRow(title = "粘贴连接链接") {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                        if (!MiloOfferCodec.isOfferInput(clip)) {
                            MiloToast.show(context, "剪贴板里没有找到连接链接")
                        } else {
                            connectOfferOrEndpoint(clip)
                        }
                    }

                    // 5.4 Cross-device visibility
                    addSwitchRow(
                        card = advCard,
                        rowTitle = "显示其他电脑对话",
                        checked = AppStore.showOtherDevices,
                        showDividerAbove = true,
                    ) { AppStore.setShowOtherDevices(it) }

                    // 5.5 Safety verification code
                    addInfoRow(
                        card = advCard,
                        keyLabel = "安全码",
                        valLabel = AppStore.activeSafetyCode.ifBlank { "未连接" },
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
                                    title = "移除其他电脑",
                                    message = "将移除除当前外已保存的其他电脑记录。",
                                    confirmLabel = "移除",
                                ) {
                                    val removed = AppStore.signOutOtherDevices()
                                    MiloToast.show(context, "已移除 $removed 台其他电脑")
                                }
                            }
                        }
                        removeRow.addView(
                            TextView(context).apply {
                                text = "移除其他电脑"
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
                addSectionTitle("CLI 通道 · ${activeHost?.name ?: "主机"}", topDp = 4f)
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
                                Toast.makeText(context, "至少需保留一个启用中的提供商", Toast.LENGTH_SHORT).show()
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
                    titleCol.addView(
                        TextView(context).apply {
                            text = sub.provider
                            textSize = 14.5f
                            typeface = fontSemibold
                            setTextColor(p.textPrimary)
                        },
                    )
                    titleCol.addView(
                        TextView(context).apply {
                            text = sub.planLabel
                            textSize = 11.5f
                            typeface = fontRegular
                            setTextColor(if (sub.isEnabled) p.textSecondary else p.textMuted)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                    topRow.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    val pctColor = when {
                        !sub.authenticated || !sub.isEnabled -> p.textMuted
                        !sub.hasQuotaWindow -> p.accent
                        sub.windowRemainingPercent <= 20 -> p.danger
                        sub.windowRemainingPercent <= 45 -> p.warning
                        else -> p.accent
                    }
                    val providerCfg = AppStore.providerConfigs[sub.provider]
                    val hasCustomCfg = providerCfg?.hasApiKey == true || !providerCfg?.baseUrl.isNullOrBlank()
                    topRow.addView(
                        TextView(context).apply {
                            text = if (hasCustomCfg) "已配置" else "配置Key"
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
                            marginEnd = dp(8f)
                        },
                    )
                    topRow.addView(
                        TextView(context).apply {
                            text = when {
                                !sub.authenticated -> "未登录"
                                !sub.isEnabled -> "已停用"
                                !sub.hasQuotaWindow -> "按需"
                                else -> "${sub.windowRemainingPercent}%"
                            }
                            textSize = 12.5f
                            typeface = fontSemibold
                            setTextColor(pctColor)
                        },
                    )
                    topRow.addView(buildTogglePill(sub.isEnabled))
                    rowCol.addView(topRow)

                    val barWrap = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(41f), dp(8f), 0, 0)
                    }
                    if (sub.authenticated && sub.hasQuotaWindow && sub.quotaWindows.isNotEmpty()) {
                        sub.quotaWindows.forEach { win ->
                            val winColor = when {
                                !sub.isEnabled -> p.textMuted
                                win.remainingPercent <= 20 -> p.danger
                                win.remainingPercent <= 45 -> p.warning
                                else -> p.accent
                            }
                            val winHead = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            winHead.addView(
                                TextView(context).apply {
                                    text = win.label
                                    textSize = 11.5f
                                    typeface = fontMedium
                                    setTextColor(p.textSecondary)
                                },
                                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                            )
                            if (win.resetLabel.isNotBlank()) {
                                winHead.addView(
                                    TextView(context).apply {
                                        text = win.resetLabel
                                        textSize = 11f
                                        typeface = fontRegular
                                        setTextColor(p.textMuted)
                                    },
                                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                        marginEnd = dp(8f)
                                    },
                                )
                            }
                            winHead.addView(
                                TextView(context).apply {
                                    text = "${win.remainingPercent}%"
                                    textSize = 11.5f
                                    typeface = fontSemibold
                                    setTextColor(winColor)
                                },
                            )
                            barWrap.addView(winHead)

                            val winTrack = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                background = roundedBg(p.bgElevated, dpF(3f))
                            }
                            val winPct = if (sub.isEnabled) win.remainingPercent.coerceIn(0, 100).toFloat() else 0f
                            if (winPct > 0f) {
                                winTrack.addView(
                                    View(context).apply { background = roundedBg(winColor, dpF(3f)) },
                                    LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, winPct),
                                )
                            }
                            if (100f - winPct > 0f) {
                                winTrack.addView(
                                    View(context),
                                    LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 100f - winPct),
                                )
                            }
                            barWrap.addView(
                                winTrack,
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(4.5f)).apply {
                                    topMargin = dp(3f)
                                    bottomMargin = dp(7f)
                                },
                            )
                        }
                        val verSuffix = if (sub.versionLabel.isNotBlank() && !sub.cliLabel.contains(sub.versionLabel)) " (${sub.versionLabel})" else ""
                        val detailSuffix = if (sub.authDetail.isNotBlank()) " · ${sub.authDetail}" else ""
                        barWrap.addView(
                            TextView(context).apply {
                                text = "${sub.cliLabel}$verSuffix$detailSuffix"
                                textSize = 11.5f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                    } else {
                        val barTrack = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            background = roundedBg(p.bgElevated, dpF(3f))
                        }
                        val pct = when {
                            !sub.authenticated || !sub.isEnabled -> 0f
                            !sub.hasQuotaWindow -> 100f
                            else -> sub.windowRemainingPercent.coerceIn(0, 100).toFloat()
                        }
                        if (pct > 0f) {
                            barTrack.addView(
                                View(context).apply { background = roundedBg(pctColor, dpF(3f)) },
                                LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, pct),
                            )
                        }
                        if (100f - pct > 0f) {
                            barTrack.addView(
                                View(context),
                                LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 100f - pct),
                            )
                        }
                        barWrap.addView(
                            barTrack,
                            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(4f)).apply {
                                bottomMargin = dp(5f)
                            },
                        )
                        val verSuffix = if (sub.versionLabel.isNotBlank() && !sub.cliLabel.contains(sub.versionLabel)) " (${sub.versionLabel})" else ""
                        val authBadge = if (sub.windowResetLabel.isNotBlank()) sub.windowResetLabel else sub.authDetail
                        barWrap.addView(
                            TextView(context).apply {
                                text = "${sub.cliLabel}$verSuffix · $authBadge"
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
                    gravity = Gravity.CENTER
                    setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
                    setOnClickListener {
                        HapticsEngine.confirmAction(it)
                        Toast.makeText(context, "正在同步宿主订阅用量…", Toast.LENGTH_SHORT).show()
                        AppStore.refreshHostSubscriptionsAsync { ok, activeCount ->
                            post {
                                val msg = if (ok) {
                                    "已同步宿主 $activeCount 条 CLI 订阅通道"
                                } else {
                                    "未能连接宿主机，当前显示本地缓存"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                syncRow.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).apply { marginEnd = dp(6f) }
                        setImageDrawable(AppIconDrawable(AppIcon.SPARKLE, p.accent, dpF(1.85f)))
                    },
                )
                syncRow.addView(
                    TextView(context).apply {
                        text = "刷新宿主订阅与额度状态"
                        textSize = 14f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                )
                refreshCard.addView(syncRow)
                listCol.addView(
                    refreshCard,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(12f)
                    },
                )
                addSectionFooter("手机端直接复用宿主机已登录的 Claude Code、Codex 与 Antigravity CLI 会员订阅。")
            }

            SettingsRoute.EXECUTION -> {
                addSectionTitle("模型与安全策略", topDp = 4f)
                val policyCard = makeCard()
                val defEffortLabel = AppStore.formattedEffortLabel(
                    AppStore.defaultProviderName,
                    AppStore.defaultModelName,
                    AppStore.defaultReasoningEffort,
                )
                addNavRow(
                    card = policyCard,
                    icon = AppIcon.SPARKLE,
                    rowTitle = "默认模型与推理",
                    valueLabel = if (defEffortLabel.isEmpty()) {
                        AppStore.defaultModelName
                    } else {
                        "${AppStore.defaultModelName} · $defEffortLabel"
                    },
                ) { AppStore.openSettingsRoute(SettingsRoute.DEFAULT_MODEL) }
                addNavRow(
                    card = policyCard,
                    icon = AppIcon.LOCK,
                    rowTitle = "新会话默认权限",
                    valueLabel = AppStore.defaultModelPermission.label,
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.DEFAULT_PERMISSION) }
                listCol.addView(policyCard)

                addSectionTitle("会话运行中发送方式")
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

                addSectionTitle("代码工作区隔离")
                val isoCard = makeCard()
                val isolationOptions = listOf(
                    WorkspaceIsolationMode.WORKTREE to "为并行任务自动创建独立 Git Worktree，互不污染主分支",
                    WorkspaceIsolationMode.LOCAL to "直接在宿主机当前分支执行修改，适合单线快速迭代",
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
                addSectionFooter("以上默认值仅作用于新发起的对话；已有会话仍可在输入框胶囊内单独切换。")
            }

            SettingsRoute.DEFAULT_MODEL -> {
                val activeOpt = AppStore.modelOptionFor(AppStore.defaultProviderName, AppStore.defaultModelName)
                val supportedEfforts = activeOpt?.supportedEfforts
                    ?: listOf(
                        com.nexusai.app.model.ReasoningEffort.LOW,
                        com.nexusai.app.model.ReasoningEffort.MEDIUM,
                        com.nexusai.app.model.ReasoningEffort.HIGH,
                    )

                addSectionTitle("默认推理强度", topDp = 4f)
                val effortCard = makeCard()
                if (supportedEfforts.isEmpty()) {
                    addOptionCheckRow(
                        card = effortCard,
                        rowTitle = "内置自适应思考档位",
                        rowSubtitle = "当前模型由引擎动态调控思考深度，无需手动设定",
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
                        rowTitle = "Fast 极速输出通道",
                        rowSubtitle = activeOpt.fastModeHint.ifEmpty { "开启后优先分配低延迟算力通道" },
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
                                rowSubtitle = opt.tag,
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
                addSectionTitle("代理工具执行权限", topDp = 4f)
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
                addSectionFooter("控制宿主机 CLI 在修改文件、运行 Shell 命令或外部调用前是否需要手机端确认拦截。")
            }

            SettingsRoute.APPEARANCE -> {
                addSectionTitle("主题模式", topDp = 4f)
                val themeCard = makeCard()
                val themeRows = listOf(
                    ThemeMode.SYSTEM to "自动跟随系统深浅色外观切换",
                    ThemeMode.LIGHT to "浅灰画布搭配纯净白内容卡片",
                    ThemeMode.DARK to "柔和暗灰低眩光夜间对比度",
                )
                themeRows.forEachIndexed { idx, (mode, desc) ->
                    val badge = if (mode == ThemeMode.SYSTEM && AppStore.themeMode == ThemeMode.SYSTEM) {
                        if (AppStore.isDarkMode) "当前深色" else "当前浅色"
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

                addSectionTitle("主题颜色")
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
                        text = "未读提醒 · 推理中"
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
                        text = android.text.SpannableString("引用链接.swift").apply {
                            setSpan(android.text.style.UnderlineSpan(), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        textSize = 12.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                )
                previewCanvas.addView(previewStatusRow)
                previewCanvas.addView(
                    TextView(context).apply {
                        text = "模型回复：未读点、推理轨迹与链接将随主题色同步切换。"
                        textSize = 13.5f
                        typeface = fontRegular
                        setTextColor(p.textPrimary)
                    },
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8f)
                    },
                )
                val userPreviewPill = TextView(context).apply {
                    text = "我的发送气泡"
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
                            0xFF0D0D0F.toInt()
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
                    "当前：曜石黑（默认）"
                } else {
                    "当前：${AppStore.userBubblePreset.label}"
                }
                customTitleCol.addView(
                    TextView(context).apply {
                        text = "自定义主题颜色"
                        textSize = 14.5f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                    },
                )
                customTitleCol.addView(
                    TextView(context).apply {
                        text = "$activeTitle · 自动匹配文字反差"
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

                addSectionTitle("会话阅读排版")
                val readingCard = makeCard()
                val scaleFactor = AppStore.chatFontScale.scaleFactor
                val previewBox = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundedBg(p.bgElevated, dpF(13f))
                    setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                }
                previewBox.addView(
                    TextView(context).apply {
                        text = "排版预览 · ${AppStore.chatFontScale.label}"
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
                            text = "已应用 **${AppStore.chatFontScale.label}** 字号；行内代码 `git worktree` 与 Markdown 列表将按此比例缩放。",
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
                    blockTitle = "会话正文字号",
                    items = ChatFontScale.entries.map { it to it.label },
                    selected = AppStore.chatFontScale,
                ) { AppStore.setChatFontScale(it) }
                addSwitchRow(
                    card = readingCard,
                    rowTitle = "代码块自动折行",
                    rowSubtitle = "关闭后改为横向滑动查看完整超长代码行",
                    checked = AppStore.codeWordWrap,
                    showDividerAbove = true,
                ) { AppStore.setCodeWordWrap(it) }
                listCol.addView(readingCard)
            }

            SettingsRoute.NOTIFICATIONS -> {
                addSectionTitle("任务推送提醒", topDp = 4f)
                val pushCard = makeCard()
                addSwitchRow(
                    card = pushCard,
                    rowTitle = "待确认拦截提醒",
                    rowSubtitle = "宿主 CLI 卡在权限确认时立即推送到手机",
                    checked = AppStore.notifyOnApprovalRequired,
                ) { AppStore.setNotifyOnApprovalRequired(it) }
                addSwitchRow(
                    card = pushCard,
                    rowTitle = "任务完成与异常提醒",
                    rowSubtitle = "长任务或定时任务结束、出错时发送通知",
                    checked = AppStore.notifyOnTaskComplete,
                    showDividerAbove = true,
                ) { AppStore.setNotifyOnTaskComplete(it) }
                listCol.addView(pushCard)

                addSectionTitle("连接保活")
                val connCard = makeCard()
                addSwitchRow(
                    card = connCard,
                    rowTitle = "后台流式保活",
                    rowSubtitle = "切出应用后维持与宿主的流式响应通道",
                    checked = AppStore.keepBackgroundStreamAlive,
                ) { AppStore.setKeepBackgroundStreamAlive(it) }
                listCol.addView(connCard)
                addSectionFooter("关闭后台保活可降低驻留功耗；重新打开应用时会自动向宿主机补全断点输出。")
            }

            SettingsRoute.INTERACTION -> {
                addSectionTitle("触觉反馈", topDp = 4f)
                val hapticsCard = makeCard()
                addSwitchRow(
                    card = hapticsCard,
                    rowTitle = "线性马达触觉反馈",
                    rowSubtitle = "调节思考强度与界面微操的线性马达震感",
                    checked = AppStore.hapticsEnabled,
                ) { enabled ->
                    AppStore.setHapticsEnabled(enabled)
                    if (enabled) HapticsEngine.confirmAction(this)
                }
                listCol.addView(hapticsCard)

                addSectionTitle("小程序唤起方式")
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
                addSectionTitle("对话归档", topDp = 4f)
                val archiveCard = makeCard()
                addNavRow(
                    card = archiveCard,
                    icon = AppIcon.ARCHIVE,
                    rowTitle = "已归档对话",
                    valueLabel = "$archiveCount 条会话",
                ) { AppStore.openSettingsRoute(SettingsRoute.ARCHIVED_SESSIONS) }
                listCol.addView(archiveCard)

                addSectionTitle("手机本机存储")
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
                            if (cleared) "已清理手机本地临时缓存（宿主机数据不受影响）" else "当前暂无可清理的本地缓存",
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
                        text = "清理手机本地缓存"
                        textSize = 14.5f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                    },
                )
                cacheCol.addView(
                    TextView(context).apply {
                        text = "仅清除图片缩略图与临时渲染缓存"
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
                addSectionFooter("源码、工作区分支与完整会话记录均保存在个人电脑/宿主机上，手机端仅缓存临时视图索引。")
            }

            SettingsRoute.ARCHIVED_SESSIONS -> {
                val archived = AppStore.archivedSessions()
                addSectionTitle("已归档会话 (${archived.size})", topDp = 4f)
                val archivedCard = makeCard()
                if (archived.isEmpty()) {
                    archivedCard.addView(
                        TextView(context).apply {
                            text = "暂无已归档对话\n在侧栏或会话右上角菜单归档的对话会收纳于此。"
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
                                val lockTag = if (sess.isLocked) "已锁定 · " else ""
                                text = "$lockTag${sess.groupLabel} · ${sess.messages.size} 条消息"
                                textSize = 12f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                        row.addView(infoCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        if (sess.isLocked) {
                            row.addView(
                                TextView(context).apply {
                                    text = "解锁"
                                    textSize = 12f
                                    typeface = fontMedium
                                    setTextColor(p.textSecondary)
                                    background = roundedBg(p.bgElevated, dpF(8f), dp(0.5f).coerceAtLeast(1), p.border)
                                    setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
                                    setOnClickListener {
                                        HapticsEngine.confirmAction(it)
                                        AppStore.toggleSessionLocked(sess.id)
                                        Toast.makeText(context, "已解除「${sess.title}」锁定", Toast.LENGTH_SHORT).show()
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
                                text = "恢复"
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
                                    Toast.makeText(context, "已恢复「${sess.title}」", Toast.LENGTH_SHORT).show()
                                }
                            },
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            ).apply { marginStart = dp(6f) },
                        )
                        row.addView(
                            TextView(context).apply {
                                text = "删除"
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
                                        Toast.makeText(context, "该聊天已锁定，请先点击左侧「解锁」后再删除", Toast.LENGTH_SHORT).show()
                                    } else {
                                        HapticsEngine.destructiveWarning(it)
                                        MonochromeDialog.showConfirmDestructive(
                                            context = context,
                                            title = "彻底删除「${sess.title}」？",
                                            message = "删除后无法恢复该归档对话中的消息记录。",
                                            confirmLabel = "彻底删除",
                                        ) {
                                            AppStore.deleteSession(sess.id)
                                            Toast.makeText(context, "已彻底删除归档对话", Toast.LENGTH_SHORT).show()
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
                addSectionTitle("默认存储路径", topDp = 4f)
                val pathCard = makeCard()
                addNavRow(
                    card = pathCard,
                    icon = AppIcon.FOLDER,
                    rowTitle = "新项目默认保存路径",
                    valueLabel = AppStore.defaultProjectsRootPath,
                    rowSubtitle = "新建项目默认创建于 ${AppStore.defaultProjectsRootPath}/<项目名>",
                ) {
                    MonochromeDialog.showTextValueEditorDialog(
                        context = context,
                        title = "新项目默认保存路径",
                        fieldLabel = "宿主机工作区根目录",
                        initialValue = AppStore.defaultProjectsRootPath,
                        hintText = "例如：~/Workspace 或 /srv/repos",
                        presets = listOf("~/Workspace", "~/Projects", "~/Documents", "~/Code", "/srv/repos"),
                    ) { newPath ->
                        AppStore.setDefaultProjectsRootPath(newPath)
                        Toast.makeText(
                            context,
                            "默认保存路径已设为 ${AppStore.defaultProjectsRootPath}",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                addNavRow(
                    card = pathCard,
                    icon = AppIcon.FORK,
                    rowTitle = "Worktree 目录位置",
                    valueLabel = AppStore.worktreeLocationMode.label,
                    rowSubtitle = AppStore.worktreeLocationMode.pathHint,
                    showDividerAbove = true,
                ) { AppStore.openSettingsRoute(SettingsRoute.WORKTREE_LOCATION) }
                listCol.addView(pathCard)

                addSectionTitle("仓库与分支策略")
                val gitCard = makeCard()
                addNavRow(
                    card = gitCard,
                    icon = AppIcon.CODE,
                    rowTitle = "新分支命名前缀",
                    valueLabel = AppStore.defaultBranchPrefix,
                ) {
                    MonochromeDialog.showTextValueEditorDialog(
                        context = context,
                        title = "新分支命名前缀",
                        fieldLabel = "Git 分支前缀",
                        initialValue = AppStore.defaultBranchPrefix,
                        hintText = "例如：feat/ 或 ai/",
                        presets = listOf("feat/", "ai/", "dev/", "fix/", "task/"),
                    ) { prefix ->
                        AppStore.setDefaultBranchPrefix(prefix)
                        Toast.makeText(
                            context,
                            "新分支前缀已设为 ${AppStore.defaultBranchPrefix}",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                addSwitchRow(
                    card = gitCard,
                    rowTitle = "新建项目自动初始化 Git",
                    rowSubtitle = "在宿主机创建新项目时自动执行 git init 与初始提交",
                    checked = AppStore.autoInitGitOnCreate,
                    showDividerAbove = true,
                ) { AppStore.setAutoInitGitOnCreate(it) }
                addSwitchRow(
                    card = gitCard,
                    rowTitle = "检出前自动同步远端",
                    rowSubtitle = "创建 Worktree 或新分支前自动拉取最新远端基准",
                    checked = AppStore.autoPullBeforeWorktree,
                    showDividerAbove = true,
                ) { AppStore.setAutoPullBeforeWorktree(it) }
                listCol.addView(gitCard)

                addSectionTitle("已托管项目 (${AppStore.projects.size})")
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
                                text = "置顶"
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
                                "已创建项目至 ${created.workspacePath}",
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
                        text = "新建并托管项目"
                        textSize = 14.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                )
                projListCard.addView(createProjRow)
                listCol.addView(projListCard)
                addSectionFooter("所有项目均映射至宿主机本地路径；修改默认保存路径仅影响后续新建项目。")
            }

            SettingsRoute.WORKTREE_LOCATION -> {
                addSectionTitle("选择 Worktree 存储方案", topDp = 4f)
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
                addSectionFooter("变更后对后续新派发的 Worktree 隔离任务生效，已创建的 Worktree 路径保持不变。")
            }

            SettingsRoute.PROJECT_DETAIL -> {
                val proj = AppStore.editingSettingsProject()
                if (proj == null) {
                    val emptyCard = makeCard()
                    emptyCard.addView(
                        TextView(context).apply {
                            text = "未找到该项目关联，可能已被移除。"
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
                    addSectionTitle("目录与分支", topDp = 4f)
                    val infoCard = makeCard()
                    addNavRow(
                        card = infoCard,
                        icon = AppIcon.EDIT,
                        rowTitle = "项目名称与说明",
                        valueLabel = proj.name,
                        rowSubtitle = proj.subtitle.ifBlank { "点击编辑名称与说明" },
                    ) {
                        MonochromeDialog.showEditProject(context, proj)
                    }
                    addNavRow(
                        card = infoCard,
                        icon = AppIcon.FOLDER,
                        rowTitle = "宿主机保存路径",
                        valueLabel = "修改",
                        rowSubtitle = resolvedPath,
                        showDividerAbove = true,
                    ) {
                        MonochromeDialog.showTextValueEditorDialog(
                            context = context,
                            title = "宿主机保存路径",
                            fieldLabel = "完整工作区路径",
                            initialValue = resolvedPath,
                            hintText = AppStore.buildDefaultProjectPath(proj.name),
                            presets = listOf(
                                AppStore.buildDefaultProjectPath(proj.name),
                                "~/Workspace/${proj.name}",
                                "~/Projects/${proj.name}",
                            ),
                        ) { newPath ->
                            AppStore.updateProjectWorkspacePath(proj.id, newPath)
                            Toast.makeText(context, "已更新项目保存路径", Toast.LENGTH_SHORT).show()
                        }
                    }
                    addNavRow(
                        card = infoCard,
                        icon = AppIcon.FORK,
                        rowTitle = "默认基准分支",
                        valueLabel = proj.branch,
                        rowSubtitle = "发起新会话或 Worktree 时的参考基准分支",
                        showDividerAbove = true,
                    ) {
                        MonochromeDialog.showTextValueEditorDialog(
                            context = context,
                            title = "默认基准分支",
                            fieldLabel = "Git 分支名",
                            initialValue = proj.branch,
                            hintText = "main / master / develop",
                            presets = listOf("main", "master", "develop", "release"),
                        ) { br ->
                            if (AppStore.updateProjectBranch(proj.id, br)) {
                                Toast.makeText(context, "基准分支已设为 ${br.trim()}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    listCol.addView(infoCard)

                    addSectionTitle("快捷入口与工作区")
                    val shortcutCard = makeCard()
                    addSwitchRow(
                        card = shortcutCard,
                        rowTitle = "在项目列表中置顶",
                        rowSubtitle = "优先展示在侧栏目录与项目中心顶部",
                        checked = proj.isPinned,
                    ) { AppStore.toggleProjectPinned(proj.id) }
                    val isDocked = AppStore.dockItems.any { it.targetId == proj.id }
                    addSwitchRow(
                        card = shortcutCard,
                        rowTitle = "固定项目到底栏",
                        rowSubtitle = "在底部悬浮导航栏一键直达该项目会话",
                        checked = isDocked,
                        showDividerAbove = true,
                    ) { enabled ->
                        if (enabled) {
                            val tile = PinnableTile(
                                id = "tile_${proj.id}",
                                title = proj.name,
                                subtitle = proj.subtitle.ifBlank { "项目快捷入口 · ${proj.branch}" },
                                badge = "项目",
                                icon = AppIcon.FOLDER,
                                accentColor = proj.accentColor,
                                kind = PinnableKind.PROJECT,
                                targetId = proj.id,
                            )
                            val ok = AppStore.pinTileToDock(tile, AppStore.dockItems.size)
                            if (!ok) {
                                Toast.makeText(
                                    context,
                                    "底栏已满（最多 ${AppStore.MAX_DOCK_ITEMS} 项）",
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
                        rowTitle = "打开项目会话空间",
                        valueLabel = "$sessCount 个会话",
                        showDividerAbove = true,
                    ) { AppStore.openProjectOverview(proj.id, fromProjectsHub = false) }
                    listCol.addView(shortcutCard)

                    addSectionTitle("危险操作")
                    val dangerCard = makeCard()
                    val removeRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
                        setOnClickListener {
                            HapticsEngine.destructiveWarning(it)
                            MonochromeDialog.showConfirmDestructive(
                                context = context,
                                title = "移除「${proj.name}」关联？",
                                message = "仅从应用列表移除项目映射，不会删除宿主机 $resolvedPath 中的代码或 Git 历史；原项目会话将安全迁回独立对话。",
                                confirmLabel = "移除关联",
                            ) {
                                AppStore.deleteProject(proj.id)
                                Toast.makeText(context, "已移除项目「${proj.name}」关联", Toast.LENGTH_SHORT).show()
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
                            text = "移除项目关联"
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
                val brandIcon = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setImageDrawable(BotAvatarDrawable(BotAvatarStyle.WISE_OWL, 0xFF171922.toInt()))
                }
                brandRow.addView(
                    brandIcon,
                    LinearLayout.LayoutParams(dp(46f), dp(46f)).apply { marginEnd = dp(14f) },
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
                        text = "版本 v2.35.2 (Build 73)"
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

                addSectionTitle("系统与架构")
                val specCard = makeCard()
                addInfoRow(
                    specCard,
                    "连接模式",
                    if (AppStore.isRemoteConnected) "宿主机 E2EE 实时通道" else "待配对宿主机（支持本地 API Key 直连）",
                )
                addInfoRow(specCard, "当前主机", activeHost?.name ?: "未配对", showDividerAbove = true)
                addInfoRow(specCard, "动效与排版引擎", "C++20 弹簧引擎 · 原生 Markdown", showDividerAbove = true)
                addInfoRow(specCard, "隐私与数据边界", "零第三方遥测 · 源码不出宿主", showDividerAbove = true)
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
