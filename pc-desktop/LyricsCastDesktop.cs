using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace LyricsCastDesktop
{
    static class Program
    {
        private const string MutexName = "LyricsCastDesktop_SingleInstance_Mutex";
        private const string ShowEventName = "LyricsCastDesktop_ShowWindow_Event";

        [STAThread]
        static void Main()
        {
            bool createdNew;
            using (Mutex mutex = new Mutex(true, MutexName, out createdNew))
            {
                if (!createdNew)
                {
                    try
                    {
                        using (EventWaitHandle showEvt = EventWaitHandle.OpenExisting(ShowEventName))
                        {
                            showEvt.Set();
                        }
                    }
                    catch { }
                    return;
                }

                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                Application.Run(new MainForm(ShowEventName));
            }
        }
    }

    public class MainForm : Form
    {
        private readonly Color ColBgCenter = Color.FromArgb(66, 22, 11);
        private readonly Color ColBgEdge = Color.FromArgb(18, 6, 4);
        private readonly Color ColCard = Color.FromArgb(20, 21, 27);
        private readonly Color ColBorder = Color.FromArgb(143, 46, 38);
        private readonly Color ColRed = Color.FromArgb(250, 63, 46);
        private readonly Color ColGold = Color.FromArgb(255, 200, 44);
        private readonly Color ColGreen = Color.FromArgb(76, 217, 100);
        private readonly Color ColMuted = Color.FromArgb(154, 143, 141);

        private Process serverProcess;
        private readonly int serverPort;
        private bool serverRunning = false;
        private bool isQuitting = false;
        private bool trayTipShownOnce = false;
        private int lastClientCount = 0;
        private string currentAddress = "";
        private string qrLoadedForAddress = "";
        private string lastServerError = "";
        private bool pollBusy = false;

        private readonly System.Windows.Forms.Timer pollTimer;
        private readonly EventWaitHandle showEvent;
        private readonly Thread showListenerThread;

        private NotifyIcon trayIcon;
        private ToolStripMenuItem trayNowPlayingItem;

        private Label lblStatusBadge;
        private PictureBox pbQr;
        private Label lblIpAddress;
        private Button btnCopyIp;
        private Label lblClients;
        private Label lblTrackTitle;
        private Label lblTrackArtist;
        private CheckBox chkCloseToTray;
        private CheckBox chkAutoHideOnConnect;
        private Button btnHideTray;
        private Button btnToggleServer;
        private Button btnFirewall;
        private Label lblFooterHint;

        public MainForm(string showEventName)
        {
            int envPort;
            if (!int.TryParse(Environment.GetEnvironmentVariable("LYRICSCAST_PORT"), out envPort) || envPort <= 0)
            {
                envPort = 8765;
            }
            this.serverPort = envPort;

            this.Text = "LyricsCast PC — Masaüstü Kontrol";
            this.ClientSize = new Size(650, 430);
            this.FormBorderStyle = FormBorderStyle.FixedSingle;
            this.MaximizeBox = false;
            this.StartPosition = FormStartPosition.CenterScreen;
            this.DoubleBuffered = true;
            this.BackColor = ColBgEdge;

            try
            {
                Icon appIcon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
                if (appIcon != null) this.Icon = appIcon;
            }
            catch { }

            BuildUi();
            BuildTray();

            showEvent = new EventWaitHandle(false, EventResetMode.AutoReset, showEventName);
            showListenerThread = new Thread(ListenForShowSignal);
            showListenerThread.IsBackground = true;
            showListenerThread.Start();

            pollTimer = new System.Windows.Forms.Timer();
            pollTimer.Interval = 1500;
            pollTimer.Tick += delegate { PollServerAsync(); };

            this.Shown += delegate
            {
                StartServer();
                pollTimer.Start();
            };

            this.Resize += delegate
            {
                if (this.WindowState == FormWindowState.Minimized && chkCloseToTray.Checked)
                {
                    HideToTray();
                }
            };

            this.FormClosing += OnMainFormClosing;
        }

        protected override void OnPaintBackground(PaintEventArgs e)
        {
            Rectangle rect = this.ClientRectangle;
            if (rect.Width <= 0 || rect.Height <= 0) return;

            using (GraphicsPath path = new GraphicsPath())
            {
                int pad = Math.Max(rect.Width, rect.Height) / 3;
                path.AddEllipse(rect.X - pad, rect.Y - pad, rect.Width + pad * 2, rect.Height + pad * 2);
                using (PathGradientBrush brush = new PathGradientBrush(path))
                {
                    brush.CenterColor = ColBgCenter;
                    brush.SurroundColors = new Color[] { ColBgEdge };
                    e.Graphics.FillRectangle(brush, rect);
                }
            }
        }

        private void BuildUi()
        {
            Font fTitle = new Font("Consolas", 14f, FontStyle.Bold);
            Font fSub = new Font("Segoe UI", 9f, FontStyle.Regular);
            Font fLabel = new Font("Segoe UI", 9.5f, FontStyle.Bold);
            Font fMono = new Font("Consolas", 10.5f, FontStyle.Bold);
            Font fTrack = new Font("Segoe UI", 10.5f, FontStyle.Bold);

            // Top Header Card
            Panel headerPanel = CreateCardPanel(new Rectangle(18, 16, 614, 54));
            Label lblLogo = new Label();
            lblLogo.Text = "♪  LYRICSCAST PC";
            lblLogo.Font = fTitle;
            lblLogo.ForeColor = ColGold;
            lblLogo.AutoSize = true;
            lblLogo.Location = new Point(16, 15);
            headerPanel.Controls.Add(lblLogo);

            lblStatusBadge = new Label();
            lblStatusBadge.Text = "● BAŞLATILIYOR...";
            lblStatusBadge.Font = new Font("Consolas", 9.5f, FontStyle.Bold);
            lblStatusBadge.ForeColor = ColGold;
            lblStatusBadge.AutoSize = false;
            lblStatusBadge.TextAlign = ContentAlignment.MiddleRight;
            lblStatusBadge.Size = new Size(220, 26);
            lblStatusBadge.Location = new Point(378, 14);
            headerPanel.Controls.Add(lblStatusBadge);
            this.Controls.Add(headerPanel);

            // Left Panel: QR Code + IP
            Panel qrCard = CreateCardPanel(new Rectangle(18, 84, 246, 306));

            Label lblQrHeader = new Label();
            lblQrHeader.Text = "TELEFONDAN QR OKUTUN";
            lblQrHeader.Font = new Font("Consolas", 9f, FontStyle.Bold);
            lblQrHeader.ForeColor = Color.White;
            lblQrHeader.TextAlign = ContentAlignment.MiddleCenter;
            lblQrHeader.Size = new Size(226, 22);
            lblQrHeader.Location = new Point(10, 12);
            qrCard.Controls.Add(lblQrHeader);

            Panel qrFrame = new Panel();
            qrFrame.Size = new Size(192, 192);
            qrFrame.Location = new Point(27, 40);
            qrFrame.BackColor = ColCard;
            qrFrame.Paint += delegate(object s, PaintEventArgs pe)
            {
                using (Pen p = new Pen(ColRed, 2f))
                {
                    pe.Graphics.DrawRectangle(p, 1, 1, qrFrame.Width - 2, qrFrame.Height - 2);
                }
            };

            pbQr = new PictureBox();
            pbQr.Size = new Size(184, 184);
            pbQr.Location = new Point(4, 4);
            pbQr.SizeMode = PictureBoxSizeMode.Zoom;
            pbQr.BackColor = ColCard;
            qrFrame.Controls.Add(pbQr);
            qrCard.Controls.Add(qrFrame);

            lblIpAddress = new Label();
            lblIpAddress.Text = "IP aranıyor...";
            lblIpAddress.Font = fMono;
            lblIpAddress.ForeColor = ColGold;
            lblIpAddress.TextAlign = ContentAlignment.MiddleCenter;
            lblIpAddress.Size = new Size(226, 22);
            lblIpAddress.Location = new Point(10, 238);
            qrCard.Controls.Add(lblIpAddress);

            btnCopyIp = CreateStyledButton("IP ADRESİNİ KOPYALA", new Rectangle(27, 265, 192, 28), false);
            btnCopyIp.Font = new Font("Consolas", 8.5f, FontStyle.Bold);
            btnCopyIp.Click += delegate
            {
                if (!string.IsNullOrEmpty(currentAddress))
                {
                    try
                    {
                        Clipboard.SetText(currentAddress);
                        lblFooterHint.Text = "Kopyalandı: " + currentAddress;
                    }
                    catch { }
                }
            };
            qrCard.Controls.Add(btnCopyIp);
            this.Controls.Add(qrCard);

            // Right Top: Connection & Now Playing Card
            Panel infoCard = CreateCardPanel(new Rectangle(278, 84, 354, 152));

            lblClients = new Label();
            lblClients.Text = "Bağlı Android Cihaz: 0";
            lblClients.Font = fLabel;
            lblClients.ForeColor = ColMuted;
            lblClients.Size = new Size(326, 24);
            lblClients.Location = new Point(14, 14);
            infoCard.Controls.Add(lblClients);

            Panel divider = new Panel();
            divider.BackColor = Color.FromArgb(58, 30, 26);
            divider.Size = new Size(326, 1);
            divider.Location = new Point(14, 44);
            infoCard.Controls.Add(divider);

            Label lblNowCap = new Label();
            lblNowCap.Text = "ŞU AN ÇALAN ŞARKI";
            lblNowCap.Font = new Font("Consolas", 8.5f, FontStyle.Bold);
            lblNowCap.ForeColor = ColGold;
            lblNowCap.Size = new Size(326, 18);
            lblNowCap.Location = new Point(14, 54);
            infoCard.Controls.Add(lblNowCap);

            lblTrackTitle = new Label();
            lblTrackTitle.Text = "Aktif şarkı bekleniyor...";
            lblTrackTitle.Font = fTrack;
            lblTrackTitle.ForeColor = Color.White;
            lblTrackTitle.AutoEllipsis = true;
            lblTrackTitle.Size = new Size(326, 26);
            lblTrackTitle.Location = new Point(14, 76);
            infoCard.Controls.Add(lblTrackTitle);

            lblTrackArtist = new Label();
            lblTrackArtist.Text = "Spotify, YouTube veya VLC'den müzik açın";
            lblTrackArtist.Font = fSub;
            lblTrackArtist.ForeColor = ColMuted;
            lblTrackArtist.AutoEllipsis = true;
            lblTrackArtist.Size = new Size(326, 22);
            lblTrackArtist.Location = new Point(14, 104);
            infoCard.Controls.Add(lblTrackArtist);

            this.Controls.Add(infoCard);

            // Right Bottom: Options & Buttons Card
            Panel ctrlCard = CreateCardPanel(new Rectangle(278, 248, 354, 142));

            chkCloseToTray = new CheckBox();
            chkCloseToTray.Text = "Küçültünce / kapatınca (X) sistem tepsisine gizle";
            chkCloseToTray.Checked = true;
            chkCloseToTray.Font = fSub;
            chkCloseToTray.ForeColor = Color.White;
            chkCloseToTray.BackColor = ColCard;
            chkCloseToTray.AutoSize = true;
            chkCloseToTray.Location = new Point(14, 12);
            ctrlCard.Controls.Add(chkCloseToTray);

            chkAutoHideOnConnect = new CheckBox();
            chkAutoHideOnConnect.Text = "Telefon bağlanınca otomatik tepsiye gizle";
            chkAutoHideOnConnect.Checked = false;
            chkAutoHideOnConnect.Font = fSub;
            chkAutoHideOnConnect.ForeColor = ColMuted;
            chkAutoHideOnConnect.BackColor = ColCard;
            chkAutoHideOnConnect.AutoSize = true;
            chkAutoHideOnConnect.Location = new Point(14, 36);
            ctrlCard.Controls.Add(chkAutoHideOnConnect);

            btnHideTray = CreateStyledButton("SİSTEM TEPSİSİNE GİZLE", new Rectangle(14, 66, 326, 32), true);
            btnHideTray.Click += delegate { HideToTray(); };
            ctrlCard.Controls.Add(btnHideTray);

            btnToggleServer = CreateStyledButton("SUNUCUYU DURDUR", new Rectangle(14, 104, 158, 28), false);
            btnToggleServer.Font = new Font("Consolas", 8.5f, FontStyle.Bold);
            btnToggleServer.Click += delegate
            {
                if (serverRunning) StopServer();
                else StartServer();
            };
            ctrlCard.Controls.Add(btnToggleServer);

            btnFirewall = CreateStyledButton("GÜVENLİK DUVARI İZNİ", new Rectangle(182, 104, 158, 28), false);
            btnFirewall.Font = new Font("Consolas", 8.5f, FontStyle.Bold);
            btnFirewall.ForeColor = ColGold;
            btnFirewall.Click += delegate { RunFirewallSetup(); };
            ctrlCard.Controls.Add(btnFirewall);

            this.Controls.Add(ctrlCard);

            // Footer hint
            lblFooterHint = new Label();
            lblFooterHint.Text = "Aynı Wi-Fi'daki Android uygulaması bilgisayarı otomatik bulur. Tamamen kapatmak için sağ alttaki tepsi ikonuna sağ tıklayın.";
            lblFooterHint.Font = new Font("Segoe UI", 8f, FontStyle.Regular);
            lblFooterHint.ForeColor = ColMuted;
            lblFooterHint.BackColor = Color.Transparent;
            lblFooterHint.Size = new Size(614, 20);
            lblFooterHint.Location = new Point(18, 400);
            this.Controls.Add(lblFooterHint);
        }

        private Panel CreateCardPanel(Rectangle bounds)
        {
            Panel p = new Panel();
            p.Bounds = bounds;
            p.BackColor = ColCard;
            p.Paint += delegate(object s, PaintEventArgs pe)
            {
                using (Pen pen = new Pen(ColBorder, 1.2f))
                {
                    pe.Graphics.DrawRectangle(pen, 0, 0, p.Width - 1, p.Height - 1);
                }
            };
            return p;
        }

        private Button CreateStyledButton(string text, Rectangle bounds, bool primary)
        {
            Button b = new Button();
            b.Text = text;
            b.Bounds = bounds;
            b.FlatStyle = FlatStyle.Flat;
            b.Cursor = Cursors.Hand;
            b.Font = new Font("Consolas", 9.5f, FontStyle.Bold);
            b.ForeColor = Color.White;
            b.BackColor = primary ? ColRed : Color.FromArgb(24, 26, 36);
            b.FlatAppearance.BorderColor = primary ? ColGold : ColBorder;
            b.FlatAppearance.BorderSize = primary ? 2 : 1;
            b.FlatAppearance.MouseOverBackColor = primary ? Color.FromArgb(225, 50, 36) : Color.FromArgb(38, 40, 54);
            return b;
        }

        private void BuildTray()
        {
            ContextMenuStrip menu = new ContextMenuStrip();

            ToolStripMenuItem showItem = new ToolStripMenuItem("Pencereyi Göster");
            showItem.Font = new Font("Segoe UI", 9f, FontStyle.Bold);
            showItem.Click += delegate { RestoreFromTray(); };
            menu.Items.Add(showItem);

            trayNowPlayingItem = new ToolStripMenuItem("Şarkı bekleniyor...");
            trayNowPlayingItem.Enabled = false;
            menu.Items.Add(trayNowPlayingItem);

            menu.Items.Add(new ToolStripSeparator());

            ToolStripMenuItem prevItem = new ToolStripMenuItem("◀ Önceki Şarkı");
            prevItem.Click += delegate { SendQuickControl("previous"); };
            menu.Items.Add(prevItem);

            ToolStripMenuItem playPauseItem = new ToolStripMenuItem("▶ / ❚❚ Oynat / Duraklat");
            playPauseItem.Click += delegate { SendQuickControl("play_pause"); };
            menu.Items.Add(playPauseItem);

            ToolStripMenuItem nextItem = new ToolStripMenuItem("▶ Sonraki Şarkı");
            nextItem.Click += delegate { SendQuickControl("next"); };
            menu.Items.Add(nextItem);

            menu.Items.Add(new ToolStripSeparator());

            ToolStripMenuItem restartItem = new ToolStripMenuItem("Sunucuyu Yeniden Başlat");
            restartItem.Click += delegate
            {
                StopServer();
                StartServer();
            };
            menu.Items.Add(restartItem);

            ToolStripMenuItem exitItem = new ToolStripMenuItem("Çıkış (Sunucuyu Kapat)");
            exitItem.Click += delegate { QuitApplication(); };
            menu.Items.Add(exitItem);

            trayIcon = new NotifyIcon();
            trayIcon.Text = "LyricsCast PC Sunucusu";
            trayIcon.Icon = this.Icon ?? SystemIcons.Application;
            trayIcon.ContextMenuStrip = menu;
            trayIcon.Visible = true;
            trayIcon.DoubleClick += delegate { RestoreFromTray(); };
        }

        private void HideToTray()
        {
            this.Hide();
            this.ShowInTaskbar = false;
            if (!trayTipShownOnce)
            {
                trayTipShownOnce = true;
                trayIcon.ShowBalloonTip(
                    2500,
                    "LyricsCast arka planda çalışıyor",
                    "Tekrar açmak için sistem tepsisindeki sarı nota simgesine çift tıklayın.",
                    ToolTipIcon.Info
                );
            }
        }

        private void RestoreFromTray()
        {
            this.ShowInTaskbar = true;
            this.Show();
            this.WindowState = FormWindowState.Normal;
            this.Activate();
            this.BringToFront();
        }

        private void ListenForShowSignal()
        {
            while (!isQuitting)
            {
                try
                {
                    if (showEvent.WaitOne(500) && !isQuitting)
                    {
                        this.BeginInvoke(new MethodInvoker(RestoreFromTray));
                    }
                }
                catch { break; }
            }
        }

        private void OnMainFormClosing(object sender, FormClosingEventArgs e)
        {
            if (!isQuitting && e.CloseReason == CloseReason.UserClosing && chkCloseToTray.Checked)
            {
                e.Cancel = true;
                HideToTray();
                return;
            }
            CleanupOnExit();
        }

        private void QuitApplication()
        {
            isQuitting = true;
            CleanupOnExit();
            Application.Exit();
        }

        private void CleanupOnExit()
        {
            isQuitting = true;
            try { pollTimer.Stop(); } catch { }
            StopServer();
            try
            {
                if (trayIcon != null)
                {
                    trayIcon.Visible = false;
                    trayIcon.Dispose();
                }
            }
            catch { }
        }

        private string EnsureServerDirectory()
        {
            // 1. Prefer adjacent pc-server folder if present (portable ZIP or dev folder)
            string adjacent = Path.Combine(Application.StartupPath, "pc-server");
            if (File.Exists(Path.Combine(adjacent, "server.js")))
            {
                return adjacent;
            }

            // 2. Standalone single-file EXE mode: extract embedded pc-server.zip once into %LOCALAPPDATA%
            string appDataRoot = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "LyricsCast",
                "runtime-1.0.0"
            );
            string extractedServer = Path.Combine(appDataRoot, "pc-server");
            string marker = Path.Combine(extractedServer, ".ready-1.0.0");

            if (File.Exists(marker) && File.Exists(Path.Combine(extractedServer, "server.js")))
            {
                return extractedServer;
            }

            Assembly asm = Assembly.GetExecutingAssembly();
            using (Stream resStream = asm.GetManifestResourceStream("pc-server.zip"))
            {
                if (resStream == null) return adjacent;

                if (this.IsHandleCreated)
                {
                    lblStatusBadge.Text = "● HAZIRLANIYOR...";
                    lblFooterHint.Text = "İlk çalıştırma için dahili sunucu dosyaları hazırlanıyor...";
                    Application.DoEvents();
                }

                if (Directory.Exists(extractedServer))
                {
                    try { Directory.Delete(extractedServer, true); } catch { }
                }
                Directory.CreateDirectory(extractedServer);

                string tempZip = Path.Combine(Path.GetTempPath(), "lyricscast_runtime_" + Guid.NewGuid().ToString("N") + ".zip");
                try
                {
                    using (FileStream fs = File.Create(tempZip))
                    {
                        resStream.CopyTo(fs);
                    }
                    ZipFile.ExtractToDirectory(tempZip, extractedServer);
                    File.WriteAllText(marker, "1.0.0");
                }
                finally
                {
                    try { if (File.Exists(tempZip)) File.Delete(tempZip); } catch { }
                }
            }

            return extractedServer;
        }

        private void StartServer()
        {
            StopServer();

            string serverDir;
            try
            {
                serverDir = EnsureServerDirectory();
            }
            catch (Exception ex)
            {
                lblStatusBadge.Text = "● KURULUM HATASI";
                lblStatusBadge.ForeColor = ColRed;
                lblFooterHint.Text = "Sunucu hazırlanamadı: " + ex.Message;
                return;
            }

            string scriptPath = Path.Combine(serverDir, "server.js");
            if (!File.Exists(scriptPath))
            {
                lblStatusBadge.Text = "● pc-server BULUNAMADI";
                lblStatusBadge.ForeColor = ColRed;
                lblFooterHint.Text = "Hata: pc-server\\server.js bulunamadı.";
                return;
            }

            string bundledNode = Path.Combine(serverDir, "node.exe");
            string nodeExe = File.Exists(bundledNode) ? bundledNode : "node.exe";

            try
            {
                ProcessStartInfo psi = new ProcessStartInfo();
                psi.FileName = nodeExe;
                psi.Arguments = "\"server.js\"";
                psi.WorkingDirectory = serverDir;
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.WindowStyle = ProcessWindowStyle.Hidden;
                psi.EnvironmentVariables["PORT"] = serverPort.ToString();
                psi.RedirectStandardOutput = true;
                psi.RedirectStandardError = true;

                lastServerError = "";
                serverProcess = new Process();
                serverProcess.StartInfo = psi;
                serverProcess.EnableRaisingEvents = true;
                serverProcess.OutputDataReceived += delegate { };
                serverProcess.ErrorDataReceived += delegate(object s, DataReceivedEventArgs errEvt)
                {
                    if (!string.IsNullOrEmpty(errEvt.Data))
                    {
                        if (errEvt.Data.IndexOf("EADDRINUSE", StringComparison.OrdinalIgnoreCase) >= 0)
                        {
                            lastServerError = "Port " + serverPort + " zaten kullanımda (açık konsol sunucusu varsa kapatın).";
                        }
                        else if (string.IsNullOrEmpty(lastServerError))
                        {
                            lastServerError = errEvt.Data;
                        }
                    }
                };
                serverProcess.Exited += delegate
                {
                    if (!isQuitting && this.IsHandleCreated)
                    {
                        this.BeginInvoke(new MethodInvoker(delegate
                        {
                            serverRunning = false;
                            lblStatusBadge.Text = "● DURDURULDU";
                            lblStatusBadge.ForeColor = ColRed;
                            btnToggleServer.Text = "SUNUCUYU BAŞLAT";
                            if (!string.IsNullOrEmpty(lastServerError))
                            {
                                lblFooterHint.Text = lastServerError;
                            }
                        }));
                    }
                };

                serverProcess.Start();
                serverProcess.BeginOutputReadLine();
                serverProcess.BeginErrorReadLine();

                serverRunning = true;
                qrLoadedForAddress = "";
                lblStatusBadge.Text = "● BAŞLATILIYOR...";
                lblStatusBadge.ForeColor = ColGold;
                btnToggleServer.Text = "SUNUCUYU DURDUR";
            }
            catch (Exception ex)
            {
                serverRunning = false;
                lblStatusBadge.Text = "● BAŞLATMA HATASI";
                lblStatusBadge.ForeColor = ColRed;
                lblFooterHint.Text = "Hata: " + ex.Message;
            }
        }

        private void StopServer()
        {
            serverRunning = false;
            Process proc = serverProcess;
            serverProcess = null;

            if (proc != null)
            {
                try
                {
                    if (!proc.HasExited)
                    {
                        // Kill node.exe AND its hidden PowerShell SMTC bridge child process cleanly
                        ProcessStartInfo killPsi = new ProcessStartInfo("taskkill", "/PID " + proc.Id + " /T /F");
                        killPsi.CreateNoWindow = true;
                        killPsi.UseShellExecute = false;
                        killPsi.WindowStyle = ProcessWindowStyle.Hidden;
                        using (Process kp = Process.Start(killPsi))
                        {
                            if (kp != null) kp.WaitForExit(2000);
                        }
                    }
                }
                catch { }
                try { proc.Dispose(); } catch { }
            }

            if (this.IsHandleCreated && !isQuitting)
            {
                lblStatusBadge.Text = "● DURDURULDU";
                lblStatusBadge.ForeColor = ColRed;
                btnToggleServer.Text = "SUNUCUYU BAŞLAT";
                lblClients.Text = "Bağlı Android Cihaz: 0";
                lblClients.ForeColor = ColMuted;
            }
        }

        private void PollServerAsync()
        {
            if (!serverRunning || pollBusy || isQuitting) return;
            pollBusy = true;

            ThreadPool.QueueUserWorkItem(delegate
            {
                try
                {
                    using (WebClient wc = new WebClient())
                    {
                        wc.Encoding = Encoding.UTF8;
                        string json = wc.DownloadString("http://127.0.0.1:" + serverPort + "/api/state");
                        JavaScriptSerializer ser = new JavaScriptSerializer();
                        Dictionary<string, object> root = ser.Deserialize<Dictionary<string, object>>(json);

                        string primaryIp = root.ContainsKey("primaryIp") ? Convert.ToString(root["primaryIp"]) : "127.0.0.1";
                        int port = root.ContainsKey("port") ? Convert.ToInt32(root["port"]) : serverPort;
                        int clients = root.ContainsKey("clients") ? Convert.ToInt32(root["clients"]) : 0;
                        string addr = primaryIp + ":" + port;

                        bool active = false;
                        string title = "";
                        string artist = "";
                        string pbStatus = "";

                        if (root.ContainsKey("state") && root["state"] is Dictionary<string, object>)
                        {
                            Dictionary<string, object> st = (Dictionary<string, object>)root["state"];
                            active = st.ContainsKey("active") && Convert.ToBoolean(st["active"]);
                            title = st.ContainsKey("title") ? Convert.ToString(st["title"]) : "";
                            artist = st.ContainsKey("artist") ? Convert.ToString(st["artist"]) : "";
                            pbStatus = st.ContainsKey("playbackStatus") ? Convert.ToString(st["playbackStatus"]) : "";
                        }

                        Image qrImg = null;
                        if (qrLoadedForAddress != addr)
                        {
                            try
                            {
                                byte[] pngBytes = wc.DownloadData("http://127.0.0.1:" + serverPort + "/api/qr.png");
                                using (MemoryStream ms = new MemoryStream(pngBytes))
                                {
                                    qrImg = Image.FromStream(ms);
                                }
                            }
                            catch { }
                        }

                        if (!isQuitting && this.IsHandleCreated)
                        {
                            this.BeginInvoke(new MethodInvoker(delegate
                            {
                                currentAddress = addr;
                                lblStatusBadge.Text = "● ÇALIŞIYOR";
                                lblStatusBadge.ForeColor = ColGreen;
                                lblIpAddress.Text = addr;

                                if (qrImg != null)
                                {
                                    Image old = pbQr.Image;
                                    pbQr.Image = qrImg;
                                    if (old != null) old.Dispose();
                                    qrLoadedForAddress = addr;
                                }

                                lblClients.Text = "Bağlı Android Cihaz: " + clients;
                                lblClients.ForeColor = clients > 0 ? ColGreen : ColMuted;

                                if (active && !string.IsNullOrEmpty(title))
                                {
                                    lblTrackTitle.Text = title;
                                    string statusTr = pbStatus == "Playing" ? "Çalıyor" : (pbStatus == "Paused" ? "Duraklatıldı" : pbStatus);
                                    lblTrackArtist.Text = (string.IsNullOrEmpty(artist) ? "Bilinmeyen Sanatçı" : artist) + "  •  " + statusTr;
                                    string shortTrack = title.Length > 42 ? title.Substring(0, 42) + "…" : title;
                                    trayNowPlayingItem.Text = "♪ " + shortTrack;
                                    string tip = "LyricsCast — " + shortTrack;
                                    trayIcon.Text = tip.Length > 63 ? tip.Substring(0, 63) : tip;
                                }
                                else
                                {
                                    lblTrackTitle.Text = "Aktif şarkı bekleniyor...";
                                    lblTrackArtist.Text = "Spotify, YouTube veya VLC'den müzik açın";
                                    trayNowPlayingItem.Text = "Aktif şarkı yok";
                                    trayIcon.Text = "LyricsCast PC (Bağlı: " + clients + ")";
                                }

                                // Auto-hide to tray when first phone connects if user opted in
                                if (chkAutoHideOnConnect.Checked && clients > 0 && lastClientCount == 0 && this.Visible)
                                {
                                    HideToTray();
                                }
                                lastClientCount = clients;
                            }));
                        }
                    }
                }
                catch { }
                finally
                {
                    pollBusy = false;
                }
            });
        }

        private void SendQuickControl(string action)
        {
            if (!serverRunning) return;
            ThreadPool.QueueUserWorkItem(delegate
            {
                try
                {
                    using (WebClient wc = new WebClient())
                    {
                        wc.UploadString("http://127.0.0.1:" + serverPort + "/api/control/" + action, "POST", "{}");
                    }
                }
                catch { }
            });
        }

        private void RunFirewallSetup()
        {
            try
            {
                string args = "/c netsh advfirewall firewall delete rule name=\"LyricsCast TCP 8765\" >nul 2>&1 & " +
                              "netsh advfirewall firewall delete rule name=\"LyricsCast UDP 41234\" >nul 2>&1 & " +
                              "netsh advfirewall firewall add rule name=\"LyricsCast TCP 8765\" dir=in action=allow protocol=TCP localport=8765 profile=private & " +
                              "netsh advfirewall firewall add rule name=\"LyricsCast UDP 41234\" dir=in action=allow protocol=UDP localport=41234 profile=private";

                ProcessStartInfo psi = new ProcessStartInfo("cmd.exe", args);
                psi.Verb = "runas";
                psi.WindowStyle = ProcessWindowStyle.Hidden;
                psi.UseShellExecute = true;

                using (Process p = Process.Start(psi))
                {
                    if (p != null) p.WaitForExit(10000);
                }

                lblFooterHint.Text = "Güvenlik duvarı izni (TCP 8765 & UDP 41234) başarıyla eklendi!";
                MessageBox.Show(
                    "Yerel Wi-Fi ağı için TCP 8765 ve UDP 41234 portlarına izin verildi.",
                    "LyricsCast Güvenlik Duvarı",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Information
                );
            }
            catch
            {
                lblFooterHint.Text = "Güvenlik duvarı izni iptal edildi.";
            }
        }
    }
}
