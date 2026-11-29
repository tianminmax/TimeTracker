package app.timetracker.plugins.dashboard

import app.timetracker.core.ActivityRange
import java.time.Duration

internal data class Session(val parts: List<ActivityRange>) {
    val window get() = ActivityRange(parts.first().start, parts.last().end)
    val active get() = duration(parts)
}

internal fun sessions(ranges: List<ActivityRange>, gap: Duration): List<Session> {
    val result = mutableListOf<Session>()
    var parts = mutableListOf<ActivityRange>()
    for (range in merge(ranges)) {
        val last = parts.lastOrNull()
        if (last != null && Duration.between(last.end, range.start) > gap) {
            result.add(Session(parts))
            parts = mutableListOf()
        }
        parts.add(range)
    }
    if (parts.isNotEmpty()) result.add(Session(parts))
    return result
}

internal data class PotentialPeriod(val window: ActivityRange, val inside: Long, val overlap: Long)
internal data class PotentialInterference(val periods: List<PotentialPeriod>) {
    val windows = periods.size
    val inside = periods.sumOf { it.inside }
    val overlap = periods.sumOf { it.overlap }
}
internal data class Fragmentation(val sessions: Int, val short: Int, val switches: Int)

internal data class StudyDay(
    val studyTime: Long,
    val qualified: List<Session>,
    val fragments: Map<String, Fragmentation>,
    val potential: PotentialInterference?,
)

private fun fragments(activities: List<Activity>): Fragmentation {
    val gap = Duration.ofMinutes(1)
    val bouts = sessions(activities.map { it.visible }, gap)
    var switches = 0
    var previous: Pair<String, ActivityRange>? = null
    activeSegments(activities.map { it.appKey to it.visible }) { active, range ->
        val app = active.singleOrNull()
        val last = previous
        if (app != null && last != null && app != last.first && Duration.between(last.second.end, range.start) <= gap) {
            switches++
        }
        previous = app?.let { it to range }
    }
    return Fragmentation(bouts.size, bouts.count { it.active <= Duration.ofMinutes(2).toNanos() }, switches)
}

internal fun analyzeStudy(
    day: Day,
    rules: Map<String, Category>,
    mode: Mode,
    gap: Duration,
    minimum: Duration,
    phoneId: String?,
): StudyDay {
    val study = day.activities.filter { categoryFor(it.appKey, rules) == Category.STUDY }
    fun qualified(activities: List<Activity>) = sessions(activities.map { it.visible }, gap)
        .filter { it.active >= minimum.toNanos() }
    val fragmentation = day.activities.groupBy { it.deviceId }.mapValues { (_, activities) ->
        fragments(activities)
    }
    val phoneCoverage = day.coverage[phoneId]
    val hasConcurrentCoverage = phoneCoverage != null && day.coverage.any { (id, coverage) ->
        id != phoneId && coverage.intersect(phoneCoverage) != null
    }
    val potential = if (hasConcurrentCoverage) {
        val anchors = qualified(study.filter { it.deviceId != phoneId })
        val entertainment = merge(day.activities.filter {
            it.deviceId == phoneId && categoryFor(it.appKey, rules) == Category.ENTERTAINMENT
        }.map { it.visible })
        val inside = intersection(entertainment, anchors.map { it.window })
        val overlap = intersection(entertainment, anchors.flatMap { it.parts })
        var overlapIndex = 0
        PotentialInterference(sessions(inside, Duration.ofSeconds(30)).map { hit ->
            val window = hit.window
            // Each actual overlap is contained in one hit, and both sequences are chronological.
            var overlapTime = 0L
            while (overlapIndex < overlap.size && overlap[overlapIndex].start < window.end) {
                overlapTime += overlap[overlapIndex++].nanos
            }
            PotentialPeriod(window, hit.active, overlapTime)
        })
    } else null
    return StudyDay(
        activityTime(study, mode), study.byMode(mode).flatMap(::qualified), fragmentation, potential,
    )
}
