using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

class Program {
    private static TcpListener v4Listener;
    private static TcpListener v6Listener;
    private static string distFolder;
    private static bool isRunning = true;
    private static NotifyIcon trayIcon;
    private static string baseDir;

    private static string logFile;

    static void Log(string msg) {
        try {
            if (!string.IsNullOrEmpty(logFile)) {
                File.AppendAllText(logFile, string.Format("[{0:HH:mm:ss.fff}] {1}\r\n", DateTime.Now, msg));
            }
        } catch { }
    }

    static void EnsureDesktopShortcut() {
        try {
            string desktop = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
            string lnkPath = Path.Combine(desktop, "Hemu.lnk");
            string exePath = Process.GetCurrentProcess().MainModule.FileName;
            string iconPath = Path.Combine(baseDir, "Hemu.ico");
            if (File.Exists(lnkPath)) return;

            Type shellType = Type.GetTypeFromProgID("WScript.Shell");
            if (shellType == null) return;
            object shell = Activator.CreateInstance(shellType);
            object sc = shellType.InvokeMember("CreateShortcut", System.Reflection.BindingFlags.InvokeMethod, null, shell, new object[] { lnkPath });
            Type scType = sc.GetType();
            scType.InvokeMember("TargetPath", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { exePath });
            scType.InvokeMember("WorkingDirectory", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { baseDir });
            if (File.Exists(iconPath)) {
                scType.InvokeMember("IconLocation", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { iconPath + ",0" });
            }
            scType.InvokeMember("Description", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { "Hemu Music Player" });
            scType.InvokeMember("Save", System.Reflection.BindingFlags.InvokeMethod, null, sc, null);
            Log("Created desktop shortcut: " + lnkPath);
        } catch (Exception ex) {
            Log("Shortcut creation failed: " + ex.Message);
        }
    }

