package net.activitywatch.android.timetracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient

@SuppressLint("SetJavaScriptEnabled")
internal class TodayWebView(
    context: Context,
    bottomSpace: Int,
    private val action: (Uri) -> Unit,
) : WebView(context) {
    @Volatile private var usage = """{"state":"loading"}""".toByteArray()
    @Volatile private var plugins = "[]".toByteArray()
    private var ready = false

    init {
        setBackgroundColor(Color.TRANSPARENT)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        val inset = (bottomSpace / resources.displayMetrics.density).toInt()
        overScrollMode = View.OVER_SCROLL_NEVER
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val url = request.url
                if (request.method == "GET" && url.isLocalOrigin()) when (url.path) {
                    "/today/index.html" -> return WebResourceResponse(
                        "text/html", "UTF-8", 200, "OK",
                        mapOf("Content-Security-Policy" to
                            "default-src 'none'; connect-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; base-uri 'none'"),
                        context.assets.open("details/index.html"),
                    )
                    "/today/usage.json" -> return json(usage)
                    "/today/plugins.json" -> return json(plugins)
                }
                return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), byteArrayOf().inputStream())
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (request.isForMainFrame && url.isLocalOrigin() && url.path in ACTIONS) action(url)
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url != PAGE) return
                ready = true
                evaluateJavascript("document.documentElement.style.setProperty('--host-bottom', '${inset}px')", null)
                evaluateJavascript("window.TimeTrackerDetails?.publishDayStart()", null)
                refreshPage()
            }
        }
        loadUrl(PAGE)
    }

    fun updateUsage(payload: ByteArray) {
        usage = payload
        refreshPage()
    }

    fun updatePlugins(payload: ByteArray) {
        plugins = payload
        refreshPage()
    }

    private fun refreshPage() {
        if (ready) evaluateJavascript("window.TimeTrackerDetails?.refresh()", null)
    }

    fun back(fallback: () -> Unit) {
        if (!ready) fallback()
        else evaluateJavascript("window.TimeTrackerDetails?.back()") { if (ready && it != "true") fallback() }
    }

    override fun destroy() {
        ready = false
        stopLoading()
        super.destroy()
    }

    private fun Uri.isLocalOrigin() = scheme == "https" && host == HOST && port == -1

    private fun json(payload: ByteArray) = WebResourceResponse(
        "application/json", "UTF-8", 200, "OK", mapOf("Cache-Control" to "no-store"), payload.inputStream(),
    )

    private companion object {
        const val HOST = "dashboard.timetracker.invalid"
        const val PAGE = "https://$HOST/today/index.html"
        val ACTIONS = setOf("/today/refresh", "/today/permissions", "/today/plugin", "/today/day-start", "/today/date")
    }
}
