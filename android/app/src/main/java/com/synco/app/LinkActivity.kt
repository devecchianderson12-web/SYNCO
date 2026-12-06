package com.synco.app

import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Enlaces synco:// (atajos de inicio, etiquetas NFC, Tasker y otras automatizaciones) y "Compartir" → PC.
 *  synco://accion/<id>        acción rápida (play, next, lock…)
 *  synco://mando/<id>         abre un mando
 *  synco://orden?j=<json>     orden completa del protocolo
 */
class LinkActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Prefs.init(this)
        val i = intent
        if (i.action == Intent.ACTION_SEND) {
            val text = i.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
            if (text.isNotEmpty()) {
                val isUrl = text.startsWith("http://") || text.startsWith("https://")
                Actions.fire(this, if (isUrl) cmd("url", "u" to text) else cmd("txt", "s" to text))
                Toast.makeText(this, if (isUrl) "Abriendo en la PC…" else "Escribiendo en la PC…", Toast.LENGTH_SHORT).show()
            }
            finish(); return
        }
        val u = i.data
        if (u == null) { finish(); return }
        when (u.host) {
            "accion" -> Actions.byId(u.lastPathSegment.orEmpty())?.let { Actions.fire(this, it.cmd) }
            "mando" -> startActivity(Intent(this, RemoteActivity::class.java).putExtra("id", u.lastPathSegment))
            "orden" -> u.getQueryParameter("j")?.let { try { Actions.fire(this, JSONObject(it)) } catch (_: Exception) { } }
        }
        finish()
    }

    companion object {
        fun actionUri(id: String) = "synco://accion/$id"
        fun remoteUri(id: String) = "synco://mando/$id"
        fun orderUri(o: JSONObject) = "synco://orden?j=" + Uri.encode(o.toString())
    }
}

/** Busca versiones nuevas en GitHub; si hay, descarga e instala reemplazando la anterior. */
object Updater {
    private const val REPO = "devecchianderson12-web/SYNCO"
    private const val FILE = "SYNCO-actualizacion.apk"

    class Found(val tag: String, val url: String)

    fun check(): Found? = try {
        val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "SYNCO"); c.connectTimeout = 5000; c.readTimeout = 8000
        val o = JSONObject(c.inputStream.bufferedReader().readText())
        val tag = o.optString("tag_name")
        val n = Regex("(\\d+)$").find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val assets = o.optJSONArray("assets")
        var url: String? = null
        if (assets != null) for (k in 0 until assets.length()) {
            val a = assets.getJSONObject(k)
            if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
        }
        if (n > BuildConfig.VERSION_CODE && url != null) Found(tag, url) else null
    } catch (_: Exception) { null }

    fun install(ctx: Context, f: Found) {
        val dm = ctx.getSystemService(DownloadManager::class.java)
        File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FILE).delete()
        val req = DownloadManager.Request(Uri.parse(f.url))
            .setTitle("SYNCO ${f.tag}")
            .setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_DOWNLOADS, FILE)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        val id = dm.enqueue(req)
        Toast.makeText(ctx, "Descargando la versión nueva…", Toast.LENGTH_SHORT).show()
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return
                c.applicationContext.unregisterReceiver(this)
                val uri = dm.getUriForDownloadedFile(id) ?: return
                c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        ctx.applicationContext.registerReceiver(r, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_EXPORTED)
    }

    /** Borra el instalador descargado una vez actualizada la app (sin rastros). */
    fun cleanup(ctx: Context) {
        try { File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FILE).delete() } catch (_: Exception) { }
    }
}
