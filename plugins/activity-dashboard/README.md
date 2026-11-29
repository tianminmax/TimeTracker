# 多端用时面板

从 TimeTracker 底部导航打开「面板」。Android 和浏览器原型使用同一份 [HTML 页面](prototype/index.html)。浏览器直接打开时使用合成数据。Android 从 APK 加载这份页面，显示本机同步缓存。

## Android 接入

- 模块 `:plugins:activity-dashboard` 通过 `META-INF/services/app.timetracker.core.TimeTrackerPlugin` 注册。宿主传入 `PluginContext.syncedActivities`。插件读取各设备的覆盖范围和活动区间，无需使用情况访问权限。同步完成后，面板重新读取本地快照。WebDAV 配置和同步仍在「设备」页处理。
- 页面和缓存数据由 WebView 的本地资源拦截提供。应用分类按稳定应用标识保存。首次打开新版面板时载入旧版的手动分类和指定手机，也沿用原有常见应用预设。
- 分类规则、设备筛选、时间口径和判定阈值保存于当前应用的 WebView。Android 通过系统文件选择器导入或导出分类规则 JSON。

## 筛选与统计

- 默认显示「最近7天」，另有「最近一个月」和「自定义」。快捷范围以所选设备最新的覆盖统计日为终点。「一天的开始」默认为 04:00，分界前的活动归上一统计日，跨分界的区间分段计算。Android 使用系统时区。
- 跨设备同时活动的时段在总用时中只计一次。不同分类同时出现的时段归为「混合活动」。应用排行对每个应用独立去重。设备分布图将多设备同时活动的部分列为「多端同时」。
- 「专注与干扰」显示达标学习会话、潜在干扰和设备碎片化。合并会话的间隔不计入实际学习。潜在干扰以去重的非手机学习会话为参照，分别显示窗口内手机娱乐和实际重叠时长。对比图的分母是实际学习时长与窗口内手机娱乐时长之和。
- 「作息节律」显示 24 小时节律、每日夜间用屏占比和夜间应用排行。「夜间窗口」默认为 23:00–05:00，可在「设置」中更改。

## 验证

```powershell
.\gradlew.bat :core:test :plugins:webdav-sync:testDebugUnitTest :plugins:activity-dashboard:testDebugUnitTest :mobile:testStandardDebugUnitTest :mobile:assembleStandardDebug
.\gradlew.bat :plugins:activity-dashboard:connectedDebugAndroidTest
```

Android 面板的仪器用例把合成同步记录送入实际 WebView，验证 360 dp 面板、分类预设、跨午夜夜间排行、手机选择与同步刷新。宿主首页入口和 JNI 可通过 `:mobile:connectedResearchDebugAndroidTest` 验证。
