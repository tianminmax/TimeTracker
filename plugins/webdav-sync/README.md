# WebDAV 用时同步

模块 `:plugins:webdav-sync` 通过 `META-INF/services/app.timetracker.core.TimeTrackerPlugin` 注册，随 Android 应用打包。宿主打开插件提供的配置界面，并在 `PluginContext` 中提供 ActivityWatch 只读查询和同步缓存查询。构建环境和 JNI 导入方式见[仓库 README](../../README.md)。

## 配置与同步

1. 在 WebDAV 服务上准备一个可读写的目录。从 TimeTracker 首页打开「WebDAV 用时同步」，填写 HTTPS 服务地址、相对目录、账号和密码。地址也可以直接指向目录，此时相对目录留空。
2. 点「测试连接」验证当前填写的配置，再点「保存配置」。测试会准备本机设备目录，在其中验证设备枚举、JSON 文件新建、覆盖和读取。临时探测文件使用独立名称，正式的 `usage.json` 不受影响。首次测试后，设备目录可能先于第一次上传出现在设备列表中。两台设备指向同一个远端目录。
3. 点「上传本机记录」重新查询上传开始前最近 30×24 小时已入库的本机记录。需要先补采时，先点首页「刷新」。每次成功上传覆盖同一份快照，窗口内的会话修改会随下次上传反映，窗口滑出后相应历史从快照中移除。
4. 点「拉取所有设备」更新本地缓存。每个有效文件整体替换对应设备的旧缓存。单个文件缺失、无效或不兼容时，该设备保留上次成功数据，结果会列出设备 ID 和错误。若设备目录列表请求失败，整次拉取失败，已有缓存仍可查询。

保存配置后，每次打开应用或让应用从后台回到前台，首页补采结束后会自动上传本机记录，再拉取所有设备。未授予使用情况访问权限时跳过上传，仍可拉取。上传失败时仍尝试拉取。若上一轮自动同步仍在运行，则沿用该轮同步。自动同步与手动操作串行执行，首页用时可直接查看。插件窗口会显示最近一轮自动同步的结果。

WebDAV 配置保存在本机应用私有目录，使用 Android Keystore 的 AES-GCM 密钥加密。点「保存配置」后，用相同应用 ID 和签名覆盖安装，配置、已拉取的缓存和同步设备 ID 会保留。请直接安装新版，避免先卸载或清除应用数据。正式版、调试版和研究版的应用 ID 各自独立，需要分别配置。

缓存按服务集合地址和账号隔离。密码变更继续使用同一份缓存。设备第一次测试连接或上传时生成随机 UUID，改名后沿用原设备目录。卸载后重新安装或清除应用数据后会重新生成设备 ID。

服务需支持受信任证书的 HTTPS、Basic 认证、`PROPFIND`（Depth 0/1）、`MKCOL`、`GET`、`PUT`、`MOVE` 和 `DELETE`。服务应对同目录文件的 `MOVE` 覆盖提供原子替换。插件先 `PUT` 到唯一临时文件，再以 `Overwrite: T` 发布至 `usage.json`。连接测试会探测创建和覆盖，部署时还需确认服务的原子替换保证。响应中断时服务器可能已完成替换，可重试上传或拉取确认版本。传输中断后遗留的临时文件不会被读取。插件使用系统证书验证，重定向须改为填写最终 HTTPS 地址。

坚果云官方 WebDAV 主机 `dav.jianguoyun.com` 使用兼容发布流程。每次用 `PUT` 新建带版本号和 SHA-256 的快照 `devices/<deviceId>/usage-<版本号>-<UUID>-<SHA-256>.json`，再读回核对。连接测试验证两次发布、目录枚举和读回。成功后尝试清理更早的版本，保留上一份版本文件和此前已有的 `usage.json`。拉取时按新到旧校验版本文件，只有旧格式文件可用时仍读取 `usage.json`。缓存中已有更新的覆盖时间时，远端旧快照不会替换它。使用同一坚果云目录的各设备需更新插件才能读取新版快照。

## 分析插件接口

`SyncedActivityReader` 声明在 `:core`。通过 `PluginContext.syncedActivities` 取数，仅依赖 `:core` 即可。只使用同步数据的插件可在 `PluginInfo` 中设置 `requiresUsageAccess = false`。

```kotlin
val reader = context.syncedActivities ?: return "宿主未提供同步数据查询"
val recordsByDevice = reader.devices().associateWith { device ->
    reader.read(device.id, context.range)
}
```

`devices()` 返回当前配置下已成功缓存的设备、显示名称和快照覆盖范围。无配置时返回空列表。查询时间范围左闭右开，跨边界的活动按请求范围裁切，未知设备返回空列表。同步数据包含本机已上传且已拉取的快照。并行拉取时，每次读取可见的是该设备的一份完整快照。

## JSON 格式 v1

每台设备使用同一 JSON 格式，编码为 UTF-8，最大 32 MiB。普通 WebDAV 使用 `devices/<deviceId>/usage.json`，坚果云按上述规则给文件加版本号和校验值。

```json
{
  "version": 1,
  "deviceId": "6df27da2-8e76-40e9-86b7-cf327b11e450",
  "displayName": "设备 A",
  "coverageStart": "2026-10-29T13:00:00Z",
  "coverageEnd": "2026-11-28T13:00:00Z",
  "intervals": [
    {
      "start": "2026-11-28T12:30:00Z",
      "end": "2026-11-28T12:45:00Z",
      "streamId": "aw-watcher-android",
      "sourceRecordId": "193",
      "subjectKey": "org.example.reader",
      "label": "阅读器"
    }
  ]
}
```

时间以 UTC ISO 8601 表示。`[coverageStart, coverageEnd)` 是本次向本机存储查询的实际半开窗口，空白时段可能没有采集记录。`intervals` 可为空，每条记录须具有正时长并位于覆盖窗口内。快照的 `deviceId` 必须与所在目录匹配。记录以 `(deviceId, streamId, sourceRecordId)` 标识，其中 `deviceId` 是同步设备 ID，`streamId` 和 `sourceRecordId` 来自原始活动来源。显示名称和应用标识随记录同步。

## 验证

```powershell
.\gradlew.bat :core:test :plugins:webdav-sync:testDebugUnitTest :mobile:testStandardDebugUnitTest :mobile:assembleStandardDebug
```

JVM 协议测试启动一个回环 WebDAV 测试服务，用独立缓存模拟 A、B 两台设备。测试覆盖探测读写、重复拉取、更新 A 的会话与显示名称、PUT 和 MOVE 失败时保留旧快照、B 的文件缺失和无效时保留旧缓存、认证失败、连接中断，以及另一个插件仅通过公开接口分别读取两台设备。

本次构建包含连接测试回归用例，覆盖服务拒绝在 `devices/` 根目录发布、在本机设备目录测试成功，以及新建或覆盖分别返回 HTTP 409 时的提示。Android 真机此前通过 1 项仪器测试，验证 Keystore 加密、配置覆盖及设备 ID 持久化。真实 WebDAV 服务和双真机端到端同步待验证。

坚果云兼容测试使用拒绝所有 `MOVE` 请求的回环服务，验证连接测试、连续发布、读回与清理，以及上传中断或远端最新版本损坏时保留可读快照和较新的本地缓存。

```powershell
.\gradlew.bat :plugins:webdav-sync:connectedDebugAndroidTest
```
