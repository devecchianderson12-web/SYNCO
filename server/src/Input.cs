using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Threading;
using System.Windows.Forms;

namespace SYNCO
{
    // Inyección de mouse y teclado con SendInput.
    static class Input
    {
        static readonly Dictionary<string, ushort> Names = new Dictionary<string, ushort>(StringComparer.OrdinalIgnoreCase);
        static readonly HashSet<ushort> Extended = new HashSet<ushort>();

        static Input()
        {
            Action<string, int> n = (s, v) => Names[s] = (ushort)v;
            for (char c = 'A'; c <= 'Z'; c++) n(c.ToString(), c);
            for (char c = '0'; c <= '9'; c++) n(c.ToString(), c);
            for (int i = 1; i <= 24; i++) n("F" + i, 0x6F + i);
            for (int i = 0; i <= 9; i++) n("NUM" + i, 0x60 + i);
            n("BACK", 0x08); n("BACKSPACE", 0x08); n("TAB", 0x09); n("CLEAR", 0x0C); n("ENTER", 0x0D); n("RETURN", 0x0D);
            n("SHIFT", 0x10); n("CTRL", 0x11); n("CONTROL", 0x11); n("ALT", 0x12); n("MENU", 0x12); n("PAUSE", 0x13);
            n("CAPSLOCK", 0x14); n("ESC", 0x1B); n("ESCAPE", 0x1B); n("SPACE", 0x20); n("PGUP", 0x21); n("PAGEUP", 0x21);
            n("PGDN", 0x22); n("PAGEDOWN", 0x22); n("END", 0x23); n("HOME", 0x24); n("LEFT", 0x25); n("UP", 0x26);
            n("RIGHT", 0x27); n("DOWN", 0x28); n("PRINTSCREEN", 0x2C); n("PRTSC", 0x2C); n("INSERT", 0x2D); n("INS", 0x2D);
            n("DELETE", 0x2E); n("DEL", 0x2E); n("WIN", 0x5B); n("LWIN", 0x5B); n("RWIN", 0x5C); n("APPS", 0x5D);
            n("CONTEXT", 0x5D); n("SLEEPKEY", 0x5F);
            n("MULTIPLY", 0x6A); n("ADD", 0x6B); n("SEPARATOR", 0x6C); n("SUBTRACT", 0x6D); n("DECIMAL", 0x6E);
            n("DIVIDE", 0x6F); n("NUMLOCK", 0x90); n("SCROLLLOCK", 0x91);
            n("LSHIFT", 0xA0); n("RSHIFT", 0xA1); n("LCTRL", 0xA2); n("RCTRL", 0xA3); n("LALT", 0xA4); n("RALT", 0xA5);
            n("BROWSER_BACK", 0xA6); n("BROWSER_FORWARD", 0xA7); n("BROWSER_REFRESH", 0xA8); n("BROWSER_STOP", 0xA9);
            n("BROWSER_SEARCH", 0xAA); n("BROWSER_FAVORITES", 0xAB); n("BROWSER_HOME", 0xAC);
            n("VOLUME_MUTE", 0xAD); n("VOLUME_DOWN", 0xAE); n("VOLUME_UP", 0xAF);
            n("MEDIA_NEXT", 0xB0); n("MEDIA_PREV", 0xB1); n("MEDIA_STOP", 0xB2); n("MEDIA_PLAY_PAUSE", 0xB3);
            n("LAUNCH_MAIL", 0xB4); n("LAUNCH_MEDIA", 0xB5); n("LAUNCH_APP1", 0xB6); n("LAUNCH_APP2", 0xB7);
            n("SEMICOLON", 0xBA); n("PLUS", 0xBB); n("EQUALS", 0xBB); n("COMMA", 0xBC); n("MINUS", 0xBD);
            n("PERIOD", 0xBE); n("SLASH", 0xBF); n("BACKQUOTE", 0xC0); n("LBRACKET", 0xDB); n("BACKSLASH", 0xDC);
            n("RBRACKET", 0xDD); n("QUOTE", 0xDE);
            foreach (int v in new[] { 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2C, 0x2D, 0x2E, 0x5B, 0x5C, 0x5D,
                0x6F, 0x90, 0xA3, 0xA5, 0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xAB, 0xAC, 0xAD, 0xAE, 0xAF, 0xB0, 0xB1, 0xB2, 0xB3,
                0xB4, 0xB5, 0xB6, 0xB7 })
                Extended.Add((ushort)v);
        }

        public static ushort Vk(string name)
        {
            ushort v;
            if (name != null && Names.TryGetValue(name.Trim(), out v)) return v;
            throw new ArgumentException("Tecla desconocida: " + name);
        }

        static Native.INPUT Key(ushort vk, bool up)
        {
            var i = new Native.INPUT { type = Native.INPUT_KEYBOARD };
            i.U.ki.wVk = vk;
            i.U.ki.wScan = (ushort)Native.MapVirtualKey(vk, 0);
            i.U.ki.dwFlags = (up ? Native.KEYEVENTF_KEYUP : 0) | (Extended.Contains(vk) ? Native.KEYEVENTF_EXTENDEDKEY : 0);
            return i;
        }

        static void Send(params Native.INPUT[] items)
        {
            Native.SendInput((uint)items.Length, items, Native.InputSize);
        }

        public static void KeyDown(string k) { Send(Key(Vk(k), false)); }
        public static void KeyUp(string k) { Send(Key(Vk(k), true)); }
        public static void Tap(string k) { Combo(new[] { k }); }

