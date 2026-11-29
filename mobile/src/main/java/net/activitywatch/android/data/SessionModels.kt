package net.activitywatch.android.data

import org.json.JSONObject

/**
 * Represents a single app usage session
 */
data class AppSession(
    val packageName: String,
    val appName: String,
    val className: String = "",
    val startTime: Long,
    val endTime: Long,
    val durationMs: Long = endTime - startTime
) {
    val durationSeconds: Double get() = durationMs / 1000.0

    /**
     * Convert session to ActivityWatch Event JSON format for heartbeats
     */
    fun toEventData(): JSONObject {
        val data = JSONObject()
        data.put("app", appName)
        data.put("package", packageName)
        if (className.isNotEmpty()) {
            data.put("classname", className)
        }
        return data
    }
}

/**
 * Internal model for raw usage events during parsing
 */
internal data class UsageEvent(
    val eventType: Int,
    val timeStamp: Long,
    val packageName: String,
    val className: String
)
