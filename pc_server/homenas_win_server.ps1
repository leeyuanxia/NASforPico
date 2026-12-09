# HomeNAS Spatial Cinema - Zero-Dependency Windows Native Server (.NET Framework 4.x TcpListener)
# Runs on ANY Windows 10/11 PC without installing Python or third-party runtimes!
param(
    [int]$Port = 0
)

$ErrorActionPreference = 'Stop'
$baseDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$configPath = Join-Path $baseDir 'homenas_config.json'

function New-RandomDigits([int]$len) {
    $rng = New-Object System.Security.Cryptography.RNGCryptoServiceProvider
    $bytes = New-Object byte[] $len
    $rng.GetBytes($bytes)
    $sb = New-Object System.Text.StringBuilder
    foreach ($b in $bytes) { [void]$sb.Append($b % 10) }
    return $sb.ToString()
}

function New-RandomHex([int]$byteLen) {
    $rng = New-Object System.Security.Cryptography.RNGCryptoServiceProvider
    $bytes = New-Object byte[] $byteLen
    $rng.GetBytes($bytes)
    return ([BitConverter]::ToString($bytes) -replace '-', '').ToLower()
}

$cfg = $null
if (Test-Path $configPath) {
    try { $cfg = Get-Content $configPath -Raw -Encoding UTF8 | ConvertFrom-Json } catch { $cfg = $null }
}
if ($null -eq $cfg) {
    $cfg = [PSCustomObject]@{
        port     = 8080
        password = New-RandomDigits 6
        secret   = New-RandomHex 32
        readonly = $true
    }
    $cfg | ConvertTo-Json | Set-Content -Path $configPath -Encoding UTF8
}
if ($Port -gt 0) { $listenPort = $Port } elseif ($env:HOMENAS_PORT) { $listenPort = [int]$env:HOMENAS_PORT } elseif ($cfg.port) { $listenPort = [int]$cfg.port } else { $listenPort = 8080 }
$password = [string]$cfg.password
$secret = [string]$cfg.secret

$csharp = @'
using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

public sealed class HomeNasWinServer
{
    private readonly int _port;
    private readonly string _password;
    private readonly byte[] _secret;
    private readonly string[] _lanIps;
    private readonly string _configPath;
    private readonly TcpListener _listener;
    private volatile bool _running = true;

    private static readonly HashSet<string> VideoExts = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        { "mp4","mkv","mov","avi","wmv","flv","webm","m4v","ts","m2ts","mts","mpg","mpeg","3gp","rmvb" };
    private static readonly HashSet<string> ImageExts = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        { "jpg","jpeg","png","webp","bmp","gif","heic","heif","avif","tif","tiff" };
    private static readonly HashSet<string> AudioExts = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        { "mp3","flac","wav","aac","m4a","ogg","opus","wma","ape","alac","aiff" };
    private static readonly HashSet<string> TextExts = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        { "txt","md","markdown","json","xml","yaml","yml","ini","cfg","conf","log","csv","srt","ass","ssa","vtt","lrc","nfo","py","kt","java","js","ts","html","css","sh","bat" };

    public HomeNasWinServer(int port, string password, string secret, string[] lanIps, string configPath)
    {
        _port = port;
        _password = password;
        _secret = Encoding.UTF8.GetBytes(secret);
        _lanIps = lanIps;
        _configPath = configPath;
        _listener = new TcpListener(IPAddress.Any, port);
    }

    public void Run()
    {
        _listener.Start();
        Console.CancelKeyPress += (s, e) => { e.Cancel = true; Stop(); };
        while (_running)
        {
            try
            {
                var client = _listener.AcceptTcpClient();
                ThreadPool.QueueUserWorkItem(_ => HandleClient(client));
            }
            catch (SocketException)
            {
                if (!_running) break;
            }
            catch (ObjectDisposedException)
            {
                break;
            }
        }
    }

    public void Stop()
    {
        _running = false;
        try { _listener.Stop(); } catch { }
    }

