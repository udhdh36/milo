package com.nexusai.app.core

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
        if (diffMs < ONE_MINUTE_MS) {
            return "刚刚"
        }
        if (diffMs < ONE_HOUR_MS) {
            val diffMin = (diffMs / ONE_MINUTE_MS).coerceAtLeast(1L)
            return "${diffMin}分钟前"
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
        if (isRunning) return "进行中"

        val rawUpdated = session.updatedAt.trim()
        if (rawUpdated == "已中断" || rawUpdated == "未连接") {
            return rawUpdated
        }

        val resolvedMs = resolveSessionUpdatedAtMs(session, nowMs)
        if (resolvedMs > 0L) {
            return formatEpochForSidebar(resolvedMs, nowMs, zone)
        }

        val cleanUpdated = if (rawUpdated == "进行中") "" else rawUpdated
        val lastMsgTs = session.messages.lastOrNull()?.timestamp?.trim()?.takeUnless { it == "进行中" }.orEmpty()
        val candidate = when {
            cleanUpdated.isEmpty() -> lastMsgTs.ifEmpty { "刚刚" }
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
        return cleanCandidate
    }
}
