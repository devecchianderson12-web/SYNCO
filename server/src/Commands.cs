using System;
using System.Collections;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Text;
using System.Windows.Forms;

namespace SYNCO
{
    // Ejecuta cada orden del celular. Devuelve un objeto de respuesta o null.
    static class Commands
    {
        public static Func<Func<object>, object> OnUi; // ejecuta en el hilo de la interfaz (portapapeles)

        static string S(IDictionary<string, object> m, string k, string def = "")
        {
            object v; return m.TryGetValue(k, out v) && v != null ? Convert.ToString(v) : def;
        }
        static int I(IDictionary<string, object> m, string k, int def = 0)
        {
            object v; if (!m.TryGetValue(k, out v) || v == null) return def;
            try { return Convert.ToInt32(v); } catch { return def; }
        }
        static double D(IDictionary<string, object> m, string k, double def = 0)
        {
            object v; if (!m.TryGetValue(k, out v) || v == null) return def;
            try { return Convert.ToDouble(v, System.Globalization.CultureInfo.InvariantCulture); } catch { return def; }
        }
        static List<string> L(IDictionary<string, object> m, string k)
        {
            var r = new List<string>(); object v;
            if (m.TryGetValue(k, out v) && v is IEnumerable && !(v is string)) foreach (var o in (IEnumerable)v) r.Add(Convert.ToString(o));
            return r;
        }
        static bool B(IDictionary<string, object> m, string k)
        {
            object v; return m.TryGetValue(k, out v) && v is bool && (bool)v;
        }

        public static object Run(IDictionary<string, object> m)
        {
            switch (S(m, "a"))
            {
                case "ping": return new { t = "pong" };
                case "mm": Input.Move(I(m, "x"), I(m, "y")); return null;
                case "mabs": Input.MoveAbs(Mon(I(m, "mon")), D(m, "fx"), D(m, "fy")); return null;
                case "mc": Input.Click(S(m, "b", "l"), I(m, "n", 1)); return null;
                case "md": Input.Down(S(m, "b", "l")); return null;
                case "mu": Input.Up(S(m, "b", "l")); return null;
                case "ms": Input.Wheel(I(m, "y"), I(m, "x")); return null;
                case "k": Input.Tap(S(m, "k")); return null;
                case "kc": Input.Combo(L(m, "keys")); return null;
                case "kd": Input.KeyDown(S(m, "k")); return null;
                case "ku": Input.KeyUp(S(m, "k")); return null;
                case "txt": Input.Text(S(m, "s")); return null;
                case "app":
                    Input.FocusProcess(L(m, "proc"));
                    var keys = L(m, "keys"); if (keys.Count > 0) Input.Combo(keys);
                    return null;
                case "vol": return Vol(m);
                case "np?": return Media.NowPlaying(B(m, "img"));
                case "npc": return Media.Control(S(m, "op"), D(m, "s"));
                case "vol?": { bool mu; int v = Volume.GetPercent(out mu); return new { t = "vol", v = v, mute = mu }; }
                case "pwr": Power(S(m, "op"), I(m, "s", 60)); return null;
                case "mag": Magnifier(S(m, "op")); return null;
                case "scr": return Shot(I(m, "mon"), I(m, "w", 1280), I(m, "q", 60));
                case "ls": return List(S(m, "p"));
                case "open": Open(S(m, "p")); return null;
                case "ps": return Procs(B(m, "all"));
                case "kill": try { Process.GetProcessById(I(m, "pid")).Kill(); } catch { } return Procs(false);
                case "focus": try { Input.Focus(Process.GetProcessById(I(m, "pid")).MainWindowHandle); } catch { } return null;
                case "run": RunCmd(S(m, "cmd"), S(m, "args")); return null;
                case "url": OpenUrl(S(m, "u")); return null;
                case "clip?": return new { t = "clip", s = (string)OnUi(() => Clipboard.ContainsText() ? Clipboard.GetText() : "") };
                case "clip": { var s = S(m, "s"); OnUi(() => { if (s.Length > 0) Clipboard.SetText(s); return null; }); return null; }
                case "perf": return Perf();
                case "pixel":
                    {
                        Native.POINT p; Native.GetCursorPos(out p);
                        using (var bmp = new Bitmap(1, 1))
                        {
                            using (var g = Graphics.FromImage(bmp)) g.CopyFromScreen(p.X, p.Y, 0, 0, new Size(1, 1));
                            var c = bmp.GetPixel(0, 0);
                            return new { t = "pixel", x = p.X, y = p.Y, hex = string.Format("#{0:X2}{1:X2}{2:X2}", c.R, c.G, c.B), r = (int)c.R, g = (int)c.G, b = (int)c.B };
                        }
                    }
                case "cd":
                    Native.mciSendString(S(m, "op") == "close" ? "set cdaudio door closed wait" : "set cdaudio door open wait", null, 0, IntPtr.Zero);
                    return null;
            }
            return new { t = "error", msg = "Orden desconocida" };
        }

