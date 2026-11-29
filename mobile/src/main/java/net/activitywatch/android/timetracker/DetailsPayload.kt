package net.activitywatch.android.timetracker

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.PluginContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import net.activitywatch.android.LocalUsageState
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun detailsPayload(
    date: LocalDate?,
    startTime: LocalTime,
    now: ZonedDateTime,
    context: PluginContext,
    storedLocalId: String?,
    localState: LocalUsageState,
): JSONObject {
    val current = UsageDay.containing(now, startTime)
    val selected = date ?: current.start.toLocalDate()
    val start = selected.atTime(startTime).atZone(now.zone).toInstant()
    val end = selected.plusDays(1).atTime(startTime).atZone(now.zone).toInstant()
    val devices = JSONObject()
    val labels = JSONObject()
    val records = JSONArray()
    val sync = context.syncedActivities
    val localId = storedLocalId?.let { "synced:$it" } ?: "local"
    var syncReadFailed = false
    suspend fun <T> syncedOrNull(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        syncReadFailed = true
        null
    }

    fun entry(key: String, name: String, range: ActivityRange?, rows: List<ActivityInterval>, observed: Boolean = false) {
        devices.put(key, JSONObject().put("name", name).put("observed", observed)
            .put("coverage", range?.let { JSONArray().put(it.start.detailMinutes()).put(it.end.detailMinutes()) }))
        for (row in rows) {
            val from = maxOf(row.start, start)
            val through = minOf(row.end, end)
            if (from >= through) continue
            val app = row.subjectKey.takeIf(String::isNotBlank)?.let { "id:$it" } ?: "label:${row.label}"
            labels.put(app, row.label.ifBlank { row.subjectKey }.ifBlank { "未知应用" })
            records.put(JSONObject().put("device", key).put("app", app)
                .put("start", from.detailMinutes()).put("end", through.detailMinutes()))
        }
    }

    var hasLocalSnapshot = false
    for (device in syncedOrNull { sync?.devices().orEmpty() }.orEmpty().sortedBy { it.displayName }) {
        val key = "synced:${device.id}"
        val from = maxOf(start, device.coverage.start)
        val through = minOf(end, device.coverage.end)
        val range = if (from < through) ActivityRange(from, through) else null
        val results = if (range != null) syncedOrNull { sync?.read(device.id, range).orEmpty() } else null
        val readableRange = range.takeIf { results != null }
        if (key == localId) hasLocalSnapshot = readableRange != null
        entry(key, if (key == localId) "本机 · ${device.displayName}" else device.displayName, readableRange,
            results.orEmpty())
    }
    if (!hasLocalSnapshot) {
        val ready = localState as? LocalUsageState.Ready
        val until = minOf(end, now.toInstant())
        val rows = when {
            ready == null || start >= until -> emptyList()
            start == ready.day.start.toInstant() -> ready.activities
            else -> context.activities.read(context.localSource, ActivityRange(start, until))
        }
        val range = when {
            ready != null && start == current.start.toInstant() && start < until ->
                minOf(until, ready.updated.toInstant()).takeIf { it > start }?.let { ActivityRange(start, it) }
            rows.isNotEmpty() -> ActivityRange(rows.minOf { it.start }, rows.maxOf { it.end })
            else -> null
        }
        entry(localId, "本机", range, rows, observed = selected != current.start.toLocalDate())
    }
    return JSONObject().put("state", "ready").put("syncReadFailed", syncReadFailed)
        .put("date", selected.toString()).put("start", start.detailMinutes())
        .put("end", end.detailMinutes()).put("zone", now.zone.id).put("devices", devices)
        .put("apps", labels).put("records", records).put("permission", localState == LocalUsageState.PermissionRequired)
}

private fun Instant.detailMinutes() = epochSecond / 60.0 + nano / 60_000_000_000.0
