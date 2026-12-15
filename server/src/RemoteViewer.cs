using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Threading;
using System.Windows.Forms;

namespace SYNCO
{
    // Ventana de escritorio remoto: muestra la pantalla de otra PC y la controla (mouse + teclado).
    sealed class RemoteViewer : Form
    {
        readonly DevRec dev;
        readonly ClientConn conn = new ClientConn();
        PictureBox view; Label status; RoundButton monBtn;
        volatile bool running = true;
        int mon, nmon = 1, sw = 1, sh = 1;
        int lastMove;

        static readonly Dictionary<Keys, string> Special = new Dictionary<Keys, string>
        {
            { Keys.Enter, "ENTER" }, { Keys.Back, "BACK" }, { Keys.Tab, "TAB" }, { Keys.Escape, "ESC" },
            { Keys.Delete, "DELETE" }, { Keys.Insert, "INSERT" }, { Keys.Home, "HOME" }, { Keys.End, "END" },
            { Keys.PageUp, "PGUP" }, { Keys.PageDown, "PGDN" }, { Keys.Up, "UP" }, { Keys.Down, "DOWN" },
            { Keys.Left, "LEFT" }, { Keys.Right, "RIGHT" }, { Keys.PrintScreen, "PRINTSCREEN" },
        };

        public RemoteViewer(DevRec d)
        {
            dev = d;
            Text = "SYNCO — " + d.Name;
            BackColor = Color.FromArgb(9, 11, 14); ForeColor = Theme.Text;
            FormBorderStyle = FormBorderStyle.Sizable; MaximizeBox = true; MinimizeBox = true;
            StartPosition = FormStartPosition.CenterScreen; Size = new Size(1040, 660); MinimumSize = new Size(560, 380);
            KeyPreview = true; Font = Theme.F(9.5f);
            try { Icon = Program.MakeIcon(SystemInformation.IconSize.Width); } catch { }
            Build();
            conn.OnMsg += OnMsg;
            conn.OnClose += () => { try { BeginInvoke((Action)(() => { if (status != null) status.Text = "Desconectado"; })); } catch { } };
            FormClosed += (o, e) => { running = false; try { conn.Dispose(); } catch { } };
            new Thread(() => DoConnect(null)) { IsBackground = true }.Start();
        }

        void Build()
        {
            var bar = new Panel { Dock = DockStyle.Top, Height = 38, BackColor = Theme.Card };
            Controls.Add(bar);
            var nm = UiFactory.Label(dev.Name, 10f, Theme.Text, FontStyle.Bold); nm.Location = new Point(12, 9); bar.Controls.Add(nm);
            status = UiFactory.Label("Conectando…", 9f, Theme.Muted); status.Anchor = AnchorStyles.Top | AnchorStyles.Right;
            status.AutoSize = true; status.Location = new Point(Width - 220, 11); bar.Controls.Add(status);
            monBtn = new RoundButton { Text = "Monitor 1", Primary = false, Size = new Size(110, 28), Location = new Point(Width - 130, 5), Anchor = AnchorStyles.Top | AnchorStyles.Right, Visible = false };
            monBtn.Click += (o, e) => { if (nmon > 1) { mon = (mon + 1) % nmon; monBtn.Text = "Monitor " + (mon + 1); } };
            bar.Controls.Add(monBtn);

            view = new PictureBox { Dock = DockStyle.Fill, BackColor = Color.FromArgb(9, 11, 14), SizeMode = PictureBoxSizeMode.Zoom };
            Controls.Add(view); view.BringToFront();
            view.MouseMove += OnMove; view.MouseDown += OnDown; view.MouseUp += OnUp;
            view.MouseWheel += (o, e) => conn.Send(new { a = "ms", y = e.Delta });
            view.MouseDoubleClick += (o, e) => { var f = Map(e.X, e.Y); conn.Send(new { a = "mabs", mon = mon, fx = f.X, fy = f.Y }); conn.Send(new { a = "mc", b = "l", n = 2 }); };
            KeyDown += OnKeyDown; KeyPress += OnKeyPress;
        }

