package net.activitywatch.android.timetracker

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import app.timetracker.plugins.dashboard.ActivityDashboardPlugin
import app.timetracker.plugins.webdav.WebDavPlugin
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.activitywatch.android.MainActivity
import net.activitywatch.android.R

class DashboardFragment : Fragment() {
    private var chosenRules: ValueCallback<Array<Uri>>? = null
    private var rulesToExport: String? = null
    private val chooseRules = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        chosenRules?.onReceiveValue(uri?.let { arrayOf(it) })
        chosenRules = null
    }
    private val saveRules = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val draft = rulesToExport
        rulesToExport = null
        if (uri == null || draft == null) return@registerForActivityResult
        val resolver = requireContext().contentResolver
        lifecycleScope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(draft.toByteArray()) }
                }
                "分类规则已导出"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "无法导出分类规则"
            }
            context?.let { Toast.makeText(it, message, Toast.LENGTH_SHORT).show() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rulesToExport = savedInstanceState?.getString("rules-to-export")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("rules-to-export", rulesToExport)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val host = requireActivity() as MainActivity
        return ActivityDashboardPlugin.createView(
            requireContext(),
            viewLifecycleOwner.lifecycleScope,
            host.pluginContext().syncedActivities,
            resources.getDimensionPixelSize(R.dimen.page_bottom_space),
            WebDavPlugin.syncStatus.map { it.completed }.distinctUntilChanged().drop(1).map { Unit },
            { callback ->
                chosenRules?.onReceiveValue(null)
                chosenRules = callback
                chooseRules.launch(arrayOf("application/json", "text/plain"))
            },
            { rules ->
                rulesToExport = rules
                saveRules.launch("timetracker-rules.json")
            },
        )
    }

    fun navigateBack(fallback: () -> Unit) = ActivityDashboardPlugin.navigateBack(view, fallback)

    override fun onDestroyView() {
        chosenRules?.onReceiveValue(null)
        chosenRules = null
        val dashboard = view
        (dashboard?.parent as? ViewGroup)?.removeView(dashboard)
        ActivityDashboardPlugin.release(dashboard)
        super.onDestroyView()
    }
}
