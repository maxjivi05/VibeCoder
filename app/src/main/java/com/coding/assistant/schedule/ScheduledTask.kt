package com.coding.assistant.schedule

import com.coding.assistant.agent.Effort
import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

enum class Repeat { ONCE, DAILY, WEEKLY, MONTHLY }

@Serializable
data class ScheduledTask(
    val id: Long,
    val name: String,
    val prompt: String,
    val repeat: Repeat = Repeat.DAILY,
    val hour: Int = 8,
    val minute: Int = 0,
    val date: Long = 0,
    val days: Set<Int> = emptySet(),
    val effort: Effort = Effort.LOW,
    val project: String = "",
    val enabled: Boolean = true,
    val lastRun: Long = 0,
    val lastFailed: String? = null,
    val lastSession: String = "",
    val due: Long = 0,
) {
    fun nextRun(after: ZonedDateTime): ZonedDateTime? {
        val time = LocalTime.of(hour, minute)
        val start = after.toLocalDate()
        fun at(day: LocalDate) = LocalDateTime.of(day, time).atZone(after.zone)
        val days = when (repeat) {
            Repeat.ONCE -> sequenceOf(LocalDate.ofEpochDay(date))
            Repeat.DAILY -> daysFrom(start)
            Repeat.WEEKLY -> daysFrom(start).filter { it.dayOfWeek.value in days }
            Repeat.MONTHLY -> generateSequence(YearMonth.from(start)) { it.plusMonths(1) }
                .take(3).map { it.atDay(minOf(LocalDate.ofEpochDay(date).dayOfMonth, it.lengthOfMonth())) }
        }
        return days.map(::at).firstOrNull { it.isAfter(after) }
    }

    fun nextRun(): Long? = if (!enabled) null else nextRun(ZonedDateTime.now(ZoneId.systemDefault()))?.toInstant()?.toEpochMilli()

    private fun daysFrom(start: LocalDate) = (0L..DayOfWeek.entries.size).asSequence().map(start::plusDays)
}
