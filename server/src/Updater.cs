using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Text.RegularExpressions;
using System.Windows.Forms;

namespace SYNCO
{
    // Revisión y aplicación de actualizaciones desde el último release de GitHub.
    // Lo usan el chequeo diario (TrayApp) y el botón "Buscar actualizaciones" (Ajustes).
    static class Updater
    {
        public sealed class Info
        {
            public string Tag;      // ej. SYNCOV8
            public string Url;      // url del SYNCO-Portable.exe
            public int Remote;      // número de versión remota
            public int Local;       // número de versión local
            public bool Newer;      // hay una más nueva para instalar
        }

        // Consulta el último release. Devuelve null si no se pudo (sin internet, etc.).
        public static Info Check()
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
                var mm = Regex.Match(tag, @"(\d+)$");
                int remote = mm.Success ? int.Parse(mm.Groups[1].Value) : 0, local;
                int.TryParse(ServerCore.Version, out local);
                var url = Regex.Match(json, "\"browser_download_url\"\\s*:\\s*\"([^\"]+SYNCO-Portable\\.exe)\"").Groups[1].Value;
                return new Info { Tag = tag, Url = url, Remote = remote, Local = local, Newer = remote > local && url.Length > 0 };
            }
            catch { return null; }
        }

        // Descarga la versión nueva, reemplaza el .exe sin dejar copias viejas y la vuelve a abrir.
        public static void Apply(string url, string tag, Action quit)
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
            if (quit != null) quit();
        }
    }
}
