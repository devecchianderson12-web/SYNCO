using System;
using System.IO;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;

namespace SYNCO
{
    // Canal con marcos de longitud + cifrado opcional (AES-256-CBC + HMAC-SHA256 con contador implícito).
    sealed class Channel : IDisposable
    {
        readonly NetworkStream s;
        readonly object wlock = new object();
        byte[] encKey, macKey;
        long rx, tx;
        readonly byte rdDir, wrDir;   // dir del contador: receptor lee 0/escribe 1; cliente al revés
        public bool Secure { get { return encKey != null; } }

        public Channel(TcpClient c) : this(c, false) { }
        public Channel(TcpClient c, bool asClient) { s = c.GetStream(); rdDir = (byte)(asClient ? 1 : 0); wrDir = (byte)(asClient ? 0 : 1); }

        public void SetKeys(byte[] enc, byte[] mac) { encKey = enc; macKey = mac; rx = 0; tx = 0; }

        public static byte[] Rand(int n) { var b = new byte[n]; using (var r = RandomNumberGenerator.Create()) r.GetBytes(b); return b; }

        public static byte[] Hmac(byte[] key, params byte[][] parts)
        {
            using (var h = new HMACSHA256(key))
            {
                foreach (var p in parts) h.TransformBlock(p, 0, p.Length, null, 0);
                h.TransformFinalBlock(new byte[0], 0, 0);
                return h.Hash;
            }
        }

        public static byte[] Master(string pin, byte[] salt)
        {
            using (var k = new Rfc2898DeriveBytes(Encoding.UTF8.GetBytes(pin), salt, 60000, HashAlgorithmName.SHA256))
                return k.GetBytes(32);
        }

        public static bool Same(byte[] a, byte[] b)
        {
            if (a == null || b == null || a.Length != b.Length) return false;
            int d = 0; for (int i = 0; i < a.Length; i++) d |= a[i] ^ b[i];
            return d == 0;
        }

        void ReadFull(byte[] b, int n)
        {
            int o = 0;
            while (o < n) { int r = s.Read(b, o, n - o); if (r <= 0) throw new EndOfStreamException(); o += r; }
        }

        byte[] ReadRaw()
        {
            var h = new byte[4]; ReadFull(h, 4);
            int len = (h[0] << 24) | (h[1] << 16) | (h[2] << 8) | h[3];
            if (len < 0 || len > 4 * 1024 * 1024) throw new InvalidDataException("Mensaje demasiado grande");
            var b = new byte[len]; ReadFull(b, len); return b;
        }

        void WriteRaw(byte[] b)
        {
            var h = new byte[] { (byte)(b.Length >> 24), (byte)(b.Length >> 16), (byte)(b.Length >> 8), (byte)b.Length };
            s.Write(h, 0, 4); s.Write(b, 0, b.Length); s.Flush();
        }

        static byte[] Counter(long n, byte dir)
        {
            var c = new byte[9];
            for (int i = 0; i < 8; i++) c[i] = (byte)(n >> (56 - 8 * i));
            c[8] = dir; return c;
        }

        public string Read()
        {
            var b = ReadRaw();
            if (!Secure) return Encoding.UTF8.GetString(b);
            if (b.Length < 16 + 16 + 32) throw new InvalidDataException("Mensaje corto");
            var iv = new byte[16]; Buffer.BlockCopy(b, 0, iv, 0, 16);
            var ct = new byte[b.Length - 48]; Buffer.BlockCopy(b, 16, ct, 0, ct.Length);
            var tag = new byte[32]; Buffer.BlockCopy(b, b.Length - 32, tag, 0, 32);
            if (!Same(tag, Hmac(macKey, Counter(rx, rdDir), iv, ct))) throw new CryptographicException("Firma inválida");
            rx++;
            using (var aes = Aes.Create())
            {
                aes.Key = encKey; aes.IV = iv; aes.Mode = CipherMode.CBC; aes.Padding = PaddingMode.PKCS7;
                using (var d = aes.CreateDecryptor()) return Encoding.UTF8.GetString(d.TransformFinalBlock(ct, 0, ct.Length));
            }
        }

        public void Write(string text)
        {
            var p = Encoding.UTF8.GetBytes(text);
            lock (wlock)
            {
                if (!Secure) { WriteRaw(p); return; }
                var iv = Rand(16); byte[] ct;
                using (var aes = Aes.Create())
                {
                    aes.Key = encKey; aes.IV = iv; aes.Mode = CipherMode.CBC; aes.Padding = PaddingMode.PKCS7;
                    using (var e = aes.CreateEncryptor()) ct = e.TransformFinalBlock(p, 0, p.Length);
                }
                var tag = Hmac(macKey, Counter(tx, wrDir), iv, ct); tx++;
                var o = new byte[16 + ct.Length + 32];
                Buffer.BlockCopy(iv, 0, o, 0, 16); Buffer.BlockCopy(ct, 0, o, 16, ct.Length); Buffer.BlockCopy(tag, 0, o, 16 + ct.Length, 32);
                WriteRaw(o);
            }
        }

        public void Dispose() { try { s.Dispose(); } catch { } }
    }
}
