package net.activitywatch.android.timetracker

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.ActivitySource
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import org.json.JSONArray
import org.json.JSONTokener

internal fun decodeActivityWatchIntervals(
    result: String,
    source: ActivitySource,
    range: ActivityRange,
): List<ActivityInterval> {
    val periods = JSONTokener(result).nextValue()
    check(periods is JSONArray && periods.length() == 1) { "Cannot read ActivityWatch events" }
    val events = periods.getJSONArray(0)
    return buildList {
        for (index in 0 until events.length()) {
            val event = events.getJSONObject(index)
            val data = event.getJSONObject("data")
            val label = data.optString("app", "").ifBlank { data.optString("package", "") }
            val subject = data.optString("package", "").ifBlank { label }
            if (subject.isBlank()) continue

            val start = Instant.parse(event.getString("timestamp"))
            val nanos = BigDecimal(event.get("duration").toString()).movePointRight(9)
                .setScale(0, RoundingMode.HALF_UP).longValueExact()
            val clippedStart = maxOf(start, range.start)
            val clippedEnd = minOf(start.plusNanos(nanos), range.end)
            if (clippedStart >= clippedEnd) continue
            add(
                ActivityInterval(
                    source = source,
                    sourceRecordId = event.getLong("id").toString(),
                    subjectKey = subject,
                    label = label,
                    start = clippedStart,
                    end = clippedEnd,
                )
            )
        }
    }
}
