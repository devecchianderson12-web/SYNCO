using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Net;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows.Forms;

namespace SYNCO
{
    static class Program
    {
        public const string Repo = "devecchianderson12-web/SYNCO";
        public static Icon AppIcon;

        [DllImport("psapi.dll")] static extern bool EmptyWorkingSet(IntPtr h);

        [STAThread]
        static void Main(string[] args)
        {
            bool created;
            using (var mutex = new Mutex(true, "SYNCO-Receptor", out created))
            {
                if (!created) { MessageBox.Show("SYNCO ya está abierto en la bandeja del sistema.", "SYNCO"); return; }
                try { Native.SetProcessDPIAware(); } catch { }
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
                ServerCore.Version = typeof(Program).Assembly.GetName().Version.Major.ToString();
                AppIcon = MakeIcon();
                bool tray = Array.IndexOf(args, "--bandeja") >= 0;
                Application.Run(new TrayApp(!tray));
            }
        }

        // Devuelve memoria al sistema cuando la app queda en reposo (como un servicio liviano).
        public static void Trim()
        {
            GC.Collect(); GC.WaitForPendingFinalizers(); GC.Collect();
            try { EmptyWorkingSet(Process.GetCurrentProcess().Handle); } catch { }
        }

        public static Icon MakeIcon()
        {
            using (var bmp = new Bitmap(64, 64))
            {
                using (var g = Graphics.FromImage(bmp))
                {
                    g.SmoothingMode = SmoothingMode.AntiAlias; g.Clear(Color.Transparent);
                    using (var p = Theme.Round(new Rectangle(2, 2, 60, 60), 16))
                    using (var b = new SolidBrush(Theme.Accent)) g.FillPath(b, p);
                    // Ícono SYNCO: monitor + celular unidos por flechas de sincronización.
                    using (var dark = new SolidBrush(Theme.OnAccent))
                    using (var light = new SolidBrush(Theme.Accent))
                    {
                        using (var p = Theme.Round(new Rectangle(7, 12, 38, 28), 4)) g.FillPath(dark, p);   // monitor
                        g.FillRectangle(light, 10, 15, 32, 22);                                           // pantalla
                        g.FillRectangle(dark, 22, 40, 8, 5); g.FillRectangle(dark, 16, 45, 20, 3);        // pie
                        using (var pen = new Pen(Theme.OnAccent, 2.6f))
                        {
                            pen.StartCap = LineCap.Round;
                            pen.EndCap = LineCap.ArrowAnchor;
                            g.DrawArc(pen, 18, 18, 16, 16, 200, 130);   // flecha superior
                            g.DrawArc(pen, 18, 18, 16, 16, 20, 130);    // flecha inferior
                        }
                        using (var p = Theme.Round(new Rectangle(40, 24, 17, 30), 4))
                        {
                            g.FillPath(dark, p);
                            using (var pen = new Pen(Theme.Accent, 2f)) g.DrawPath(pen, p);              // celular
                        }
                        g.FillRectangle(light, 43, 28, 11, 19);
                        g.FillEllipse(light, 47, 49, 3, 3);
                    }
                }
                return Icon.FromHandle(bmp.GetHicon());
            }
        }

        public static void AddFirewallRule()
        {
            try
            {
                string exe = Application.ExecutablePath;
                string cmd = "/c netsh advfirewall firewall delete rule name=\"SYNCO\" & " +
                    "netsh advfirewall firewall add rule name=\"SYNCO\" dir=in action=allow program=\"" + exe + "\" enable=yes profile=private,domain";
                Process.Start(new ProcessStartInfo("cmd.exe", cmd) { Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden });
            }
            catch { }
        }
    }

    // Vive en la bandeja. Sin ventana abierta solo quedan hilos de red bloqueados (0 % CPU).
    sealed class TrayApp : ApplicationContext
    {
        readonly Config cfg = Config.Load();
        readonly ServerCore core;
        readonly NotifyIcon tray;
        MainForm form;
        string updTag, updUrl;
        System.Windows.Forms.Timer daily;