        static object Vol(IDictionary<string, object> m)
        {
            bool mute; int cur = Volume.GetPercent(out mute);
            if (m.ContainsKey("set")) Volume.SetPercent(I(m, "set"));
            else if (m.ContainsKey("delta")) Volume.SetPercent(cur + I(m, "delta"));
            if (m.ContainsKey("mute")) { var mv = m["mute"]; Volume.SetMute(mv is bool ? (bool)mv : !mute); }
            int v = Volume.GetPercent(out mute);
            return new { t = "vol", v = v, mute = mute };
        }

        static void Shutdown(string args)
        {
            var p = new ProcessStartInfo("shutdown.exe", args) { CreateNoWindow = true, UseShellExecute = false };
            Process.Start(p);
        }

        static void Power(string op, int secs)
        {
            switch (op)
            {
                case "shutdown": Shutdown("/s /t 0"); break;
                case "restart": Shutdown("/r /t 0"); break;
                case "timer": Shutdown("/s /t " + Math.Max(0, secs)); break;
                case "timer_restart": Shutdown("/r /t " + Math.Max(0, secs)); break;
                case "abort": Shutdown("/a"); break;
                case "logoff": Shutdown("/l"); break;
                case "lock": Native.LockWorkStation(); break;
                case "sleep": Native.SetSuspendState(false, false, false); break;
                case "hibernate": Native.SetSuspendState(true, false, false); break;
                case "monoff": Native.PostMessage((IntPtr)0xFFFF, 0x0112, (IntPtr)0xF170, (IntPtr)2); break;
            }
        }

        static void Magnifier(string op)
        {
            switch (op)
            {
                case "start": case "in": Input.Combo(new[] { "WIN", "PLUS" }); break;
                case "out": Input.Combo(new[] { "WIN", "MINUS" }); break;
                case "exit": Input.Combo(new[] { "WIN", "ESC" }); break;
                case "invert": Input.Combo(new[] { "CTRL", "ALT", "I" }); break;
                case "full": Input.Combo(new[] { "CTRL", "ALT", "F" }); break;
                case "lens": Input.Combo(new[] { "CTRL", "ALT", "L" }); break;
                case "dock": Input.Combo(new[] { "CTRL", "ALT", "D" }); break;
                case "up": Input.Combo(new[] { "CTRL", "ALT", "UP" }); break;
                case "down": Input.Combo(new[] { "CTRL", "ALT", "DOWN" }); break;
                case "left": Input.Combo(new[] { "CTRL", "ALT", "LEFT" }); break;
                case "right": Input.Combo(new[] { "CTRL", "ALT", "RIGHT" }); break;
                case "win": Input.Tap("WIN"); break;
            }
        }

        static Screen Mon(int i)
        {
            var all = Screen.AllScreens;
            return all[Math.Max(0, Math.Min(all.Length - 1, i))];
        }

        static object Shot(int mon, int maxW, int q)
        {
            var sc = Mon(mon); var b = sc.Bounds;
            maxW = Math.Max(320, Math.Min(3840, maxW));
            double k = Math.Min(1.0, (double)maxW / b.Width);
            int w = Math.Max(1, (int)(b.Width * k)), h = Math.Max(1, (int)(b.Height * k));
            using (var full = new Bitmap(b.Width, b.Height, PixelFormat.Format24bppRgb))
            {
                using (var g = Graphics.FromImage(full))
                {
                    g.CopyFromScreen(b.Left, b.Top, 0, 0, b.Size, CopyPixelOperation.SourceCopy);
                    Native.POINT p;
                    if (Native.GetCursorPos(out p) && b.Contains(p.X, p.Y))
                    {
                        int cx = p.X - b.Left, cy = p.Y - b.Top, r = Math.Max(6, b.Width / 160);
                        using (var br = new SolidBrush(Color.FromArgb(220, 125, 211, 252)))
                            g.FillEllipse(br, cx - r, cy - r, r * 2, r * 2);
                        using (var pen = new Pen(Color.FromArgb(230, 11, 42, 58), Math.Max(2, r / 3)))
                            g.DrawEllipse(pen, cx - r, cy - r, r * 2, r * 2);
                    }
                }
                using (var small = new Bitmap(w, h, PixelFormat.Format24bppRgb))
                {
                    using (var g = Graphics.FromImage(small))
                    {
                        g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.Bilinear;
                        g.DrawImage(full, 0, 0, w, h);
                    }
                    var enc = ImageCodecInfo.GetImageEncoders().First(e => e.FormatID == ImageFormat.Jpeg.Guid);
                    var ps = new EncoderParameters(1);
                    ps.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, (long)Math.Max(10, Math.Min(95, q)));
                    using (var ms = new MemoryStream())
                    {
                        small.Save(ms, enc, ps);
                        return new { t = "scr", mon = mon, n = Screen.AllScreens.Length, w = w, h = h, sw = b.Width, sh = b.Height, img = Convert.ToBase64String(ms.ToArray()) };
                    }
                }
            }
        }

