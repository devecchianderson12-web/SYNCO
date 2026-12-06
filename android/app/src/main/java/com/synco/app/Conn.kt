package com.synco.app

import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object Crypto {
    private val rnd = SecureRandom()
    fun rand(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { m.update(it) }; return m.doFinal()
    }
    fun master(pin: String, salt: ByteArray): ByteArray {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return f.generateSecret(PBEKeySpec(pin.toCharArray(), salt, 60000, 256)).encoded
    }
    fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)
    fun unb64(s: String): ByteArray = Base64.decode(s, Base64.DEFAULT)
}

/** Conexión única con la PC elegida. Todo lo que llega se reparte en el hilo principal. */
object Conn {
    enum class State { OFF, CONNECTING, NEED_PIN, ON }

    @Volatile var state = State.OFF; private set
    @Volatile var server: Server? = null; private set
    var info: JSONObject? = null; private set
    var lastError: String = ""; private set

    private val main = Handler(Looper.getMainLooper())
    private val stateListeners = mutableListOf<() -> Unit>()
    private val msgListeners = mutableListOf<(JSONObject) -> Unit>()
    private var socket: Socket? = null
    private var queue = LinkedBlockingQueue<String>()
    private var gen = 0
    private var wanted = false
    private var pendingPin: String? = null

    private var enc: ByteArray? = null
    private var mac: ByteArray? = null
    private var tx = 0L
    private var rx = 0L

    fun onState(l: () -> Unit) { stateListeners += l }
    fun offState(l: () -> Unit) { stateListeners -= l }
    fun onMessage(l: (JSONObject) -> Unit) { msgListeners += l }
    fun offMessage(l: (JSONObject) -> Unit) { msgListeners -= l }

    private fun setState(s: State, err: String = "") {
        state = s; if (err.isNotEmpty()) lastError = err
        main.post { stateListeners.toList().forEach { it() } }
    }

    val connected get() = state == State.ON

    fun connect(sv: Server, pin: String? = null) {
        disconnect(keepWanted = true)
        wanted = true; server = sv; pendingPin = pin
        Prefs.lastServer = sv.id.ifEmpty { sv.host }
        val my = ++gen
        setState(State.CONNECTING)
        Thread({ run(sv, my) }, "conexion").start()
    }

    /** Reconecta al último equipo usado (si existe). */
    fun connectLast(): Boolean {
        if (state == State.ON || state == State.CONNECTING) return true
        val l = Prefs.servers
        val sv = l.firstOrNull { it.id == Prefs.lastServer || it.host == Prefs.lastServer } ?: l.firstOrNull() ?: return false
        connect(sv); return true
    }

    private var lastFind = 0L

    /**
     * Busca la PC en la red y se conecta sola: sin PIN ni configuración.
     * Si la PC conocida cambió de IP, la vuelve a encontrar por su id.
     */
    fun autoFind(force: Boolean = false) {
        if (state == State.ON) return
        val now = System.currentTimeMillis()
        if (!force && now - lastFind < 8000) return
        lastFind = now
        Thread({
            val found = Discovery.search()
            main.post {
                if (state == State.ON || found.isEmpty()) return@post
                val saved = Prefs.servers
                val last = Prefs.lastServer
                val pick = found.firstOrNull { it.id == last || it.host == last }
                    ?: found.firstOrNull { f -> saved.any { it.id == f.id } }
                    ?: if (saved.none { s -> found.any { it.id == s.id } }) found.first() else null
                if (pick != null && (state == State.OFF || server?.host != pick.host)) connect(pick)
            }
        }, "busqueda").start()
    }

    fun disconnect(keepWanted: Boolean = false) {
        if (!keepWanted) wanted = false
        gen++
        try { socket?.close() } catch (_: Exception) { }
        socket = null; enc = null; mac = null
        queue.clear()
        if (state != State.OFF && !keepWanted) setState(State.OFF)
    }

    fun send(o: JSONObject) { if (state == State.ON) queue.offer(o.toString()) }
    fun send(action: String, vararg kv: Pair<String, Any?>) {
        val o = JSONObject().put("a", action); kv.forEach { (k, v) -> o.put(k, v) }; send(o)
    }

