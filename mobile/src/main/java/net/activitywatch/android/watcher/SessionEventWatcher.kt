package net.activitywatch.android.watcher

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.activitywatch.android.RustInterface
import net.activitywatch.android.parser.SessionParser
import org.threeten.bp.Instant

const val SESSION_BUCKET_ID = "aw-watcher-android"

internal class SessionEventWatcher(context: Context) {
    private val appContext = context.applicationContext
    private val rust by lazy { RustInterface(appContext) }
    private val parser by lazy { SessionParser(appContext) }

    suspend fun sendSessionEventsSuspend() = withContext(Dispatchers.IO) {
        collectionLock.withLock {
            rust.migrateLegacyBuckets()
            rust.createBucketHelper(SESSION_BUCKET_ID, "currentwindow")

            // The latest session may still be open. Replay it with the original metadata
            // so ActivityWatch can extend the existing event when it has the same start.
            val lastEvent = rust.getEventsJSON(SESSION_BUCKET_ID, limit = 1).optJSONObject(0)
            val lastStart = lastEvent?.getString("timestamp")?.let(Instant::parse)?.toEpochMilli()
            val lastData = lastEvent?.getJSONObject("data")
            val sessions = parser.parseUsageEventsSince(lastStart ?: 0L, lastStart)
            for (session in sessions) {
                val data = lastData.takeIf { session.startTime == lastStart } ?: session.toEventData()
                rust.insertEvent(
                    SESSION_BUCKET_ID,
                    Instant.ofEpochMilli(session.startTime),
                    session.durationSeconds,
                    data,
                )
            }
            Log.i("SessionEventWatcher", "Finished processing events, sent ${sessions.size} session events")
        }
    }

    private companion object {
        val collectionLock = Mutex()
    }
}