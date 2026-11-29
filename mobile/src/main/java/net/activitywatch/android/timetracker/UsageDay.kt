package net.activitywatch.android.timetracker

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import net.activitywatch.android.LocalUsageState
import org.json.JSONArray
import org.json.JSONObject

internal data class UsageDay(val start: ZonedDateTime, val end: ZonedDateTime) {
    fun range(until: ZonedDateTime) = ActivityRange(start.toInstant(), until.toInstant())

    companion object {
        fun containing(now: ZonedDateTime, startTime: LocalTime): UsageDay {
            val zone = now.zone
            val localDate = now.toLocalDate()
            val boundary = localDate.atTime(startTime).atZone(zone)
            val date = if (now.toInstant() < boundary.toInstant()) localDate.minusDays(1) else localDate
            return UsageDay(date.atTime(startTime).atZone(zone), date.plusDays(1).atTime(startTime).atZone(zone))
        }
    }
}

internal fun todayUsagePayload(state: LocalUsageState): JSONObject = when (state) {
    LocalUsageState.Loading -> JSONObject().put("state", "loading")
    LocalUsageState.PermissionRequired -> JSONObject().put("state", "permission")
    LocalUsageState.Failed -> JSONObject().put("state", "error")
    is LocalUsageState.Ready -> {
        val start = state.day.start.toInstant()
        val end = state.updated.toInstant()
        val labels = JSONObject()
        val rows = JSONArray()
        for (activity in state.activities.sortedBy(ActivityInterval::end)) {
            val from = maxOf(start, activity.start)
            val through = minOf(end, activity.end)
            if (from >= through) continue
            val key = activity.subjectKey.takeIf(String::isNotBlank)?.let { "id:$it" } ?: "label:${activity.label}"
            labels.put(key, activity.label.ifBlank { activity.subjectKey })
            rows.put(JSONArray().put(Duration.between(start, from).usageMinutes())
                .put(Duration.between(start, through).usageMinutes()).put(key))
        }
        val date = state.day.start.format(DateTimeFormatter.ofPattern("M月d日 · E", Locale.SIMPLIFIED_CHINESE))
        JSONObject()
            .put("state", if (rows.length() == 0) "empty" else "ready")
            .put("date", date)
            .put("startEpoch", start.toEpochMilli())
            .put("zone", state.updated.zone.id)
            .put("minutes", Duration.between(start, end).usageMinutes())
            .put("dayMinutes", Duration.between(start, state.day.end.toInstant()).usageMinutes())
            .put("apps", labels)
            .put("records", rows)
    }
}

private fun Duration.usageMinutes() = seconds / 60.0 + nano / 60_000_000_000.0
