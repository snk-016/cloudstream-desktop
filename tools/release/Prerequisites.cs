// SPDX-License-Identifier: GPL-3.0-only
// Adapted from snk-016/cloudstream-desktop v1.0.0 for embedded MSI verification.
using Microsoft.Win32;
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Windows.Forms;

internal static class Prerequisites
{
    private const string Product = "CloudStream Desktop";
    private const string RuntimeId = "{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}";
    private const string WebViewPage = "https://developer.microsoft.com/microsoft-edge/webview2/";
    private const string FrameworkPage = "https://dotnet.microsoft.com/download/dotnet-framework";
    private const string VcPage = "https://aka.ms/vc14/vc_redist.x64.exe";
    private static readonly Version MinimumVc = new Version(14, 40, 33810, 0);
    private const string WindowsPage = "https://www.microsoft.com/software-download/windows11";
    private static readonly string SystemDirectory = Environment.GetFolderPath(Environment.SpecialFolder.System);


    private sealed class Status
    {
        internal readonly bool Supported, VisualCpp, WebView, Framework, MpvNet, Mpv, Vlc;
        internal Status(bool supported, bool visualCpp, bool webView, bool framework, bool mpvNet, bool mpv, bool vlc)
        {
            Supported = supported; VisualCpp = visualCpp; WebView = webView; Framework = framework;
            MpvNet = mpvNet; Mpv = mpv; Vlc = vlc;
        }

        internal string[] Describe()
        {
            return new[] {
                "Windows 10 build 19044 or later, x64 | " + (Supported ? "Installed" : "Unsupported") + " | Required",
                "Java 17 | Bundled | Universal CRT supplied by Windows",
                "Microsoft Visual C++ x64 " + MinimumVc + " or later | " +
                    (VisualCpp ? "Installed" : "Missing or outdated") + " | Required",
                "Download from Microsoft | " + VcPage,
                "WebView2 Evergreen Runtime | " + State(WebView) + " | Required for internal playback and browser verification",
                ".NET Framework 4.6.2 or later | " + State(Framework) + " | Optional for the WebView2 bridge",
                "mpv.net | " + State(MpvNet) + " | Optional media player",
                "mpv | " + State(Mpv) + " | Optional media player",
                "VLC | " + State(Vlc) + " | Optional media player"
            };
        }

        private static string State(bool found) { return found ? "Installed" : "Missing"; }
    }

    private static object RegistryValue(RegistryHive hive, RegistryView view, string key, string value)
    {
        using (var root = RegistryKey.OpenBaseKey(hive, view))
        using (var entry = root.OpenSubKey(key))
            return entry == null ? null : entry.GetValue(value);
    }

    private static bool HasEvergreen(object value)
    {
        Version version;
        return Version.TryParse(value as string, out version) && version > new Version(0, 0, 0, 0);
    }

    private static bool HasVisualCpp()
    {
        const string key = @"SOFTWARE\Microsoft\VisualStudio\14.0\VC\Runtimes\x64";
        var version = RegistryValue(RegistryHive.LocalMachine, RegistryView.Registry64, key, "Version") as string;
        Version installed;
        if (!Equals(RegistryValue(RegistryHive.LocalMachine, RegistryView.Registry64, key, "Installed"), 1) ||
            version == null || !Version.TryParse(version.TrimStart('v', 'V'), out installed) ||
            installed < MinimumVc || !File.Exists(Path.Combine(SystemDirectory, "ucrtbase.dll"))) return false;
        return new[] { "msvcp140.dll", "vcruntime140.dll", "vcruntime140_1.dll" }.All(name => {
            var path = Path.Combine(SystemDirectory, name);
            if (!File.Exists(path)) return false;
            var info = FileVersionInfo.GetVersionInfo(path);
            return new Version(info.FileMajorPart, info.FileMinorPart, info.FileBuildPart, info.FilePrivatePart) >= MinimumVc;
        });
    }

    private static Status Detect()
    {
        const RegistryHive machine = RegistryHive.LocalMachine;
        const RegistryView native = RegistryView.Registry64;
        const string versionKey = @"SOFTWARE\Microsoft\Windows NT\CurrentVersion";
        int build;
        var architecture = RegistryValue(machine, native,
            @"SYSTEM\CurrentControlSet\Control\Session Manager\Environment", "PROCESSOR_ARCHITECTURE") as string;
        bool supported = Environment.Is64BitOperatingSystem && architecture == "AMD64" &&
            Int32.TryParse(RegistryValue(machine, native, versionKey, "CurrentBuildNumber") as string, out build) &&
            build >= 19044 &&
            Convert.ToInt32(RegistryValue(machine, native, versionKey, "CurrentMajorVersionNumber")) >= 10;
        string webViewKey = @"SOFTWARE\Microsoft\EdgeUpdate\Clients\" + RuntimeId;
        bool webView = HasEvergreen(RegistryValue(machine, RegistryView.Registry32, webViewKey, "pv")) ||
            HasEvergreen(RegistryValue(RegistryHive.CurrentUser, native, webViewKey, "pv"));
        bool framework = Convert.ToInt32(RegistryValue(machine, native,
            @"SOFTWARE\Microsoft\NET Framework Setup\NDP\v4\Full", "Release")) >= 394802;
        return new Status(supported, HasVisualCpp(), webView, framework,
            FindPlayer("mpvnet.exe", "mpv.net"), FindPlayer("mpv.exe", "mpv"), FindPlayer("vlc.exe", @"VideoLAN\VLC"));
    }

