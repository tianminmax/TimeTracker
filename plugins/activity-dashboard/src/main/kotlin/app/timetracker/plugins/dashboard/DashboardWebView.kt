package app.timetracker.plugins.dashboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.timetracker.core.SyncedActivityReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Serves the bundled page and cache at a private, intercepted origin. */
@SuppressLint("SetJavaScriptEnabled")
internal class DashboardWebView(
    context: Context,
    scope: CoroutineScope,
    reader: SyncedActivityReader?,
    bottomSpace: Int,
    cacheChanges: Flow<Unit>,
    private val chooseRules: (ValueCallback<Array<Uri>>) -> Unit,
    private val exportRules: (String) -> Unit,
) : WebView(context) {
    @Volatile private var payload = """{"status":"loading"}""".toByteArray()
    private val collector: Job
    private var ready = false

    init {
        setBackgroundColor(Color.TRANSPARENT)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = true // Selected JSON files are read through the system file picker.
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        val inset = (bottomSpace / resources.displayMetrics.density).toInt()
        overScrollMode = View.OVER_SCROLL_NEVER
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (request.isForMainFrame && url.isDashboardOrigin() && url.path == "/export") {
                    url.getQueryParameter("rules")?.takeIf { it.length <= 128_000 }?.let(exportRules)
                }
                if (request.isForMainFrame && url.isDashboardOrigin() && url.path == "/day-start") {
                    url.getQueryParameter("time")?.let { ActivityDashboardPlugin.updateDayStart(context, it) }
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val url = request.url
                if (request.method == "GET" && url.isDashboardOrigin()) {
                    when (url.path) {
                        "/index.html" -> return WebResourceResponse(
                            "text/html", "UTF-8", 200, "OK",
                            mapOf("Content-Security-Policy" to
                                "default-src 'none'; connect-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'"),
                            context.assets.open("index.html"),
                        )
                        "/cache.json" -> return WebResourceResponse(
                            "application/json", "UTF-8", 200, "OK", mapOf("Cache-Control" to "no-store"),
                            payload.inputStream(),
                        )
                    }
                }
                return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), byteArrayOf().inputStream())
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!Uri.parse(url).isDashboardOrigin()) return
                ready = true
                evaluateJavascript("document.documentElement.style.setProperty('--host-bottom', '${inset}px')", null)
                evaluateJavascript("window.TimeTrackerDashboard?.publishDayStart()", null)
                refreshPage()
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean {
                chooseRules(filePathCallback)
                return true
            }
        }
        val preferences = context.getSharedPreferences("activity-dashboard", Context.MODE_PRIVATE)
        collector = scope.launch {
            suspend fun load() {
                payload = try {
                    withContext(Dispatchers.IO) { dashboardCachePayload(reader, preferences).toByteArray() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    """{"status":"error"}""".toByteArray()
                }
                refreshPage()
            }
            cacheChanges.onStart { emit(Unit) }.collect { load() }
        }
        loadUrl("https://$HOST/index.html")
    }

    private fun refreshPage() {
        if (ready) evaluateJavascript("window.TimeTrackerDashboard?.refresh()", null)
    }

    fun back(fallback: () -> Unit) {
        if (!ready) fallback()
        else evaluateJavascript("window.TimeTrackerDashboard?.back()") { if (it != "true") fallback() }
    }

    override fun destroy() {
        ready = false
        collector.cancel()
        stopLoading()
        super.destroy()
    }

    private fun Uri.isDashboardOrigin() = scheme == "https" && host == HOST && port == -1

    private companion object {
        const val HOST = "dashboard.timetracker.invalid"
    }
}
