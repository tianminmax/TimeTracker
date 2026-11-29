package app.timetracker.plugins.webdav

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.SyncedActivityReader
import app.timetracker.core.SyncedDevice
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class SnapshotCache(private val directory: File) : SyncedActivityReader {
    fun save(id: String, bytes: ByteArray, keepNewer: Boolean = false) {
        val snapshot = SnapshotJson.decode(bytes, id)
        if (keepNewer && load(id)?.device?.coverage?.end?.isAfter(snapshot.device.coverage.end) == true) {
            throw SyncFailure("Only an older remote snapshot is readable; newer local snapshot kept")
        }
        atomicWrite(File(directory, "$id.json"), bytes)
    }

    override suspend fun devices(): List<SyncedDevice> = withContext(Dispatchers.IO) {
        directory.listFiles().orEmpty()
            .filter { it.extension == "json" }
            .mapNotNull { load(it.nameWithoutExtension)?.device }
            .sortedBy { it.id }
    }

    override suspend fun read(deviceId: String, range: ActivityRange): List<ActivityInterval> =
        withContext(Dispatchers.IO) {
            load(deviceId)?.intervals.orEmpty().mapNotNull { interval ->
                val start = maxOf(interval.start, range.start)
                val end = minOf(interval.end, range.end)
                if (start < end) interval.copy(start = start, end = end) else null
            }
        }

    private fun load(id: String): Snapshot? {
        if (!deviceIdPattern.matches(id)) return null
        return try {
            val file = File(directory, "$id.json")
            if (file.length() > MAX_SNAPSHOT_BYTES) return null
            SnapshotJson.decode(file.readBytes(), id)
        } catch (_: IOException) {
            null
        } catch (_: SyncFailure) {
            null
        }
    }
}

internal fun atomicWrite(file: File, bytes: ByteArray) {
    val directory = checkNotNull(file.parentFile)
    if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create storage directory")
    val temporary = File.createTempFile(".pending-", ".tmp", directory)
    try {
        FileOutputStream(temporary).use {
            it.write(bytes)
            it.fd.sync()
        }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        temporary.delete()
    }
}
