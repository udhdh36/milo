package com.nexusai.app.core

import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.ChatSession
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Resolves real epoch timestamps from session fields or embedded UID timestamps and formats
 * localized sidebar / project-overview relative & calendar time labels.
 */
object SessionTimeFormatter {

    private const val MIN_VALID_EPOCH_MS = 1_577_836_800_000L // 2020-01-01T00:00:00Z
    private const val MAX_FUTURE_SLACK_MS = 7L * 86_400_000L
    private const val ONE_MINUTE_MS = 60_000L
    private const val ONE_HOUR_MS = 3_600_000L
    private const val ONE_DAY_MS = 86_400_000L

    private val BARE_HH_MM_REGEX = Regex("""^(\d{1,2}):(\d{2})$""")
    private val LOCAL_DATE_TIME_REGEX = Regex(
        """^(\d{4})[-/](\d{1,2})[-/](\d{1,2})(?:[T\s](\d{1,2}):(\d{2})(?::(\d{2}))?)?$""",
    )

    private fun isValidEpochMs(ms: Long, nowMs: Long): Boolean {
        val upper = nowMs.coerceAtLeast(MIN_VALID_EPOCH_MS) + MAX_FUTURE_SLACK_MS
        return ms in MIN_VALID_EPOCH_MS..upper
    }

    /**
     * Extracts an embedded 13-digit Unix millisecond timestamp from generated IDs such as
     * `sess_1_1796021154238`, `msg_a_2_1796021154238`, or `vid_1796021154238_0`.
     */
    fun extractEpochMsFromId(id: String, nowMs: Long = System.currentTimeMillis()): Long {
        if (id.isEmpty()) return 0L
        val parts = id.split('_')
        for (i in parts.lastIndex downTo 0) {
            val token = parts[i]
            if (token.length == 13 && token.all { it in '0'..'9' }) {
                val parsed = token.toLongOrNull() ?: continue
                if (isValidEpochMs(parsed, nowMs)) return parsed
            }
        }
        return 0L
    }

    /**
     * Parses raw machine timestamps (13-digit ms, 10-digit s, RFC3339/ISO-8601, or
     * `yyyy-MM-dd HH:mm(:ss)`) while returning `0L` for localized display labels.
     */
    fun parseRawTimestampMs(
        raw: String,
        nowMs: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed[0] !in '0'..'9') return 0L

        if (trimmed.length == 13 && trimmed.all { it in '0'..'9' }) {
            val ms = trimmed.toLongOrNull() ?: return 0L
            return if (isValidEpochMs(ms, nowMs)) ms else 0L
        }
        if (trimmed.length == 10 && trimmed.all { it in '0'..'9' }) {
            val ms = (trimmed.toLongOrNull() ?: return 0L) * 1000L
            return if (isValidEpochMs(ms, nowMs)) ms else 0L
        }

        if (trimmed.contains('T') || trimmed.endsWith("Z")) {
            val isoParsed = try {
                Instant.parse(trimmed).toEpochMilli()
            } catch (_: Throwable) {
                try {
                    OffsetDateTime.parse(trimmed, DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli()
                } catch (_: Throwable) {
                    try {
                        LocalDateTime.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                            .atZone(zone.toZoneId())
                            .toInstant()
                            .toEpochMilli()
                    } catch (_: Throwable) {
                        0L
                    }
                }
            }
            if (isValidEpochMs(isoParsed, nowMs)) return isoParsed
        }

        LOCAL_DATE_TIME_REGEX.matchEntire(trimmed)?.let { m ->
            val year = m.groupValues[1].toIntOrNull() ?: return 0L
            val month = m.groupValues[2].toIntOrNull() ?: return 0L
            val day = m.groupValues[3].toIntOrNull() ?: return 0L
            val hour = m.groupValues[4].toIntOrNull() ?: 0
            val minute = m.groupValues[5].toIntOrNull() ?: 0
            val second = m.groupValues[6].toIntOrNull() ?: 0
            if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) {
                return 0L
            }
            val cal = Calendar.getInstance(zone).apply {
                isLenient = false
                set(year, month - 1, day, hour, minute, second)
                set(Calendar.MILLISECOND, 0)
            }
            val ms = try {
                cal.timeInMillis
            } catch (_: Throwable) {
                0L
            }
            if (isValidEpochMs(ms, nowMs)) return ms
        }

