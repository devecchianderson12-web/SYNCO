using System;
using System.Collections.Generic;
using System.IO;
using System.Web.Script.Serialization;
using Microsoft.Win32;

namespace SYNCO
{
    // Configuración local en %APPDATA%\SYNCO\config.json
    sealed class Config
    {
        public string Id;
        public string Name;
        public string Pin;
        public bool RequirePin = false;   // Por defecto conecta solo con detectar la PC; el PIN es opcional.
        public int Schema;
        public string Salt;
        public bool StartMinimized = true;
        public DevRec[] Servers = new DevRec[0];   // PCs remotas guardadas/vistas

        static string Dir { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "SYNCO"); } }
        static string FilePath { get { return Path.Combine(Dir, "config.json"); } }

        public static Config Load()
        {
            Config c = null;
            try { if (File.Exists(FilePath)) c = new JavaScriptSerializer().Deserialize<Config>(File.ReadAllText(FilePath)); } catch { }
            if (c == null) c = new Config();
            bool dirty = false;
            if (string.IsNullOrEmpty(c.Id)) { c.Id = Guid.NewGuid().ToString("N").Substring(0, 12); dirty = true; }
            if (string.IsNullOrEmpty(c.Name)) { c.Name = Environment.MachineName; dirty = true; }
            if (string.IsNullOrEmpty(c.Pin)) { c.Pin = NewPin(); dirty = true; }
            if (c.Schema < 2) { c.RequirePin = false; c.Schema = 2; dirty = true; }   // configs viejas: sin PIN
            if (string.IsNullOrEmpty(c.Salt)) { c.Salt = Convert.ToBase64String(Channel.Rand(16)); dirty = true; }
            if (dirty) c.Save();
            return c;
        }

        public static string NewPin()
        {
            var b = Channel.Rand(4);
            uint v = BitConverter.ToUInt32(b, 0) % 1000000;
            return v.ToString("D6");
        }

        public void Save()
        {
            Directory.CreateDirectory(Dir);
            File.WriteAllText(FilePath, new JavaScriptSerializer().Serialize(this));
        }

        const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";

        public static bool AutoStart
        {
            get
            {
                using (var k = Registry.CurrentUser.OpenSubKey(RunKey)) return k != null && k.GetValue("SYNCO") != null;
            }
        }

        // Activa/desactiva el inicio con Windows. Si minimized, arranca directo en la bandeja.
        public static void SetAutoStart(bool on, bool minimized)
        {
            using (var k = Registry.CurrentUser.CreateSubKey(RunKey))
            {
                if (on) k.SetValue("SYNCO", "\"" + System.Windows.Forms.Application.ExecutablePath + "\"" + (minimized ? " --bandeja" : ""));
                else k.DeleteValue("SYNCO", false);
            }
        }
    }
}
