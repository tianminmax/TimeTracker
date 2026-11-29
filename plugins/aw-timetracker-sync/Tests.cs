using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading.Tasks;
using System.Xml.Linq;

namespace TimeTrackerSync
{
    static class Tests
    {
        internal static int Main(string[] args)
        {
            try { Run(args); return 0; }
            catch (Exception error)
            {
                Console.Error.WriteLine("{0}: {1}", error.GetType().FullName, error.Message);
                Console.Error.WriteLine(error.StackTrace);
                return 1;
            }
        }

        static void Run(string[] args)
        {
            var id = "6df27da2-8e76-40e9-86b7-cf327b11e450";
            var start = new DateTimeOffset(2026, 11, 27, 0, 0, 0, TimeSpan.Zero);
            var end = start.AddSeconds(30);
            const string stream = "aw-watcher-window_Desktop";
            var window = new[] { Record(193, start.AddSeconds(-5), 30, "C:\\Private\\Code.exe", null) };
            var afk = new[] {
                Record(1, start.AddSeconds(-1), 6, null, "not-afk"),
                Record(2, start.AddSeconds(5), 5, null, "afk"),
                Record(3, start.AddSeconds(10), 20, null, "not-afk")
            };
            var snapshot = Snapshot.Create(id, "Desktop", stream, start, end, window, afk);
            var bytes = snapshot.Encode();
            Check(snapshot.intervals.Select(i => i.sourceRecordId).SequenceEqual(new[] { "193:1", "193:3" }), "split IDs");
            Check(snapshot.intervals.All(i => i.label == "Code.exe" && i.subjectKey == "code.exe"), "only executable name");
            Check(snapshot.intervals[0].start == Wire.Iso(start) && snapshot.intervals[0].end == Wire.Iso(start.AddSeconds(5)) &&
                snapshot.intervals[1].start == Wire.Iso(start.AddSeconds(10)) &&
                snapshot.intervals[1].end == Wire.Iso(start.AddSeconds(25)), "AFK and coverage intersection");
            Check(!Encoding.UTF8.GetString(bytes).Contains("Private"), "private path excluded");
            Check(!snapshot.HasUntrackedWindows &&
                Snapshot.Create(id, "Desktop", stream, start, end, window, new[] { afk[1] }).HasUntrackedWindows,
                "reports partial AFK gaps");
            var clipped = Snapshot.Create(id, "Renamed", stream, start.AddSeconds(1), end.AddSeconds(1), window, afk);
            Check(clipped.deviceId == id && clipped.intervals.Select(i => i.sourceRecordId)
                .SequenceEqual(snapshot.intervals.Select(i => i.sourceRecordId)), "stable identity and IDs on retry");
            Fails(() => Snapshot.Create(id, "Desktop", stream, start, end, window, new Event[0]), "missing AFK");
            Check(Snapshot.Create(id, "Desktop", stream, start, end, window, new[] { afk[1] })
                .intervals.Count == 0, "all AFK");
            Console.WriteLine("PASS: AFK intersection, clipping, privacy, missing AFK and stable IDs");

            using (var fake = new TestDav())
            {
                var dav = new WebDav(fake.Root, "test", "fixture");
                fake.PutLegacy(id, bytes);
                var first = dav.Upload(id, bytes);
                var second = dav.Upload(id, bytes);
                Check(fake.Versions().Length == 2 && second.CompareTo(first) > 0, "monotonic versions");
                fake.Fault = "auth";
                Fails(() => dav.Upload(id, bytes), "authentication");
                fake.Fault = "put";
                Fails(() => dav.Upload(id, bytes), "interrupted upload");
                fake.Fault = "read";
                Fails(() => dav.Upload(id, bytes), "failed read-back");
                // The upload reached the server before the read-back failure.
                var recoverable = fake.Versions().OrderBy(x => x, StringComparer.Ordinal).Last();
                fake.Fault = "digest";
                Fails(() => dav.Upload(id, bytes), "wrong SHA-256");
                Check(fake.Versions().Contains(first) && fake.Versions().Contains(second) &&
                    fake.Deletes == 0 && fake.HasLegacy, "retains both old versions on failure");
                fake.Fault = null;
                var latest = dav.Upload(id, bytes);
                Check(fake.Versions().OrderBy(x => x, StringComparer.Ordinal).SequenceEqual(new[] { recoverable, latest }) && fake.HasLegacy,
                    "retains verified fallback and legacy file after recovery");
            }
            using (var offline = new TestDav())
            {
                var root = offline.Root;
                offline.Stop();
                Fails(() => new WebDav(root, "test", "fixture").Upload(id, bytes), "offline");
            }
            Console.WriteLine("PASS: HTTP versioned PUT/GET, auth failure, interrupted PUT, GET failure, checksum failure, offline, recovery and pruning");

            File.WriteAllBytes(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "windows-snapshot.json"), bytes);
            if (args.Contains("--live"))
            {
                var local = new ActivityWatch(new Settings { Api = "http://127.0.0.1:5600" }).Read(id, _ => {});
                Check(local.intervals.Count > 0, "live Windows watcher records");
                Console.WriteLine("PASS: real ActivityWatch API, {0} clipped intervals (local only)", local.intervals.Count);
            }
        }

