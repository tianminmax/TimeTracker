# TimeTracker

TimeTracker 记录 Android 本机的应用用时，也可以把 Windows 上的 ActivityWatch 记录同步到手机。两端使用同一个 WebDAV 目录。Android 保存已拉取的快照，离线时仍可查看。

| 页面 | 可以做什么 |
| --- | --- |
| **详情** | 按日期查看单台设备或全部设备。点小时筛选应用，点应用看起止时间和来源设备。 |
| **面板** | 查看时间流向、学习会话、潜在干扰和作息节律，设置应用分类、统计日起点和夜间窗口。 |
| **设备** | 配置 WebDAV、手动同步并查看最近同步结果。 |

跨设备汇总按时间区间去重。「详情」和「面板」共用统计日起点，默认为 **04:00**。[查看面板的统计口径](plugins/activity-dashboard/README.md)

## 安装和同步

1. **Android**。安装与手机架构匹配的 APK。下文以 ARM64 调试版为例。要采集本机应用用时，在「详情」中开启「使用情况访问」。
2. **Windows**。安装 ActivityWatch 桌面版并运行 aw-qt。解压 `TimeTracker-Windows-Setup.zip`，双击 `Setup-TimeTracker.cmd`。脚本会安装插件、设置自启动并打开同步设置。若提示退出 ActivityWatch，从托盘退出后继续。[Windows 安装与配置说明](plugins/aw-timetracker-sync/README.md)
3. **配置同一个 WebDAV 目录**。Android 打开「设备 → WebDAV 设置」，填写 HTTPS 地址、目录、账号和密码，测试连接后保存。Windows 在同步设置中填写同一个目录，并点击「保存并同步」。[WebDAV 配置和快照说明](plugins/webdav-sync/README.md)
4. **确认电脑已同步**。Windows 托盘显示同步完成后，在 Android「设备」页发起同步，再到「详情」选中电脑，查看同步覆盖内的一天。

## 从源码构建

### Android

准备 JDK 17、Android SDK 36 和 NDK 28.2.13676358。下载与目标设备架构匹配的 ActivityWatch v0.14.3 独立 APK，用仓库脚本校验并提取 JNI 库。下面以 ARM64 为例。[ActivityWatch v0.14.3 发布页](https://github.com/ActivityWatch/aw-android/releases/tag/v0.14.3)

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\import-timetracker-native.ps1 -Apk .\aw-android-arm64-v8a.apk
.\gradlew.bat :core:test :plugins:webdav-sync:testDebugUnitTest :plugins:activity-dashboard:testDebugUnitTest :mobile:testStandardDebugUnitTest :mobile:assembleStandardDebug
```

APK 位于 `mobile/build/outputs/apk/standard/debug/mobile-standard-debug.apk`，应用 ID 为 `app.timetracker.android.debug`。

### Windows 同步插件

构建使用 Windows .NET Framework 4.8。加上 `-Test` 会同时运行本地与回环测试。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\plugins\aw-timetracker-sync\build.ps1 -Test
```

插件位于 `plugins/aw-timetracker-sync/build/aw-timetracker-sync.exe`。构建后可从插件目录双击 `Setup-TimeTracker.cmd`。

## 项目结构

| 模块 | 职责 |
| --- | --- |
| [`:core`](core) | 定义 Kotlin 活动来源、时间区间和插件查询接口。 |
| [`:mobile`](mobile) | 采集 Android 使用事件，通过 ActivityWatch 会话重建和 Rust JNI 入库，并提供主界面。 |
| [`:plugins:webdav-sync`](plugins/webdav-sync) | 上传本机记录，拉取其他设备快照并保存到本地缓存。 |
| [`:plugins:activity-dashboard`](plugins/activity-dashboard) | 基于本地快照计算和展示多端用时。 |
| [`aw-timetracker-sync`](plugins/aw-timetracker-sync) | 读取 Windows ActivityWatch 的窗口和非 AFK 记录，上传同步快照。 |

查询采用左闭右开的时间区间，返回的活动按查询范围裁切。活动记录由来源标识与上游记录 ID 共同标识。分析插件可通过 `PluginContext.syncedActivities` 只读访问同步缓存。

Android 插件实现 `TimeTrackerPlugin`，声明唯一标识、显示名称和支持的 API 版本，并提供公开的无参构造函数。将实现类的全名写入 `src/main/resources/META-INF/services/app.timetracker.core.TimeTrackerPlugin`，再将模块加入 `:mobile` 的 Gradle 依赖。宿主启动时发现插件并校验标识和 API 版本。执行插件时，宿主提供本机来源、今日时间范围和只读查询。插件与宿主同进程运行，随应用一起审核和签名。

「详情」和「面板」的 HTML 可在浏览器用合成数据打开。[详情原型](mobile/preview/details/index.html) · [面板原型](plugins/activity-dashboard/prototype/index.html)

## 上游和许可

项目复用 ActivityWatch Android v0.14.3 及仓库锁定的 `aw-server-rust`。如需检出 Rust 上游源码，在仓库根目录运行 `git submodule update --init --recursive`。[ActivityWatch Android](https://github.com/ActivityWatch/aw-android/tree/v0.14.3) · [锁定的 aw-server-rust 版本](https://github.com/ActivityWatch/aw-server-rust/tree/af70e58d97cde37bb004886cec095c466e97fe6b) · [许可证](LICENSE)
