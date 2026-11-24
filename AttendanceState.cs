using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;

namespace AttendanceReminder
{
    internal sealed class AttendanceState
    {
        private static readonly TimeSpan Lifetime = TimeSpan.FromHours(12);
        private string key;
        private long observedAt;
        private bool active;

        public void Reset(string notificationTopic)
        {
            key = notificationTopic;
            observedAt = 0;
            active = false;
        }

        public string Description(DateTimeOffset now)
        {
            if (observedAt == 0 || now.ToUnixTimeMilliseconds() - observedAt >= Lifetime.TotalMilliseconds)
                return "等候手机飞书同步";
            return active ? "本段已签到，等候签退" : "当前没有未签退的时段";
        }

        public bool CanRemind(DateTimeOffset now)
        {
            return active && now.ToUnixTimeMilliseconds() - observedAt < Lifetime.TotalMilliseconds;
        }

        public bool Apply(string message, DateTimeOffset now)
        {
            if (String.IsNullOrEmpty(key) || String.IsNullOrEmpty(message)) return false;
            string[] parts = message.Split(':');
            long time;
            long nowMillis = now.ToUnixTimeMilliseconds();
            if (parts.Length != 4 || parts[0] != "v1" || (parts[1] != "active" && parts[1] != "idle") ||
                !Int64.TryParse(parts[2], NumberStyles.None, CultureInfo.InvariantCulture, out time) || time <= observedAt ||
                time > nowMillis + 120000 || nowMillis - time >= Lifetime.TotalMilliseconds) return false;

            string body = String.Join(":", parts, 0, 3);
            string expected = Sign(key, body);
            if (parts[3].Length != expected.Length) return false;
            int difference = 0;
            for (int i = 0; i < expected.Length; ++i) difference |= parts[3][i] ^ expected[i];
            if (difference != 0) return false;

            active = parts[1] == "active";
            observedAt = time;
            return true;
        }

        public static string ControlTopic(string key)
        {
            return DerivedTopic(key, "state");
        }

        public static string ClockTopic(string key) { return DerivedTopic(key, "clock"); }

        private static string DerivedTopic(string key, string kind)
        {
            using (var hash = SHA256.Create())
                return "attendance-" + kind + "-" + Hex(hash.ComputeHash(Encoding.UTF8.GetBytes(kind + ":" + key))).Substring(0, 32);
        }

        internal static string Sign(string key, string body)
        {
            using (var hmac = new HMACSHA256(Encoding.UTF8.GetBytes(key)))
                return Hex(hmac.ComputeHash(Encoding.UTF8.GetBytes(body)));
        }

        private static string Hex(byte[] bytes) { return BitConverter.ToString(bytes).Replace("-", "").ToLowerInvariant(); }
    }

    internal sealed class AttendanceSubscriber
    {
        private readonly HttpClient http;
        private readonly JavaScriptSerializer json = new JavaScriptSerializer();

        public AttendanceSubscriber(HttpClient http) { this.http = http; }

        public async Task ListenAsync(string key, Action<string> receive, CancellationToken cancellation)
        {
            var uri = new Uri("https://ntfy.sh/" + AttendanceState.ControlTopic(key) + "/json?since=latest");
            while (!cancellation.IsCancellationRequested)
            {
                try
                {
                    using (var response = await http.GetAsync(uri, HttpCompletionOption.ResponseHeadersRead, cancellation))
                    {
                        response.EnsureSuccessStatusCode();
                        using (cancellation.Register(response.Dispose))
                        using (var reader = new StreamReader(await response.Content.ReadAsStreamAsync()))
                        {
                            while (!cancellation.IsCancellationRequested)
                            {
                                var next = reader.ReadLineAsync();
                                using (var readTimeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation))
                                {
                                    if (await Task.WhenAny(next, Task.Delay(TimeSpan.FromSeconds(90), readTimeout.Token)) != next)
                                    {
                                        response.Dispose();
                                        try { await next; } catch (IOException) { } catch (ObjectDisposedException) { }
                                        break;
                                    }
                                    readTimeout.Cancel();
                                }
                                string line = await next;
                                if (line == null) break;
                                string message = ParseMessage(line);
                                if (message != null && !cancellation.IsCancellationRequested) receive(message);
                            }
                        }
                    }
                }
                catch (HttpRequestException) { }
                catch (IOException) { }
                catch (ObjectDisposedException) { }
                catch (OperationCanceledException) { }

                try { await Task.Delay(TimeSpan.FromSeconds(15), cancellation); }
                catch (OperationCanceledException) { break; }
            }
        }

        private string ParseMessage(string line)
        {
            if (line.Length > 4096) return null;
            try
            {
                var body = json.Deserialize<Dictionary<string, object>>(line);
                object kind, message;
                return body != null && body.TryGetValue("event", out kind) && Object.Equals(kind, "message") &&
                    body.TryGetValue("message", out message) ? message as string : null;
            }
            catch (ArgumentException) { return null; }
            catch (InvalidOperationException) { return null; }
        }
    }
}
