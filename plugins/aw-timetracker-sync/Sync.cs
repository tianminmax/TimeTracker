using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Web.Script.Serialization;
using System.Xml;
using System.Xml.Linq;

namespace TimeTrackerSync
{
    sealed class SyncError : Exception
    {
        internal readonly int Status;
        internal SyncError(string message, int status = 0) : base(message) { Status = status; }
    }

    sealed class Settings
    {
        public string Api { get; set; }
        public string ApiKey { get; set; }
        public string Address { get; set; }
        public string Directory { get; set; }
        public string Username { get; set; }
        public string Password { get; set; }

        internal Uri ApiRoot()
        {
            Uri uri;
            if (!Uri.TryCreate(Api, UriKind.Absolute, out uri) || !uri.IsLoopback ||
                uri.Scheme != "http" || uri.AbsolutePath != "/" || !Clean(uri))
                throw new SyncError("ActivityWatch 地址须为本机 HTTP 根地址，例如 http://127.0.0.1:5600。");
            return new Uri(uri, "api/0/");
        }

        internal Uri Collection()
        {
            Uri uri;
            if (!Uri.TryCreate(Address, UriKind.Absolute, out uri) || uri.Scheme != "https" ||
                uri.Host != "dav.jianguoyun.com" || !Clean(uri))
                throw new SyncError("请输入坚果云 HTTPS WebDAV 地址，地址中勿填账号或密码。");
            var segments = (Directory ?? "").Split('/').Where(s => s.Length > 0).ToArray();
            if (segments.Any(s => s == "." || s == ".." || s.Contains("\\") || s.Any(char.IsControl)))
                throw new SyncError("相对目录无效。");
            if (String.IsNullOrWhiteSpace(Username) || Username.Contains(":") ||
                Username.Any(char.IsControl) || String.IsNullOrEmpty(Password))
                throw new SyncError("请输入坚果云账号和应用密码。");
            var root = uri.AbsoluteUri.TrimEnd('/') + "/";
            if (segments.Length > 0) root += String.Join("/", segments.Select(Uri.EscapeDataString)) + "/";
            return new Uri(root);
        }

        static bool Clean(Uri uri)
        {
            return uri.UserInfo == "" && uri.Query == "" && uri.Fragment == "" && !uri.Authority.Contains("@");
        }
    }

    static class Wire
    {
        internal const int MaxSnapshot = 32 * 1024 * 1024;
        internal static readonly CultureInfo Culture = CultureInfo.InvariantCulture;
        internal static JavaScriptSerializer Json()
        {
            return new JavaScriptSerializer { MaxJsonLength = 64 * 1024 * 1024 };
        }
        internal static string Iso(DateTimeOffset time) { return time.UtcDateTime.ToString("o", Culture); }
        internal static string Digest(byte[] bytes)
        {
            using (var sha = SHA256.Create()) return BitConverter.ToString(sha.ComputeHash(bytes)).Replace("-", "").ToLowerInvariant();
        }

        internal static byte[] Request(Uri uri, string method, string auth, bool local, int limit,
            int[] expected, byte[] body = null, string depth = null)
        {
            var request = (HttpWebRequest)WebRequest.Create(uri);
            request.Method = method;
            request.AllowAutoRedirect = false;
            request.Timeout = local ? 5000 : 20000;
            request.ReadWriteTimeout = request.Timeout;
            if (local) request.Proxy = null;
            if (!String.IsNullOrEmpty(auth)) request.Headers[HttpRequestHeader.Authorization] = auth;
            if (depth != null) request.Headers["Depth"] = depth;
            if (method == "PUT") request.Headers[HttpRequestHeader.IfNoneMatch] = "*";
            try
            {
                if (body != null)
                {
                    request.ContentType = depth != null ? "application/xml; charset=utf-8" : "application/json";
                    request.ContentLength = body.Length;
                    using (var stream = request.GetRequestStream()) stream.Write(body, 0, body.Length);
                }
                using (var response = (HttpWebResponse)request.GetResponse())
                {
                    var status = (int)response.StatusCode;
                    if (!expected.Contains(status)) throw HttpError(method, status);
                    if (limit == 0) return new byte[0];
                    using (var stream = response.GetResponseStream())
                    using (var buffer = new MemoryStream())
                    {
                        var block = new byte[8192];
                        int count;
                        while ((count = stream.Read(block, 0, block.Length)) > 0)
                        {
                            if (buffer.Length + count > limit) throw new SyncError(method + " 的响应超过大小限制。");
                            buffer.Write(block, 0, count);
                        }
                        if (response.ContentLength >= 0 && buffer.Length != response.ContentLength)
                            throw new SyncError(method + " 的响应传输中断。");
                        return buffer.ToArray();
                    }
                }
            }
            catch (WebException error)
            {
                using (var response = error.Response as HttpWebResponse)
                {
                    if (response != null) throw HttpError(method, (int)response.StatusCode);
                }
                throw new SyncError(method + " 网络或 TLS 请求失败（" + error.Status + "）。");
            }
            catch (IOException) { throw new SyncError(method + " 传输中断。"); }
        }