    private static long UnixNow()
    {
        return (long)(DateTime.UtcNow - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds;
    }

    private string SignToken(string kind, string payload, long ttlSec)
    {
        long exp = UnixNow() + ttlSec;
        byte[] msg = Encoding.UTF8.GetBytes(kind + "|" + exp + "|" + payload);
        using (var hmac = new HMACSHA256(_secret))
        {
            byte[] hash = hmac.ComputeHash(msg);
            string hex = BitConverter.ToString(hash).Replace("-", "").ToLowerInvariant().Substring(0, 32);
            return exp + "." + hex;
        }
    }

    private bool VerifyToken(string kind, string payload, string token)
    {
        if (string.IsNullOrEmpty(token)) return false;
        int dot = token.IndexOf('.');
        if (dot <= 0) return false;
        long exp;
        if (!long.TryParse(token.Substring(0, dot), out exp)) return false;
        if (exp < UnixNow()) return false;
        string sig = token.Substring(dot + 1);
        using (var hmac = new HMACSHA256(_secret))
        {
            byte[] hash = hmac.ComputeHash(Encoding.UTF8.GetBytes(kind + "|" + exp + "|" + payload));
            string expected = BitConverter.ToString(hash).Replace("-", "").ToLowerInvariant().Substring(0, 32);
            return SlowEquals(sig, expected);
        }
    }

    private static bool SlowEquals(string a, string b)
    {
        if (a == null || b == null || a.Length != b.Length) return false;
        int diff = 0;
        for (int i = 0; i < a.Length; i++) diff |= a[i] ^ b[i];
        return diff == 0;
    }

    private static string FormatBytes(long n)
    {
        if (n < 1024) return n + " B";
        string[] units = { "KB", "MB", "GB", "TB" };
        double v = n;
        for (int i = 0; i < units.Length; i++)
        {
            v /= 1024.0;
            if (v < 1024.0 || i == units.Length - 1)
                return v < 100.0 ? v.ToString("0.0") + " " + units[i] : v.ToString("0") + " " + units[i];
        }
        return n + " B";
    }

    private static void Classify(string name, bool isDir, out string kind, out string ext)
    {
        if (isDir) { kind = "dir"; ext = ""; return; }
        int idx = name.LastIndexOf('.');
        ext = idx >= 0 && idx < name.Length - 1 ? name.Substring(idx + 1).ToLowerInvariant() : "";
        if (VideoExts.Contains(ext)) kind = "video";
        else if (ImageExts.Contains(ext)) kind = "image";
        else if (AudioExts.Contains(ext)) kind = "audio";
        else if (TextExts.Contains(ext)) kind = "text";
        else if (ext == "pdf") kind = "pdf";
        else kind = "file";
    }

    private static string GuessMime(string path)
    {
        string ext = Path.GetExtension(path).ToLowerInvariant();
        switch (ext)
        {
            case ".mkv": return "video/x-matroska";
            case ".mp4": case ".m4v": return "video/mp4";
            case ".mov": return "video/quicktime";
            case ".webm": return "video/webm";
            case ".ts": case ".m2ts": return "video/mp2t";
            case ".avi": return "video/x-msvideo";
            case ".flv": return "video/x-flv";
            case ".mp3": return "audio/mpeg";
            case ".flac": return "audio/flac";
            case ".wav": return "audio/wav";
            case ".m4a": case ".aac": return "audio/mp4";
            case ".ogg": return "audio/ogg";
            case ".opus": return "audio/opus";
            case ".jpg": case ".jpeg": return "image/jpeg";
            case ".png": return "image/png";
            case ".webp": return "image/webp";
            case ".gif": return "image/gif";
            case ".bmp": return "image/bmp";
            case ".pdf": return "application/pdf";
            case ".srt": return "application/x-subrip";
            case ".ass": case ".ssa": return "text/x-ssa";
            case ".vtt": return "text/vtt";
            default: return "application/octet-stream";
        }
    }

    private static Dictionary<string, string> ParseQuery(string qs)
    {
        var map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        if (string.IsNullOrEmpty(qs)) return map;
        foreach (string part in qs.TrimStart('?').Split('&'))
        {
            if (string.IsNullOrEmpty(part)) continue;
            int eq = part.IndexOf('=');
            string k = eq >= 0 ? Uri.UnescapeDataString(part.Substring(0, eq).Replace('+', ' ')) : Uri.UnescapeDataString(part.Replace('+', ' '));
            string v = eq >= 0 ? Uri.UnescapeDataString(part.Substring(eq + 1).Replace('+', ' ')) : "";
            map[k] = v;
        }
        return map;
    }

    private bool IsAuthed(Dictionary<string, string> headers)
    {
        string cookieHdr;
        if (!headers.TryGetValue("cookie", out cookieHdr) || string.IsNullOrEmpty(cookieHdr)) return false;
        foreach (string seg in cookieHdr.Split(';'))
        {
            string s = seg.Trim();
            if (s.StartsWith("nas_session=", StringComparison.Ordinal))
            {
                return VerifyToken("session", "homenas", s.Substring("nas_session=".Length).Trim());
            }
        }
        return false;
    }

    private static string ReadLineAscii(Stream stream)
    {
        var ms = new MemoryStream();
        int prev = -1;
        while (true)
        {
            int b = stream.ReadByte();
            if (b < 0) break;
            if (b == '\n')
            {
                byte[] arr = ms.ToArray();
                int len = arr.Length;
                if (len > 0 && arr[len - 1] == '\r') len--;
                return Encoding.UTF8.GetString(arr, 0, len);
            }
            ms.WriteByte((byte)b);
            if (ms.Length > 32768) break;
            prev = b;
        }
        if (ms.Length == 0 && prev < 0) return null;
        return Encoding.UTF8.GetString(ms.ToArray());
    }

    private static void WriteHeaders(Stream s, int code, string reason, string contentType, long contentLength, Dictionary<string, string> extra = null)
    {
        var sb = new StringBuilder();
        sb.Append("HTTP/1.1 ").Append(code).Append(' ').Append(reason).Append("\r\n");
        if (!string.IsNullOrEmpty(contentType)) sb.Append("Content-Type: ").Append(contentType).Append("\r\n");
        sb.Append("Content-Length: ").Append(contentLength).Append("\r\n");
        sb.Append("Connection: close\r\n");
        if (extra != null)
        {
            foreach (var kv in extra) sb.Append(kv.Key).Append(": ").Append(kv.Value).Append("\r\n");
        }
        sb.Append("\r\n");
        byte[] head = Encoding.ASCII.GetBytes(sb.ToString());
        s.Write(head, 0, head.Length);
    }

    private static void SendJson(Stream s, int code, object obj, Dictionary<string, string> extra = null)
    {
        var js = new JavaScriptSerializer { MaxJsonLength = 64 * 1024 * 1024 };
        byte[] body = Encoding.UTF8.GetBytes(js.Serialize(obj));
        string reason = code == 200 ? "OK" : code == 401 ? "Unauthorized" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" : "Error";
        WriteHeaders(s, code, reason, "application/json; charset=utf-8", body.Length, extra);
        s.Write(body, 0, body.Length);
    }

    private void HandleClient(TcpClient client)
    {
        using (client)
        {
            client.ReceiveTimeout = 15000;
            client.SendTimeout = 60000;
            try
            {
                using (NetworkStream stream = client.GetStream())
                {
                    string reqLine = ReadLineAscii(stream);
                    if (string.IsNullOrWhiteSpace(reqLine)) return;
                    string[] parts = reqLine.Split(' ');
                    if (parts.Length < 2) return;
                    string method = parts[0].ToUpperInvariant();
                    string rawTarget = parts[1];

                    var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                    while (true)
                    {
                        string line = ReadLineAscii(stream);
                        if (string.IsNullOrEmpty(line)) break;
                        int colon = line.IndexOf(':');
                        if (colon > 0)
                        {
                            headers[line.Substring(0, colon).Trim().ToLowerInvariant()] = line.Substring(colon + 1).Trim();
                        }
                    }

                    int qIdx = rawTarget.IndexOf('?');
                    string route = qIdx >= 0 ? rawTarget.Substring(0, qIdx) : rawTarget;
                    var qs = ParseQuery(qIdx >= 0 ? rawTarget.Substring(qIdx + 1) : "");

                    if (method == "POST")
                    {
                        HandlePost(stream, route, headers);
                        return;
                    }
                    if (method == "GET" || method == "HEAD")
                    {
                        HandleGet(stream, route, qs, headers, method == "HEAD");
                        return;
                    }
                    SendJson(stream, 405, new { error = "Method Not Allowed" });
                }
            }
            catch { }
        }
    }

    private void HandlePost(Stream stream, string route, Dictionary<string, string> headers)
    {
        if (route == "/api/login")
        {
            int len = 0;
            string cl;
            if (headers.TryGetValue("content-length", out cl)) int.TryParse(cl, out len);
            if (len < 0 || len > 65536) { SendJson(stream, 413, new { error = "请求过大" }); return; }
            byte[] buf = new byte[len];
            int read = 0;
            while (read < len)
            {
                int n = stream.Read(buf, read, len - read);
                if (n <= 0) break;
                read += n;
            }
            var js = new JavaScriptSerializer();
            string pwd = "";
            try
            {
                var d = js.Deserialize<Dictionary<string, object>>(Encoding.UTF8.GetString(buf, 0, read));
                if (d != null && d.ContainsKey("password") && d["password"] != null) pwd = d["password"].ToString().Trim();
            }
            catch { }

            if (!SlowEquals(pwd, _password))
            {
                SendJson(stream, 401, new { error = "访问密码错误，请核对电脑端窗口显示的 6 位密码" });
                return;
            }
            string tok = SignToken("session", "homenas", 30L * 86400L);
            var extra = new Dictionary<string, string>
            {
                { "Set-Cookie", "nas_session=" + tok + "; Path=/; Max-Age=2592000; HttpOnly; SameSite=Lax" }
            };
            SendJson(stream, 200, new { ok = true, readonly_flag = true, @readonly = true }, extra);
            return;
        }
        if (route == "/api/logout")
        {
            var extra = new Dictionary<string, string> { { "Set-Cookie", "nas_session=; Path=/; Max-Age=0; HttpOnly" } };
            SendJson(stream, 200, new { ok = true }, extra);
            return;
        }
        SendJson(stream, 404, new { error = "未知接口" });
    }

    private void HandleGet(Stream stream, string route, Dictionary<string, string> qs, Dictionary<string, string> headers, bool headOnly)
    {
        if (route == "/")
        {
            var sb = new StringBuilder();
            foreach (string ip in _lanIps) sb.Append("<li><code>http://").Append(ip).Append(':').Append(_port).Append("</code></li>");
            string html = "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'><title>HomeNAS 空间影院 · 电脑端服务</title>"
                + "<style>body{font-family:'Microsoft YaHei',sans-serif;background:#0d1320;color:#eef2ff;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0}"
                + ".card{background:#151e30;border:1px solid #2b3a58;border-radius:18px;padding:28px 34px;max-width:520px}"
                + "code{background:#0b101b;padding:3px 8px;border-radius:6px;color:#7cc4ff}.ok{color:#5be49b;font-weight:600}</style></head><body><div class='card'>"
                + "<h2>HomeNAS 空间影院 · 电脑端服务</h2><p class='ok'>● 服务运行正常（Windows 原生零依赖引擎 · 支持 4K 流式播放）</p>"
                + "<p>主机名：<code>" + Environment.MachineName + "</code> · 端口：<code>" + _port + "</code></p>"
                + "<p>请在 PICO 头显中输入以下局域网地址：</p><ul>" + sb + "</ul></div></body></html>";
            byte[] data = Encoding.UTF8.GetBytes(html);
            WriteHeaders(stream, 200, "OK", "text/html; charset=utf-8", data.Length);
            if (!headOnly) stream.Write(data, 0, data.Length);
            return;
        }

        if (route == "/api/ping")
        {
            SendJson(stream, 200, new { ok = true, version = "1.0", host = Environment.MachineName });
            return;
        }

        if (route == "/api/me")
        {
            SendJson(stream, 200, new { authed = IsAuthed(headers), @readonly = true });
            return;
        }

        if (route == "/api/roots")
        {
            if (!IsAuthed(headers)) { SendJson(stream, 401, new { error = "未登录" }); return; }
            var drives = new List<object>();
            foreach (var d in DriveInfo.GetDrives())
            {
                try
                {
                    if (!d.IsReady) continue;
                    string letter = d.Name.TrimEnd('\\');
                    string lbl = string.IsNullOrWhiteSpace(d.VolumeLabel) ? ("本地磁盘 (" + letter + ")") : d.VolumeLabel;
                    drives.Add(new { name = letter, label = lbl, path = d.RootDirectory.FullName, total = d.TotalSize, free = d.AvailableFreeSpace });
                }
                catch { }
            }
            var quick = new List<object>();
            string user = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            var qDefs = new[] {
                Tuple.Create("视频", Environment.GetFolderPath(Environment.SpecialFolder.MyVideos)),
                Tuple.Create("下载", Path.Combine(user, "Downloads")),
                Tuple.Create("图片", Environment.GetFolderPath(Environment.SpecialFolder.MyPictures)),
                Tuple.Create("音乐", Environment.GetFolderPath(Environment.SpecialFolder.MyMusic)),
                Tuple.Create("桌面", Environment.GetFolderPath(Environment.SpecialFolder.Desktop)),
                Tuple.Create("文档", Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments)),
            };
            foreach (var q in qDefs)
            {
                if (!string.IsNullOrEmpty(q.Item2) && Directory.Exists(q.Item2))
                    quick.Add(new { name = q.Item1, path = q.Item2 });
            }
            SendJson(stream, 200, new { drives, quick, host = Environment.MachineName, @readonly = true });
            return;
        }

        if (route == "/api/list")
        {
            if (!IsAuthed(headers)) { SendJson(stream, 401, new { error = "未登录" }); return; }
            string reqPath = qs.ContainsKey("path") ? qs["path"] : "";
            string sort = qs.ContainsKey("sort") ? qs["sort"] : "name";
            bool desc = qs.ContainsKey("desc") && qs["desc"] == "1";
            bool showHidden = qs.ContainsKey("hidden") && qs["hidden"] == "1";
            if (string.IsNullOrWhiteSpace(reqPath))
            {
                var first = DriveInfo.GetDrives().FirstOrDefault(d => { try { return d.IsReady; } catch { return false; } });
                reqPath = first != null ? first.RootDirectory.FullName : Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            }
            if (!Directory.Exists(reqPath)) { SendJson(stream, 404, new { error = "目录不存在：" + reqPath }); return; }

            var di = new DirectoryInfo(reqPath);
            var dirs = new List<Dictionary<string, object>>();
            var files = new List<Dictionary<string, object>>();
            long totalSize = 0;
            try
            {
                foreach (var sub in di.EnumerateFileSystemInfos())
                {
                    try
                    {
                        bool hidden = (sub.Attributes & (FileAttributes.Hidden | FileAttributes.System)) != 0 || sub.Name.StartsWith(".");
                        if (!showHidden && hidden) continue;
                        bool isDir = (sub.Attributes & FileAttributes.Directory) != 0;
                        long sz = isDir ? 0 : ((FileInfo)sub).Length;
                        long mtime = (long)(sub.LastWriteTimeUtc - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds;
                        string kind, ext;
                        Classify(sub.Name, isDir, out kind, out ext);
                        totalSize += sz;
                        var item = new Dictionary<string, object> {
                            { "name", sub.Name }, { "path", sub.FullName }, { "dir", isDir },
                            { "size", sz }, { "sizeText", isDir ? "" : FormatBytes(sz) },
                            { "mtime", mtime }, { "kind", kind }, { "ext", ext }, { "rel", "" }
                        };
                        if (isDir) dirs.Add(item); else files.Add(item);
                    }
                    catch { }
                }
            }
            catch (UnauthorizedAccessException) { SendJson(stream, 403, new { error = "没有权限访问该目录" }); return; }

            Comparison<Dictionary<string, object>> cmp = (a, b) => {
                int r;
                if (sort == "size") r = ((long)a["size"]).CompareTo((long)b["size"]);
                else if (sort == "mtime") r = ((long)a["mtime"]).CompareTo((long)b["mtime"]);
                else r = StringComparer.OrdinalIgnoreCase.Compare((string)a["name"], (string)b["name"]);
                return desc ? -r : r;
            };
            dirs.Sort(cmp);
            files.Sort(cmp);
            dirs.AddRange(files);

            var crumbs = new List<object>();
            var stack = new Stack<DirectoryInfo>();
            for (var cur = di; cur != null; cur = cur.Parent) stack.Push(cur);
            while (stack.Count > 0)
            {
                var c = stack.Pop();
                crumbs.Add(new { name = c.Name.TrimEnd('\\'), path = c.FullName });
            }
            SendJson(stream, 200, new {
                path = di.FullName,
                parent = di.Parent != null ? di.Parent.FullName : "",
                crumbs,
                entries = dirs,
                count = dirs.Count,
                totalSize,
                totalSizeText = FormatBytes(totalSize),
                @readonly = true
            });
            return;
        }

        if (route == "/api/search")
        {
            if (!IsAuthed(headers)) { SendJson(stream, 401, new { error = "未登录" }); return; }
            string reqPath = qs.ContainsKey("path") ? qs["path"] : "";
            string q = qs.ContainsKey("q") ? qs["q"].Trim() : "";
            if (string.IsNullOrEmpty(reqPath) || string.IsNullOrEmpty(q) || !Directory.Exists(reqPath))
            {
                SendJson(stream, 200, new { results = new object[0], count = 0, truncated = false });
                return;
            }
            var results = new List<object>();
            bool truncated = false;
            var queue = new Queue<string>();
            queue.Enqueue(reqPath);
            DateTime deadline = DateTime.UtcNow.AddSeconds(8);
            while (queue.Count > 0 && results.Count < 300)
            {
                if (DateTime.UtcNow > deadline) { truncated = true; break; }
                string cur = queue.Dequeue();
                try
                {
                    foreach (var sub in new DirectoryInfo(cur).EnumerateFileSystemInfos())
                    {
                        if (sub.Name.StartsWith(".") || sub.Name.Equals("$RECYCLE.BIN", StringComparison.OrdinalIgnoreCase)) continue;
                        bool isDir = (sub.Attributes & FileAttributes.Directory) != 0;
                        if (isDir) queue.Enqueue(sub.FullName);
                        if (sub.Name.IndexOf(q, StringComparison.OrdinalIgnoreCase) >= 0)
                        {
                            long sz = isDir ? 0 : ((FileInfo)sub).Length;
                            long mtime = (long)(sub.LastWriteTimeUtc - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds;
                            string kind, ext;
                            Classify(sub.Name, isDir, out kind, out ext);
                            string rel = cur.Length > reqPath.Length ? cur.Substring(reqPath.Length).TrimStart('\\') : "";
                            results.Add(new { name = sub.Name, path = sub.FullName, dir = isDir, size = sz, sizeText = isDir ? "" : FormatBytes(sz), mtime, kind, ext, rel });
                            if (results.Count >= 300) { truncated = true; break; }
                        }
                    }
                }
                catch { }
            }
            SendJson(stream, 200, new { results, count = results.Count, truncated });
            return;
        }

        if (route == "/api/text")
        {
            if (!IsAuthed(headers)) { SendJson(stream, 401, new { error = "未登录" }); return; }
            string reqPath = qs.ContainsKey("path") ? qs["path"] : "";
            if (!File.Exists(reqPath)) { SendJson(stream, 404, new { error = "文件不存在" }); return; }
            const int maxBytes = 512 * 1024;
            var fi = new FileInfo(reqPath);
            byte[] buf = new byte[Math.Min(fi.Length, maxBytes)];
            using (var fs = File.OpenRead(reqPath)) fs.Read(buf, 0, buf.Length);
            string txt = Encoding.UTF8.GetString(buf);
            SendJson(stream, 200, new { text = txt, truncated = fi.Length > maxBytes });
            return;
        }

        if (route == "/api/share")
        {
            if (!IsAuthed(headers)) { SendJson(stream, 401, new { error = "未登录" }); return; }
            string reqPath = qs.ContainsKey("path") ? qs["path"] : "";
            if (!File.Exists(reqPath)) { SendJson(stream, 404, new { error = "文件不存在" }); return; }
            SendJson(stream, 200, new { sig = SignToken("share", reqPath, 86400) });
            return;
        }

        if (route == "/api/thumb")
        {
            if (!IsAuthed(headers)) { SendJson(stream, 401, new { error = "未登录" }); return; }
            string reqPath = qs.ContainsKey("path") ? qs["path"] : "";
            int w = 320;
            if (qs.ContainsKey("w")) int.TryParse(qs["w"], out w);
            w = Math.Max(64, Math.Min(1024, w));
            if (!File.Exists(reqPath)) { SendJson(stream, 404, new { error = "文件不存在" }); return; }
            try
            {
                using (var img = Image.FromFile(reqPath))
                {
                    double scale = Math.Min(1.0, (double)w / Math.Max(img.Width, img.Height));
                    int nw = Math.Max(1, (int)Math.Round(img.Width * scale));
                    int nh = Math.Max(1, (int)Math.Round(img.Height * scale));
                    using (var bmp = new Bitmap(nw, nh))
                    using (var g = Graphics.FromImage(bmp))
                    {
                        g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                        g.DrawImage(img, 0, 0, nw, nh);
                        using (var ms = new MemoryStream())
                        {
                            bmp.Save(ms, ImageFormat.Jpeg);
                            byte[] jpg = ms.ToArray();
                            WriteHeaders(stream, 200, "OK", "image/jpeg", jpg.Length);
                            if (!headOnly) stream.Write(jpg, 0, jpg.Length);
                            return;
                        }
                    }
                }
            }
            catch
            {
                WriteHeaders(stream, 204, "No Content", null, 0);
                return;
            }
        }

        if (route == "/api/raw")
        {
            string reqPath = qs.ContainsKey("path") ? qs["path"] : "";
            string sig = qs.ContainsKey("sig") ? qs["sig"] : "";
            bool dl = qs.ContainsKey("dl") && qs["dl"] == "1";
            if (!IsAuthed(headers) && !VerifyToken("share", reqPath, sig))
            {
                SendJson(stream, 401, new { error = "未授权访问" });
                return;
            }
            if (!File.Exists(reqPath)) { SendJson(stream, 404, new { error = "文件不存在" }); return; }
            var fi = new FileInfo(reqPath);
            long fileSize = fi.Length;
            long start = 0, end = Math.Max(0, fileSize - 1);
            int status = 200;
            string rangeHdr;
            if (headers.TryGetValue("range", out rangeHdr) && rangeHdr.StartsWith("bytes=", StringComparison.OrdinalIgnoreCase) && fileSize > 0)
            {
                string spec = rangeHdr.Substring(6).Split(',')[0].Trim();
                int dash = spec.IndexOf('-');
                if (dash >= 0)
                {
                    string s1 = spec.Substring(0, dash).Trim();
                    string s2 = spec.Substring(dash + 1).Trim();
                    if (s1.Length > 0 && s2.Length > 0)
                    {
                        long.TryParse(s1, out start);
                        long.TryParse(s2, out end);
                        end = Math.Min(end, fileSize - 1);
                    }
                    else if (s1.Length > 0)
                    {
                        long.TryParse(s1, out start);
                        end = fileSize - 1;
                    }
                    else if (s2.Length > 0)
                    {
                        long suffix;
                        if (long.TryParse(s2, out suffix)) { start = Math.Max(0, fileSize - suffix); end = fileSize - 1; }
                    }
                    if (start > end || start >= fileSize)
                    {
                        WriteHeaders(stream, 416, "Range Not Satisfiable", null, 0, new Dictionary<string, string> { { "Content-Range", "bytes */" + fileSize } });
                        return;
                    }
                    status = 206;
                }
            }

            long len = fileSize == 0 ? 0 : (end - start + 1);
            var extra = new Dictionary<string, string> { { "Accept-Ranges", "bytes" } };
            if (status == 206) extra["Content-Range"] = "bytes " + start + "-" + end + "/" + fileSize;
            if (dl) extra["Content-Disposition"] = "attachment; filename*=UTF-8''" + Uri.EscapeDataString(fi.Name);
            WriteHeaders(stream, status, status == 206 ? "Partial Content" : "OK", GuessMime(reqPath), len, extra);
            if (headOnly || len == 0) return;

            using (var fs = new FileStream(reqPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
            {
                fs.Seek(start, SeekOrigin.Begin);
                byte[] buf = new byte[131072];
                long rem = len;
                while (rem > 0)
                {
                    int n = fs.Read(buf, 0, (int)Math.Min(buf.Length, rem));
                    if (n <= 0) break;
                    stream.Write(buf, 0, n);
                    rem -= n;
                }
            }
            return;
        }

        SendJson(stream, 404, new { error = "未知接口" });
    }
}
'@

Add-Type -TypeDefinition $csharp -ReferencedAssemblies System.Drawing, System.Web.Extensions

# Collect real LAN IPv4 addresses (skip loopback & virtual VPN/container adapters where possible)
$ips = @()
try {
    $ifaces = [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces() | Where-Object {
        $_.OperationalStatus -eq 'Up' -and
        $_.NetworkInterfaceType -ne 'Loopback' -and
        $_.Description -notmatch 'Virtual|VMware|Hyper-V|TAP|TUN|Clash|Meta|Tailscale|ZeroTier|Loopback'
    }
    foreach ($ni in $ifaces) {
        foreach ($ua in $ni.GetIPProperties().UnicastAddresses) {
            if ($ua.Address.AddressFamily -eq 'InterNetwork') {
                $ipStr = $ua.Address.IPAddressToString
                if ($ipStr -match '^(192\.168\.|10\.|172\.(1[6-9]|2[0-9]|3[0-1])\.)') {
                    if ($ips -notcontains $ipStr) { $ips += $ipStr }
                }
            }
        }
    }
} catch {}
if ($ips.Count -eq 0) { $ips = @('127.0.0.1') }

Write-Host "==============================================================" -ForegroundColor Cyan
Write-Host "  HomeNAS 空间影院 · 电脑端局域网服务端 (Windows 零依赖引擎)" -ForegroundColor White
Write-Host "==============================================================" -ForegroundColor Cyan
Write-Host ("  主机名称 : {0}" -f $env:COMPUTERNAME)
Write-Host ("  监听端口 : {0}  (只读共享 · 支持 4K HTTP Range 流式播放)" -f $listenPort) -ForegroundColor Green
Write-Host ("  访问密码 : {0}" -f $password) -ForegroundColor Yellow
Write-Host "  请在 PICO 头显【HomeNAS 空间影院】中输入以下局域网地址：" -ForegroundColor White
foreach ($ip in $ips) {
    Write-Host ("    -> http://{0}:{1}" -f $ip, $listenPort) -ForegroundColor Cyan
}
Write-Host "--------------------------------------------------------------" -ForegroundColor DarkGray
Write-Host ("  配置文件 : {0}" -f $configPath)
Write-Host "  提示：保持本窗口打开即可观影，按 Ctrl+C 或关闭窗口即可停止。" -ForegroundColor Gray
Write-Host "==============================================================" -ForegroundColor Cyan

$srv = New-Object HomeNasWinServer($listenPort, $password, $secret, [string[]]$ips, $configPath)
$srv.Run()
