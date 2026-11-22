using System;
using System.Diagnostics;
using System.IO;

class Program {
    static void Main() {
        try {
            string dir = AppDomain.CurrentDomain.BaseDirectory;
            string bat = Path.Combine(dir, "launch-hemu.bat");
            if (File.Exists(bat)) {
                ProcessStartInfo psi = new ProcessStartInfo {
                    FileName = "cmd.exe",
                    Arguments = "/c \"" + bat + "\"",
                    WorkingDirectory = Path.Combine(dir, "web"),
                    WindowStyle = ProcessWindowStyle.Hidden,
                    CreateNoWindow = true,
                    UseShellExecute = false
                };
                Process.Start(psi);
            }
        } catch { }
    }
}
