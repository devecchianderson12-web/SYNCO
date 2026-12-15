using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

namespace SYNCO
{
    // Fila de una PC remota, al estilo de las tarjetas de DualScreen: ícono de monitor,
    // nombre, estado (en línea / visto) y una flecha. Un clic abre el escritorio remoto.
    sealed class DeviceRow : Control
    {
        public DevRec Dev;
        public event Action<DevRec> Activated;
        bool hover;

        public DeviceRow(DevRec d)
        {
            Dev = d;
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.ResizeRedraw, true);
            Height = 58; BackColor = Theme.Card; Cursor = Cursors.Hand;
        }

        protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { hover = false; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnClick(EventArgs e) { var h = Activated; if (h != null) h(Dev); base.OnClick(e); }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics; g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Theme.Card);
            var r = new Rectangle(0, 0, Width - 1, Height - 3);
            using (var p = Theme.Round(r, 12))
            {
                using (var b = new SolidBrush(hover ? Color.FromArgb(38, 46, 58) : Color.FromArgb(30, 37, 47))) g.FillPath(b, p);
                using (var pen = new Pen(hover ? Theme.Accent : Theme.Line)) g.DrawPath(pen, p);
            }

            // Ícono de monitor en un cuadrado redondeado.
            var box = new Rectangle(10, 9, 40, 40);
            using (var p = Theme.Round(box, 10)) using (var b = new SolidBrush(Color.FromArgb(44, 53, 66))) g.FillPath(b, p);
            var scr = new Rectangle(box.X + 9, box.Y + 10, 22, 14);
            using (var pen = new Pen(Theme.Accent, 2f)) g.DrawRectangle(pen, scr);
            using (var b = new SolidBrush(Theme.Accent)) g.FillRectangle(b, box.X + 17, box.Y + 25, 6, 4);
            using (var b = new SolidBrush(Theme.Accent)) g.FillRectangle(b, box.X + 12, box.Y + 29, 16, 2);

            // Nombre.
            TextRenderer.DrawText(g, Dev.Name ?? "PC", Theme.F(11f, FontStyle.Bold), new Point(62, 9), Theme.Text, TextFormatFlags.NoPrefix);

            // Punto de estado + texto.
            Color dot = Dev.Online ? Color.FromArgb(74, 222, 128) : Theme.Muted;
            using (var b = new SolidBrush(dot)) g.FillEllipse(b, 63, 36, 8, 8);
            string st = Dev.Online ? (Dev.Secure ? "En línea · pide PIN" : "En línea") : ("Vista " + (Dev.Seen ?? ""));
            TextRenderer.DrawText(g, st, Theme.F(8.5f), new Point(76, 33), Theme.Muted, TextFormatFlags.NoPrefix);

            // Flecha.
            TextRenderer.DrawText(g, "›", Theme.F(16f, FontStyle.Bold), new Rectangle(Width - 36, 0, 28, Height - 3), hover ? Theme.Accent : Theme.Muted,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
        }
    }
}
