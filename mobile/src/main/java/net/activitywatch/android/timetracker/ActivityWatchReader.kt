package net.activitywatch.android.timetracker

import android.content.Context
import android.provider.Settings
import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.ActivityReader
import app.timetracker.core.ActivitySource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.activitywatch.android.RustInterface
import net.activitywatch.android.watcher.SESSION_BUCKET_ID
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal class ActivityWatchReader(context: Context) : ActivityReader {
    private val appContext = context.applicationContext
    private val rust by lazy { RustInterface(appContext) }

    val localSource = ActivitySource(
        deviceId = requireNotNull(
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
        ),
        streamId = SESSION_BUCKET_ID,
    )

    override suspend fun read(
        source: ActivitySource,
        range: ActivityRange,
    ): List<ActivityInterval> = withContext(Dispatchers.IO) {
        require(source == localSource) { "Unknown activity source" }
        val buckets = JSONTokener(rust.getBuckets()).nextValue()
        check(buckets is JSONObject && !buckets.has("error")) { "Cannot read ActivityWatch sources" }
        if (!buckets.has(SESSION_BUCKET_ID)) return@withContext emptyList()

        val periods = JSONArray().put("${range.start}/${range.end}")
        val result = rust.query(
            """RETURN = query_bucket("$SESSION_BUCKET_ID");""",
            periods.toString(),
        )
        decodeActivityWatchIntervals(result, source, range)
    }
}
