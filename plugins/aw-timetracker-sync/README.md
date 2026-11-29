# aw-timetracker-sync（Windows）

本机确认运行 ActivityWatch v0.14.3 的经典桌面宿主 aw-qt，安装于 D:\ActivityWatch，实际 API 为 http://127.0.0.1:5600。此模块针对 Windows aw-qt，使用 Windows .NET Framework 4.8。aw-qt 从安装目录发现 aw-*.exe，并直接管理进程。参见 [ActivityWatch v0.14.3 发布说明](https://github.com/orgs/ActivityWatch/discussions/1561)、[aw-qt 模块管理源码](https://github.com/ActivityWatch/aw-qt/blob/master/aw_qt/manager.py)和[配置目录文档](https://docs.activitywatch.net/en/latest/directories.html)。

## 安装与启用

### 一键配置

将 `Setup-TimeTracker.cmd`、`Setup-TimeTracker.ps1` 和 `aw-timetracker-sync.exe` 放在同一目录，双击 `Setup-TimeTracker.cmd`。脚本查找 ActivityWatch 安装目录，安装插件并追加自启动项。已有配置需要更新时，按提示从托盘退出 ActivityWatch。脚本会为改动的文件留一份备份，然后启动 ActivityWatch 并打开同步设置。

在设置窗口填写 WebDAV 地址、账号和应用密码，点击「保存并同步」。凭据由 Windows DPAPI 在本机保存。可通过 `-ActivityWatchDirectory` 和 `-ConfigPath` 指定非标准路径。

### 手动安装

1. 在仓库根目录运行以下命令。构建使用 Windows 附带的编译器。

   ```powershell
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\plugins\aw-timetracker-sync\build.ps1
   ```

2. 从 ActivityWatch 托盘菜单退出。在 aw-qt.exe 所在目录放入构建出的 plugins\aw-timetracker-sync\build\aw-timetracker-sync.exe。本机目标是 D:\ActivityWatch\aw-timetracker-sync.exe。如安装目录受保护，请用有权限的账户复制。
3. 重新打开 ActivityWatch，在托盘菜单 **Modules** 中勾选 **aw-timetracker-sync**。右键新出现的 **TimeTracker 同步** 托盘图标，打开「设置」。Windows 可能把图标收在隐藏图标区。
4. 在本机填写与 Android 一致的坚果云地址与相对目录（或直接填完整目录地址，相对目录留空）、账号、应用密码。ActivityWatch 使用默认的本机地址即可。启用了 ActivityWatch API 认证时，在同一窗口填写本机 API 密钥。点击「保存并同步」。Windows DPAPI 以当前账户加密设置，存放在 `%LOCALAPPDATA%\TimeTracker\aw-timetracker-sync`。
5. 「立即同步」会立即请求一次同步。配置保存后或随模块启动时会自动同步，随后每轮结束间隔 30 分钟。运行期间点击「立即同步」会排队一次。托盘菜单显示最近的结果和失败原因。

### 随 ActivityWatch 自动启动

退出 ActivityWatch 后检查 `%LOCALAPPDATA%\activitywatch\activitywatch\aw-qt\aw-qt.toml`。在 [aw-qt] 的 autostart_modules 数组中追加 "aw-timetracker-sync"（已存在时保留一项），再启动 ActivityWatch。本机配置示例，其他安装应保留自己现有的数组成员：

```toml
[aw-qt]
autostart_modules = ["aw-server", "aw-watcher-afk", "aw-watcher-window", "aw-timetracker-sync"]
```

### 停用与卸载

- 在 ActivityWatch 的 **Modules** 菜单取消勾选 **aw-timetracker-sync**，同步进程随即停止。退出 ActivityWatch 也会停止模块。
- 若希望下次启动仍停用，退出 ActivityWatch 后检查 autostart_modules，从数组中移除这一项，再打开 ActivityWatch。
- 卸载时退出 ActivityWatch，从数组移除这一项，然后删除安装目录中的 aw-timetracker-sync.exe。可单独删除 settings.dpapi 以移除本机凭据。保留 device-id 可以让重装继续使用同一设备目录。远端快照由用户自行管理。

## 快照与 Android 验收

每轮从本机窗口和 AFK bucket 读取最近 30×24 小时的数据，只上传窗口与非 AFK 区间的交集。缺少有效 AFK 数据时托盘会提示并保留旧快照。应用标识使用小写可执行文件名，显示名称使用可执行文件名原大小写。窗口标题、网址、文档标题及程序所在路径留在电脑。源记录 ID 由窗口事件 ID 和切分所用的 AFK 事件 ID 构成。

电脑名称用于显示。远端 devices/<deviceId>/ 使用本机持久化的随机 UUID，电脑改名后仍使用同一目录。上传采用 [WebDAV 快照 v1 与坚果云版本文件格式](../webdav-sync/README.md)，每轮写入唯一文件，GET 读回并校验 SHA-256 后才清理更早版本。清理保留一份已验证的旧版本和已有 usage.json。断网、认证失败或新文件校验失败时保留原先的快照。

1. Windows 托盘显示「同步完成」后，在 Android「设备」页打开「WebDAV 用时同步」，点「拉取所有设备」。
2. 进入面板，在设备筛选选中电脑，选择包含非 AFK 用时的日期，检查时间轴和应用排行。
3. 在电脑活动数据未变的短时间内再同步一次，Android 再拉取。检查相同日期范围的用时和活动条数。每次拉取按设备替换快照。

运行 Windows 本地与回环测试：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\plugins\aw-timetracker-sync\build.ps1 -Test
.\plugins\aw-timetracker-sync\build\sync-tests.exe --live
```

第二条命令额外读取 127.0.0.1:5600 的真实 watcher 数据，仅输出区间数量。回环模拟使用合成快照，覆盖认证失败、上传中断、读回失败、校验失败、离线和恢复清理。
