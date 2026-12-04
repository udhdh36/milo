package com.nexusai.app.core

import java.util.Calendar
import kotlin.random.Random

enum class GreetingTimeSlot(
    val labelZh: String,
    val labelEn: String,
) {
    DAWN("清晨", "Dawn"),
    MORNING("上午", "Morning"),
    AFTERNOON("午后", "Afternoon"),
    EVENING("傍晚", "Evening"),
    NIGHT("夜晚", "Night"),
    LATE_NIGHT("深夜", "Late Night");

    fun displayLabel(isEnglish: Boolean): String = if (isEnglish) labelEn else labelZh

    companion object {
        /**
         * Maps local 24-hour clock [hour] (0..23) to its poetic time bucket:
         * - 05:00–08:59 -> DAWN (清晨)
         * - 09:00–11:59 -> MORNING (上午)
         * - 12:00–16:59 -> AFTERNOON (午后)
         * - 17:00–19:59 -> EVENING (傍晚)
         * - 20:00–23:59 -> NIGHT (夜晚)
         * - 00:00–04:59 -> LATE_NIGHT (深夜)
         */
        fun fromHour(hour: Int): GreetingTimeSlot {
            val normalized = ((hour % 24) + 24) % 24
            return when (normalized) {
                in 5..8 -> DAWN
                in 9..11 -> MORNING
                in 12..16 -> AFTERNOON
                in 17..19 -> EVENING
                in 20..23 -> NIGHT
                else -> LATE_NIGHT
            }
        }
    }
}

data class EmptyChatGreeting(
    val slot: GreetingTimeSlot,
    val text: String,
    val isEnglishUI: Boolean,
) {
    val eyebrow: String
        get() = slot.displayLabel(isEnglishUI)

    /**
     * True when the quote text itself is English/Latin (including the bilingual
     * "Stay hungry, stay foolish" shown in both Chinese and English interfaces).
     */
    val isLatinText: Boolean
        get() = text.any { it in 'A'..'Z' || it in 'a'..'z' } &&
            text.none { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
}

object MiloEmptyGreetingCatalog {
    const val BILINGUAL_DAWN_QUOTE = "Stay hungry, stay foolish"

    private val zhQuotesBySlot: Map<GreetingTimeSlot, List<String>> = mapOf(
        GreetingTimeSlot.DAWN to listOf(
            "竹露滴清响",
            "且将新火试新茶",
            "虚室生白",
            "一念既起，万象森罗",
            BILINGUAL_DAWN_QUOTE,
        ),
        GreetingTimeSlot.MORNING to listOf(
            "云在青天水在瓶",
            "清风徐来，水波不兴",
            "既见君子，云胡不喜",
            "用心若镜，应而不藏",
            "直指人心",
            "无为而无不为",
        ),
        GreetingTimeSlot.AFTERNOON to listOf(
            "万物静观皆自得",
            "行到水穷处，坐看云起时",
            "松花酿酒，春水煎茶",
            "乘物以游心",
            "应无所住，而生其心",
        ),
        GreetingTimeSlot.EVENING to listOf(
            "山气日夕佳",
            "暮从碧山下，山月随人归",
            "山高月小，水落石出",
            "明心见性",
            "大音希声，大象无形",
        ),
        GreetingTimeSlot.NIGHT to listOf(
            "明月松间照",
            "晚来天欲雪，能饮一杯无",
            "如是我闻",
            "月穿潭底水无痕",
        ),
        GreetingTimeSlot.LATE_NIGHT to listOf(
            "万籁此都寂",
            "人闲桂花落，夜静春山空",
            "满船清梦压星河",
            "致虚极，守静笃",
        ),
    )

    private val enQuotesBySlot: Map<GreetingTimeSlot, List<String>> = mapOf(
        GreetingTimeSlot.DAWN to listOf(
            "What’s past is prologue",
            BILINGUAL_DAWN_QUOTE,
        ),
        GreetingTimeSlot.MORNING to listOf(
            "I dwell in Possibility",
            "Make it new",
            "I contain multitudes",
        ),
        GreetingTimeSlot.AFTERNOON to listOf(
            "To see a World in a Grain of Sand",
            "At the still point of the turning world",
        ),
        GreetingTimeSlot.EVENING to listOf(
            "For peace comes dropping slow",
        ),
        GreetingTimeSlot.NIGHT to listOf(
            "The silence that is in the starry sky",
            "The woods are lovely, dark and deep",
        ),
        GreetingTimeSlot.LATE_NIGHT to listOf(
            "And miles to go before I sleep",
            "We are such stuff as dreams are made on",
        ),
    )

    fun quotesFor(slot: GreetingTimeSlot, isEnglish: Boolean): List<String> =
        if (isEnglish) {
            enQuotesBySlot[slot].orEmpty()
        } else {
            zhQuotesBySlot[slot].orEmpty()
        }

    fun pickForHour(
        hour: Int,
        isEnglish: Boolean,
        excluding: String? = null,
        randomIndex: (Int) -> Int = { bound -> Random.nextInt(bound) },
    ): EmptyChatGreeting {
        val slot = GreetingTimeSlot.fromHour(hour)
        val pool = quotesFor(slot, isEnglish)
        val candidates = if (excluding != null && pool.size > 1) {
            pool.filter { it != excluding }.ifEmpty { pool }
        } else {
            pool
        }
        val idx = if (candidates.size <= 1) 0 else randomIndex(candidates.size).coerceIn(0, candidates.lastIndex)
        return EmptyChatGreeting(
            slot = slot,
            text = candidates[idx],
            isEnglishUI = isEnglish,
        )
    }

    fun pickForNow(
        isEnglish: Boolean = MiloL10n.isEnglish,
        excluding: String? = null,
        calendar: Calendar = Calendar.getInstance(),
        randomIndex: (Int) -> Int = { bound -> Random.nextInt(bound) },
    ): EmptyChatGreeting = pickForHour(
        hour = calendar.get(Calendar.HOUR_OF_DAY),
        isEnglish = isEnglish,
        excluding = excluding,
        randomIndex = randomIndex,
    )

    /**
     * Keeps single-clause and couplet quotes on one clean line whenever they fit,
     * and gracefully breaks Chinese couplets right after '，' when narrow viewports
     * or large accessibility font scales would otherwise wrap mid-clause.
     */
    fun formatForDisplayWidth(
        text: String,
        availableWidthPx: Float,
        measureSingleLineWidth: (String) -> Float,
    ): String {
        if (availableWidthPx <= 0f || !text.contains('，')) return text
        if (measureSingleLineWidth(text) <= availableWidthPx) return text
        val commaIdx = text.indexOf('，')
        if (commaIdx <= 0 || commaIdx >= text.lastIndex) return text
        return text.substring(0, commaIdx + 1) + "\n" + text.substring(commaIdx + 1)
    }
}