    /** Espera (máx. timeoutMs) a estar conectado; para widgets, NFC y atajos. Llamar fuera del hilo principal. */
    fun ensure(timeoutMs: Long = 6000): Boolean {
        if (state == State.ON) return true
        main.post { connectLast() }
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (state == State.ON) return true
            if (state == State.NEED_PIN) return false
            Thread.sleep(50)
        }
        return state == State.ON
    }

    private fun counter(n: Long, dir: Byte): ByteArray {
        val c = ByteArray(9); for (i in 0..7) c[i] = (n shr (56 - 8 * i)).toByte(); c[8] = dir; return c
    }

    private fun readFrame(inp: DataInputStream): String {
        val len = inp.readInt()
        if (len < 0 || len > 16 * 1024 * 1024) throw IllegalStateException("Mensaje inválido")
        val b = ByteArray(len); inp.readFully(b)
        val e = enc ?: return String(b, Charsets.UTF_8)
        val iv = b.copyOfRange(0, 16); val ct = b.copyOfRange(16, b.size - 32); val tag = b.copyOfRange(b.size - 32, b.size)
        if (!MessageDigest.isEqual(tag, Crypto.hmac(mac!!, counter(rx, 1), iv, ct))) throw SecurityException("Firma inválida")
        rx++
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(e, "AES"), IvParameterSpec(iv))
        return String(c.doFinal(ct), Charsets.UTF_8)
    }

    private fun writeFrame(out: DataOutputStream, text: String) {
        val p = text.toByteArray(Charsets.UTF_8)
        val e = enc
        val data = if (e == null) p else {
            val iv = Crypto.rand(16)
            val c = Cipher.getInstance("AES/CBC/PKCS5Padding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(e, "AES"), IvParameterSpec(iv))
            val ct = c.doFinal(p)
            val tag = Crypto.hmac(mac!!, counter(tx, 0), iv, ct); tx++
            iv + ct + tag
        }
        out.writeInt(data.size); out.write(data); out.flush()
    }

    private fun run(sv: Server, my: Int) {
        try {
            val s = Socket(); s.tcpNoDelay = true
            s.connect(InetSocketAddress(sv.host, sv.port), 3500)
            socket = s
            val inp = DataInputStream(s.getInputStream().buffered())
            val out = DataOutputStream(s.getOutputStream().buffered())
            enc = null; mac = null; tx = 0; rx = 0
            val hello = JSONObject(readFrame(inp))
            sv.name = hello.optString("name", sv.name); sv.id = hello.optString("id", sv.id)
            sv.secure = hello.optBoolean("auth")
            if (sv.secure) {
                val salt = hello.getString("salt")
                var masterB64 = Prefs.keyFor(sv.id, salt)
                val pin = pendingPin
                if (pin != null) { masterB64 = Crypto.b64(Crypto.master(pin, Crypto.unb64(salt))) }
                if (masterB64 == null) { s.close(); if (my == gen) setState(State.NEED_PIN, "Escribí el PIN que muestra la PC"); return }
                val master = Crypto.unb64(masterB64)
                val sn = Crypto.unb64(hello.getString("nonce")); val cn = Crypto.rand(16)
                val e = Crypto.hmac(master, "enc".toByteArray(), sn, cn)
                val m = Crypto.hmac(master, "mac".toByteArray(), sn, cn)
                writeFrame(out, JSONObject().put("nonce", Crypto.b64(cn)).put("proof", Crypto.b64(Crypto.hmac(m, "cliente".toByteArray()))).toString())
                enc = e; mac = m
                val first = try { readFrame(inp) } catch (ex: SecurityException) { "{\"t\":\"denied\"}" }
                val fo = JSONObject(first)
                if (fo.optString("t") == "denied") {
                    Prefs.forgetKey(sv.id); s.close()
                    if (my == gen) setState(State.NEED_PIN, if (fo.optBoolean("locked")) "Demasiados intentos: esperá 5 minutos" else "PIN incorrecto")
                    return
                }
                Prefs.saveKey(sv.id, salt, masterB64)
                handle(fo, sv)
            } else {
                handle(JSONObject(readFrame(inp)), sv)
            }
            pendingPin = null
            Prefs.upsert(sv)
            if (my != gen) { s.close(); return }
            queue = LinkedBlockingQueue()
            val q = queue
            setState(State.ON)
            val writer = Thread({
                try {
                    while (my == gen) {
                        val m = q.poll(25, TimeUnit.SECONDS) ?: "{\"a\":\"ping\"}"
                        writeFrame(out, m)
                    }
                } catch (_: Exception) { try { s.close() } catch (_: Exception) { } }
            }, "envio")
            writer.start()
            while (my == gen) {
                val o = JSONObject(readFrame(inp))
                main.post { msgListeners.toList().forEach { it(o) } }
            }
        } catch (e: Exception) {
            if (my != gen) return
            setState(State.OFF, "No se pudo conectar con ${sv.name.ifEmpty { sv.host }}")
            // Reintento suave mientras la app lo necesite.
            if (wanted) {
                main.post { autoFind() }
                main.postDelayed({ if (my == gen && wanted && state == State.OFF) connect(sv) }, 2500)
            }
        }
    }

    private fun handle(o: JSONObject, sv: Server) {
        if (o.optString("t") == "info") {
            info = o
            o.optJSONArray("mac")?.let { a -> val l = (0 until a.length()).map { a.getString(it) }; if (l.isNotEmpty()) sv.macs = l }
        }
    }
}

