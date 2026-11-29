package app.timetracker.plugins.dashboard

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.timetracker.core.ActivityInterval
import app.timetracker.core.ActivityRange
import app.timetracker.core.ActivitySource
import app.timetracker.core.SyncedActivityReader
import app.timetracker.core.SyncedDevice
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

class DashboardTestActivity : AppCompatActivity()

@RunWith(AndroidJUnit4::class)
class DashboardUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val date = LocalDate.of(2026, 1, 4)
    private val zone = ZoneId.systemDefault()
    private val midnight = date.atStartOfDay(zone).toInstant()
    private val start = date.atTime(4, 0).atZone(zone).toInstant()
    private val end = date.plusDays(1).atTime(4, 0).atZone(zone).toInstant()
    private val desktop = SyncedDevice("fixture-desktop", "合成电脑", ActivityRange(start, end))
    private val phone = SyncedDevice("fixture-phone", "合成手机", ActivityRange(start, end))
    @Volatile private var records = listOf(
        record(desktop, "1", "com.duolingo", "合成学习应用", 600, 605),
        record(desktop, "2", "com.duolingo", "合成学习应用", 608, 615),
        record(phone, "3", "tv.danmaku.bili", "合成娱乐应用", 604, 610),
        record(phone, "4", "tv.danmaku.bili", "合成娱乐应用", 1450, 1460),
    )
    private val cacheChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val reader = object : SyncedActivityReader {
        override suspend fun devices() = listOf(desktop, phone)
        override suspend fun read(deviceId: String, range: ActivityRange) =
            records.filter { it.source.deviceId == deviceId }
    }

    @Test
    fun opensSharedDashboardWithRealCacheContractAt360Dp() {
        val activity = launchActivity()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var panel: WebView
        try {
            instrumentation.runOnMainSync {
                val frame = FrameLayout(activity)
                panel = ActivityDashboardPlugin.createView(activity, scope, reader, 0, cacheChanges, {}, {}) as WebView
                val width = (360 * activity.resources.displayMetrics.density).roundToInt()
                frame.addView(panel, FrameLayout.LayoutParams(width, MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
                activity.setContentView(frame)
                assertEquals(width, panel.layoutParams.width)
            }
            await(panel, "document.querySelectorAll('.kpi-card').length === 5 && document.getElementById('demoBadge').hidden")
            await(panel, "document.documentElement.scrollWidth <= document.documentElement.clientWidth")
            await(panel, "document.querySelector('#nightApps .app-head b')?.textContent === '10 分钟'")
            eval(panel, """document.getElementById('btnSettings').click();
                document.getElementById('phone').value = 'fixture-phone';
                document.getElementById('phone').dispatchEvent(new Event('change'));
                window.TimeTrackerDashboard.back();""")
            await(panel, "document.querySelectorAll('.session-day-card').length === 1")
            await(panel, "document.querySelector('.session-pill-hit').textContent.includes('实际重叠 3 分钟')")
            eval(panel, """document.querySelector('[data-tab="rhythm"]').click()""")
            await(panel, "document.getElementById('tab-rhythm').classList.contains('active')")
            await(panel, "document.querySelector('.rhythm-col').title.startsWith('04:00')")
            records = records.dropLast(1)
            assertTrue(cacheChanges.tryEmit(Unit))
            await(panel, "document.getElementById('nightApps').textContent.includes('没有夜间应用记录')")
        } finally {
            instrumentation.runOnMainSync {
                scope.cancel()
                (panel.parent as? FrameLayout)?.removeView(panel)
                ActivityDashboardPlugin.release(panel)
                activity.finish()
            }
        }
    }

    private fun launchActivity(): DashboardTestActivity {
        val component = DashboardTestActivity::class.java.name
        val monitor = instrumentation.addMonitor(component, null, false)
        val output = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("am start -W -n ${instrumentation.targetContext.packageName}/$component")
        ).bufferedReader().use { it.readText() }
        return checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 8000)) { output } as DashboardTestActivity
    }

    private fun record(device: SyncedDevice, id: String, key: String, label: String, from: Long, to: Long) =
        ActivityInterval(ActivitySource(device.id, "foreground"), id, key, label,
            midnight.plusSeconds(from * 60), midnight.plusSeconds(to * 60))

    private fun eval(panel: WebView, expression: String): String? {
        val finished = CountDownLatch(1)
        var result: String? = null
        instrumentation.runOnMainSync {
            panel.evaluateJavascript(expression) { value -> result = value; finished.countDown() }
        }
        assertTrue("WebView did not respond", finished.await(4, TimeUnit.SECONDS))
        return result
    }

    private fun await(panel: WebView, condition: String) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (eval(panel, condition) == "true") return
            SystemClock.sleep(150)
        }
        error("WebView did not satisfy: $condition")
    }
}