        static SyncError HttpError(string method, int status)
        {
            return new SyncError(method + " HTTP " + status + (status == 401 || status == 403 ? "，请检查凭据和权限。" : "。"), status);
        }
    }

    sealed class Bucket
    {
        public string hostname { get; set; }
        public string type { get; set; }
    }

    sealed class Event
    {
        public object id { get; set; }
        public string timestamp { get; set; }
        public double duration { get; set; }
        public EventData data { get; set; }
    }

    sealed class EventData
    {
        public string app { get; set; }
        public string status { get; set; }
    }

    sealed class ActivityWatch
    {
        readonly Uri api;
        readonly string auth;

        internal ActivityWatch(Settings settings)
        {
            api = settings.ApiRoot();
            auth = String.IsNullOrEmpty(settings.ApiKey) ? null : "Bearer " + settings.ApiKey;
        }

        T Get<T>(string path)
        {
            var body = Wire.Request(new Uri(api, path), "GET", auth, true, 64 * 1024 * 1024, new[] { 200 });
            return Wire.Json().Deserialize<T>(Encoding.UTF8.GetString(body));
        }

        internal Snapshot Read(string device, Action<string> status)
        {
            var hostname = WaitForServer(status);
            var buckets = Get<Dictionary<string, Bucket>>("buckets/");
            var window = "aw-watcher-window_" + hostname;
            var afk = "aw-watcher-afk_" + hostname;
            if (!Matches(buckets, afk, "afkstatus", hostname))
                throw new SyncError("缺少本机 AFK 数据。请启动 aw-watcher-afk；已上传快照保留。");
            if (!Matches(buckets, window, "currentwindow", hostname))
                throw new SyncError("缺少本机窗口采集。请启动 aw-watcher-window。");

            var end = DateTimeOffset.UtcNow;
            var start = end.AddHours(-30 * 24);
            var query = "?start=" + Uri.EscapeDataString(Wire.Iso(start)) + "&end=" +
                Uri.EscapeDataString(Wire.Iso(end)) + "&limit=-1";
            return Snapshot.Create(device, hostname, window, start, end,
                Get<Event[]>(EventPath(window, query)), Get<Event[]>(EventPath(afk, query)));
        }

        static bool Matches(Dictionary<string, Bucket> buckets, string id, string type, string hostname)
        {
            Bucket bucket;
            return buckets.TryGetValue(id, out bucket) && bucket.type == type && bucket.hostname == hostname;
        }

        static string EventPath(string bucket, string query)
        {
            return "buckets/" + Uri.EscapeDataString(bucket) + "/events" + query;
        }

        string WaitForServer(Action<string> status)
        {
            var timer = System.Diagnostics.Stopwatch.StartNew();
            status("正在等待 ActivityWatch API…");
            while (true)
            {
                try
                {
                    var info = Get<Dictionary<string, object>>("info");
                    var hostname = info["hostname"] as string;
                    if (String.IsNullOrWhiteSpace(hostname) || (bool)info["testing"])
                        throw new SyncError("请连接正式 ActivityWatch 实例。", 400);
                    return hostname;
                }
                catch (SyncError error)
                {
                    if (error.Status != 0 && error.Status < 500) throw;
                    if (timer.Elapsed >= TimeSpan.FromSeconds(60))
                        throw new SyncError("ActivityWatch API 在等待时间内未就绪，请检查地址和服务器模块。");
                    Thread.Sleep(1000);
                }
            }
        }
    }

