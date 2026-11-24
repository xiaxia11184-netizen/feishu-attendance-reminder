using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;

namespace AttendanceReminder
{
    internal static class Tests
    {
        [STAThread]
        public static void Main()
        {
            CheckWindowsMessages();
            CheckDebounce();
            CheckAttendanceState();
            CheckRecordsAndStorage();
            CheckPush().GetAwaiter().GetResult();
            Console.WriteLine("PASS: Windows message routing, separate debounce, attendance totals, storage, and mocked pushes.");
        }

        private static void CheckWindowsMessages()
        {
            var messages = new List<string>();
            using (var source = new WindowsEvents((kind, label) => messages.Add(kind + ":" + label), _ => { }))
            {
                SendLid(source.Handle, 1);
                SendLid(source.Handle, 0);
                SendLid(source.Handle, 0);
                SendMessage(source.Handle, 0x02B1, new IntPtr(7), IntPtr.Zero);
                SendLid(source.Handle, 1);
                SendMessage(source.Handle, 0x02B1, new IntPtr(8), IntPtr.Zero);
                SendLid(source.Handle, 0);
            }
            Require(messages.SequenceEqual(new[] { "CheckOut:合盖", "CheckIn:解锁", "CheckOut:合盖" }), "Lid closes trigger checkout, ordinary locks do not");
        }

        private static void SendLid(IntPtr window, int state)
        {
            var setting = new Guid("BA3E0F4D-B817-4094-A2D1-D56379E6A0F3");
            IntPtr payload = Marshal.AllocHGlobal(24);
            try
            {
                Marshal.StructureToPtr(setting, payload, false);
                Marshal.WriteInt32(payload, 16, 4);
                Marshal.WriteInt32(payload, 20, state);
                SendMessage(window, 0x0218, new IntPtr(0x8013), payload);
            }
            finally { Marshal.FreeHGlobal(payload); }
        }

        private static void CheckDebounce()
        {
            var gate = new ReminderGate();
            Require(gate.TryStart(ReminderKind.CheckIn, TimeSpan.Zero), "First sign-in");
            Require(!gate.TryStart(ReminderKind.CheckIn, TimeSpan.FromSeconds(1)), "Suppress repeated sign-in");
            Require(gate.TryStart(ReminderKind.CheckOut, TimeSpan.FromSeconds(5)), "Independent sign-out");
            Require(!gate.TryStart(ReminderKind.CheckOut, TimeSpan.FromSeconds(64)), "Coalesce repeated lid events");
            Require(gate.TryStart(ReminderKind.CheckOut, TimeSpan.FromSeconds(65)), "Next sign-out at 60 seconds");
        }

        private static void CheckAttendanceState()
        {
            string key = PushSettings.NewTopic();
            var state = new AttendanceState();
            var now = new DateTimeOffset(2026, 11, 24, 1, 0, 0, TimeSpan.Zero);
            state.Reset(key);
            Require(!state.CanRemind(now), "Wait for confirmed sign-in");
            string started = "v1:active:" + now.ToUnixTimeMilliseconds();
            Require(!state.Apply(started + ":" + AttendanceState.Sign(PushSettings.NewTopic(), started), now), "Ignore state from other pairings");
            string signedStart = started + ":" + AttendanceState.Sign(key, started);
            Require(state.Apply(signedStart, now) && state.CanRemind(now), "Accepted sign-in enables checkout reminder");
            Require(!state.CanRemind(now.AddHours(12)), "Expire old sign-in");
            var later = now.AddSeconds(1);
            string ended = "v1:idle:" + later.ToUnixTimeMilliseconds();
            Require(state.Apply(ended + ":" + AttendanceState.Sign(key, ended), later) && !state.CanRemind(later), "Sign-out stops reminders");
            Require(!state.Apply(signedStart, later) && !state.CanRemind(later), "Old sign-in cannot reopen ended period");
        }

