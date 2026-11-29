package net.activitywatch.android

import android.content.Context

internal class AWPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("AWPreferences", Context.MODE_PRIVATE)

    fun hasMigratedHostname() = preferences.getBoolean("hasMigratedHostname", false)
    fun setHostnameMigrated() {
        preferences.edit().putBoolean("hasMigratedHostname", true).apply()
    }

    fun sanitizedHostnameMigratedTo(): String? =
        preferences.getString("sanitizedHostnameMigratedTo", null)
    fun setSanitizedHostnameMigratedTo(hostname: String) {
        preferences.edit().putString("sanitizedHostnameMigratedTo", hostname).apply()
    }

    fun hasMigratedWatcherAndroidBucketNames() =
        preferences.getBoolean("hasMigratedWatcherAndroidBucketNames", false)
    fun setWatcherAndroidBucketNamesMigrated() {
        preferences.edit().putBoolean("hasMigratedWatcherAndroidBucketNames", true).apply()
    }
}