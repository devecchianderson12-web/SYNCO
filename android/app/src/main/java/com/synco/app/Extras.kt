package com.synco.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.net.Uri
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** Muestra la pantalla de la PC con zoom (pellizcar) y desplazamiento; toques = clics. */
class ScreenView(ctx: Context) : View(ctx) {
    private var frame: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private var scale = 1f; private var panX = 0f; private var panY = 0f
    private val dst = RectF()
    var onTap: ((Float, Float, Boolean) -> Unit)? = null
    var onDrag: ((Float, Float, Int) -> Unit)? = null
    private var dragging = false

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val ns = (scale * d.scaleFactor).coerceIn(1f, 6f)
            panX = d.focusX - (d.focusX - panX) * ns / scale
            panY = d.focusY - (d.focusY - panY) * ns / scale
            scale = ns; clamp(); invalidate(); return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean { toFrac(e.x, e.y)?.let { onTap?.invoke(it.first, it.second, false) }; return true }
        override fun onLongPress(e: MotionEvent) { toFrac(e.x, e.y)?.let { onTap?.invoke(it.first, it.second, true) } }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (scale > 1.05f) { scale = 1f; panX = 0f; panY = 0f } else { scale = 2.5f; panX = e.x - (e.x) * 2.5f; panY = e.y - e.y * 2.5f }
            clamp(); invalidate(); return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e2.pointerCount > 1 || scale > 1.05f) { panX -= dx; panY -= dy; clamp(); invalidate() }
            return true
        }
    })

    fun setFrame(b: Bitmap) { frame?.recycle(); frame = b; invalidate() }

    /** true = la imagen se apoya arriba (deja espacio libre abajo para los botones). */
    var alignTop = false

    /** Zoom con los botones − / + alrededor del centro de la vista. */
    fun zoomBy(f: Float) {
        val ns = (scale * f).coerceIn(1f, 6f)
        val cx = width / 2f; val cy = height / 2f
        panX = cx - (cx - panX) * ns / scale
        panY = cy - (cy - panY) * ns / scale
        scale = ns
        if (scale <= 1.01f) { scale = 1f; panX = 0f; panY = 0f }
        clamp(); invalidate()
    }

    private fun base(): RectF {
        val f = frame ?: return RectF()
        val k = minOf(width / f.width.toFloat(), height / f.height.toFloat())
        val w = f.width * k; val h = f.height * k
        val top = if (alignTop) dp(56).toFloat().coerceAtMost((height - h).coerceAtLeast(0f)) else (height - h) / 2
        return RectF((width - w) / 2, top, (width + w) / 2, top + h)
    }

    private fun clamp() {
        val b = base()
        val w = b.width() * scale; val h = b.height() * scale
        panX = panX.coerceIn(minOf(0f, width - w - b.left * scale), maxOf(0f, -b.left * scale + (width - w).coerceAtLeast(0f)))
        panY = panY.coerceIn(minOf(0f, height - h - b.top * scale), maxOf(0f, -b.top * scale + (height - h).coerceAtLeast(0f)))
    }

    private fun current(): RectF {
        val b = base()
        return RectF(b.left * scale + panX, b.top * scale + panY, b.right * scale + panX, b.bottom * scale + panY)
    }

    private fun toFrac(x: Float, y: Float): Pair<Float, Float>? {
        val r = current(); if (r.width() <= 0) return null
        val fx = (x - r.left) / r.width(); val fy = (y - r.top) / r.height()
        return if (fx in 0f..1f && fy in 0f..1f) fx to fy else null
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        if (!scaler.isInProgress) gestures.onTouchEvent(e)
        return true
    }

    override fun onDraw(c: Canvas) {
        paint.color = Pal.surface
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), dp(20).toFloat(), dp(20).toFloat(), paint)
        val f = frame
        if (f == null) {
            paint.color = Pal.muted; paint.textSize = dp(15).toFloat(); paint.textAlign = Paint.Align.CENTER
            c.drawText(if (Conn.connected) "Cargando pantalla…" else "Conectate a la PC", width / 2f, height / 2f, paint)
            return
        }
        dst.set(current())
        c.save(); c.clipRect(0, 0, width, height)
        c.drawBitmap(f, null, dst, paint)
        c.restore()
    }
}

