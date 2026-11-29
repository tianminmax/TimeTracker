package net.activitywatch.android

import android.app.Application
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.timetracker.core.PluginContext
import app.timetracker.core.PluginLoader
import app.timetracker.plugins.webdav.WebDavPlugin
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class AWApplication : Application() {
    private var pendingForegroundSync = true
    private var foregroundSync: Job? = null

    internal val plugins by lazy {
        PluginLoader.load(classLoader) { message -> Log.w("TimeTrackerPlugins", message) }
    }

    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        // Before any component can construct a RustInterface; see DatastoreStartup.
        DatastoreStartup.start(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                pendingForegroundSync = true
            }
        })
    }

    internal fun syncOnOpen(afterRefresh: Job?, local: PluginContext?) {
        if (!pendingForegroundSync) return
        pendingForegroundSync = false
        if (foregroundSync?.isActive == true) return
        foregroundSync = ProcessLifecycleOwner.get().lifecycleScope.launch {
            afterRefresh?.join()
            WebDavPlugin.syncOnOpen(this@AWApplication, local)
        }
    }
}
