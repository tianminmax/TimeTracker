package net.activitywatch.android.timetracker

import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.ActivityReader
import app.timetracker.core.ActivitySource
import app.timetracker.core.PluginContext
import app.timetracker.core.PluginLoader
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BundledPluginsTest {
    @Test
    fun discoversAndRunsBundledPlugins() = runBlocking {
        val rejections = mutableListOf<String>()
        val plugins = PluginLoader.load(onRejected = rejections::add).associateBy { it.info.id }
        assertTrue(rejections.toString(), rejections.isEmpty())
        assertEquals(setOf("activity-dashboard", "webdav-sync"), plugins.keys)
        val source = ActivitySource("local", "foreground")
        val range = ActivityRange(Instant.EPOCH, Instant.EPOCH.plusSeconds(60))
        val reader = object : ActivityReader {
            override suspend fun read(source: ActivitySource, range: ActivityRange) = listOf(
                ActivityInterval(source, "1", "app", "App", range.start, range.end)
            )
        }
        val context = PluginContext(reader, source, range)
        val dashboard = plugins.getValue("activity-dashboard")
        assertTrue(!dashboard.info.requiresUsageAccess)
        assertEquals("已缓存设备数：0", dashboard.run(context))
        assertEquals("已缓存设备数：0", plugins.getValue("webdav-sync").run(context))
    }
}
