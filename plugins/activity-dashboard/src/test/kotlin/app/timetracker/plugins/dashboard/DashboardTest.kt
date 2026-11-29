package app.timetracker.plugins.dashboard

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.ActivitySource
import app.timetracker.core.SyncedActivityReader
import app.timetracker.core.SyncedDevice
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardTest {
    @Test
    fun builtInCategoriesUseStableIdsAndExplicitOverridesTakePrecedence() = runBlocking {
        assertEquals(Category.STUDY, categoryFor("id:com.duolingo", emptyMap()))
        assertEquals(Category.ENTERTAINMENT, categoryFor("id:tv.danmaku.bili", emptyMap()))
        assertEquals(Category.SOCIAL, categoryFor("id:WeChat.exe", emptyMap()))
        assertEquals(Category.PENDING, categoryFor("label:WeChat.exe", emptyMap()))
        assertEquals(Category.PENDING, categoryFor("id:com.android.chrome", emptyMap()))
        assertEquals(Category.PENDING, categoryFor("id:com.duolingo", mapOf("id:com.duolingo" to Category.PENDING)))
        val entry = load(listOf(
            record(desktop, "1", "com.duolingo", ten, ten + 20),
            record(phone, "2", "tv.danmaku.bili", ten + 5, ten + 10),
        )).days.single()
        assertEquals(mapOf(Category.STUDY to minutes(15), Category.MIXED to minutes(5)),
            categoryTotals(entry.activities, emptyMap(), Mode.UNION))
        val study = analyzeStudy(entry, emptyMap(), Mode.UNION, Duration.ZERO, Duration.ofMinutes(10), phone.id)
        assertEquals(minutes(20), study.qualified.single().active)
        assertEquals(minutes(5), study.potential?.overlap)
    }

    private val date = LocalDate.parse("2026-01-04")
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = checkNotNull(dayRange(date, zone))
    private val next = checkNotNull(dayRange(date.plusDays(1), zone))
    private val desktop = SyncedDevice("desktop", "Example A", day)
    private val phone = SyncedDevice("phone", "Example B", day)
    private val rules = mapOf("id:reader" to Category.STUDY, "id:game" to Category.ENTERTAINMENT)
    private val ten = 10 * 60L

    @Test
    fun overlapsAndDuplicatesAreCountedOncePerScope() = runBlocking {
        val a = record(desktop, "1", "reader", ten, ten + 30)
        val b = record(phone, "2", "game", ten + 10, ten + 20)
        val duplicate = a.copy(sourceRecordId = "different-record")
        val repeated = a.copy(end = a.end.minusSeconds(90), sourceRecordId = "nested")
        val activities = load(listOf(a, a, b, duplicate, repeated)).days.single().activities
        assertEquals(4, activities.size)
        assertEquals(minutes(30), activityTime(activities, Mode.UNION))
        assertEquals(minutes(40), activityTime(activities, Mode.SUM))
        assertEquals(mapOf(Category.STUDY to minutes(20), Category.MIXED to minutes(10)),
            categoryTotals(activities, rules, Mode.UNION))
        assertEquals(mapOf(Category.STUDY to minutes(30), Category.ENTERTAINMENT to minutes(10)),
            categoryTotals(activities, rules, Mode.SUM))
        assertEquals(mapOf(Category.STUDY to minutes(30)),
            categoryTotals(activities, rules + ("id:game" to Category.STUDY), Mode.UNION))
    }

    @Test
    fun sameDeviceCategoryOverlapIsMixedInBothModes() = runBlocking {
        val records = listOf(record(desktop, "1", "reader", ten, ten + 20),
            record(desktop, "2", "game", ten + 5, ten + 10))
        val activities = load(records).days.single().activities
        val expected = mapOf(Category.STUDY to minutes(15), Category.MIXED to minutes(5))
        Mode.entries.forEach { assertEquals(expected, categoryTotals(activities, rules, it)) }
    }

    @Test
    fun midnightAndDateFilterPreserveOriginalTimestamps() = runBlocking {
        val device = desktop.copy(coverage = ActivityRange(day.start, next.end))
        val original = record(device, "1", "reader", 1435, 1455)
        val loaded = load(listOf(original), listOf(device), last = date.plusDays(1))
        assertEquals(listOf(minutes(5), minutes(15)), loaded.days.map {
            activityTime(it.activities, Mode.UNION)
        })
        val filtered = load(listOf(original), listOf(device), first = date.plusDays(1), last = date.plusDays(1))
        val activity = filtered.days.single().activities.single()
        assertEquals(original, activity.original)
        assertEquals(next.start, activity.visible.start)
        assertEquals(minutes(15), activity.visible.nanos)
    }

    @Test
    fun coverageDeviceSelectionAndRecordedActivityAreIndependent() = runBlocking {
        val partial = phone.copy(coverage = ActivityRange(day.start.plusSeconds(3600), next.end))
        val record = record(desktop, "1", "reader", ten, ten + 30)
        val source = Fixture(listOf(desktop, partial), listOf(record))
        val selected = loadDashboard(source, listOf(partial), date, date, zone, false)
        assertEquals(listOf("phone"), source.reads)
        assertTrue(selected.days.single().activities.isEmpty())
        assertEquals(1L, selected.incompleteDays)
        val out = loadDashboard(source, listOf(desktop), date.plusDays(1), date.plusDays(1), zone, false)
        assertTrue(out.days.isEmpty())
        val shared = loadDashboard(source, source.devices(), date, date.plusDays(1), zone, true)
        assertTrue(shared.days.isEmpty())
        val extended = desktop.copy(coverage = ActivityRange(day.start, next.end))
        val both = load(emptyList(), listOf(extended, partial), last = date.plusDays(1), common = true)
        assertEquals(listOf(date.plusDays(1)), both.days.map { it.date })
        assertTrue(both.days.single().activities.isEmpty())
    }

    @Test
    fun sessionGapDoesNotCountAsStudyAndPotentialCountsOnlyRealEntertainment() = runBlocking {
        val records = listOf(
            record(desktop, "1", "reader", ten, ten + 5),
            record(desktop, "2", "reader", ten + 8, ten + 15),
            record(phone, "3", "game", ten + 4, ten + 10),
            record(phone, "4", "game", ten + 4, ten + 10),
        )
        val entry = load(records).days.single()
        fun analyze(phoneId: String?, minimum: Long) = analyzeStudy(entry, rules, Mode.UNION,
            Duration.ofMinutes(3), Duration.ofMinutes(minimum), phoneId)
        val study = analyze("phone", 12)
        assertEquals(minutes(12), study.qualified.single().active)
        assertEquals(minutes(15), study.qualified.single().window.nanos)
        val hit = PotentialPeriod(ActivityRange(records[2].start, records[2].end), minutes(6), minutes(3))
        assertEquals(PotentialInterference(listOf(hit)), study.potential)
        assertTrue(analyze("phone", 13).qualified.isEmpty())
        assertEquals(PotentialInterference(emptyList()), analyze("phone", 13).potential)
        assertNull(analyze(null, 12).potential)
        assertNull(analyze("unknown", 12).potential)
    }

    @Test
    fun rankingUsesStableKeysAndSelectedMode() = runBlocking {
        val a = record(desktop, "1", "reader", ten, ten + 30)
        val b = record(phone, "2", "reader", ten + 10, ten + 20).copy(label = "New label")
        val data = load(listOf(a, b))
        fun stats(mode: Mode) = DashboardStatistics(data, rules, mode, Duration.ZERO, Duration.ZERO, null)
        val byDevice = mapOf(desktop.id to minutes(30), phone.id to minutes(10))
        assertEquals(AppUsage("id:reader", "New label", minutes(30), byDevice), stats(Mode.UNION).apps.single())
        assertEquals(minutes(40), stats(Mode.SUM).apps.single().time)
        assertEquals(byDevice, stats(Mode.SUM).apps.single().deviceTimes)
        assertEquals(mapOf(Category.STUDY to minutes(30)), stats(Mode.UNION).categoryBreakdown)
        assertEquals(mapOf(Category.PENDING to minutes(30)),
            categoryTotals(data.days.single().activities, emptyMap(), Mode.UNION))
    }

    @Test
    fun naturalDayUsesZoneRulesAtDaylightSavingBoundary() {
        val zone = ZoneId.of("America/New_York")
        val date = LocalDate.parse("2026-03-08")
        val day = checkNotNull(dayRange(date, zone))
        assertEquals(minutes(23 * 60), day.nanos)
        assertEquals(listOf(date), dates(day, zone).toList())
        assertNull(day.intersect(ActivityRange(day.end, day.end.plusSeconds(1))))
    }

    private suspend fun load(
        records: List<ActivityInterval>,
        devices: List<SyncedDevice> = listOf(desktop, phone),
        first: LocalDate = date,
        last: LocalDate = date,
        common: Boolean = false,
    ) = loadDashboard(Fixture(devices, records), devices, first, last, zone, common)

    private fun record(device: SyncedDevice, id: String, key: String, start: Long, end: Long) =
        ActivityInterval(ActivitySource(device.id, "foreground"), id, key, key,
            day.start.plusSeconds(start * 60), day.start.plusSeconds(end * 60))

    private fun minutes(n: Long) = Duration.ofMinutes(n).toNanos()

    private class Fixture(
        private val cached: List<SyncedDevice>,
        private val records: List<ActivityInterval>,
    ) : SyncedActivityReader {
        val reads = mutableListOf<String>()
        override suspend fun devices() = cached
        override suspend fun read(deviceId: String, range: ActivityRange): List<ActivityInterval> {
            reads += deviceId
            return records.filter { it.source.deviceId == deviceId }.mapNotNull {
                val start: Instant = maxOf(it.start, range.start)
                val end = minOf(it.end, range.end)
                if (start < end) it.copy(start = start, end = end) else null
            }
        }
    }
}