/** Búsqueda de receptores en la misma red (difusión UDP). */
object Discovery {
    fun search(timeoutMs: Int = 1600): List<Server> {
        val found = LinkedHashMap<String, Server>()
        try {
            DatagramSocket().use { sock ->
                sock.broadcast = true; sock.soTimeout = 300
                val msg = "SYNCO?".toByteArray()
                val targets = mutableSetOf(InetAddress.getByName("255.255.255.255"))
                try {
                    for (ni in NetworkInterface.getNetworkInterfaces()) {
                        if (!ni.isUp || ni.isLoopback) continue
                        for (ia in ni.interfaceAddresses) ia.broadcast?.let { targets += it }
                    }
                } catch (_: Exception) { }
                val end = System.currentTimeMillis() + timeoutMs
                var nextSend = 0L
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < end) {
                    if (System.currentTimeMillis() >= nextSend) {
                        for (t in targets) try { sock.send(DatagramPacket(msg, msg.size, t, 47920)) } catch (_: Exception) { }
                        nextSend = System.currentTimeMillis() + 500
                    }
                    try {
                        val p = DatagramPacket(buf, buf.size); sock.receive(p)
                        val o = JSONObject(String(p.data, 0, p.length, Charsets.UTF_8))
                        if (o.optString("t") != "synco") continue
                        val id = o.optString("id")
                        val macs = o.optJSONArray("mac")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
                        val host = p.address.hostAddress ?: continue
                        // Preferir la dirección de la red común (no adaptadores virtuales).
                        if (!found.containsKey(id) || host.startsWith("192.168.") || host.startsWith("10."))
                            found[id] = Server(id, o.optString("name"), host, o.optInt("port", 47921), macs, "", o.optBoolean("secure", false))
                    } catch (_: java.net.SocketTimeoutException) { }
                }
            }
        } catch (_: Exception) { }
        return found.values.toList()
    }
}

/** Encender la PC a distancia (Wake on LAN / Wake on WAN). */
object Wol {
    fun wake(sv: Server): Boolean {
        if (sv.macs.isEmpty()) return false
        var ok = false
        for (m in sv.macs) {
            val mac = m.split(":", "-").mapNotNull { it.toIntOrNull(16)?.toByte() }
            if (mac.size != 6) continue
            val pkt = ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { mac[it % 6] }
            try {
                DatagramSocket().use { s ->
                    s.broadcast = true
                    for (port in intArrayOf(9, 7)) {
                        s.send(DatagramPacket(pkt, pkt.size, InetAddress.getByName("255.255.255.255"), port))
                        if (sv.host.isNotEmpty()) {
                            val parts = sv.host.split(".")
                            if (parts.size == 4) s.send(DatagramPacket(pkt, pkt.size, InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255"), port))
                        }
                        if (sv.wanHost.isNotEmpty()) s.send(DatagramPacket(pkt, pkt.size, InetAddress.getByName(sv.wanHost), port))
                    }
                }
                ok = true
            } catch (_: Exception) { }
        }
        return ok
    }
}

fun jarr(vararg s: String) = JSONArray(s.toList())
