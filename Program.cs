using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Win32;
using Timer = System.Windows.Forms.Timer;

namespace AttendanceReminder
{
    internal static class Program
    {
        public const string AppName = "飞书考勤提醒";

        [STAThread]
        public static void Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
            bool logon = Array.IndexOf(args, "--logon") >= 0;
            bool firstInstance;
            using (var instance = new System.Threading.Mutex(true, "Local\\FeishuAttendanceReminder", out firstInstance))
            {
                if (!firstInstance)
                {
                    if (!logon) MessageBox.Show("工具正在运行。双击任务栏通知区域的图标即可打开。", AppName);
                    return;
                }
                try
                {
                    string folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                        "FeishuAttendanceReminder");
                    using (var application = new TrayApplication(new DataStore(folder), logon))
                        Application.Run(application);
                }
                catch (Exception error)
                {
                    MessageBox.Show("启动失败。" + Environment.NewLine + error.Message, AppName,
                        MessageBoxButtons.OK, MessageBoxIcon.Error);
                }
            }
        }
    }

    internal sealed class TrayApplication : ApplicationContext
    {
        private readonly DataStore store;
        private readonly HttpClient http = new HttpClient(new HttpClientHandler
        { AllowAutoRedirect = false, Proxy = WebRequest.GetSystemWebProxy() })
        { Timeout = TimeSpan.FromSeconds(9) };
        private readonly PushClient pusher;
        private readonly AttendanceSubscriber subscriber;
        private readonly AttendanceState attendance = new AttendanceState();
        private CancellationTokenSource synchronization;
        private readonly ReminderGate gate = new ReminderGate();
        private readonly Stopwatch elapsed = Stopwatch.StartNew();
        private readonly MainWindow window;
        private readonly NotifyIcon tray;
        private readonly ToolStripMenuItem toggle;
        private readonly WindowsEvents events;
        private readonly Timer startup = new Timer { Interval = 100 };
        private SettingsFile settings;
        private PushSettings push;

        public TrayApplication(DataStore store, bool logon)
        {
            this.store = store;
            settings = store.LoadSettings();
            push = settings.GetPushSettings();
            pusher = new PushClient(http);
            subscriber = new AttendanceSubscriber(http);
            window = new MainWindow(store, push, settings.GoalHours, settings.UseClock, SavePushSettings, SaveGoal, SaveClock, TestPushAsync);

            var menu = new ContextMenuStrip();
            menu.Items.Add("打开", null, delegate { OpenWindow(); });
            toggle = (ToolStripMenuItem)menu.Items.Add("", null, delegate { ToggleReminders(); });
            menu.Items.Add("发送测试通知", null, delegate { OpenWindow(); window.ShowPushSettings(); });
            menu.Items.Add("退出", null, delegate { ExitThread(); });
            tray = new NotifyIcon { Icon = System.Drawing.SystemIcons.Information, ContextMenuStrip = menu, Visible = true };
            tray.DoubleClick += delegate { OpenWindow(); };
            UpdateStatus();
            events = new WindowsEvents(OnReminder, Log, OnLidOpened);

            if (!logon) OpenWindow();
            startup.Tick += delegate
            {
                startup.Stop();
                BeginSynchronization();
                if (logon) OnReminder(ReminderKind.CheckIn, "开机登录");
            };
            startup.Start();
        }

        private void OpenWindow()
        {
            window.Show();
            if (window.WindowState == FormWindowState.Minimized) window.WindowState = FormWindowState.Normal;
            window.Activate();
        }

        private void UpdateStatus()
        {
            string status = !push.IsConfigured ? "待配置手机推送" : settings.Enabled ? "提醒已开启" : "提醒已暂停";
            window.SetStatus(status + (push.IsConfigured ? " · " + attendance.Description(DateTimeOffset.Now) : ""));
            tray.Text = Program.AppName + " · " + status;
            toggle.Text = settings.Enabled ? "暂停提醒" : "开启提醒";
        }

        private void SavePushSettings(PushSettings next)
        {
            var updated = settings.WithPushSettings(next, settings.Enabled || (!push.IsConfigured && next.IsConfigured));
            if (!next.IsConfigured) updated.Enabled = false;
            store.SaveSettings(updated);
            bool topicChanged = !String.Equals(push.Topic, next.Topic, StringComparison.Ordinal);
            settings = updated;
            push = next;
            if (topicChanged) BeginSynchronization();
            UpdateStatus();
        }

        private async void BeginSynchronization()
        {
            if (synchronization != null) synchronization.Cancel();
            attendance.Reset(push.Topic);
            UpdateStatus();
            if (!push.IsConfigured) return;
            using (var session = new CancellationTokenSource())
            {
                synchronization = session;
                try
                {
                    await subscriber.ListenAsync(push.Topic, delegate(string message)
                    {
                        if (!attendance.Apply(message, DateTimeOffset.Now)) return;
                        UpdateStatus();
                        Log("手机飞书已同步 · " + attendance.Description(DateTimeOffset.Now));
                    }, session.Token);
                }
                catch (Exception) { Log("手机考勤状态同步已中断"); }
                finally { if (synchronization == session) synchronization = null; }
            }
        }

        private void SaveGoal(decimal value)
        {
            var updated = new SettingsFile
            {
                NtfyTopic = settings.NtfyTopic,
                AttendanceLink = settings.AttendanceLink, Enabled = settings.Enabled, GoalHours = value, UseClock = settings.UseClock
            };
            store.SaveSettings(updated);
            settings = updated;
        }

        private void SaveClock(bool useClock)
        {
            bool previously = settings.UseClock;
            settings.UseClock = useClock;
            try { store.SaveSettings(settings); }
            catch { settings.UseClock = previously; throw; }
            UpdateStatus();
        }

        private void ToggleReminders()
        {
            if (!push.IsConfigured)
            {
                OpenWindow();
                window.ShowPushSettings();
                return;
            }
            settings.Enabled = !settings.Enabled;
            try { store.SaveSettings(settings); }
            catch (Exception error)
            {
                settings.Enabled = !settings.Enabled;
                MessageBox.Show(error.Message, Program.AppName);
            }
            UpdateStatus();
        }

        private async void OnReminder(ReminderKind kind, string source)
        {
            string action = kind == ReminderKind.CheckIn ? "签到" : "签退";
            if (!settings.Enabled)
            {
                Log(source + " → " + action + " · " + (push.IsConfigured ? "提醒已暂停" : "待配置手机推送"));
                return;
            }
            if (!settings.UseClock && kind == ReminderKind.CheckOut && !attendance.CanRemind(DateTimeOffset.Now))
            {
                UpdateStatus();
                Log(source + " → " + action + " · " + attendance.Description(DateTimeOffset.Now));
                return;
            }
            if ((!settings.UseClock || kind == ReminderKind.CheckIn) && !gate.TryStart(kind, elapsed.Elapsed))
            {
                Log(source + " → " + action + " · 一分钟内已触发");
                return;
            }
            string signal = kind == ReminderKind.CheckIn ? "checkin" : "closed";
            await SendAsync(push, kind, source + " → " + action, settings.UseClock ? signal : null);
        }

        private async void OnLidOpened()
        {
            if (settings.Enabled && settings.UseClock && push.IsConfigured)
                await SendAsync(push, ReminderKind.CheckOut, "开盖 → 同步电脑状态", "opened");
        }

        private Task<string> TestPushAsync(PushSettings draft)
        {
            return SendAsync(draft, ReminderKind.Test, "手动测试", settings.UseClock ? "test" : null);
        }

        private async Task<string> SendAsync(PushSettings selected, ReminderKind kind, string source, string signal)
        {
            string result;
            try
            {
                Task<string> request = signal == null ? pusher.SendAsync(selected, kind) : pusher.SendClockSignalAsync(selected, signal, DateTimeOffset.Now);
                Log(source + " · 请求已发起");
                result = await request;
            }
            catch (OperationCanceledException) { result = "推送超时，请检查电脑网络"; }
            catch (HttpRequestException error)
            {
                var networkError = error.GetBaseException() as WebException;
                string detail = networkError == null ? error.GetBaseException().GetType().Name : networkError.Status.ToString();
                result = "无法连接到 ntfy（" + detail + "），请检查电脑网络或系统代理";
            }
            catch (InvalidOperationException error) { result = error.Message; }
            catch (Exception) { result = "无法处理 ntfy 的响应"; }
            Log(source + " · " + result);
            return result;
        }

        private void Log(string message)
        {
            try { store.Log(message); }
            catch (IOException) { window.SetStatus("无法写入诊断日志"); }
            catch (UnauthorizedAccessException) { window.SetStatus("无法写入诊断日志"); }
            window.SetLastEvent(DateTime.Now.ToString("HH:mm:ss") + "  " + message);
        }

        protected override void ExitThreadCore()
        {
            startup.Dispose();
            events.Dispose();
            if (synchronization != null) synchronization.Cancel();
            tray.Visible = false;
            tray.ContextMenuStrip.Dispose();
            tray.Dispose();
            window.Dispose();
            http.Dispose();
            base.ExitThreadCore();
        }
    }

    internal static class StartupRegistration
    {
        private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        private const string ValueName = "FeishuAttendanceReminder";
        private static string Command { get { return "\"" + Application.ExecutablePath + "\" --logon"; } }

        public static bool IsEnabled()
        {
            using (var key = Registry.CurrentUser.OpenSubKey(RunKey))
                return key != null && String.Equals(key.GetValue(ValueName) as string, Command, StringComparison.OrdinalIgnoreCase);
        }

        public static void SetEnabled(bool enabled)
        {
            using (var key = Registry.CurrentUser.CreateSubKey(RunKey))
            {
                if (enabled) key.SetValue(ValueName, Command);
                else key.DeleteValue(ValueName, false);
            }
        }
    }
}
