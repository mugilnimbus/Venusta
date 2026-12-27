package com.venusta.app.ui

import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    @Test fun `the check before midnight lands on the new day`() {
        val now = ZonedDateTime.of(2026, 12, 22, 23, 59, 40, 0, berlin)
        val next = now.plus(Duration.ofMillis(millisToNextDateCheck(now)))
        assertEquals(LocalDate.of(2026, 12, 23), next.toLocalDate())
        assertTrue(Duration.between(now, next).seconds <= 20)
    }

    @Test fun `a changed clock or time zone shows within a minute`() {
        assertEquals(60_000, millisToNextDateCheck(ZonedDateTime.of(2026, 12, 22, 9, 0, 0, 0, berlin)))
    }

    @Test fun `the check never spins at the end of the day`() {
        assertTrue(millisToNextDateCheck(ZonedDateTime.of(2026, 12, 22, 23, 59, 59, 999_999_999, berlin)) >= 1)
    }
}
