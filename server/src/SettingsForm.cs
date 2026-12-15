using System;
using System.Drawing;
using System.Threading;
using System.Windows.Forms;

namespace SYNCO
{
    // Diálogo de Ajustes: inicio con Windows, inicio minimizado y actualización desde la app.
    sealed class SettingsForm : Form
    {
        readonly Config cfg;
        readonly Action<string, string> startUpdate;
        Label updResult; RoundButton btnCheck, btnApply;
        string updUrl, updTag;

        public SettingsForm(Config c, Action<string, string> doUpdate)
        {
            cfg = c; startUpdate = doUpdate;
            Text = "Ajustes"; FormBorderStyle = FormBorderStyle.None; StartPosition = FormStartPosition.CenterParent;
            BackColor = Theme.Bg; ForeColor = Theme.Text; Size = new Size(420, 430); Font = Theme.F(10f); DoubleBuffered = true;
            try { Icon = Program.MakeIcon(SystemInformation.IconSize.Width); } catch { }
            Build();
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
            int x = 24, w = 372;
            var title = UiFactory.Label("Ajustes", 16f, Theme.Text, FontStyle.Bold); title.Location = new Point(x, 18); Controls.Add(title); Drag(title);
            Drag(this);
            var close = new RoundButton { Text = "✕", Primary = false, Size = new Size(36, 36), Location = new Point(Width - 24 - 36, 18) };
            close.Click += (o, e) => Close(); Controls.Add(close);

            int y = 68;
            var startCard = new Card { Location = new Point(x, y), Size = new Size(w, 112) }; Controls.Add(startCard);
            var l1 = UiFactory.Label("Iniciar con Windows", 10.5f, Theme.Text); l1.Location = new Point(16, 20); startCard.Controls.Add(l1);
            var t1 = new Toggle { On = Config.AutoStart, Location = new Point(w - 62, 18) }; startCard.Controls.Add(t1);
            var l2 = UiFactory.Label("Iniciar minimizado", 10.5f, Theme.Text); l2.Location = new Point(16, 64); startCard.Controls.Add(l2);
            var l2b = UiFactory.Label("Arranca directo en la bandeja", 8.5f, Theme.Muted); l2b.Location = new Point(16, 84); startCard.Controls.Add(l2b);
            var t2 = new Toggle { On = cfg.StartMinimized, Location = new Point(w - 62, 62) }; startCard.Controls.Add(t2);
            t1.Changed += (o, e) => { try { Config.SetAutoStart(t1.On, cfg.StartMinimized); } catch { t1.On = Config.AutoStart; } };
            t2.Changed += (o, e) => { cfg.StartMinimized = t2.On; cfg.Save(); if (Config.AutoStart) { try { Config.SetAutoStart(true, cfg.StartMinimized); } catch { } } };

            y += 124;
            var upCard = new Card { Location = new Point(x, y), Size = new Size(w, 150) }; Controls.Add(upCard);
            var ut = UiFactory.Label("Actualizaciones", 11f, Theme.Text, FontStyle.Bold); ut.Location = new Point(16, 14); upCard.Controls.Add(ut);
            var uv = UiFactory.Label("Versión instalada: " + ServerCore.Version, 9f, Theme.Muted); uv.Location = new Point(16, 40); upCard.Controls.Add(uv);
            btnCheck = new RoundButton { Text = "Buscar actualizaciones", Primary = false, Size = new Size(200, 38), Location = new Point(16, 70) };
            btnCheck.Click += (o, e) => DoCheck();
            upCard.Controls.Add(btnCheck);
            btnApply = new RoundButton { Text = "Actualizar", Size = new Size(120, 38), Location = new Point(16 + 208, 70), Visible = false };
            btnApply.Click += (o, e) => { if (updUrl != null && startUpdate != null) startUpdate(updUrl, updTag); };
            upCard.Controls.Add(btnApply);
            updResult = UiFactory.Label("", 9.5f, Theme.Muted); updResult.Location = new Point(16, 118); upCard.Controls.Add(updResult);

            var ok = new RoundButton { Text = "Listo", Size = new Size(w, 40), Location = new Point(x, Height - 56) };
            ok.Click += (o, e) => Close(); Controls.Add(ok);
        }

        void DoCheck()
        {
            btnCheck.Enabled = false; updResult.ForeColor = Theme.Muted; updResult.Text = "Buscando…";
            ThreadPool.QueueUserWorkItem(_ =>
            {
                var info = Updater.Check();
                if (IsDisposed) return;
                try
                {
                    BeginInvoke((Action)(() =>
                    {
                        btnCheck.Enabled = true;
                        if (info == null) { updResult.ForeColor = Theme.Danger; updResult.Text = "No se pudo conectar."; return; }
                        if (info.Newer)
                        {
                            updUrl = info.Url; updTag = info.Tag;
                            updResult.ForeColor = Theme.Accent; updResult.Text = "Hay una versión nueva: " + info.Tag;
                            btnApply.Visible = true; btnApply.BringToFront();
                        }
                        else { updResult.ForeColor = Theme.Muted; updResult.Text = "Ya tenés la última versión."; btnApply.Visible = false; }
                    }));
                }
                catch { }
            });
        }
    }
}
