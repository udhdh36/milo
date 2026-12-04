package com.nexusai.app

import com.nexusai.app.core.GreetingTimeSlot
import com.nexusai.app.core.MiloEmptyGreetingCatalog
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.ResolvedLanguage
import com.nexusai.app.model.AppLanguage
import com.nexusai.app.state.AppStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class EmptyGreetingCatalogTest {

    @After
    fun resetLanguage() {
        AppStore.syncSystemLanguage(Locale.SIMPLIFIED_CHINESE)
        AppStore.setAppLanguage(AppLanguage.ZH_CN)
        MiloL10n.setCurrent(ResolvedLanguage.ZH_CN)
    }

    @Test
    fun mapsAll24HoursToExactTimeSlots() {
        for (h in 0..4) assertEquals(GreetingTimeSlot.LATE_NIGHT, GreetingTimeSlot.fromHour(h))
        for (h in 5..8) assertEquals(GreetingTimeSlot.DAWN, GreetingTimeSlot.fromHour(h))
        for (h in 9..11) assertEquals(GreetingTimeSlot.MORNING, GreetingTimeSlot.fromHour(h))
        for (h in 12..16) assertEquals(GreetingTimeSlot.AFTERNOON, GreetingTimeSlot.fromHour(h))
        for (h in 17..19) assertEquals(GreetingTimeSlot.EVENING, GreetingTimeSlot.fromHour(h))
        for (h in 20..23) assertEquals(GreetingTimeSlot.NIGHT, GreetingTimeSlot.fromHour(h))
        assertEquals(GreetingTimeSlot.DAWN, GreetingTimeSlot.fromHour(29))
        assertEquals(GreetingTimeSlot.NIGHT, GreetingTimeSlot.fromHour(-1))
    }

    @Test
    fun containsAllRequestedQuotesAndHonorsLanguageAndBilingualException() {
        assertEquals(
            listOf(
                "竹露滴清响",
                "且将新火试新茶",
                "虚室生白",
                "一念既起，万象森罗",
                "Stay hungry, stay foolish",
            ),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.DAWN, isEnglish = false),
        )
        assertEquals(
            listOf(
                "云在青天水在瓶",
                "清风徐来，水波不兴",
                "既见君子，云胡不喜",
                "用心若镜，应而不藏",
                "直指人心",
                "无为而无不为",
            ),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.MORNING, isEnglish = false),
        )
        assertEquals(
            listOf(
                "万物静观皆自得",
                "行到水穷处，坐看云起时",
                "松花酿酒，春水煎茶",
                "乘物以游心",
                "应无所住，而生其心",
            ),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.AFTERNOON, isEnglish = false),
        )
        assertEquals(
            listOf(
                "山气日夕佳",
                "暮从碧山下，山月随人归",
                "山高月小，水落石出",
                "明心见性",
                "大音希声，大象无形",
            ),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.EVENING, isEnglish = false),
        )
        assertEquals(
            listOf(
                "明月松间照",
                "晚来天欲雪，能饮一杯无",
                "如是我闻",
                "月穿潭底水无痕",
            ),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.NIGHT, isEnglish = false),
        )
        assertEquals(
            listOf(
                "万籁此都寂",
                "人闲桂花落，夜静春山空",
                "满船清梦压星河",
                "致虚极，守静笃",
            ),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.LATE_NIGHT, isEnglish = false),
        )

        assertEquals(
            listOf("What’s past is prologue", "Stay hungry, stay foolish"),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.DAWN, isEnglish = true),
        )
        assertEquals(
            listOf("I dwell in Possibility", "Make it new", "I contain multitudes"),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.MORNING, isEnglish = true),
        )
        assertEquals(
            listOf("To see a World in a Grain of Sand", "At the still point of the turning world"),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.AFTERNOON, isEnglish = true),
        )
        assertEquals(
            listOf("For peace comes dropping slow"),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.EVENING, isEnglish = true),
        )
        assertEquals(
            listOf("The silence that is in the starry sky", "The woods are lovely, dark and deep"),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.NIGHT, isEnglish = true),
        )
        assertEquals(
            listOf("And miles to go before I sleep", "We are such stuff as dreams are made on"),
            MiloEmptyGreetingCatalog.quotesFor(GreetingTimeSlot.LATE_NIGHT, isEnglish = true),
        )

        // Verify bilingual dawn quote is recognized as Latin text even in Chinese UI
        val zhBilingual = MiloEmptyGreetingCatalog.pickForHour(
            hour = 7,
            isEnglish = false,
            randomIndex = { 4 },
        )
        assertEquals("Stay hungry, stay foolish", zhBilingual.text)
        assertEquals("清晨", zhBilingual.eyebrow)
        assertFalse(zhBilingual.isEnglishUI)
        assertTrue(zhBilingual.isLatinText)
    }

    @Test
    fun excludesPreviousQuoteWhenPoolHasMultipleItemsAndHandlesSingleton() {
        val first = MiloEmptyGreetingCatalog.pickForHour(hour = 6, isEnglish = true, randomIndex = { 0 })
        assertEquals("What’s past is prologue", first.text)
        val second = MiloEmptyGreetingCatalog.pickForHour(
            hour = 6,
            isEnglish = true,
            excluding = first.text,
            randomIndex = { 0 },
        )
        assertNotEquals(first.text, second.text)
        assertEquals("Stay hungry, stay foolish", second.text)

        val eveningEn = MiloEmptyGreetingCatalog.pickForHour(
            hour = 18,
            isEnglish = true,
            excluding = "For peace comes dropping slow",
            randomIndex = { 0 },
        )
        assertEquals("For peace comes dropping slow", eveningEn.text)
        assertEquals("Evening", eveningEn.eyebrow)
    }

    @Test
    fun respectsSystemLanguageAndFormatsNarrowCoupletsCleanly() {
        AppStore.syncSystemLanguage(Locale.US)
        AppStore.setAppLanguage(AppLanguage.SYSTEM)
        val enNow = MiloEmptyGreetingCatalog.pickForNow()
        assertTrue(enNow.isEnglishUI)
        assertTrue(enNow.isLatinText)

        AppStore.syncSystemLanguage(Locale.SIMPLIFIED_CHINESE)
        val zhNow = MiloEmptyGreetingCatalog.pickForNow()
        assertFalse(zhNow.isEnglishUI)

        // Couplet stays single-line when wide enough, breaks cleanly after '，' when narrow
        val couplet = "行到水穷处，坐看云起时"
        assertEquals(
            couplet,
            MiloEmptyGreetingCatalog.formatForDisplayWidth(couplet, availableWidthPx = 300f) { 240f },
        )
        assertEquals(
            "行到水穷处，\n坐看云起时",
            MiloEmptyGreetingCatalog.formatForDisplayWidth(couplet, availableWidthPx = 200f) { 240f },
        )

        // Navigation triggers bump emptyGreetingRefreshSeq
        val seqBefore = AppStore.emptyGreetingRefreshSeq
        AppStore.openOrReuseBlankStandaloneSession()
        assertTrue(AppStore.emptyGreetingRefreshSeq > seqBefore)
        val seqAfterNew = AppStore.emptyGreetingRefreshSeq
        AppStore.selectDockItem(AppStore.CORE_PANEL_ID)
        AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
        assertTrue(AppStore.emptyGreetingRefreshSeq > seqAfterNew)
    }
}
