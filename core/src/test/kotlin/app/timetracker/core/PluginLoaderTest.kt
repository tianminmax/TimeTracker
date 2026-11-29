package app.timetracker.core

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginLoaderTest {
    @Test
    fun discoversValidPluginAndPassesItsReadOnlyQueryContext() = runBlocking {
        val rejections = mutableListOf<String>()
        val plugin = PluginLoader.load(onRejected = rejections::add).single()
        assertEquals("usable", plugin.info.id)
        assertTrue(rejections.any { it.contains("MissingPlugin") })
        assertTrue(rejections.any { it.contains("unsupported API version") })
        assertTrue(rejections.any { it.contains("duplicate plugin ID") })

        val source = ActivitySource("test-device", "foreground")
        val range = ActivityRange(Instant.EPOCH, Instant.EPOCH.plusSeconds(10))
        val reader = object : ActivityReader {
            override suspend fun read(
                source: ActivitySource,
                range: ActivityRange,
            ): List<ActivityInterval> = listOf(
                ActivityInterval(source, "1", "example", "Example", range.start, range.end)
            )
        }
        assertEquals("test-device:10", plugin.run(PluginContext(reader, source, range)))
    }
}

class DiscoveredPlugin : TimeTrackerPlugin {
    override val info = PluginInfo("usable", "Usable", PLUGIN_API_VERSION)

    override suspend fun run(context: PluginContext): String {
        val record = context.activities.read(context.localSource, context.range).single()
        return "${record.source.deviceId}:${record.duration.seconds}"
    }
}

class FuturePlugin : TimeTrackerPlugin {
    override val info = PluginInfo("future", "Future", PLUGIN_API_VERSION + 1)
    override suspend fun run(context: PluginContext) = error("Must not be loaded")
}

open class DuplicatePlugin : TimeTrackerPlugin {
    override val info = PluginInfo("duplicate", "Duplicate", PLUGIN_API_VERSION)
    override suspend fun run(context: PluginContext) = error("Must not be loaded")
}

class OtherDuplicatePlugin : DuplicatePlugin()
