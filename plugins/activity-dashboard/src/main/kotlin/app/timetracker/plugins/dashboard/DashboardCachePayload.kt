package app.timetracker.plugins.dashboard

import android.content.SharedPreferences
import app.timetracker.core.SyncedActivityReader
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun dashboardCachePayload(
    reader: SyncedActivityReader?,
    settings: SharedPreferences,
): String {
    val coverage = JSONObject()
    val devices = JSONObject()
    val timeline = JSONObject()
    val labels = JSONObject()
    val presets = mutableMapOf<String, MutableList<String>>()
    for (device in reader?.devices().orEmpty().sortedBy { it.displayName }) {
        coverage.put(device.id, JSONArray().put(device.coverage.start.epochSeconds()).put(device.coverage.end.epochSeconds()))
        devices.put(device.id, device.displayName)
        val events = JSONArray()
        for (record in reader?.read(device.id, device.coverage).orEmpty()) {
            if (record.start >= record.end) continue
            val key = record.subjectKey.takeIf { it.isNotBlank() }?.let { "id:$it" } ?: "label:${record.label}"
            if (!labels.has(key)) {
                labels.put(key, record.label.ifBlank { key.substringAfter(':') })
                val category = presetCategory(key)
                if (category != Category.PENDING) presets.getOrPut(category.webTitle()) { mutableListOf() }.add(key)
            }
            events.put(JSONArray().put(record.start.epochSeconds()).put(record.end.epochSeconds()).put(key))
        }
        timeline.put(device.id, events)
    }
    val saved = JSONObject()
    for ((key, value) in settings.all) {
        if (!key.startsWith("category:")) continue
        val category = Category.entries.firstOrNull { it.name == value && it != Category.MIXED } ?: continue
        saved.put(key.removePrefix("category:"), category.webTitle())
    }
    val rules = JSONObject()
    for ((category, keys) in presets) rules.put(category, JSONArray(keys))
    return JSONObject()
        .put("status", "ready")
        .put("coverage", coverage)
        .put("devices", devices)
        .put("timeline", timeline)
        .put("labels", labels)
        .put("rules", rules)
        .put("legacyRules", saved)
        .put("legacyPhone", settings.getString("phone", null) ?: "")
        .put("legacyStudyGap", settings.getInt("study-gap", 5))
        .put("legacyMinStudy", settings.getInt("study-minimum", 10))
        .toString()
}

private fun Instant.epochSeconds() = epochSecond + nano / 1_000_000_000.0

private fun Category.webTitle() = when (this) {
    Category.UTILITIES -> "工具与系统"
    Category.OTHER -> "生活事务"
    else -> title
}