    sealed class Snapshot
    {
        public int version { get { return 1; } }
        public string deviceId { get; set; }
        public string displayName { get; set; }
        public string coverageStart { get; set; }
        public string coverageEnd { get; set; }
        public List<Interval> intervals { get; set; }
        internal bool HasUntrackedWindows { get; private set; }

        internal byte[] Encode()
        {
            var bytes = Encoding.UTF8.GetBytes(Wire.Json().Serialize(this));
            if (bytes.Length > Wire.MaxSnapshot) throw new SyncError("快照超过 32 MiB。");
            return bytes;
        }

        internal static Snapshot Create(string device, string hostname, string stream, DateTimeOffset start,
            DateTimeOffset end, Event[] windows, Event[] afk)
        {
            var states = Spans(afk.Where(e => e.data != null &&
                (e.data.status == "afk" || e.data.status == "not-afk")), start, end).ToList();
            if (states.Count == 0)
                throw new SyncError("最近 30 天没有有效 AFK 数据，已上传快照保留。");

            // Adjacent active events keep their IDs. For coverage checks they form one continuous span.
            var active = Merge(states.Where(s => s.Data.status == "not-afk"), false);
            var observed = Merge(states, true);

            var snapshot = new Snapshot {
                deviceId = device, displayName = hostname, coverageStart = Wire.Iso(start),
                coverageEnd = Wire.Iso(end), intervals = new List<Interval>()
            };
            var seen = new HashSet<string>(StringComparer.Ordinal);
            var first = 0;
            var firstObserved = 0;
            foreach (var window in Spans(windows.Where(e => e.data != null && !String.IsNullOrWhiteSpace(e.data.app)), start, end))
            {
                // Windows watchers report an executable name, or occasionally its path.
                var label = window.Data.app.Split('\\', '/').Last().Trim();
                if (label.Length == 0) continue;
                while (firstObserved < observed.Count && observed[firstObserved].End <= window.Start) firstObserved++;
                if (firstObserved == observed.Count || observed[firstObserved].Start > window.Start ||
                    observed[firstObserved].End < window.End) snapshot.HasUntrackedWindows = true;
                while (first < active.Count && active[first].End <= window.Start) first++;
                for (int i = first; i < active.Count && active[i].Start < window.End; i++)
                {
                    var state = active[i];
                    var key = window.Id + ":" + state.Id;
                    if (!seen.Add(key)) throw new SyncError("ActivityWatch 返回重复记录 ID。");
                    snapshot.intervals.Add(new Interval {
                        start = Wire.Iso(window.Start > state.Start ? window.Start : state.Start),
                        end = Wire.Iso(window.End < state.End ? window.End : state.End),
                        streamId = stream, sourceRecordId = key,
                        subjectKey = label.ToLowerInvariant(), label = label
                    });
                }
            }
            return snapshot;
        }

        static List<Span> Merge(IEnumerable<Span> source, bool joinAdjacent)
        {
            var merged = new List<Span>();
            foreach (var span in source)
            {
                var last = merged.LastOrDefault();
                if (last != null && (span.Start < last.End || (joinAdjacent && span.Start == last.End)))
                {
                    if (span.End > last.End) last.End = span.End;
                }
                else merged.Add(new Span { Start = span.Start, End = span.End, Id = span.Id });
            }
            return merged;
        }

        sealed class Span
        {
            internal DateTimeOffset Start, End;
            internal string Id;
            internal EventData Data;
        }

