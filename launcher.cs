using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;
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

    [STAThread]
    static void Main() {
        baseDir = AppDomain.CurrentDomain.BaseDirectory;
        logFile = Path.Combine(baseDir, "hemu.log");
        Log("=== Hemu starting ===");

        bool createdNew = true;
        Mutex mutex = null;
        try {
            mutex = new Mutex(true, "Hemu_Music_Player_Instance", out createdNew);
        } catch (Exception ex) {
            Log("Mutex exception: " + ex.Message);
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

    static void HandleClient(TcpClient client) {
        using (client)
        using (NetworkStream stream = client.GetStream()) {
            try {
                client.ReceiveTimeout = 10000;
                client.SendTimeout = 10000;

                byte[] buffer = new byte[8192];
                int bytesRead = stream.Read(buffer, 0, buffer.Length);
                if (bytesRead <= 0) return;

                string requestText = Encoding.UTF8.GetString(buffer, 0, bytesRead);
                string[] lines = requestText.Split(new string[] { "\r\n", "\n" }, StringSplitOptions.None);
                if (lines.Length == 0) return;

                string requestLine = lines[0];
                string[] parts = requestLine.Split(' ');
                if (parts.Length < 2) return;

                string method = parts[0].ToUpperInvariant();
                string rawUrl = parts[1];

                // Check for Range header
                long rangeStart = -1;
                long rangeEnd = -1;
                foreach (string line in lines) {
                    if (line.StartsWith("Range:", StringComparison.OrdinalIgnoreCase)) {
                        string val = line.Substring(6).Trim();
                        if (val.StartsWith("bytes=")) {
                            string[] rparts = val.Substring(6).Split('-');
                            long.TryParse(rparts[0], out rangeStart);
                            if (rparts.Length > 1 && !string.IsNullOrEmpty(rparts[1])) {
                                long.TryParse(rparts[1], out rangeEnd);
                            }
                        }
                    }
                }

                if (method == "OPTIONS") {
                    SendHeaders(stream, 204, "No Content", "text/plain", 0, null, true);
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
        string extensionDir = Path.Combine(baseDir, "extension");
        if (!File.Exists(Path.Combine(extensionDir, "manifest.json"))) {
            string devExt = Path.Combine(baseDir, "web", "extension", ".output", "chrome-mv3");
            if (File.Exists(Path.Combine(devExt, "manifest.json"))) {
                extensionDir = devExt;
            }
        }
        bool hasExtension = File.Exists(Path.Combine(extensionDir, "manifest.json"));

        string profileDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Hemu", "BrowserProfile");
        try { Directory.CreateDirectory(profileDir); } catch { }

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
                    string args = "--user-data-dir=\"" + profileDir + "\" --no-first-run --no-default-browser-check --app=" + url;
                    if (hasExtension) {
                        args = "--load-extension=\"" + extensionDir + "\" " + args;
                        Log("Auto-loading extension with dedicated profile: " + extensionDir);
                    }
                    ProcessStartInfo psi = new ProcessStartInfo {
                        FileName = browser,
                        Arguments = args,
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