/** Atajos en la pantalla de inicio del celular. */
object Shortcuts {
    fun pinRemote(ctx: Context, r: Remote) {
        val sm = ctx.getSystemService(ShortcutManager::class.java)
        if (sm == null || !sm.isRequestPinShortcutSupported) { Toast.makeText(ctx, "El inicio de este celular no admite atajos", Toast.LENGTH_LONG).show(); return }
        val bmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Pal.accent; c.drawRoundRect(0f, 0f, 192f, 192f, 56f, 56f, p)
        p.color = Pal.onAccent; p.textSize = 96f; p.textAlign = Paint.Align.CENTER
        c.drawText(r.icon, 96f, 96f - (p.descent() + p.ascent()) / 2, p)
        val info = ShortcutInfo.Builder(ctx, "mando_${r.id}")
            .setShortLabel(r.name.take(20)).setLongLabel(r.name)
            .setIcon(Icon.createWithAdaptiveBitmap(bmp))
            .setIntent(Intent(Intent.ACTION_VIEW, Uri.parse(LinkActivity.remoteUri(r.id))).setPackage(ctx.packageName))
            .build()
        sm.requestPinShortcut(info, null)
    }
}

/** Editor de mandos personalizados (teclas, texto, programas, comandos, páginas, pedidos HTTP). */
object CustomEditor {
    private val types = listOf("keys" to "Combinación de teclas (ej. CTRL+SHIFT+ESC)", "text" to "Escribir texto",
        "run" to "Abrir programa o archivo", "cmd" to "Comando de consola", "url" to "Abrir página en la PC",
        "http" to "Pedido HTTP desde el celular (ej. GET http://…)")

    fun create(ctx: Context, done: () -> Unit) {
        val box = ctx.column()
        val name = ctx.input("Nombre del mando"); val icon = ctx.input("Ícono (un emoji, opcional)")
        box.add(name); box.add(icon, top = 8)
        ctx.dialog("Nuevo mando", box, "Crear", {
            val o = JSONObject().put("id", "c" + System.currentTimeMillis()).put("name", name.text.toString().ifBlank { "Mi mando" })
                .put("icon", icon.text.toString().ifBlank { "★" }).put("buttons", JSONArray())
            val a = Prefs.customRemotes; a.put(o); Prefs.customRemotes = a
            edit(ctx, o.getString("id"), done)
        })
    }

    fun delete(id: String) {
        val a = Prefs.customRemotes; val out = JSONArray()
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") != id) out.put(a.getJSONObject(i))
        Prefs.customRemotes = out
    }

    private fun find(id: String): Pair<JSONArray, JSONObject>? {
        val a = Prefs.customRemotes
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == id) return a to a.getJSONObject(i)
        return null
    }

    fun edit(ctx: Context, id: String, done: () -> Unit) {
        val (all, r) = find(id) ?: return
        val btns = r.optJSONArray("buttons") ?: JSONArray().also { r.put("buttons", it) }
        val box = ctx.column()
        box.add(ctx.label("Tocá un botón para quitarlo.", 13f, Pal.muted))
        for (i in 0 until btns.length()) {
            val b = btns.getJSONObject(i)
            box.add(ctx.button("${b.optString("label")}  ·  ${b.optString("value")}") {
                val nb = JSONArray(); for (k in 0 until btns.length()) if (k != i) nb.put(btns.getJSONObject(k))
                r.put("buttons", nb); Prefs.customRemotes = all; edit(ctx, id, done)
            }, top = 6)
        }
        ctx.dialog(r.optString("name"), box, "Agregar botón", {
            ctx.choose("Tipo de botón", types.map { it.second }) { t ->
                val f = ctx.column(); val lab = ctx.input("Texto del botón"); val v = ctx.input("Valor")
                f.add(lab); f.add(v, top = 8)
                ctx.dialog(types[t].second, f, "Guardar", {
                    btns.put(JSONObject().put("label", lab.text.toString().ifBlank { "Botón" }).put("type", types[t].first).put("value", v.text.toString()))
                    Prefs.customRemotes = all; edit(ctx, id, done)
                })
            }
        }, cancel = "Listo").setOnDismissListener { done() }
    }
}
