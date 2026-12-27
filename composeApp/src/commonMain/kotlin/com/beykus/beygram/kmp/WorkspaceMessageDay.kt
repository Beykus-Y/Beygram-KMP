package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ui.UiMessageDay
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

/** One local calendar context per projection. No native request, new metadata
 * grant, persistence, or inference from a localized hh:mm string. */
internal class WorkspaceDayContext(private val zone: TimeZone, private val today: LocalDate) {
    fun messageDay(epochSeconds: Long): UiMessageDay? {
        // TDLib Message.date is a positive Unix timestamp (signed int).
        if (epochSeconds !in 1L..Int.MAX_VALUE.toLong()) return null
        val day = Instant.fromEpochSeconds(epochSeconds).toLocalDateTime(zone).date
        val label = when {
            day == today -> "Сегодня"
            day.toEpochDays() == today.toEpochDays() - 1L -> "Вчера"
            else -> "${day.day} ${months[day.month.ordinal]}" + if (day.year != today.year) " ${day.year}" else ""
        }
        return UiMessageDay(day.toString(), label)
    }

    companion object {
        // Match the original Russian abbreviated date presentation; keep
        // the year when it differs from the current local year.
        private val months = listOf("янв.", "февр.", "мар.", "апр.", "мая", "июн.", "июл.", "авг.", "сент.", "окт.", "нояб.", "дек.")
        fun current(): WorkspaceDayContext {
            val zone = TimeZone.currentSystemDefault()
            return WorkspaceDayContext(zone, Clock.System.now().toLocalDateTime(zone).date)
        }
    }
}
