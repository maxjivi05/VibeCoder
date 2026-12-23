package com.coding.assistant.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduledTaskTest {
    private val zone = ZoneId.of("America/New_York")
    private fun at(text: String): ZonedDateTime = java.time.LocalDateTime.parse(text).atZone(zone)
    private fun task(repeat: Repeat, date: String = "2026-12-23", days: Set<Int> = emptySet()) =
        ScheduledTask(1, "n", "p", repeat, 8, 30, LocalDate.parse(date).toEpochDay(), days)

    @Test
    fun `once runs on its date and never again`() {
        assertEquals(at("2026-12-23T08:30"), task(Repeat.ONCE).nextRun(at("2026-12-22T09:00")))
        assertNull(task(Repeat.ONCE).nextRun(at("2026-12-23T08:30")))
    }

    @Test
    fun `daily is today until the time has passed`() {
        assertEquals(at("2026-12-23T08:30"), task(Repeat.DAILY).nextRun(at("2026-12-23T08:29")))
        assertEquals(at("2026-12-24T08:30"), task(Repeat.DAILY).nextRun(at("2026-12-23T08:30")))
    }

    @Test
    fun `weekly uses the chosen days, also a week ahead`() {
        assertEquals(at("2026-12-25T08:30"), task(Repeat.WEEKLY, days = setOf(1, 5)).nextRun(at("2026-12-23T12:00")))
        assertEquals(at("2026-12-30T08:30"), task(Repeat.WEEKLY, days = setOf(3)).nextRun(at("2026-12-23T12:00")))
        assertNull(task(Repeat.WEEKLY).nextRun(at("2026-12-23T12:00")))
    }

    @Test
    fun `monthly on the 31st uses the last day of shorter months`() {
        val task = task(Repeat.MONTHLY, "2026-01-31")
        assertEquals(at("2026-02-28T08:30"), task.nextRun(at("2026-01-31T09:00")))
        assertEquals(at("2026-03-31T08:30"), task.nextRun(at("2026-02-28T09:00")))
    }

    @Test
    fun `the clock change keeps the local time`() {
        assertEquals(at("2026-03-08T08:30"), task(Repeat.DAILY).nextRun(at("2026-03-07T09:00")))
        assertNull(task(Repeat.DAILY).copy(enabled = false).nextRun())
    }
}