    [STAThread]
    static void Main() {
        baseDir = AppDomain.CurrentDomain.BaseDirectory;
        logFile = Path.Combine(baseDir, "hemu.log");
        Log("=== Hemu starting ===");

        try {
            ServicePointManager.SecurityProtocol = (SecurityProtocolType)3072 | SecurityProtocolType.Tls12 | SecurityProtocolType.Tls11 | SecurityProtocolType.Tls;
            ServicePointManager.DefaultConnectionLimit = 64;
        } catch { }

        EnsureDesktopShortcut();

        bool createdNew = true;
        Mutex mutex = null;
        try {
            mutex = new Mutex(true, "Hemu_Music_Player_Instance", out createdNew);
        } catch (Exception ex) {
            Log("Mutex exception: " + ex.Message);
        }

        if (!createdNew) {
            try {
                Process current = Process.GetCurrentProcess();
                string myPath = current.MainModule.FileName;
                bool killedOld = false;
                foreach (Process p in Process.GetProcessesByName(current.ProcessName)) {
                    if (p.Id == current.Id) continue;
                    try {
                        if (!string.Equals(p.MainModule.FileName, myPath, StringComparison.OrdinalIgnoreCase)) {
                            Log("Replacing older instance from: " + p.MainModule.FileName);
                            p.Kill();
                            p.WaitForExit(2000);
                            killedOld = true;
                        }
                    } catch { }
                }
                if (killedOld) {
                    try { if (mutex != null) mutex.Dispose(); } catch { }
                    mutex = new Mutex(true, "Hemu_Music_Player_Instance", out createdNew);
                }
            } catch { }
        }

        if (!createdNew) {
            Log("Already running, launching browser and exiting.");
            LaunchBrowser("http://localhost:5173");
            return;
        }

        try {
            // Locate dist folder (in portable root or repo web/app/dist)
            if (Directory.Exists(Path.Combine(baseDir, "dist"))) {
                distFolder = Path.Combine(baseDir, "dist");
            } else if (Directory.Exists(Path.Combine(baseDir, "web", "app", "dist"))) {
                distFolder = Path.Combine(baseDir, "web", "app", "dist");
            } else {
                distFolder = baseDir;
            }
            Log("Serving dist folder: " + distFolder);

            // Start the zero-permission TCP static server
            StartServer(5173);
            Log("Server started on port 5173");

            // Small delay to ensure sockets are ready
            Thread.Sleep(100);

            // Launch browser in app mode
            Log("Launching browser...");
            LaunchBrowser("http://localhost:5173");

            // Initialize system tray icon to keep process alive reliably
            Application.EnableVisualStyles();
            trayIcon = new NotifyIcon();
            trayIcon.Text = "Hemu Music Player";

            string iconPath = Path.Combine(baseDir, "Hemu.ico");
            if (File.Exists(iconPath)) {
                try {
                    trayIcon.Icon = new Icon(iconPath);
                } catch {
                    trayIcon.Icon = SystemIcons.Application;
                }
            } else {
                trayIcon.Icon = SystemIcons.Application;
            }

            ContextMenu contextMenu = new ContextMenu();
            contextMenu.MenuItems.Add("Open Hemu", (s, e) => LaunchBrowser("http://localhost:5173"));
            contextMenu.MenuItems.Add("-");
            contextMenu.MenuItems.Add("Exit Hemu", (s, e) => {
                Log("Exit requested from tray menu.");
                isRunning = false;
                try { if (v4Listener != null) v4Listener.Stop(); } catch { }
                try { if (v6Listener != null) v6Listener.Stop(); } catch { }
                trayIcon.Visible = false;
                trayIcon.Dispose();
                Application.Exit();
            });

            trayIcon.ContextMenu = contextMenu;
            trayIcon.Visible = true;

            trayIcon.Click += (s, e) => {
                MouseEventArgs me = e as MouseEventArgs;
                if (me == null || me.Button == MouseButtons.Left) {
                    LaunchBrowser("http://localhost:5173");
                }
            };

            Log("Entering Application.Run...");
            Application.Run(new ApplicationContext());
            Log("Application.Run exited.");
        } catch (Exception ex) {
            Log("Fatal error: " + ex.ToString());
            MessageBox.Show("Hemu failed to start: " + ex.Message, "Hemu Error", MessageBoxButtons.OK, MessageBoxIcon.Error);
        } finally {
            isRunning = false;
            try { if (v4Listener != null) v4Listener.Stop(); } catch { }
            try { if (v6Listener != null) v6Listener.Stop(); } catch { }
            if (trayIcon != null) {
                trayIcon.Visible = false;
                trayIcon.Dispose();
            }
            if (mutex != null) {
                try { mutex.ReleaseMutex(); } catch { }
                mutex.Dispose();
            }
            Log("=== Hemu stopped ===");
        }
    }

    static void StartServer(int port) {
        try {
            v4Listener = new TcpListener(IPAddress.Loopback, port);
            v4Listener.Start();

            Thread t4 = new Thread(() => ListenLoop(v4Listener));
            t4.IsBackground = true;
            t4.Start();
        } catch { }

        try {
            if (Socket.OSSupportsIPv6) {
                v6Listener = new TcpListener(IPAddress.IPv6Loopback, port);
                v6Listener.Start();

                Thread t6 = new Thread(() => ListenLoop(v6Listener));
                t6.IsBackground = true;
                t6.Start();
            }
        } catch { }
    }

    static void ListenLoop(TcpListener listener) {
        while (isRunning) {
            try {
                TcpClient client = listener.AcceptTcpClient();
                ThreadPool.QueueUserWorkItem((state) => HandleClient((TcpClient)state), client);
            } catch {
                if (!isRunning) break;
            }
        }
    }

    static int FindHeaderEnd(byte[] buf, int len) {
        for (int i = 0; i <= len - 4; i++) {
            if (buf[i] == 13 && buf[i + 1] == 10 && buf[i + 2] == 13 && buf[i + 3] == 10) return i + 4;
        }
        return -1;
    }

    static void SendJson(NetworkStream stream, int code, string statusText, string json) {
        byte[] data = Encoding.UTF8.GetBytes(json);
        SendHeaders(stream, code, statusText, "application/json; charset=utf-8", data.Length, null, true);
        stream.Write(data, 0, data.Length);
    }

