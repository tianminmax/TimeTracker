package app.timetracker.plugins.dashboard

import android.content.Context
import android.net.Uri
import android.view.View
import android.webkit.ValueCallback
import app.timetracker.core.PLUGIN_API_VERSION
import app.timetracker.core.PluginContext
import app.timetracker.core.PluginInfo
import app.timetracker.core.SyncedActivityReader
import app.timetracker.core.TimeTrackerPlugin
import java.time.LocalTime
import java.time.format.DateTimeParseException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

class ActivityDashboardPlugin : TimeTrackerPlugin {
    override val info = PluginInfo(ID, "多端用时面板", PLUGIN_API_VERSION, requiresUsageAccess = false)

    override suspend fun run(context: PluginContext): String =
        "已缓存设备数：${context.syncedActivities?.devices()?.size ?: 0}"

    companion object {
        const val ID = "activity-dashboard"
        private const val DAY_START = "day-start"

        fun dayStart(context: Context): LocalTime {
            val value = context.getSharedPreferences(ID, Context.MODE_PRIVATE).getString(DAY_START, null)
            return value?.let(::parseDayStart) ?: LocalTime.of(4, 0)
        }

        fun updateDayStart(context: Context, value: String): Boolean {
            val time = parseDayStart(value) ?: return false
            if (time == dayStart(context)) return false
            context.getSharedPreferences(ID, Context.MODE_PRIVATE).edit().putString(DAY_START, value).apply()
            return true
        }

        private fun parseDayStart(value: String): LocalTime? {
            if (value.length != 5) return null
            return try {
                LocalTime.parse(value)
            } catch (_: DateTimeParseException) {
                null
            }
        }

        fun createView(
            context: Context,
            scope: CoroutineScope,
            reader: SyncedActivityReader?,
            bottomSpace: Int,
            cacheChanges: Flow<Unit>,
            chooseRules: (ValueCallback<Array<Uri>>) -> Unit,
            exportRules: (String) -> Unit,
        ): View {
            return DashboardWebView(context, scope, reader, bottomSpace, cacheChanges, chooseRules, exportRules)
        }

        fun navigateBack(view: View?, fallback: () -> Unit) {
            (view as? DashboardWebView)?.back(fallback) ?: fallback()
        }

        fun release(view: View?) {
            (view as? DashboardWebView)?.destroy()
        }
    }
}