        void DoConnect(string pin)
        {
            try
            {
                conn.Connect(dev.Host, dev.Port, pin, 5000);
                try { if (conn.Info != null && conn.Info.ContainsKey("monitors")) nmon = Math.Max(1, Convert.ToInt32(conn.Info["monitors"])); } catch { }
                BeginInvoke((Action)(() =>
                {
                    status.Text = "Conectado";
                    if (nmon > 1) { monBtn.Visible = true; monBtn.BringToFront(); }
                }));
                new Thread(StreamLoop) { IsBackground = true }.Start();
            }
            catch (PinRequiredException) { BeginInvoke((Action)AskPin); }
            catch (PinWrongException) { BeginInvoke((Action)(() => { MessageBox.Show(this, "PIN incorrecto.", "SYNCO"); AskPin(); })); }
            catch (Exception ex) { BeginInvoke((Action)(() => { MessageBox.Show(this, "No se pudo conectar:\n" + ex.Message, "SYNCO"); Close(); })); }
        }

        void AskPin()
        {
            string pin = PinPrompt.Ask(this, dev.Name);
            if (string.IsNullOrEmpty(pin)) { Close(); return; }
            new Thread(() => DoConnect(pin)) { IsBackground = true }.Start();
        }

        void StreamLoop()
        {
            while (running && conn.Alive)
            {
                int w;
                try { w = Math.Max(640, view.Width); } catch { w = 1280; }
                conn.Send(new { a = "scr", mon = mon, w = Math.Min(1920, w), q = 55 });
                Thread.Sleep(120);
            }
        }

        void OnMsg(Dictionary<string, object> o)
        {
            object t; if (!o.TryGetValue("t", out t) || Convert.ToString(t) != "scr") return;
            object img; if (!o.TryGetValue("img", out img) || img == null) return;
            try
            {
                var bytes = Convert.FromBase64String(Convert.ToString(img));
                Bitmap bmp;
                using (var ms = new MemoryStream(bytes)) using (var tmp = Image.FromStream(ms)) bmp = new Bitmap(tmp);
                int lsw = GetInt(o, "sw", bmp.Width), lsh = GetInt(o, "sh", bmp.Height);
                if (IsDisposed) { bmp.Dispose(); return; }
                BeginInvoke((Action)(() =>
                {
                    sw = lsw; sh = lsh;
                    var old = view.Image; view.Image = bmp; if (old != null) old.Dispose();
                }));
            }
            catch { }
        }

        // Pasa coordenadas del PictureBox (modo Zoom) a fracción 0..1 de la pantalla remota.
        PointF Map(int mx, int my)
        {
            int cw = view.ClientSize.Width, chh = view.ClientSize.Height;
            if (cw <= 0 || chh <= 0 || sw <= 0 || sh <= 0) return new PointF(0, 0);
            double scale = Math.Min((double)cw / sw, (double)chh / sh);
            double dw = sw * scale, dh = sh * scale, ox = (cw - dw) / 2, oy = (chh - dh) / 2;
            double fx = dw > 0 ? (mx - ox) / dw : 0, fy = dh > 0 ? (my - oy) / dh : 0;
            return new PointF((float)Math.Max(0, Math.Min(1, fx)), (float)Math.Max(0, Math.Min(1, fy)));
        }

        void OnMove(object s, MouseEventArgs e)
        {
            int now = Environment.TickCount;
            if (now - lastMove < 25) return; lastMove = now;
            var f = Map(e.X, e.Y); conn.Send(new { a = "mabs", mon = mon, fx = f.X, fy = f.Y });
        }

        static string Btn(MouseButtons b) { return b == MouseButtons.Right ? "r" : b == MouseButtons.Middle ? "m" : "l"; }