    static void HandleBridgeFetch(NetworkStream stream, byte[] bodyBytes) {
        try {
            JavaScriptSerializer js = new JavaScriptSerializer { MaxJsonLength = 64 * 1024 * 1024 };
            Dictionary<string, object> reqObj = js.Deserialize<Dictionary<string, object>>(Encoding.UTF8.GetString(bodyBytes));
            string targetUrl = reqObj.ContainsKey("url") ? Convert.ToString(reqObj["url"]) : "";
            string method = reqObj.ContainsKey("method") && reqObj["method"] != null ? Convert.ToString(reqObj["method"]).ToUpperInvariant() : "GET";

            HttpWebRequest webReq = (HttpWebRequest)WebRequest.Create(targetUrl);
            webReq.Method = method;
            webReq.Proxy = null;
            webReq.KeepAlive = true;
            webReq.Timeout = 20000;
            webReq.ReadWriteTimeout = 20000;
            webReq.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;

            if (targetUrl.Contains("youtube.com") || targetUrl.Contains("googlevideo.com")) {
                webReq.Headers["Origin"] = "https://music.youtube.com";
                webReq.Referer = "https://music.youtube.com/";
                webReq.UserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
            } else {
                webReq.UserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";
            }

            if (reqObj.ContainsKey("headers") && reqObj["headers"] is Dictionary<string, object>) {
                foreach (var kv in (Dictionary<string, object>)reqObj["headers"]) {
                    string hk = kv.Key.ToLowerInvariant();
                    string hv = Convert.ToString(kv.Value);
                    if (hk == "content-type") webReq.ContentType = hv;
                    else if (hk == "accept") webReq.Accept = hv;
                    else if (hk == "user-agent") webReq.UserAgent = hv;
                    else if (hk != "origin" && hk != "referer" && hk != "host" && hk != "content-length") {
                        try { webReq.Headers[kv.Key] = hv; } catch { }
                    }
                }
            }

            if (reqObj.ContainsKey("body") && reqObj["body"] != null && method != "GET" && method != "HEAD") {
                string bStr = Convert.ToString(reqObj["body"]);
                string enc = reqObj.ContainsKey("bodyEncoding") ? Convert.ToString(reqObj["bodyEncoding"]) : "text";
                byte[] outBytes = (enc == "base64") ? Convert.FromBase64String(bStr) : Encoding.UTF8.GetBytes(bStr);
                webReq.ContentLength = outBytes.Length;
                using (Stream rs = webReq.GetRequestStream()) rs.Write(outBytes, 0, outBytes.Length);
            }

            HttpWebResponse webResp = null;
            try {
                webResp = (HttpWebResponse)webReq.GetResponse();
            } catch (WebException wex) {
                webResp = wex.Response as HttpWebResponse;
                if (webResp == null) throw;
            }

            using (webResp)
            using (Stream respStream = webResp.GetResponseStream())
            using (MemoryStream ms = new MemoryStream()) {
                if (respStream != null) respStream.CopyTo(ms);
                byte[] respBytes = ms.ToArray();
                string ctype = webResp.ContentType ?? "";
                bool isText = ctype.Contains("json") || ctype.Contains("text") || ctype.Contains("javascript") || ctype.Contains("xml");

                Dictionary<string, string> respHeaders = new Dictionary<string, string>();
                foreach (string k in webResp.Headers.AllKeys) {
                    respHeaders[k.ToLowerInvariant()] = webResp.Headers[k];
                }

                var result = new Dictionary<string, object> {
                    { "status", (int)webResp.StatusCode },
                    { "headers", respHeaders },
                    { "url", webResp.ResponseUri != null ? webResp.ResponseUri.ToString() : targetUrl },
                    { "bodyEncoding", isText ? "text" : "base64" },
                    { "body", isText ? Encoding.UTF8.GetString(respBytes) : Convert.ToBase64String(respBytes) }
                };
                SendJson(stream, 200, "OK", js.Serialize(result));
            }
        } catch (Exception ex) {
            SendJson(stream, 502, "Bad Gateway", "{\"error\":\"" + ex.Message.Replace("\"", "'") + "\"}");
        }
    }

