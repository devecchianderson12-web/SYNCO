using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

namespace SYNCO
{
    static class Theme
    {
        public static readonly Color Bg = Color.FromArgb(14, 17, 22);
        public static readonly Color Card = Color.FromArgb(23, 28, 36);
        public static readonly Color Line = Color.FromArgb(38, 48, 64);
        public static readonly Color Text = Color.FromArgb(230, 237, 243);
        public static readonly Color Muted = Color.FromArgb(139, 152, 169);
        public static readonly Color Accent = Color.FromArgb(125, 211, 252);   // celeste
        public static readonly Color OnAccent = Color.FromArgb(11, 42, 58);    // texto oscuro sobre celeste
        public static readonly Color Danger = Color.FromArgb(248, 113, 113);

        public static Font F(float size, FontStyle st = FontStyle.Regular) { return new Font("Segoe UI", size, st); }

        public static GraphicsPath Round(Rectangle r, int rad)
        {
            var p = new GraphicsPath(); int d = rad * 2;
            if (d <= 0) { p.AddRectangle(r); return p; }
            p.AddArc(r.X, r.Y, d, d, 180, 90);
            p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            p.CloseFigure(); return p;
        }
    }

    // Botón redondeado dibujado a mano.
    class RoundButton : Control, IButtonControl
    {
        public bool Primary = true;
        bool hover, down;

        public DialogResult DialogResult { get; set; }
        public void NotifyDefault(bool value) { }
        public void PerformClick() { OnClick(EventArgs.Empty); }

        public RoundButton()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.SupportsTransparentBackColor, true);
            Cursor = Cursors.Hand; Font = Theme.F(10f, FontStyle.Bold); Height = 38; BackColor = Color.Transparent;
        }

        protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { hover = false; down = false; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnMouseDown(MouseEventArgs e) { down = true; Invalidate(); base.OnMouseDown(e); }
        protected override void OnMouseUp(MouseEventArgs e) { down = false; Invalidate(); base.OnMouseUp(e); }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics; g.SmoothingMode = SmoothingMode.AntiAlias;
            var r = new Rectangle(0, 0, Width - 1, Height - 1);
            Color fill = Primary ? Theme.Accent : Theme.Card;
            if (hover) fill = Primary ? Color.FromArgb(165, 225, 253) : Color.FromArgb(32, 39, 50);
            if (down) fill = Primary ? Color.FromArgb(96, 190, 235) : Color.FromArgb(40, 49, 62);
            using (var p = Theme.Round(r, Height / 2))
            {
                using (var b = new SolidBrush(fill)) g.FillPath(b, p);
                if (!Primary) using (var pen = new Pen(Theme.Line)) g.DrawPath(pen, p);
            }
            TextRenderer.DrawText(g, Text, Font, r, Primary ? Theme.OnAccent : Theme.Text,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
        }
    }

    // Interruptor redondeado.
    class Toggle : Control
    {
        bool on;
        public event EventHandler Changed;
        public bool On { get { return on; } set { on = value; Invalidate(); } }

        public Toggle()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.SupportsTransparentBackColor, true);
            Size = new Size(46, 26); Cursor = Cursors.Hand; BackColor = Color.Transparent;
        }

        protected override void OnClick(EventArgs e) { on = !on; Invalidate(); if (Changed != null) Changed(this, e); base.OnClick(e); }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics; g.SmoothingMode = SmoothingMode.AntiAlias;
            var r = new Rectangle(0, 0, Width - 1, Height - 1);
            using (var p = Theme.Round(r, Height / 2))
            using (var b = new SolidBrush(on ? Theme.Accent : Theme.Line)) g.FillPath(b, p);
            int d = Height - 6; int x = on ? Width - d - 4 : 3;
            using (var b = new SolidBrush(on ? Theme.OnAccent : Theme.Muted)) g.FillEllipse(b, x, 3, d, d);
        }
    }

    // Tarjeta con esquinas redondeadas.
    class Card : Panel
    {
        public Card()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.ResizeRedraw, true);
            BackColor = Theme.Bg; Padding = new Padding(16);
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics; g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Theme.Bg);
            using (var p = Theme.Round(new Rectangle(0, 0, Width - 1, Height - 1), 16))
            {
                using (var b = new SolidBrush(Theme.Card)) g.FillPath(b, p);
                using (var pen = new Pen(Theme.Line)) g.DrawPath(pen, p);
            }
        }
    }

    static class UiFactory
    {
        public static Label Label(string text, float size, Color color, FontStyle st = FontStyle.Regular)
        {
            return new Label { Text = text, Font = Theme.F(size, st), ForeColor = color, BackColor = Color.Transparent, AutoSize = true };
        }
    }
}
