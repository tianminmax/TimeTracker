package net.activitywatch.android

import android.content.Context
import android.system.Os
import net.activitywatch.android.models.Event
import org.json.JSONArray
import org.json.JSONObject
import org.threeten.bp.Instant

class RustInterface(context: Context) {
    private val appContext = context.applicationContext

    init {
        DatastoreStartup.awaitReady()
        Os.setenv("SQLITE_TMPDIR", appContext.cacheDir.absolutePath, true)
        System.loadLibrary("aw_server")
        initialize()
        setDataDir(appContext.filesDir.absolutePath)
    }

    private external fun initialize()
    private external fun setDataDir(path: String)
    external fun getBuckets(): String
    private external fun createBucket(bucket: String): String
    private external fun getEvents(bucketId: String, limit: Int): String
    private external fun heartbeat(bucketId: String, event: String, pulsetime: Double): String
    external fun query(query: String, timeperiods: String): String
    private external fun migrateHostname(hostname: String): String
    private external fun migrateWatcherAndroidBucketNames(): String

    internal fun migrateLegacyBuckets() {
        val preferences = AWPreferences(appContext)
        if (!preferences.hasMigratedHostname()) {
            if (migrateHostname(deviceHostname(appContext)).startsWith("Migrated hostname for")) {
                preferences.setHostnameMigrated()
            }
        }
        if (!preferences.hasMigratedWatcherAndroidBucketNames()) {
            val result = migrateWatcherAndroidBucketNames()
            if (WatcherAndroidBucketMigration.migrationSucceeded(result) &&
                WatcherAndroidBucketMigration.legacyBucketIds(JSONObject(getBuckets())).isEmpty()
            ) {
                preferences.setWatcherAndroidBucketNamesMigrated()
            }
        }
    }

    fun createBucketHelper(bucketId: String, type: String) {
        val buckets = JSONObject(getBuckets())
        check(!buckets.has("error")) { "Cannot read ActivityWatch buckets" }
        if (!buckets.has(bucketId)) {
            val bucket = JSONObject()
                .put("id", bucketId)
                .put("type", type)
                .put("hostname", deviceHostname(appContext))
                .put("client", "aw-android")
            check(createBucket(bucket.toString()) == "Bucket successfully created") {
                "Cannot create ActivityWatch bucket"
            }
        }
    }

    fun insertEvent(bucketId: String, timestamp: Instant, duration: Double, data: JSONObject) {
        val event = Event(timestamp, duration, data)
        val result = heartbeat(bucketId, event.toString(), 0.0)
        check(result == "Heartbeat successfully received") { "Cannot save ActivityWatch event" }
    }

    fun getEventsJSON(bucketId: String, limit: Int): JSONArray = JSONArray(getEvents(bucketId, limit))
}
