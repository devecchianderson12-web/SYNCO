using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace SYNCO
{
    // Escucha en la red local: UDP 47920 (descubrimiento) y TCP 47921 (control).
    // En reposo no consume CPU: todos los hilos quedan bloqueados esperando datos.
    sealed class ServerCore
    {
        public const int DiscoveryPort = 47920, ControlPort = 47921;
        public static string Version = "0";

        readonly Config cfg;
        TcpListener tcp; UdpClient udp;
        volatile bool running;
        readonly List<string> clients = new List<string>();
        readonly Queue<DateTime> fails = new Queue<DateTime>();
        DateTime lockedUntil = DateTime.MinValue;

        public event Action ClientsChanged;
        public event Action<string> Log;

        public ServerCore(Config c) { cfg = c; }

        public string[] Clients { get { lock (clients) return clients.ToArray(); } }

        public void Start()
        {
            running = true;
            tcp = new TcpListener(IPAddress.Any, ControlPort);
            tcp.Start();
            var t1 = new Thread(AcceptLoop) { IsBackground = true, Name = "tcp" }; t1.Start();
            try
            {
                udp = new UdpClient(new IPEndPoint(IPAddress.Any, DiscoveryPort)) { EnableBroadcast = true };
                var t2 = new Thread(DiscoveryLoop) { IsBackground = true, Name = "udp" }; t2.Start();
            }
            catch (Exception e) { Say("Descubrimiento no disponible: " + e.Message); }
        }

        public void Stop()
        {
            running = false;
            try { tcp.Stop(); } catch { }
            try { udp.Close(); } catch { }
        }

        void Say(string s) { var h = Log; if (h != null) h(s); }

        public static List<string> Macs()
        {
            var r = new List<string>();
            foreach (var n in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (n.OperationalStatus != OperationalStatus.Up) continue;
                if (n.NetworkInterfaceType == NetworkInterfaceType.Loopback || n.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                var b = n.GetPhysicalAddress().GetAddressBytes();
                if (b.Length == 6) r.Add(string.Join(":", b.Select(x => x.ToString("X2"))));
            }
            return r;
        }

        public static List<string> LocalIps()
        {
            var r = new List<string>();
            foreach (var n in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (n.OperationalStatus != OperationalStatus.Up || n.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                foreach (var a in n.GetIPProperties().UnicastAddresses)
                    if (a.Address.AddressFamily == AddressFamily.InterNetwork) r.Add(a.Address.ToString());
            }
            return r;
        }

        void DiscoveryLoop()
        {
            var js = new JavaScriptSerializer();
            while (running)
            {
                try
                {
                    var ep = new IPEndPoint(IPAddress.Any, 0);
                    var data = udp.Receive(ref ep);
                    if (Encoding.ASCII.GetString(data) != "SYNCO?") continue;
                    var reply = Encoding.UTF8.GetBytes(js.Serialize(new
                    {
                        t = "synco", v = 1, id = cfg.Id, name = cfg.Name, port = ControlPort,
                        secure = cfg.RequirePin, mac = Macs(), ver = Version
                    }));
                    udp.Send(reply, reply.Length, ep);
                }
                catch (SocketException) { if (!running) return; }
                catch (ObjectDisposedException) { return; }
                catch { }
            }
        }

        void AcceptLoop()
        {
            while (running)
            {
                TcpClient c;
                try { c = tcp.AcceptTcpClient(); }
                catch { if (!running) return; continue; }
                var t = new Thread(() => Serve(c)) { IsBackground = true, Name = "cliente" };
                t.Start();
            }
        }

        bool Locked()
        {
            lock (fails) return DateTime.UtcNow < lockedUntil;
        }

        void Fail()
        {
            lock (fails)
            {
                var now = DateTime.UtcNow;
                fails.Enqueue(now);
                while (fails.Count > 0 && now - fails.Peek() > TimeSpan.FromMinutes(5)) fails.Dequeue();
                if (fails.Count >= 5) { lockedUntil = now.AddMinutes(5); fails.Clear(); Say("Demasiados PIN incorrectos: bloqueado 5 minutos."); }
            }
        }

        void Serve(TcpClient c)
        {
            string who = ((IPEndPoint)c.Client.RemoteEndPoint).Address.ToString();
            var js = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
            c.NoDelay = true;
            bool added = false;
            using (c)
            using (var ch = new Channel(c))
            {
                try
                {
                    var salt = Convert.FromBase64String(cfg.Salt);
                    var nonce = Channel.Rand(16);
                    bool auth = cfg.RequirePin;
                    ch.Write(js.Serialize(new { t = "hello", v = 1, id = cfg.Id, name = cfg.Name, auth = auth, salt = cfg.Salt, nonce = Convert.ToBase64String(nonce) }));
                    if (auth)
                    {
                        c.ReceiveTimeout = 30000;
                        var hello = js.Deserialize<Dictionary<string, object>>(ch.Read());
                        var cn = Convert.FromBase64String((string)hello["nonce"]);
                        var proof = Convert.FromBase64String((string)hello["proof"]);
                        var master = Channel.Master(cfg.Pin, salt);
                        var enc = Channel.Hmac(master, Encoding.ASCII.GetBytes("enc"), nonce, cn);
                        var mac = Channel.Hmac(master, Encoding.ASCII.GetBytes("mac"), nonce, cn);
                        if (Locked() || !Channel.Same(proof, Channel.Hmac(mac, Encoding.ASCII.GetBytes("cliente"))))
                        {
                            if (!Locked()) Fail();
                            ch.Write(js.Serialize(new { t = "denied", locked = Locked() }));
                            Say(who + ": PIN incorrecto");
                            return;
                        }
                        ch.SetKeys(enc, mac);
                        c.ReceiveTimeout = 0;
                    }
                    ch.Write(js.Serialize(new
                    {
                        t = "info", id = cfg.Id, name = cfg.Name, os = OsName(),
                        mac = Macs(), monitors = System.Windows.Forms.Screen.AllScreens.Length, ver = Version
                    }));
                    lock (clients) clients.Add(who); added = true;
                    Fire();
                    Say(who + " conectado");
                    while (running)
                    {
                        var text = ch.Read();
                        object reply;
                        try { reply = Commands.Run(js.Deserialize<Dictionary<string, object>>(text)); }
                        catch (Exception e) { reply = new { t = "error", msg = e.Message }; }
                        if (reply != null) ch.Write(js.Serialize(reply));
                    }
                }
                catch { }
                finally
                {
                    if (added) { lock (clients) clients.Remove(who); Fire(); Say(who + " desconectado"); }
                    // Sin celulares conectados: devolver la memoria usada (capturas, búferes) al sistema.
                    if (Clients.Length == 0) Program.Trim();
                }
            }
        }

        void Fire() { var h = ClientsChanged; if (h != null) h(); }

        static string OsName()
        {
            try
            {
                using (var k = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(@"SOFTWARE\Microsoft\Windows NT\CurrentVersion"))
                {
                    string name = (string)k.GetValue("ProductName"); object build = k.GetValue("CurrentBuildNumber");
                    int b; if (build != null && int.TryParse(build.ToString(), out b) && b >= 22000) name = name.Replace("Windows 10", "Windows 11");
                    return name;
                }
            }
            catch { return "Windows"; }
        }
    }
}