        static Event Record(int id, DateTimeOffset start, double duration, string app, string status)
        {
            return new Event { id = id, timestamp = Wire.Iso(start), duration = duration,
                data = new EventData { app = app, status = status } };
        }

        static void Check(bool condition, string message)
        {
            if (!condition) throw new Exception("FAIL: " + message);
        }

        static void Fails(Action action, string message)
        {
            try { action(); }
            catch (SyncError) { return; }
            throw new Exception("FAIL: expected error for " + message);
        }

        sealed class TestDav : IDisposable
        {
            static readonly XNamespace Dav = "DAV:";
            readonly HttpListener listener = new HttpListener();
            readonly Task server;
            readonly Dictionary<string, byte[]> files = new Dictionary<string, byte[]>();
            readonly HashSet<string> directories = new HashSet<string>();
            internal Uri Root { get; private set; }
            internal volatile string Fault;
            internal int Deletes { get; private set; }
            string legacy;

            internal TestDav()
            {
                var port = new TcpListener(IPAddress.Loopback, 0);
                port.Start();
                Root = new Uri("http://127.0.0.1:" + ((IPEndPoint)port.LocalEndpoint).Port + "/");
                port.Stop();
                listener.Prefixes.Add(Root.AbsoluteUri);
                listener.Start();
                server = Task.Run(() => {
                    while (listener.IsListening)
                    {
                        HttpListenerContext request;
                        try { request = listener.GetContext(); }
                        catch (HttpListenerException) { break; }
                        catch (ObjectDisposedException) { break; }
                        Handle(request);
                    }
                });
            }

            internal void PutLegacy(string id, byte[] bytes)
            {
                legacy = "/devices/" + id + "/usage.json";
                files.Add(legacy, bytes);
            }

            internal bool HasLegacy { get { return legacy != null && files.ContainsKey(legacy); } }
            internal string[] Versions() { return files.Keys.Select(Path.GetFileName).Where(n => n.StartsWith("usage-")).ToArray(); }

            void Handle(HttpListenerContext context)
            {
                var request = context.Request;
                var response = context.Response;
                var path = request.Url.AbsolutePath;
                byte[] bytes = null;
                var status = 204;
                if (Fault == "auth" || request.Headers["Authorization"] != "Basic dGVzdDpmaXh0dXJl")
                    status = 401;
                else switch (request.HttpMethod)
                {
                    case "MKCOL":
                        status = directories.Add(path) ? 201 : 405;
                        break;
                    case "PROPFIND":
                        request.InputStream.CopyTo(Stream.Null);
                        var entries = new XElement(Dav + "multistatus", Entry(path, true));
                        if (request.Headers["Depth"] == "1")
                            entries.Add(files.Keys.Where(name => name.StartsWith(path)).Select(name => Entry(name, false)));
                        bytes = Encoding.UTF8.GetBytes(entries.ToString());
                        status = 207;
                        break;
                    case "PUT":
                        using (var content = new MemoryStream())
                        {
                            request.InputStream.CopyTo(content);
                            if (Fault == "put")
                            {
                                context.Response.Abort();
                                return;
                            }
                            if (request.Headers["If-None-Match"] != "*" || files.ContainsKey(path)) status = 412;
                            else
                            {
                                files.Add(path, Fault == "digest" ? new byte[] { 0 } : content.ToArray());
                                status = 201;
                            }
                        }
                        break;
                    case "GET":
                        if (Fault == "read") status = 503;
                        else status = files.TryGetValue(path, out bytes) ? 200 : 404;
                        break;
                    case "DELETE":
                        Deletes++;
                        status = files.Remove(path) ? 204 : 404;
                        break;
                    default:
                        status = 405;
                        break;
                }
                response.StatusCode = status;
                response.ContentLength64 = bytes == null ? 0 : bytes.Length;
                if (bytes != null) response.OutputStream.Write(bytes, 0, bytes.Length);
                response.Close();
            }

            static XElement Entry(string path, bool directory)
            {
                return new XElement(Dav + "response", new XElement(Dav + "href", path),
                    new XElement(Dav + "propstat", new XElement(Dav + "status", "HTTP/1.1 200 OK"),
                        new XElement(Dav + "prop", new XElement(Dav + "resourcetype",
                            directory ? new XElement(Dav + "collection") : null))));
            }

            internal void Stop() { listener.Stop(); server.Wait(); }
            public void Dispose() { listener.Close(); server.Wait(); }
        }
    }
}
