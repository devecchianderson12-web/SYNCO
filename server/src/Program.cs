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

        // Ícono oficial de SYNCO, incluido dentro del .exe (synco.ico). size = tamaño pedido (bandeja o ventana).
        public static Icon MakeIcon(int size = 0)
        {
            if (size <= 0) size = SystemInformation.SmallIconSize.Width;
            using (var s = typeof(Program).Assembly.GetManifestResourceStream("SYNCO.synco.ico"))
                return new Icon(s, size, size);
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
            var info = Updater.Check();
            if (info == null || !info.Newer) return;
            try
            {
                tray.ContextMenuStrip.BeginInvoke((Action)(() =>
                {
                    updTag = info.Tag; updUrl = info.Url;
                    if (form != null && !form.IsDisposed) form.ShowUpdate(info.Tag, info.Url);
                    tray.BalloonTipTitle = "SYNCO"; tray.BalloonTipText = "Hay una versión nueva. Abrí SYNCO para actualizar.";
                    tray.ShowBalloonTip(5000);
                }));
            }
            catch { }
        }

        // Descarga la versión nueva, reemplaza el .exe sin dejar copias viejas y la vuelve a abrir.
        void StartUpdate(string url, string tag)
        {
            try { Updater.Apply(url, tag, Quit); }
            catch (Exception e) { MessageBox.Show("No se pudo actualizar: " + e.Message, "SYNCO"); }
        }
    }
}
