package com.nexusai.app

import com.nexusai.app.model.PinnableKind
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.bot.BotTopBarMath
import com.nexusai.app.ui.components.BorderlessDockMath
import com.nexusai.app.ui.components.DrawerMorphMath
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerMorphAndBorderlessDockTest {

    private fun readAndroidSrc(rel: String): String {
        val direct = File("src/main/java/com/nexusai/app/$rel")
        val fromRoot = File("app/src/main/java/com/nexusai/app/$rel")
        val f = if (direct.exists()) direct else fromRoot
        assertTrue("Expected Android source file at ${f.path}", f.exists())
        return f.readText()
    }

    @Test
    fun borderlessDockPillCentersCleanlyAndStretchesInFlight() {
        val trackW = 1080f
        val maxPillW = 245f // 70dp @ 3.5x
        val inset = 17.5f

        // 3 core tabs: pill is capped at maxPillW and centered within each slot
        for (idx in 0 until 3) {
            val g = BorderlessDockMath.computeActivePillGeometry(
                progress = idx.toFloat(),
                trackWidthPx = trackW,
                itemCount = 3,
                maxPillWidthPx = maxPillW,
                slotInsetPx = inset,
            )
            assertEquals(maxPillW, g.widthPx, 0.5f)
            val expectedCenter = (idx + 0.5f) * (trackW / 3f)
            assertEquals(expectedCenter, g.leftPx + g.widthPx * 0.5f, 0.5f)
        }

        // Mid-flight between slot 0 and slot 1: pill stretches smoothly and remains inside bounds
        val mid = BorderlessDockMath.computeActivePillGeometry(
            progress = 0.5f,
            trackWidthPx = trackW,
            itemCount = 3,
            maxPillWidthPx = maxPillW,
            slotInsetPx = inset,
        )
        assertTrue("Mid-flight pill should stretch beyond rest width", mid.widthPx > maxPillW + 10f)
        assertTrue(mid.leftPx >= 0f)
        assertTrue(mid.leftPx + mid.widthPx <= trackW + 0.01f)

        // Dense 6-tab dock: pill shrinks cleanly to fit slot without overflowing track
        for (idx in 0 until 6) {
            val dense = BorderlessDockMath.computeActivePillGeometry(
                progress = idx.toFloat(),
                trackWidthPx = trackW,
                itemCount = 6,
                maxPillWidthPx = maxPillW,
                slotInsetPx = inset,
            )
            assertTrue(dense.widthPx <= trackW / 6f)
            assertTrue(dense.leftPx >= 0f)
            assertTrue(dense.leftPx + dense.widthPx <= trackW + 0.01f)
        }

        // Out-of-bounds progress clamps safely
        val clampedNeg = BorderlessDockMath.computeActivePillGeometry(-3f, trackW, 4, maxPillW, inset)
        val clampedHigh = BorderlessDockMath.computeActivePillGeometry(99f, trackW, 4, maxPillW, inset)
        assertTrue(clampedNeg.leftPx >= 0f && clampedNeg.widthPx.isFinite())
        assertTrue(clampedHigh.leftPx + clampedHigh.widthPx <= trackW + 0.01f)
    }

    @Test
    fun borderlessDockAndComposerMetricsMatchChatGptProportions() {
        val density = 3.5f // 560dpi flagship screen (363dp width)

        // Horizontal alignment: dock track and composer card share exact 18dp side margins
        assertEquals(
            BorderlessDockMath.DOCK_HORIZONTAL_INSET_DP,
            BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP,
            0.001f,
        )
        assertEquals(48f, BorderlessDockMath.DOCK_CONTAINER_HEIGHT_DP, 0.001f)
        assertEquals(46f, BorderlessDockMath.DOCK_ACTIVE_PILL_HEIGHT_DP, 0.001f)
        assertEquals(48f, BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP, 0.001f)
        assertEquals(10f, BorderlessDockMath.COMPOSER_TO_DOCK_PILL_GAP_DP, 0.001f)

        // Verify exact 10dp visual gap between composer pill bottom and dock active pill top
        // both when system gesture bar is hidden (navBottom == 0) and visible (navBottom == 24dp).
        for (navBottomPx in listOf(0, (24f * density).toInt())) {
            val dockBottomPx = BorderlessDockMath.computeDockBottomOffsetPx(navBottomPx, density)
            val pillTopPx = dockBottomPx +
                ((BorderlessDockMath.DOCK_CONTAINER_HEIGHT_DP + BorderlessDockMath.DOCK_ACTIVE_PILL_HEIGHT_DP) * 0.5f) * density
            val wrapperLiftPx = BorderlessDockMath.computeDockedComposerRestOffsetPx(navBottomPx, density)
            val composerCardBottomPx = wrapperLiftPx + BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP * density
            val visualGapDp = (composerCardBottomPx - pillTopPx) / density
            assertEquals(10f, visualGapDp, 0.01f)
        }

        // Gesture-hidden bottom clearance under active pill (~9dp matching ChatGPT's 8.6dp)
        val noNavDockBottomDp = BorderlessDockMath.computeDockBottomOffsetPx(0, density) / density
        val noNavPillBottomDp = noNavDockBottomDp +
            (BorderlessDockMath.DOCK_CONTAINER_HEIGHT_DP - BorderlessDockMath.DOCK_ACTIVE_PILL_HEIGHT_DP) * 0.5f
        assertEquals(9f, noNavPillBottomDp, 0.01f)

        // Static parity check: MainActivity, SessionTabView, and BotChatDetailView (docked Chief of Staff)
        // all share BorderlessDockMath single source of truth for dock & composer geometry.
        val mainSrc = readAndroidSrc("MainActivity.kt")
        val sessionSrc = readAndroidSrc("ui/chat/SessionTabView.kt")
        val botSrc = readAndroidSrc("ui/bot/BotChatDetailView.kt")
        assertTrue(mainSrc.contains("BorderlessDockMath.computeDockBottomOffsetPx"))
        assertTrue(sessionSrc.contains("BorderlessDockMath.computeDockedComposerRestOffsetPx"))
        assertTrue(sessionSrc.contains("BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP"))
        assertTrue(botSrc.contains("BorderlessDockMath.computeDockedComposerRestOffsetPx"))
        assertTrue(botSrc.contains("BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP"))
        assertTrue(botSrc.contains("BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP"))
        assertFalse(
            "BotChatDetailView composer must match SessionTabView hairline border rather than borderStrong",
            botSrc.contains("composerCard.setColors(p.composerBg, p.borderStrong)"),
        )
    }

    @Test
    fun imeInsetResolverNeverSticksComposerDownOrUp() {
        val threshold = 210 // 60dp @ 3.5x

        // Case 1: Keyboard actually open (even if onProgress was skipped) -> MUST lift composer
        val openSettled = ImeInsetResolver.resolveSettledIme(
            rootImeVisible = true,
            rootImeBottomPx = 1148,
            latestAppliedImeVisible = true,
            latestAppliedImeBottomPx = 1148,
            navBottomPx = 0,
            minOpenThresholdPx = threshold,
            prevUpperImeBottomPx = 1148,
        )
        assertTrue(openSettled.imeOpen)
        assertEquals(1148, openSettled.imeBottomPx)
        assertEquals(1f, openSettled.fraction, 0.001f)

        // Case 2: Keyboard actually closed (even if prevUpperImeBottomPx was 1148 & onProgress skipped) -> MUST drop back down
        val closedSettled = ImeInsetResolver.resolveSettledIme(
            rootImeVisible = false,
            rootImeBottomPx = 0,
            latestAppliedImeVisible = false,
            latestAppliedImeBottomPx = 0,
            navBottomPx = 0,
            minOpenThresholdPx = threshold,
            prevUpperImeBottomPx = 1148,
        )
        assertFalse(closedSettled.imeOpen)
        assertEquals(0, closedSettled.imeBottomPx)
        assertEquals(0f, closedSettled.fraction, 0.001f)

        // Case 3: System reports rootImeVisible=false while bottom still holds stale height -> MUST close
        val staleHeightClosed = ImeInsetResolver.resolveSettledIme(
            rootImeVisible = false,
            rootImeBottomPx = 1148,
            latestAppliedImeVisible = false,
            latestAppliedImeBottomPx = 0,
            navBottomPx = 0,
            minOpenThresholdPx = threshold,
            prevUpperImeBottomPx = 1148,
        )
        assertFalse(staleHeightClosed.imeOpen)
        assertEquals(0, staleHeightClosed.imeBottomPx)

        // Case 4: Fallback to latestApplied when rootWindowInsets is temporarily null
        val fallbackOpen = ImeInsetResolver.resolveSettledIme(
            rootImeVisible = null,
            rootImeBottomPx = null,
            latestAppliedImeVisible = true,
            latestAppliedImeBottomPx = 1080,
            navBottomPx = 84,
            minOpenThresholdPx = threshold,
            prevUpperImeBottomPx = 0,
        )
        assertTrue(fallbackOpen.imeOpen)
        assertEquals(1080, fallbackOpen.imeBottomPx)
        assertEquals(1080, fallbackOpen.upperImeBottomPx)

        // Static gate: MainActivity tracks active IME animations by set, checks IME type in onProgress,
        // and reconciles post-settle without inverting rawIme.
        val mainSrc = readAndroidSrc("MainActivity.kt")
        assertTrue(mainSrc.contains("activeImeAnimations"))
        assertTrue(mainSrc.contains("ImeInsetResolver.resolveSettledIme"))
        assertTrue(mainSrc.contains("imePostSettleReconcile"))
        assertTrue(mainSrc.contains("hasImeAnim"))
    }

    @Test
    fun drawerMorphCoversOverStationaryMainAndBlursCleanly() {
        val density = 3.5f
        val viewportW = 1272f

        // Settled closed state (p = 0): zero overlay, stationary main
        val closed = DrawerMorphMath.evaluate(0f, density, isDark = false, viewportWidthPx = viewportW)
        assertEquals(0f, closed.blurOverlayAlpha, 0.001f)
        assertEquals(1f, closed.mainScale, 0.001f)
        assertEquals(0f, closed.mainTranslationX, 0.001f)
        assertEquals(0f, closed.backdropAlpha, 0.001f)
        assertEquals(0f, closed.drawerAlpha, 0.001f)
        assertEquals(1f, closed.drawerScale, 0.001f)
        assertEquals(0f, closed.footerAlpha, 0.001f)
        assertEquals(0f, closed.footerTranslationY, 0.001f)
        assertTrue("Closed drawer starts off to the left to sweep over top", closed.drawerTranslationX < -300f)

        // Settled open state (p = 1): full frosted cover over stationary main, sidebar landed at tx=0
        val open = DrawerMorphMath.evaluate(1f, density, isDark = false, viewportWidthPx = viewportW)
        assertEquals(1f, open.blurOverlayAlpha, 0.001f)
        assertEquals(1f, open.mainScale, 0.001f)
        assertEquals(0f, open.mainTranslationX, 0.001f)
        assertEquals(1f, open.backdropAlpha, 0.001f)
        assertEquals(1f, open.drawerAlpha, 0.001f)
        assertEquals(0f, open.drawerTranslationX, 0.001f)
        assertEquals(1f, open.drawerScale, 0.001f)
        assertEquals(1f, open.footerAlpha, 0.001f)
        assertEquals(0f, open.footerTranslationY, 0.001f)

        // Monotonic progression across 100 steps: main ALWAYS stays stationary (scale=1, tx=0),
        // drawer ALWAYS stays full scale (scale=1) and sweeps smoothly in over top from left,
        // footer ALWAYS stays at ty=0 (fades in place, never pulling up from underneath).
        var prev = closed
        for (step in 1..100) {
            val cur = DrawerMorphMath.evaluate(step / 100f, density, isDark = true, viewportWidthPx = viewportW)
            assertEquals(1f, cur.mainScale, 0.001f)
            assertEquals(0f, cur.mainTranslationX, 0.001f)
            assertEquals(1f, cur.drawerScale, 0.001f)
            assertEquals(0f, cur.footerTranslationY, 0.001f)
            assertTrue(cur.blurOverlayAlpha >= prev.blurOverlayAlpha - 1e-5f)
            assertTrue(cur.backdropAlpha >= prev.backdropAlpha - 1e-5f)
            assertTrue(cur.drawerAlpha >= prev.drawerAlpha - 1e-5f)
            assertTrue(cur.drawerTranslationX >= prev.drawerTranslationX - 1e-3f)
            assertTrue(cur.footerAlpha >= prev.footerAlpha - 1e-5f)
            prev = cur
        }

        // Fast 3-pass box blur smooths a sharp high-contrast step without altering uniform images
        val w = 24
        val h = 24
        val pixels = IntArray(w * h) { idx ->
            if ((idx % w) < w / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        DrawerMorphMath.boxBlurInPlace(pixels, w, h, radius = 4, passes = 3)
        val centerLuma = (pixels[(h / 2) * w + (w / 2)] shr 16) and 0xFF
        assertTrue("Blur should smoothly blend hard center edge (got $centerLuma)", centerLuma in 70..200)

        // Zero double-text ghosting guarantee: without a blurred snapshot, fallback frosted surface is
        // 100% opaque (0xFF) so crisp text can NEVER bleed through; once the pre-frosted blurred snapshot
        // is installed, this layer applies only a delicate diagonal specular glass sheen (<= 0x40).
        for (dark in listOf(false, true)) {
            val fallbackVeil = DrawerMorphMath.resolveFrostedVeilColors(dark, hasBlurredSnapshot = false)
            val blurredVeil = DrawerMorphMath.resolveFrostedVeilColors(dark, hasBlurredSnapshot = true)
            assertEquals(3, fallbackVeil.size)
            assertEquals(3, blurredVeil.size)
            for (c in fallbackVeil) {
                val alpha = (c ushr 24) and 0xFF
                assertEquals("Fallback veil without blur must be 100% opaque (0xFF) to eliminate text ghosting", 0xFF, alpha)
            }
            for (c in blurredVeil) {
                val alpha = (c ushr 24) and 0xFF
                assertTrue("Specular glass sheen over pre-frosted blur should remain delicate (got 0x${alpha.toString(16)})", alpha <= 0x40)
            }
        }

        // Apple/ChatGPT vibrancy frosted tone-mapping guarantees high-contrast legibility AND preserved depth
        val lightPixels = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF2060E0.toInt(), 0xFF808080.toInt())
        DrawerMorphMath.applyFrostedGlassToneInPlace(lightPixels, 2, 2, isDark = false)
        assertEquals(0xFF, (lightPixels[0] ushr 24) and 0xFF)
        assertTrue("Light glass must lift pure black bubble into soft silver mist (>= 155)", ((lightPixels[0] shr 16) and 0xFF) >= 155)
        assertTrue("Light glass must keep white background luminous porcelain (>= 245)", ((lightPixels[1] shr 16) and 0xFF) >= 245)
        assertTrue("Light glass must preserve clear depth separation between black & white", (((lightPixels[1] shr 16) and 0xFF) - ((lightPixels[0] shr 16) and 0xFF)) >= 60)

        val darkPixels = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF2060E0.toInt(), 0xFF808080.toInt())
        DrawerMorphMath.applyFrostedGlassToneInPlace(darkPixels, 2, 2, isDark = true)
        assertEquals(0xFF, (darkPixels[1] ushr 24) and 0xFF)
        assertTrue("Dark glass must tame pure white cards into smoked obsidian mist (<= 110)", ((darkPixels[1] shr 16) and 0xFF) <= 110)
        assertTrue("Dark glass must keep black background deep obsidian (<= 24)", ((darkPixels[0] shr 16) and 0xFF) <= 24)

        // Predictive back maps 0 -> 1.0 and 1 -> partial overlay preview monotonically
        assertEquals(1f, DrawerMorphMath.predictiveBackProgress(0f), 0.001f)
        val backHalf = DrawerMorphMath.predictiveBackProgress(0.5f)
        val backFull = DrawerMorphMath.predictiveBackProgress(1f)
        assertTrue(backHalf < 1f && backFull < backHalf && backFull >= 0.15f)
    }

    @Test
    fun borderlessDockAndFrostedDrawerSourceContractsHold() {
        val dockSrc = readAndroidSrc("ui/components/PrimaryBottomDockView.kt")
        assertFalse("Borderless dock must not draw outer dockBorder stroke", dockSrc.contains("p.dockBorder"))
        assertFalse("Borderless dock must not cast an outer container shadow", dockSrc.contains("applySoftShadow(dockContainer"))
        assertTrue("Borderless dock must use BorderlessDockMath", dockSrc.contains("BorderlessDockMath.computeActivePillGeometry"))
        assertTrue("Borderless dock must animate active pill with ChoreographerSpringAnimator", dockSrc.contains("ChoreographerSpringAnimator"))

        val drawerLayoutSrc = readAndroidSrc("ui/components/FullScreenPushDrawerLayout.kt")
        assertFalse("Full-screen frosted drawer must not render hard vertical right seam", drawerLayoutSrc.contains("drawerRightSeam"))
        assertFalse(
            "Drawer must not apply per-frame full-screen Vulkan RenderEffect blur that saturates GPU to 99%",
            drawerLayoutSrc.contains("RenderEffect.createBlurEffect"),
        )
        assertTrue("Drawer must use GPU PixelCopy + downsampled cached snapshot blur", drawerLayoutSrc.contains("PixelCopy.request"))
        assertTrue("Drawer must gate veil opacity via resolveFrostedVeilColors", drawerLayoutSrc.contains("resolveFrostedVeilColors"))
        assertTrue("Drawer must apply vibrancy frosted tone-mapping", drawerLayoutSrc.contains("applyFrostedGlassToneInPlace"))
        assertTrue("Drawer must pre-warm PixelCopy before touchSlop for zero-pop opening", drawerLayoutSrc.contains("prewarmTriggeredForGesture"))
        assertTrue("Drawer must synchronize button open with PixelCopy capture", drawerLayoutSrc.contains("pendingAnimatedOpen"))
        assertTrue("Drawer must synchronously finalize closing spring tails to prevent zombie PixelCopy cancellation", drawerLayoutSrc.contains("finishSettledClosed"))
        assertTrue(
            "Drawer onTouchEvent must accept ACTION_DOWN when intercepting mid-flight spring drags",
            drawerLayoutSrc.substringAfter("override fun onTouchEvent").contains("MotionEvent.ACTION_DOWN ->"),
        )
        assertTrue("Drawer must use downsampled cached snapshot blur", drawerLayoutSrc.contains("captureBlurredMainSnapshot"))
        assertTrue("Drawer layout must isolate mainHost accessibility when open", drawerLayoutSrc.contains("mainHost.importantForAccessibility"))

        val drawerViewSrc = readAndroidSrc("ui/chat/SessionDrawerView.kt")
        assertTrue("SessionDrawerView must keep transparent canvas over frosted backdrop", drawerViewSrc.contains("setBackgroundColor(Color.TRANSPARENT)"))
        assertTrue("SessionDrawerView must fade scrolled rows cleanly below status bar via TopFadeScrimView", drawerViewSrc.contains("drawerTopScrimView"))
        assertTrue("SessionDrawerView must style utility controls in a floating frosted pill", drawerViewSrc.contains("floatingUtilityPill.background = roundedBg("))
        assertTrue("SessionDrawerView must keep accessible 新对话 primary pill", drawerViewSrc.contains("L(\"新对话\", \"New Chat\")"))
        assertTrue("SessionDrawerView must keep accessible 新建项目 quick action", drawerViewSrc.contains("L(\"新建项目\", \"New Project\")"))
        assertTrue("SessionDrawerView must participate in layered morph choreography", drawerViewSrc.contains("fun applyMorphProgress"))
    }

    @Test
    fun panelFeaturePushAndDockTabTransitionsAreSmoothAndDeterministic() {
        val density = 3.0f
        val expectedShift = PanelNavigationTransitionMath.DOCK_TAB_SHIFT_DP * density

        // Moving right along dock glides new page in from right; moving left glides from left
        assertEquals(expectedShift, PanelNavigationTransitionMath.computeDockTabEntryShiftPx(2, 3, density), 0.01f)
        assertEquals(-expectedShift, PanelNavigationTransitionMath.computeDockTabEntryShiftPx(4, 2, density), 0.01f)
        assertEquals(0f, PanelNavigationTransitionMath.computeDockTabEntryShiftPx(2, 2, density), 0.01f)
        assertEquals(0f, PanelNavigationTransitionMath.computeDockTabEntryShiftPx(-1, 2, density), 0.01f)
        assertEquals(0f, PanelNavigationTransitionMath.computeDockTabEntryShiftPx(2, -1, density), 0.01f)

        // Panel preview exit animates ONLY on genuine back exits with a measured viewport
        assertTrue(PanelNavigationTransitionMath.shouldAnimatePanelPreviewExit(true, 1080, true))
        assertFalse(PanelNavigationTransitionMath.shouldAnimatePanelPreviewExit(false, 1080, true))
        assertFalse(PanelNavigationTransitionMath.shouldAnimatePanelPreviewExit(true, 0, true))
        assertFalse(PanelNavigationTransitionMath.shouldAnimatePanelPreviewExit(true, 1080, false))

        // Dock tab micro-glide runs on genuine dock switches, never on streaming ticks or overlay exits
        assertTrue(
            PanelNavigationTransitionMath.shouldAnimateDockTabSwitch(
                hasRenderedMainOnce = true,
                dockChanged = true,
                anyPushedOverlayActive = false,
                anyOverlayJustExited = false,
                isStreamingTick = false,
            ),
        )
        assertFalse(
            PanelNavigationTransitionMath.shouldAnimateDockTabSwitch(
                hasRenderedMainOnce = false,
                dockChanged = true,
                anyPushedOverlayActive = false,
                anyOverlayJustExited = false,
                isStreamingTick = false,
            ),
        )
        assertFalse(
            PanelNavigationTransitionMath.shouldAnimateDockTabSwitch(
                hasRenderedMainOnce = true,
                dockChanged = false,
                anyPushedOverlayActive = false,
                anyOverlayJustExited = false,
                isStreamingTick = false,
            ),
        )
        assertFalse(
            PanelNavigationTransitionMath.shouldAnimateDockTabSwitch(
                hasRenderedMainOnce = true,
                dockChanged = true,
                anyPushedOverlayActive = true,
                anyOverlayJustExited = false,
                isStreamingTick = false,
            ),
        )
        assertFalse(
            PanelNavigationTransitionMath.shouldAnimateDockTabSwitch(
                hasRenderedMainOnce = true,
                dockChanged = true,
                anyPushedOverlayActive = false,
                anyOverlayJustExited = true,
                isStreamingTick = false,
            ),
        )
        assertFalse(
            PanelNavigationTransitionMath.shouldAnimateDockTabSwitch(
                hasRenderedMainOnce = true,
                dockChanged = true,
                anyPushedOverlayActive = false,
                anyOverlayJustExited = false,
                isStreamingTick = true,
            ),
        )

        // Source contracts: unpinned panel features use dedicated 120Hz parallax push layer with predictive back,
        // and bottom dock tab transitions run synchronized directional micro-glides.
        val mainSrc = readAndroidSrc("MainActivity.kt")
        assertTrue("MainActivity must mount dedicated panelPreviewWorkspaceView overlay", mainSrc.contains("overlayRoot.addView(panelPreviewWorkspaceView"))
        assertTrue("MainActivity must animate panel feature previews with ChoreographerSpringAnimator", mainSrc.contains("private val panelPreviewSpring = ChoreographerSpringAnimator("))
        assertTrue("MainActivity must support predictive back for panel feature previews", mainSrc.contains("PredictiveMode.PANEL_PREVIEW_EXIT"))
        assertTrue("MainActivity must apply C++20 parallax stack math for panel feature previews", mainSrc.contains("private fun applyPanelPreviewProgress("))
        assertTrue("MainActivity must animate bottom dock tab transitions smoothly", mainSrc.contains("private fun animateDockTabEntry("))

        val workspaceSrc = readAndroidSrc("ui/panel/PinnedFeatureWorkspaceView.kt")
        assertTrue("PinnedFeatureWorkspaceView must freeze updates during exit animation", workspaceSrc.contains("var isFrozenForExit: Boolean = false"))
        assertTrue("PinnedFeatureWorkspaceView must clean focus/voice on exit", workspaceSrc.contains("fun prepareForExit()"))
    }

    @Test
    fun universalBottomDockDrawerPolicyAndBotTopBarLayoutHoldWithoutConflicts() {
        // 1. Every bottom-dock root tab permits rightward swipe to open the Session Drawer
        val rootDocks = listOf(
            AppStore.CORE_CHAT_ID,
            AppStore.CORE_BOT_ID,
            AppStore.CORE_PANEL_ID,
            AppStore.DOCK_CHIEF_ID,
            "dock_feat_projects",
            "dock_feat_drawing",
            "dock_proj_nexus",
        )
        for (dockId in rootDocks) {
            assertTrue(
                "Root dock tab $dockId must allow swiping right to open Session Drawer",
                BottomDockDrawerPolicy.canSwipeOpenDrawer(
                    activeDockId = dockId,
                    isPushedWorkspaceActive = false,
                    isBotPushedActive = false,
                    isPanelPreviewActive = false,
                    hasActiveMiniProgram = false,
                ),
            )
        }

        // 2. Any pushed overlay, unpinned Panel preview, mini-program modal, pull shelf,
        //    inline Bot search, or Chief multi-select MUST block drawer swipe
        assertFalse(
            BottomDockDrawerPolicy.canSwipeOpenDrawer(
                activeDockId = AppStore.CORE_CHAT_ID,
                isPushedWorkspaceActive = true,
                isBotPushedActive = false,
                isPanelPreviewActive = false,
                hasActiveMiniProgram = false,
            ),
        )
        assertFalse(
            BottomDockDrawerPolicy.canSwipeOpenDrawer(
                activeDockId = AppStore.CORE_BOT_ID,
                isPushedWorkspaceActive = false,
                isBotPushedActive = true,
                isPanelPreviewActive = false,
                hasActiveMiniProgram = false,
            ),
        )
        assertFalse(
            BottomDockDrawerPolicy.canSwipeOpenDrawer(
                activeDockId = AppStore.CORE_PANEL_ID,
                isPushedWorkspaceActive = false,
                isBotPushedActive = false,
                isPanelPreviewActive = true,
                hasActiveMiniProgram = false,
            ),
        )
        assertFalse(
            BottomDockDrawerPolicy.canSwipeOpenDrawer(
                activeDockId = AppStore.CORE_BOT_ID,
                isPushedWorkspaceActive = false,
                isBotPushedActive = false,
                isPanelPreviewActive = false,
                hasActiveMiniProgram = true,
            ),
        )
        assertFalse(
            BottomDockDrawerPolicy.canSwipeOpenDrawer(
                activeDockId = AppStore.CORE_BOT_ID,
                isPushedWorkspaceActive = false,
                isBotPushedActive = false,
                isPanelPreviewActive = false,
                hasActiveMiniProgram = false,
                isBotDarkShelfOpen = true,
            ),
        )
        assertFalse(
            BottomDockDrawerPolicy.canSwipeOpenDrawer(
                activeDockId = AppStore.CORE_BOT_ID,
                isPushedWorkspaceActive = false,
                isBotPushedActive = false,
                isPanelPreviewActive = false,
                hasActiveMiniProgram = false,
                isBotSearchExpanded = true,
            ),
        )
        assertFalse(
            BottomDockDrawerPolicy.canSwipeOpenDrawer(
                activeDockId = AppStore.CORE_PANEL_ID,
                isPushedWorkspaceActive = false,
                isBotPushedActive = false,
                isPanelPreviewActive = false,
                hasActiveMiniProgram = false,
                isPanelDarkShelfOpen = true,
            ),
        )
        assertFalse(
            BottomDockDrawerPolicy.canSwipeOpenDrawer(
                activeDockId = AppStore.DOCK_CHIEF_ID,
                isPushedWorkspaceActive = false,
                isBotPushedActive = false,
                isPanelPreviewActive = false,
                hasActiveMiniProgram = false,
                isDockedChiefMultiSelectActive = true,
            ),
        )

        // 3. Bot top bar [Drawer | SegmentedTabs | Search + Plus] NEVER overlaps on any screen width
        val leftW = 40
        val rightW = 86 // 40 + 6 + 40
        val prefSegW = 172
        val gap = 8
        for (contentW in listOf(292, 332, 365, 384, 412)) {
            val b = BotTopBarMath.computeSegmentedBounds(
                contentWidthPx = contentW,
                leftReservedPx = leftW,
                rightReservedPx = rightW,
                preferredWidthPx = prefSegW,
                minGapPx = gap,
            )
            assertTrue("Segmented left (${b.leftPx}) must clear left drawer button", b.leftPx >= leftW + gap)
            assertTrue(
                "Segmented right (${b.leftPx + b.widthPx}) must clear right [search+plus] group",
                b.leftPx + b.widthPx <= contentW - rightW - gap,
            )
            assertTrue("Segmented width must remain positive", b.widthPx > 0)
        }
        // Wide screen (384dp inner): segmented capsule is dead-center
        val wide = BotTopBarMath.computeSegmentedBounds(384, leftW, rightW, prefSegW, gap)
        assertEquals(prefSegW, wide.widthPx)
        assertEquals((384 - prefSegW) / 2, wide.leftPx)

        // 4. AppStore routing invariants:
        //    - Pinned Chief -> docked tab (sidebar icon, no push); Chief from Bot list -> pushed (back button)
        //    - Pinned Project -> stays on docked project tab; tapping session pushes & backs out to docked project
        val savedDock = AppStore.dockItems.toList()
        val savedActiveDock = AppStore.activeDockId
        val savedActiveSession = AppStore.activeSessionId
        var createdTestProjectId: String? = null
        try {
            val chiefTile = AppStore.pinnableTiles.first { it.targetId == "feat_chief" }
            val chiefConv = AppStore.resolveChiefConversation()!!
            assertTrue(AppStore.pinTileToDock(chiefTile, AppStore.dockItems.size))

            // Opening Chief from bottom dock -> docked root mode (top-left SIDEBAR, swipe enabled)
            AppStore.selectDockItem(AppStore.DOCK_CHIEF_ID)
            assertEquals(AppStore.DOCK_CHIEF_ID, AppStore.activeDockId)
            assertTrue(AppStore.isDockedChiefTabActive)
            assertFalse(AppStore.isBotPushedActive)

            // Opening Chief from Bot Messages / Contacts -> pushed detail mode (top-left BACK, swipe disabled)
            AppStore.selectDockItem(AppStore.CORE_BOT_ID)
            AppStore.openBotConversation(chiefConv.id)
            assertEquals(AppStore.CORE_BOT_ID, AppStore.activeDockId)
            assertTrue(AppStore.isBotPushedActive)
            assertFalse(AppStore.isDockedChiefTabActive)
            assertTrue(AppStore.navigateBackInBotStack())
            assertFalse(AppStore.isBotPushedActive)
            assertEquals(AppStore.CORE_BOT_ID, AppStore.activeDockId)
            assertTrue(AppStore.unpinDockItem(AppStore.DOCK_CHIEF_ID))

            // Pinning an individual project -> docked tab with drawer swipe; opening session pushes & pops cleanly back
            val projectTile = AppStore.pinnableTiles.firstOrNull { it.kind == PinnableKind.PROJECT }
                ?: run {
                    val created = AppStore.createProjectRecordOnly("test-dock-project", "dock test")
                    createdTestProjectId = created.id
                    AppStore.pinnableTiles.first { it.kind == PinnableKind.PROJECT && it.targetId == created.id }
                }
            val projectId = projectTile.targetId
            val projectDockId = "dock_$projectId"
            assertTrue(AppStore.pinTileToDock(projectTile, AppStore.dockItems.size))
            AppStore.selectDockItem(projectDockId)
            assertEquals(projectDockId, AppStore.activeDockId)
            assertEquals(projectId, AppStore.activePinnedProjectId())
            assertFalse("Pinned project root tab must stay docked without pushed overlay", AppStore.isPushedWorkspaceDockActive())

            val projSession = AppStore.openOrReuseBlankProjectSession(projectId)
            assertEquals(projectDockId, AppStore.activeDockId)
            assertTrue(AppStore.isPushedWorkspaceDockActive())
            assertTrue("Back from session inside pinned project tab exits directly to docked project", AppStore.willPopExitPushedStack())
            assertTrue(AppStore.navigateBackWithinChatTab())
            assertEquals(projectDockId, AppStore.activeDockId)
            assertFalse(AppStore.isPushedWorkspaceDockActive())
            assertTrue(AppStore.unpinDockItem(projectDockId))
            assertEquals(AppStore.CORE_PANEL_ID, AppStore.activeDockId)
            AppStore.deleteSession(projSession.id)
        } finally {
            createdTestProjectId?.let { AppStore.deleteProject(it, deleteInnerSessions = true) }
            AppStore.closePanelFeaturePreview()
            AppStore.dockItems.apply { clear(); addAll(savedDock) }
            AppStore.selectDockItem(savedActiveDock)
            AppStore.selectSession(savedActiveSession)
        }

        // 5. Source contracts across all 5 root tabs & pushed views
        val botSrc = readAndroidSrc("ui/bot/BotTabView.kt")
        assertTrue("BotTabView must wire circular SIDEBAR button on left", botSrc.contains("AppIconDrawable(AppIcon.SIDEBAR, p.textPrimary"))
        assertTrue("BotTabView must group searchBtn and plusBtn together on the right", botSrc.contains("topRightActionsRow.addView(searchBtn") && botSrc.contains("topRightActionsRow.addView(\n            plusBtn"))
        assertTrue("BotTabView SubTabSwipePager must report canScrollHorizontally so drawer swipe works on Messages without breaking Contacts->Messages swipe", botSrc.contains("override fun canScrollHorizontally(direction: Int)"))

        val panelSrc = readAndroidSrc("ui/panel/PanelTabView.kt")
        assertTrue("PanelTabView must render circular SIDEBAR drawer trigger", panelSrc.contains("AppIconDrawable(AppIcon.SIDEBAR, p.textPrimary"))
        assertTrue("PanelTabView drawer trigger must invoke onOpenDrawer()", panelSrc.contains("onOpenDrawer()"))

        val botChatSrc = readAndroidSrc("ui/bot/BotChatDetailView.kt")
        assertTrue("Docked Chief tab must render SIDEBAR icon while pushed Bot chat renders BACK icon", botChatSrc.contains("AppIconDrawable(AppIcon.SIDEBAR, p.textPrimary") && botChatSrc.contains("AppIconDrawable(AppIcon.BACK, p.textPrimary"))
        assertTrue("Docked Chief leading button must open drawer while pushed Bot chat navigates back", botChatSrc.contains("if (isDockedTab) {\n                onOpenDrawer()\n            } else {\n                onBack()\n            }"))

        val pinnedSrc = readAndroidSrc("ui/panel/PinnedFeatureWorkspaceView.kt")
        assertTrue("PinnedFeatureWorkspaceView must show SIDEBAR on docked tabs and BACK on unpinned previews", pinnedSrc.contains("AppIconDrawable(AppIcon.SIDEBAR, p.textPrimary") && pinnedSrc.contains("AppIconDrawable(AppIcon.BACK, p.textPrimary"))
        assertTrue("PinnedFeatureWorkspaceView must dispatch onOpenDrawer when docked and onBackFromPreview when previewing", pinnedSrc.contains("if (currentPreviewTile != null) {\n                onBackFromPreview()\n            } else {\n                onOpenDrawer()\n            }"))

        val mainSrc = readAndroidSrc("MainActivity.kt")
        assertTrue("MainActivity must evaluate universal drawer swipe via BottomDockDrawerPolicy", mainSrc.contains("BottomDockDrawerPolicy.canSwipeOpenDrawer("))
        assertFalse(
            "MainActivity back handler must close drawer from ANY bottom-dock tab, not only CORE_CHAT_ID",
            mainSrc.contains("AppStore.activeDockId == AppStore.CORE_CHAT_ID && pushDrawerLayout.isOpen"),
        )
    }
}
