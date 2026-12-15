using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.Threading;
using System.Windows.Forms;

namespace SYNCO
{
    // Ventana del receptor. Se crea solo al abrirla y se destruye al cerrarla (en reposo no hay ventana viva).
    sealed class MainForm : Form
    {
        readonly Config cfg; readonly ServerCore core; readonly Action<string, string> startUpdate;
        Label pinLabel, clientsLabel, logLabel; Panel banner; Label bannerText;
        FlowLayoutPanel devList; RoundButton scanBtn; Label devEmpty; volatile bool scanning;
        string updUrl, updTag;

        public MainForm(Config c, ServerCore s, Action<string, string> doUpdate)
        {
            cfg = c; core = s; startUpdate = doUpdate;
            Text = "SYNCO"; FormBorderStyle = FormBorderStyle.None; StartPosition = FormStartPosition.CenterScreen;
            BackColor = Theme.Bg; ForeColor = Theme.Text; Size = new Size(440, 680); ShowInTaskbar = true;
            DoubleBuffered = true; Font = Theme.F(10f);
            try { Icon = Program.MakeIcon(SystemInformation.IconSize.Width); } catch { }
            Build();
            core.ClientsChanged += OnClients; core.Log += OnLog;
            FormClosed += (o, e) => { core.ClientsChanged -= OnClients; core.Log -= OnLog; };
        }

        protected override void OnResize(EventArgs e)
        {
            base.OnResize(e);
            using (var p = Theme.Round(new Rectangle(0, 0, Width, Height), 18)) Region = new Region(p);
        }

        void Drag(Control c)
        {
            c.MouseDown += (o, e) => { if (e.Button == MouseButtons.Left) { Native.ReleaseCapture(); Native.SendMessage(Handle, 0xA1, 2, 0); } };
        }

        void Build()
        {
            int x = 24, w = 392;
            var title = UiFactory.Label("SYNCO", 18f, Theme.Text, FontStyle.Bold); title.Location = new Point(x, 18); Controls.Add(title); Drag(title);
            var sub = UiFactory.Label("Receptor para tu celular", 9.5f, Theme.Muted); sub.Location = new Point(x + 2, 54); Controls.Add(sub);
            Drag(this);

            var close = new RoundButton { Text = "✕", Primary = false, Size = new Size(38, 38), Location = new Point(Width - 24 - 38, 20) };
            close.Click += (o, e) => Close(); Controls.Add(close);
            var gear = new RoundButton { Text = "⚙", Primary = false, Size = new Size(38, 38), Location = new Point(Width - 24 - 38 - 46, 20) };
            gear.Click += (o, e) => { using (var sf = new SettingsForm(cfg, startUpdate)) sf.ShowDialog(this); };
            Controls.Add(gear);

            banner = new Card { Location = new Point(x, 84), Size = new Size(w, 58), Visible = false };
            bannerText = UiFactory.Label("", 9.5f, Theme.Text); bannerText.Location = new Point(16, 18); banner.Controls.Add(bannerText);
            var upd = new RoundButton { Text = "Actualizar", Size = new Size(110, 34), Location = new Point(w - 126, 12) };
            upd.Click += (o, e) => { if (updUrl != null) startUpdate(updUrl, updTag); };
            banner.Controls.Add(upd);
            Controls.Add(banner);

            int y = 92;
            var info = new Card { Location = new Point(x, y), Size = new Size(w, 128) }; Controls.Add(info);
            var nm = UiFactory.Label(cfg.Name, 13f, Theme.Text, FontStyle.Bold); nm.Location = new Point(16, 14); info.Controls.Add(nm);
            var ips = UiFactory.Label("IP: " + string.Join("  ·  ", ServerCore.LocalIps()), 9.5f, Theme.Muted); ips.Location = new Point(16, 44); info.Controls.Add(ips);
            clientsLabel = UiFactory.Label("", 9.5f, Theme.Accent, FontStyle.Bold); clientsLabel.Location = new Point(16, 70); info.Controls.Add(clientsLabel);
            var ver = UiFactory.Label("Versión " + ServerCore.Version + "  ·  puertos " + ServerCore.ControlPort + "/" + ServerCore.DiscoveryPort, 8.5f, Theme.Muted);
            ver.Location = new Point(16, 96); info.Controls.Add(ver);

            y += 140;
            var pinCard = new Card { Location = new Point(x, y), Size = new Size(w, 150) }; Controls.Add(pinCard);
            var pl = UiFactory.Label("PIN para conectar", 9.5f, Theme.Muted); pl.Location = new Point(16, 14); pinCard.Controls.Add(pl);
            pinLabel = UiFactory.Label("", 26f, Theme.Accent, FontStyle.Bold); pinLabel.Location = new Point(14, 36); pinCard.Controls.Add(pinLabel);
            var np = new RoundButton { Text = "Nuevo PIN", Primary = false, Size = new Size(120, 36), Location = new Point(w - 136, 46) };
            np.Click += (o, e) => { cfg.Pin = Config.NewPin(); cfg.Save(); ShowPin(); };
            pinCard.Controls.Add(np);
            var tl = UiFactory.Label("Pedir PIN (opcional)", 10f, Theme.Text); tl.Location = new Point(16, 108); pinCard.Controls.Add(tl);
            var tg = new Toggle { On = cfg.RequirePin, Location = new Point(w - 62, 106) };
            tg.Changed += (o, e) => { cfg.RequirePin = tg.On; cfg.Save(); ShowPin(); };
            pinCard.Controls.Add(tg);

            y += 162;
            var devCard = new Card { Location = new Point(x, y), Size = new Size(w, 182) }; Controls.Add(devCard);
            var dt = UiFactory.Label("Ver y controlar otra PC", 11f, Theme.Text, FontStyle.Bold); dt.Location = new Point(16, 12); devCard.Controls.Add(dt);
            var dsub = UiFactory.Label("Un clic abre su pantalla y la controlás desde acá", 8.5f, Theme.Muted); dsub.Location = new Point(16, 34); devCard.Controls.Add(dsub);
            scanBtn = new RoundButton { Text = "Buscar", Primary = false, Size = new Size(86, 30), Location = new Point(w - 102, 13) };
            scanBtn.Click += (o, e) => Rescan();
            devCard.Controls.Add(scanBtn);
            devList = new FlowLayoutPanel { Location = new Point(12, 58), Size = new Size(w - 24, 112), AutoScroll = true, FlowDirection = FlowDirection.TopDown, WrapContents = false, BackColor = Theme.Card };
            devCard.Controls.Add(devList);
            devEmpty = UiFactory.Label("Buscando PCs en la red…", 9f, Theme.Muted); devEmpty.Location = new Point(16, 98); devCard.Controls.Add(devEmpty); devEmpty.BringToFront();

            y += 194;
            logLabel = UiFactory.Label("Esperando conexiones en la red local…", 8.5f, Theme.Muted);
            logLabel.AutoSize = false; logLabel.Size = new Size(w, 22); logLabel.Location = new Point(x + 4, y); Controls.Add(logLabel);

            var fw = new RoundButton { Text = "Permitir en el firewall", Primary = false, Size = new Size(190, 40), Location = new Point(x, Height - 60) };
            fw.Click += (o, e) => Program.AddFirewallRule();
            Controls.Add(fw);
            var hide = new RoundButton { Text = "A la bandeja", Size = new Size(190, 40), Location = new Point(x + w - 190, Height - 60) };
            hide.Click += (o, e) => Close();
            Controls.Add(hide);

            ShowPin(); OnClients();
            RenderDevices(cfg.Servers ?? new DevRec[0]); Rescan();
        }

