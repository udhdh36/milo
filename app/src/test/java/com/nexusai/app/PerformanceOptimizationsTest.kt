package com.nexusai.app

import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.NotificationTextSanitizer
import com.nexusai.app.core.PinyinIndexer
import com.nexusai.app.model.AppLanguage
import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotTimeFormat
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.SearchCategory
import com.nexusai.app.model.SubAgentStatus
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.UserBubblePreset
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.ChatPersistence
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.chat.ChatScrollMath
import com.nexusai.app.ui.chat.MdBlock
import com.nexusai.app.ui.chat.MdRenderUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

class PerformanceOptimizationsTest {

    // ---- Reference GregorianCalendar implementations matching pre-optimization BotTimeFormat ----

    private fun referenceStartOfDay(ms: Long, tz: TimeZone): Long {
        val c = GregorianCalendar(tz)
        c.timeInMillis = ms
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun referenceNeedsSeparator(prevMs: Long?, curMs: Long, tz: TimeZone): Boolean {
        if (prevMs == null) return true
        if (curMs - prevMs >= BotTimeFormat.SEPARATOR_GAP_MS) return true
        val c1 = GregorianCalendar(tz).apply { timeInMillis = prevMs }
        val c2 = GregorianCalendar(tz).apply { timeInMillis = curMs }
        return c1.get(Calendar.YEAR) != c2.get(Calendar.YEAR) ||
            c1.get(Calendar.DAY_OF_YEAR) != c2.get(Calendar.DAY_OF_YEAR)
    }

    private fun referenceSeparatorLabel(ms: Long, nowMs: Long, tz: TimeZone, isEnglish: Boolean): String {
        val weekdaysZh = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")
        val weekdaysEn = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        val monthsEn = arrayOf("", "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        val cur = GregorianCalendar(tz).apply { timeInMillis = ms }
        val now = GregorianCalendar(tz).apply { timeInMillis = nowMs }
        val hm = String.format(Locale.US, "%02d:%02d", cur.get(Calendar.HOUR_OF_DAY), cur.get(Calendar.MINUTE))

        val dayDiff = run {
            val nowY = now.get(Calendar.YEAR)
            val nowD = now.get(Calendar.DAY_OF_YEAR)
            val curY = cur.get(Calendar.YEAR)
            val curD = cur.get(Calendar.DAY_OF_YEAR)
            if (nowY == curY) {
                nowD - curD
            } else {
                // Noon-anchored division avoids 23h/25h DST drift in reference calculation
                val curNoon = GregorianCalendar(tz).apply {
                    set(curY, cur.get(Calendar.MONTH), cur.get(Calendar.DAY_OF_MONTH), 12, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
                val nowNoon = GregorianCalendar(tz).apply {
                    set(nowY, now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH), 12, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
                Math.round((nowNoon - curNoon).toDouble() / 86_400_000.0).toInt()
            }
        }
        if (dayDiff <= 0) return hm
        if (dayDiff == 1) return if (isEnglish) "Yesterday $hm" else "昨天 $hm"
        if (dayDiff < 7) {
            val wdIdx = cur.get(Calendar.DAY_OF_WEEK) - 1
            return if (isEnglish) "${weekdaysEn[wdIdx]} $hm" else "${weekdaysZh[wdIdx]} $hm"
        }
        val month = cur.get(Calendar.MONTH) + 1
        val day = cur.get(Calendar.DAY_OF_MONTH)
        if (isEnglish) {
            val moEn = monthsEn.getOrElse(month) { month.toString() }
            return if (cur.get(Calendar.YEAR) == now.get(Calendar.YEAR)) {
                "$moEn $day, $hm"
            } else {
                "$moEn $day, ${cur.get(Calendar.YEAR)} $hm"
            }
        }
        return if (cur.get(Calendar.YEAR) == now.get(Calendar.YEAR)) {
            "${month}月${day}日 $hm"
        } else {
            "${cur.get(Calendar.YEAR)}年${month}月${day}日 $hm"
        }
    }

    @Test
    fun botTimeFormatMatchesGregorianCalendarAcrossTimezonesDstAndBoundaries() {
        val originalTz = TimeZone.getDefault()
        val originalLang = AppStore.appLanguage
        val testTimezones = listOf(
            "UTC",
            "Asia/Shanghai",
            "America/New_York",
            "Europe/London",
            "Asia/Kolkata", // +05:30 half-hour offset
            "Pacific/Auckland", // Southern hemisphere DST
            "America/Havana", // Midnight DST transitions
        )

        try {
            for (tzId in testTimezones) {
                val tz = TimeZone.getTimeZone(tzId)
                TimeZone.setDefault(tz)

                // Key anchor dates: leap day, US/EU/NZ DST spring-forward & fall-back, year boundary
                val anchors = listOf(
                    GregorianCalendar(tz).apply { set(2024, Calendar.FEBRUARY, 29, 23, 59, 30); set(Calendar.MILLISECOND, 0) }.timeInMillis,
                    GregorianCalendar(tz).apply { set(2024, Calendar.MARCH, 10, 3, 30, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis,
                    GregorianCalendar(tz).apply { set(2024, Calendar.NOVEMBER, 3, 2, 15, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis,
                    GregorianCalendar(tz).apply { set(2025, Calendar.DECEMBER, 31, 23, 59, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis,
                    GregorianCalendar(tz).apply { set(2026, Calendar.JANUARY, 1, 0, 1, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis,
                    GregorianCalendar(tz).apply { set(2026, Calendar.JULY, 15, 14, 22, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis,
                )

                val offsetsMs = listOf(
                    0L,
                    -60_000L, // 1 min ago
                    -4L * 60_000L, // 4 min ago (may cross midnight!)
                    -6L * 60_000L, // 6 min ago (> SEPARATOR_GAP_MS)
                    -12L * 3_600_000L,
                    -24L * 3_600_000L, // yesterday
                    -25L * 3_600_000L, // DST boundary yesterday
                    -3L * 86_400_000L, // 3 days ago (weekday)
                    -6L * 86_400_000L, // 6 days ago (weekday)
                    -7L * 86_400_000L, // 7 days ago (month/day)
                    -45L * 86_400_000L, // same/prev year
                    -400L * 86_400_000L, // previous year
                )

                for (lang in listOf(AppLanguage.ZH_CN, AppLanguage.EN)) {
                    AppStore.setAppLanguage(lang)
                    val isEn = MiloL10n.isEnglish
                    for (nowMs in anchors) {
                        for (off in offsetsMs) {
                            val msgMs = nowMs + off
                            val actualLabel = BotTimeFormat.separatorLabel(msgMs, nowMs)
                            val expectedLabel = referenceSeparatorLabel(msgMs, nowMs, tz, isEn)
                            assertEquals(
                                "separatorLabel mismatch in $tzId (lang=$lang, msg=$msgMs, now=$nowMs)",
                                expectedLabel,
                                actualLabel,
                            )
                            val actualSep = BotTimeFormat.needsSeparator(msgMs, nowMs)
                            val expectedSep = referenceNeedsSeparator(msgMs, nowMs, tz)
                            assertEquals(
                                "needsSeparator mismatch in $tzId (prev=$msgMs, cur=$nowMs)",
                                expectedSep,
                                actualSep,
                            )
                        }
                        assertTrue(BotTimeFormat.needsSeparator(null, nowMs))
                    }
                }

                // Verify parseLabelToMillis precompiled regex paths
                val sampleNow = GregorianCalendar(tz).apply {
                    set(2026, Calendar.MAY, 12, 14, 30, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
                val todayStart = referenceStartOfDay(sampleNow, tz)
                assertEquals(todayStart + 9 * 3_600_000L + 15 * 60_000L, BotTimeFormat.parseLabelToMillis("09:15", sampleNow))
                assertEquals(todayStart + 16 * 3_600_000L - 86_400_000L, BotTimeFormat.parseLabelToMillis("16:00", sampleNow))
                assertEquals(sampleNow - 12 * 60_000L, BotTimeFormat.parseLabelToMillis("12分钟前", sampleNow))
                assertEquals(sampleNow - 3 * 3_600_000L, BotTimeFormat.parseLabelToMillis("3小时前", sampleNow))
                assertEquals(todayStart - 2 * 86_400_000L + 15 * 3_600_000L, BotTimeFormat.parseLabelToMillis("2天前", sampleNow))
                assertEquals(todayStart - 86_400_000L + 20 * 3_600_000L, BotTimeFormat.parseLabelToMillis("昨天", sampleNow))
                assertEquals(todayStart - 2 * 86_400_000L + 20 * 3_600_000L, BotTimeFormat.parseLabelToMillis("前天", sampleNow))
            }
        } finally {
            TimeZone.setDefault(originalTz)
            AppStore.setAppLanguage(originalLang)
        }
    }

    @Test
    fun pinyinIndexerCachesCjkInitialsAndSkipsMultiKbBodies() {
        // Repeated lookups produce identical cached initials
        assertEquals('M', PinyinIndexer.cachedCjkInitial('幕'))
        assertEquals('M', PinyinIndexer.cachedCjkInitial('幕'))
        assertEquals("MLZ", PinyinIndexer.initialsKey("幕僚长"))
        assertEquals("MLZ", PinyinIndexer.initialsKey("幕僚长"))
        assertEquals("M", PinyinIndexer.initialBucket("幕僚长"))
        assertEquals("D", PinyinIndexer.initialBucket("代码架构师"))
        assertEquals("A", PinyinIndexer.initialBucket("alpha"))
        assertEquals("#", PinyinIndexer.initialBucket("123"))

        // CJK Extension A character exercises concurrent extension map cache
        val extChar = '\u3400'
        val firstExt = PinyinIndexer.cachedCjkInitial(extChar)
        val secondExt = PinyinIndexer.cachedCjkInitial(extChar)
        assertEquals(firstExt, secondExt)

        // Multi-KB bodies exceed MAX_PINYIN_INDEX_CHARS and fast-exit to ""
        val longBody = "这是一段很长的聊天正文内容，用来测试全局搜索时跳过超长正文的拼音首字母索引。".repeat(40)
        assertTrue(longBody.length > PinyinIndexer.MAX_PINYIN_INDEX_CHARS)
        assertEquals("", PinyinIndexer.initialsKey(longBody))
        // Explicit override maxChars still works if ever needed
        assertTrue(PinyinIndexer.initialsKey(longBody, maxChars = longBody.length).isNotEmpty())
    }

    @Test
    fun workspaceSearchMatchesLongBodiesBySubstringAndShortTitlesByPinyin() {
        val uniqueToken = "PerfOptNeedle_${System.nanoTime()}"
        val bigBody = ("重复背景文本。".repeat(300)) + " " + uniqueToken + " " + ("结尾段落。".repeat(100))
        val sessionId = "perf_search_sess_${System.nanoTime()}"
        val sess = ChatSession(
            id = sessionId,
            title = "性能专项排查",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude Sonnet 4.6",
            updatedAt = "刚刚",
            updatedAtMs = System.currentTimeMillis(),
            messages = mutableListOf(
                ChatMessage(
                    id = "perf_msg_1",
                    isUser = false,
                    text = bigBody,
                    timestamp = "12:00",
                ),
            ),
        )
        AppStore.sessions.add(0, sess)
        try {
            val snap = AppStore.captureSearchCorpusSnapshot()
            // Long body matched via fast case-insensitive substring even though > MAX_PINYIN_INDEX_CHARS
            val bodyResults = AppStore.searchWorkspace(
                query = uniqueToken.lowercase(Locale.ROOT),
                category = SearchCategory.ALL,
                corpus = snap,
            )
            assertTrue(
                "Expected multi-KB message body to match case-insensitive substring",
                bodyResults.sessions.any { it.id == sessionId },
            )
            // Short session title still matches Pinyin initials ("xnzxpc" -> 性能专项排查)
            val pinyinResults = AppStore.searchWorkspace(
                query = "xnzx",
                category = SearchCategory.ALL,
                corpus = snap,
            )
            assertTrue(
                "Expected short session title to match Pinyin initials",
                pinyinResults.sessions.any { it.id == sessionId },
            )
        } finally {
            AppStore.sessions.removeAll { it.id == sessionId }
        }
    }

    @Test
    fun markdownStreamingHelpersPreservePrefixCacheForFencesProseAndTables() {
        // 1. Zero-alloc countLines parity
        for (sample in listOf("", "single", "a\nb", "a\nb\n", "\n\n\n", "line1\nline2\nline3")) {
            assertEquals(sample.split('\n').size, ChatMarkdownRenderer.countLines(sample))
        }

        // 2. Unclosed code fence during streaming preserves prefix blocks & emits CodeBlock tail
        val streamingFence = "Here is the implementation:\n\n```kotlin\nfun hello() {\n    println(\"hi\")"
        val fenceBlocks = ChatMarkdownRenderer.tokenizeBlocks(streamingFence)
        assertEquals(2, fenceBlocks.size)
        assertTrue(fenceBlocks[0] is MdBlock.ParagraphBlock)
        assertTrue(fenceBlocks[1] is MdBlock.CodeBlock)
        val codeBlock = fenceBlocks[1] as MdBlock.CodeBlock
        assertEquals("kotlin", codeBlock.language)
        assertTrue(codeBlock.code.contains("println(\"hi\")"))

        // Appending another line keeps block 0 identical so prefix cache hits
        val streamingFenceNext = "$streamingFence\n}"
        val fenceBlocksNext = ChatMarkdownRenderer.tokenizeBlocks(streamingFenceNext)
        assertEquals(2, fenceBlocksNext.size)
        assertEquals(fenceBlocks[0], fenceBlocksNext[0])

        // 3. Streaming prose splitting vs settled prose merging
        val multiPara = "First paragraph.\n\nSecond paragraph.\n\nThird paragraph."
        val paraBlocks = ChatMarkdownRenderer.tokenizeBlocks(multiPara)
        assertEquals(3, paraBlocks.size)
        val settledUnits = ChatMarkdownRenderer.groupBlocksIntoRenderUnits(paraBlocks, splitProseForStreaming = false)
        assertEquals(1, settledUnits.size)
        assertTrue(settledUnits[0] is MdRenderUnit.ProseRun)
        val streamingUnits = ChatMarkdownRenderer.groupBlocksIntoRenderUnits(paraBlocks, splitProseForStreaming = true)
        assertEquals(3, streamingUnits.size)
        assertTrue(streamingUnits.all { it is MdRenderUnit.ProseRun })

        // 4. Table parsing grows cleanly row-by-row
        val table1 = "| Key | Val |\n|---|---|\n| a | 1 |"
        val table2 = "$table1\n| b | 2 |"
        val tb1 = ChatMarkdownRenderer.tokenizeBlocks(table1).single() as MdBlock.TableBlock
        val tb2 = ChatMarkdownRenderer.tokenizeBlocks(table2).single() as MdBlock.TableBlock
        assertEquals(listOf("Key", "Val"), tb1.rows[0])
        assertEquals(2, tb1.rows.size) // header + 1 data row
        assertEquals(3, tb2.rows.size) // header + 2 data rows
        assertEquals(listOf("b", "2"), tb2.rows[2])

        // 5. stripMarkdownForSearch with hoisted regexes
        assertEquals("See Docs and run ls", ChatMarkdownRenderer.stripMarkdownForSearch("See [Docs](https://example.com) and run `ls`"))
    }

    @Test
    fun streamingTextBufferAccumulatesLinearlyAndPaletteCachesCorrectly() {
        val key = "test:stream:${System.nanoTime()}"
        AppStore.clearStreamingTextBuffer(key)
        var acc = ""
        val expected = StringBuilder()
        repeat(1500) { i ->
            val chunk = "tok$i "
            acc = AppStore.appendStreamingText(key, acc, chunk)
            expected.append(chunk)
        }
        assertEquals(expected.toString(), acc)
        // Re-syncs cleanly if external state reset currentText
        val afterReset = AppStore.appendStreamingText(key, "fresh:", "tail")
        assertEquals("fresh:tail", afterReset)
        AppStore.clearStreamingTextBuffer(key)

        // Palette cache returns identical instance until theme/bubble changes
        val origThemeMode = AppStore.themeMode
        val origPreset = AppStore.userBubblePreset
        try {
            AppStore.setThemeMode(ThemeMode.LIGHT)
            val p1 = AppStore.palette
            val p2 = AppStore.palette
            assertSame("Expected cached ThemePalette instance", p1, p2)

            AppStore.setThemeMode(ThemeMode.DARK)
            val p3 = AppStore.palette
            assertNotSame("Expected palette invalidation on dark mode toggle", p1, p3)
            assertSame(p3, AppStore.palette)

            val otherPreset = UserBubblePreset.values().first { it != AppStore.userBubblePreset && it != UserBubblePreset.CUSTOM }
            AppStore.setUserBubblePreset(otherPreset)
            val p4 = AppStore.palette
            assertNotSame("Expected palette invalidation on userBubblePreset change", p3, p4)
            assertSame(p4, AppStore.palette)
        } finally {
            AppStore.setThemeMode(origThemeMode)
            AppStore.setUserBubblePreset(origPreset)
        }
    }

    @Test
    fun bottomSnapScrollGuardPreventsInfinitePreDrawLayoutLoops() {
        // Cannot scroll further down -> must settle immediately instead of scheduling layout
        assertFalse(
            ChatScrollMath.shouldRequestLayoutAfterBottomScroll(
                canScrollDownAfter = false,
                remainingBeforePx = 48,
                remainingAfterPx = 48,
                hasLastViewAfter = true,
            ),
        )
        assertFalse(
            ChatScrollMath.shouldRequestLayoutAfterBottomScroll(
                canScrollDownAfter = false,
                remainingBeforePx = 48,
                remainingAfterPx = 48,
                hasLastViewAfter = false,
            ),
        )
        // scrollBy(0, rem) made zero progress -> must settle instead of looping requestLayout()
        assertFalse(
            ChatScrollMath.shouldRequestLayoutAfterBottomScroll(
                canScrollDownAfter = true,
                remainingBeforePx = 24,
                remainingAfterPx = 24,
                hasLastViewAfter = true,
            ),
        )
        // Already flush within 1px -> settled
        assertFalse(
            ChatScrollMath.shouldRequestLayoutAfterBottomScroll(
                canScrollDownAfter = true,
                remainingBeforePx = 24,
                remainingAfterPx = 1,
                hasLastViewAfter = true,
            ),
        )
        // Partial progress while more scrollable tail remains -> legitimate follow-up layout pass
        assertTrue(
            ChatScrollMath.shouldRequestLayoutAfterBottomScroll(
                canScrollDownAfter = true,
                remainingBeforePx = 120,
                remainingAfterPx = 36,
                hasLastViewAfter = true,
            ),
        )
        assertTrue(
            ChatScrollMath.shouldRequestLayoutAfterBottomScroll(
                canScrollDownAfter = true,
                remainingBeforePx = 120,
                remainingAfterPx = 120,
                hasLastViewAfter = false,
            ),
        )
    }

    @Test
    fun largeWorkspaceReplaySanitizePersistenceSnapshotAndSubagentIndexStayFastAndExact() {
        // 1. Large clean session (60 messages, 500 processSteps, 96 KB thinkingText) hits O(M + S) zero-copy fast path
        val bigLog = "line of build output\n".repeat(60)
        val cleanMessages = ArrayList<ChatMessage>(60)
        for (i in 0 until 30) {
            cleanMessages.add(ChatMessage(id = "u_$i", isUser = true, text = "Question $i", timestamp = "10:00"))
            val steps = (0 until 17).map { sIdx ->
                BotProcessStep(
                    title = "Step $sIdx",
                    command = "rg pattern_$sIdx",
                    durationLabel = "12ms",
                    outputLog = bigLog,
                    uid = "tu_${i}_$sIdx",
                )
            }
            val think = "Unique turn-$i reasoning header that exceeds forty unicode code points easily: " + "x".repeat(3200)
            cleanMessages.add(
                ChatMessage(
                    id = "a_$i",
                    isUser = false,
                    text = "Detailed answer for turn $i " + "y".repeat(2000),
                    timestamp = "10:01",
                    processSteps = steps,
                    thinkingText = think,
                ),
            )
        }
        val bigCleanSession = ChatSession(
            id = "sess_big_clean_perf",
            title = "Big Clean",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = "刚刚",
            messages = cleanMessages,
        )
        val t0 = System.nanoTime()
        repeat(80) {
            val res = AppStore.sanitizeSessionReplayDuplicates(bigCleanSession)
            assertSame("Clean session must return exact same instance without copying", bigCleanSession, res)
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("Expected 80 passes on 60-msg/510-step session < 500ms, took ${elapsedMs}ms", elapsedMs < 500L)

        // Short thinking (<40 code points) padded with trailing whitespace must NOT false-trigger replay peeling
        val shortTrailingSpaces = ChatSession(
            id = "sess_short_pad",
            title = "Short Pad",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage(id = "u1", isUser = true, text = "hi", timestamp = "10:00"),
                ChatMessage(id = "a1", isUser = false, text = "好的，马上开始处理。" + " ".repeat(60), timestamp = "10:00", thinkingText = "短思考" + " ".repeat(80)),
                ChatMessage(id = "u2", isUser = true, text = "next", timestamp = "10:01"),
                ChatMessage(id = "a2", isUser = false, text = "好的，马上开始处理。这是第二步结论。", timestamp = "10:01", thinkingText = "短思考" + " ".repeat(80)),
            ),
        )
        assertSame(shortTrailingSpaces, AppStore.sanitizeSessionReplayDuplicates(shortTrailingSpaces))

        // 2. ChatPersistence.captureCurrentSnapshot shares immutable ChatMessage while isolating mutable BotApprovalCard
        val parentId = "sess_perf_parent_${System.nanoTime()}"
        val childId = "sess_perf_child_${System.nanoTime()}"
        val liveApproval = BotApprovalCard(
            id = "appr_1",
            title = "Run command",
            hostName = "Mac",
            commandPreview = "echo ok",
            riskLabel = "LOW",
            decision = ApprovalDecision.PENDING,
        )
        val immutableMsg = ChatMessage(id = "m_imm", isUser = false, text = "Immutable payload", timestamp = "10:02")
        val approvalMsg = ChatMessage(id = "m_appr", isUser = false, text = "Needs approval", timestamp = "10:03", approvalCard = liveApproval)
        try {
            val parentSess = ChatSession(
                id = parentId,
                title = "Parent",
                projectId = null,
                groupLabel = "今天",
                modelName = "Claude 4.6 Opus",
                updatedAt = "刚刚",
                messages = mutableListOf(immutableMsg, approvalMsg),
            )
            val childSess = ChatSession(
                id = childId,
                title = "Subagent",
                projectId = null,
                groupLabel = "今天",
                modelName = "Claude 4.6 Opus",
                updatedAt = "刚刚",
                messages = mutableListOf(),
                parentSessionId = parentId,
                subagentStatus = SubAgentStatus.RUNNING,
            )
            AppStore.sessions.add(parentSess)
            AppStore.sessions.add(childSess)

            val snap = ChatPersistence.captureCurrentSnapshot()
            val snapParent = snap.sessions.first { it.id == parentId }
            assertSame("Immutable ChatMessage without approvalCard should be shared zero-copy", immutableMsg, snapParent.messages[0])
            assertNotSame("ChatMessage with mutable BotApprovalCard must be isolated", approvalMsg, snapParent.messages[1])
            liveApproval.decision = ApprovalDecision.APPROVED
            assertEquals(ApprovalDecision.PENDING, snapParent.messages[1].approvalCard?.decision)

            // 3. Stamp-validated O(1) subagentsForParent index reflects live mutations immediately
            assertEquals(listOf(childId), AppStore.subagentsForParent(parentId).map { it.id })
            val childIdx = AppStore.sessions.indexOfFirst { it.id == childId }
            AppStore.sessions[childIdx] = childSess.copy(isArchived = true)
            assertTrue(AppStore.subagentsForParent(parentId).isEmpty())
        } finally {
            AppStore.sessions.removeAll { it.id == parentId || it.id == childId }
        }
    }

    @Test
    fun pathologicalUnclosedMarkdownDelimitersAndHugeNotificationsCompleteLinearly() {
        val unclosedLines = buildString(120_000) {
            repeat(800) { idx ->
                append("Line $idx with *ptr and **unclosed and `tick and [arr_$idx] plus https://example.com/p$idx\n")
            }
        }
        val t0 = System.nanoTime()
        val autolinked = ChatMarkdownRenderer.autolinkBareUrls(unclosedLines)
        val sanitized = NotificationTextSanitizer.stripMarkdownForNotification(unclosedLines + unclosedLines)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue(autolinked.contains("[https://example.com/p0](https://example.com/p0)"))
        assertTrue(sanitized.isNotEmpty())
        assertTrue("Expected linear completion < 1000ms, took ${elapsedMs}ms", elapsedMs < 1000L)
    }

    @Test
    fun runaway394KbUnclosedGroundingUrlAndGiantSingleLineProseNeverFreezeOrBlowUpBlocks() {
        val runawayLoop = "FnB".repeat(131_000) // 393,000 chars
        val corruptedBubbleText =
            "参考来源：[Alpha](https://example.com/report) ｜ [TIKR](https://vertexaisearch.cloud.google.com/grounding-api-redirect/AUZIYQGFLG-" +
                runawayLoop +
                "\n\n截至台北时间 **2026-12-23 21:18**，核心指标保持稳健。"

        val t0 = System.nanoTime()
        val blocks = ChatMarkdownRenderer.tokenizeBlocks(corruptedBubbleText)
        val units = ChatMarkdownRenderer.groupBlocksIntoRenderUnits(blocks, splitProseForStreaming = false)
        val autolinked = ChatMarkdownRenderer.autolinkBareUrls(corruptedBubbleText)

        val conv = com.nexusai.app.model.BotConversation(
            id = "bconv_runaway_freeze_reg",
            botId = "bot_xtan",
            title = "X探长",
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                com.nexusai.app.model.BotChatBubble(
                    id = "ba_runaway_731",
                    isFromUser = false,
                    text = corruptedBubbleText,
                    timestamp = "21:18",
                ),
            ),
        )
        val preview = conv.cleanPreviewBody()
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

        assertFalse("Runaway FnB loop must be stripped", autolinked.contains("FnBFnBFnB"))
        assertTrue("Normal markdown link must survive", autolinked.contains("[Alpha](https://example.com/report)"))
        assertTrue("Collapsed label TIKR must survive", autolinked.contains("TIKR"))
        assertTrue("Preview must be bounded <= 240 chars (was ${preview.length})", preview.length <= 240)
        assertFalse("Preview must strip runaway FnB loop", preview.contains("FnBFnBFnB"))
        assertFalse("Preview must not contain markdown bold markers", preview.contains("**"))
        assertTrue("Expected < 250ms for 393KB runaway grounding heal + preview, took ${elapsedMs}ms", elapsedMs < 250L)
        for (u in units) {
            if (u is com.nexusai.app.ui.chat.MdRenderUnit.ProseRun) {
                val runChars = u.blocks.sumOf {
                    when (it) {
                        is com.nexusai.app.ui.chat.MdBlock.ParagraphBlock -> it.text.length
                        is com.nexusai.app.ui.chat.MdBlock.Heading -> it.text.length
                        is com.nexusai.app.ui.chat.MdBlock.QuoteBlock -> it.text.length
                        is com.nexusai.app.ui.chat.MdBlock.ListItemBlock -> it.text.length
                        else -> 0
                    }
                }
                assertTrue("No ProseRun may exceed 3,600 chars (got $runChars)", runChars <= 3_600)
            }
        }

        // Giant 60,000-char unbroken non-URL single-line dump must split into bounded <= 2,400-char ParagraphBlocks
        val unbroken60k = "甲乙丙丁戊己庚辛壬癸".repeat(6_000)
        val unbrokenBlocks = ChatMarkdownRenderer.tokenizeBlocks(unbroken60k)
        assertTrue("60KB single-line prose must split into >= 25 bounded blocks", unbrokenBlocks.size >= 25)
        for (b in unbrokenBlocks) {
            val p = b as com.nexusai.app.ui.chat.MdBlock.ParagraphBlock
            assertTrue("Each split ParagraphBlock must be <= 2,400 chars, got ${p.text.length}", p.text.length <= 2_400)
        }
    }
}
