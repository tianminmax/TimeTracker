package app.timetracker.plugins.webdav

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import app.timetracker.core.ActivityRange
import app.timetracker.core.PLUGIN_API_VERSION
import app.timetracker.core.PluginContext
import app.timetracker.core.PluginInfo
import app.timetracker.core.SyncedActivityReader
import app.timetracker.core.TimeTrackerPlugin
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class WebDavPlugin : TimeTrackerPlugin {
    override val info = PluginInfo(ID, "WebDAV 用时同步", PLUGIN_API_VERSION, requiresUsageAccess = false)

    override suspend fun run(context: PluginContext): String =
        "已缓存设备数：${context.syncedActivities?.devices()?.size ?: 0}"

    data class SyncStatus(val running: Boolean = false, val completed: Instant? = null, val message: String? = null)

    companion object {
        const val ID = "webdav-sync"
        private val operation = Mutex()
        private val mutableSyncStatus = MutableStateFlow(SyncStatus())
        val syncStatus = mutableSyncStatus.asStateFlow()

        suspend fun syncOnOpen(context: Context, localActivity: PluginContext?) {
            synchronize(context, localActivity, automatic = true)
        }

        suspend fun synchronize(
            context: Context,
            localActivity: PluginContext?,
            automatic: Boolean = false,
        ) = withContext(Dispatchers.IO) {
            operation.withLock {
                val previous = mutableSyncStatus.value
                try {
                    val local = LocalSettings(context)
                    val settings = local.load()
                    if (settings == null) {
                        if (!automatic) mutableSyncStatus.value = SyncStatus(message = "请先保存 WebDAV 设置。")
                        return@withLock
                    }
                    mutableSyncStatus.value = previous.copy(running = true)
                    val sync = createSync(local, settings)
                    val result = sync.uploadThenPull {
                        localActivity?.let { sync.upload(it, local.deviceId(), deviceName(context)) }
                    }
                    val upload = result.upload.fold(
                        { if (it == null) "未取得使用情况访问权限，已跳过上传。" else "已上传 ${it.intervals.size} 条本机记录。" },
                        { "上传失败。${autoError(it)}" },
                    )
                    val pull = result.pull.fold(::formatPull, { "拉取失败，原有缓存已保留。\n${autoError(it)}" })
                    mutableSyncStatus.value = SyncStatus(completed = Instant.now(), message = "$upload\n$pull")
                } catch (failure: CancellationException) {
                    mutableSyncStatus.value = previous
                    throw failure
                } catch (failure: Exception) {
                    mutableSyncStatus.value = SyncStatus(completed = Instant.now(), message = "同步失败。\n${autoError(failure)}")
                }
            }
        }

        private fun createSync(local: LocalSettings, settings: DavSettings) =
            Sync(WebDavClient(settings.collection(), settings), local.cache(settings))

        private fun deviceName(context: Context): String =
            Settings.Global.getString(context.contentResolver, "device_name")
                ?.takeIf(String::isNotBlank) ?: Build.MODEL

        private fun autoError(failure: Throwable): String = when (failure) {
            is SyncFailure -> failure.message.orEmpty()
            is IOException -> "无法访问插件的本地存储。"
            else -> "WebDAV 操作失败。"
        }

        private fun formatPull(result: PullResult): String = buildString {
            append("拉取成功 ${result.saved} 台，失败 ${result.failures.size} 台。")
            result.failures.forEach { (id, error) -> append("\n$id：$error") }
        }

        fun storedDeviceId(context: Context): String? = LocalSettings(context).storedDeviceId()

        fun syncedActivities(context: Context): SyncedActivityReader {
            val local = LocalSettings(context)
            return object : SyncedActivityReader {
                override suspend fun devices() = cache()?.devices().orEmpty()

                override suspend fun read(deviceId: String, range: ActivityRange) =
                    cache()?.read(deviceId, range).orEmpty()

                private suspend fun cache(): SnapshotCache? = withContext(Dispatchers.IO) {
                    local.load()?.let(local::cache)
                }
            }
        }

        fun show(context: Context, scope: CoroutineScope, pluginContext: PluginContext, onClosed: () -> Unit = {}) {
            val local = LocalSettings(context)
            val content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val padding = (20 * resources.displayMetrics.density).toInt()
                setPadding(padding, 0, padding, padding)
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
            fun field(label: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(context).apply {
                hint = label
                inputType = type
                setSingleLine()
                isSaveEnabled = false
                content.addView(this)
            }
            val address = field("HTTPS 服务地址", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            val directory = field("远端目录（留空使用服务地址所在目录）")
            val account = field("账号")
            val password = field("密码", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
                transformationMethod = PasswordTransformationMethod.getInstance()
            }
            val status = TextView(context).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                setTextIsSelectable(true)
                content.addView(this)
            }
            val dialog = AlertDialog.Builder(context)
                .setTitle("WebDAV 用时同步")
                .setView(ScrollView(context).apply { addView(content) })
                .setNegativeButton("关闭", null)
                .create()
            var job: Job? = null
            val controls = mutableListOf<View>(address, directory, account, password)
            val instructions = "打开应用时会用已保存的设置自动同步。上传覆盖最近 30 天已入库的本机记录。"
            var saved: DavSettings? = null
            var loaded: DavSettings? = null

            fun runTask(working: String, task: suspend () -> String, completed: (String) -> Unit = {}) {
                controls.forEach { it.isEnabled = false }
                status.text = working
                job = scope.launch {
                    try {
                        val message = withContext(Dispatchers.IO) { operation.withLock { task() } }
                        completed(message)
                        status.text = message
                    } catch (failure: CancellationException) {
                        if (dialog.isShowing) dialog.dismiss()
                        throw failure
                    } catch (failure: SyncFailure) {
                        status.text = failure.message
                    } catch (_: IOException) {
                        status.text = "无法访问插件的本地存储。"
                    } catch (_: Exception) {
                        status.text = "WebDAV 操作失败。"
                    } finally {
                        controls.forEach { it.isEnabled = true }
                    }
                }
            }

            fun input(): DavSettings {
                val secret = password.text.toString()
                val previous = saved
                val candidate = DavSettings(address.text.toString().trim(), directory.text.toString().trim(),
                    account.text.toString().trim(), secret.ifEmpty { previous?.password.orEmpty() })
                if (secret.isEmpty() && (previous == null || candidate.username != previous.username ||
                        candidate.collection() != previous.collection())
                ) throw SyncFailure("请输入该服务和账号的密码。")
                return candidate
            }

            fun button(label: String, click: () -> Unit) {
                val button = Button(context).apply {
                    text = label
                    isAllCaps = false
                    setOnClickListener {
                        try {
                            click()
                        } catch (failure: SyncFailure) {
                            status.text = failure.message
                        }
                    }
                }
                controls += button
                content.addView(button)
            }
            fun sync(): Sync {
                val settings = local.load() ?: throw SyncFailure("请先保存 WebDAV 设置。")
                return createSync(local, settings)
            }

            button("测试连接") {
                val settings = input()
                runTask("正在测试快照发布和读回…", {
                    WebDavClient(settings.collection(), settings).testConnection(local.deviceId())
                    "连接成功。已验证设备目录枚举、快照发布和读取。"
                })
            }
            button("保存配置") {
                val settings = input()
                runTask("正在保存…", {
                    local.save(settings)
                    mutableSyncStatus.value = SyncStatus()
                    "设置已保存。\n$instructions"
                }, {
                    saved = settings
                    password.text.clear()
                    password.hint = "密码（留空沿用已保存的密码）"
                })
            }
            button("上传本机记录") {
                runTask("正在上传…", {
                    val snapshot = sync().upload(pluginContext, local.deviceId(), deviceName(context))
                    "已上传 ${snapshot.intervals.size} 条记录。\n" +
                        "${snapshot.device.coverage.start} 至 ${snapshot.device.coverage.end}（UTC）"
                })
            }
            button("拉取所有设备") {
                runTask("正在拉取…", {
                    val result = try {
                        sync().pull()
                    } catch (failure: SyncFailure) {
                        throw SyncFailure("拉取成功 0 台，失败台数未知。无法枚举设备，原有缓存已保留。\n${failure.message}")
                    }
                    formatPull(result)
                })
            }
            val dismissOnDestroy = scope.launch {
                try {
                    awaitCancellation()
                } finally {
                    dialog.dismiss()
                }
            }
            dialog.setOnDismissListener {
                dismissOnDestroy.cancel()
                job?.cancel()
                password.text.clear()
                onClosed()
            }
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.show()
            runTask("正在读取设置…", {
                loaded = local.load()
                syncStatus.value.message?.let { "$instructions\n\n$it" } ?: instructions
            }, {
                saved = loaded
                saved?.let {
                    address.setText(it.address)
                    directory.setText(it.directory)
                    account.setText(it.username)
                    password.hint = "密码（留空沿用已保存的密码）"
                }
            })
        }
    }
}
