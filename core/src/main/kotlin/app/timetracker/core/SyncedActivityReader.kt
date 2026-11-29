package app.timetracker.core

data class SyncedDevice(
    val id: String,
    val displayName: String,
    val coverage: ActivityRange,
)

/** Reads last successfully pulled records from the local cache, including this device if uploaded. */
interface SyncedActivityReader {
    suspend fun devices(): List<SyncedDevice>

    /** Returns intervals clipped to the requested half-open range. Unknown devices return an empty list. */
    suspend fun read(deviceId: String, range: ActivityRange): List<ActivityInterval>
}