        static IEnumerable<Span> Spans(IEnumerable<Event> events, DateTimeOffset start, DateTimeOffset end)
        {
            var spans = new List<Span>();
            foreach (var record in events)
            {
                if (record.duration <= 0) continue;
                var from = DateTimeOffset.Parse(record.timestamp, Wire.Culture);
                // Preserve sub-millisecond precision on .NET Framework.
                var until = from.AddTicks(checked((long)Math.Round(record.duration * TimeSpan.TicksPerSecond)));
                var left = from < start ? start : from;
                var right = until > end ? end : until;
                if (left >= right) continue;
                if (!(record.id is int) && !(record.id is long))
                    throw new SyncError("ActivityWatch 返回了无效记录 ID。");
                spans.Add(new Span { Start = left, End = right, Id = Convert.ToString(record.id, Wire.Culture), Data = record.data });
            }
            return spans.OrderBy(s => s.Start).ThenBy(s => s.Id, StringComparer.Ordinal);
        }
    }

    sealed class Interval
    {
        public string start { get; set; }
        public string end { get; set; }
        public string streamId { get; set; }
        public string sourceRecordId { get; set; }
        public string subjectKey { get; set; }
        public string label { get; set; }
    }

    sealed class WebDav
    {
        static readonly Regex Revision = new Regex(
            @"\Ausage-([0-9]{19})-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}-([0-9a-f]{64})\.json\z",
            RegexOptions.CultureInvariant);
        static readonly byte[] Properties = Encoding.UTF8.GetBytes(
            "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/></d:prop></d:propfind>");
        static readonly XNamespace Dav = "DAV:";
        readonly Uri devices;
        readonly string auth;

        internal WebDav(Uri collection, string username, string password)
        {
            devices = new Uri(collection, "devices/");
            auth = "Basic " + Convert.ToBase64String(Encoding.UTF8.GetBytes(username + ":" + password));
        }

        byte[] Request(Uri uri, string method, int limit, int[] expected, byte[] body = null, string depth = null)
        {
            try { return Wire.Request(uri, method, auth, false, limit, expected, body, depth); }
            catch (SyncError error) { throw new SyncError("WebDAV " + error.Message, error.Status); }
        }

        internal string Upload(string id, byte[] bytes)
        {
            Guid device;
            if (!Guid.TryParseExact(id, "D", out device) || device.ToString() != id)
                throw new SyncError("设备 ID 无效。");
            EnsureCollection(devices);
            var directory = new Uri(devices, id + "/");
            EnsureCollection(directory);
            var existing = ListRevisions(directory);
            var version = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            if (existing.Count > 0)
            {
                long previous;
                if (!long.TryParse(Revision.Match(existing[0]).Groups[1].Value, out previous) || previous == long.MaxValue)
                    throw new SyncError("WebDAV 快照版本号超出支持范围。");
                version = Math.Max(version, previous + 1);
            }

            var hash = Wire.Digest(bytes);
            var name = "usage-" + version.ToString("D19", Wire.Culture) + "-" + Guid.NewGuid() + "-" + hash + ".json";
            var next = new Uri(directory, name);
            Request(next, "PUT", 0, new[] { 200, 201, 204 }, bytes);
            Verify(next, hash);
            if (existing.Count > 1) Prune(directory, existing, id);
            return name;
        }

        void Verify(Uri file, string hash)
        {
            var bytes = Request(file, "GET", Wire.MaxSnapshot, new[] { 200 });
            if (Wire.Digest(bytes) != hash) throw new SyncError("WebDAV 快照读回 SHA-256 校验失败。");
        }

        void Prune(Uri directory, List<string> existing, string id)
        {
            // Verify an older Android-compatible snapshot before removing any history.
            string previous;
            try { previous = existing.FirstOrDefault(name => IsReadable(new Uri(directory, name), name, id)); }
            catch (SyncError) { return; }
            if (previous == null) return;
            foreach (var name in existing.Where(name => name != previous))
            {
                try { Request(new Uri(directory, name), "DELETE", 0, new[] { 200, 204 }); }
                catch (SyncError error) { if (error.Status != 404) break; }
            }
        }

