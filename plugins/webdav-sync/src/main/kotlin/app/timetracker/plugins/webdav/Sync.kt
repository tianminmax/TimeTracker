package app.timetracker.plugins.webdav

import app.timetracker.core.ActivityRange
import app.timetracker.core.PluginContext
import app.timetracker.core.SyncedDevice
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

internal class Sync(private val dav: WebDavClient, private val cache: SnapshotCache) {
    suspend fun uploadThenPull(uploadLocal: suspend () -> Snapshot?): AutomaticSyncResult =
        AutomaticSyncResult(attempt { uploadLocal() }, attempt { pull() })

    suspend fun upload(context: PluginContext, id: String, name: String, now: Instant = Instant.now()): Snapshot {
        val coverage = ActivityRange(now.minus(Duration.ofDays(30)), now)
        val records = try {
            context.activities.read(context.localSource, coverage)
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            throw SyncFailure("Cannot query local ActivityWatch records")
        } catch (_: LinkageError) {
            throw SyncFailure("ActivityWatch storage is unavailable")
        }
        val snapshot = Snapshot(SyncedDevice(id, name, coverage), records.map {
            it.copy(source = it.source.copy(deviceId = id))
        })
        val bytes = SnapshotJson.encode(snapshot)
        SnapshotJson.decode(bytes, id)
        val jobContext = coroutineContext
        jobContext.ensureActive()
        dav.upload(id, bytes) { jobContext.ensureActive() }
        return snapshot
    }

    suspend fun pull(): PullResult {
        val ids = dav.deviceIds()
        val failures = linkedMapOf<String, String>()
        for (device in cache.devices()) {
            if (device.id !in ids) failures[device.id] = "Remote device directory is missing"
        }
        var saved = 0
        for (id in ids) {
            coroutineContext.ensureActive()
            try {
                val bytes = dav.download(id)
                coroutineContext.ensureActive()
                cache.save(id, bytes, keepNewer = dav.versionedUploads)
                saved++
            } catch (failure: SyncFailure) {
                failures[id] = failure.message.orEmpty()
            } catch (_: IOException) {
                failures[id] = "Cannot save to local cache"
            }
        }
        return PullResult(saved, failures)
    }

    private inline fun <T> attempt(operation: () -> T): Result<T> = try {
        Result.success(operation())
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        Result.failure(failure)
    }
}

internal data class PullResult(val saved: Int, val failures: Map<String, String>)

internal data class AutomaticSyncResult(
    val upload: Result<Snapshot?>,
    val pull: Result<PullResult>,
)
