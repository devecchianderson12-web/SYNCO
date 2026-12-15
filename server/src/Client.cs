using System;
using System.Collections.Generic;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace SYNCO
{
    // Una PC remota (descubierta en la red o guardada).
    sealed class DevRec
    {
        public string Id;
        public string Name;
        public string Host;
        public int Port = ServerCore.ControlPort;
        public bool Secure;
        public string Seen;          // última vez vista (texto)
        public bool Online;          // visible ahora en la red (no se guarda en disco)
    }

    // Lado cliente: descubre otras PCs y se conecta a ellas como lo hace el celular.
    static class Disco
    {
        // Envía "SYNCO?" por broadcast y junta las respuestas durante ms milisegundos.
        public static List<DevRec> Find(string ownId, int ms)
        {
            var found = new Dictionary<string, DevRec>();
            var js = new JavaScriptSerializer();
            try
            {
                using (var u = new UdpClient())
                {
                    u.EnableBroadcast = true;
                    u.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
                    u.Client.ReceiveTimeout = 300;
                    var msg = Encoding.ASCII.GetBytes("SYNCO?");
                    var targets = BroadcastTargets();
                    var end = DateTime.UtcNow.AddMilliseconds(ms);
                    DateTime next = DateTime.MinValue;
                    while (DateTime.UtcNow < end)
                    {
                        if (DateTime.UtcNow >= next)
                        {
                            foreach (var t in targets)
                                try { u.Send(msg, msg.Length, new IPEndPoint(t, ServerCore.DiscoveryPort)); } catch { }
                            next = DateTime.UtcNow.AddMilliseconds(500);
                        }
                        try
                        {
                            var ep = new IPEndPoint(IPAddress.Any, 0);
                            var data = u.Receive(ref ep);
                            var o = js.Deserialize<Dictionary<string, object>>(Encoding.UTF8.GetString(data));
                            object t2; if (!o.TryGetValue("t", out t2) || Convert.ToString(t2) != "synco") continue;
                            string id = Get(o, "id", ep.Address.ToString());
                            if (!string.IsNullOrEmpty(ownId) && id == ownId) continue;   // no mostrarse a sí mismo
                            found[id] = new DevRec
                            {
                                Id = id,
                                Name = Get(o, "name", ep.Address.ToString()),
                                Host = ep.Address.ToString(),
                                Port = GetInt(o, "port", ServerCore.ControlPort),
                                Secure = GetBool(o, "secure"),
                                Online = true,
                                Seen = DateTime.Now.ToString("dd/MM/yyyy HH:mm")
                            };
                        }
                        catch (SocketException) { }
                        catch { }
                    }
                }
            }
            catch { }
            return new List<DevRec>(found.Values);
        }

        static List<IPAddress> BroadcastTargets()
        {
            var list = new List<IPAddress> { IPAddress.Broadcast };
            try
            {
                foreach (var n in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (n.OperationalStatus != OperationalStatus.Up || n.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                    foreach (var a in n.GetIPProperties().UnicastAddresses)
                    {
                        if (a.Address.AddressFamily != AddressFamily.InterNetwork || a.IPv4Mask == null) continue;
                        var ip = a.Address.GetAddressBytes(); var mk = a.IPv4Mask.GetAddressBytes();
                        if (ip.Length != 4 || mk.Length != 4) continue;
                        var b = new byte[4];
                        for (int i = 0; i < 4; i++) b[i] = (byte)(ip[i] | (mk[i] ^ 0xFF));
                        list.Add(new IPAddress(b));
                    }
                }
            }
            catch { }
            return list;
        }

        static string Get(Dictionary<string, object> d, string k, string def)
        { object v; return d.TryGetValue(k, out v) && v != null ? Convert.ToString(v) : def; }
        static int GetInt(Dictionary<string, object> d, string k, int def)
        { object v; try { return d.TryGetValue(k, out v) && v != null ? Convert.ToInt32(v) : def; } catch { return def; } }
        static bool GetBool(Dictionary<string, object> d, string k)
        { object v; try { return d.TryGetValue(k, out v) && v != null && Convert.ToBoolean(v); } catch { return false; } }
    }

    // Conexión a una PC remota: handshake igual que el celular y lectura de mensajes en un hilo.
    sealed class ClientConn : IDisposable
    {
        TcpClient sock; Channel ch; Thread reader; volatile bool alive;
        readonly JavaScriptSerializer js = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };

        public Dictionary<string, object> Info;
        public bool Alive { get { return alive; } }
        public event Action<Dictionary<string, object>> OnMsg;
        public event Action OnClose;

        // Conecta y completa el handshake. Lanza PinRequiredException / PinWrongException según el caso.
        public void Connect(string host, int port, string pin, int timeoutMs)
        {
            sock = new TcpClient();
            var ar = sock.BeginConnect(host, port, null, null);
            if (!ar.AsyncWaitHandle.WaitOne(timeoutMs)) { try { sock.Close(); } catch { } throw new TimeoutException("No responde"); }
            sock.EndConnect(ar);
            sock.NoDelay = true;
            ch = new Channel(sock, true);
            var hello = js.Deserialize<Dictionary<string, object>>(ch.Read());
            bool auth = hello.ContainsKey("auth") && Convert.ToBoolean(hello["auth"]);
            if (auth)
            {
                if (string.IsNullOrEmpty(pin)) { Dispose(); throw new PinRequiredException(); }
                var salt = Convert.FromBase64String((string)hello["salt"]);
                var sn = Convert.FromBase64String((string)hello["nonce"]);
                var cn = Channel.Rand(16);
                var master = Channel.Master(pin, salt);
                var enc = Channel.Hmac(master, Encoding.ASCII.GetBytes("enc"), sn, cn);
                var mac = Channel.Hmac(master, Encoding.ASCII.GetBytes("mac"), sn, cn);
                ch.Write(js.Serialize(new { nonce = Convert.ToBase64String(cn), proof = Convert.ToBase64String(Channel.Hmac(mac, Encoding.ASCII.GetBytes("cliente"))) }));
                ch.SetKeys(enc, mac);
                Dictionary<string, object> first;
                try { first = js.Deserialize<Dictionary<string, object>>(ch.Read()); }
                catch { Dispose(); throw new PinWrongException(); }   // PIN mal: no valida la firma
                object t; if (first.TryGetValue("t", out t) && Convert.ToString(t) == "denied") { Dispose(); throw new PinWrongException(); }
                Info = first;
            }
            else Info = js.Deserialize<Dictionary<string, object>>(ch.Read());
            alive = true;
            reader = new Thread(ReadLoop) { IsBackground = true, Name = "viewer-rx" };
            reader.Start();
        }

        void ReadLoop()
        {
            try
            {
                while (alive)
                {
                    var o = js.Deserialize<Dictionary<string, object>>(ch.Read());
                    var h = OnMsg; if (h != null) h(o);
                }
            }
            catch { }
            finally { if (alive) { alive = false; var h = OnClose; if (h != null) h(); } }
        }

        public void Send(object o)
        {
            if (!alive) return;
            try { ch.Write(js.Serialize(o)); } catch { }
        }

        public void Dispose()
        {
            alive = false;
            try { if (ch != null) ch.Dispose(); } catch { }
            try { if (sock != null) sock.Close(); } catch { }
        }
    }

    sealed class PinRequiredException : Exception { }
    sealed class PinWrongException : Exception { }
}
