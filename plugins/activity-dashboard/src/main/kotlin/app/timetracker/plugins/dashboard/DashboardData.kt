package app.timetracker.plugins.dashboard

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.SyncedActivityReader
import app.timetracker.core.SyncedDevice
import java.time.LocalDate
import java.time.ZoneId

internal enum class Category(val title: String) {
    STUDY("学习"), ENTERTAINMENT("娱乐"), SOCIAL("社交通讯"), WORK("工作"),
    UTILITIES("工具"), OTHER("其他"), PENDING("待确认"), MIXED("混合活动");
}

internal enum class Mode(val title: String) {
    UNION("跨设备去重"), SUM("设备累计");
}

internal data class Activity(
    val deviceId: String,
    val original: ActivityInterval,
    val visible: ActivityRange,
) {
    val appKey get() = original.subjectKey.takeIf { it.isNotBlank() }?.let { "id:$it" }
        ?: "label:${original.label}"
}

internal data class Day(
    val date: LocalDate,
    val range: ActivityRange,
    val coverage: Map<String, ActivityRange>,
    val activities: List<Activity>,
) {
    val fullCoverage get() = coverage.values.all { it == range }
}

internal data class DashboardData(
    val devices: List<SyncedDevice>,
    val days: List<Day>,
    val requestedDays: Long,
) {
    val incompleteDays get() = requestedDays - days.count { day ->
        day.coverage.size == devices.size && day.fullCoverage
    }
}

internal suspend fun loadDashboard(
    reader: SyncedActivityReader?,
    devices: List<SyncedDevice>,
    first: LocalDate,
    last: LocalDate,
    zone: ZoneId,
    commonOnly: Boolean,
): DashboardData {
    require(first <= last)
    val count = last.toEpochDay() - first.toEpochDay() + 1
    val result = DashboardData(devices, emptyList(), count)
    val start = first.atStartOfDay(zone).toInstant()
    val end = last.plusDays(1).atStartOfDay(zone).toInstant()
    if (reader == null || start >= end) return result
    val requested = ActivityRange(start, end)
    val coverage = devices.mapNotNull { device ->
        device.coverage.intersect(requested)?.let { device.id to it }
    }.toMap()
    val windows = if (commonOnly) {
        if (coverage.size != devices.size || coverage.isEmpty()) return result
        val sharedStart = coverage.values.maxOf { it.start }
        val sharedEnd = coverage.values.minOf { it.end }
        if (sharedStart >= sharedEnd) return result
        listOf(ActivityRange(sharedStart, sharedEnd))
    } else {
        merge(coverage.values)
    }
    val days = windows.asSequence().flatMap { dates(it, zone) }.distinct().mapNotNull { date ->
        val range = dayRange(date, zone) ?: return@mapNotNull null
        val available = coverage.mapNotNull { (id, covered) ->
            covered.intersect(range)?.let { id to it }
        }.toMap()
        if (commonOnly && (available.size != devices.size || available.values.any { it != range })) null
        else Day(date, range, available, emptyList())
    }.associateBy { it.date }

    val activities = mutableMapOf<LocalDate, MutableList<Activity>>()
    val visibleDevices = days.values.flatMap { it.coverage.keys }.toSet()
    for (device in devices.filter { it.id in visibleDevices }) {
        // The reader clips to its query. Query the snapshot boundary to retain original timestamps.
        for (record in reader.read(device.id, device.coverage).distinct()) {
            if (record.start >= record.end) continue
            val original = ActivityRange(record.start, record.end)
            val visible = original.intersect(coverage.getValue(device.id)) ?: continue
            for (date in dates(visible, zone)) {
                val covered = days[date]?.coverage?.get(device.id) ?: continue
                visible.intersect(covered)?.let {
                    activities.getOrPut(date) { mutableListOf() }.add(Activity(device.id, record, it))
                }
            }
        }
    }
    return result.copy(days = days.values.map { it.copy(activities = activities[it.date].orEmpty()) })
}

internal fun List<Activity>.byMode(mode: Mode): Collection<List<Activity>> =
    if (mode == Mode.UNION) listOf(this) else groupBy { it.deviceId }.values

internal fun categoryTotals(
    activities: List<Activity>,
    rules: Map<String, Category>,
    mode: Mode,
): Map<Category, Long> {
    val totals = mutableMapOf<Category, Long>()
    for (group in activities.byMode(mode)) {
        activeSegments(group.map { categoryFor(it.appKey, rules) to it.visible }) { active, range ->
            val category = active.singleOrNull() ?: Category.MIXED
            totals[category] = totals.getOrDefault(category, 0) + range.nanos
        }
    }
    return totals
}

internal fun activityTime(activities: List<Activity>, mode: Mode): Long =
    activities.byMode(mode).sumOf { group -> duration(merge(group.map { it.visible })) }