        private static void CheckRecordsAndStorage()
        {
            DateTime day = new DateTime(2026, 11, 22);
            var morning = Record("morning", day.AddHours(9), day.AddHours(10));
            var noon = Record("noon", day.AddHours(10.5), day.AddHours(11));
            var overnight = Record("overnight", day.AddHours(23.5), day.AddHours(24.25));
            var records = new List<AttendanceRecord> { morning, noon, overnight };
            var total = records.Sum(record => AttendanceRecords.InRange(record, day, day).TotalMinutes);
            Require(total == 120, "Exclude breaks and split overnight");
            Require(AttendanceRecords.InRange(overnight, day.AddDays(1), day.AddDays(1)).TotalMinutes == 15, "Next-day overnight share");
            Require(AttendanceRecords.Overlaps(records, Record("duplicate", morning.Start(), noon.End())), "Reject overlaps");
            Require(!AttendanceRecords.Overlaps(records, Record("adjacent", morning.End(), noon.Start())), "Allow adjacent intervals");
            Require(!AttendanceRecords.Overlaps(records, morning), "Allow edits to the same record");

            string folder = Path.Combine(Path.GetTempPath(), "AttendanceStoreTest-" + Guid.NewGuid().ToString("N"));
            var store = new DataStore(folder);
            try
            {
                store.SaveRecords(records);
                Require(new DataStore(folder).LoadRecords()[2].EndTicks == overnight.EndTicks, "Records survive process restart");
                store.SaveRecords(new List<AttendanceRecord> { noon });
                Require(store.LoadRecords().Single().Id == "noon", "Atomic replacement");
                string topic = PushSettings.NewTopic();
                Require(PushSettings.IsValidTopic(topic) && !PushSettings.IsValidTopic("public-topic"), "Generate a random topic");
                Require(PushSettings.SubscribeLink(topic).StartsWith("ntfy://ntfy.sh/" + topic), "Android subscription link");
                var settings = new SettingsFile().WithPushSettings(new PushSettings { Topic = topic }, true);
                settings.GoalHours = 2.5m;
                store.SaveSettings(settings);
                Require(!File.ReadAllText(Path.Combine(folder, "settings.json")).Contains(topic), "Topic protected at rest");
                var loaded = new DataStore(folder).LoadSettings();
                Require(loaded.Enabled && loaded.GoalHours == 2.5m && loaded.GetPushSettings().Topic == topic, "Settings round trip");
                store.Log("合盖 → 签退 · 模拟事件");
                Require(File.ReadAllText(store.LogPath).Contains("合盖 → 签退"), "Persist lid diagnostics");
            }
            finally
            {
                foreach (string name in new[] { "records.json", "records.json.bak", "records.json.tmp", "settings.json", "settings.json.tmp", "diagnostics.log" })
                    File.Delete(Path.Combine(folder, name));
                Directory.Delete(folder);
            }
        }

        private static async Task CheckPush()
        {
            var handler = new StubPush();
            using (var http = new HttpClient(handler))
            {
                var push = new PushClient(http);
                var settings = new PushSettings { Topic = PushSettings.NewTopic() };
                await push.SendAsync(settings, ReminderKind.CheckOut);
                Require(handler.Body.Contains(settings.Topic), "Correct push topic");
                Require(handler.Body.Contains("\"priority\":4") && handler.Body.Contains("⏰ 飞书签退提醒"), "Prominent checkout notification");
                Require(handler.Body.Contains("完成签退") && !handler.Body.Contains("\"click\""), "Fallback instructions");
                settings.AttendanceLink = "https://applink.feishu.cn/client/test";
                await push.SendAsync(settings, ReminderKind.CheckIn);
                Require(handler.Body.Contains("\"click\":\"" + settings.AttendanceLink + "\""), "Optional Feishu link");

                var moment = DateTimeOffset.FromUnixTimeMilliseconds(1795500001000L);
                await push.SendClockSignalAsync(settings, "opened", moment);
                string clockBody = "v1:opened:1795500001000";
                Require(handler.Body.Contains(AttendanceState.ClockTopic(settings.Topic)) &&
                    handler.Body.Contains(clockBody + ":" + AttendanceState.Sign(settings.Topic, clockBody)), "Signed clock signal on dedicated topic");
                Require(handler.Body.Contains("\"firebase\":\"no\"") && handler.Body.Contains("\"priority\":1"), "Quiet ntfy options match the API schema");

                handler.Code = HttpStatusCode.BadRequest;
                try { await push.SendAsync(settings, ReminderKind.Test); }
                catch (InvalidOperationException) { Require(handler.Calls == 4, "Failed push isn't replayed"); return; }
                throw new Exception("Rejected push must surface an error");
            }
        }

        private static AttendanceRecord Record(string id, DateTime start, DateTime end)
        {
            return new AttendanceRecord { Id = id, StartTicks = start.Ticks, EndTicks = end.Ticks };
        }

        private static void Require(bool condition, string label) { if (!condition) throw new Exception(label); }

        private sealed class StubPush : HttpMessageHandler
        {
            public string Body;
            public int Calls;
            public HttpStatusCode Code = HttpStatusCode.OK;

            protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
            {
                Require(request.RequestUri.AbsoluteUri == "https://ntfy.sh/" && request.Method == HttpMethod.Post &&
                    request.Content.Headers.ContentType.MediaType == "application/json", "ntfy JSON endpoint");
                Calls++;
                Body = await request.Content.ReadAsStringAsync();
                return new HttpResponseMessage(Code) { Content = new StringContent("{\"event\":\"message\",\"id\":\"test\"}") };
            }
        }

        [DllImport("user32.dll")]
        private static extern IntPtr SendMessage(IntPtr handle, uint message, IntPtr wParam, IntPtr lParam);
    }
}
