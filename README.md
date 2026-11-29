# TimeTracker-Core

TimeTracker 是一个 Android 本地用时应用。打开应用或点「刷新」时，它读取 Android 使用事件，通过 ActivityWatch v0.14.3 的会话重建和 Rust 存储记录区间，再显示本机今日用时。首次使用时，可从首页打开系统设置授予「使用情况访问」。

主界面有「详情」「面板」「设备」三个入口。「详情」按日期查看本机或同步设备，可单选设备或查看跨设备去重汇总。它与「面板」共享「一天的开始」设置（默认 04:00）。「面板」分析已缓存的多端记录，「设备」显示同步结果并提供 WebDAV 设置。

- `:core` 是独立的 Kotlin 模块，定义活动来源、时间区间和查询接口。
- `:mobile` 调用本地 JNI 存储，负责 Android 采集、入库和主界面。「详情」的 [HTML 原型](mobile/preview/details/index.html) 可在浏览器用合成数据打开。
- 查询使用左闭右开区间。返回的活动区间按查询范围裁切，来源标识与上游记录 ID 一起标识记录。

## Windows 调试构建

准备 JDK 17、Android SDK 36 和 NDK 28.2.13676358。在 [ActivityWatch v0.14.3 发布页](https://github.com/ActivityWatch/aw-android/releases/tag/v0.14.3) 下载与设备架构匹配的独立 APK，再用脚本校验并提取 JNI 库。

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\import-timetracker-native.ps1 -Apk .\aw-android-arm64-v8a.apk
.\gradlew.bat :mobile:testStandardDebugUnitTest :mobile:assembleStandardDebug
```

调试包的应用 ID 为 `app.timetracker.android.debug`。生成的 APK 位于 `mobile/build/outputs/apk/standard/debug/mobile-standard-debug.apk`。

## 插件

插件是依赖 `:core` 的独立 Kotlin 模块。实现 `TimeTrackerPlugin`，声明唯一标识、显示名称和支持的 API 版本，并在模块的 `src/main/resources/META-INF/services/app.timetracker.core.TimeTrackerPlugin` 中登记实现类的全名。实现类应有公开的无参构造函数。把模块加入 `:mobile` 的 Gradle 依赖，应用在启动时便会发现它。重复标识和不兼容版本不会出现在插件列表。

当前宿主在用户点击插件时提供本机来源、今日时间范围和只读活动查询，常规插件的执行结果显示为文本。插件与宿主同进程运行，应随应用一起审核和签名。

应用内置[「WebDAV 用时同步」插件](plugins/webdav-sync/README.md)。保存配置后，每次打开应用会自动上传本机记录并拉取各设备记录，也可以在插件中手动同步。分析插件可通过 `PluginContext.syncedActivities` 离线查询已拉取的数据。

Windows 电脑可安装 [aw-timetracker-sync](plugins/aw-timetracker-sync/README.md)，从 ActivityWatch 托盘管理同步，并使用同一坚果云 WebDAV 目录在 Android 面板查看电脑用时。

首页的[「多端用时面板」](plugins/activity-dashboard/README.md)可以离线查看同步设备的使用趋势、应用分类和学习行为。

使用以下命令运行测试并构建包含同步和面板插件的调试版。

```powershell
.\gradlew.bat :core:test :plugins:webdav-sync:testDebugUnitTest :plugins:activity-dashboard:testDebugUnitTest :mobile:testStandardDebugUnitTest :mobile:assembleStandardDebug
```

复用的源码及原生库来自 [ActivityWatch Android](https://github.com/ActivityWatch/aw-android/tree/v0.14.3) 和仓库锁定的 [aw-server-rust](https://github.com/ActivityWatch/aw-server-rust/tree/af70e58d97cde37bb004886cec095c466e97fe6b)。许可见 [LICENSE](LICENSE)。
