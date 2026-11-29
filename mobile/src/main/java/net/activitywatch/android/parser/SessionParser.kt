package net.activitywatch.android.parser

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import net.activitywatch.android.data.AppSession
import net.activitywatch.android.data.UsageEvent

/** Converts Android foreground events into app usage sessions. */
internal class SessionParser(private val context: Context) {

    private val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager

    companion object {
        private const val TAG = "SessionParser"

        // Usage event types from UsageEvents.Event
        // Use Android's UsageEvents.Event constants directly
        // ACTIVITY_RESUMED = 1, MOVE_TO_FOREGROUND = 1 (same value)
        // ACTIVITY_PAUSED = 2, MOVE_TO_BACKGROUND = 2 (same value)

        // Session limits
        private const val MAX_REASONABLE_SESSION_DURATION = 4 * 60 * 60 * 1000L // 4 hours maximum for any session
        private const val MIN_SESSION_DURATION = 1000L // 1 second minimum
    }

    // Include the still-open session so the next import can extend it.
    fun parseUsageEventsSince(lastUpdateTimestamp: Long, storedSessionStart: Long? = null): List<AppSession> {
        val currentTime = System.currentTimeMillis()
        val usageEvents = usageStatsManager.queryEvents(lastUpdateTimestamp, currentTime)
        val rawEvents = extractRawEvents(usageEvents)

        Log.d(TAG, "Processing ${rawEvents.size} events since $lastUpdateTimestamp")

        return parseEventsIntoSessions(
            rawEvents, currentTime, storedSessionStart
        )
    }

    /**
     * Extract raw events from UsageEvents iterator
     */
    private fun extractRawEvents(usageEvents: UsageEvents): List<UsageEvent> {
        val events = mutableListOf<UsageEvent>()

        while (usageEvents.hasNextEvent()) {
            val event = UsageEvents.Event()
            usageEvents.getNextEvent(event)

            // Filter for relevant activity events
            if (isRelevantEvent(event)) {
                events.add(
                    UsageEvent(
                        eventType = event.eventType,
                        timeStamp = event.timeStamp,
                        packageName = event.packageName ?: "",
                        className = event.className ?: ""
                    )
                )
            }
        }

        return events.sortedBy { it.timeStamp }
    }

    /**
     * Check if an event is relevant for timeline creation
     */
    private fun isRelevantEvent(event: UsageEvents.Event): Boolean {
        return when (event.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED, // Also covers MOVE_TO_FOREGROUND (same value)
            UsageEvents.Event.ACTIVITY_PAUSED -> true // Also covers MOVE_TO_BACKGROUND (same value)
            else -> false
        }
    }

    /**
     * Parse events into app sessions using a sequential foreground state machine.
     *
     * At any instant only one app is in the foreground, so we track a single open session and
     * close it at whichever comes first: the foreground app's own PAUSE, or another app's RESUME
     * (which implicitly backgrounds the previous app even if its PAUSE is late or missing). This
     * avoids the overlapping-session double-counting that strict RESUME->PAUSE pair-matching
     * produced when events for different apps interleaved.
     *
     * The trailing still-open session is emitted up to [openSessionEnd], ending
     * there. Incremental ingest passes the current time: the next run re-reads from that
     * session's start and emits it again with a later end, and the server merges it into the
     * stored event (same start and data) instead of inserting a duplicate.
     *
     * [storedSessionStart] is the start of the session already stored (possibly while it was
     * still open). That session is capped at the maximum duration instead of being dropped:
     * dropping it would leave its earlier, shorter stored value in place for good.
     */
    private fun parseEventsIntoSessions(
        events: List<UsageEvent>,
        openSessionEnd: Long,
        storedSessionStart: Long? = null
    ): List<AppSession> {
        val sessions = mutableListOf<AppSession>()

        Log.d(TAG, "Parsing ${events.size} events into sessions (foreground state machine)")

        var openPackage: String? = null
        var openClassName = ""
        var openStart = 0L

        fun closeSession(sessionEnd: Long) {
            val pkg = openPackage ?: return
            openPackage = null
            val endTime = if (openStart == storedSessionStart) {
                minOf(sessionEnd, openStart + MAX_REASONABLE_SESSION_DURATION - 1)
            } else {
                sessionEnd
            }
            val duration = endTime - openStart
            if (duration > MIN_SESSION_DURATION && duration < MAX_REASONABLE_SESSION_DURATION) {
                val appName = getAppName(pkg)
                sessions.add(
                    AppSession(
                        packageName = pkg,
                        appName = appName,
                        className = openClassName,
                        startTime = openStart,
                        endTime = endTime
                    )
                )
                Log.d(TAG, "Session: $appName ${duration}ms")
            }
        }

        for (event in events) {
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    // Same app re-resumed without an intervening PAUSE: keep the original session
                    // open (earliest start) rather than restarting it.
                    if (openPackage == event.packageName) continue
                    // A different app came to the foreground: end the previous session here.
                    closeSession(event.timeStamp)
                    openPackage = event.packageName
                    openClassName = event.className
                    openStart = event.timeStamp
                }
                UsageEvents.Event.ACTIVITY_PAUSED -> {
                    // Only the currently-foreground app's PAUSE ends the session; stale/out-of-order
                    // PAUSEs for other apps are ignored.
                    if (openPackage == event.packageName) {
                        closeSession(event.timeStamp)
                    }
                }
            }
        }

        closeSession(openSessionEnd)

        Log.d(TAG, "Created ${sessions.size} sessions")

        return sessions
    }

    private fun getAppName(packageName: String): String {
        val packageManager = context.packageManager
        return try {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            packageName.substringAfterLast('.')
        }
    }
}
