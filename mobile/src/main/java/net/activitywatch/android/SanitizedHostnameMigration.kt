package net.activitywatch.android

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import java.io.File

/** Migrates local ActivityWatch bucket hostnames before opening the Rust datastore. */
object SanitizedHostnameMigration {
    private const val TAG = "SanitizedHostnameMigration"

    fun isSafeDirName(name: String): Boolean {
        if (name.isEmpty() || name == "." || name == "..") return false
        if (name.contains('\u0000')) return false
        return !name.contains('/') && !name.contains('\\')
    }

    fun legacyHostnames(current: String, deviceName: String?, model: String?): List<String> {
        val candidates =
            listOfNotNull(
                deviceName?.trim()?.takeIf { it.isNotEmpty() },
                model?.trim()?.takeIf { it.isNotEmpty() },
                "Unknown",
                "unknown",
            )
        return candidates.distinct().filter { it != current && isSafeDirName(it) }
    }

    fun rewriteBucketHostnamesInDatabase(
        dbFile: File,
        currentHostname: String,
        fromHostnames: Collection<String>,
    ): Int {
        if (!dbFile.isFile || currentHostname.isEmpty()) return 0
        val from = fromHostnames.filter { it.isNotEmpty() && it != currentHostname }.distinct()
        if (from.isEmpty()) return 0
        val db =
            try {
                SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                )
            } catch (e: SQLiteException) {
                warn("Could not open ${dbFile.path} to rewrite hostnames: ${e.message}")
                return -1
            }
        try {
            db.beginTransaction()
            try {
                var updated = 0
                for (legacy in from) {
                    // Only locally-owned buckets may be relabeled: this device's
                    // legacy hostname candidates (device name, model, "Unknown")
                    // can collide with a synced peer's hostname, and rewriting a
                    // peer's bucket rows would corrupt its identity on the next
                    // sync. `-synced-from-` is a reserved token in aw-sync's ID
                    // grammar and marks remote-origin buckets (aw-server-rust
                    // aw-sync `is_synced_bucket` / `get_or_create_sync_bucket`).
                    val stmt =
                        db.compileStatement(
                            "UPDATE buckets SET hostname = ? " +
                                "WHERE hostname = ? AND id NOT LIKE '%-synced-from-%'"
                        )
                    try {
                        stmt.bindString(1, currentHostname)
                        stmt.bindString(2, legacy)
                        updated += stmt.executeUpdateDelete()
                    } finally {
                        stmt.close()
                    }
                }
                db.setTransactionSuccessful()
                if (updated > 0) {
                    info("Rewrote hostname on $updated bucket(s) to '$currentHostname'")
                }
                return updated
            } finally {
                db.endTransaction()
            }
        } catch (e: SQLiteException) {
            warn("Bucket hostname rewrite failed on ${dbFile.path}: ${e.message}")
            return -1
        } finally {
            db.close()
        }
    }

    private fun info(message: String) {
        try {
            Log.i(TAG, message)
        } catch (_: RuntimeException) {
        }
    }

    private fun warn(message: String) {
        try {
            Log.w(TAG, message)
        } catch (_: RuntimeException) {
        }
    }
}
