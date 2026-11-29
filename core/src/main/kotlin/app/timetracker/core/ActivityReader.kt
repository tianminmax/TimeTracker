package app.timetracker.core

import java.time.Duration
import java.time.Instant

data class ActivitySource(val deviceId: String, val streamId: String)

data class ActivityRange(val start: Instant, val end: Instant) {
    init {
        require(start < end) { "An activity range must have a positive duration" }
    }
}

data class ActivityInterval(
    val source: ActivitySource,
    val sourceRecordId: String,
    val subjectKey: String,
    val label: String,
    val start: Instant,
    val end: Instant,
) {
    val duration: Duration get() = Duration.between(start, end)
}

interface ActivityReader {
    /** Returns intervals from this source clipped to the requested half-open range. */
    suspend fun read(source: ActivitySource, range: ActivityRange): List<ActivityInterval>
}
