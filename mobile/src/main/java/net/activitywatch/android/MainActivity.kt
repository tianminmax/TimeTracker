package net.activitywatch.android

import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.PluginContext
import app.timetracker.plugins.dashboard.ActivityDashboardPlugin
import app.timetracker.plugins.webdav.WebDavPlugin
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.activitywatch.android.timetracker.ActivityWatchReader
import net.activitywatch.android.timetracker.DashboardFragment
import net.activitywatch.android.timetracker.DevicesFragment
import net.activitywatch.android.timetracker.TodayUsageFragment
import net.activitywatch.android.timetracker.UsageDay
import net.activitywatch.android.timetracker.hasUsageAccess
import net.activitywatch.android.watcher.SessionEventWatcher

class MainActivity : AppCompatActivity(R.layout.activity_main) {
    private enum class Page(val label: Int, val icon: Int) {
        TODAY(R.string.nav_today, R.drawable.nav_today),
        DASHBOARD(R.string.nav_dashboard, R.drawable.nav_dashboard),
        DEVICES(R.string.nav_devices, R.drawable.nav_devices),
    }

    private lateinit var selected: Page
    private val navigation = mutableMapOf<Page, TextView>()
    private val reader by lazy { ActivityWatchReader(this) }
    private val collector by lazy { SessionEventWatcher(applicationContext) }
    private val syncedReader by lazy { WebDavPlugin.syncedActivities(applicationContext) }
    private var refreshJob: Job? = null
    private val mutableUsage = MutableStateFlow<LocalUsageState>(LocalUsageState.Loading)
    internal val localUsage = mutableUsage.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySafeWindowInsets()
        buildNavigation()
        val initial = Page.entries.find { it.name == savedInstanceState?.getString("page") } ?: Page.TODAY
        select(initial)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val active = supportFragmentManager.findFragmentByTag(selected.name)
                when {
                    active is DashboardFragment -> active.navigateBack { select(Page.TODAY) }
                    selected != Page.TODAY -> select(Page.TODAY)
                    active is TodayUsageFragment -> active.navigateBack { backAtRoot() }
                    else -> backAtRoot()
                }
            }

            private fun backAtRoot() {
                isEnabled = false
                try {
                    onBackPressedDispatcher.onBackPressed()
                } finally {
                    isEnabled = true
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", selected.name)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        val refresh = refreshLocalUsage()
        val local = if (hasUsageAccess(this)) pluginContext() else null
        (application as AWApplication).syncOnOpen(refresh, local)
    }

    internal fun pluginContext(now: ZonedDateTime = ZonedDateTime.now()): PluginContext {
        val end = now.toInstant()
        val start = now.toLocalDate().atStartOfDay(now.zone).toInstant()
        return PluginContext(
            reader, reader.localSource, ActivityRange(minOf(start, end.minusNanos(1)), end),
            syncedReader,
        )
    }

    internal fun refreshLocalUsage(): Job? {
        refreshJob?.takeIf { it.isActive }?.let { return it }
        if (!hasUsageAccess(this)) {
            mutableUsage.value = LocalUsageState.PermissionRequired
            return null
        }
        return lifecycleScope.launch {
            mutableUsage.value = LocalUsageState.Loading
            try {
                collector.sendSessionEventsSuspend()
                while (true) {
                    val now = ZonedDateTime.now()
                    val startTime = ActivityDashboardPlugin.dayStart(this@MainActivity)
                    val day = UsageDay.containing(now, startTime)
                    val records = if (now.isAfter(day.start)) reader.read(reader.localSource, day.range(now)) else emptyList()
                    if (startTime == ActivityDashboardPlugin.dayStart(this@MainActivity)) {
                        mutableUsage.value = LocalUsageState.Ready(now, day, records)
                        break
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                android.util.Log.w("TodayUsage", "Could not load activity intervals", failure)
                mutableUsage.value = LocalUsageState.Failed
            } catch (failure: UnsatisfiedLinkError) {
                android.util.Log.e("TodayUsage", "Could not load the native datastore", failure)
                mutableUsage.value = LocalUsageState.Failed
            }
        }.also { refreshJob = it }
    }

    internal fun refreshWhenUsageDayChanges() {
        val current = mutableUsage.value as? LocalUsageState.Ready ?: return
        val expected = UsageDay.containing(ZonedDateTime.now(), ActivityDashboardPlugin.dayStart(this))
        if (current.day != expected) refreshLocalUsage()
    }

    private fun buildNavigation() {
        val dock = findViewById<LinearLayout>(R.id.main_navigation)
        val wide = resources.getBoolean(R.bool.use_side_navigation)
        val container = findViewById<android.view.View>(R.id.fragment_container)
        if (wide) {
            (container.layoutParams as FrameLayout.LayoutParams).also {
                it.marginStart = dp(112)
                container.layoutParams = it
            }
        }
        dock.orientation = if (wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        dock.layoutParams = FrameLayout.LayoutParams(
            if (wide) dp(88) else FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            if (wide) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.BOTTOM,
        ).apply {
            marginStart = dp(if (wide) 16 else 20)
            if (!wide) {
                marginEnd = dp(20)
                bottomMargin = dp(12)
            }
        }
        val colors = AppCompatResources.getColorStateList(this, R.color.nav_label)
        Page.entries.forEach { page ->
            val icon = DrawableCompat.wrap(requireNotNull(AppCompatResources.getDrawable(this, page.icon))).mutate()
            DrawableCompat.setTintList(icon, colors)
            val button = TextView(this).apply {
                text = getString(page.label)
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(colors)
                setBackgroundResource(R.drawable.nav_selection)
                setCompoundDrawablesRelativeWithIntrinsicBounds(null, icon, null, null)
                compoundDrawablePadding = dp(2)
                setPadding(dp(4), dp(5), dp(4), dp(5))
                minHeight = dp(58)
                maxLines = 1
                isFocusable = true
                setOnClickListener { select(page) }
            }
            dock.addView(button, if (wide) {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            } else {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            navigation[page] = button
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun select(page: Page) {
        val manager = supportFragmentManager
        if (manager.isStateSaved) return
        val target = manager.findFragmentByTag(page.name) ?: when (page) {
            Page.TODAY -> TodayUsageFragment()
            Page.DASHBOARD -> DashboardFragment()
            Page.DEVICES -> DevicesFragment()
        }
        val transaction = manager.beginTransaction().setReorderingAllowed(true)
        Page.entries.mapNotNull { manager.findFragmentByTag(it.name) }
            .filter { it != target }.forEach {
                transaction.hide(it).setMaxLifecycle(it, Lifecycle.State.STARTED)
            }
        if (target.isAdded) transaction.show(target)
        else transaction.add(R.id.fragment_container, target, page.name)
        transaction.setMaxLifecycle(target, Lifecycle.State.RESUMED)
        transaction.commitNow()
        selected = page
        navigation.forEach { (key, view) -> view.isSelected = key == page }
    }
}

internal sealed interface LocalUsageState {
    data object Loading : LocalUsageState
    data object PermissionRequired : LocalUsageState
    data object Failed : LocalUsageState
    data class Ready(val updated: ZonedDateTime, val day: UsageDay, val activities: List<ActivityInterval>) : LocalUsageState
}
