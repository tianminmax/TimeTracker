package net.activitywatch.android.timetracker

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivitySource
import java.time.Instant
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class HourlyUsageTest {
    @Test
    fun splitsIntervalsAtHourBoundariesWithoutDoubleCounting() {
        val date = ZonedDateTime.parse("2026-11-29T03:00:00Z")
        val hours = hourlyUsage(
            listOf(
                record("2026-11-29T00:45:00Z", "2026-11-29T01:15:00Z"),
                record("2026-11-29T01:00:00Z", "2026-11-29T01:30:00Z"),
            ),
            date,
        )
        assertEquals(900L, hours[0].seconds)
        assertEquals(1800L, hours[1].seconds)
        assertEquals(2700L, hours.sumOf { it.seconds })
    }

    @Test
    fun representsBothClockHoursWhenDaylightSavingEnds() {
        val date = ZonedDateTime.parse("2026-11-01T03:00:00-05:00[America/New_York]")
        val hours = hourlyUsage(listOf(record("2026-11-01T05:00:00Z", "2026-11-01T07:00:00Z")), date)
        assertEquals(25, hours.size)
        assertEquals(listOf(3600L, 3600L), hours.filter { it.label == "01:00" }.map { it.seconds })
    }

    private fun record(start: String, end: String) = ActivityInterval(
        ActivitySource("phone", "usage"),
        start,
        "app",
        "Example",
        Instant.parse(start),
        Instant.parse(end),
    )
}
