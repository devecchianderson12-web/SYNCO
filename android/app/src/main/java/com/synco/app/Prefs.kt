package com.synco.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Un equipo con el receptor SYNCO. */
data class Server(
    var id: String,
    var name: String,
    var host: String,
    var port: Int = 47921,
    var macs: List<String> = emptyList(),
    var wanHost: String = "",
    var secure: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("host", host).put("port", port)
        .put("macs", JSONArray(macs)).put("wan", wanHost).put("secure", secure)

    companion object {
        fun from(o: JSONObject) = Server(
            o.optString("id"), o.optString("name"), o.optString("host"), o.optInt("port", 47921),
            o.optJSONArray("macs")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optString("wan"), o.optBoolean("secure", false),
        )
    }
}

object Prefs {
    private lateinit var p: SharedPreferences
    fun init(ctx: Context) { p = ctx.getSharedPreferences("synco", Context.MODE_PRIVATE) }

    private fun b(k: String, d: Boolean) = p.getBoolean(k, d)
    private fun setB(k: String, v: Boolean) = p.edit().putBoolean(k, v).apply()
    private fun f(k: String, d: Float) = p.getFloat(k, d)
    private fun s(k: String, d: String) = p.getString(k, d) ?: d

    // --- Apariencia y comportamiento ---
    var theme: String get() = s("theme", "oscuro"); set(v) = p.edit().putString("theme", v).apply()
    var vibrate: Boolean get() = b("vibrate", true); set(v) = setB("vibrate", v)
    var keepScreenOn: Boolean get() = b("keepOn", true); set(v) = setB("keepOn", v)
    var volumeKeys: Boolean get() = b("volKeys", true); set(v) = setB("volKeys", v)
    var autoConnect: Boolean get() = b("autoConnect", true); set(v) = setB("autoConnect", v)
    var showDescriptions: Boolean get() = b("desc", true); set(v) = setB("desc", v)
    var quickActions: Boolean get() = b("quick", false); set(v) = setB("quick", v)
    var quickList: List<String>
        get() = s("quickList", "prev,play,next,voldown,volup").split(",").filter { it.isNotBlank() }
        set(v) = p.edit().putString("quickList", v.joinToString(",")).apply()

    // --- Mouse (las mismas opciones que se esperan de un buen touchpad) ---
    var multiTouch: Boolean get() = b("multiTouch", true); set(v) = setB("multiTouch", v)
    var invertScroll: Boolean get() = b("invScroll", false); set(v) = setB("invScroll", v)
    var swapButtons: Boolean get() = b("swap", false); set(v) = setB("swap", v)
    var limitSpeed: Boolean get() = b("limit", false); set(v) = setB("limit", v)
    var pinchZoom: Boolean get() = b("pinch", true); set(v) = setB("pinch", v)
    var acceleration: Boolean get() = b("accel", true); set(v) = setB("accel", v)
    var tapToClick: Boolean get() = b("tap", true); set(v) = setB("tap", v)
    var mouseButtons: Boolean get() = b("mbtn", true); set(v) = setB("mbtn", v)
    var sensitivity: Float get() = f("sens", 1.4f); set(v) = p.edit().putFloat("sens", v).apply()
    var scrollSensitivity: Float get() = f("ssens", 1.0f); set(v) = p.edit().putFloat("ssens", v).apply()

    // --- Pantalla remota ---
    var screenQuality: Int get() = p.getInt("sq", 55); set(v) = p.edit().putInt("sq", v).apply()
    var screenWidth: Int get() = p.getInt("sw", 1280); set(v) = p.edit().putInt("sw", v).apply()

    // --- Equipos ---
    var servers: MutableList<Server>
        get() {
            val a = try { JSONArray(s("servers", "[]")) } catch (_: Exception) { JSONArray() }
            return (0 until a.length()).map { Server.from(a.getJSONObject(it)) }.toMutableList()
        }
        set(v) = p.edit().putString("servers", JSONArray(v.map { it.toJson() }).toString()).apply()

    var lastServer: String get() = s("last", ""); set(v) = p.edit().putString("last", v).apply()

    fun upsert(sv: Server) {
        val l = servers
        val i = l.indexOfFirst { it.id == sv.id || (it.id.isEmpty() && it.host == sv.host) }
        if (i >= 0) {
            val old = l[i]
            if (sv.macs.isEmpty()) sv.macs = old.macs
            if (sv.wanHost.isEmpty()) sv.wanHost = old.wanHost
            l[i] = sv
        } else l.add(sv)
        servers = l
    }

    fun remove(id: String) { servers = servers.filter { it.id != id }.toMutableList(); forgetKey(id) }

    /** Clave derivada del PIN (se guarda para no pedir el PIN de nuevo). */
    fun keyFor(id: String, salt: String): String? = p.getString("key_${id}_$salt", null)
    fun saveKey(id: String, salt: String, k: String) = p.edit().putString("key_${id}_$salt", k).apply()
    fun forgetKey(id: String) {
        val e = p.edit(); p.all.keys.filter { it.startsWith("key_${id}_") }.forEach { e.remove(it) }; e.apply()
    }

    // --- Mandos: favoritos, ocultos, orden, recientes y personalizados ---
    var favorites: Set<String> get() = p.getStringSet("fav", setOf("basic", "media", "power", "screen", "magnifier"))!!.toSet()
        set(v) = p.edit().putStringSet("fav", v).apply()
    var hidden: Set<String> get() = p.getStringSet("hidden", emptySet())!!.toSet(); set(v) = p.edit().putStringSet("hidden", v).apply()
    var recent: List<String>
        get() = s("recent", "").split(",").filter { it.isNotBlank() }
        set(v) = p.edit().putString("recent", v.take(6).joinToString(",")).apply()

    fun touchRecent(id: String) { recent = listOf(id) + recent.filter { it != id } }

    var customRemotes: JSONArray
        get() = try { JSONArray(s("custom", "[]")) } catch (_: Exception) { JSONArray() }
        set(v) = p.edit().putString("custom", v.toString()).apply()
}