        return 0L
    }

    /**
     * Resolves the best known update epoch in milliseconds for a session, backfilling older
     * sessions that lack `updatedAtMs` from embedded message / attachment / prompt / session IDs.
     */
    fun resolveSessionUpdatedAtMs(
        session: ChatSession,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        if (isValidEpochMs(session.updatedAtMs, nowMs)) {
            return session.updatedAtMs
        }
        for (i in session.messages.lastIndex downTo 0) {
            val msg = session.messages[i]
            val fromMsgId = extractEpochMsFromId(msg.id, nowMs)
            if (fromMsgId > 0L) return fromMsgId
            val fromMsgTs = parseRawTimestampMs(msg.timestamp, nowMs)
            if (fromMsgTs > 0L) return fromMsgTs
            for (ai in msg.attachments.lastIndex downTo 0) {
                val fromAttId = extractEpochMsFromId(msg.attachments[ai].id, nowMs)
                if (fromAttId > 0L) return fromAttId
            }
        }
        for (qi in session.queuedPrompts.lastIndex downTo 0) {
            val q = session.queuedPrompts[qi]
            val fromQId = extractEpochMsFromId(q.id, nowMs)
            if (fromQId > 0L) return fromQId
            val fromQTs = parseRawTimestampMs(q.createdAt, nowMs)
            if (fromQTs > 0L) return fromQTs
        }
        val fromUpdatedAt = parseRawTimestampMs(session.updatedAt, nowMs)
        if (fromUpdatedAt > 0L) return fromUpdatedAt
        val fromSessionId = extractEpochMsFromId(session.id, nowMs)
        if (fromSessionId > 0L) return fromSessionId
        return 0L
    }

    /**
     * Formats an epoch timestamp for compact Chinese sidebar / card time display:
     * - < 60s -> `刚刚`
     * - < 60min -> `X分钟前`
     * - same calendar day -> `HH:mm`
     * - yesterday -> `昨天 HH:mm`
     * - same year -> `M月d日`
     * - prior year -> `yyyy/M/d`
     */
    fun formatEpochForSidebar(
        tsMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        val diffMs = nowMs - tsMs
        if (diffMs in -2L * ONE_MINUTE_MS until ONE_MINUTE_MS) {
            return L("刚刚", "Just now")
        }
        if (diffMs in ONE_MINUTE_MS until ONE_HOUR_MS) {
            val diffMin = (diffMs / ONE_MINUTE_MS).coerceAtLeast(1L)
            return L("${diffMin}分钟前", "${diffMin}m ago")
        }

        val tsCal = Calendar.getInstance(zone).apply { timeInMillis = tsMs }
        val nowCal = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
        val dayDiff = calendarDayDiff(tsCal, nowCal)
        val hhmm = String.format(
            Locale.US,
            "%02d:%02d",
            tsCal.get(Calendar.HOUR_OF_DAY),
            tsCal.get(Calendar.MINUTE),
        )
        if (MiloL10n.isEnglish) {
            val months = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
            val mon = months.getOrElse(tsCal.get(Calendar.MONTH)) { "${tsCal.get(Calendar.MONTH) + 1}" }
            return when {
                dayDiff <= 0L -> hhmm
                dayDiff == 1L -> "Yesterday $hhmm"
                tsCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) ->
                    "$mon ${tsCal.get(Calendar.DAY_OF_MONTH)}"
                else ->
                    "${tsCal.get(Calendar.YEAR)}/${tsCal.get(Calendar.MONTH) + 1}/${tsCal.get(Calendar.DAY_OF_MONTH)}"
            }
        }
        return when {
            dayDiff <= 0L -> hhmm
            dayDiff == 1L -> "昨天 $hhmm"
            tsCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) ->
                "${tsCal.get(Calendar.MONTH) + 1}月${tsCal.get(Calendar.DAY_OF_MONTH)}日"
            else ->
                "${tsCal.get(Calendar.YEAR)}/${tsCal.get(Calendar.MONTH) + 1}/${tsCal.get(Calendar.DAY_OF_MONTH)}"
        }
    }

    private fun calendarDayDiff(tsCal: Calendar, nowCal: Calendar): Long {
        val tsMidnight = (tsCal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val nowMidnight = (nowCal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val delta = nowMidnight - tsMidnight
        if (delta <= 0L) return 0L
        return (delta + ONE_HOUR_MS) / ONE_DAY_MS
    }

    /**
     * Produces the final display time string for a session row in the sidebar or project list,
     * preventing stale `"进行中"` when not running and normalizing legacy static labels.
     */
    fun formatSessionSidebarTime(
        session: ChatSession,
        isRunning: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        if (isRunning) return L("进行中", "Running")

        val rawUpdated = session.updatedAt.trim()
        if (rawUpdated == "已中断" || rawUpdated == "未连接") {
            return MiloL10n.localize(rawUpdated)
        }

        val resolvedMs = resolveSessionUpdatedAtMs(session, nowMs)
        if (resolvedMs > 0L) {
            return formatEpochForSidebar(resolvedMs, nowMs, zone)
        }

        val cleanUpdated = if (rawUpdated == "进行中" || rawUpdated == "Running") "" else rawUpdated
        val lastMsgTs = session.messages.lastOrNull()?.timestamp?.trim()?.takeUnless { it == "进行中" || it == "Running" }.orEmpty()
        val candidate = when {
            cleanUpdated.isEmpty() -> lastMsgTs.ifEmpty { L("刚刚", "Just now") }
            cleanUpdated == "刚刚" && lastMsgTs.isNotEmpty() && lastMsgTs != "刚刚" -> lastMsgTs
            else -> cleanUpdated
        }
        val cleanCandidate = if (candidate.startsWith("今天 ")) {
            candidate.removePrefix("今天 ").trim()
        } else {
            candidate
        }
        BARE_HH_MM_REGEX.matchEntire(cleanCandidate)?.let { m ->
            val h = m.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 0
            val min = m.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
            return String.format(Locale.US, "%02d:%02d", h, min)
        }
        return MiloL10n.localize(cleanCandidate)
    }

    fun resolveBotBubbleCreatedAtMs(
        bubble: BotChatBubble,
        nowMs: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(),
    ): Long {
        if (isValidEpochMs(bubble.createdAtMs, nowMs)) {
            return bubble.createdAtMs
        }
        val fromId = extractEpochMsFromId(bubble.id, nowMs)
        if (fromId > 0L) return fromId
        val fromRawTs = parseRawTimestampMs(bubble.timestamp, nowMs, zone)
        if (fromRawTs > 0L) return fromRawTs
        for (ai in bubble.attachments.lastIndex downTo 0) {
            val fromAttId = extractEpochMsFromId(bubble.attachments[ai].id, nowMs)
            if (fromAttId > 0L) return fromAttId
        }
        return 0L
    }

    /**
     * Resolves the latest activity epoch in milliseconds for a BotConversation across its main
     * messages, group topics, side chats, queued prompts, and conversation metadata.
     */
    fun resolveBotConversationUpdatedAtMs(
        conv: BotConversation,
        nowMs: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(),
    ): Long {
        var best = if (isValidEpochMs(conv.updatedAtMs, nowMs)) conv.updatedAtMs else 0L
        fun scan(bubbles: List<BotChatBubble>) {
            for (i in bubbles.indices) {
                val ms = resolveBotBubbleCreatedAtMs(bubbles[i], nowMs, zone)
                if (ms > best) best = ms
            }
        }
        scan(conv.messages)
        for (ti in conv.topics.indices) {
            scan(conv.topics[ti].messages)
        }
        for (si in conv.sideChats.indices) {
            scan(conv.sideChats[si].messages)
        }
        for (qi in conv.queuedPrompts.indices) {
            val q = conv.queuedPrompts[qi]
            val qMs = extractEpochMsFromId(q.id, nowMs).takeIf { it > 0L }
                ?: parseRawTimestampMs(q.createdAt, nowMs, zone)
            if (qMs > best) best = qMs
        }
        if (best > 0L) return best
        val fromLastTime = parseRawTimestampMs(conv.lastTime, nowMs, zone)
        if (fromLastTime > 0L) return fromLastTime
        val fromConvId = extractEpochMsFromId(conv.id, nowMs)
        if (fromConvId > 0L) return fromConvId
        return 0L
    }

    /**
     * Produces the display time string for a BotConversation row in the Bot messages list or
     * Bot profile overview, preventing stale `"刚刚"` labels on historical conversations.
     */
    fun formatBotConversationTime(
        conv: BotConversation,
        nowMs: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        val rawLast = conv.lastTime.trim()
        if (rawLast == "未连接") {
            return MiloL10n.localize(rawLast)
        }
        val hasAnyActivity = conv.messages.isNotEmpty() ||
            conv.topics.any { it.messages.isNotEmpty() } ||
            conv.sideChats.any { it.messages.isNotEmpty() } ||
            conv.queuedPrompts.isNotEmpty()
        if (!hasAnyActivity && conv.updatedAtMs <= 0L && rawLast == "就绪") {
            return MiloL10n.localize(rawLast)
        }

        val resolvedMs = resolveBotConversationUpdatedAtMs(conv, nowMs, zone)
        if (resolvedMs > 0L) {
            return formatEpochForSidebar(resolvedMs, nowMs, zone)
        }

        val cleanCandidate = when {
            rawLast.isEmpty() -> L("刚刚", "Just now")
            rawLast.startsWith("今天 ") -> rawLast.removePrefix("今天 ").trim()
            else -> rawLast
        }
        BARE_HH_MM_REGEX.matchEntire(cleanCandidate)?.let { m ->
            val h = m.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 0
            val min = m.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
            return String.format(Locale.US, "%02d:%02d", h, min)
        }
        return MiloL10n.localize(cleanCandidate)
    }

    /**
     * Formats an individual message / search-hit timestamp so historical messages whose raw
     * `timestamp` field is `"刚刚"` resolve to their real relative/calendar time.
     */
    fun formatMessageTimestamp(
        rawTimestamp: String,
        createdAtMs: Long = 0L,
        id: String = "",
        nowMs: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        val resolvedMs = when {
            isValidEpochMs(createdAtMs, nowMs) -> createdAtMs
            else -> extractEpochMsFromId(id, nowMs).takeIf { it > 0L }
                ?: parseRawTimestampMs(rawTimestamp, nowMs, zone)
        }
        if (resolvedMs > 0L) {
            return formatEpochForSidebar(resolvedMs, nowMs, zone)
        }
        val trimmed = rawTimestamp.trim()
        if (trimmed.isEmpty()) return ""
        val clean = if (trimmed.startsWith("今天 ")) trimmed.removePrefix("今天 ").trim() else trimmed
        return MiloL10n.localize(clean)
    }
}