        static object List(string path)
        {
            var items = new List<object>();
            if (string.IsNullOrEmpty(path))
            {
                foreach (var d in DriveInfo.GetDrives())
                {
                    string label = d.Name;
                    try { if (d.IsReady && d.VolumeLabel.Length > 0) label = d.VolumeLabel + " (" + d.Name.TrimEnd('\\') + ")"; } catch { }
                    items.Add(new { n = label, p = d.Name, d = true, s = 0L, m = "" });
                }
                string home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
                foreach (var f in new[] { "Desktop", "Documents", "Downloads", "Music", "Pictures", "Videos" })
                {
                    var p = Path.Combine(home, f);
                    if (Directory.Exists(p)) items.Add(new { n = f, p = p, d = true, s = 0L, m = "" });
                }
                return new { t = "ls", p = "", parent = "", items = items };
            }
            var di = new DirectoryInfo(path);
            try
            {
                foreach (var d in di.GetDirectories().OrderBy(x => x.Name))
                    if ((d.Attributes & FileAttributes.Hidden) == 0) items.Add(new { n = d.Name, p = d.FullName, d = true, s = 0L, m = d.LastWriteTime.ToString("yyyy-MM-dd HH:mm") });
                foreach (var f in di.GetFiles().OrderBy(x => x.Name))
                    if ((f.Attributes & FileAttributes.Hidden) == 0) items.Add(new { n = f.Name, p = f.FullName, d = false, s = f.Length, m = f.LastWriteTime.ToString("yyyy-MM-dd HH:mm") });
            }
            catch (Exception e) { return new { t = "error", msg = e.Message }; }
            return new { t = "ls", p = di.FullName, parent = di.Parent == null ? "" : di.Parent.FullName, items = items };
        }

        static void Open(string p)
        {
            if (string.IsNullOrEmpty(p)) return;
            Process.Start(new ProcessStartInfo(p) { UseShellExecute = true });
        }

        static void OpenUrl(string u)
        {
            if (string.IsNullOrEmpty(u)) return;
            if (!u.StartsWith("http://", StringComparison.OrdinalIgnoreCase) && !u.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
                u = "https://www.google.com/search?q=" + Uri.EscapeDataString(u);
            Process.Start(new ProcessStartInfo(u) { UseShellExecute = true });
        }

        static void RunCmd(string cmd, string args)
        {
            if (string.IsNullOrEmpty(cmd)) return;
            if (cmd == "cmd")
            {
                Process.Start(new ProcessStartInfo("cmd.exe", "/c " + args) { CreateNoWindow = true, UseShellExecute = false });
                return;
            }
            Process.Start(new ProcessStartInfo(cmd, args ?? "") { UseShellExecute = true });
        }

        static object Procs(bool all)
        {
            var items = new SortedList<string, object>(StringComparer.OrdinalIgnoreCase);
            foreach (var p in Process.GetProcesses())
            {
                try
                {
                    string title = p.MainWindowTitle;
                    if (!all && string.IsNullOrEmpty(title)) continue;
                    items.Add(p.ProcessName + "\u0000" + p.Id, new { pid = p.Id, n = p.ProcessName, title = title, mem = p.WorkingSet64 / (1024 * 1024) });
                }
                catch { }
                finally { p.Dispose(); }
            }
            return new { t = "ps", items = items.Values.ToList() };
        }

        static long lastIdle, lastTotal;

        static object Perf()
        {
            long idle, kernel, user; int cpu = 0;
            if (Native.GetSystemTimes(out idle, out kernel, out user))
            {
                long total = kernel + user;
                if (lastTotal > 0 && total > lastTotal)
                    cpu = (int)Math.Round(100.0 * (1.0 - (double)(idle - lastIdle) / (total - lastTotal)));
                lastIdle = idle; lastTotal = total;
            }
            var ms = new Native.MEMORYSTATUSEX(); Native.GlobalMemoryStatusEx(ms);
            var disks = new List<object>();
            foreach (var d in DriveInfo.GetDrives())
            {
                try { if (d.IsReady && d.DriveType == DriveType.Fixed) disks.Add(new { n = d.Name, free = d.TotalFreeSpace / 1073741824.0, total = d.TotalSize / 1073741824.0 }); } catch { }
            }
            return new
            {
                t = "perf", cpu = Math.Max(0, Math.Min(100, cpu)), ram = (int)ms.dwMemoryLoad,
                ramTotal = ms.ullTotalPhys / 1073741824.0, ramFree = ms.ullAvailPhys / 1073741824.0,
                up = (long)(Native.GetTickCount64() / 1000), disks = disks, procs = Process.GetProcesses().Length
            };
        }
    }
}