        void OnDown(object s, MouseEventArgs e)
        {
            view.Focus();
            var f = Map(e.X, e.Y); conn.Send(new { a = "mabs", mon = mon, fx = f.X, fy = f.Y });
            conn.Send(new { a = "md", b = Btn(e.Button) });
        }

        void OnUp(object s, MouseEventArgs e)
        {
            conn.Send(new { a = "mu", b = Btn(e.Button) });
        }

        void OnKeyDown(object s, KeyEventArgs e)
        {
            string name = null;
            if (Special.TryGetValue(e.KeyCode, out name)) { }
            else if (e.KeyCode >= Keys.A && e.KeyCode <= Keys.Z) name = e.KeyCode.ToString();
            else if (e.KeyCode >= Keys.D0 && e.KeyCode <= Keys.D9) name = ((char)('0' + (e.KeyCode - Keys.D0))).ToString();
            else if (e.KeyCode >= Keys.F1 && e.KeyCode <= Keys.F12) name = e.KeyCode.ToString();
            if (name == null) return;

            if (e.Control || e.Alt)
            {
                var keys = new List<string>();
                if (e.Control) keys.Add("CTRL");
                if (e.Alt) keys.Add("ALT");
                if (e.Shift) keys.Add("SHIFT");
                keys.Add(name);
                conn.Send(new { a = "kc", keys = keys.ToArray() });
                e.SuppressKeyPress = true; e.Handled = true;
            }
            else if (Special.ContainsKey(e.KeyCode))
            {
                conn.Send(new { a = "k", k = name });
                e.SuppressKeyPress = true; e.Handled = true;
            }
            // letras/números sin modificadores: los manda OnKeyPress como texto real.
        }

        void OnKeyPress(object s, KeyPressEventArgs e)
        {
            if (e.KeyChar >= ' ') { conn.Send(new { a = "txt", s = e.KeyChar.ToString() }); e.Handled = true; }
        }

        static int GetInt(Dictionary<string, object> d, string k, int def)
        { object v; try { return d.TryGetValue(k, out v) && v != null ? Convert.ToInt32(v) : def; } catch { return def; } }
    }

    // Pedido de PIN simple, con el estilo de la app.
    static class PinPrompt
    {
        public static string Ask(IWin32Window owner, string name)
        {
            using (var f = new Form())
            {
                f.Text = "PIN"; f.FormBorderStyle = FormBorderStyle.FixedDialog; f.StartPosition = FormStartPosition.CenterParent;
                f.MaximizeBox = false; f.MinimizeBox = false; f.ClientSize = new Size(320, 150);
                f.BackColor = Theme.Bg; f.ForeColor = Theme.Text; f.Font = Theme.F(10f);
                var l = UiFactory.Label("Escribí el PIN que muestra " + name + ":", 9.5f, Theme.Text); l.Location = new Point(16, 18); l.MaximumSize = new Size(288, 0); f.Controls.Add(l);
                var tb = new TextBox { Location = new Point(16, 56), Size = new Size(288, 26), UseSystemPasswordChar = true, BackColor = Theme.Card, ForeColor = Theme.Text, BorderStyle = BorderStyle.FixedSingle, Font = Theme.F(12f) };
                f.Controls.Add(tb);
                var ok = new RoundButton { Text = "Conectar", Size = new Size(130, 36), Location = new Point(174, 98) };
                var cancel = new RoundButton { Text = "Cancelar", Primary = false, Size = new Size(130, 36), Location = new Point(16, 98) };
                ok.Click += (o, e) => { f.DialogResult = DialogResult.OK; };
                cancel.Click += (o, e) => { f.DialogResult = DialogResult.Cancel; };
                f.Controls.Add(ok); f.Controls.Add(cancel);
                f.AcceptButton = ok; f.CancelButton = cancel;
                return f.ShowDialog(owner) == DialogResult.OK ? tb.Text.Trim() : null;
            }
        }
    }
}