        public static void Combo(IList<string> keys)
        {
            var vks = new List<ushort>();
            foreach (var k in keys) vks.Add(Vk(k));
            var list = new List<Native.INPUT>();
            foreach (var v in vks) list.Add(Key(v, false));
            for (int i = vks.Count - 1; i >= 0; i--) list.Add(Key(vks[i], true));
            Send(list.ToArray());
        }

        public static void Text(string s)
        {
            if (string.IsNullOrEmpty(s)) return;
            var list = new List<Native.INPUT>();
            foreach (char c in s.Replace("\r\n", "\n"))
            {
                if (c == '\n') { list.Add(Key(0x0D, false)); list.Add(Key(0x0D, true)); continue; }
                if (c == '\t') { list.Add(Key(0x09, false)); list.Add(Key(0x09, true)); continue; }
                var d = new Native.INPUT { type = Native.INPUT_KEYBOARD };
                d.U.ki.wScan = c; d.U.ki.dwFlags = Native.KEYEVENTF_UNICODE;
                var u = d; u.U.ki.dwFlags = Native.KEYEVENTF_UNICODE | Native.KEYEVENTF_KEYUP;
                list.Add(d); list.Add(u);
            }
            // En tandas para no saturar la cola de entrada.
            for (int i = 0; i < list.Count; i += 200)
            {
                int n = Math.Min(200, list.Count - i);
                Send(list.GetRange(i, n).ToArray());
            }
        }

        static Native.INPUT Mouse(uint flags, int dx = 0, int dy = 0, uint data = 0)
        {
            var i = new Native.INPUT { type = Native.INPUT_MOUSE };
            i.U.mi.dx = dx; i.U.mi.dy = dy; i.U.mi.dwFlags = flags; i.U.mi.mouseData = data;
            return i;
        }

        public static void Move(int dx, int dy) { Send(Mouse(Native.MOUSEEVENTF_MOVE, dx, dy)); }

        public static void MoveAbs(Screen s, double fx, double fy)
        {
            var b = s.Bounds;
            int px = b.Left + (int)Math.Round(Math.Max(0, Math.Min(1, fx)) * (b.Width - 1));
            int py = b.Top + (int)Math.Round(Math.Max(0, Math.Min(1, fy)) * (b.Height - 1));
            int vx = Native_VX(), vy = Native_VY(), vw = Native_VW(), vh = Native_VH();
            int nx = (int)((px - vx) * 65535.0 / Math.Max(1, vw - 1));
            int ny = (int)((py - vy) * 65535.0 / Math.Max(1, vh - 1));
            Send(Mouse(Native.MOUSEEVENTF_MOVE | Native.MOUSEEVENTF_ABSOLUTE | Native.MOUSEEVENTF_VIRTUALDESK, nx, ny));
        }

        static int Native_VX() { return Native.GetSystemMetrics(76); }
        static int Native_VY() { return Native.GetSystemMetrics(77); }
        static int Native_VW() { return Native.GetSystemMetrics(78); }
        static int Native_VH() { return Native.GetSystemMetrics(79); }

        static uint Flag(string b, bool down)
        {
            switch ((b ?? "l").ToLowerInvariant())
            {
                case "r": return down ? Native.MOUSEEVENTF_RIGHTDOWN : Native.MOUSEEVENTF_RIGHTUP;
                case "m": return down ? Native.MOUSEEVENTF_MIDDLEDOWN : Native.MOUSEEVENTF_MIDDLEUP;
                default: return down ? Native.MOUSEEVENTF_LEFTDOWN : Native.MOUSEEVENTF_LEFTUP;
            }
        }

        public static void Down(string b) { Send(Mouse(Flag(b, true))); }
        public static void Up(string b) { Send(Mouse(Flag(b, false))); }

        public static void Click(string b, int count)
        {
            for (int i = 0; i < Math.Max(1, Math.Min(3, count)); i++)
                Send(Mouse(Flag(b, true)), Mouse(Flag(b, false)));
        }

        public static void Wheel(int v, int h)
        {
            if (v != 0) Send(Mouse(Native.MOUSEEVENTF_WHEEL, 0, 0, unchecked((uint)v)));
            if (h != 0) Send(Mouse(Native.MOUSEEVENTF_HWHEEL, 0, 0, unchecked((uint)h)));
        }

        // Trae al frente la ventana principal del primer proceso que coincida.
        public static bool FocusProcess(IList<string> names)
        {
            foreach (var n in names)
            {
                Process[] ps;
                try { ps = Process.GetProcessesByName(n); } catch { continue; }
                foreach (var p in ps)
                {
                    if (p.MainWindowHandle != IntPtr.Zero) { Focus(p.MainWindowHandle); return true; }
                }
            }
            return false;
        }

        public static void Focus(IntPtr h)
        {
            if (h == IntPtr.Zero) return;
            if (Native.IsIconic(h)) Native.ShowWindow(h, 9 /*SW_RESTORE*/);
            uint pid;
            uint fg = Native.GetWindowThreadProcessId(Native.GetForegroundWindow(), out pid);
            uint me = Native.GetCurrentThreadId();
            if (fg != me) Native.AttachThreadInput(me, fg, true);
            // Un toque de ALT destraba la regla de "primer plano" de Windows.
            Send(Key(0x12, false), Key(0x12, true));
            Native.BringWindowToTop(h);
            Native.SetForegroundWindow(h);
            if (fg != me) Native.AttachThreadInput(me, fg, false);
            Thread.Sleep(60);
        }
    }
}
