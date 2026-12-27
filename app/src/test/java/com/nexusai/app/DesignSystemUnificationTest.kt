package com.nexusai.app

import com.nexusai.app.core.AppTheme
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.miloPressRippleColor
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.UserBubblePreset
import com.nexusai.app.state.AppStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Milo Design System v2.0 regression & source-invariant test suite.
 * Locks unified tokens, pure neutral surfaces, motion physics, switch/toast/popover convergence,
 * and typography floor across the entire Android UI layer.
 */
class DesignSystemUnificationTest {

    private fun resolveAppJavaRoot(): File {
        val candidates = listOf(
            File("src/main/java/com/nexusai/app"),
            File("app/src/main/java/com/nexusai/app"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main/java/com/nexusai/app from ${File(".").absolutePath}")
    }

    private fun collectKotlinFiles(vararg subdirs: String): List<File> {
        val root = resolveAppJavaRoot()
        return subdirs.flatMap { sub ->
            val dir = File(root, sub)
            if (!dir.isDirectory) emptyList()
            else dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
    }

    private fun assertPureNeutral(name: String, argb: Int) {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        assertTrue(
            "$name must be pure achromatic neutral (R==G==B), got #${argb.toUInt().toString(16).uppercase()}",
            r == g && g == b,
        )
    }

    @Test
    fun unifiedSemanticTokensMatchCrossPlatformSpec() {
        val light = AppTheme.Light
        val dark = AppTheme.Dark

        // Danger unified with macOS & Linux
        assertEquals(0xFFE53935.toInt(), light.danger)
        assertEquals(0xFFFF5147.toInt(), dark.danger)
        assertEquals(0x1CE53935, light.dangerSoft)
        assertEquals(0x29FF5147, dark.dangerSoft)
        assertEquals(0xFFFFFFFF.toInt(), light.onDanger)
        assertEquals(0xFFFFFFFF.toInt(), dark.onDanger)

        // Success unified across all status indicators
        assertEquals(0xFF0F8A68.toInt(), light.success)
        assertEquals(0xFF19C396.toInt(), dark.success)
        assertEquals(0x1C0F8A68, light.successSoft)
        assertEquals(0x2919C396, dark.successSoft)

        // Warning & Caution
        assertEquals(0xFFD97706.toInt(), light.warning)
        assertEquals(0xFFF59E0B.toInt(), dark.warning)
        assertEquals(0x1CD97706, light.warningSoft)
        assertEquals(0x29F59E0B, dark.warningSoft)
        assertEquals(0xFFEA580C.toInt(), light.caution)
        assertEquals(0xFFFB923C.toInt(), dark.caution)

        // accentSoft alpha: 11% (0x1C) light, 16% (0x29) dark
        assertEquals(0x1C, (light.accentSoft ushr 24) and 0xFF)
        assertEquals(0x29, (dark.accentSoft ushr 24) and 0xFF)

        // Interactive hover/pressed neutrals
        assertEquals(0x0C0D0D0D, light.bgHover)
        assertEquals(0x130D0D0D, light.bgPressed)
        assertEquals(0x0FFFFFFF, dark.bgHover)
        assertEquals(0x1AFFFFFF, dark.bgPressed)

        // Pure neutral surfaces (zero blue-slate tint)
        for ((label, pal) in listOf("Light" to light, "Dark" to dark)) {
            assertPureNeutral("$label.bgPrimary", pal.bgPrimary)
            assertPureNeutral("$label.bgSurface", pal.bgSurface)
            assertPureNeutral("$label.bgElevated", pal.bgElevated)
            assertPureNeutral("$label.bgChat", pal.bgChat)
            assertPureNeutral("$label.botBubbleIn", pal.botBubbleIn)
            assertPureNeutral("$label.composerBg", pal.composerBg)
            assertPureNeutral("$label.textPrimary", pal.textPrimary)
            assertPureNeutral("$label.textSecondary", pal.textSecondary)
            assertPureNeutral("$label.textMuted", pal.textMuted)
            assertPureNeutral("$label.border", pal.border)
            assertPureNeutral("$label.borderStrong", pal.borderStrong)
            assertPureNeutral("$label.bgHover", pal.bgHover)
            assertPureNeutral("$label.bgPressed", pal.bgPressed)
        }
    }

    @Test
    fun appStoreDynamicAccentSoftMatchesUnifiedAlpha() {
        val prevMode = AppStore.themeMode
        val prevPreset = AppStore.userBubblePreset
        try {
            AppStore.setUserBubblePreset(UserBubblePreset.OCEAN_BLUE)

            AppStore.setThemeMode(ThemeMode.LIGHT)
            assertEquals(0x1C, (AppStore.palette.accentSoft ushr 24) and 0xFF)

            AppStore.setThemeMode(ThemeMode.DARK)
            assertEquals(0x29, (AppStore.palette.accentSoft ushr 24) and 0xFF)
        } finally {
            AppStore.setThemeMode(prevMode)
            AppStore.setUserBubblePreset(prevPreset)
        }
    }

    @Test
    fun motionRadiiAndTypographyConstantsMatchDesignSystemV2() {
        // Motion timings & spring specs
        assertEquals(80L, MiloMotion.PRESS_DOWN_MS)
        assertEquals(140L, MiloMotion.PRESS_UP_MS)
        assertEquals(160L, MiloMotion.QUICK_MS)
        assertEquals(180L, MiloMotion.STANDARD_MS)
        assertEquals(180L, MiloMotion.SHEET_EXIT_MS)
        assertEquals(240L, MiloMotion.GREETING_MS)
        assertEquals(2400L, MiloMotion.AMBIENT_BREATH_MS)
        assertEquals(500f, MiloMotion.SPRING_SNAPPY_STIFFNESS, 0.001f)
        assertEquals(0.88f, MiloMotion.SPRING_SNAPPY_DAMPING, 0.001f)
        assertEquals(460f, MiloMotion.SPRING_SHEET_STIFFNESS, 0.001f)
        assertEquals(0.94f, MiloMotion.SPRING_SHEET_DAMPING, 0.001f)
        assertEquals(460f, MiloMotion.SPRING_NAV_STIFFNESS, 0.001f)
        assertEquals(0.98f, MiloMotion.SPRING_NAV_DAMPING, 0.001f)
        assertEquals(1000f, MiloMotion.SPRING_NORM_SCALE, 0.001f)
        assertEquals(0.96f, MiloMotion.PRESS_SCALE, 0.001f)

        // Ease-out curve endpoints and monotonic deceleration
        val ease = MiloMotion.EASE_OUT
        assertEquals(0f, ease.getInterpolation(0f), 0.001f)
        assertTrue(ease.getInterpolation(0.5f) > 0.7f)
        assertEquals(1f, ease.getInterpolation(1f), 0.001f)

        // 6-step radius ladder + top bar chrome spec
        assertEquals(6f, MiloRadius.XS, 0.001f)
        assertEquals(10f, MiloRadius.SM, 0.001f)
        assertEquals(12f, MiloRadius.SEGMENTED_TRACK, 0.001f)
        assertEquals(14f, MiloRadius.MD, 0.001f)
        assertEquals(18f, MiloRadius.LG, 0.001f)
        assertEquals(24f, MiloRadius.DIALOG, 0.001f)
        assertEquals(26f, MiloRadius.SHEET, 0.001f)
        assertEquals(999f, MiloRadius.PILL, 0.001f)
        assertEquals(40f, MiloRadius.TOP_BAR_BTN_SIZE, 0.001f)
        assertEquals(20f, MiloRadius.TOP_BAR_BTN_RADIUS, 0.001f)
        assertEquals(6f, MiloRadius.TOP_BAR_BTN_ELEVATION, 0.001f)

        // Typography ladder with >= 11sp floor
        assertTrue(MiloTypography.BADGE >= 11f)
        assertEquals(11f, MiloTypography.BADGE, 0.001f)
        assertEquals(12f, MiloTypography.META, 0.001f)
        assertEquals(13f, MiloTypography.SUB, 0.001f)
        assertEquals(14f, MiloTypography.BODY_UI, 0.001f)
        assertEquals(16f, MiloTypography.CHAT_BODY, 0.001f)
        assertEquals(17f, MiloTypography.TITLE, 0.001f)
        assertEquals(20f, MiloTypography.HERO, 0.001f)
    }

    @Test
    fun zeroForbiddenBlueSlateMuseBlueOrScatteredStatusHexesInUiAndCore() {
        val forbiddenTokens = listOf(
            "0xFF1E1F26", "0xFF23242D", "0xFF22232B", "0xFF1F2028", "0xFF252630",
            "0xFF0C0E14", "0xFFFAFBFE", "0x110F172A", "0x1C0F172A", "0x160F172A",
            "0xF220232E", "0xE6222530", "0xFF9CA3AF", "0xFFD1D5DB", "0xFF8F94A3",
            "0xFF555966", "0xFF0F0F12", "0xFF0B0B0E", "0x1D0F0F12", "0xEB1A1B23",
            "0xDAEBF0F7", "0xFFF1F1F2", "0xFFE5E7EB", "0xFF22242E", "0xFF111218",
            "MUSE_BLUE_HEX", "#2B7FFF", "#60A5FA",
            "0xFF10B981", "0xFF22C55E", "0xFF16A34A", "0xFF34D399", "0xFF4ADE80",
            "0xFFDC2626", "0xFFFF6B6B", "0xFFFF6961",
        )
        val violations = mutableListOf<String>()
        for (file in collectKotlinFiles("ui", "core")) {
            val content = file.readText()
            for (token in forbiddenTokens) {
                if (content.contains(token, ignoreCase = true)) {
                    violations.add("${file.name} contains forbidden color token $token")
                }
            }
        }
        assertTrue("Forbidden color tokens found:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun unifiedToastSwitchPopoverAndMotionInvariantsHoldAcrossUi() {
        val root = resolveAppJavaRoot()
        val uiAndCore = collectKotlinFiles("ui", "core")

        // 1. Zero raw Toast.makeText outside MiloToast.kt
        val rawToastViolations = uiAndCore
            .filter { it.name != "MiloToast.kt" && it.readText().contains("Toast.makeText") }
            .map { it.name }
        assertTrue("Raw Toast.makeText found outside MiloToast.kt: $rawToastViolations", rawToastViolations.isEmpty())

        // 2. Zero DecelerateInterpolator or quintOut in ui/ and core/
        val decelViolations = uiAndCore
            .filter {
                val txt = it.readText()
                txt.contains("DecelerateInterpolator") || txt.contains("quintOut")
            }
            .map { it.name }
        assertTrue("Legacy DecelerateInterpolator/quintOut found in: $decelViolations", decelViolations.isEmpty())

        // 3. Zero OvershootInterpolator in MiloToast.kt and HostSwitchProgressOverlay.kt
        val miloToastSrc = File(root, "ui/components/MiloToast.kt").readText()
        val hostOverlaySrc = File(root, "ui/components/HostSwitchProgressOverlay.kt").readText()
        assertFalse("MiloToast must not use OvershootInterpolator", miloToastSrc.contains("OvershootInterpolator"))
        assertFalse("HostSwitchProgressOverlay must not use OvershootInterpolator", hostOverlaySrc.contains("OvershootInterpolator"))

        // 4. Unified MiloSwitchView across all 4 switch surfaces; no SwitchCompat in PanelTabView
        val panelSrc = File(root, "ui/panel/PanelTabView.kt").readText()
        val tasksSrc = File(root, "ui/chat/ScheduledTasksView.kt").readText()
        val settingsSrc = File(root, "ui/chat/SettingsView.kt").readText()
        val profileSrc = File(root, "ui/bot/BotProfileView.kt").readText()
        assertFalse("PanelTabView must not use SwitchCompat", panelSrc.contains("SwitchCompat"))
        assertTrue("PanelTabView must use MiloSwitchView", panelSrc.contains("MiloSwitchView"))
        assertTrue("ScheduledTasksView must use MiloSwitchView", tasksSrc.contains("MiloSwitchView"))
        assertTrue("SettingsView must use MiloSwitchView", settingsSrc.contains("MiloSwitchView"))
        assertTrue("BotProfileView must use MiloSwitchView", profileSrc.contains("MiloSwitchView"))

        // 5. SettingsView must use AnchoredPopover instead of stock PopupWindow
        assertFalse("SettingsView must not use stock PopupWindow", settingsSrc.contains("PopupWindow"))
        assertTrue("SettingsView must use AnchoredPopover.show", settingsSrc.contains("AnchoredPopover.show"))

        // 6. 1000x spring scaling in BotTabView; PrimaryBottomDockView snaps directly with zero spring trail
        val botTabSrc = File(root, "ui/bot/BotTabView.kt").readText()
        val dockSrc = File(root, "ui/components/PrimaryBottomDockView.kt").readText()
        assertTrue("BotTabView must scale LiquidSegmentedTabsView spring by SPRING_NORM_SCALE", botTabSrc.contains("MiloMotion.SPRING_NORM_SCALE"))
        assertFalse("PrimaryBottomDockView must not glide active pill with ChoreographerSpringAnimator", dockSrc.contains("ChoreographerSpringAnimator"))
        assertFalse("PrimaryBottomDockView must not animate press-scale jitter on dock icons", dockSrc.contains("applyPressScaleFeedback"))

        // 7. Smooth exit animations present in BotSheets, MiniProgramModalSheet, ForkSessionSheet, SessionTabView
        val botSheetsSrc = File(root, "ui/bot/BotSheets.kt").readText()
        val miniModalSrc = File(root, "ui/miniprogram/MiniProgramModalSheet.kt").readText()
        val forkSheetSrc = File(root, "ui/chat/ForkSessionSheet.kt").readText()
        val sessionTabSrc = File(root, "ui/chat/SessionTabView.kt").readText()
        assertTrue("BotSheets must animate exit with SHEET_EXIT_MS", botSheetsSrc.contains("MiloMotion.SHEET_EXIT_MS"))
        assertTrue("MiniProgramModalSheet must animate exit with SHEET_EXIT_MS", miniModalSrc.contains("MiloMotion.SHEET_EXIT_MS"))
        assertTrue("ForkSessionSheet must animate exit with SHEET_EXIT_MS", forkSheetSrc.contains("MiloMotion.SHEET_EXIT_MS"))
        assertTrue("SessionTabView scrollToBottomBtn must animate out smoothly", sessionTabSrc.contains("scrollToBottomHiding"))

        // 7b. Scroll-to-bottom floating arrow must be horizontally centered in both Chat and Bot chat views
        val botChatDetailSrc = File(root, "ui/bot/BotChatDetailView.kt").readText()
        val scrollBtnCenterRegex = Regex(
            """addView\(\s*scrollToBottomBtn\s*,\s*LayoutParams\(\s*dp\([^)]+\)\s*,\s*dp\([^)]+\)\s*,\s*Gravity\.BOTTOM\s+or\s+Gravity\.CENTER_HORIZONTAL\s*\)""",
            RegexOption.DOT_MATCHES_ALL,
        )
        assertTrue(
            "SessionTabView scrollToBottomBtn must be centered horizontally",
            scrollBtnCenterRegex.containsMatchIn(sessionTabSrc),
        )
        assertTrue(
            "BotChatDetailView scrollToBottomBtn must be centered horizontally (not Gravity.END)",
            scrollBtnCenterRegex.containsMatchIn(botChatDetailSrc),
        )

        // 8. Typography floor >= 11sp across ui/ and core/
        val subElevenRegex = Regex("""(?:textSize\s*=\s*|COMPLEX_UNIT_SP,\s*)(?:9|10)(?:\.[0-9]+)?f""")
        val subElevenViolations = uiAndCore
            .filter { subElevenRegex.containsMatchIn(it.readText()) }
            .map { it.name }
        assertTrue("Sub-11sp visible textSize literals found in: $subElevenViolations", subElevenViolations.isEmpty())

        // 9. ModelSelectorSheet & AnchoredPopover lock 120Hz spring height morph, sliding pill, dark-mode track contrast, and PopupWindow pre-draw sync
        val modelSheetSrc = File(root, "ui/chat/ModelSelectorSheet.kt").readText()
        val popoverSrc = File(root, "ui/components/AnchoredPopover.kt").readText()
        assertTrue("ModelSelectorSheet must use SlidingSegmentedBar with SPRING_NORM_SCALE", modelSheetSrc.contains("SlidingSegmentedBar") && modelSheetSrc.contains("MiloMotion.SPRING_NORM_SCALE"))
        assertTrue("ModelSelectorSheet must use AnimatedModelListCard with SPRING_SHEET_STIFFNESS", modelSheetSrc.contains("AnimatedModelListCard") && modelSheetSrc.contains("MiloMotion.SPRING_SHEET_STIFFNESS"))
        assertTrue("ModelSelectorSheet must stop springs in onDetachedFromWindow", modelSheetSrc.contains("heightSpring.stop()") && modelSheetSrc.contains("pillSpring.stop()"))
        assertTrue("ModelSelectorSheet must provide dark-mode recessed track contrast on bgSurface", modelSheetSrc.contains("fillColor = p.bgChat"))
        assertTrue("AnchoredPopover must sync anchors on popup stage ViewTreeObserver to prevent 1-frame height-morph detachment", popoverSrc.contains("stagePreDrawListener") && popoverSrc.contains("stage.viewTreeObserver.addOnPreDrawListener"))

        // 10. Zero business bottom sheets across Android UI (pushed full-screen horizontal pages + centered 24dp monochrome modals)
        val liveBrowserSrc = File(root, "ui/bot/LiveBrowserTakeoverSheet.kt").readText()
        val topRoundedViolations = uiAndCore
            .filter { it.name != "UiKit.kt" && it.readText().contains("topRoundedBg(") }
            .map { it.name }
        assertTrue("Forbidden bottom-sheet topRoundedBg found in: $topRoundedViolations", topRoundedViolations.isEmpty())
        assertTrue("BotSheets must use full-screen right-to-left showPushedPageDialog", botSheetsSrc.contains("private fun showPushedPageDialog("))
        assertTrue("BotSheets must use centered showCenteredModalCard", botSheetsSrc.contains("private fun showCenteredModalCard("))
        assertFalse("BotSheets must not use bottom-sliding Gravity.BOTTOM", botSheetsSrc.contains("Gravity.BOTTOM"))
        assertFalse("ForkSessionSheet must use centered modal instead of Gravity.BOTTOM", forkSheetSrc.contains("Gravity.BOTTOM"))
        assertTrue("MiniProgramModalSheet must push horizontally with translationX", miniModalSrc.contains("sheetCard.translationX"))
        assertFalse("MiniProgramModalSheet must not anchor at Gravity.BOTTOM", miniModalSrc.contains("Gravity.BOTTOM"))
        assertFalse("LiveBrowserTakeoverSheet modals must not use MiloRadius.SHEET bottom cards", liveBrowserSrc.contains("MiloRadius.SHEET"))

        // 11. Bottom fade scrims must be 100% opaque below anchor (zero text ghosting under floating composer)
        //     and BotChatDetailView must resync bottomScrim inside applyMorphProgress.
        val botDetailSrc = File(root, "ui/bot/BotChatDetailView.kt").readText()
        val drawerSrc = File(root, "ui/chat/SessionDrawerView.kt").readText()
        val globalSearchSrc = File(root, "ui/components/GlobalSearchOverlayView.kt").readText()
        val mainActivitySrc = File(root, "MainActivity.kt").readText()
        assertTrue("BotChatDetailView bottomScrim must clamp to full opacity (maxAlpha = 1f)", botDetailSrc.contains("bottomScrim = BottomFadeScrimView(context).apply {\n        isClickable = false\n        isFocusable = false\n        maxAlpha = 1f"))
        assertTrue("BotChatDetailView applyMorphProgress must sync bottom scrim immediately after updating collapsedTopInsetPx", botDetailSrc.contains("syncComposerOverlayTranslations()\n        syncScrollToBottomButtonPosition()"))
        assertTrue("SessionTabView bottomScrimView must clamp to full opacity (maxAlpha = 1f)", sessionTabSrc.contains("bottomScrimView = BottomFadeScrimView(context).apply {\n        isClickable = false\n        isFocusable = false\n        maxAlpha = 1f"))
        assertTrue("PanelTabView bottomFadeScrim must clamp to full opacity (maxAlpha = 1f)", panelSrc.contains("featherHeightDp = 36f\n        maxAlpha = 1f"))
        assertTrue("SessionDrawerView drawerBottomScrimView must clamp to full opacity (maxAlpha = 1f)", drawerSrc.contains("featherHeightDp = 46f\n        maxAlpha = 1f"))
        assertTrue("GlobalSearchOverlayView bottomScrim must clamp to full opacity (maxAlpha = 1f)", globalSearchSrc.contains("featherHeightDp = 32f\n        maxAlpha = 1f"))
        assertTrue("MainActivity dockBottomScrimView must clamp to full opacity (maxAlpha = 1f)", mainActivitySrc.contains("featherHeightDp = 36f\n            maxAlpha = 1f"))
    }

    @Test
    fun tactilePressRippleShadingContractAndCoverageGate() {
        // 1. Pure-neutral monochrome ripple & selection veil tint tokens (R == G == B, zero blue/slate cast)
        assertEquals(0x2B0D0D0D, MiloMotion.PRESS_RIPPLE_LIGHT)
        assertEquals(0x34FFFFFF, MiloMotion.PRESS_RIPPLE_DARK)
        assertEquals(0x240D0D0D, MiloMotion.PRESS_SELECTION_LIGHT)
        assertEquals(0x29FFFFFF, MiloMotion.PRESS_SELECTION_DARK)
        assertEquals(MiloMotion.PRESS_RIPPLE_LIGHT, miloPressRippleColor(isDark = false, onDarkSurface = false))
        assertEquals(MiloMotion.PRESS_RIPPLE_DARK, miloPressRippleColor(isDark = true, onDarkSurface = false))
        assertEquals(MiloMotion.PRESS_RIPPLE_DARK, miloPressRippleColor(isDark = false, onDarkSurface = true))

        listOf(
            MiloMotion.PRESS_RIPPLE_LIGHT,
            MiloMotion.PRESS_RIPPLE_DARK,
            MiloMotion.PRESS_SELECTION_LIGHT,
            MiloMotion.PRESS_SELECTION_DARK,
        ).forEach { argb ->
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            assertEquals("Press/selection color must stay pure neutral (R==G)", r, g)
            assertEquals("Press/selection color must stay pure neutral (G==B)", g, b)
        }

        val root = resolveAppJavaRoot()
        val requiredFiles = listOf(
            "core/MiloMotion.kt",
            "core/LiquidGlassDrawable.kt",
            "ui/bot/BotTabView.kt",
            "ui/bot/BotProfileView.kt",
            "ui/bot/BotSheets.kt",
            "ui/bot/BotChatDetailView.kt",
            "ui/panel/PanelTabView.kt",
            "ui/panel/PinnedFeatureWorkspaceView.kt",
            "ui/chat/SettingsView.kt",
            "ui/chat/SessionDrawerView.kt",
            "ui/chat/SessionContextMenu.kt",
            "ui/chat/SessionTabView.kt",
            "ui/chat/ProjectsHubView.kt",
            "ui/chat/ProjectOverviewSection.kt",
            "ui/chat/ScheduledTasksView.kt",
            "ui/chat/ModelSelectorSheet.kt",
            "ui/chat/ComposerPlusSheet.kt",
            "ui/chat/ContextWindowSheet.kt",
            "ui/chat/ForkSessionSheet.kt",
            "ui/components/GlobalSearchOverlayView.kt",
            "ui/components/MonochromeDialog.kt",
            "ui/miniprogram/MiniProgramModalSheet.kt",
        )
        requiredFiles.forEach { rel ->
            val src = File(root, rel).readText()
            assertTrue(
                "$rel must wire hardware-accelerated monochrome press ripple feedback",
                src.contains("applyPressFeedback(") || src.contains("applyPressFeedbackPx("),
            )
        }
        val dockNoRippleSrc = File(root, "ui/components/PrimaryBottomDockView.kt").readText()
        assertFalse(
            "PrimaryBottomDockView must omit lingering foreground ripple smear so dock icons snap directly",
            dockNoRippleSrc.contains("applyPressFeedback("),
        )

        // 2. Long-pressable rows must forward touch hotspot + pressed state so RippleDrawable animates
        val ctxMenuSrc = File(root, "ui/chat/SessionContextMenu.kt").readText()
        assertTrue("attachRowLongPress must drive drawableHotspotChanged", ctxMenuSrc.contains("v.drawableHotspotChanged(ev.x, ev.y)"))
        assertTrue("attachRowLongPress must toggle v.isPressed", ctxMenuSrc.contains("v.isPressed = true") && ctxMenuSrc.contains("v.isPressed = false"))

        // 3. Settings & BotProfile rounded cards must clip row ripples cleanly to card corners
        val settingsSrc = File(root, "ui/chat/SettingsView.kt").readText()
        assertTrue("SettingsView.makeCard must set clipToOutline = true", settingsSrc.contains("clipToOutline = true"))
        val botProfileSrc = File(root, "ui/bot/BotProfileView.kt").readText()
        assertTrue("BotProfileView.makeGroupedCard must set clipToOutline = true", botProfileSrc.contains("clipToOutline = true"))

        // 4. Panel Bento cards must pair bounded 20dp ripple shading with setPressed micro-scale
        val panelSrc = File(root, "ui/panel/PanelTabView.kt").readText()
        assertTrue("DraggableTileCard must apply 20dp ripple feedback", panelSrc.contains("applyPressFeedback(p, cornerRadiusDp = 20f)"))
        assertTrue("DraggableTileCard must override setPressed for micro-scale feedback", panelSrc.contains("override fun setPressed(pressed: Boolean)"))

        // 5. iOS-Settings-grade persistent selection highlight with zero-latency onset & pop-synchronized psychology timing
        assertEquals(55L, MiloMotion.SELECTION_POP_HOLD_MS)
        assertEquals(225L, MiloMotion.SELECTION_FADE_OUT_MS)
        assertEquals(170L, MiloMotion.SELECTION_INTERACTIVE_FADE_OUT_MS)
        assertEquals(140L, MiloMotion.SELECTION_FALLBACK_FADE_OUT_MS)
        assertEquals(1f, MiloMotion.selectionAlphaForCoverFraction(1f), 0.001f)
        assertEquals(0.898f, MiloMotion.selectionAlphaForCoverFraction(0.90f), 0.01f)
        assertEquals(0.490f, MiloMotion.selectionAlphaForCoverFraction(0.50f), 0.01f)
        assertEquals(0.235f, MiloMotion.selectionAlphaForCoverFraction(0.25f), 0.01f)
        assertEquals(0f, MiloMotion.selectionAlphaForCoverFraction(0.02f), 0.0001f)
        assertEquals(0f, MiloMotion.selectionAlphaForCoverFraction(0f), 0.0001f)
        assertFalse("SettingsView ScrollView must keep native TAP_TIMEOUT so quick taps never show frozen shadow before push", settingsSrc.contains("shouldDelayChildPressedState(): Boolean = false"))
        assertFalse("PanelTabView ScrollView must keep native TAP_TIMEOUT so quick taps never show frozen shadow before push", panelSrc.contains("shouldDelayChildPressedState(): Boolean = false"))
        assertFalse("BotProfileView ScrollViews must keep native TAP_TIMEOUT so quick taps never show frozen shadow before push", botProfileSrc.contains("shouldDelayChildPressedState(): Boolean = false"))
        val motionSrc = File(root, "core/MiloMotion.kt").readText()
        assertTrue("MiloMotion must expose latchPressSelection()", motionSrc.contains("fun View.latchPressSelection()"))
        assertTrue("MiloMotion must expose setPressSelectionFraction()", motionSrc.contains("fun View.setPressSelectionFraction("))
        assertTrue("MiloMotion must expose selectionAlphaForCoverFraction()", motionSrc.contains("fun selectionAlphaForCoverFraction("))
        assertTrue("MiloMotion must expose fadeOutPressSelection()", motionSrc.contains("fun View.fadeOutPressSelection("))
        assertTrue("SettingsView must scrub & clear latched nav rows 1:1 with pop depth", settingsSrc.contains("latchPressSelection()") && settingsSrc.contains("fun setLatchedSelectionProgress("))
        val botTabSrc = File(root, "ui/bot/BotTabView.kt").readText()
        assertTrue("BotTabView must scrub & clear tapped conversation/contact rows 1:1 with pop progress", botTabSrc.contains("root.latchPressSelection()") && botTabSrc.contains("fun setLatchedSelectionProgress("))
        assertTrue("PanelTabView must scrub & clear tapped Bento cards 1:1 with pop progress", panelSrc.contains("card.latchPressSelection()") && panelSrc.contains("fun setLatchedSelectionProgress("))
        val mainSrc = File(root, "MainActivity.kt").readText()
        assertTrue(
            "MainActivity must scrub latched selections 1:1 with live 120Hz pop/predictive-back progress",
            mainSrc.contains("botTabView.setLatchedSelectionProgress(effP)") &&
                mainSrc.contains("panelTabView.setLatchedSelectionProgress(effP)") &&
                mainSrc.contains("botTabView.clearLatchedSelection()"),
        )
        val sessionTabSrc = File(root, "ui/chat/SessionTabView.kt").readText()
        assertTrue(
            "SessionTabView must scrub Settings row selection 1:1 with live pop depth",
            sessionTabSrc.contains("under.setLatchedSelectionProgress(d)") &&
                sessionTabSrc.contains("viewForSettingsRoute(AppStore.settingsRoute).clearLatchedSelection()"),
        )
    }

    @Test
    fun scrollToBottomButtonCenteringAndZOrderPriorityGate() {
        val root = resolveAppJavaRoot()
        val sessionTabSrc = File(root, "ui/chat/SessionTabView.kt").readText()
        val botDetailSrc = File(root, "ui/bot/BotChatDetailView.kt").readText()

        assertTrue(
            "BotChatDetailView scrollToBottomBtn must be centered horizontally (40dp) matching SessionTabView",
            botDetailSrc.contains("scrollToBottomBtn,\n            LayoutParams(dp(40f), dp(40f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)"),
        )
        assertFalse(
            "BotChatDetailView scrollToBottomBtn must not be right-aligned with Gravity.END",
            botDetailSrc.contains("LayoutParams(dp(38f), dp(38f), Gravity.BOTTOM or Gravity.END)"),
        )
        assertTrue(
            "BotChatDetailView must elevate topChromeCol/bottomComposerWrap/trashDropWrap above scrollToBottomBtn",
            botDetailSrc.contains("topChromeCol.translationZ = dpF(8f)") &&
                botDetailSrc.contains("bottomComposerWrap.translationZ = dpF(6f)") &&
                botDetailSrc.contains("trashDropWrap.translationZ = dpF(12f)"),
        )
        assertTrue(
            "BotChatDetailView must suppress scrollToBottomBtn on active popovers, side-chat drag, and mention strip",
            botDetailSrc.contains("isModelSheetOpen ||\n            isPlusPopoverOpen ||\n            dragSideChat != null ||\n            mentionStripScroll.visibility == View.VISIBLE"),
        )
        assertTrue(
            "SessionTabView must elevate floatingTopBar/composerSubagentsTrackView/composerWrapper above scrollToBottomBtn",
            sessionTabSrc.contains("floatingTopBar.translationZ = dpF(8f)") &&
                sessionTabSrc.contains("composerSubagentsTrackView.translationZ = dpF(6f)") &&
                sessionTabSrc.contains("composerWrapper.translationZ = dpF(6f)"),
        )
        assertTrue(
            "SessionTabView must suppress scrollToBottomBtn on search/model/plus/subagents/slash overlays",
            sessionTabSrc.contains("isInChatSearchOpen ||\n            isModelSheetOpen ||\n            isPlusSheetOpen"),
        )

        val scrollMathSrc = File(root, "ui/chat/ChatScrollMath.kt").readText()
        val glassSrc = File(root, "core/LiquidGlassDrawable.kt").readText()
        assertTrue(
            "ChatScrollMath.scrollToBottomSmoothly must call recyclerView.stopScroll() so button taps strictly outrank active upward flings",
            scrollMathSrc.contains("recyclerView.stopScroll()"),
        )
        assertTrue(
            "LiquidGlassFrameLayout must expose onTouchDownPriority for floating priority controls",
            glassSrc.contains("var onTouchDownPriority: (() -> Unit)? = null"),
        )
        assertTrue(
            "SessionTabView scrollToBottomBtn must disallow ancestor interception and stop active settling fling on ACTION_DOWN",
            sessionTabSrc.contains("scrollToBottomBtn.onTouchDownPriority =") &&
                sessionTabSrc.contains("scrollToBottomBtn.parent?.requestDisallowInterceptTouchEvent(true)") &&
                sessionTabSrc.contains("recyclerView.scrollState == RecyclerView.SCROLL_STATE_SETTLING"),
        )
        assertTrue(
            "BotChatDetailView scrollToBottomBtn must disallow ancestor interception and stop active settling fling on ACTION_DOWN",
            botDetailSrc.contains("scrollToBottomBtn.onTouchDownPriority =") &&
                botDetailSrc.contains("scrollToBottomBtn.parent?.requestDisallowInterceptTouchEvent(true)") &&
                botDetailSrc.contains("recyclerView.scrollState == RecyclerView.SCROLL_STATE_SETTLING"),
        )
        assertTrue(
            "SessionTabView and BotChatDetailView anchored PreDraw pins must not interrupt an active user smooth scroll to bottom",
            sessionTabSrc.contains("recyclerView.layoutManager?.isSmoothScrolling != true") &&
                botDetailSrc.contains("recyclerView.layoutManager?.isSmoothScrolling != true"),
        )
    }
}