    static void HandleProxy(NetworkStream stream, string method, string rawQuery, Dictionary<string, string> reqHeaders, byte[] bodyBytes) {
        try {
            string targetUrl = null;
            int idx = rawQuery.IndexOf("url=");
            if (idx >= 0) {
                string val = rawQuery.Substring(idx + 4);
                int amp = val.IndexOf('&');
                if (amp >= 0) val = val.Substring(0, amp);
                targetUrl = Uri.UnescapeDataString(val);
            }
            if (string.IsNullOrEmpty(targetUrl) || (!targetUrl.StartsWith("https://") && !targetUrl.StartsWith("http://"))) {
                SendHeaders(stream, 400, "Bad Request", "text/plain", 0, null, true);
                return;
            }

            HttpWebRequest webReq = (HttpWebRequest)WebRequest.Create(targetUrl);
            webReq.Method = method;
            webReq.Proxy = null;
            webReq.KeepAlive = true;
            webReq.Timeout = 25000;
            webReq.ReadWriteTimeout = 25000;
            webReq.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;

            if (targetUrl.Contains("youtube.com") || targetUrl.Contains("googlevideo.com")) {
                webReq.Headers["Origin"] = "https://music.youtube.com";
                webReq.Referer = "https://music.youtube.com/";
                webReq.UserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
            }

            string ct;
            if (reqHeaders.TryGetValue("content-type", out ct)) webReq.ContentType = ct;
            string rng;
            if (reqHeaders.TryGetValue("range", out rng) && rng.StartsWith("bytes=")) {
                string[] rp = rng.Substring(6).Split('-');
                long r0 = 0, r1 = -1;
                if (long.TryParse(rp[0], out r0)) {
                    if (rp.Length > 1 && long.TryParse(rp[1], out r1)) webReq.AddRange(r0, r1);
                    else webReq.AddRange(r0);
                }
            }

            if (bodyBytes != null && bodyBytes.Length > 0 && method != "GET" && method != "HEAD") {
                webReq.ContentLength = bodyBytes.Length;
                using (Stream rs = webReq.GetRequestStream()) rs.Write(bodyBytes, 0, bodyBytes.Length);
            }

            HttpWebResponse webResp = null;
            try {
                webResp = (HttpWebResponse)webReq.GetResponse();
            } catch (WebException wex) {
                webResp = wex.Response as HttpWebResponse;
                if (webResp == null) throw;
            }

            using (webResp)
            using (Stream respStream = webResp.GetResponseStream())
            using (MemoryStream ms = new MemoryStream()) {
                if (respStream != null && method != "HEAD") respStream.CopyTo(ms);
                byte[] respBytes = ms.ToArray();
                string ctype = string.IsNullOrEmpty(webResp.ContentType) ? "application/octet-stream" : webResp.ContentType;
                string crange = webResp.Headers["Content-Range"];
                SendHeaders(stream, (int)webResp.StatusCode, webResp.StatusDescription ?? "OK", ctype, respBytes.Length, crange, true);
                if (respBytes.Length > 0) stream.Write(respBytes, 0, respBytes.Length);
            }
        } catch (Exception ex) {
            byte[] err = Encoding.UTF8.GetBytes("Proxy error: " + ex.Message);
            SendHeaders(stream, 502, "Bad Gateway", "text/plain", err.Length, null, true);
            stream.Write(err, 0, err.Length);
        }
    }

