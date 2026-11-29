package net.activitywatch.android.timetracker

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.timetracker.core.LoadedPlugin
import app.timetracker.plugins.dashboard.ActivityDashboardPlugin
import app.timetracker.plugins.webdav.WebDavPlugin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.activitywatch.android.AWApplication
import net.activitywatch.android.MainActivity
import net.activitywatch.android.R
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZonedDateTime

class TodayUsageFragment : Fragment() {
    private var plugins = emptyList<LoadedPlugin>()
    private var pluginRun: Job? = null
    private var detailsRead: Job? = null
    private var selectedDate: LocalDate? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedDate = savedInstanceState?.getString("details-date")?.let(LocalDate::parse)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("details-date", selectedDate?.toString())
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        TodayWebView(requireContext(), resources.getDimensionPixelSize(R.dimen.page_bottom_space), ::handleAction)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val panel = view as TodayWebView
        val host = requireActivity() as MainActivity
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                host.localUsage.combine(WebDavPlugin.syncStatus.map { it.completed }.distinctUntilChanged()) { _, _ -> Unit }
                    .collect { loadDetails(host) }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val application = host.application as AWApplication
            plugins = withContext(Dispatchers.IO) { application.plugins }
                .filterNot { it.info.id == ActivityDashboardPlugin.ID || it.info.id == WebDavPlugin.ID }
            val payload = JSONArray(plugins.map { plugin ->
                JSONObject().put("id", plugin.info.id).put("title", plugin.info.title)
            })
            panel.updatePlugins(payload.toString().toByteArray())
        }
    }

    override fun onResume() {
        super.onResume()
        val host = requireActivity() as MainActivity
        host.refreshWhenUsageDayChanges()
        loadDetails(host)
    }

    fun navigateBack(fallback: () -> Unit) = (view as? TodayWebView)?.back(fallback) ?: fallback()

    override fun onDestroyView() {
        detailsRead?.cancel()
        val panel = view as? TodayWebView
        (panel?.parent as? ViewGroup)?.removeView(panel)
        panel?.destroy()
        super.onDestroyView()
    }

    private fun handleAction(uri: Uri) {
        val host = activity as? MainActivity ?: return
        when (uri.path) {
            "/today/refresh" -> {
                host.refreshLocalUsage()
                loadDetails(host)
            }
            "/today/date" -> {
                selectedDate = uri.getQueryParameter("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                loadDetails(host)
            }
            "/today/permissions" -> {
                if (hasUsageAccess(host)) host.refreshLocalUsage()
                else startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
            "/today/day-start" -> uri.getQueryParameter("time")?.let { value ->
                if (ActivityDashboardPlugin.updateDayStart(host, value)) {
                    host.refreshLocalUsage()
                    loadDetails(host)
                }
            }
            "/today/plugin" -> plugins.firstOrNull { it.info.id == uri.getQueryParameter("id") }?.let { runPlugin(it, host) }
        }
    }

    private fun loadDetails(host: MainActivity) {
        val panel = view as? TodayWebView ?: return
        val date = selectedDate
        val now = ZonedDateTime.now()
        val state = host.localUsage.value
        val start = ActivityDashboardPlugin.dayStart(host)
        val context = host.pluginContext(now)
        detailsRead?.cancel()
        detailsRead = viewLifecycleOwner.lifecycleScope.launch {
            val payload = try {
                withContext(Dispatchers.IO) {
                    detailsPayload(date, start, now, context, WebDavPlugin.storedDeviceId(host), state)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("UsageDetails", "Could not load device usage", failure)
                JSONObject().put("state", "error").put("date", date?.toString())
            }
            panel.updateUsage(payload.toString().toByteArray())
        }
    }

    private fun runPlugin(plugin: LoadedPlugin, host: MainActivity) {
        if (pluginRun?.isActive == true) return
        if (plugin.info.requiresUsageAccess && !hasUsageAccess(host)) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            return
        }
        pluginRun = viewLifecycleOwner.lifecycleScope.launch {
            val message = try {
                val context = host.pluginContext()
                withContext(Dispatchers.IO) { plugin.run(context) }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Log.w("TimeTrackerPlugins", "Plugin failed: ${plugin.info.id}", failure)
                getString(R.string.plugin_run_error)
            } catch (failure: LinkageError) {
                Log.w("TimeTrackerPlugins", "Plugin could not be linked: ${plugin.info.id}", failure)
                getString(R.string.plugin_run_error)
            }
            if (isResumed) AlertDialog.Builder(host).setTitle(plugin.info.title).setMessage(message)
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }
}
