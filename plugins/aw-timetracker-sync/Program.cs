using TimerControl = System.Windows.Forms.Timer;
using System;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace TimeTrackerSync
{
    static class Program
    {
        [STAThread]
        static void Main(string[] args)
        {
            if (args.Contains("--testing")) return;
            using (var mutex = new Mutex(false, @"Local\aw-timetracker-sync"))
            using (var configure = new EventWaitHandle(false, EventResetMode.AutoReset, @"Local\aw-timetracker-sync-settings"))
            {
                if (args.Contains("--configure")) configure.Set();
                bool acquired;
                try { acquired = mutex.WaitOne(0); }
                catch (AbandonedMutexException) { acquired = true; }
                if (!acquired) return;
                try
                {
                    Application.EnableVisualStyles();
                    Application.SetCompatibleTextRenderingDefault(false);
                    using (var context = new SyncTray(configure)) Application.Run(context);
                }
                finally { mutex.ReleaseMutex(); }
            }
        }
    }

    sealed class LocalState
    {
        readonly string folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "TimeTracker", "aw-timetracker-sync");

        internal Settings Load()
        {
            var path = Path.Combine(folder, "settings.dpapi");
            if (!File.Exists(path)) return new Settings { Api = "http://127.0.0.1:5600", Address = "https://dav.jianguoyun.com/dav/" };
            var bytes = ProtectedData.Unprotect(File.ReadAllBytes(path), null, DataProtectionScope.CurrentUser);
            return Wire.Json().Deserialize<Settings>(Encoding.UTF8.GetString(bytes));
        }

        internal void Save(Settings settings)
        {
            settings.ApiRoot();
            settings.Collection();
            var bytes = Encoding.UTF8.GetBytes(Wire.Json().Serialize(settings));
            Write("settings.dpapi", ProtectedData.Protect(bytes, null, DataProtectionScope.CurrentUser));
        }

        internal string DeviceId()
        {
            var path = Path.Combine(folder, "device-id");
            if (File.Exists(path)) return File.ReadAllText(path).Trim();
            var id = Guid.NewGuid().ToString();
            Write("device-id", Encoding.ASCII.GetBytes(id));
            return id;
        }

        void Write(string name, byte[] bytes)
        {
            Directory.CreateDirectory(folder);
            var path = Path.Combine(folder, name);
            var temporary = path + ".tmp";
            File.WriteAllBytes(temporary, bytes);
            if (File.Exists(path)) File.Replace(temporary, path, null);
            else File.Move(temporary, path);
        }
    }

    sealed class SyncTray : ApplicationContext
    {
        readonly LocalState state = new LocalState();
        readonly NotifyIcon tray;
        readonly TimerControl timer;
        readonly TimerControl configurationTimer;
        readonly Control dispatcher = new Control();
        readonly ToolStripMenuItem sync;
        readonly ToolStripMenuItem status;
        Settings settings;
        bool busy;
        bool queued;
        bool configuring;

        internal SyncTray(EventWaitHandle configure)
        {
            // Create a UI-thread handle even while the settings dialog is closed.
            var handle = dispatcher.Handle;
            var menu = new ContextMenuStrip();
            status = new ToolStripMenuItem("正在启动…") { Enabled = false };
            sync = new ToolStripMenuItem("立即同步", null, (sender, args) => Run(true));
            menu.Items.AddRange(new ToolStripItem[] {
                status, new ToolStripSeparator(), sync,
                new ToolStripMenuItem("设置…", null, (sender, args) => Configure())
            });
            tray = new NotifyIcon {
                Icon = SystemIcons.Application, Text = "TimeTracker 同步", ContextMenuStrip = menu, Visible = true
            };
            tray.DoubleClick += (sender, args) => Configure();
            timer = new TimerControl { Interval = 30 * 60 * 1000 };
            timer.Tick += (sender, args) => Run(false);
            configurationTimer = new TimerControl { Interval = 250 };
            configurationTimer.Tick += (sender, args) => {
                if (configure.WaitOne(0)) Configure();
            };
            configurationTimer.Start();
            dispatcher.BeginInvoke(new Action(() => {
                try
                {
                    settings = state.Load();
                    Run(false);
                }
                catch (Exception)
                {
                    SetStatus("无法读取本机加密配置。请重新保存设置。", true);
                }
            }));
        }

        void Configure()
        {
            if (configuring) return;
            configuring = true;
            try
            {
                using (var dialog = new SettingsDialog(settings ?? new Settings {
                    Api = "http://127.0.0.1:5600", Address = "https://dav.jianguoyun.com/dav/"
                }, state))
                {
                    if (dialog.ShowDialog() != DialogResult.OK) return;
                    settings = dialog.Value;
                    Run(true);
                }
            }
            finally { configuring = false; }
        }

        void Run(bool manual)
        {
            if (settings == null || String.IsNullOrEmpty(settings.Password))
            {
                SetStatus("等待配置坚果云 WebDAV。", manual);
                if (manual) Configure();
                return;
            }
            if (busy)
            {
                if (manual)
                {
                    queued = true;
                    sync.Text = "当前同步完成后再同步一次";
                }
                return;
            }

            busy = true;
            timer.Stop();
            var current = settings;
            Task.Run(() => {
                string result;
                bool failed = false;
                try
                {
                    var collection = current.Collection();
                    var device = state.DeviceId();
                    var snapshot = new ActivityWatch(current).Read(device, message =>
                        dispatcher.BeginInvoke(new Action(() => SetStatus(message, false))));
                    dispatcher.BeginInvoke(new Action(() => SetStatus("正在上传并读回校验…", false)));
                    new WebDav(collection, current.Username, current.Password).Upload(device, snapshot.Encode());
                    result = String.Format("同步完成 · {0} 条 · {1:HH:mm:ss}", snapshot.intervals.Count, DateTime.Now);
                    if (snapshot.HasUntrackedWindows) result += "。部分窗口时段缺少 AFK 状态，已跳过。";
                }
                catch (SyncError error) { failed = true; result = error.Message; }
                catch (Exception error) { failed = true; result = "同步失败（" + error.GetType().Name + "）。"; }
                dispatcher.BeginInvoke(new Action(() => {
                    busy = false;
                    sync.Text = "立即同步";
                    SetStatus(result, manual || failed);
                    if (queued)
                    {
                        queued = false;
                        Run(true);
                    }
                    else timer.Start();
                }));
            });
        }

        void SetStatus(string message, bool notify)
        {
            status.Text = message;
            if (notify) tray.ShowBalloonTip(5000, "TimeTracker 同步", message, ToolTipIcon.Info);
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                timer.Dispose();
                configurationTimer.Dispose();
                tray.ContextMenuStrip.Dispose();
                tray.Dispose();
                dispatcher.Dispose();
            }
            base.Dispose(disposing);
        }
    }

    sealed class SettingsDialog : Form
    {
        readonly TextBox api, key, address, directory, username, password;
        internal Settings Value { get; private set; }

        internal SettingsDialog(Settings current, LocalState state)
        {
            Text = "TimeTracker 同步设置";
            StartPosition = FormStartPosition.CenterScreen;
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = false;
            MinimizeBox = false;
            AutoSize = true;
            AutoSizeMode = AutoSizeMode.GrowAndShrink;
            var grid = new TableLayoutPanel { AutoSize = true, ColumnCount = 2, Padding = new Padding(12), Dock = DockStyle.Fill };
            Controls.Add(grid);
            api = AddField(grid, "ActivityWatch API", current.Api);
            key = AddField(grid, "本机 API 密钥（可选）", current.ApiKey, true);
            address = AddField(grid, "坚果云 WebDAV 地址", current.Address);
            directory = AddField(grid, "相对目录（与 Android 相同）", current.Directory);
            username = AddField(grid, "账号", current.Username);
            password = AddField(grid, "坚果云应用密码", current.Password, true);

            var save = new Button { Text = "保存并同步", AutoSize = true, Anchor = AnchorStyles.Right };
            save.Click += (sender, args) => {
                var value = new Settings {
                    Api = api.Text.Trim(), ApiKey = key.Text.Trim(), Address = address.Text.Trim(),
                    Directory = directory.Text.Trim(), Username = username.Text.Trim(), Password = password.Text
                };
                try
                {
                    state.Save(value);
                    Value = value;
                    DialogResult = DialogResult.OK;
                }
                catch (SyncError error) { MessageBox.Show(this, error.Message, Text); }
                catch (Exception) { MessageBox.Show(this, "无法保存 Windows 加密配置。", Text); }
            };
            var cancel = new Button { Text = "取消", DialogResult = DialogResult.Cancel, AutoSize = true };
            var actions = new FlowLayoutPanel { AutoSize = true, Anchor = AnchorStyles.Right };
            actions.Controls.Add(save);
            actions.Controls.Add(cancel);
            grid.Controls.Add(actions, 1, grid.RowCount++);
            AcceptButton = save;
            CancelButton = cancel;
        }

        static TextBox AddField(TableLayoutPanel grid, string label, string value, bool secret = false)
        {
            var row = grid.RowCount++;
            var caption = new Label { Text = label, AutoSize = true, Anchor = AnchorStyles.Left };
            var field = new TextBox { Text = value ?? "", Width = 335, UseSystemPasswordChar = secret };
            grid.Controls.Add(caption, 0, row);
            grid.Controls.Add(field, 1, row);
            return field;
        }
    }
}
