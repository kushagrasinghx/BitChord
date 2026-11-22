using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Text;
using System.Threading;

class Program {
    private static HttpListener listener;
    private static string distFolder;
    private static bool isRunning = true;

    static void Main() {
        try {
            string baseDir = AppDomain.CurrentDomain.BaseDirectory;

            // Locate dist folder (in portable root or repo web/app/dist)
            if (Directory.Exists(Path.Combine(baseDir, "dist"))) {
                distFolder = Path.Combine(baseDir, "dist");
            } else if (Directory.Exists(Path.Combine(baseDir, "web", "app", "dist"))) {
                distFolder = Path.Combine(baseDir, "web", "app", "dist");
            } else {
                distFolder = baseDir;
            }

            // Check if port 5173 is already running
            bool portActive = IsPortListening(5173);

            if (!portActive && Directory.Exists(distFolder)) {
                StartServer(5173);
            }

            // Launch browser in app mode
            Process browserProc = LaunchBrowser("http://localhost:5173");

            if (listener != null && browserProc != null) {
                // Monitor browser process and shut down server when user closes the app
                browserProc.WaitForExit();
                isRunning = false;
                try { listener.Stop(); } catch { }
            }
        } catch { }
    }

    static bool IsPortListening(int port) {
        try {
            HttpWebRequest req = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:" + port + "/");
            req.Timeout = 500;
            req.Method = "HEAD";
            using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse()) {
                return true;
            }
        } catch {
            return false;
        }
    }

    static void StartServer(int port) {
        try {
            listener = new HttpListener();
            listener.Prefixes.Add("http://127.0.0.1:" + port + "/");
            listener.Prefixes.Add("http://localhost:" + port + "/");
            listener.Start();

            Thread serverThread = new Thread(() => {
                while (isRunning && listener.IsListening) {
                    try {
                        HttpListenerContext ctx = listener.GetContext();
                        ThreadPool.QueueUserWorkItem((state) => HandleRequest((HttpListenerContext)state), ctx);
                    } catch {
                        if (!isRunning) break;
                    }
                }
            });
            serverThread.IsBackground = true;
            serverThread.Start();
        } catch { }
    }

    static void HandleRequest(HttpListenerContext ctx) {
        try {
            string rawUrl = ctx.Request.Url.AbsolutePath.TrimStart('/');
            if (string.IsNullOrEmpty(rawUrl)) rawUrl = "index.html";

            string filePath = Path.Combine(distFolder, rawUrl.Replace('/', Path.DirectorySeparatorChar));

            // SPA Routing: if file does not exist, serve index.html
            if (!File.Exists(filePath)) {
                filePath = Path.Combine(distFolder, "index.html");
            }

            if (File.Exists(filePath)) {
                byte[] bytes = File.ReadAllBytes(filePath);
                ctx.Response.StatusCode = 200;
                ctx.Response.ContentType = GetMimeType(filePath);
                ctx.Response.ContentLength64 = bytes.Length;
                ctx.Response.Headers.Add("Access-Control-Allow-Origin", "*");
                ctx.Response.OutputStream.Write(bytes, 0, bytes.Length);
            } else {
                ctx.Response.StatusCode = 404;
            }
            ctx.Response.OutputStream.Close();
        } catch {
            try { ctx.Response.Close(); } catch { }
        }
    }

    static string GetMimeType(string path) {
        string ext = Path.GetExtension(path).ToLowerInvariant();
        switch (ext) {
            case ".html": return "text/html; charset=utf-8";
            case ".js": return "application/javascript; charset=utf-8";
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

    static Process LaunchBrowser(string url) {
        string[] candidates = new string[] {
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Google\\Chrome\\Application\\chrome.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86), "Google\\Chrome\\Application\\chrome.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Microsoft\\Edge\\Application\\msedge.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86), "Microsoft\\Edge\\Application\\msedge.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "BraveSoftware\\Brave-Browser\\Application\\brave.exe")
        };

        foreach (string browser in candidates) {
            if (File.Exists(browser)) {
                ProcessStartInfo psi = new ProcessStartInfo {
                    FileName = browser,
                    Arguments = "--app=" + url,
                    UseShellExecute = false
                };
                return Process.Start(psi);
            }
        }

        // Fallback default system browser
        return Process.Start(new ProcessStartInfo {
            FileName = url,
            UseShellExecute = true
        });
    }
}