    static void HandleClient(TcpClient client) {
        using (client)
        using (NetworkStream stream = client.GetStream()) {
            try {
                client.ReceiveTimeout = 15000;
                client.SendTimeout = 15000;

                byte[] headerBuf = new byte[65536];
                int totalRead = 0;
                int headerEnd = -1;
                while (totalRead < headerBuf.Length) {
                    int n = stream.Read(headerBuf, totalRead, headerBuf.Length - totalRead);
                    if (n <= 0) break;
                    totalRead += n;
                    headerEnd = FindHeaderEnd(headerBuf, totalRead);
                    if (headerEnd >= 0) break;
                }
                if (headerEnd < 0) return;

                string requestText = Encoding.UTF8.GetString(headerBuf, 0, headerEnd);
                string[] lines = requestText.Split(new string[] { "\r\n", "\n" }, StringSplitOptions.None);
                if (lines.Length == 0) return;

                string[] parts = lines[0].Split(' ');
                if (parts.Length < 2) return;

                string method = parts[0].ToUpperInvariant();
                string rawUrl = parts[1];

                Dictionary<string, string> reqHeaders = new Dictionary<string, string>();
                int reqContentLength = 0;
                long rangeStart = -1;
                long rangeEnd = -1;

                for (int i = 1; i < lines.Length; i++) {
                    int colon = lines[i].IndexOf(':');
                    if (colon <= 0) continue;
                    string hk = lines[i].Substring(0, colon).Trim().ToLowerInvariant();
                    string hv = lines[i].Substring(colon + 1).Trim();
                    reqHeaders[hk] = hv;
                    if (hk == "content-length") int.TryParse(hv, out reqContentLength);
                    if (hk == "range" && hv.StartsWith("bytes=")) {
                        string[] rparts = hv.Substring(6).Split('-');
                        long.TryParse(rparts[0], out rangeStart);
                        if (rparts.Length > 1 && !string.IsNullOrEmpty(rparts[1])) {
                            long.TryParse(rparts[1], out rangeEnd);
                        }
                    }
                }

                byte[] bodyBytes = new byte[0];
                if (reqContentLength > 0 && reqContentLength <= 32 * 1024 * 1024) {
                    bodyBytes = new byte[reqContentLength];
                    int already = Math.Min(totalRead - headerEnd, reqContentLength);
                    if (already > 0) Buffer.BlockCopy(headerBuf, headerEnd, bodyBytes, 0, already);
                    int pos = already;
                    while (pos < reqContentLength) {
                        int n = stream.Read(bodyBytes, pos, reqContentLength - pos);
                        if (n <= 0) break;
                        pos += n;
                    }
                }

                if (method == "OPTIONS") {
                    SendHeaders(stream, 204, "No Content", "text/plain", 0, null, true);
                    return;
                }

                if (rawUrl == "/_bridge/ping") {
                    SendJson(stream, 200, "OK", "{\"version\":\"0.4.4\",\"protocol\":1,\"browser\":\"chromium\",\"capabilities\":[\"yt\",\"lyrics\"]}");
                    return;
                }
                if (rawUrl == "/_bridge/fetch" && method == "POST") {
                    HandleBridgeFetch(stream, bodyBytes);
                    return;
                }
                if (rawUrl.StartsWith("/_proxy?")) {
                    HandleProxy(stream, method, rawUrl.Substring(8), reqHeaders, bodyBytes);
                    return;
                }

                if (method != "GET" && method != "HEAD") {
                    SendHeaders(stream, 405, "Method Not Allowed", "text/plain", 0, null, false);
                    return;
                }

                int queryIdx = rawUrl.IndexOf('?');
                if (queryIdx >= 0) rawUrl = rawUrl.Substring(0, queryIdx);

                string decodedPath = Uri.UnescapeDataString(rawUrl).TrimStart('/');
                if (string.IsNullOrEmpty(decodedPath)) decodedPath = "index.html";

                // Prevent directory traversal
                decodedPath = decodedPath.Replace('/', Path.DirectorySeparatorChar);
                if (decodedPath.Contains("..")) {
                    SendHeaders(stream, 403, "Forbidden", "text/plain", 0, null, false);
                    return;
                }

                string filePath = Path.Combine(distFolder, decodedPath);

                // SPA fallback: if file does not exist, serve index.html
                if (!File.Exists(filePath)) {
                    filePath = Path.Combine(distFolder, "index.html");
                }

                if (!File.Exists(filePath)) {
                    SendHeaders(stream, 404, "Not Found", "text/plain", 0, null, false);
                    return;
                }

                FileInfo fi = new FileInfo(filePath);
                long totalLength = fi.Length;
                string mimeType = GetMimeType(filePath);

                if (rangeStart >= 0) {
                    if (rangeEnd < 0 || rangeEnd >= totalLength) {
                        rangeEnd = totalLength - 1;
                    }
                    long contentLength = rangeEnd - rangeStart + 1;

                    string contentRange = string.Format("bytes {0}-{1}/{2}", rangeStart, rangeEnd, totalLength);
                    SendHeaders(stream, 206, "Partial Content", mimeType, contentLength, contentRange, false);

                    if (method == "GET") {
                        using (FileStream fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read)) {
                            fs.Seek(rangeStart, SeekOrigin.Begin);
                            byte[] chunk = new byte[65536];
                            long bytesRemaining = contentLength;
                            while (bytesRemaining > 0) {
                                int toRead = (int)Math.Min(chunk.Length, bytesRemaining);
                                int read = fs.Read(chunk, 0, toRead);
                                if (read <= 0) break;
                                stream.Write(chunk, 0, read);
                                bytesRemaining -= read;
                            }
                        }
                    }
                } else {
                    SendHeaders(stream, 200, "OK", mimeType, totalLength, null, false);

                    if (method == "GET") {
                        using (FileStream fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read)) {
                            byte[] chunk = new byte[65536];
                            int read;
                            while ((read = fs.Read(chunk, 0, chunk.Length)) > 0) {
                                stream.Write(chunk, 0, read);
                            }
                        }
                    }
                }
            } catch { }
        }
    }

    static void SendHeaders(NetworkStream stream, int statusCode, string statusText, string mimeType, long contentLength, string contentRange, bool isOptions) {
        StringBuilder sb = new StringBuilder();
        sb.AppendFormat("HTTP/1.1 {0} {1}\r\n", statusCode, statusText);
        sb.AppendFormat("Content-Type: {0}\r\n", mimeType);
        sb.AppendFormat("Content-Length: {0}\r\n", contentLength);
        sb.Append("Access-Control-Allow-Origin: *\r\n");
        sb.Append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n");
        sb.Append("Access-Control-Allow-Headers: *\r\n");
        sb.Append("Access-Control-Expose-Headers: *\r\n");
        sb.Append("Accept-Ranges: bytes\r\n");
        if (!string.IsNullOrEmpty(contentRange)) {
            sb.AppendFormat("Content-Range: {0}\r\n", contentRange);
        }
        if (mimeType != null && mimeType.StartsWith("text/html")) {
            sb.Append("Cache-Control: no-cache, no-store, must-revalidate\r\n");
        } else if (mimeType != null && (mimeType.StartsWith("application/javascript") || mimeType.StartsWith("text/css") || mimeType == "application/wasm" || mimeType.StartsWith("font/"))) {
            sb.Append("Cache-Control: public, max-age=31536000, immutable\r\n");
        }
        sb.Append("Connection: close\r\n\r\n");

        byte[] headerBytes = Encoding.UTF8.GetBytes(sb.ToString());
        stream.Write(headerBytes, 0, headerBytes.Length);
    }

    static string GetMimeType(string path) {
        string ext = Path.GetExtension(path).ToLowerInvariant();
        switch (ext) {
            case ".html": return "text/html; charset=utf-8";
            case ".js":
            case ".mjs": return "application/javascript; charset=utf-8";
            case ".css": return "text/css; charset=utf-8";
            case ".json": return "application/json; charset=utf-8";
            case ".webmanifest": return "application/manifest+json; charset=utf-8";
            case ".png": return "image/png";
            case ".jpg":
            case ".jpeg": return "image/jpeg";
            case ".svg": return "image/svg+xml";
            case ".ico": return "image/x-icon";
            case ".wasm": return "application/wasm";
            case ".woff2": return "font/woff2";
            case ".woff": return "font/woff";
            case ".mp3": return "audio/mpeg";
            case ".mp4":
            case ".m4a": return "audio/mp4";
            case ".webm": return "audio/webm";
            default: return "application/octet-stream";
        }
    }

    static void LaunchBrowser(string url) {
        string[] candidates = new string[] {
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Google\\Chrome\\Application\\chrome.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86), "Google\\Chrome\\Application\\chrome.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Google\\Chrome\\Application\\chrome.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Microsoft\\Edge\\Application\\msedge.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86), "Microsoft\\Edge\\Application\\msedge.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "BraveSoftware\\Brave-Browser\\Application\\brave.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "BraveSoftware\\Brave-Browser\\Application\\brave.exe")
        };

        foreach (string browser in candidates) {
            if (File.Exists(browser)) {
                try {
                    ProcessStartInfo psi = new ProcessStartInfo {
                        FileName = browser,
                        Arguments = "--app=" + url,
                        UseShellExecute = false
                    };
                    Process.Start(psi);
                    return;
                } catch { }
            }
        }

        try {
            Process.Start(new ProcessStartInfo {
                FileName = url,
                UseShellExecute = true
            });
        } catch { }
    }
}
