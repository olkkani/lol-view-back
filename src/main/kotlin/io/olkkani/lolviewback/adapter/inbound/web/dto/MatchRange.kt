package io.olkkani.lolviewback.adapter.inbound.web.dto

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

// exclusive end: tomorrow through 7 days ahead
private const val UPCOMING_END_OFFSET_DAYS = 8L
private val KST: ZoneId = ZoneId.of("Asia/Seoul")

/**
 * Thrown when the `range` request parameter is not a recognised [MatchRange] value.
 * Distinct from a bare [IllegalArgumentException] so the controller's 400 handler
 * cannot swallow unrelated internal errors from the service/repository layers.
 */
class InvalidMatchRangeException(
    message: String,
) : IllegalArgumentException(message)

enum class MatchRange {
    YESTERDAY,
    TODAY,
    UPCOMING,
    ;

    fun toDateRange(today: LocalDate): Pair<ZonedDateTime, ZonedDateTime> {
        val todayStart = today.atStartOfDay(KST)
        return when (this) {
            YESTERDAY -> todayStart.minusDays(1) to todayStart
            TODAY -> todayStart to todayStart.plusDays(1)
            UPCOMING -> todayStart.plusDays(1) to todayStart.plusDays(UPCOMING_END_OFFSET_DAYS)
        }
    }

    companion object {
        fun from(value: String): MatchRange =
            entries.firstOrNull { it.name.lowercase() == value }
                ?: throw InvalidMatchRangeException("Unknown range: $value")
    }
}
