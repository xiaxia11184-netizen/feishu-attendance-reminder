using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.Net;
using System.Net.Http;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace AttendanceReminder
{
    internal enum ReminderKind { CheckIn, CheckOut, Test }

    internal sealed class ReminderGate
    {
        private readonly TimeSpan?[] last = new TimeSpan?[2];

        public bool TryStart(ReminderKind kind, TimeSpan elapsed)
        {
            int index = (int)kind;
            TimeSpan? previous = last[index];
            if (previous.HasValue && elapsed - previous.Value < TimeSpan.FromMinutes(1))
                return false;
            last[index] = elapsed;
            return true;
        }
    }

    internal sealed class LidState
    {
        private bool closed;

        public bool Update(int value)
        {
            if (value != 0 && value != 1)
                return false;
            bool justClosed = value == 0 && !closed;
            closed = value == 0;
            return justClosed;
        }
    }

    internal sealed class WindowsEvents : NativeWindow, IDisposable
    {
        private static readonly Guid LidGuid = new Guid("BA3E0F4D-B817-4094-A2D1-D56379E6A0F3");
        private readonly LidState lid = new LidState();
        private readonly Action<ReminderKind, string> reminder;
        private readonly Action<string> log;
        private readonly Action onLidOpened;
        private IntPtr lidHandle;
        private bool sessionRegistered;
        private Timer retry;

        public WindowsEvents(Action<ReminderKind, string> reminder, Action<string> log, Action onLidOpened = null)
        {
            this.reminder = reminder;
            this.log = log;
            this.onLidOpened = onLidOpened;
            CreateHandle(new CreateParams { Caption = "FeishuAttendanceReminderEvents" });
            Guid setting = LidGuid;
            lidHandle = RegisterPowerSettingNotification(Handle, ref setting, 0);
            int error = Marshal.GetLastWin32Error();
            log(lidHandle == IntPtr.Zero ? "监听盖子失败（Windows 错误 " + error + "）" : "已订阅盖子事件");
            if (!RegisterSession())
            {
                retry = new Timer { Interval = 3000 };
                retry.Tick += delegate { retry.Stop(); RegisterSession(); };
                retry.Start();
            }
        }

        private bool RegisterSession()
        {
            sessionRegistered = WTSRegisterSessionNotification(Handle, 0);
            int error = Marshal.GetLastWin32Error();
            log(sessionRegistered ? "已订阅锁屏和解锁事件" : "监听 Windows 会话失败（错误 " + error + "）");
            return sessionRegistered;
        }

        protected override void WndProc(ref Message msg)
        {
            if (msg.Msg == 0x02B1)
            {
                int reason = msg.WParam.ToInt32();
                if (reason == 8) reminder(ReminderKind.CheckIn, "解锁");
            }
            if (msg.Msg == 0x0218 && msg.WParam.ToInt32() == 0x8013 && msg.LParam != IntPtr.Zero)
            {
                var setting = (Guid)Marshal.PtrToStructure(msg.LParam, typeof(Guid));
                if (setting == LidGuid && Marshal.ReadInt32(msg.LParam, 16) == 4)
                {
                    int state = Marshal.ReadInt32(msg.LParam, 20);
                    if (lid.Update(state)) reminder(ReminderKind.CheckOut, "合盖");
                    if (state == 1)
                    {
                        log("检测到开盖");
                        if (onLidOpened != null) onLidOpened();
                    }
                }
            }
            base.WndProc(ref msg);
        }

        public void Dispose()
        {
            if (retry != null) retry.Dispose();
            if (sessionRegistered) WTSUnRegisterSessionNotification(Handle);
            if (lidHandle != IntPtr.Zero) UnregisterPowerSettingNotification(lidHandle);
            DestroyHandle();
        }

        [DllImport("user32.dll", SetLastError = true)]
        private static extern IntPtr RegisterPowerSettingNotification(IntPtr recipient, ref Guid setting, int flags);

        [DllImport("user32.dll", SetLastError = true)]
        private static extern bool UnregisterPowerSettingNotification(IntPtr registration);

        [DllImport("wtsapi32.dll", SetLastError = true)]
        private static extern bool WTSRegisterSessionNotification(IntPtr window, int flags);

        [DllImport("wtsapi32.dll", SetLastError = true)]
        private static extern bool WTSUnRegisterSessionNotification(IntPtr window);
    }

    internal sealed class PushClient
    {
        private readonly HttpClient http;

        public PushClient(HttpClient http) { this.http = http; }

        public async Task<string> SendAsync(PushSettings settings, ReminderKind kind)
        {
            string title;
            if (kind == ReminderKind.CheckIn) title = "飞书签到提醒";
            else if (kind == ReminderKind.CheckOut) title = "飞书签退提醒";
            else title = "考勤提醒测试";

            string action = kind == ReminderKind.CheckOut ? "签退" : "签到";
            string message = kind == ReminderKind.Test ? "这是一条测试通知。" : "记得在飞书假勤里" + action + "。";
            if (kind != ReminderKind.Test && String.IsNullOrEmpty(settings.AttendanceLink))
                message = "打开手机飞书 → 工作台 → 假勤，完成" + action + "。";

            var fields = new Dictionary<string, object>
            {
                { "topic", settings.Topic }, { "title", "⏰ " + title }, { "message", message }, { "priority", 4 }
            };
            if (!String.IsNullOrEmpty(settings.AttendanceLink))
                fields.Add("click", settings.AttendanceLink);

            return await PublishAsync(fields);
        }

        public Task<string> SendClockSignalAsync(PushSettings settings, string signal, DateTimeOffset time)
        {
            string body = "v1:" + signal + ":" + time.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture);
            return PublishAsync(new Dictionary<string, object>
            {
                { "topic", AttendanceState.ClockTopic(settings.Topic) },
                { "message", body + ":" + AttendanceState.Sign(settings.Topic, body) },
                { "priority", 1 }, { "firebase", "no" }
            });
        }

        private async Task<string> PublishAsync(Dictionary<string, object> fields)
        {
            var elapsed = Stopwatch.StartNew();
            var serializer = new JavaScriptSerializer();
            using (var content = new StringContent(serializer.Serialize(fields), Encoding.UTF8, "application/json"))
            using (var response = await http.PostAsync("https://ntfy.sh/", content))
            {
                if (!response.IsSuccessStatusCode)
                {
                    if (response.StatusCode == HttpStatusCode.BadRequest)
                        throw new InvalidOperationException("ntfy 拒绝推送参数，请核对订阅主题。");
                    throw new InvalidOperationException("ntfy 返回 HTTP " + (int)response.StatusCode + "。");
                }

                string json = await response.Content.ReadAsStringAsync();
                var body = serializer.Deserialize<Dictionary<string, object>>(json);
                object eventType;
                if (body == null || !body.TryGetValue("event", out eventType) || !Object.Equals(eventType, "message"))
                    throw new InvalidOperationException("ntfy 未接受本次推送。");
                return "ntfy 已接受（" + elapsed.Elapsed.TotalSeconds.ToString("0.00", CultureInfo.InvariantCulture) + " 秒），请以手机收件为准";
            }
        }
    }
}