        bool IsReadable(Uri file, string name, string id)
        {
            try
            {
                var bytes = Request(file, "GET", Wire.MaxSnapshot, new[] { 200 });
                if (Wire.Digest(bytes) != Revision.Match(name).Groups[2].Value) return false;
                var document = Wire.Json().Deserialize<Dictionary<string, object>>(new UTF8Encoding(false, true).GetString(bytes));
                if (!Object.Equals(document["version"], 1) || !Object.Equals(document["deviceId"], id) ||
                    !(document["displayName"] is string)) return false;
                var rangeStart = DateTimeOffset.Parse((string)document["coverageStart"], Wire.Culture);
                var rangeEnd = DateTimeOffset.Parse((string)document["coverageEnd"], Wire.Culture);
                var keys = new HashSet<Tuple<string, string>>();
                return rangeStart < rangeEnd && ((System.Collections.IEnumerable)document["intervals"])
                    .Cast<Dictionary<string, object>>().All(interval => {
                        var start = DateTimeOffset.Parse((string)interval["start"], Wire.Culture);
                        var end = DateTimeOffset.Parse((string)interval["end"], Wire.Culture);
                        var stream = (string)interval["streamId"];
                        var record = (string)interval["sourceRecordId"];
                        return rangeStart <= start && start < end && end <= rangeEnd &&
                            !String.IsNullOrWhiteSpace(stream) && !String.IsNullOrWhiteSpace(record) &&
                            !String.IsNullOrWhiteSpace((string)interval["subjectKey"]) &&
                            interval["label"] is string && keys.Add(Tuple.Create(stream, record));
                    });
            }
            catch (Exception error)
            {
                var transfer = error as SyncError;
                if ((transfer != null && transfer.Status == 404) || error is ArgumentException || error is FormatException ||
                    error is KeyNotFoundException || error is InvalidCastException ||
                    error is NullReferenceException || error is InvalidOperationException || error is OverflowException)
                    return false;
                throw;
            }
        }

        void EnsureCollection(Uri uri)
        {
            try { Request(uri, "MKCOL", 0, new[] { 201 }); }
            catch (SyncError error)
            {
                if (error.Status != 405) throw;
                if (!Entries(uri, "0").Any(entry => entry.Item2 && entry.Item1.AbsolutePath.TrimEnd('/') == uri.AbsolutePath.TrimEnd('/')))
                    throw new SyncError("WebDAV 未确认所需目录。");
            }
        }

        List<string> ListRevisions(Uri directory)
        {
            return Entries(directory, "1").Where(entry => !entry.Item2)
                .Select(entry => entry.Item1.AbsolutePath)
                .Where(path => path.StartsWith(directory.AbsolutePath, StringComparison.Ordinal))
                .Select(path => path.Substring(directory.AbsolutePath.Length))
                .Where(name => Revision.IsMatch(name)).Distinct(StringComparer.Ordinal)
                .OrderByDescending(name => name, StringComparer.Ordinal).ToList();
        }

        List<Tuple<Uri, bool>> Entries(Uri directory, string depth)
        {
            var bytes = Request(directory, "PROPFIND", 2 * 1024 * 1024, new[] { 207 }, Properties, depth);
            try
            {
                using (var reader = XmlReader.Create(new MemoryStream(bytes), new XmlReaderSettings {
                    DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null, MaxCharactersInDocument = 2 * 1024 * 1024
                }))
                {
                    var root = XDocument.Load(reader).Root;
                    if (root == null || root.Name != Dav + "multistatus") throw new XmlException();
                    var entries = new List<Tuple<Uri, bool>>();
                    foreach (var response in root.Elements(Dav + "response"))
                    {
                        Uri uri;
                        if (!Uri.TryCreate(directory, (string)response.Element(Dav + "href"), out uri) ||
                            uri.Scheme != directory.Scheme || uri.Host != directory.Host || uri.Port != directory.Port ||
                            uri.UserInfo != "" || uri.Query != "" || uri.Fragment != "") continue;
                        var type = response.Elements(Dav + "propstat")
                            .Where(p => Regex.IsMatch((string)p.Element(Dav + "status") ?? "", @"^\s*HTTP/\S+\s+200(?:\s|$)"))
                            .SelectMany(p => p.Elements(Dav + "prop")).SelectMany(p => p.Elements(Dav + "resourcetype"));
                        entries.Add(Tuple.Create(uri, type.Any(t => t.Element(Dav + "collection") != null)));
                    }
                    return entries;
                }
            }
            catch (XmlException) { throw new SyncError("WebDAV PROPFIND 响应格式无效。"); }
        }
    }
}
