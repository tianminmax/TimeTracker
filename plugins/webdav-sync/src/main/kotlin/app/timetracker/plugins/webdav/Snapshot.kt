package app.timetracker.plugins.webdav

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.ActivitySource
import app.timetracker.core.SyncedDevice
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.nio.ByteBuffer
import java.time.Instant

internal class SyncFailure(message: String) : Exception(message)

internal val deviceIdPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
internal const val MAX_SNAPSHOT_BYTES = 32 * 1024 * 1024

internal data class Snapshot(val device: SyncedDevice, val intervals: List<ActivityInterval>)

internal object SnapshotJson {
    fun encode(snapshot: Snapshot): ByteArray {
        val records = JsonArray()
        for (interval in snapshot.intervals) {
            records.add(JsonObject().apply {
                addProperty("start", interval.start.toString())
                addProperty("end", interval.end.toString())
                addProperty("streamId", interval.source.streamId)
                addProperty("sourceRecordId", interval.sourceRecordId)
                addProperty("subjectKey", interval.subjectKey)
                addProperty("label", interval.label)
            })
        }
        return JsonObject().apply {
            addProperty("version", 1)
            addProperty("deviceId", snapshot.device.id)
            addProperty("displayName", snapshot.device.displayName)
            addProperty("coverageStart", snapshot.device.coverage.start.toString())
            addProperty("coverageEnd", snapshot.device.coverage.end.toString())
            add("intervals", records)
        }.toString().toByteArray(Charsets.UTF_8).also {
            if (it.size > MAX_SNAPSHOT_BYTES) throw SyncFailure("Snapshot exceeds 32 MiB")
        }
    }

    fun decode(bytes: ByteArray, expectedDevice: String): Snapshot {
        try {
            val reader = JsonReader(decodeUtf8(bytes).reader()).apply { strictness = Strictness.STRICT }
            val root = JsonParser.parseReader(reader).asJsonObject
            require(reader.peek() == JsonToken.END_DOCUMENT)
            val version = root.getAsJsonPrimitive("version")
            require(version.isNumber)
            if (version.asString != "1") throw SyncFailure("Unsupported snapshot version")
            val id = root.string("deviceId")
            if (id != expectedDevice || !deviceIdPattern.matches(id)) {
                throw SyncFailure("Snapshot device ID does not match its directory")
            }
            val device = SyncedDevice(
                id,
                root.string("displayName"),
                ActivityRange(Instant.parse(root.string("coverageStart")), Instant.parse(root.string("coverageEnd"))),
            )
            val keys = mutableSetOf<Pair<String, String>>()
            val intervals = root.getAsJsonArray("intervals").map { entry ->
                val record = entry.asJsonObject
                val start = Instant.parse(record.string("start"))
                val end = Instant.parse(record.string("end"))
                require(start < end && start >= device.coverage.start && end <= device.coverage.end)
                val stream = record.string("streamId")
                val recordId = record.string("sourceRecordId")
                val subject = record.string("subjectKey")
                require(stream.isNotBlank() && recordId.isNotBlank() && subject.isNotBlank())
                require(keys.add(stream to recordId))
                ActivityInterval(ActivitySource(id, stream), recordId, subject, record.string("label"), start, end)
            }
            return Snapshot(device, intervals)
        } catch (failure: SyncFailure) {
            throw failure
        } catch (_: Exception) {
            throw SyncFailure("Invalid snapshot JSON or activity interval")
        }
    }

    private fun JsonObject.string(key: String): String {
        val value = getAsJsonPrimitive(key)
        require(value.isString)
        return value.asString
    }
}

internal fun decodeUtf8(bytes: ByteArray): String =
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
