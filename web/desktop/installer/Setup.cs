// BitChord Installer / Uninstaller.
//
// One small WPF program, styled after the macOS package installer: a steps
// list on the left, the page on the right, Go Back / Continue, the license
// sheet that drops from the title bar. Installs per user (no administrator
// prompt) into %LOCALAPPDATA%\Programs\BitChord.
//
// The app itself rides at the end of this exe: [stub exe][zip][length:8][magic:8].
// The same stub, without the zip, is written next to the app as
// "Uninstall BitChord.exe", which runs the uninstall flow.
//
// Built by build-installer.mjs with the .NET Framework's own csc (C# 5).

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using Microsoft.Win32;

[assembly: AssemblyTitle("BitChord Installer")]
[assembly: AssemblyProduct("BitChord")]
[assembly: AssemblyCompany("BitChord")]
[assembly: AssemblyVersion("0.3.0.0")]
[assembly: AssemblyFileVersion("0.3.0.0")]

namespace BitChordSetup
{
    static class Program
    {
        [STAThread]
        static int Main(string[] args)
        {
            string self = Process.GetCurrentProcess().MainModule.FileName;
            bool uninstall = args.Contains("/uninstall") || System.IO.Path.GetFileName(self).StartsWith("Uninstall", StringComparison.OrdinalIgnoreCase);

            // An uninstaller can't delete the folder it runs from: run a copy from %TEMP%.
            if (uninstall && !args.Contains("/fromtemp"))
            {
                string installDir = System.IO.Path.GetDirectoryName(self);
                string temp = System.IO.Path.Combine(System.IO.Path.GetTempPath(), "BitChord-Uninstall-" + Guid.NewGuid().ToString("N").Substring(0, 8) + ".exe");
                File.Copy(self, temp, true);
                Process.Start(new ProcessStartInfo(temp, "/uninstall /fromtemp \"" + installDir + "\"") { UseShellExecute = false });
                return 0;
            }

            var app = new Application();
            app.ShutdownMode = ShutdownMode.OnMainWindowClose;
            var ui = new SetupUi(self, uninstall, uninstall ? args.Last() : null);
            app.Run(ui.Window);
            return 0;
        }
    }

    class SetupUi
    {
        public Window Window;
        readonly string self;
        readonly bool uninstall;
        string installDir;
        int step;
        bool busy;
        bool agreed;
        bool succeeded;
        string[] stepNames;
        readonly bool dark;

        const string Version = "0.3.0";
        const string Magic = "BCPAYLD1";
        const string UninstallKey = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\BitChord";

        public SetupUi(string self, bool uninstall, string dir)
        {
            this.self = self;
            this.uninstall = uninstall;
            dark = IsDarkTheme();

            using (var s = Resource("ui.xaml")) Window = (Window)XamlReader.Load(s);
            ApplyTheme();

            installDir = uninstall ? dir : DefaultDir();
            var icon = LoadImage("icon.png");
            Window.Icon = icon;
            Img("Watermark").Source = icon;
            Img("IntroIcon").Source = icon;
            Img("UninstallIcon").Source = icon;
            Text("IntroVersion").Text = "Version " + Version + " · about 350 MB";
            using (var r = new StreamReader(Resource("license.txt"))) ((TextBox)Find("LicenseText")).Text = r.ReadToEnd();

            WireTitleBar();
            Btn("BtnNext").Click += delegate { Next(); };
            Btn("BtnBack").Click += delegate { Back(); };
            Btn("BtnSecondary").Click += delegate { ChangeLocation(); };
            Btn("BtnAgree").Click += delegate { agreed = true; HideSheet(); Go(2); };
            Btn("BtnDisagree").Click += delegate { HideSheet(); Window.Close(); };
            Btn("BtnReadLicense").Click += delegate { HideSheet(); };

            if (uninstall)
            {
                Window.Title = "Uninstall BitChord";
                Text("WindowTitle").Text = "Uninstall BitChord";
                stepNames = new[] { "Introduction", "Uninstall", "Summary" };
            }
            else
            {
                stepNames = new[] { "Introduction", "License", "Destination", "Installation", "Summary" };
            }
            Go(0);

            Window.KeyDown += (o, e) =>
            {
                if (e.Key == Key.Enter && Btn("BtnNext").IsEnabled && Find("Sheet") is FrameworkElement && ((FrameworkElement)Find("Sheet")).Visibility != Visibility.Visible) Next();
                if (e.Key == Key.Escape && !busy) Window.Close();
            };
            Window.Closing += (o, e) => { if (busy) e.Cancel = true; };
        }

