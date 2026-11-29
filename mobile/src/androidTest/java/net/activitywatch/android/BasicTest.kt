package net.activitywatch.android

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.threeten.bp.Instant

@RunWith(AndroidJUnit4::class)
class BasicTest {
    @Test
    fun bottomNavigationOpensDashboardAndDeviceSettings() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val component = MainActivity::class.java.name
        val monitor = instrumentation.addMonitor(component, null, false)
        val output = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(
                "am start -W -n ${instrumentation.targetContext.packageName}/$component"
            )
        ).bufferedReader().use { it.readText() }
        val activity = checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 8000)) { output }
        fun selectTab(label: Int) {
            var clicked = false
            val readyBy = SystemClock.uptimeMillis() + 6000
            while (!clicked && SystemClock.uptimeMillis() < readyBy) {
                instrumentation.runOnMainSync {
                    val actions = activity.findViewById<LinearLayout>(R.id.main_navigation)
                    clicked = (0 until actions.childCount).map { actions.getChildAt(it) as TextView }
                        .firstOrNull { it.text.toString() == activity.getString(label) }
                        ?.performClick() == true
                }
                if (!clicked) SystemClock.sleep(150)
            }
            assertTrue("Expected navigation item: ${activity.getString(label)}", clicked)
        }
        fun expect(expected: String) {
            val automation = instrumentation.uiAutomation
            val deadline = SystemClock.uptimeMillis() + 6000
            fun contains(node: AccessibilityNodeInfo): Boolean =
                node.text?.contains(expected) == true || (0 until node.childCount).any {
                    node.getChild(it)?.let(::contains) == true
                }
            var displayed = false
            while (!displayed && SystemClock.uptimeMillis() < deadline) {
                displayed = automation.rootInActiveWindow?.let(::contains) == true
                if (!displayed) SystemClock.sleep(150)
            }
            assertTrue("Expected visible text: $expected", displayed)
        }
        fun expectSeamlessBackground() {
            val content = IntArray(2)
            var sampleX = 0
            var sampleY = 0
            var safeLeft = 0
            var safeTop = 0
            instrumentation.runOnMainSync {
                val container = activity.findViewById<View>(R.id.fragment_container)
                val root = container.parent as View
                container.getLocationOnScreen(content)
                val offset = (4 * activity.resources.displayMetrics.density).toInt()
                sampleX = content[0] + container.width / 3
                sampleY = content[1] + offset
                safeLeft = root.paddingLeft
                safeTop = root.paddingTop
            }
            instrumentation.waitForIdleSync()
            val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            val canvas = activity.getColor(R.color.page_canvas)
            try {
                assertEquals("The web page exposes the native page canvas", canvas, screenshot.getPixel(sampleX, sampleY))
                if (safeTop > 0) {
                    assertEquals("The status bar inset uses the same canvas", canvas, screenshot.getPixel(sampleX, content[1] - 2))
                }
                if (content[0] > safeLeft + 8) {
                    assertEquals("The side rail uses the same canvas", canvas, screenshot.getPixel((content[0] + safeLeft) / 2, sampleY))
                }
            } finally {
                screenshot.recycle()
            }
        }
        try {
            selectTab(R.string.nav_dashboard)
            expect("学习与用屏行为分析")
            expectSeamlessBackground()
            selectTab(R.string.nav_today)
            expect("汇总用时")
            expectSeamlessBackground()
            selectTab(R.string.nav_devices)
            expect(activity.getString(R.string.devices_sync_status))
            instrumentation.runOnMainSync {
                activity.findViewById<android.view.View>(R.id.webdav_settings).performClick()
            }
            expect("测试连接")
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            instrumentation.waitForIdleSync()
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun writesAndReadsAnActivityThroughJni() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = RustInterface(context)
        val bucket = "test-${UUID.randomUUID()}"
        val start = Instant.now()
        val data = JSONObject().put("app", "Example").put("package", "test.example")
        store.createBucketHelper(bucket, "currentwindow")
        store.insertEvent(bucket, start, 5.0, data)

        val records = store.getEventsJSON(bucket, limit = 2)
        assertEquals(1, records.length())
        assertEquals(5.0, records.getJSONObject(0).getDouble("duration"), 0.001)
    }
}
