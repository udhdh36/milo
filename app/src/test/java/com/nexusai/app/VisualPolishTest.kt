package com.nexusai.app

import com.nexusai.app.core.AppTheme
import com.nexusai.app.core.fittingModelLabel
import com.nexusai.app.model.computeBubbleRelativeLuminance
import com.nexusai.app.core.buildTopAtmosphericGradientStops
import com.nexusai.app.ui.components.BorderlessDockMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VisualPolishTest {
    private fun source(path: String): String {
        val file = File("src/main/java/com/nexusai/app/ui/$path.kt")
        return (if (file.exists()) file else File("app", file.path)).readText()
    }

    @Test
    fun modelLabelNeverEllipsizesToAnAmbiguousPrefix() {
        val full = "Antigravity Gemini 4 Neon"
        fun fit(max: Int) = fittingModelLabel(full, "Gemini 4 Neon") { it.length <= max }
        assertEquals(full, fit(40))
        assertEquals("Gemini 4 Neon", fit(14))
        assertEquals("Neon", fit(5))
        assertEquals("", fit(3))
    }

    @Test
    fun modelPickerKeepsBothAnchoredEntryPoints() {
        val picker = source("chat/ModelSelectorSheet")
        assertEquals(2, picker.split("preferredWidthDp = 316f").size - 1)
        assertFalse(picker.contains("needsModelDialog"))
        assertFalse(source("components/FullScreenPushDrawerLayout").contains("settledVeilAlpha"))
    }

    @Test
    fun topFadeScrimKeepsOriginalOpticalCurveLocked() {
        val alpha = buildTopAtmosphericGradientStops(0, steps = 101).first.map { it ushr 24 }
        assertEquals(255, alpha.first())
        assertTrue("Midpoint must follow original sin^2.35 atmospheric curve, got ${alpha[50]}", alpha[50] in 105..120)
        assertTrue(alpha.zipWithNext().all { (a, b) -> a >= b })
        assertEquals(0, alpha.last())
        val uiKit = File("src/main/java/com/nexusai/app/core/UiKit.kt").let { if (it.exists()) it else File("app", it.path) }.readText()
        assertFalse(uiKit.contains("protectChatHeader"))
        assertFalse(source("chat/SessionTabView").contains("protectChatHeader"))
        assertFalse(source("chat/SessionTabView").contains("protectHeader"))
        assertFalse(source("bot/BotChatDetailView").contains("protectChatHeader"))
    }

    @Test
    fun secondaryTextIsLegibleInBothThemes() {
        for (palette in listOf(AppTheme.Light, AppTheme.Dark)) {
            val fg = computeBubbleRelativeLuminance(palette.textSecondary)
            for (color in listOf(palette.segmentedTrackBg, palette.bgSurface, palette.composerBg, palette.bgDrawer)) {
                val bg = computeBubbleRelativeLuminance(color)
                val ratio = (maxOf(fg, bg) + 0.05) / (minOf(fg, bg) + 0.05)
                assertTrue("Contrast $ratio", ratio >= 4.5)
            }
        }
    }

    @Test
    fun landscapeKeyboardLeavesRoomForAnEditableLineAndHidesOnlyOverlappingHeaders() {
        assertEquals(1, BorderlessDockMath.composerLineLimit(240, 180, 65))
        assertEquals(5, BorderlessDockMath.composerLineLimit(1200, 180, 65))
        assertTrue(BorderlessDockMath.composerOverlapsHeader(true, 945, 620f, 265, 195))
        assertFalse(BorderlessDockMath.composerOverlapsHeader(true, 2400, 870f, 265, 195))
        assertFalse(BorderlessDockMath.composerOverlapsHeader(false, 945, 620f, 265, 195))
    }

    @Test
    fun bothComposersKeepFullTouchTargets() {
        for (file in listOf("chat/SessionTabView", "bot/BotChatDetailView")) {
            val code = source(file)
            assertTrue(code.contains("Icon, LayoutParams(dp(21f), dp(21f), Gravity.CENTER)"))
            assertTrue(code.contains("EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN"))
            assertTrue(code.contains("inlineModelTrigger.setModelLabel("))
            assertTrue(code.contains("plusBtn, LinearLayout.LayoutParams(dp(44f), dp(44f))"))
            assertTrue(code.contains("actionCircleBtn,\n            LinearLayout.LayoutParams(dp(44f), dp(44f))"))
            assertTrue(code.contains("inlineModelTrigger, LayoutParams(LayoutParams.WRAP_CONTENT, dp(44f))"))
        }
    }

    @Test
    fun emptyWorkspacesKeepCreationInOnePlaceAcrossBothEntryPoints() {
        val chat = source("chat/SessionTabView")
        val pinned = source("panel/PinnedFeatureWorkspaceView")
        for (items in listOf("projects", "scheduledTasks")) {
            assertTrue(chat.contains("showNewChatBtn = AppStore.$items.isNotEmpty()"))
            assertTrue(pinned.contains("-> AppStore.$items.isNotEmpty()"))
        }
        assertTrue(source("chat/ProjectsHubView").contains("searchBar.visibility = if (noProjects) View.GONE"))
        assertTrue(source("chat/ScheduledTasksView").contains("EmptyState(title, all.isEmpty()"))
        val panel = source("panel/PanelTabView")
        assertTrue(panel.substringAfter("private fun computeMainPanelSignature").substringBefore("private fun rebuildMainPanel").contains("append(editingPins)"))
        assertTrue(panel.contains("if (editingPins || isPinned)"))
    }
}