        // ---- Look -------------------------------------------------------------------------

        static bool IsDarkTheme()
        {
            try
            {
                using (var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"))
                {
                    object v = k == null ? null : k.GetValue("AppsUseLightTheme");
                    return v is int && (int)v == 0;
                }
            }
            catch { return false; }
        }

        static SolidColorBrush Hex(string hex)
        {
            var b = new SolidColorBrush((Color)ColorConverter.ConvertFromString(hex));
            b.Freeze();
            return b;
        }

        void ApplyTheme()
        {
            var r = Window.Resources;
            if (dark)
            {
                r["WindowBg"] = Hex("#FF262628");
                r["WindowEdge"] = Hex("#33FFFFFF");
                r["Panel"] = Hex("#FF1E1E20");
                r["Sheet"] = Hex("#FF2F2F31");
                r["Ink"] = Hex("#FFF5F5F7");
                r["Sub"] = Hex("#FF98989D");
                r["Faint"] = Hex("#FF5A5A5E");
                r["Well"] = Hex("#14FFFFFF");
                r["ButtonBg"] = Hex("#FF5A5A5E");
                r["ButtonEdge"] = Hex("#22FFFFFF");
                r["Disabled"] = Hex("#FF4A4A4D");
            }
            else
            {
                r["WindowBg"] = Hex("#FFECECEE");
                r["WindowEdge"] = Hex("#1F000000");
                r["Panel"] = Hex("#FFFFFFFF");
                r["Sheet"] = Hex("#FFF6F6F7");
                r["Ink"] = Hex("#FF1D1D1F");
                r["Sub"] = Hex("#FF6E6E73");
                r["Faint"] = Hex("#FFB8B8BD");
                r["Well"] = Hex("#0D000000");
                r["ButtonBg"] = Hex("#FFFFFFFF");
                r["ButtonEdge"] = Hex("#33000000");
                r["Disabled"] = Hex("#FFD4D4D8");
            }
        }

        void WireTitleBar()
        {
            var bar = (FrameworkElement)Find("TitleBar");
            bar.MouseLeftButtonDown += (o, e) => { if (e.ButtonState == MouseButtonState.Pressed) Window.DragMove(); };
            var lights = (FrameworkElement)Find("Lights");
            lights.MouseEnter += delegate { ((UIElement)Find("CloseGlyph")).Opacity = busy ? 0 : 1; ((UIElement)Find("MinGlyph")).Opacity = 1; };
            lights.MouseLeave += delegate { ((UIElement)Find("CloseGlyph")).Opacity = 0; ((UIElement)Find("MinGlyph")).Opacity = 0; };
            ((UIElement)Find("CloseLight")).MouseLeftButtonUp += delegate { if (!busy) Window.Close(); };
            ((UIElement)Find("MinLight")).MouseLeftButtonUp += delegate { Window.WindowState = WindowState.Minimized; };
            ((UIElement)Find("CloseLight")).MouseLeftButtonDown += (o, e) => e.Handled = true;
            ((UIElement)Find("MinLight")).MouseLeftButtonDown += (o, e) => e.Handled = true;
            var winClose = (Border)Find("WinClose");
            var glyph = (System.Windows.Shapes.Path)Find("WinCloseGlyph");
            winClose.MouseEnter += delegate { if (!busy) { winClose.Background = Hex("#FFE81123"); glyph.Stroke = Brushes.White; } };
            winClose.MouseLeave += delegate { winClose.Background = Brushes.Transparent; glyph.Stroke = (Brush)Window.Resources["Sub"]; };
            winClose.MouseLeftButtonDown += (o, e) => e.Handled = true;
            winClose.MouseLeftButtonUp += delegate { if (!busy) Window.Close(); };
            // Inactive windows: grey lights, as on a Mac.
            Window.Activated += delegate { SetLights(true); };
            Window.Deactivated += delegate { SetLights(false); };
        }

        void SetLights(bool active)
        {
            ((Border)Find("CloseLight")).Background = active ? Hex("#FFFF5F57") : (Brush)Window.Resources["Disabled"];
            ((Border)Find("MinLight")).Background = active ? Hex("#FFFEBC2E") : (Brush)Window.Resources["Disabled"];
            ((Border)Find("ZoomLight")).Background = (Brush)Window.Resources["Disabled"];
        }

        void RenderSteps()
        {
            var panel = (StackPanel)Find("Steps");
            panel.Children.Clear();
            for (int i = 0; i < stepNames.Length; i++)
            {
                var row = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 0, 0, 13) };
                var dot = new Ellipse { Width = 8, Height = 8, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 1, 11, 0) };
                var label = new TextBlock { Text = stepNames[i], FontSize = 13 };
                if (i == step)
                {
                    dot.Fill = Hex("#FFFA2D48");
                    label.FontWeight = FontWeights.SemiBold;
                    label.Foreground = (Brush)Window.Resources["Ink"];
                }
                else if (i < step)
                {
                    dot.Fill = (Brush)Window.Resources["Sub"];
                    label.Foreground = (Brush)Window.Resources["Sub"];
                }
                else
                {
                    dot.Fill = (Brush)Window.Resources["Faint"];
                    label.Foreground = (Brush)Window.Resources["Faint"];
                }
                row.Children.Add(dot);
                row.Children.Add(label);
                panel.Children.Add(row);
            }
        }

        // ---- Navigation ---------------------------------------------------------------------

        string PageFor(int s)
        {
            if (uninstall) return new[] { "PageUninstall", "PageProgress", "PageDone" }[s];
            return new[] { "PageIntro", "PageLicense", "PageDest", "PageProgress", "PageDone" }[s];
        }

        void Go(int s)
        {
            step = s;
            string page = PageFor(s);
            foreach (UIElement child in ((Grid)Find("Pages")).Children)
            {
                var fe = (FrameworkElement)child;
                fe.Visibility = fe.Name == page ? Visibility.Visible : Visibility.Collapsed;
            }
            var shown = (FrameworkElement)Find(page);
            var move = new TranslateTransform(0, 8);
            shown.RenderTransform = move;
            var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
            shown.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(260)) { EasingFunction = ease });
            move.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(8, 0, TimeSpan.FromMilliseconds(320)) { EasingFunction = ease });

            RenderSteps();
            var next = Btn("BtnNext");
            var back = Btn("BtnBack");
            var second = Btn("BtnSecondary");
            second.Visibility = Visibility.Collapsed;
            back.Visibility = Visibility.Visible;
            back.IsEnabled = s > 0;
            next.IsEnabled = true;
            next.Content = "Continue";

            if (page == "PageDest")
            {
                Text("DestTitle").Text = "Standard Install on “" + DriveLabel(installDir) + "”";
                Text("DestBody").Text = "This will take about 350 MB of space on your computer.";
                Text("DestPath").Text = installDir;
                next.Content = "Install";
                second.Visibility = Visibility.Visible;
            }
            else if (page == "PageUninstall")
            {
                next.Content = "Uninstall";
                back.Visibility = Visibility.Collapsed;
                Text("UninstallBody").Text = "BitChord will be removed from this PC, with its shortcuts.\n" + installDir;
            }
            else if (page == "PageProgress")
            {
                next.IsEnabled = false;
                back.IsEnabled = false;
            }
            else if (page == "PageDone")
            {
                back.Visibility = succeeded && !uninstall ? Visibility.Visible : Visibility.Collapsed;
                back.IsEnabled = true;
                back.Content = "Close";
                next.Content = succeeded && !uninstall ? "Open BitChord" : "Close";
                AnimateDone();
            }
        }

        void Next()
        {
            if (busy) return;
            string page = PageFor(step);
            if (page == "PageLicense" && !agreed) { ShowSheet(); return; }
            if (page == "PageDest") { Go(3); RunInstall(); return; }
            if (page == "PageUninstall") { Go(1); RunUninstall(); return; }
            if (page == "PageDone")
            {
                if (succeeded && !uninstall) Launch();
                Window.Close();
                return;
            }
            Go(step + 1);
        }

        void Back()
        {
            if (busy) return;
            if (PageFor(step) == "PageDone") { Window.Close(); return; }
            if (step > 0) Go(step - 1);
        }

        void ShowSheet()
        {
            var sheet = (FrameworkElement)Find("Sheet");
            var scrim = (FrameworkElement)Find("SheetScrim");
            scrim.Visibility = Visibility.Visible;
            sheet.Visibility = Visibility.Visible;
            var move = (TranslateTransform)sheet.RenderTransform;
            var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
            move.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(-sheet.ActualHeight - 60, 0, TimeSpan.FromMilliseconds(300)) { EasingFunction = ease });
            scrim.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(220)));
        }

        void HideSheet()
        {
            ((FrameworkElement)Find("Sheet")).Visibility = Visibility.Collapsed;
            ((FrameworkElement)Find("SheetScrim")).Visibility = Visibility.Collapsed;
        }

        void AnimateDone()
        {
            var circle = (Ellipse)Find("DoneCircle");
            var glyph = (System.Windows.Shapes.Path)Find("DoneGlyph");
            if (!succeeded)
            {
                circle.Fill = Hex("#FFFF3B30");
                glyph.Data = Geometry.Parse("M22,22 L42,42 M42,22 L22,42");
            }
            var scale = (ScaleTransform)((FrameworkElement)Find("DoneMark")).RenderTransform;
            var spring = new ElasticEase { Oscillations = 1, Springiness = 5, EasingMode = EasingMode.EaseOut };
            scale.BeginAnimation(ScaleTransform.ScaleXProperty, new DoubleAnimation(0.3, 1, TimeSpan.FromMilliseconds(600)) { EasingFunction = spring });
            scale.BeginAnimation(ScaleTransform.ScaleYProperty, new DoubleAnimation(0.3, 1, TimeSpan.FromMilliseconds(600)) { EasingFunction = spring });
        }

        void ChangeLocation()
        {
            using (var dialog = new System.Windows.Forms.FolderBrowserDialog())
            {
                dialog.Description = "Choose where to install BitChord. A BitChord folder is made inside it.";
                dialog.SelectedPath = System.IO.Path.GetDirectoryName(installDir);
                dialog.ShowNewFolderButton = true;
                if (dialog.ShowDialog() != System.Windows.Forms.DialogResult.OK) return;
                string chosen = dialog.SelectedPath;
                // Always its own folder: never install loose into (or later delete) a folder the user chose.
                if (!string.Equals(System.IO.Path.GetFileName(chosen.TrimEnd('\\')), "BitChord", StringComparison.OrdinalIgnoreCase))
                    chosen = System.IO.Path.Combine(chosen, "BitChord");
                installDir = chosen;
                Go(step);
            }
        }

        // ---- Progress -------------------------------------------------------------------------

        void Progress(double fraction, string text, string detail)
        {
            Window.Dispatcher.BeginInvoke(new Action(() =>
            {
                var fill = (Border)Find("ProgressFill");
                double width = ((FrameworkElement)fill.Parent).ActualWidth * Math.Max(0, Math.Min(1, fraction));
                fill.BeginAnimation(FrameworkElement.WidthProperty, new DoubleAnimation(width, TimeSpan.FromMilliseconds(180)));
                if (text != null) Text("ProgressText").Text = text;
                Text("ProgressDetail").Text = detail ?? "";
            }));
        }

        void Finish(bool ok, string title, string body)
        {
            Window.Dispatcher.BeginInvoke(new Action(() =>
            {
                busy = false;
                succeeded = ok;
                Text("DoneTitle").Text = title;
                Text("DoneBody").Text = body;
                Go(uninstall ? 2 : 4);
            }));
        }

        // ---- Install ----------------------------------------------------------------------------

        static string DefaultDir()
        {
            return System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", "BitChord");
        }

        static string DriveLabel(string path)
        {
            try
            {
                var d = new DriveInfo(System.IO.Path.GetPathRoot(path));
                string name = string.IsNullOrEmpty(d.VolumeLabel) ? "Local Disk" : d.VolumeLabel;
                return name + " (" + d.Name.TrimEnd('\\') + ")";
            }
            catch { return "this PC"; }
        }

        void RunInstall()
        {
            busy = true;
            bool desktop = ((CheckBox)Find("OptDesktop")).IsChecked == true;
            bool start = ((CheckBox)Find("OptStart")).IsChecked == true;
            bool login = ((CheckBox)Find("OptLogin")).IsChecked == true;
            string dir = installDir;
            new Thread(() =>
            {
                try
                {
                    Progress(0.02, "Preparing for installation…", null);
                    CloseRunning(dir);
                    RemoveOlderInstalls(dir);

                    using (var file = new FileStream(self, FileMode.Open, FileAccess.Read, FileShare.Read))
                    {
                        long stubLength;
                        var zip = OpenPayload(file, out stubLength);
                        if (Directory.Exists(dir) && File.Exists(System.IO.Path.Combine(dir, "BitChord.exe")))
                        {
                            Progress(0.04, "Removing the previous version…", null);
                            DeleteDirectory(dir);
                        }
                        Directory.CreateDirectory(dir);

                        var entries = zip.Entries.Where(e => e.FullName.Length > 0).ToList();
                        long total = Math.Max(1, entries.Sum(e => e.Length));
                        long done = 0;
                        string root = System.IO.Path.GetFullPath(dir + "\\");
                        foreach (var entry in entries)
                        {
                            string target = System.IO.Path.GetFullPath(System.IO.Path.Combine(dir, entry.FullName.Replace('/', '\\')));
                            if (!target.StartsWith(root, StringComparison.OrdinalIgnoreCase)) continue;
                            if (entry.FullName.EndsWith("/")) { Directory.CreateDirectory(target); continue; }
                            Directory.CreateDirectory(System.IO.Path.GetDirectoryName(target));
                            entry.ExtractToFile(target, true);
                            done += entry.Length;
                            Progress(0.05 + 0.85 * done / total, "Writing files…", entry.FullName);
                        }

                        Progress(0.92, "Registering BitChord…", null);
                        // The uninstaller: this exe without the app riding on it.
                        string uninstaller = System.IO.Path.Combine(dir, "Uninstall BitChord.exe");
                        using (var outFile = new FileStream(uninstaller, FileMode.Create, FileAccess.Write))
                        {
                            file.Position = 0;
                            CopyBytes(file, outFile, stubLength);
                        }
                        string exe = System.IO.Path.Combine(dir, "BitChord.exe");
                        WriteUninstallEntry(dir, exe, uninstaller);

                        Progress(0.96, "Adding shortcuts…", null);
                        if (start) Shortcut(StartMenuLink(), exe, dir);
                        if (desktop) Shortcut(DesktopLink(), exe, dir);
                        using (var run = Registry.CurrentUser.CreateSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run"))
                        {
                            if (login) run.SetValue("BitChord", "\"" + exe + "\"");
                            else if (run.GetValue("BitChord") != null) run.DeleteValue("BitChord");
                        }
                    }
                    Progress(1, "Done.", null);
                    Thread.Sleep(350);
                    Finish(true, "The installation was successful.", "BitChord is installed. Find it in the Start menu" + (desktop ? " and on your desktop." : "."));
                }
                catch (Exception ex)
                {
                    Finish(false, "The installation failed.", ex.Message);
                }
            }) { IsBackground = true }.Start();
        }

        static ZipArchive OpenPayload(FileStream file, out long stubLength)
        {
            if (file.Length < 16) throw new InvalidDataException("This installer is incomplete. Download it again.");
            var trailer = new byte[16];
            file.Position = file.Length - 16;
            ReadExactly(file, trailer, 16);
            if (Encoding.ASCII.GetString(trailer, 8, 8) != Magic) throw new InvalidDataException("This installer is incomplete. Download it again.");
            long zipLength = BitConverter.ToInt64(trailer, 0);
            stubLength = file.Length - 16 - zipLength;
            return new ZipArchive(new Slice(file, stubLength, zipLength), ZipArchiveMode.Read, true);
        }

        static void ReadExactly(Stream s, byte[] buffer, int count)
        {
            int read = 0;
            while (read < count)
            {
                int n = s.Read(buffer, read, count - read);
                if (n <= 0) throw new EndOfStreamException();
                read += n;
            }
        }

        static void CopyBytes(Stream from, Stream to, long count)
        {
            var buffer = new byte[1 << 16];
            while (count > 0)
            {
                int n = from.Read(buffer, 0, (int)Math.Min(buffer.Length, count));
                if (n <= 0) throw new EndOfStreamException();
                to.Write(buffer, 0, n);
                count -= n;
            }
        }

        static void WriteUninstallEntry(string dir, string exe, string uninstaller)
        {
            long size = 0;
            try { size = new DirectoryInfo(dir).EnumerateFiles("*", SearchOption.AllDirectories).Sum(f => f.Length) / 1024; } catch { }
            using (var k = Registry.CurrentUser.CreateSubKey(UninstallKey))
            {
                k.SetValue("DisplayName", "BitChord");
                k.SetValue("DisplayVersion", Version);
                k.SetValue("Publisher", "BitChord");
                k.SetValue("DisplayIcon", exe + ",0");
                k.SetValue("InstallLocation", dir);
                k.SetValue("UninstallString", "\"" + uninstaller + "\"");
                k.SetValue("URLInfoAbout", "https://github.com/kushagrasinghx/BitChord");
                k.SetValue("EstimatedSize", (int)Math.Min(int.MaxValue, size), RegistryValueKind.DWord);
                k.SetValue("NoModify", 1, RegistryValueKind.DWord);
                k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
                k.SetValue("InstallDate", DateTime.Now.ToString("yyyyMMdd"));
            }
        }

        // An earlier BitChord installed by the old NSIS installer: take its place.
        static void RemoveOlderInstalls(string dir)
        {
            try
            {
                using (var root = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Uninstall", true))
                {
                    if (root == null) return;
                    foreach (string name in root.GetSubKeyNames())
                    {
                        if (name == "BitChord") continue;
                        using (var k = root.OpenSubKey(name))
                        {
                            string display = k == null ? null : k.GetValue("DisplayName") as string;
                            if (display == null || !display.StartsWith("BitChord", StringComparison.OrdinalIgnoreCase)) continue;
                            string location = k.GetValue("InstallLocation") as string;
                            if (!string.IsNullOrEmpty(location) && File.Exists(System.IO.Path.Combine(location, "BitChord.exe"))
                                && !string.Equals(System.IO.Path.GetFullPath(location).TrimEnd('\\'), System.IO.Path.GetFullPath(dir).TrimEnd('\\'), StringComparison.OrdinalIgnoreCase))
                            {
                                CloseRunning(location);
                                DeleteDirectory(location);
                            }
                        }
                        root.DeleteSubKeyTree(name, false);
                    }
                }
            }
            catch { }
        }

        static string StartMenuLink()
        {
            return System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), "BitChord.lnk");
        }

        static string DesktopLink()
        {
            return System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "BitChord.lnk");
        }

        static void Shortcut(string link, string target, string dir)
        {
            Type t = Type.GetTypeFromProgID("WScript.Shell");
            dynamic shell = Activator.CreateInstance(t);
            dynamic s = shell.CreateShortcut(link);
            s.TargetPath = target;
            s.WorkingDirectory = dir;
            s.IconLocation = target + ",0";
            s.Description = "BitChord";
            s.Save();
        }

        void Launch()
        {
            try { Process.Start(new ProcessStartInfo(System.IO.Path.Combine(installDir, "BitChord.exe")) { WorkingDirectory = installDir }); } catch { }
        }

        // ---- Uninstall ----------------------------------------------------------------------

        void RunUninstall()
        {
            busy = true;
            bool removeData = ((CheckBox)Find("OptRemoveData")).IsChecked == true;
            string dir = installDir;
            new Thread(() =>
            {
                try
                {
                    Window.Dispatcher.BeginInvoke(new Action(() => Text("ProgressTitle").Text = "Uninstalling BitChord"));
                    Progress(0.05, "Closing BitChord…", null);
                    CloseRunning(dir);
                    Progress(0.15, "Removing shortcuts…", null);
                    foreach (var link in new[] { StartMenuLink(), DesktopLink() })
                        try { if (File.Exists(link)) File.Delete(link); } catch { }
                    using (var run = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run", true))
                        if (run != null && run.GetValue("BitChord") != null) run.DeleteValue("BitChord");

                    if (File.Exists(System.IO.Path.Combine(dir, "BitChord.exe")))
                    {
                        var files = new DirectoryInfo(dir).GetFiles("*", SearchOption.AllDirectories);
                        for (int i = 0; i < files.Length; i++)
                        {
                            try { files[i].Attributes = FileAttributes.Normal; files[i].Delete(); } catch { }
                            if (i % 10 == 0) Progress(0.2 + 0.65 * i / Math.Max(1, files.Length), "Removing files…", files[i].Name);
                        }
                        DeleteDirectory(dir);
                    }

                    if (removeData)
                    {
                        Progress(0.9, "Removing your settings…", null);
                        DeleteDirectory(System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "BitChord"));
                    }
                    Registry.CurrentUser.DeleteSubKeyTree(UninstallKey, false);
                    Progress(1, "Done.", null);
                    Thread.Sleep(300);
                    Finish(true, "BitChord was removed.", removeData ? "BitChord and your settings are gone from this PC." : "Your settings and sign-ins are kept, ready for when you install BitChord again.");
                }
                catch (Exception ex)
                {
                    Finish(false, "BitChord couldn't be fully removed.", ex.Message);
                }
                finally
                {
                    // This copy lives in %TEMP%: remove it once it has exited.
                    try
                    {
                        Process.Start(new ProcessStartInfo("cmd.exe", "/c ping -n 30 127.0.0.1 >nul & del /f /q \"" + Process.GetCurrentProcess().MainModule.FileName + "\"")
                        { CreateNoWindow = true, WindowStyle = ProcessWindowStyle.Hidden, UseShellExecute = false });
                    }
                    catch { }
                }
            }) { IsBackground = true }.Start();
        }

        // ---- Shared -----------------------------------------------------------------------

        static void CloseRunning(string dir)
        {
            string root = System.IO.Path.GetFullPath(dir).TrimEnd('\\') + "\\";
            foreach (var p in Process.GetProcessesByName("BitChord"))
            {
                try
                {
                    string path = p.MainModule.FileName;
                    if (!path.StartsWith(root, StringComparison.OrdinalIgnoreCase)) continue;
                    p.CloseMainWindow();
                    if (!p.WaitForExit(3000)) p.Kill();
                    p.WaitForExit(3000);
                }
                catch { }
            }
        }

        static void DeleteDirectory(string dir)
        {
            for (int attempt = 0; attempt < 5; attempt++)
            {
                try
                {
                    if (!Directory.Exists(dir)) return;
                    foreach (var f in new DirectoryInfo(dir).GetFiles("*", SearchOption.AllDirectories)) f.Attributes = FileAttributes.Normal;
                    Directory.Delete(dir, true);
                    return;
                }
                catch { Thread.Sleep(400); }
            }
        }

        // ---- Plumbing -----------------------------------------------------------------------

        static Stream Resource(string name)
        {
            return Assembly.GetExecutingAssembly().GetManifestResourceStream(name);
        }

        static BitmapSource LoadImage(string name)
        {
            var img = new BitmapImage();
            img.BeginInit();
            img.StreamSource = Resource(name);
            img.CacheOption = BitmapCacheOption.OnLoad;
            img.EndInit();
            img.Freeze();
            return img;
        }

        object Find(string name) { return Window.FindName(name); }
        Button Btn(string name) { return (Button)Find(name); }
        TextBlock Text(string name) { return (TextBlock)Find(name); }
        Image Img(string name) { return (Image)Find(name); }
    }

    /// <summary>A read-only window onto part of a stream: the zip riding at the end of the exe.</summary>
    class Slice : Stream
    {
        readonly Stream inner;
        readonly long start;
        readonly long length;
        long position;

        public Slice(Stream inner, long start, long length) { this.inner = inner; this.start = start; this.length = length; }
        public override bool CanRead { get { return true; } }
        public override bool CanSeek { get { return true; } }
        public override bool CanWrite { get { return false; } }
        public override long Length { get { return length; } }
        public override long Position { get { return position; } set { position = value; } }
        public override void Flush() { }
        public override int Read(byte[] buffer, int offset, int count)
        {
            long left = length - position;
            if (left <= 0) return 0;
            if (count > left) count = (int)left;
            inner.Position = start + position;
            int n = inner.Read(buffer, offset, count);
            position += n;
            return n;
        }
        public override long Seek(long offset, SeekOrigin origin)
        {
            if (origin == SeekOrigin.Begin) position = offset;
            else if (origin == SeekOrigin.Current) position += offset;
            else position = length + offset;
            return position;
        }
        public override void SetLength(long value) { throw new NotSupportedException(); }
        public override void Write(byte[] buffer, int offset, int count) { throw new NotSupportedException(); }
    }
}
