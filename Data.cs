using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

namespace AttendanceReminder
{
    internal sealed class PushSettings
    {
        public string Topic = "";
        public string AttendanceLink = "";

        public bool IsConfigured { get { return IsValidTopic(Topic); } }

        public static bool IsValidTopic(string topic)
        {
            return !String.IsNullOrEmpty(topic) && Regex.IsMatch(topic, "^attendance-[0-9a-f]{32}\\z");
        }

        public static string NewTopic()
        {
            var bytes = new byte[16];
            using (var random = RandomNumberGenerator.Create()) random.GetBytes(bytes);
            return "attendance-" + BitConverter.ToString(bytes).Replace("-", "").ToLowerInvariant();
        }

        public static string SubscribeLink(string topic)
        {
            return "ntfy://ntfy.sh/" + topic + "?display=" + Uri.EscapeDataString("飞书考勤提醒");
        }
    }

    internal sealed class SettingsFile
    {
        public string NtfyTopic = "";
        public string AttendanceLink = "";
        public bool Enabled;
        public bool UseClock;
        public decimal GoalHours;

        public PushSettings GetPushSettings()
        {
            return new PushSettings
            {
                Topic = Unprotect(NtfyTopic), AttendanceLink = AttendanceLink ?? ""
            };
        }

        public SettingsFile WithPushSettings(PushSettings push, bool enabled)
        {
            return new SettingsFile
            {
                NtfyTopic = Protect(push.Topic),
                AttendanceLink = push.AttendanceLink, Enabled = enabled, GoalHours = GoalHours, UseClock = UseClock
            };
        }

        private static string Protect(string value)
        {
            return value.Length == 0 ? "" : Convert.ToBase64String(ProtectedData.Protect(
                Encoding.UTF8.GetBytes(value), null, DataProtectionScope.CurrentUser));
        }

        private static string Unprotect(string value)
        {
            return String.IsNullOrEmpty(value) ? "" : Encoding.UTF8.GetString(ProtectedData.Unprotect(
                Convert.FromBase64String(value), null, DataProtectionScope.CurrentUser));
        }
    }

    internal sealed class AttendanceRecord
    {
        public string Id { get; set; }
        public long StartTicks { get; set; }
        public long EndTicks { get; set; }

        public DateTime Start() { return new DateTime(StartTicks); }
        public DateTime End() { return new DateTime(EndTicks); }
    }

    internal static class AttendanceRecords
    {
        public static bool Overlaps(IEnumerable<AttendanceRecord> records, AttendanceRecord candidate)
        {
            return records.Any(record => record.Id != candidate.Id &&
                record.StartTicks < candidate.EndTicks && candidate.StartTicks < record.EndTicks);
        }

        public static TimeSpan InRange(AttendanceRecord record, DateTime firstDay, DateTime lastDay)
        {
            long start = Math.Max(record.StartTicks, firstDay.Date.Ticks);
            long end = Math.Min(record.EndTicks, lastDay.Date.AddDays(1).Ticks);
            return TimeSpan.FromTicks(Math.Max(0, end - start));
        }

        public static string Format(TimeSpan total)
        {
            return String.Format(CultureInfo.InvariantCulture, "{0} 小时 {1:00} 分 {2:00} 秒",
                total.Ticks / TimeSpan.TicksPerHour, total.Minutes, total.Seconds);
        }
    }

    internal sealed class DataStore
    {
        private readonly JavaScriptSerializer json = new JavaScriptSerializer();
        private readonly string folder;
        public string LogPath { get { return Path.Combine(folder, "diagnostics.log"); } }

        public DataStore(string folder)
        {
            this.folder = folder;
            Directory.CreateDirectory(folder);
        }

        public SettingsFile LoadSettings() { return Load("settings.json", new SettingsFile()); }
        public List<AttendanceRecord> LoadRecords() { return Load("records.json", new List<AttendanceRecord>()); }
        public void SaveSettings(SettingsFile settings) { Save("settings.json", settings); }
        public void SaveRecords(List<AttendanceRecord> records) { Save("records.json", records); }

        private T Load<T>(string name, T empty) where T : class
        {
            string path = Path.Combine(folder, name);
            if (!File.Exists(path)) return empty;
            T value = json.Deserialize<T>(File.ReadAllText(path, Encoding.UTF8));
            if (value == null) throw new InvalidDataException("无法读取 " + name);
            return value;
        }

        private void Save(string name, object value)
        {
            string path = Path.Combine(folder, name);
            string temp = path + ".tmp";
            File.WriteAllText(temp, json.Serialize(value), new UTF8Encoding(false));
            if (File.Exists(path)) File.Replace(temp, path, path + ".bak");
            else File.Move(temp, path);
        }

        public void Log(string message)
        {
            if (File.Exists(LogPath) && new FileInfo(LogPath).Length >= 128 * 1024)
            {
                string previous = Path.Combine(folder, "diagnostics.previous.log");
                File.Copy(LogPath, previous, true);
                File.WriteAllText(LogPath, "", Encoding.UTF8);
            }
            string entry = DateTimeOffset.Now.ToString("yyyy-MM-dd HH:mm:ss.fff zzz", CultureInfo.InvariantCulture);
            File.AppendAllText(LogPath, entry + "  " + message + Environment.NewLine, Encoding.UTF8);
        }
    }
}
