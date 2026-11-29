package app.timetracker.plugins.dashboard

import java.time.Duration

internal data class AppUsage(
    val key: String,
    val label: String,
    val time: Long,
    val deviceTimes: Map<String, Long>,
)
internal data class DayUsage(val categories: Map<Category, Long>) {
    val total = categories.values.sum()
}

internal class DashboardStatistics(
    data: DashboardData,
    rules: Map<String, Category>,
    mode: Mode,
    gap: Duration,
    minimum: Duration,
    phone: String?,
) {
    val days = data.days.map { DayUsage(categoryTotals(it.activities, rules, mode).toSortedMap()) }
    val total = days.sumOf { it.total }
    val categoryBreakdown = days.flatMap { it.categories.entries }
        .groupingBy { it.key }.fold(0L) { total, entry -> total + entry.value }.toSortedMap()
    val apps = data.days.flatMap { it.activities }.groupBy { it.appKey }.map { (key, activities) ->
        val label = activities.maxBy { it.original.start }.original.label.ifBlank { key.substringAfter(':') }
        val deviceTimes = activities.groupBy { it.deviceId }.mapValues { (_, records) ->
            activityTime(records, Mode.UNION)
        }
        val total = if (mode == Mode.SUM) deviceTimes.values.sum() else activityTime(activities, mode)
        AppUsage(key, label, total, deviceTimes)
    }.sortedWith(compareByDescending<AppUsage> { it.time }.thenBy { it.label }.thenBy { it.key })
    val study = data.days.associate { it.date to analyzeStudy(it, rules, mode, gap, minimum, phone) }
}
