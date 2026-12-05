package com.nexusai.app

import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.PinyinIndexer
import com.nexusai.app.model.AppLanguage
import com.nexusai.app.model.BotTimeFormat
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.SearchCategory
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.UserBubblePreset
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.chat.MdBlock
import com.nexusai.app.ui.chat.MdRenderUnit
import org.junit.Assert.assertEquals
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
}
