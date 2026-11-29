package net.activitywatch.android.timetracker

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.ActivityReader
import app.timetracker.core.ActivitySource
import app.timetracker.core.PluginContext
import app.timetracker.core.SyncedActivityReader
import app.timetracker.core.SyncedDevice
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import net.activitywatch.android.LocalUsageState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageDayTest {
    @Test
    fun detailsPreferSyncedCopyOfLocalDeviceAndQuerySelectedDate() = runBlocking {
        val now = ZonedDateTime.parse("2026-11-29T13:00+08:00[Asia/Shanghai]")
        val startTime = LocalTime.of(4, 0)
        val day = UsageDay.containing(now, startTime)
        val previous = day.start.minusDays(1).toInstant()
        val range = ActivityRange(previous, day.start.toInstant())
        val source = ActivitySource("local", "foreground")
        val localReader = object : ActivityReader {
            override suspend fun read(source: ActivitySource, range: ActivityRange): List<ActivityInterval> =
                error("The local collector must not duplicate the synced snapshot")
        }
        val synced = object : SyncedActivityReader {
            override suspend fun devices() = listOf(SyncedDevice("phone", "示例手机", range))
            override suspend fun read(deviceId: String, range: ActivityRange): List<ActivityInterval> {
                assertEquals(previous, range.start)
                assertEquals(day.start.toInstant(), range.end)
                return listOf(ActivityInterval(source, "1", "reader", "阅读", previous, previous.plusSeconds(600)))
            }
        }
        val context = PluginContext(localReader, source, day.range(now), synced)
        val payload = detailsPayload(day.start.toLocalDate().minusDays(1), startTime, now, context, "phone",
            LocalUsageState.Ready(now, day, emptyList()))
        assertEquals("2026-11-28", payload.getString("date"))
        assertEquals(1, payload.getJSONObject("devices").length())
        assertEquals("synced:phone", payload.getJSONArray("records").getJSONObject(0).getString("device"))
    }

    @Test
    fun beforeBoundaryBelongsToPreviousDay() {
        val now = ZonedDateTime.parse("2026-11-29T03:59:00+08:00[Asia/Shanghai]")
        val day = UsageDay.containing(now, LocalTime.of(4, 0))
        assertEquals("2026-11-28T04:00+08:00[Asia/Shanghai]", day.start.toString())
        assertEquals("2026-11-29T04:00+08:00[Asia/Shanghai]", day.end.toString())
        assertEquals(now.toLocalDate(), UsageDay.containing(now.plusMinutes(1), LocalTime.of(4, 0)).start.toLocalDate())
    }

    @Test
    fun elapsedDayLengthFollowsDeviceTimeZone() {
        val spring = ZonedDateTime.parse("2026-03-08T03:30:00-04:00[America/New_York]")
        val fall = ZonedDateTime.parse("2026-11-01T03:30:00-05:00[America/New_York]")
        val start = LocalTime.of(4, 0)
        for ((now, expected) in listOf(spring to 23L, fall to 25L)) {
            val day = UsageDay.containing(now, start)
            assertEquals(expected, Duration.between(day.start, day.end).toHours())
            assertEquals(start, day.start.toLocalTime())
            assertEquals(start, day.end.toLocalTime())
        }
    }

    @Test
    fun payloadClipsToCurrentDayAndObservationTime() {
        val now = ZonedDateTime.parse("2026-11-29T04:15:00+08:00[Asia/Shanghai]")
        val day = UsageDay.containing(now, LocalTime.of(4, 0))
        val origin = day.start.toInstant()
        val source = ActivitySource("local", "foreground")
        val records = listOf(
            ActivityInterval(source, "0", "example", "例", origin.minusSeconds(120), origin.plusSeconds(60)),
            ActivityInterval(source, "1", "example", "例", origin.plusSeconds(840), origin.plusSeconds(960)),
        )
        val payload = todayUsagePayload(LocalUsageState.Ready(now, day, records))
        val rows = payload.getJSONArray("records")
        assertEquals("ready", payload.getString("state"))
        assertEquals(15.0, payload.getDouble("minutes"), 0.0)
        assertEquals(0.0, rows.getJSONArray(0).getDouble(0), 0.0)
        assertEquals(1.0, rows.getJSONArray(0).getDouble(1), 0.0)
        assertEquals(14.0, rows.getJSONArray(1).getDouble(0), 0.0)
        assertEquals(15.0, rows.getJSONArray(1).getDouble(1), 0.0)
        assertEquals("id:example", rows.getJSONArray(1).getString(2))
    }
}
