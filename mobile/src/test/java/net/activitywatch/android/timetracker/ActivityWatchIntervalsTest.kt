package net.activitywatch.android.timetracker

import app.timetracker.core.ActivityRange
import app.timetracker.core.ActivitySource
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityWatchIntervalsTest {
    private val source = ActivitySource("phone", "aw-watcher-android")
    private val range = ActivityRange(
        Instant.parse("2026-11-28T00:00:00Z"),
        Instant.parse("2026-11-29T00:00:00Z"),
    )

    @Test
    fun clipsAnOverlappingRecordAndIgnoresTouchingEndpoints() {
        val result = """
            [[
              {"id": 1, "timestamp": "2026-11-27T23:59:55Z", "duration": 5,
               "data": {"package": "app.example"}},
              {"id": 2, "timestamp": "2026-11-27T23:59:55Z", "duration": 12.5,
               "data": {"package": "app.example", "app": "Example"}},
              {"id": 3, "timestamp": "2026-11-29T00:00:00Z", "duration": 8,
               "data": {"package": "app.example"}}
            ]]
        """.trimIndent()

        val record = decodeActivityWatchIntervals(result, source, range).single()
        assertEquals(source, record.source)
        assertEquals("2", record.sourceRecordId)
        assertEquals("app.example", record.subjectKey)
        assertEquals("Example", record.label)
        assertEquals(range.start, record.start)
        assertEquals(7500L, record.duration.toMillis())
    }

    @Test
    fun reportsAnUpstreamErrorSeparatelyFromAnEmptyDay() {
        assertTrue(decodeActivityWatchIntervals("[[]]", source, range).isEmpty())
        assertThrows(IllegalStateException::class.java) {
            decodeActivityWatchIntervals("""{"error":"datastore unavailable"}""", source, range)
        }
    }
}
