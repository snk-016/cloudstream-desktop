using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace CloudStream.WebView2Bridge
{
    public class SessionCookie
    {
        public string name { get; set; }
        public string value { get; set; }
        public string domain { get; set; }
        public string path { get; set; }
        public long expiresAt { get; set; }
        public bool secure { get; set; }
        public bool httpOnly { get; set; }
        public bool? hostOnly { get; set; }
        public string sameSite { get; set; }
    }

    public class SessionData
    {
        public string host { get; set; }
        public string userAgent { get; set; }
        public Dictionary<string, string> cookies { get; set; }
        public List<SessionCookie> cookieEntries { get; set; }
        public long createdAt { get; set; }
        public long expiresAt { get; set; }
        public bool clearanceAcquired { get; set; }
    }

    public class BridgeResult
    {
        public bool candidateCollected { get; set; }
        public bool success { get; set; }
        public string stage { get; set; }
        public string host { get; set; }
        public string title { get; set; }
        public Dictionary<string, string> cookies { get; set; }
        public List<SessionCookie> cookieEntries { get; set; }
        public string userAgent { get; set; }
        public bool savedToVault { get; set; }
        public string vaultPath { get; set; }
        public long durationMs { get; set; }
        public string reason { get; set; }
        public string error { get; set; }
    }

    public static class Program
    {
        private static JavaScriptSerializer _json = new JavaScriptSerializer();

        [STAThread]
        public static int Main(string[] args)
        {
            try
            {
                Console.InputEncoding = new UTF8Encoding(false);
                Console.OutputEncoding = new UTF8Encoding(false);
                string url = null;
                string host = null;
                double autoTimeoutSec = 4.0;
                bool allowInteractive = true;
                double maxInteractiveTimeoutSec = 60.0;
                string vaultDir = null;
                bool saveVault = true;
                string userDataDir = null;
                string rehydrateVaultDir = null;
                string decryptSessionFile = null;
                string protectSessionFile = null;
                bool manualVerification = false;
                string fixtureOrigin = null;

                for (int i = 0; i < args.Length; i++)
                {
                    string a = args[i];
                    if (a.Equals("--manual-verification", StringComparison.OrdinalIgnoreCase)) manualVerification = true;
                    else if (a.Equals("--fixture-origin", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length) fixtureOrigin = args[++i];
                    else if (a.Equals("--url", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        url = args[++i];
                    else if (a.Equals("--host", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        host = args[++i];
                    else if (a.Equals("--auto-timeout", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        double.TryParse(args[++i], out autoTimeoutSec);
                    else if (a.Equals("--interactive", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        bool.TryParse(args[++i], out allowInteractive);
                    else if (a.Equals("--max-interactive-timeout", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        double.TryParse(args[++i], out maxInteractiveTimeoutSec);
                    else if (a.Equals("--vault-dir", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        vaultDir = args[++i];
                    else if (a.Equals("--save-vault", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        bool.TryParse(args[++i], out saveVault);
                    else if (a.Equals("--user-data-dir", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        userDataDir = args[++i];
                    else if (a.Equals("--rehydrate-vault", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        rehydrateVaultDir = args[++i];
                    else if (a.Equals("--decrypt-session", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        decryptSessionFile = args[++i];
                    else if (a.Equals("--protect-session", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                        protectSessionFile = args[++i];
                }

                // Handle rehydrate vault command
                if (!string.IsNullOrEmpty(rehydrateVaultDir))
                {
                    return RehydrateVault(rehydrateVaultDir);
                }

                // Handle decrypt session command
                if (!string.IsNullOrEmpty(decryptSessionFile))
                {
                    return DecryptSession(decryptSessionFile);
                }

                if (!string.IsNullOrEmpty(protectSessionFile))
                {
                    return ProtectSession(protectSessionFile, Console.In.ReadToEnd()) ? 0 : 1;
                }

                if (string.IsNullOrEmpty(url))
                {
                    Console.Error.WriteLine("Error: --url is required.");
                    return 1;
                }

                if (string.IsNullOrEmpty(host))
                {
                    try { host = new Uri(url).Host; } catch { host = "unknown"; }
                }

                if (manualVerification) { saveVault = false; }
                if (!manualVerification && string.IsNullOrEmpty(vaultDir))
                {
                    string localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
                    vaultDir = Path.Combine(localAppData, "CloudStream", "sessions");
                }

                bool isTempUserData = false;
                if (string.IsNullOrEmpty(userDataDir))
                {
                    string tempBase = Path.GetTempPath();
                    userDataDir = Path.Combine(tempBase, "cs_wv2_p_" + Guid.NewGuid().ToString("N").Substring(0, 8));
                    isTempUserData = true;
                }

                if (manualVerification) {
                    Uri target;
                    if (!Uri.TryCreate(url, UriKind.Absolute, out target) || !CloudStreamResolverForm.PermittedInitialOrigin(target, fixtureOrigin) ||
                        !string.Equals(target.DnsSafeHost, host, StringComparison.OrdinalIgnoreCase))
                        throw new InvalidOperationException("Invalid verification origin");
                    string owned = Path.GetFullPath(userDataDir);
                    if (!owned.StartsWith("C:\\", StringComparison.OrdinalIgnoreCase)) throw new InvalidOperationException("Owned C path required");
                    string current = owned;
                    while (!string.IsNullOrEmpty(current)) {
                        if ((Directory.Exists(current) || File.Exists(current)) && (File.GetAttributes(current) & FileAttributes.ReparsePoint) != 0)
                            throw new InvalidOperationException("Reparse path refused");
                        current = Path.GetDirectoryName(current);
                    }
                }
                if (!Directory.Exists(userDataDir))
                {
                    Directory.CreateDirectory(userDataDir);
                }

                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);

                using (var resolver = new CloudStreamResolverForm(
                    url, host, autoTimeoutSec, allowInteractive, maxInteractiveTimeoutSec,
                    vaultDir, saveVault, userDataDir, isTempUserData, manualVerification, fixtureOrigin))
                {
                    Application.Run(resolver);
                    return resolver.ExitCode;
                }
            }
            catch (Exception ex)
            {
                var errResult = new BridgeResult
                {
                    success = false,
                    stage = "ERROR",
                    reason = "EXCEPTION",
                    error = ex.GetType().Name
                };
                Console.WriteLine(_json.Serialize(errResult));
                return 99;
            }
        }

        private static int RehydrateVault(string vaultDir)
        {
            var sessions = new List<SessionData>();
            if (Directory.Exists(vaultDir))
            {
                long now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                foreach (string file in Directory.GetFiles(vaultDir, "*.session"))
                {
                    try
                    {
                        byte[] encBytes = File.ReadAllBytes(file);
                        byte[] plainBytes = ProtectedData.Unprotect(encBytes, null, DataProtectionScope.CurrentUser);
                        string jsonStr = Encoding.UTF8.GetString(plainBytes);
                        var session = _json.Deserialize<SessionData>(jsonStr);
                        if (session != null && session.expiresAt > now && string.Equals(session.host, Path.GetFileNameWithoutExtension(file), StringComparison.OrdinalIgnoreCase))
                        {
                            sessions.Add(session);
                        }
                    }
                    catch { }
                }
            }
            Console.WriteLine(_json.Serialize(sessions));
            return 0;
        }

        private static int DecryptSession(string sessionFile)
        {
            if (!File.Exists(sessionFile))
            {
                Console.Error.WriteLine("Session file unavailable.");
                return 1;
            }
            try
            {
                byte[] encBytes = File.ReadAllBytes(sessionFile);
                byte[] plainBytes = ProtectedData.Unprotect(encBytes, null, DataProtectionScope.CurrentUser);
                string jsonStr = Encoding.UTF8.GetString(plainBytes);
                Console.WriteLine(jsonStr);
                return 0;
            }
            catch
            {
                Console.Error.WriteLine("Could not decrypt session.");
                return 1;
            }
        }
        internal static bool ProtectSession(string finalPath, string json)
        {
            string temporary = null;
            byte[] plaintext = null;
            try
            {
                var session = _json.Deserialize<SessionData>(json);
                if (session == null || !string.Equals(session.host, Path.GetFileNameWithoutExtension(finalPath),
                        StringComparison.OrdinalIgnoreCase))
                    return false;

                var directory = Path.GetDirectoryName(finalPath);
                Directory.CreateDirectory(directory);
                bool replace = File.Exists(finalPath);
                if (replace)
                {
                    // Preserve legacy plaintext or unreadable data for an explicit recovery decision.
                    byte[] previous = ProtectedData.Unprotect(File.ReadAllBytes(finalPath), null, DataProtectionScope.CurrentUser);
                    Array.Clear(previous, 0, previous.Length);
                }

                plaintext = Encoding.UTF8.GetBytes(json);
                byte[] encrypted = ProtectedData.Protect(plaintext, null, DataProtectionScope.CurrentUser);
                temporary = Path.Combine(directory, Guid.NewGuid().ToString("N") + ".session.tmp");
                using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                    output.Write(encrypted, 0, encrypted.Length);
                if (replace)
                    File.Replace(temporary, finalPath, null);
                else
                    File.Move(temporary, finalPath);
                return true;
            }
            catch
            {
                return false;
            }
            finally
            {
                if (plaintext != null) Array.Clear(plaintext, 0, plaintext.Length);
                if (temporary != null)
                {
                    try { File.Delete(temporary); } catch { }
                }
            }
        }

    }

    public class CloudStreamResolverForm : Form
    {
        private static JavaScriptSerializer _json = new JavaScriptSerializer();

        private readonly string _targetUrl;
        private readonly string _cleanHost;
        private readonly double _autoTimeoutSec;
        private readonly bool _allowInteractive;
        private readonly double _maxInteractiveTimeoutSec;
        private readonly string _vaultDir;
        private readonly bool _saveVault;
        private readonly string _userDataDir;
        private readonly bool _isTempUserData;
        private readonly bool _manual;
        private bool _collecting;
        private readonly Uri _approvedOrigin;

        private WebView2 _wv;
        private CoreWebView2Environment _env;
        private System.Windows.Forms.Timer _pollTimer;
        private Stopwatch _stopwatch;

        private uint _browserProcessId = 0;
        private bool _navigationCompleted = false;
        private bool _isStageB = false;
        private bool _completed = false;
        private bool _cancelled = false;
        private string _lastTitle = "";
        private string _effectiveUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0";

        public int ExitCode { get; private set; }

        public CloudStreamResolverForm(
            string url,
            string host,
            double autoTimeoutSec,
            bool allowInteractive,
            double maxInteractiveTimeoutSec,
            string vaultDir,
            bool saveVault,
            string userDataDir,
            bool isTempUserData, bool manualVerification = false, string fixtureOrigin = null)
        {
            _targetUrl = url;
            _cleanHost = host.ToLowerInvariant().Trim();
            _autoTimeoutSec = autoTimeoutSec;
            _allowInteractive = allowInteractive;
            _maxInteractiveTimeoutSec = maxInteractiveTimeoutSec;
            _vaultDir = vaultDir;
            _saveVault = saveVault;
            _userDataDir = userDataDir;
            _isTempUserData = isTempUserData;
            _manual = manualVerification;
            if (_manual) _approvedOrigin = new Uri(url);
            ExitCode = 1;

            InitializeInvisibleForm();
            if (_manual) { TransitionToStageB(); this.Text = "CloudStream — User-assisted verification"; }
        }

        private void InitializeInvisibleForm()
        {
            this.Text = "CloudStream - Session Resolver";
            this.ShowInTaskbar = false;
            this.WindowState = FormWindowState.Normal;
            this.StartPosition = FormStartPosition.Manual;
            this.Location = new Point(-10000, -10000);
            this.Size = new Size(950, 700);
            this.FormBorderStyle = FormBorderStyle.None;
            this.Opacity = 0.01;
            this.BackColor = Color.FromArgb(18, 18, 18);

            _wv = new WebView2();
            _wv.Dock = DockStyle.Fill;
            this.Controls.Add(_wv);

            this.FormClosing += (s, e) =>
            {
                if (!_completed)
                {
                    _cancelled = true;
                    OnCancelled();
                }
            };
        }

        protected override async void OnShown(EventArgs e)
        {
            base.OnShown(e);
            _stopwatch = Stopwatch.StartNew();

            try
            {
                _env = await CoreWebView2Environment.CreateAsync(null, _userDataDir, null);
                await _wv.EnsureCoreWebView2Async(_env);
                try { _browserProcessId = _wv.CoreWebView2.BrowserProcessId; } catch { }

                _wv.CoreWebView2.Settings.IsStatusBarEnabled = false;
                _wv.CoreWebView2.Settings.AreDefaultContextMenusEnabled = false;
                _wv.CoreWebView2.Settings.AreDevToolsEnabled = false;
                _wv.CoreWebView2.Settings.AreBrowserAcceleratorKeysEnabled = false;

                // Strictly prevent any new windows, tabs, or popups from launching external browser processes
                _wv.CoreWebView2.NewWindowRequested += (s, args) =>
                {
                    args.Handled = true;
                    if (!_manual && !string.IsNullOrEmpty(args.Uri))
                    {
                        _wv.CoreWebView2.Navigate(args.Uri);
                    }
                };

                _wv.NavigationCompleted += async (s, args) =>
                {
                    _navigationCompleted = args.IsSuccess;
                    if (!_manual) await CheckVerificationState();
                };

                if (_manual) {
                    _wv.CoreWebView2.NavigationStarting += (sender, nav) => {
                        _navigationCompleted = false;
                        Uri destination;
                        if (!Uri.TryCreate(nav.Uri, UriKind.Absolute, out destination) || !SameOrigin(_approvedOrigin, destination)) {
                            nav.Cancel = true;
                            FinishManualFailure("MANUAL_ORIGIN_BLOCKED", "Navigation outside approved origin", 21);
                        }
                    };
                    _wv.CoreWebView2.DownloadStarting += (sender, download) => { download.Cancel = true; };
                    _wv.CoreWebView2.PermissionRequested += (sender, permission) => { permission.State = CoreWebView2PermissionState.Deny; };
                }
                _wv.CoreWebView2.Navigate(_targetUrl);

                _pollTimer = new System.Windows.Forms.Timer();
                _pollTimer.Interval = 200;
                _pollTimer.Tick += (s, args) => OnPollTick();
                _pollTimer.Start();
            }
            catch (Exception ex)
            {
                _completed = true;
                ExitCode = 90;
                var res = new BridgeResult
                {
                    success = false,
                    stage = "INIT_ERROR",
                    host = _cleanHost,
                    reason = "FAILED_TO_INIT_WEBVIEW2",
                    error = ex.GetType().Name
                };
                Console.WriteLine(_json.Serialize(res));
                this.Close();
            }
        }

        private async void OnPollTick()
        {
            if (_completed || _cancelled) return;

            double elapsedSec = _stopwatch.Elapsed.TotalSeconds;

            if (_manual) {
                if (elapsedSec >= _maxInteractiveTimeoutSec) FinishManualFailure("MANUAL_TIMEOUT", "User interaction timed out", 20);
                return;
            }
            // Step 1: Check if already verified
            await CheckVerificationState();
            if (_completed) return;

            // Step 2: Stage A Expiration Check
            if (!_isStageB && elapsedSec >= _autoTimeoutSec)
            {
                if (!_allowInteractive)
                {
                    // No interactive fallback requested
                    _completed = true;
                    ExitCode = 10;
                    var res = new BridgeResult
                    {
                        success = false,
                        stage = "STAGE_A_EXPIRED",
                        host = _cleanHost,
                        title = _lastTitle,
                        reason = "CHALLENGE_REQUIRES_INTERACTION",
                        durationMs = _stopwatch.ElapsedMilliseconds
                    };
                    Console.WriteLine(_json.Serialize(res));
                    this.Close();
                    return;
                }

                // Transition to Stage B: Show embedded interactive dialog
                TransitionToStageB();
            }

            // Step 3: Stage B Timeout Check
            if (_isStageB && elapsedSec >= (_autoTimeoutSec + _maxInteractiveTimeoutSec))
            {
                _completed = true;
                ExitCode = 20;
                var res = new BridgeResult
                {
                    success = false,
                    stage = "STAGE_B_TIMEOUT",
                    host = _cleanHost,
                    title = _lastTitle,
                    reason = "INTERACTIVE_CHALLENGE_TIMED_OUT",
                    durationMs = _stopwatch.ElapsedMilliseconds
                };
                Console.WriteLine(_json.Serialize(res));
                this.Close();
                return;
            }
        }

        private void TransitionToStageB()
        {
            _isStageB = true;

            // Configure dialog appearance using CloudStream Dark Theme
            this.SuspendLayout();

            this.Text = "CloudStream — Security Verification";
            this.FormBorderStyle = FormBorderStyle.FixedDialog;
            this.MaximizeBox = false;
            this.MinimizeBox = false;
            this.ShowInTaskbar = false; // Strictly suppress taskbar icon
            this.TopMost = true;

            // Top Header Panel
            var headerPanel = new Panel();
            headerPanel.Dock = DockStyle.Top;
            headerPanel.Height = 70;
            headerPanel.BackColor = Color.FromArgb(24, 24, 27);
            headerPanel.Padding = new Padding(16, 10, 16, 10);

            var titleLabel = new Label();
            titleLabel.Text = "Security Verification Required";
            titleLabel.Font = new Font("Segoe UI", 12F, FontStyle.Bold);
            titleLabel.ForeColor = Color.FromArgb(0, 229, 255); // Cyan accent
            titleLabel.AutoSize = true;
            titleLabel.Location = new Point(16, 12);
            headerPanel.Controls.Add(titleLabel);

            var subtitleLabel = new Label();
            subtitleLabel.Text = _manual ? "Service: " + _approvedOrigin.GetLeftPart(UriPartial.Authority) : "Please complete the verification below to continue to " + _cleanHost;
            subtitleLabel.Font = new Font("Segoe UI", 9F, FontStyle.Regular);
            subtitleLabel.ForeColor = Color.FromArgb(180, 180, 180);
            subtitleLabel.AutoSize = true;
            subtitleLabel.Location = new Point(16, 38);
            headerPanel.Controls.Add(subtitleLabel);

            var cancelButton = new Button();
            cancelButton.Text = "Cancel";
            cancelButton.Font = new Font("Segoe UI", 9F, FontStyle.Regular);
            cancelButton.ForeColor = Color.White;
            cancelButton.BackColor = Color.FromArgb(45, 45, 50);
            cancelButton.FlatStyle = FlatStyle.Flat;
            cancelButton.FlatAppearance.BorderSize = 0;
            cancelButton.Size = new Size(80, 32);
            cancelButton.Location = new Point(this.ClientSize.Width - 100, 18);
            cancelButton.Anchor = AnchorStyles.Top | AnchorStyles.Right;
            cancelButton.Click += (s, e) =>
            {
                _cancelled = true;
                this.Close();
            };
            headerPanel.Controls.Add(cancelButton);
            // The panel has its default width before parenting. Compute right-aligned
            // positions after layout instead of anchoring against that temporary width.
            headerPanel.SizeChanged += (sender, args) => { cancelButton.Left = headerPanel.ClientSize.Width - 96; };
            if (_manual) {
                var continueButton = new Button();
                continueButton.Text = "Return to app";
                continueButton.Size = new Size(120, 32);
                continueButton.ForeColor = Color.White;
                continueButton.BackColor = Color.FromArgb(45, 45, 50);
                continueButton.FlatStyle = FlatStyle.Flat;
                continueButton.Location = new Point(this.ClientSize.Width - 245, 18);
                continueButton.Anchor = AnchorStyles.Top | AnchorStyles.Right;
                continueButton.Click += async (sender, args) => { await CollectManualCandidate(); };
                headerPanel.Controls.Add(continueButton);
                headerPanel.SizeChanged += (sender, args) => { continueButton.Left = headerPanel.ClientSize.Width - 232; };
            }

            this.Controls.Add(headerPanel);
            _wv.BringToFront();

            // Center dialog on screen
            var screenArea = Screen.PrimaryScreen.WorkingArea;
            int dlgWidth = _manual ? 880 : 920;
            int dlgHeight = _manual ? 580 : 680;
            this.Size = new Size(dlgWidth, dlgHeight);
            this.Location = new Point((screenArea.Width - dlgWidth) / 2, (screenArea.Height - dlgHeight) / 2);
            this.Opacity = 1.0;

            this.ResumeLayout(true);
            this.BringToFront();
            this.Activate();
        }

        public static bool PermittedInitialOrigin(Uri target, string fixtureOrigin) {
            if (!string.IsNullOrEmpty(target.UserInfo) || !string.IsNullOrEmpty(target.Query) || !string.IsNullOrEmpty(target.Fragment) || target.AbsolutePath != "/") return false;
            if (target.Scheme == "https") return true;
            return target.Scheme == "http" && target.Host == "127.0.0.1" && !target.IsDefaultPort &&
                target.GetLeftPart(UriPartial.Authority) == fixtureOrigin;
        }

        private static bool SameOrigin(Uri left, Uri right) {
            return string.IsNullOrEmpty(right.UserInfo) && left.Scheme == right.Scheme &&
                string.Equals(left.DnsSafeHost, right.DnsSafeHost, StringComparison.OrdinalIgnoreCase) && left.Port == right.Port;
        }

        private void FinishManualFailure(string stage, string reason, int code) {
            if (_completed || _cancelled) return;
            _completed = true;
            if (_pollTimer != null) _pollTimer.Stop();
            ExitCode = code;
            Console.WriteLine(_json.Serialize(new BridgeResult { success=false, stage=stage, host=_cleanHost, reason=reason }));
            this.Close();
        }

        private async System.Threading.Tasks.Task CollectManualCandidate() {
            if (_completed || _cancelled || _collecting || !_navigationCompleted || _wv.CoreWebView2 == null) return;
            _collecting = true;
            try {
                Uri current;
                if (!Uri.TryCreate(_wv.CoreWebView2.Source, UriKind.Absolute, out current) || !SameOrigin(_approvedOrigin, current)) {
                    FinishManualFailure("MANUAL_ORIGIN_BLOCKED", "Origin unavailable", 21); return;
                }
                string ua = _json.Deserialize<string>(await _wv.CoreWebView2.ExecuteScriptAsync("navigator.userAgent"));
                var entries = new List<SessionCookie>();
                var list = await _wv.CoreWebView2.CookieManager.GetCookiesAsync("");
                foreach (var c in list) {
                    string domain = (c.Domain ?? "").ToLowerInvariant();
                    bool hostOnly = !domain.StartsWith(".", StringComparison.Ordinal);
                    domain = domain.TrimStart('.');
                    if (domain.Length == 0 || (_cleanHost != domain && (hostOnly || !_cleanHost.EndsWith("."+domain,StringComparison.Ordinal)))) continue;
                    entries.Add(new SessionCookie { name=c.Name, value=c.Value, domain=domain, path=c.Path,
                        expiresAt=c.IsSession ? -1L : new DateTimeOffset(c.Expires.ToUniversalTime()).ToUnixTimeMilliseconds(),
                        secure=c.IsSecure, httpOnly=c.IsHttpOnly, hostOnly=hostOnly, sameSite=c.SameSite.ToString() });
                }
                if (_completed || _cancelled) return;
                if (entries.Count > 64 || string.IsNullOrWhiteSpace(ua)) { FinishManualFailure("MANUAL_ERROR", "Candidate unavailable", 22); return; }
                _completed = true;
                if (_pollTimer != null) _pollTimer.Stop();
                ExitCode = 0;
                // This is NOT a verification result and is never persisted by the manual bridge.
                Console.WriteLine(_json.Serialize(new BridgeResult { success=false, candidateCollected=true,
                    stage="MANUAL_CANDIDATE", host=_cleanHost, cookieEntries=entries, userAgent=ua, savedToVault=false }));
                this.Close();
            } catch { FinishManualFailure("MANUAL_ERROR", "Candidate unavailable", 22); }
            finally { _collecting=false; }
        }

        private async System.Threading.Tasks.Task CheckVerificationState()
        {
            if (_completed || _cancelled || _wv == null || _wv.CoreWebView2 == null) return;

            try
            {
                // 1. Fetch current document title
                string titleRaw = await _wv.CoreWebView2.ExecuteScriptAsync("document.title");
                string curTitle = "";
                if (!string.IsNullOrEmpty(titleRaw))
                {
                    curTitle = titleRaw.Trim();
                    if (curTitle.StartsWith("\"") && curTitle.EndsWith("\"") && curTitle.Length >= 2)
                        curTitle = curTitle.Substring(1, curTitle.Length - 2);
                }
                if (!string.IsNullOrEmpty(curTitle)) _lastTitle = curTitle;

                // 2. Fetch User-Agent if not yet stored
                if (_effectiveUserAgent.Contains("Chrome/131.0.0.0"))
                {
                    string uaRaw = await _wv.CoreWebView2.ExecuteScriptAsync("navigator.userAgent");
                    if (!string.IsNullOrEmpty(uaRaw))
                    {
                        string cleanUa = uaRaw.Trim();
                        if (cleanUa.StartsWith("\"") && cleanUa.EndsWith("\"") && cleanUa.Length >= 2)
                            cleanUa = cleanUa.Substring(1, cleanUa.Length - 2);
                        if (!string.IsNullOrEmpty(cleanUa)) _effectiveUserAgent = cleanUa;
                    }
                }

                // 3. Inspect cookies via CookieManager
                var cookieList = await _wv.CoreWebView2.CookieManager.GetCookiesAsync("");
                var cookiesMap = new Dictionary<string, string>();
                var entries = new List<SessionCookie>();
                bool hasCfClearance = false;

                foreach (var c in cookieList)
                {
                    string domain = (c.Domain ?? "").ToLowerInvariant();
                    // Chromium reports domain cookies with a leading dot. Keep the
                    // distinction when normalizing the domain for JVM matching.
                    bool hostOnly = !domain.StartsWith(".", StringComparison.Ordinal);
                    domain = domain.TrimStart('.');
                    if (domain.Length == 0 || (_cleanHost != domain &&
                        (hostOnly || !_cleanHost.EndsWith("." + domain, StringComparison.Ordinal))))
                        continue;

                    cookiesMap[c.Name] = c.Value;
                    entries.Add(new SessionCookie {
                        name = c.Name,
                        value = c.Value,
                        domain = domain,
                        path = c.Path,
                        expiresAt = c.IsSession ? -1L : new DateTimeOffset(c.Expires.ToUniversalTime()).ToUnixTimeMilliseconds(),
                        secure = c.IsSecure,
                        httpOnly = c.IsHttpOnly,
                        hostOnly = hostOnly,
                        sameSite = c.SameSite.ToString()
                    });
                    if (c.Name == "cf_clearance") hasCfClearance = true;
                }

                // Evaluation criteria for verified session:
                // Criteria A: cf_clearance cookie obtained! (Definitive Cloudflare proof)
                // Criteria B: Title does not contain challenge words AND navigation completed successfully
                bool titleIsChallenge = string.IsNullOrWhiteSpace(curTitle)
                    || curTitle.IndexOf("Just a moment", StringComparison.OrdinalIgnoreCase) >= 0
                    || curTitle.IndexOf("Attention Required", StringComparison.OrdinalIgnoreCase) >= 0
                    || curTitle.IndexOf("Cloudflare", StringComparison.OrdinalIgnoreCase) >= 0;

                bool isVerified = hasCfClearance || (!titleIsChallenge && _navigationCompleted);

                if (isVerified)
                {
                    _completed = true;
                    if (_pollTimer != null) _pollTimer.Stop();

                    long now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                    long expires = now + (25 * 60 * 1000L); // 25 min default TTL

                    string vaultPathSaved = null;
                    if (_saveVault && !string.IsNullOrEmpty(_vaultDir))
                    {
                        try
                        {
                            if (Uri.CheckHostName(_cleanHost) == UriHostNameType.Dns ||
                                Uri.CheckHostName(_cleanHost) == UriHostNameType.IPv4)
                            {
                                var sessionData = new SessionData
                                {
                                    host = _cleanHost,
                                    userAgent = _effectiveUserAgent,
                                    cookieEntries = entries.FindAll(cookie => cookie.expiresAt > now),
                                    createdAt = now,
                                    expiresAt = expires,
                                    clearanceAcquired = hasCfClearance
                                };
                                string finalPath = Path.Combine(_vaultDir, _cleanHost + ".session");
                                if (Program.ProtectSession(finalPath, _json.Serialize(sessionData)))
                                    vaultPathSaved = finalPath;
                            }
                        }
                        catch { }
                    }

                    ExitCode = 0;
                    var result = new BridgeResult
                    {
                        success = true,
                        stage = _isStageB ? "STAGE_B_INTERACTIVE" : "STAGE_A_AUTOMATIC",
                        host = _cleanHost,
                        title = curTitle,
                        cookies = cookiesMap,
                        cookieEntries = entries,
                        userAgent = _effectiveUserAgent,
                        savedToVault = (vaultPathSaved != null),
                        vaultPath = vaultPathSaved,
                        durationMs = _stopwatch.ElapsedMilliseconds
                    };

                    Console.WriteLine(_json.Serialize(result));
                    this.Close();
                }
            }
            catch { }
        }

        private void OnCancelled()
        {
            if (_pollTimer != null) _pollTimer.Stop();
            ExitCode = 2;
            var res = new BridgeResult
            {
                success = false,
                stage = _manual ? "MANUAL_CANCELLED" : (_isStageB ? "STAGE_B_CANCELLED" : "STAGE_A_CANCELLED"),
                host = _cleanHost,
                title = _lastTitle,
                reason = "USER_CANCELLED",
                durationMs = _stopwatch != null ? _stopwatch.ElapsedMilliseconds : 0
            };
            Console.WriteLine(_json.Serialize(res));
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                if (_pollTimer != null)
                {
                    _pollTimer.Stop();
                    _pollTimer.Dispose();
                    _pollTimer = null;
                }
                uint pidToKill = _browserProcessId;
                if (_wv != null)
                {
                    _wv.Dispose();
                    _wv = null;
                }
                if (pidToKill > 0)
                {
                    try
                    {
                        var proc = Process.GetProcessById((int)pidToKill);
                        if (proc != null && !proc.HasExited)
                        {
                            var psi = new ProcessStartInfo("taskkill", "/F /T /PID " + pidToKill)
                            {
                                CreateNoWindow = true,
                                UseShellExecute = false
                            };
                            Process.Start(psi);
                        }
                    }
                    catch { }
                }
                if (_isTempUserData && !string.IsNullOrEmpty(_userDataDir))
                {
                    try
                    {
                        if (Directory.Exists(_userDataDir))
                            Directory.Delete(_userDataDir, true);
                    }
                    catch { }
                }
            }
            base.Dispose(disposing);
        }
    }
}
