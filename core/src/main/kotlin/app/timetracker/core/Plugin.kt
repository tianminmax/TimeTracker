package app.timetracker.core

import java.util.ServiceConfigurationError
import java.util.ServiceLoader

const val PLUGIN_API_VERSION = 1

data class PluginInfo(
    val id: String,
    val title: String,
    val apiVersion: Int,
    val requiresUsageAccess: Boolean = true,
)

/** The data exposed by the host when a user runs a plugin. */
data class PluginContext(
    val activities: ActivityReader,
    val localSource: ActivitySource,
    val range: ActivityRange,
    val syncedActivities: SyncedActivityReader? = null,
)

/** Implement with a public no-argument constructor and register as a Java service provider. */
interface TimeTrackerPlugin {
    val info: PluginInfo
    suspend fun run(context: PluginContext): String
}

class LoadedPlugin internal constructor(
    val info: PluginInfo,
    private val implementation: TimeTrackerPlugin,
) {
    suspend fun run(context: PluginContext): String = implementation.run(context)
}

object PluginLoader {
    /**
     * Discovers bundled providers in the host classpath. Duplicate IDs are all rejected
     * so registration order can never decide which implementation a user runs.
     */
    fun load(
        classLoader: ClassLoader = TimeTrackerPlugin::class.java.classLoader,
        onRejected: (String) -> Unit = {},
    ): List<LoadedPlugin> {
        val providers = ServiceLoader.load(TimeTrackerPlugin::class.java, classLoader).iterator()
        val candidates = mutableListOf<LoadedPlugin>()
        while (true) {
            val hasProvider = try {
                providers.hasNext()
            } catch (failure: ServiceConfigurationError) {
                onRejected(failure.message ?: "Invalid plugin registration")
                break
            }
            if (!hasProvider) break
            try {
                val provider = providers.next()
                val info = provider.info
                when {
                    info.apiVersion != PLUGIN_API_VERSION ->
                        onRejected("${info.id}: unsupported API version ${info.apiVersion}")
                    !PLUGIN_ID.matches(info.id) || info.title.isBlank() ->
                        onRejected("${provider.javaClass.name}: invalid plugin metadata")
                    else -> candidates.add(LoadedPlugin(info, provider))
                }
            } catch (failure: ServiceConfigurationError) {
                onRejected(failure.message ?: "Invalid plugin registration")
            } catch (failure: Exception) {
                onRejected("Plugin metadata could not be read: ${failure.javaClass.simpleName}")
            } catch (failure: LinkageError) {
                onRejected("Plugin dependency could not be loaded: ${failure.javaClass.simpleName}")
            }
        }

        return candidates.groupBy { it.info.id }.values.mapNotNull { matches ->
            matches.singleOrNull().also {
                if (it == null) onRejected("${matches.first().info.id}: duplicate plugin ID")
            }
        }.sortedBy { it.info.id }
    }

    private val PLUGIN_ID = Regex("[a-z][a-z0-9.-]*")
}