    private static bool FindPlayer(string executable, string directory)
    {
        const string key = @"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\";
        foreach (var hive in new[] { RegistryHive.CurrentUser, RegistryHive.LocalMachine })
            foreach (var view in new[] { RegistryView.Registry64, RegistryView.Registry32 })
            {
                var registered = RegistryValue(hive, view, key + executable, "") as string;
                if (registered != null && File.Exists(registered.Trim('"'))) return true;
            }
        var roots = (Environment.GetEnvironmentVariable("PATH") ?? "").Split(Path.PathSeparator)
            .Concat(new[] {
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), directory),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86), directory),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", directory),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "scoop", "apps", directory, "current"),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "chocolatey", "bin")
            });
        return roots.Any(root => !String.IsNullOrWhiteSpace(root) &&
            Path.IsPathRooted(root.Trim('"')) && File.Exists(Path.Combine(root.Trim('"'), executable)));
    }

    [STAThread]
    private static int Main(string[] args)
    {
        try
        {
            if (args.Length == 2 && (args[0] == "--report" || args[0] == "--simulate-missing"))
            {
                var result = args[0] == "--report" ? Detect() : new Status(true, false, false, false, false, false, false);
                File.WriteAllLines(args[1], result.Describe());
                return 0;
            }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            var status = Detect();
            bool setup = typeof(Prerequisites).Assembly.GetManifestResourceNames().Contains("Application.msi");
            if (!Show(status, setup, Detect)) return 2;
            if (!setup || args.Contains("--preview")) return 0;
            return InstallMsi();
        }
        catch (Exception error)
        {
            MessageBox.Show("The prerequisite check could not complete. " + error.Message,
                Product, MessageBoxButtons.OK, MessageBoxIcon.Warning);
            return 1;
        }
    }

    private static bool Show(Status status, bool setup, Func<Status> recheck)
    {
        using (var dialog = new Form { Text = Product + (setup ? " Setup" : " Prerequisites"),
            StartPosition = FormStartPosition.CenterScreen, ClientSize = new Size(760, 370),
            FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false,
            AutoScaleMode = AutoScaleMode.Dpi })
        {
            var layout = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 4, ColumnCount = 1, Padding = new Padding(16) };
            layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            layout.Controls.Add(new Label { AutoSize = true, Text = "System requirements for CloudStream Desktop " + InstallerIdentity.Version });
            var rows = new ListBox { Dock = DockStyle.Fill, IntegralHeight = false };
            layout.Controls.Add(rows);
            var links = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill };
            AddLink(links, "Visual C++ x64", VcPage);
            AddLink(links, "Windows", WindowsPage);
            AddLink(links, "WebView2", WebViewPage);
            AddLink(links, ".NET Framework", FrameworkPage);
            AddLink(links, "mpv.net", "https://github.com/mpvnet-player/mpv.net/releases");
            AddLink(links, "mpv", "https://mpv.io/installation/");
            AddLink(links, "VLC", "https://www.videolan.org/vlc/");
            layout.Controls.Add(links);
            var actions = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill, FlowDirection = FlowDirection.RightToLeft };
            var next = new Button { AutoSize = true, Text = setup ? "Install application" : "Close", DialogResult = DialogResult.OK };
            var cancel = new Button { AutoSize = true, Text = "Cancel", DialogResult = DialogResult.Cancel };
            var refresh = new Button { AutoSize = true, Text = "Recheck" };
            Action<Status> render = value => {
                rows.Items.Clear();
                rows.Items.AddRange(value.Describe());
                next.Enabled = value.Supported && value.VisualCpp;
            };
            refresh.Click += delegate {
                try { render(recheck()); }
                catch (Exception) { MessageBox.Show(dialog, "The check failed. Try Recheck again.", Product); }
            };
            render(status);
            actions.Controls.Add(next);
            actions.Controls.Add(cancel);
            actions.Controls.Add(refresh);
            layout.Controls.Add(actions);
            dialog.Controls.Add(layout);
            dialog.AcceptButton = next;
            dialog.CancelButton = cancel;
            return dialog.ShowDialog() == DialogResult.OK;
        }
    }

    private static void AddLink(Control parent, string title, string url)
    {
        var link = new LinkLabel { AutoSize = true, Text = title, Margin = new Padding(5) };
        link.LinkClicked += delegate {
            try { Process.Start(new ProcessStartInfo(url) { UseShellExecute = true }); }
            catch (Exception) { MessageBox.Show("Open this official download page when online:\n" + url, Product); }
        };
        parent.Controls.Add(link);
    }

    private static int InstallMsi()
    {
        string path = Path.Combine(Path.GetTempPath(), "CloudStream-" + Guid.NewGuid().ToString("N") + ".msi");
        using (var stream = typeof(Prerequisites).Assembly.GetManifestResourceStream("Application.msi"))
        using (var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            stream.CopyTo(output);
        try { return VerifyAndInstall(path); }
        finally { File.Delete(path); }
    }

    private static int VerifyAndInstall(string path)
    {
        using (var msi = File.Open(path, FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            using (var sha = SHA256.Create())
            {
                var actual = BitConverter.ToString(sha.ComputeHash(msi)).Replace("-", "");
                if (!String.Equals(actual, InstallerIdentity.Sha256, StringComparison.OrdinalIgnoreCase))
                    throw new IOException("The MSI checksum differs from this Setup build.");
            }
            using (var installer = Process.Start(new ProcessStartInfo(Path.Combine(SystemDirectory, "msiexec.exe"),
                "/i \"" + path + "\"") { UseShellExecute = false }))
            {
                installer.WaitForExit();
                if (installer.ExitCode == 1602) MessageBox.Show("Installation canceled.", Product);
                else if (installer.ExitCode == 3010) MessageBox.Show("Installation completed. Restart Windows to finish.", Product);
                else if (installer.ExitCode != 0) MessageBox.Show("Windows Installer returned " + installer.ExitCode + ".", Product);
                return installer.ExitCode;
            }
        }
    }
}