        void Rescan()
        {
            if (scanning) return;
            scanning = true; scanBtn.Enabled = false;
            if (devList.Controls.Count == 0) { devEmpty.Text = "Buscando PCs en la red…"; devEmpty.Visible = true; }
            ThreadPool.QueueUserWorkItem(_ =>
            {
                var found = Disco.Find(cfg.Id, 1600);
                if (IsDisposed) return;
                try { BeginInvoke((Action)(() => { scanning = false; try { scanBtn.Enabled = true; } catch { } MergeAndRender(found); })); } catch { }
            });
        }

        void MergeAndRender(List<DevRec> found)
        {
            var saved = new List<DevRec>(cfg.Servers ?? new DevRec[0]);
            foreach (var s in saved) s.Online = false;
            foreach (var f in found)
            {
                var ex = saved.Find(s => (s.Id != null && s.Id == f.Id) || s.Host == f.Host);
                if (ex != null) { ex.Name = f.Name; ex.Host = f.Host; ex.Port = f.Port; ex.Secure = f.Secure; ex.Online = true; ex.Seen = f.Seen; }
                else saved.Insert(0, f);
            }
            cfg.Servers = saved.ToArray(); cfg.Save();
            RenderDevices(cfg.Servers);
        }

        void RenderDevices(DevRec[] devs)
        {
            if (IsDisposed || devList == null) return;
            var list = new List<DevRec>(devs);
            list.Sort((a, b) => (b.Online ? 1 : 0) - (a.Online ? 1 : 0));
            devList.Controls.Clear();
            if (list.Count == 0)
            {
                devEmpty.Text = scanning ? "Buscando PCs en la red…" : "No se encontraron PCs en la red.";
                devEmpty.Visible = true; return;
            }
            devEmpty.Visible = false;
            int rw = devList.ClientSize.Width - 8;
            foreach (var d in list)
            {
                var row = new DeviceRow(d) { Width = rw, Margin = new Padding(0, 0, 0, 6) };
                row.Activated += OpenDevice;
                devList.Controls.Add(row);
            }
        }

        void OpenDevice(DevRec d)
        {
            try { new RemoteViewer(d).Show(); }
            catch (Exception ex) { MessageBox.Show(this, "No se pudo abrir: " + ex.Message, "SYNCO"); }
        }

        void ShowPin()
        {
            pinLabel.Text = cfg.RequirePin ? string.Join(" ", cfg.Pin.ToCharArray().Select(ch => ch.ToString())) : "Sin PIN";
            pinLabel.ForeColor = cfg.RequirePin ? Theme.Accent : Theme.Muted;
        }

        void OnClients()
        {
            if (IsDisposed) return;
            if (InvokeRequired) { try { BeginInvoke((Action)OnClients); } catch { } return; }
            var c = core.Clients;
            clientsLabel.Text = c.Length == 0 ? "Sin celulares conectados" : "Conectado: " + string.Join(", ", c);
        }

        void OnLog(string s)
        {
            if (IsDisposed) return;
            if (InvokeRequired) { try { BeginInvoke((Action<string>)OnLog, s); } catch { } return; }
            logLabel.Text = DateTime.Now.ToString("HH:mm") + "  " + s;
        }

        public void ShowUpdate(string tag, string url)
        {
            updTag = tag; updUrl = url;
            bannerText.Text = "Hay una versión nueva (" + tag + ")";
            banner.Location = new Point(logLabel.Left - 4, logLabel.Top - 6);
            logLabel.Visible = false;
            banner.Visible = true; banner.BringToFront();
        }
    }
}
