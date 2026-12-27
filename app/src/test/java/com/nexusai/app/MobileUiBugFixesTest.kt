package com.nexusai.app

import com.nexusai.app.core.DisplayModeCandidate
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDiffFile
import com.nexusai.app.model.BotForwardRecord
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotRunDiffCard
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.UserBubblePreset
import com.nexusai.app.model.computeBubbleRelativeLuminance
import com.nexusai.app.model.parseBubbleHexColor
import com.nexusai.app.runtime.MiloHostDiscovery
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.runtime.TransportKind
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.BotPersistence
import com.nexusai.app.state.ChatPersistence
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.chat.ChatScrollMath
import com.nexusai.app.ui.chat.MdBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class MobileUiBugFixesTest {

    @Test
    fun shortNonScrollableListWithNegativeStackFromEndOffsetReportsZeroDistanceAndHidesArrow() {
        // Reproduces LinearLayoutManager + stackFromEnd=true where ScrollbarHelper produces a negative offset.
        val distance = ChatScrollMath.computeDistanceFromBottomPx(
            canScrollDown = false,
            itemCount = 2,
            lastVisiblePos = 1,
            lastChildDecoratedBottom = 1480,
            viewportBottomEdge = 1520,
            scrollRange = 900,
            scrollOffset = -800,
            scrollExtent = 900,
            fallbackRowHeightPx = 180,
        )
        assertEquals(0, distance)
        assertFalse(
            ChatScrollMath.shouldShowScrollToBottomButton(
                isChatVisible = true,
                hasBlockingOverlay = false,
                itemCount = 2,
                canScrollDown = false,
                distanceFromBottomPx = distance,
                thresholdPx = 400,
            ),
        )
    }

    @Test
    fun exactLastChildBottomGovernsDistanceWhenLastItemVisibleAndTall() {
        // Last item visible and flush at viewport bottom -> distance 0 regardless of estimated scrollbar skew.
        assertEquals(
            0,
            ChatScrollMath.computeDistanceFromBottomPx(
                canScrollDown = true,
                itemCount = 8,
                lastVisiblePos = 7,
                lastChildDecoratedBottom = 1600,
                viewportBottomEdge = 1600,
                scrollRange = 5000,
                scrollOffset = 3000,
                scrollExtent = 1600,
                fallbackRowHeightPx = 180,
            ),
        )

        // Tall markdown item overhangs viewport bottom by 320px -> exact 320px returned.
        val overhang = ChatScrollMath.computeDistanceFromBottomPx(
            canScrollDown = true,
            itemCount = 8,
            lastVisiblePos = 7,
            lastChildDecoratedBottom = 1920,
            viewportBottomEdge = 1600,
            scrollRange = 5000,
            scrollOffset = 3400,
            scrollExtent = 1600,
            fallbackRowHeightPx = 180,
        )
        assertEquals(320, overhang)
        assertTrue(
            ChatScrollMath.shouldShowScrollToBottomButton(
                isChatVisible = true,
                hasBlockingOverlay = false,
                itemCount = 8,
                canScrollDown = true,
                distanceFromBottomPx = overhang,
                thresholdPx = 280,
            ),
        )
    }

    @Test
    fun remainingItemsBelowViewportEnforceMinimumDistanceAndOverlaysSuppressArrow() {
        val dist = ChatScrollMath.computeDistanceFromBottomPx(
            canScrollDown = true,
            itemCount = 12,
            lastVisiblePos = 6,
            lastChildDecoratedBottom = null,
            viewportBottomEdge = 1600,
            scrollRange = 2000,
            scrollOffset = 350,
            scrollExtent = 1600,
            fallbackRowHeightPx = 180,
        )
        // 5 items remaining * 180px = 900px > scrollbar estimate 50px.
        assertEquals(900, dist)

        assertTrue(
            ChatScrollMath.shouldShowScrollToBottomButton(
                isChatVisible = true,
                hasBlockingOverlay = false,
                itemCount = 12,
                canScrollDown = true,
                distanceFromBottomPx = dist,
                thresholdPx = 392,
            ),
        )
        assertFalse(
            ChatScrollMath.shouldShowScrollToBottomButton(
                isChatVisible = true,
                hasBlockingOverlay = true,
                itemCount = 12,
                canScrollDown = true,
                distanceFromBottomPx = dist,
                thresholdPx = 392,
            ),
        )
        assertFalse(
            ChatScrollMath.shouldShowScrollToBottomButton(
                isChatVisible = false,
                hasBlockingOverlay = false,
                itemCount = 12,
                canScrollDown = true,
                distanceFromBottomPx = dist,
                thresholdPx = 392,
            ),
        )
    }

    @Test
    fun alphabetSidebarUsesFloorCellMappingInsteadOfHalfCellRounding() {
        // 27 buckets ('A'..'Z','#'), topPad = 12f, cellHeight = 30f
        assertEquals(0, ChatScrollMath.computeAlphabetIndex(y = 0f, topPad = 12f, cellHeight = 30f, count = 27))
        // Lower half of cell 0 (y = 12 + 24 = 36f) must still map to cell 0, not 1.
        assertEquals(0, ChatScrollMath.computeAlphabetIndex(y = 36f, topPad = 12f, cellHeight = 30f, count = 27))
        // Upper half of cell 1 (y = 12 + 30 + 2 = 44f) maps to cell 1.
        assertEquals(1, ChatScrollMath.computeAlphabetIndex(y = 44f, topPad = 12f, cellHeight = 30f, count = 27))
        // Clamps out-of-bounds bottom touch to last index.
        assertEquals(26, ChatScrollMath.computeAlphabetIndex(y = 9999f, topPad = 12f, cellHeight = 30f, count = 27))
    }

    @Test
    fun wireCodecPreservesApprovalRunDiffAndForwardCardsAcrossEncodeDecode() {
        val diffCard = BotRunDiffCard(
            summary = "2 files updated",
            files = listOf(BotDiffFile("src/Main.kt", additions = 12, deletions = 3, diffSnippet = "+val ok = true")),
        )
        val approvalCard = BotApprovalCard(
            id = "ap_1",
            title = "Approve Build",
            hostName = "Mac",
            commandPreview = "./gradlew test",
            riskLabel = "LOW",
            decision = ApprovalDecision.APPROVED,
        )
        val chatMsg = ChatMessage(
            id = "msg_1",
            isUser = false,
            text = "Done",
            timestamp = "刚刚",
            approvalCard = approvalCard,
            runDiffCard = diffCard,
            thinkingText = "Thought chain",
        )
        val decodedMsg = MiloWireCodec.decodeChatMessage(MiloWireCodec.encodeChatMessage(chatMsg))
        assertEquals("ap_1", decodedMsg.approvalCard?.id)
        assertEquals(ApprovalDecision.APPROVED, decodedMsg.approvalCard?.decision)
        assertEquals("2 files updated", decodedMsg.runDiffCard?.summary)
        assertEquals("src/Main.kt", decodedMsg.runDiffCard?.files?.firstOrNull()?.path)
        assertEquals("Thought chain", decodedMsg.thinkingText)

        val bubble = BotChatBubble(
            id = "b_1",
            isFromUser = false,
            text = "Summary",
            timestamp = "刚刚",
            runDiffCard = diffCard,
            forwardRecord = BotForwardRecord("Merged Thread", listOf("Line A", "Line B")),
        )
        val decodedBubble = MiloWireCodec.decodeBotBubble(MiloWireCodec.encodeBotBubble(bubble))
        assertEquals("2 files updated", decodedBubble.runDiffCard?.summary)
        assertEquals("Merged Thread", decodedBubble.forwardRecord?.title)
        assertEquals(listOf("Line A", "Line B"), decodedBubble.forwardRecord?.lines)
    }

    @Test
    fun botPersistenceV2RoundTripsProcessStepUidAndMarkdownCachesStreamingPrefixes() {
        val baseBot = AppStore.bots.first()
        val baseConv = AppStore.botConversations.first()
        val stepWithUid = BotProcessStep(
            title = "Run Check",
            command = "go test ./...",
            durationLabel = "12ms",
            outputLog = "ok",
            isWarning = false,
            uid = "step_uid_99",
        )
        val convWithStep = baseConv.copy(
            messages = mutableListOf(
                BotChatBubble(
                    id = "b_uid",
                    isFromUser = false,
                    text = "ok",
                    timestamp = "刚刚",
                    processSteps = listOf(stepWithUid),
                ),
            ),
        )
        val baos = ByteArrayOutputStream()
        BotPersistence.saveToStream(baos, listOf(baseBot), listOf(convWithStep))
        val loaded = BotPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))!!
        val loadedStep = loaded.second.first().messages.first().processSteps.first()
        assertEquals("step_uid_99", loadedStep.uid)
        assertEquals("Run Check", loadedStep.title)

        val doc = "# Title\n\n" + "Alpha paragraph with details. ".repeat(8) + "\n\n[report](file:///tmp/report.md)"
        val blocksA = ChatMarkdownRenderer.tokenizeBlocks(doc)
        val blocksB = ChatMarkdownRenderer.tokenizeBlocks(doc + "\n\nTail block")
        assertTrue(blocksA.first() is MdBlock.Heading)
        assertTrue(blocksB.size >= blocksA.size)
        assertEquals(TransportKind.USB, MiloHostDiscovery.classifyTransport("ws://[::1]:8787/ws"))
    }

    @Test
    fun highRefreshModeSelectorPicksMaxHzAtExactCurrentResolutionWithoutSwitchingResolution() {
        val modes = listOf(
            DisplayModeCandidate(modeId = 1, physicalWidth = 1440, physicalHeight = 3120, refreshRate = 60.0f),
            DisplayModeCandidate(modeId = 2, physicalWidth = 1440, physicalHeight = 3120, refreshRate = 90.0f),
            DisplayModeCandidate(modeId = 3, physicalWidth = 1440, physicalHeight = 3120, refreshRate = 120.0f),
            DisplayModeCandidate(modeId = 4, physicalWidth = 1080, physicalHeight = 2340, refreshRate = 144.0f),
        )
        // Must pick 120Hz at exact 1440x3120, never 1080x2340@144Hz
        assertEquals(
            3,
            DisplayRefreshRateHelper.selectPreferredHighRefreshModeId(
                currentPhysicalWidth = 1440,
                currentPhysicalHeight = 3120,
                currentRefreshRate = 60.0f,
                currentModeId = 1,
                supportedModes = modes,
            ),
        )

        // When current mode is already at peak refresh rate (within 0.01Hz tolerance), retain currentModeId
        val jitterModes = listOf(
            DisplayModeCandidate(modeId = 10, physicalWidth = 1080, physicalHeight = 2400, refreshRate = 120.0f),
            DisplayModeCandidate(modeId = 11, physicalWidth = 1080, physicalHeight = 2400, refreshRate = 120.005f),
        )
        assertEquals(
            10,
            DisplayRefreshRateHelper.selectPreferredHighRefreshModeId(
                currentPhysicalWidth = 1080,
                currentPhysicalHeight = 2400,
                currentRefreshRate = 120.0f,
                currentModeId = 10,
                supportedModes = jitterModes,
            ),
        )

        // Pure 60Hz panel returns 0 (no forced display mode override)
        assertEquals(
            0,
            DisplayRefreshRateHelper.selectPreferredHighRefreshModeId(
                currentPhysicalWidth = 1080,
                currentPhysicalHeight = 2400,
                currentRefreshRate = 60.0f,
                currentModeId = 1,
                supportedModes = listOf(DisplayModeCandidate(1, 1080, 2400, 60.0f)),
            ),
        )

        val spec120 = DisplayRefreshRateHelper.selectPreferredHighRefreshSpec(
            currentPhysicalWidth = 1440,
            currentPhysicalHeight = 3120,
            currentRefreshRate = 60.0f,
            currentModeId = 1,
            supportedModes = modes,
        )
        assertEquals(3, spec120?.modeId)
        assertEquals(120.0f, spec120?.refreshRate)
    }

    @Test
    fun allAndroidAnimationLoopsAndSubWindowsEnforce120Hz() {
        val repoRoot = listOf(java.io.File("."), java.io.File(".."))
            .first { java.io.File(it, "app/src/main/java/com/nexusai/app/MainActivity.kt").isFile }

        fun readSrc(rel: String): String = java.io.File(repoRoot, rel).readText()

        // 1. LiveBrowserProgressBar must be driven by Choreographer (120Hz), never 32ms/24ms postDelayed
        val browserSrc = readSrc("app/src/main/java/com/nexusai/app/ui/bot/LiveBrowserTakeoverSheet.kt")
        assertTrue(browserSrc.contains("class LiveBrowserProgressBar(context: Context) : View(context), Choreographer.FrameCallback"))
        assertFalse(browserSrc.contains("postDelayed(this, 32L)"))
        assertFalse(browserSrc.contains("postDelayed(this, 24L)"))

        // 2. Choreographer avatar loops must use 120Hz first-frame dt fallback (never 1f / 60f)
        for (rel in listOf(
            "app/src/main/java/com/nexusai/app/ui/bot/BotTabView.kt",
            "app/src/main/java/com/nexusai/app/ui/bot/BotProfileView.kt",
            "app/src/main/java/com/nexusai/app/ui/bot/BotChatDetailView.kt",
        )) {
            val src = readSrc(rel)
            assertFalse("$rel must not use 60Hz first-frame dt fallback", src.contains("1f / 60f"))
            assertTrue("$rel must use 120Hz first-frame dt fallback", src.contains("1f / 120f"))
        }

        // 3. Every secondary Window / Dialog / Overlay / Popup / Activity must apply peak 120Hz refresh rate so LTPO never drops to 60Hz
        for (rel in listOf(
            "app/src/main/java/com/nexusai/app/MainActivity.kt",
            "app/src/main/java/com/nexusai/app/ui/components/HostSwitchProgressOverlay.kt",
            "app/src/main/java/com/nexusai/app/ui/components/MiloToast.kt",
            "app/src/main/java/com/nexusai/app/ui/components/MonochromeDialog.kt",
            "app/src/main/java/com/nexusai/app/ui/components/AnchoredPopover.kt",
            "app/src/main/java/com/nexusai/app/ui/components/QrScannerActivity.kt",
            "app/src/main/java/com/nexusai/app/ui/bot/BotSheets.kt",
            "app/src/main/java/com/nexusai/app/ui/bot/LiveBrowserTakeoverSheet.kt",
            "app/src/main/java/com/nexusai/app/core/AttachmentMediaPreview.kt",
            "app/src/main/java/com/nexusai/app/ui/chat/ForkSessionSheet.kt",
        )) {
            val src = readSrc(rel)
            assertTrue("$rel must request peak 120Hz refresh rate", src.contains("DisplayRefreshRateHelper.applyPeakRefreshRate"))
        }

        // 4. Panel & Pinned Feature Workspace scroll containers must explicitly vote REQUESTED_FRAME_RATE_CATEGORY_HIGH on Android 15+
        for (rel in listOf(
            "app/src/main/java/com/nexusai/app/ui/panel/PanelTabView.kt",
            "app/src/main/java/com/nexusai/app/ui/panel/PinnedFeatureWorkspaceView.kt",
        )) {
            val src = readSrc(rel)
            assertTrue("$rel must apply high frame rate category on scroll containers", src.contains("DisplayRefreshRateHelper.applyHighFrameRate"))
        }
        val helperSrc = readSrc("app/src/main/java/com/nexusai/app/core/DisplayRefreshRateHelper.kt")
        assertTrue("DisplayRefreshRateHelper must recursively boost scroll containers via applyHighFrameRateTree", helperSrc.contains("fun applyHighFrameRateTree("))
    }

    @Test
    fun themeColorPresetUpdatesAccentUnreadReasoningAndLinkPaletteNotJustUserBubble() {
        val savedPreset = AppStore.userBubblePreset
        val savedCustom = AppStore.customUserBubbleColor
        val savedTheme = AppStore.themeMode
        try {
            val legacyLightGreen = 0xFF10A37F.toInt()
            val legacyDarkGreen = 0xFF19C396.toInt()

            for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
                AppStore.setThemeMode(mode)
                val isDark = mode == ThemeMode.DARK

                // Non-emerald presets must update accent, botAccent, accentSoft, and userChatBubble together
                for (preset in UserBubblePreset.entries) {
                    if (preset == UserBubblePreset.EMERALD || preset == UserBubblePreset.CUSTOM) continue
                    AppStore.setUserBubblePreset(preset)
                    val pal = AppStore.palette
                    assertTrue("accent still legacy light green for $preset ($mode)", pal.accent != legacyLightGreen)
                    assertTrue("accent still legacy dark green for $preset ($mode)", pal.accent != legacyDarkGreen)
                    assertEquals(pal.accent, pal.botAccent)
                    assertTrue("accentSoft alpha missing", (pal.accentSoft ushr 24) > 0)
                    assertEquals(pal.accent and 0x00FFFFFF, pal.accentSoft and 0x00FFFFFF)
                    val lum = computeBubbleRelativeLuminance(pal.accent)
                    if (isDark) {
                        assertTrue("Dark accent luminance $lum too dark for $preset", lum >= 0.20)
                    } else {
                        assertTrue("Light accent luminance $lum too light for $preset", lum <= 0.42)
                    }
                    assertTrue(
                        "onAccent must contrast with accent for $preset ($mode)",
                        pal.onAccent != pal.accent,
                    )
                }

                // Compare two distinct non-emerald presets: both bubble and accent must diverge
                AppStore.setUserBubblePreset(UserBubblePreset.OCEAN_BLUE)
                val bluePal = AppStore.palette
                AppStore.setUserBubblePreset(UserBubblePreset.CRIMSON_ROSE)
                val rosePal = AppStore.palette
                assertTrue(bluePal.accent != rosePal.accent)
                assertTrue(bluePal.userChatBubble != rosePal.userChatBubble)

                // Custom colors (bright yellow & deep slate) maintain readable accent contrast
                val warmYellow = parseBubbleHexColor("#FDE68A")!!
                AppStore.setCustomUserBubbleColor(warmYellow)
                val yellowPal = AppStore.palette
                assertEquals(warmYellow, yellowPal.userChatBubble)
                assertTrue(yellowPal.accent != legacyLightGreen && yellowPal.accent != legacyDarkGreen)
                if (!isDark) {
                    assertTrue(computeBubbleRelativeLuminance(yellowPal.accent) <= 0.42)
                }

                val deepNavy = parseBubbleHexColor("#1E293B")!!
                AppStore.setCustomUserBubbleColor(deepNavy)
                val navyPal = AppStore.palette
                assertEquals(deepNavy, navyPal.userChatBubble)
                if (isDark) {
                    assertTrue(computeBubbleRelativeLuminance(navyPal.accent) >= 0.22)
                }
            }
        } finally {
            AppStore.setThemeMode(savedTheme)
            AppStore.setCustomUserBubbleColor(savedCustom)
            AppStore.setUserBubblePreset(savedPreset)
        }
    }

    @Test
    fun attachmentCodecPersistenceAndMarkdownMediaBlocksRoundTrip() {
        val richAtt = ComposerAttachment(
            id = "att_rich_1",
            kind = AttachmentKind.VIDEO,
            name = "screen_demo.mp4",
            uriString = "file:///data/user/0/com.nexusai.app/files/attachments/screen_demo.mp4",
            remotePath = "/v1/attachments/screen_demo.mp4",
            mimeType = "video/mp4",
            sizeBytes = 3L * 1024L * 1024L,
        )
        assertEquals("MP4", richAtt.inferredExtension())
        assertEquals("3.0 MB", richAtt.formattedSizeLabel())

        // 1. MiloWireCodec attachment round-trip
        val encodedJson = MiloWireCodec.encodeAttachment(richAtt)
        val decodedAtt = MiloWireCodec.decodeAttachment(encodedJson)
        assertEquals(richAtt, decodedAtt)

        // 2. ChatPersistence v6 round-trip
        val session = ChatSession(
            id = "sess_att_test",
            title = "Attachment Test",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage(
                    id = "m_u1",
                    isUser = true,
                    text = "",
                    timestamp = "刚刚",
                    attachments = listOf(richAtt),
                ),
            ),
            stagedAttachments = listOf(richAtt),
        )
        val chatBaos = ByteArrayOutputStream()
        ChatPersistence.saveToStream(
            out = chatBaos,
            snap = ChatPersistence.Snapshot(
                projects = emptyList(),
                sessions = listOf(session),
                scheduledTasks = emptyList(),
                activeSessionId = session.id,
                lastStandaloneSessionId = session.id,
                themeMode = ThemeMode.DARK,
                chatFontScale = com.nexusai.app.model.ChatFontScale.STANDARD,
                codeWordWrap = false,
                defaultWorkspaceIsolation = com.nexusai.app.model.WorkspaceIsolationMode.LOCAL,
                defaultProjectsRootPath = "~/Workspace",
                worktreeLocationMode = com.nexusai.app.model.WorktreeLocationMode.CENTRAL_CACHE,
                defaultBranchPrefix = "milo/",
                autoInitGitOnCreate = true,
                autoPullBeforeWorktree = true,
                hapticsEnabled = true,
                notifyOnApprovalRequired = true,
                notifyOnTaskComplete = true,
                keepBackgroundStreamAlive = true,
                defaultProviderName = "Claude",
                defaultModelName = "Claude 4.6 Opus",
                defaultReasoningEffort = com.nexusai.app.model.ReasoningEffort.HIGH,
                defaultModelPermission = com.nexusai.app.model.ModelPermission.APPROVAL,
                defaultFastMode = false,
            ),
        )
        val reloadedSnap = ChatPersistence.loadFromStream(ByteArrayInputStream(chatBaos.toByteArray()))!!
        assertEquals(richAtt, reloadedSnap.sessions.first().messages.first().attachments.first())
        assertEquals(richAtt, reloadedSnap.sessions.first().stagedAttachments.first())

        // 3. BotPersistence v3 round-trip
        val bot = AppStore.bots.first()
        val conv = BotConversation(
            botId = bot.id,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                BotChatBubble(
                    id = "b_u1",
                    isFromUser = true,
                    text = "看看视频",
                    timestamp = "刚刚",
                    attachments = listOf(richAtt),
                ),
            ),
            kind = BotConvKind.DIRECT,
        )
        val botBaos = ByteArrayOutputStream()
        BotPersistence.saveToStream(botBaos, listOf(bot), listOf(conv))
        val (_, reloadedConvs) = BotPersistence.loadFromStream(ByteArrayInputStream(botBaos.toByteArray()))!!
        assertEquals(richAtt, reloadedConvs.first().messages.first().attachments.first())

        // 4. ChatMarkdownRenderer tokenizes ![alt](url) into MediaBlock alongside prose
        val blocks = ChatMarkdownRenderer.tokenizeBlocks("说明文字 ![流程图](/v1/attachments/flow.png) 结束语")
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is MdBlock.ParagraphBlock)
        assertEquals(MdBlock.MediaBlock("流程图", "/v1/attachments/flow.png"), blocks[1])
        assertTrue(blocks[2] is MdBlock.ParagraphBlock)
    }

    @Test
    fun continuousQuoteBarGeometryHasZeroGapsAcrossWrappedAndMultiParagraphLines() {
        // 3-line quote at lines 2..4 inside a 7-line TextView (lineSpacingExtra = 18f, firstLineTopOffset = 22)
        val lineTops = intArrayOf(0, 60, 120, 202, 262, 322, 382)
        val lineBottoms = intArrayOf(60, 120, 202, 262, 322, 382, 424)
        val g0 = ChatMarkdownRenderer.computeQuoteBarGeometry(
            curLine = 2,
            spanFirstLine = 2,
            spanLastLine = 4,
            totalLineCount = 7,
            firstLineTop = lineTops[2],
            curLineTop = lineTops[2],
            nextLineTop = lineTops[3],
            lastLineBottom = lineBottoms[4],
            firstLineTopOffsetPx = 22,
            lineSpacingExtraPx = 18f,
            stripeWidthPx = 9f,
        )
        val g1 = ChatMarkdownRenderer.computeQuoteBarGeometry(
            curLine = 3,
            spanFirstLine = 2,
            spanLastLine = 4,
            totalLineCount = 7,
            firstLineTop = lineTops[2],
            curLineTop = lineTops[3],
            nextLineTop = lineTops[4],
            lastLineBottom = lineBottoms[4],
            firstLineTopOffsetPx = 22,
            lineSpacingExtraPx = 18f,
            stripeWidthPx = 9f,
        )
        val g2 = ChatMarkdownRenderer.computeQuoteBarGeometry(
            curLine = 4,
            spanFirstLine = 2,
            spanLastLine = 4,
            totalLineCount = 7,
            firstLineTop = lineTops[2],
            curLineTop = lineTops[4],
            nextLineTop = lineTops[5],
            lastLineBottom = lineBottoms[4],
            firstLineTopOffsetPx = 22,
            lineSpacingExtraPx = 18f,
            stripeWidthPx = 9f,
        )

        // All 3 lines reference the exact same continuous bar bounds
        assertEquals(g0.barTop, g1.barTop, 0.001f)
        assertEquals(g1.barTop, g2.barTop, 0.001f)
        assertEquals(g0.barBottom, g1.barBottom, 0.001f)
        assertEquals(g1.barBottom, g2.barBottom, 0.001f)

        // Adjacent clip slices meet at exact pixel boundaries with zero gap
        assertEquals(g0.clipBottom, g1.clipTop, 0.001f)
        assertEquals(g1.clipBottom, g2.clipTop, 0.001f)
        assertTrue(g0.clipTop <= g0.barTop)
        assertTrue(g2.clipBottom >= g2.barBottom)

        // Trailing lineSpacingExtra (18f) is trimmed on non-last layout line; last layout line keeps full height
        assertEquals(lineTops[2] + 22f + 4.5f, g0.barTop, 0.001f)
        assertEquals(lineBottoms[4] - 18f - 4.5f, g0.barBottom, 0.001f)

        val gLastLayout = ChatMarkdownRenderer.computeQuoteBarGeometry(
            curLine = 6,
            spanFirstLine = 6,
            spanLastLine = 6,
            totalLineCount = 7,
            firstLineTop = lineTops[6],
            curLineTop = lineTops[6],
            nextLineTop = lineBottoms[6],
            lastLineBottom = lineBottoms[6],
            firstLineTopOffsetPx = 0,
            lineSpacingExtraPx = 18f,
            stripeWidthPx = 9f,
        )
        assertEquals(lineBottoms[6] - 4.5f, gLastLayout.barBottom, 0.001f)
    }

    @Test
    fun markdownNestedListsThreeDigitOrderedEmptyQuotesAndAngleBracketLinksParseCleanly() {
        val md = """
            1. 顶层条目
               - 一级嵌套
                 - 二级嵌套
            100. 三位数条目
            >
            > 第一行引用
            > 第二行引用
            >
            参考 [定时任务执行逻辑](</Users/demo/Documents/milo workspace/daemon/internal/orchestrator/engine.go:2767>) 和 [本地文件](/Users/demo/test.kt:12)
        """.trimIndent()
        val blocks = ChatMarkdownRenderer.tokenizeBlocks(md)

        val l1 = blocks[0] as MdBlock.ListItemBlock
        assertEquals("1.", l1.marker)
        assertEquals(0, l1.indentLevel)

        val sub1 = blocks[1] as MdBlock.ListItemBlock
        assertEquals("•", sub1.marker)
        assertEquals(1, sub1.indentLevel)

        val sub2 = blocks[2] as MdBlock.ListItemBlock
        assertEquals("•", sub2.marker)
        assertEquals(2, sub2.indentLevel)

        val l100 = blocks[3] as MdBlock.ListItemBlock
        assertTrue(l100.isOrdered)
        assertEquals("100.", l100.marker)

        val quote = blocks[4] as MdBlock.QuoteBlock
        assertEquals("第一行引用\n第二行引用", quote.text)

        val stripped = ChatMarkdownRenderer.stripMarkdownForSearch(
            "参考 [定时任务执行逻辑](</Users/demo/Documents/milo workspace/daemon/internal/orchestrator/engine.go:2767>) 和 [本地文件](/Users/demo/test.kt:12)",
        )
        assertEquals("参考 定时任务执行逻辑 和 本地文件", stripped)

        // Lone empty '>' quote produces no empty QuoteBlock
        assertTrue(ChatMarkdownRenderer.tokenizeBlocks(">\n>   ").isEmpty())
    }

    @Test
    fun anchoredStreamFollowStopsAtTurnTopAndNeverYanksUnreadContentOffScreen() {
        // Anchor already at or above top reading limit -> 0 scroll delta even if lots of text streams below
        assertEquals(
            0,
            ChatScrollMath.computeAnchoredStreamFollowDeltaPx(
                distanceFromBottomPx = 640,
                anchorDecoratedTopPx = 120,
                topAnchorLimitPx = 132,
            ),
        )
        assertEquals(
            0,
            ChatScrollMath.computeAnchoredStreamFollowDeltaPx(
                distanceFromBottomPx = 640,
                anchorDecoratedTopPx = -200,
                topAnchorLimitPx = 132,
            ),
        )

        // Anchor partway down the screen -> caps scroll delta to remaining headroom above anchor
        assertEquals(
            180,
            ChatScrollMath.computeAnchoredStreamFollowDeltaPx(
                distanceFromBottomPx = 500,
                anchorDecoratedTopPx = 312,
                topAnchorLimitPx = 132,
            ),
        )

        // Small growth with ample headroom -> follows full delta
        assertEquals(
            64,
            ChatScrollMath.computeAnchoredStreamFollowDeltaPx(
                distanceFromBottomPx = 64,
                anchorDecoratedTopPx = 900,
                topAnchorLimitPx = 132,
            ),
        )

        // Missing anchor (scrolled off-screen) or already at bottom -> 0
        assertEquals(
            0,
            ChatScrollMath.computeAnchoredStreamFollowDeltaPx(
                distanceFromBottomPx = 320,
                anchorDecoratedTopPx = null,
                topAnchorLimitPx = 132,
            ),
        )
        assertEquals(
            0,
            ChatScrollMath.computeAnchoredStreamFollowDeltaPx(
                distanceFromBottomPx = 0,
                anchorDecoratedTopPx = 900,
                topAnchorLimitPx = 132,
            ),
        )
    }

    @Test
    fun chatAndBotEntryScrollRulesAlwaysPinToBottomUnlessTargetJumpOrUserScrolledUp() {
        // 1) Switching session/bot/topic/side-chat MUST pin to bottom even if user was detached before
        assertTrue(
            ChatScrollMath.shouldFullPinToBottomOnBind(
                itemCount = 24,
                hasTargetJump = false,
                contextChanged = true,
                forceEntryPin = false,
                previousItemCount = 40,
                countGrew = false,
                lastItemIsFromUser = false,
                isFreshEmptyPlaceholder = false,
                userDetachedFromBottom = true,
            ),
        )

        // 2) Re-entering the same pushed conversation / bot chat MUST pin to bottom
        assertTrue(
            ChatScrollMath.shouldFullPinToBottomOnBind(
                itemCount = 12,
                hasTargetJump = false,
                contextChanged = false,
                forceEntryPin = true,
                previousItemCount = 12,
                countGrew = false,
                lastItemIsFromUser = false,
                isFreshEmptyPlaceholder = false,
                userDetachedFromBottom = true,
            ),
        )

        // 3) Cold-start / remote snapshot arrival populating 0 -> N messages MUST full-pin to bottom
        //    (previously fell into anchored follow with null anchor and got stuck at index 0!)
        assertTrue(
            ChatScrollMath.shouldFullPinToBottomOnBind(
                itemCount = 18,
                hasTargetJump = false,
                contextChanged = false,
                forceEntryPin = false,
                previousItemCount = 0,
                countGrew = true,
                lastItemIsFromUser = false,
                isFreshEmptyPlaceholder = false,
                userDetachedFromBottom = false,
            ),
        )

        // 4) Explicit target message jump (search hit / quote jump) MUST NOT be overridden by bottom pin
        assertFalse(
            ChatScrollMath.shouldFullPinToBottomOnBind(
                itemCount = 24,
                hasTargetJump = true,
                contextChanged = true,
                forceEntryPin = true,
                previousItemCount = 0,
                countGrew = true,
                lastItemIsFromUser = true,
                isFreshEmptyPlaceholder = false,
                userDetachedFromBottom = false,
            ),
        )

        // 5) Background delta / streaming chunk while user intentionally scrolled up MUST NOT yank to bottom
        assertFalse(
            ChatScrollMath.shouldFullPinToBottomOnBind(
                itemCount = 18,
                hasTargetJump = false,
                contextChanged = false,
                forceEntryPin = false,
                previousItemCount = 18,
                countGrew = false,
                lastItemIsFromUser = false,
                isFreshEmptyPlaceholder = false,
                userDetachedFromBottom = true,
            ),
        )

        // 6) Top-chrome layout listener guard: NEVER reset scroll to (0, 0) while unlaid-out or bottom-pinning
        assertFalse(
            ChatScrollMath.shouldResetTopChromeScroll(
                hasActiveBottomPin = true,
                laidOutChildCount = 0,
                itemCount = 20,
                canScrollUp = false,
                canScrollDown = false,
            ),
        )
        assertFalse(
            ChatScrollMath.shouldResetTopChromeScroll(
                hasActiveBottomPin = false,
                laidOutChildCount = 0,
                itemCount = 20,
                canScrollUp = false,
                canScrollDown = false,
            ),
        )
        assertTrue(
            ChatScrollMath.shouldResetTopChromeScroll(
                hasActiveBottomPin = false,
                laidOutChildCount = 2,
                itemCount = 2,
                canScrollUp = false,
                canScrollDown = false,
            ),
        )
    }

    @Test
    fun appStoreEntryScrollSeqTracksExplicitSessionAndBotEntriesWithoutBreakingJump() {
        val beforeSessSeq = AppStore.sessionEntryScrollSeq
        val sess = AppStore.activeSession()
        AppStore.selectSession(sess.id)
        assertTrue(
            "Explicitly selecting even the active session should advance sessionEntryScrollSeq",
            AppStore.sessionEntryScrollSeq > beforeSessSeq,
        )

        val conv = AppStore.botConversations.firstOrNull()
        if (conv != null) {
            val beforeBotSeq = AppStore.botEntryScrollSeq
            AppStore.openBotConversation(conv.id)
            assertTrue(
                "Opening a bot conversation without target bubble jump should advance botEntryScrollSeq",
                AppStore.botEntryScrollSeq > beforeBotSeq,
            )

            val seqBeforeJump = AppStore.botEntryScrollSeq
            AppStore.openBotConversation(conv.id, highlightBubbleId = "b_target_hit")
            assertEquals(
                "Opening a bot conversation with highlightBubbleId must not bump botEntryScrollSeq",
                seqBeforeJump,
                AppStore.botEntryScrollSeq,
            )
            AppStore.consumePendingBotJumpBubbleId(conv.id)
        }
    }

    @Test
    fun modelAcceptedHapticTriggersOnlyOnGenuineNonErrorModelActivity() {
        val emptyPlaceholder = ChatMessage(
            id = "a_wait",
            isUser = false,
            text = "",
            timestamp = "刚刚",
        )
        assertFalse(com.nexusai.app.ui.chat.shouldTriggerModelAcceptedHaptic(emptyPlaceholder))

        // First reasoning token triggers acceptance haptic
        assertTrue(
            com.nexusai.app.ui.chat.shouldTriggerModelAcceptedHaptic(
                emptyPlaceholder.copy(thinkingText = "先分析代码结构"),
            ),
        )
        // First non-warning tool/process step triggers acceptance haptic
        assertTrue(
            com.nexusai.app.ui.chat.shouldTriggerModelAcceptedHaptic(
                emptyPlaceholder.copy(
                    processSteps = listOf(
                        BotProcessStep(
                            title = "读取文件",
                            command = "read SessionTabView.kt",
                            durationLabel = "运行中",
                            outputLog = "",
                            isWarning = false,
                        ),
                    ),
                ),
            ),
        )
        // First normal reply token triggers acceptance haptic
        assertTrue(
            com.nexusai.app.ui.chat.shouldTriggerModelAcceptedHaptic(
                emptyPlaceholder.copy(text = "好的，我来帮你检查"),
            ),
        )

        // Errors, upload failures, warning-only steps, and user messages must NOT trigger it
        assertFalse(
            com.nexusai.app.ui.chat.shouldTriggerModelAcceptedHaptic(
                emptyPlaceholder.copy(text = "执行失败：API Key 无效"),
            ),
        )
        assertFalse(
            com.nexusai.app.ui.chat.shouldTriggerModelAcceptedHaptic(
                emptyPlaceholder.copy(text = "直连调用失败：HTTP 401"),
            ),
        )
        assertFalse(
            com.nexusai.app.ui.chat.shouldTriggerModelAcceptedHaptic(
                emptyPlaceholder.copy(text = "⚠️ 附件上传失败，请重试"),
            ),
        )
        assertFalse(
            com.nexusai.app.ui.chat.shouldTriggerModelAcceptedHaptic(
                emptyPlaceholder.copy(
                    processSteps = listOf(
                        BotProcessStep(
                            title = "通道未就绪",
                            command = "",
                            durationLabel = "失败",
                            outputLog = "timeout",
                            isWarning = true,
                        ),
                    ),
                ),
            ),
        )
        assertFalse(
            com.nexusai.app.ui.chat.shouldTriggerModelAcceptedHaptic(
                ChatMessage(id = "u1", isUser = true, text = "你好", timestamp = "刚刚"),
            ),
        )

        // Expanded reasoning card fallback placeholder is never blank in streaming or resting state
        assertTrue(com.nexusai.app.ui.chat.resolveEmptyTracePlaceholder(isStreaming = true).isNotBlank())
        assertTrue(com.nexusai.app.ui.chat.resolveEmptyTracePlaceholder(isStreaming = false).isNotBlank())
    }

    @Test
    fun followSystemThemeTracksUiModeConfigAndNotifiesSubscribers() {
        val savedMode = AppStore.themeMode
        val savedSysDark = AppStore.systemDarkActive
        val savedHasSynced = AppStore.hasSyncedSystemDark
        var notifications = 0
        val unsub = AppStore.subscribe { notifications++ }
        try {
            // Pure uiMode bitmask checks (mirrors Android Configuration.UI_MODE_NIGHT_*)
            assertTrue(AppStore.isNightModeConfig(android.content.res.Configuration.UI_MODE_NIGHT_YES))
            assertTrue(
                AppStore.isNightModeConfig(
                    android.content.res.Configuration.UI_MODE_TYPE_NORMAL or
                        android.content.res.Configuration.UI_MODE_NIGHT_YES,
                ),
            )
            assertFalse(AppStore.isNightModeConfig(android.content.res.Configuration.UI_MODE_NIGHT_NO))
            assertFalse(AppStore.isNightModeConfig(android.content.res.Configuration.UI_MODE_NIGHT_UNDEFINED))

            AppStore.resetSystemDarkSyncForTests(systemDark = false, hasSynced = true)
            AppStore.setThemeMode(ThemeMode.SYSTEM)
            assertFalse(AppStore.isDarkMode)
            assertFalse(AppStore.palette.isDark)

            // OS switches to dark while following system -> notifies subscribers & updates palette
            notifications = 0
            AppStore.syncSystemDarkMode(true)
            assertTrue(AppStore.isDarkMode)
            assertTrue(AppStore.palette.isDark)
            assertEquals(1, notifications)

            // Redundant sync with same value must NOT re-notify
            AppStore.syncSystemDarkMode(true)
            assertEquals(1, notifications)

            // OS switches back to light -> notifies subscribers & flips back to light palette
            AppStore.syncSystemDarkMode(false)
            assertFalse(AppStore.isDarkMode)
            assertFalse(AppStore.palette.isDark)
            assertEquals(2, notifications)

            // Temporary manual DARK while OS is Light: holds while OS stays Light,
            // then OS switching Light -> Dark has highest priority and reclaims ThemeMode.SYSTEM.
            AppStore.setThemeMode(ThemeMode.DARK)
            assertEquals(false, AppStore.themeOverrideSystemIsDark)
            notifications = 0
            AppStore.syncSystemDarkMode(false)
            assertEquals(ThemeMode.DARK, AppStore.themeMode)
            assertTrue(AppStore.isDarkMode)
            assertEquals(0, notifications)

            AppStore.syncSystemDarkMode(true)
            assertEquals(ThemeMode.SYSTEM, AppStore.themeMode)
            assertEquals(null, AppStore.themeOverrideSystemIsDark)
            assertTrue(AppStore.isDarkMode)
            assertEquals(1, notifications)

            // Subsequent OS switch Dark -> Light immediately flips to light
            AppStore.syncSystemDarkMode(false)
            assertEquals(ThemeMode.SYSTEM, AppStore.themeMode)
            assertFalse(AppStore.isDarkMode)
            assertEquals(2, notifications)

            // Temporary manual LIGHT while OS is Dark -> OS switch Dark -> Light reclaims SYSTEM
            AppStore.syncSystemDarkMode(true)
            AppStore.setThemeMode(ThemeMode.LIGHT)
            assertEquals(true, AppStore.themeOverrideSystemIsDark)
            assertFalse(AppStore.isDarkMode)
            AppStore.syncSystemDarkMode(false)
            assertEquals(ThemeMode.SYSTEM, AppStore.themeMode)
            assertFalse(AppStore.isDarkMode)

            // toggleDarkMode from SYSTEM(dark) switches to LIGHT;
            // toggling back to Dark (matching OS) automatically returns to ThemeMode.SYSTEM.
            AppStore.syncSystemDarkMode(true)
            assertTrue(AppStore.isDarkMode)
            AppStore.toggleDarkMode()
            assertEquals(ThemeMode.LIGHT, AppStore.themeMode)
            assertEquals(true, AppStore.themeOverrideSystemIsDark)
            assertFalse(AppStore.isDarkMode)
            AppStore.toggleDarkMode()
            assertEquals(ThemeMode.SYSTEM, AppStore.themeMode)
            assertEquals(null, AppStore.themeOverrideSystemIsDark)
            assertTrue(AppStore.isDarkMode)

            // ChatPersistence v13 preserves ThemeMode.SYSTEM and themeOverrideSystemIsDark,
            // and restorePersistedChatState reclaims stale manual overrides when OS changed offline.
            val baos = ByteArrayOutputStream()
            ChatPersistence.saveToStream(
                out = baos,
                snap = ChatPersistence.captureCurrentSnapshot().copy(
                    themeMode = ThemeMode.LIGHT,
                    themeOverrideSystemIsDark = true,
                ),
            )
            val reloaded = ChatPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))!!
            assertEquals(ThemeMode.LIGHT, reloaded.themeMode)
            assertEquals(true, reloaded.themeOverrideSystemIsDark)

            // Simulate cold start after OS changed from dark(true) -> light(false) while closed
            AppStore.resetSystemDarkSyncForTests(systemDark = false, hasSynced = true)
            AppStore.restorePersistedChatState(reloaded)
            assertEquals(ThemeMode.SYSTEM, AppStore.themeMode)
            assertEquals(null, AppStore.themeOverrideSystemIsDark)
            assertFalse(AppStore.isDarkMode)

            // Simulate cold start while OS is still dark(true) -> manual LIGHT is preserved until OS changes
            AppStore.resetSystemDarkSyncForTests(systemDark = true, hasSynced = true)
            AppStore.restorePersistedChatState(reloaded)
            assertEquals(ThemeMode.LIGHT, AppStore.themeMode)
            assertEquals(true, AppStore.themeOverrideSystemIsDark)
            assertFalse(AppStore.isDarkMode)
        } finally {
            unsub()
            AppStore.resetSystemDarkSyncForTests(systemDark = savedSysDark, hasSynced = savedHasSynced)
            AppStore.setThemeMode(savedMode)
        }
    }

    @Test
    fun cjkPunctuationAdjacentBoldAndMultilineEmphasisNeverLeakAsterisks() {
        val sample = listOf(
            "大白话定调：今天这波跌，核心是**“上面有国安局按着脖子（NSA 管研究）、下面有收入跟不上烧钱（OpenAI 停滞+软银债）”**。",
            "**Blackwell 合约价首次月度下滑：**SemiAnalysis 最新报告显示",
            "**昨晚的“司法部无罪”为什么没扛住？**市场冷静下来后发现",
            "跌了**5%**后暴涨**$1,150亿**美元",
            "**第一行重点\n第二行延续**",
        ).joinToString("\n\n")
        val plain = com.nexusai.app.ui.chat.ChatMarkdownRenderer.formatSelectablePlainText(sample)
        assertFalse("CJK punctuation-adjacent bold must not leak raw **: $plain", plain.contains("**"))
        assertTrue(plain.contains("核心是“上面有国安局按着脖子（NSA 管研究）、下面有收入跟不上烧钱（OpenAI 停滞+软银债）”。"))
        assertTrue(plain.contains("Blackwell 合约价首次月度下滑：SemiAnalysis"))
        assertTrue(plain.contains("跌了5%后暴涨$1,150亿美元"))

        val preserved = com.nexusai.app.ui.chat.ChatMarkdownRenderer.formatSelectablePlainText(
            "公式 2**10 与路径 **/*.go 与代码 `a**b`",
        )
        assertTrue(preserved.contains("2**10"))
        assertTrue(preserved.contains("**/*.go"))
        assertTrue(preserved.contains("a**b"))
    }

    @Test
    fun markdownTableResponsiveViewportFitPreservesTwoColumnKeyValueReadability() {
        val twoColRows = listOf(
            listOf("项目", "值"),
            listOf("套餐", "Claude Pro (`claude_pro`)，通过 Google Play 订阅"),
            listOf("额外用量 (Extra Usage)", "未开启，原因是组织层面已禁用"),
        )
        assertTrue(ChatMarkdownRenderer.shouldFitTableToViewport(twoColRows))
        val spec2 = ChatMarkdownRenderer.computeTableColumnLayout(
            rows = twoColRows,
            availWidthPx = 1050,
            fitViewport = true,
            scrollMaxColPx = 740,
        )
        assertTrue(spec2.fitViewport)
        assertFalse("Key column must not be shrunk below its capped natural width", spec2.shrinkCols[0])
        assertTrue("Value column must shrink and stretch to fill remaining viewport width", spec2.shrinkCols[1] && spec2.stretchCols[1])
        assertTrue(spec2.colMaxWidthsPx[0] in 400..480)
        assertEquals(Int.MAX_VALUE, spec2.colMaxWidthsPx[1])

        val compactThreeCol = listOf(
            listOf("端", "状态", "耗时"),
            listOf("iOS", "通过", "5.9s"),
        )
        assertTrue(ChatMarkdownRenderer.shouldFitTableToViewport(compactThreeCol))

        val denseThreeCol = listOf(
            listOf("模式", "现在的行为", "位置"),
            listOf("自动编辑 AUTO_EDIT", "只允许读和改文件，不执行终端命令，走独立策略控制", "providers/drivers.go decideAgyToolPermission"),
        )
        assertFalse(ChatMarkdownRenderer.shouldFitTableToViewport(denseThreeCol))
    }

    @Test
    fun streamingScrollDetachImmediatelyHonorsShortUpwardFlicksAndDirectionalReattach() {
        val detachedOnDrag = ChatScrollMath.resolveUserDetachedOnScroll(
            currentlyDetached = false,
            dy = -12,
            isUserGestureOrFling = true,
            distanceFromBottomPx = 12,
            reattachThresholdPx = 48,
        )
        assertTrue(detachedOnDrag)

        val preservedOnShrink = ChatScrollMath.resolveUserDetachedOnScroll(
            currentlyDetached = detachedOnDrag,
            dy = 0,
            isUserGestureOrFling = false,
            distanceFromBottomPx = 10,
            reattachThresholdPx = 48,
        )
        assertTrue(preservedOnShrink)

        val stillDetachedMidway = ChatScrollMath.resolveUserDetachedOnScroll(
            currentlyDetached = preservedOnShrink,
            dy = 30,
            isUserGestureOrFling = true,
            distanceFromBottomPx = 120,
            reattachThresholdPx = 48,
        )
        assertTrue(stillDetachedMidway)

        val reattachedAtBottom = ChatScrollMath.resolveUserDetachedOnScroll(
            currentlyDetached = stillDetachedMidway,
            dy = 30,
            isUserGestureOrFling = true,
            distanceFromBottomPx = 20,
            reattachThresholdPx = 48,
        )
        assertFalse(reattachedAtBottom)
    }
}
