package net.activitywatch.android.models

import org.json.JSONObject
import org.threeten.bp.Instant

data class Event(val timestamp: Instant, val duration: Double, val data: JSONObject) {
    override fun toString(): String = JSONObject()
        .put("timestamp", timestamp)
        .put("duration", duration)
        .put("data", data)
        .toString()
}