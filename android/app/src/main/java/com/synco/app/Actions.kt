package com.synco.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Acciones cortas reutilizadas por widget, notificación, voz, NFC, atajos y automatizaciones. */
object Actions {
    class A(val id: String, val glyph: String, val name: String, val cmd: JSONObject)

    val list = listOf(
        A("play", "⏯", "Reproducir / pausa", key("MEDIA_PLAY_PAUSE")),
        A("next", "⏭", "Siguiente", key("MEDIA_NEXT")),
        A("prev", "⏮", "Anterior", key("MEDIA_PREV")),
        A("stop", "⏹", "Detener", key("MEDIA_STOP")),
        A("volup", "🔊", "Subir volumen", key("VOLUME_UP")),
        A("voldown", "🔉", "Bajar volumen", key("VOLUME_DOWN")),
        A("mute", "🔇", "Silenciar", key("VOLUME_MUTE")),
        A("lock", "🔒", "Bloquear PC", cmd("pwr", "op" to "lock")),
        A("monoff", "🖵", "Apagar pantalla", cmd("pwr", "op" to "monoff")),
        A("sleep", "🌙", "Suspender", cmd("pwr", "op" to "sleep")),
        A("shutdown", "⏻", "Apagar PC", cmd("pwr", "op" to "shutdown")),
        A("desktop", "🪟", "Mostrar escritorio", combo("WIN+D")),
        A("fullscreen", "⛶", "Pantalla completa", combo("F11")),
        A("space", "␣", "Espacio", combo("SPACE")),
    )

    fun byId(id: String) = list.firstOrNull { it.id == id }

    /** Manda una orden en segundo plano, conectando si hace falta. */
    fun fire(ctx: Context, o: JSONObject, done: (() -> Unit)? = null) {
        Thread {
            try { if (Conn.ensure()) Conn.send(o) } finally { done?.invoke() }
        }.start()
    }

    fun http(spec: String) {
        // spec: "GET https://…" o "POST https://… cuerpo"
        Thread {
            try {
                val method = spec.substringBefore(" ").uppercase().takeIf { it in setOf("GET", "POST", "PUT", "DELETE") } ?: "GET"
                val rest = if (spec.contains(" ")) spec.substringAfter(" ") else spec
                val url = rest.substringBefore(" "); val body = rest.substringAfter(" ", "")
                val c = URL(url).openConnection() as HttpURLConnection
                c.requestMethod = method; c.connectTimeout = 4000; c.readTimeout = 6000
                if (body.isNotEmpty()) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
                c.responseCode; c.disconnect()
            } catch (_: Exception) { }
        }.start()
    }
}

/** Botones de la notificación y del widget. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        Prefs.init(ctx)
        val a = Actions.byId(i.getStringExtra("id") ?: return) ?: return
        val pr = goAsync()
        Actions.fire(ctx, a.cmd) { pr.finish() }
    }
}

/** Para Tasker y otras automatizaciones: intent com.synco.app.ORDEN con extra "orden" (JSON) o "accion" (id). */
class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        Prefs.init(ctx)
        val o = i.getStringExtra("orden")?.let { try { JSONObject(it) } catch (_: Exception) { null } }
            ?: i.getStringExtra("accion")?.let { Actions.byId(it)?.cmd } ?: return
        val pr = goAsync()
        Actions.fire(ctx, o) { pr.finish() }
    }
}

object QuickActions {
    const val CHANNEL = "rapidas"
    private const val ID = 7

    fun pending(ctx: Context, id: String, req: Int): PendingIntent =
        PendingIntent.getBroadcast(ctx, req, Intent(ctx, ActionReceiver::class.java).putExtra("id", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun refresh(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!Prefs.quickActions) { nm.cancel(ID); return }
        val rv = RemoteViews(ctx.packageName, R.layout.notif_actions)
        val ids = intArrayOf(R.id.q0, R.id.q1, R.id.q2, R.id.q3, R.id.q4)
        val chosen = Prefs.quickList.mapNotNull { Actions.byId(it) }.take(5)
        ids.forEachIndexed { i, v ->
            val a = chosen.getOrNull(i)
            if (a == null) rv.setViewVisibility(v, android.view.View.GONE)
            else { rv.setViewVisibility(v, android.view.View.VISIBLE); rv.setTextViewText(v, a.glyph); rv.setOnClickPendingIntent(v, pending(ctx, a.id, 100 + i)) }
        }
        val open = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("SYNCO")
            .setContentText(if (Conn.connected) "Conectado a ${Conn.server?.name}" else "Tocá un botón para conectar")
            .setCustomContentView(rv).setStyle(Notification.DecoratedCustomViewStyle())
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .build()
        try { nm.notify(ID, n) } catch (_: SecurityException) { }
    }
}

class MediaWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, m: AppWidgetManager, ids: IntArray) { Prefs.init(ctx); update(ctx, m, ids) }

    companion object {
        fun update(ctx: Context, m: AppWidgetManager, ids: IntArray) {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_media)
            rv.setTextViewText(R.id.w_title, if (Conn.connected) "SYNCO · ${Conn.server?.name}" else "SYNCO")
            listOf(R.id.w_prev to "prev", R.id.w_play to "play", R.id.w_next to "next",
                R.id.w_down to "voldown", R.id.w_mute to "mute", R.id.w_up to "volup").forEachIndexed { i, (v, id) ->
                rv.setOnClickPendingIntent(v, QuickActions.pending(ctx, id, 200 + i))
            }
            rv.setOnClickPendingIntent(R.id.w_title, PendingIntent.getActivity(ctx, 2, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            m.updateAppWidget(ids, rv)
        }

        fun refreshAll(ctx: Context) {
            val m = AppWidgetManager.getInstance(ctx)
            update(ctx, m, m.getAppWidgetIds(ComponentName(ctx, MediaWidget::class.java)))
        }
    }
}
