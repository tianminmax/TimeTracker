package app.timetracker.plugins.dashboard

import app.timetracker.core.ActivityRange
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal fun ActivityRange.intersect(other: ActivityRange): ActivityRange? {
    val start = maxOf(start, other.start)
    val end = minOf(end, other.end)
    return if (start < end) ActivityRange(start, end) else null
}

internal fun merge(ranges: Iterable<ActivityRange>): List<ActivityRange> {
    val result = mutableListOf<ActivityRange>()
    for (range in ranges.sortedBy { it.start }) {
        val last = result.lastOrNull()
        if (last != null && range.start <= last.end) {
            result[result.lastIndex] = ActivityRange(last.start, maxOf(last.end, range.end))
        } else {
            result.add(range)
        }
    }
    return result
}

internal fun intersection(left: List<ActivityRange>, right: List<ActivityRange>): List<ActivityRange> {
    val a = merge(left)
    val b = merge(right)
    val result = mutableListOf<ActivityRange>()
    var i = 0
    var j = 0
    while (i < a.size && j < b.size) {
        a[i].intersect(b[j])?.let(result::add)
        if (a[i].end < b[j].end) i++ else j++
    }
    return result
}

internal val ActivityRange.nanos: Long get() = Duration.between(start, end).toNanos()
internal fun duration(ranges: Iterable<ActivityRange>) = ranges.sumOf { it.nanos }

internal fun dayRange(date: LocalDate, zone: ZoneId): ActivityRange? {
    val start = date.atStartOfDay(zone).toInstant()
    val end = date.plusDays(1).atStartOfDay(zone).toInstant()
    return if (start < end) ActivityRange(start, end) else null
}

internal fun dates(range: ActivityRange, zone: ZoneId): Sequence<LocalDate> {
    val last = range.end.minusNanos(1).atZone(zone).toLocalDate()
    return generateSequence(range.start.atZone(zone).toLocalDate()) { it.plusDays(1) }
        .takeWhile { it <= last }
}

private data class Edge<K>(val time: Instant, val key: K, val delta: Int)

/** Counts concurrent records per key so equal or nested records do not end a key early. */
internal fun <K> activeSegments(
    ranges: List<Pair<K, ActivityRange>>,
    visit: (Set<K>, ActivityRange) -> Unit,
) {
    val edges = ranges.flatMap { (key, range) ->
        listOf(Edge(range.start, key, 1), Edge(range.end, key, -1))
    }.sortedBy { it.time }
    val active = mutableMapOf<K, Int>()
    var previous = edges.firstOrNull()?.time ?: return
    for ((time, key, delta) in edges) {
        if (previous < time && active.isNotEmpty()) visit(active.keys, ActivityRange(previous, time))
        val count = active.getOrDefault(key, 0) + delta
        if (count == 0) active.remove(key) else active[key] = count
        previous = time
    }
}