        public TrayApp(bool showWindow)
        {
            core = new ServerCore(cfg);
            Commands.OnUi = Ui;
            try { core.Start(); }
            catch (Exception e) { MessageBox.Show("No se pudo abrir el puerto " + ServerCore.ControlPort + ": " + e.Message, "SYNCO"); }

            var menu = new ContextMenuStrip();
            menu.Items.Add("Abrir SYNCO", null, (o, e) => Show());
            menu.Items.Add("Salir", null, (o, e) => Quit());
            tray = new NotifyIcon { Icon = Program.AppIcon, Text = "SYNCO — " + cfg.Name, Visible = true, ContextMenuStrip = menu };
            tray.MouseClick += (o, e) => { if (e.Button == MouseButtons.Left) Show(); };

            if (showWindow) Show();
            else Program.Trim();

            ThreadPool.QueueUserWorkItem(_ => CheckUpdate());
            // Una sola revisión de actualizaciones por día: no despierta la CPU el resto del tiempo.
            daily = new System.Windows.Forms.Timer { Interval = 24 * 60 * 60 * 1000 };
            daily.Tick += (o, e) => ThreadPool.QueueUserWorkItem(_ => CheckUpdate());
            daily.Start();
        }

        // Ejecuta algo en el hilo de interfaz (el portapapeles lo exige).
        object Ui(Func<object> f)
        {
            object r = null; Exception err = null;
            var done = new ManualResetEvent(false);
            var t = new Thread(() => { try { r = f(); } catch (Exception e) { err = e; } finally { done.Set(); } });
            t.SetApartmentState(ApartmentState.STA); t.IsBackground = true; t.Start();
            done.WaitOne(5000);
            if (err != null) throw err;
            return r;
        }

        void Show()
        {
            if (form == null || form.IsDisposed)
            {
                form = new MainForm(cfg, core, StartUpdate);
                form.FormClosed += (o, e) => { form = null; Program.Trim(); };
                if (updUrl != null) form.ShowUpdate(updTag, updUrl);
            }
            form.Show(); form.Activate();
        }

        void Quit()
        {
            tray.Visible = false; core.Stop(); daily.Stop();
            if (form != null) form.Close();
            ExitThread();
        }

        void CheckUpdate()
        {
            try
            {
                string json;
                using (var wc = new WebClient())
                {
                    wc.Headers.Add("User-Agent", "SYNCO");
                    json = wc.DownloadString("https://api.github.com/repos/" + Program.Repo + "/releases/latest");
                }
                var tag = Regex.Match(json, "\"tag_name\"\\s*:\\s*\"([^\"]+)\"").Groups[1].Value;
                var m = Regex.Match(tag, @"(\d+)$");
                int remote = m.Success ? int.Parse(m.Groups[1].Value) : 0, local;
                int.TryParse(ServerCore.Version, out local);
                if (remote <= local) return;
                var url = Regex.Match(json, "\"browser_download_url\"\\s*:\\s*\"([^\"]+SYNCO-Receptor\\.exe)\"").Groups[1].Value;
                if (url.Length == 0) return;
                var ctx = SynchronizationContext.Current;
                tray.ContextMenuStrip.BeginInvoke((Action)(() =>
                {
                    updTag = tag; updUrl = url;
                    if (form != null && !form.IsDisposed) form.ShowUpdate(tag, url);
                    tray.BalloonTipTitle = "SYNCO"; tray.BalloonTipText = "Hay una versión nueva. Abrí SYNCO para actualizar.";
                    tray.ShowBalloonTip(5000);
                }));
            }
            catch { }
        }

        // Descarga la versión nueva, reemplaza el .exe sin dejar copias viejas y la vuelve a abrir.
        void StartUpdate(string url, string tag)
        {
            try
            {
                string exe = Application.ExecutablePath;
                string tmp = Path.Combine(Path.GetTempPath(), "SYNCO-nuevo.exe");
                using (var wc = new WebClient()) { wc.Headers.Add("User-Agent", "SYNCO"); wc.DownloadFile(url, tmp); }
                string bat = Path.Combine(Path.GetTempPath(), "SYNCO-actualizar.cmd");
                int pid = Process.GetCurrentProcess().Id;
                File.WriteAllText(bat,
                    "@echo off\r\n" +
                    ":w\r\ntasklist /fi \"PID eq " + pid + "\" | find \"" + pid + "\" >nul && (timeout /t 1 /nobreak >nul & goto w)\r\n" +
                    "move /y \"" + tmp + "\" \"" + exe + "\" >nul\r\n" +
                    "start \"\" \"" + exe + "\"\r\n" +
                    "del \"%~f0\"\r\n");
                Process.Start(new ProcessStartInfo("cmd.exe", "/c \"" + bat + "\"") { CreateNoWindow = true, UseShellExecute = false });
                Quit();
            }
            catch (Exception e) { MessageBox.Show("No se pudo actualizar: " + e.Message, "SYNCO"); }
        }
    }
}
