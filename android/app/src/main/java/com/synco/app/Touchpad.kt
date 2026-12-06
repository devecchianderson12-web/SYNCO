package com.synco.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Touchpad con gestos:
 *  1 dedo mover · toque = clic · doble toque y arrastrar = arrastrar · mantener = clic derecho (modo un dedo)
 *  2 dedos: toque = clic derecho · deslizar = rueda (vertical y horizontal) · pellizcar = zoom (Ctrl + rueda)
 *  3 dedos: toque = clic del medio
 */
class Touchpad(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var lastX = 0f; private var lastY = 0f
    private var downTime = 0L; private var downX = 0f; private var downY = 0f
    private var maxPointers = 0; private var moved = false
    private var lastTapUp = 0L; private var dragging = false
    private var scrollAccY = 0f; private var scrollAccX = 0f
    private var pinchStart = 0f; private var pinchAcc = 0f
    private var accX = 0f; private var accY = 0f; private var lastSend = 0L
    private val slop = dp(8).toFloat()
    private var longPressFired = false
    private val longPress = Runnable {
        if (!moved && maxPointers == 1 && !Prefs.multiTouch) { longPressFired = true; click(true); context.vibrate() }
    }

    private fun click(right: Boolean, n: Int = 1) {
        val r = right xor Prefs.swapButtons
        Conn.send("mc", "b" to if (r) "r" else "l", "n" to n)
    }

    private fun flushMove(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && Prefs.limitSpeed && now - lastSend < 33) return
        val ix = accX.toInt(); val iy = accY.toInt()
        if (ix != 0 || iy != 0) { Conn.send("mm", "x" to ix, "y" to iy); accX -= ix; accY -= iy; lastSend = now }
    }

    private fun spread(e: MotionEvent): Float =
        if (e.pointerCount < 2) 0f else hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = e.x; lastY = e.y; downX = e.x; downY = e.y; downTime = System.currentTimeMillis()
                maxPointers = 1; moved = false; longPressFired = false
                scrollAccX = 0f; scrollAccY = 0f; pinchAcc = 0f
                // Doble toque y mantener: empieza a arrastrar.
                if (Prefs.tapToClick && downTime - lastTapUp < 250) { dragging = true; Conn.send("md", "b" to if (Prefs.swapButtons) "r" else "l") }
                postDelayed(longPress, 550)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, e.pointerCount)
                lastX = avgX(e); lastY = avgY(e); pinchStart = spread(e); pinchAcc = 0f
                removeCallbacks(longPress)
            }
            MotionEvent.ACTION_MOVE -> {
                val x = avgX(e); val y = avgY(e)
                val dx = x - lastX; val dy = y - lastY
                if (!moved && hypot(e.x - downX, e.y - downY) > slop) { moved = true; removeCallbacks(longPress) }
                if (e.pointerCount == 1 && maxPointers == 1) {
                    var k = Prefs.sensitivity
                    if (Prefs.acceleration) k *= (1f + minOf(2.5f, sqrt(dx * dx + dy * dy) / dp(12))) * 0.6f
                    accX += dx * k; accY += dy * k
                    flushMove(false)
                } else if (e.pointerCount == 2 && Prefs.multiTouch) {
                    val sp = spread(e)
                    if (Prefs.pinchZoom && abs(sp - pinchStart) > dp(40) && abs(sp - pinchStart) > hypot(x - downX, y - downY)) {
                        pinchAcc += (sp - pinchStart)
                        pinchStart = sp
                        if (abs(pinchAcc) > dp(30)) { Conn.send("kd", "k" to "CTRL"); Conn.send("ms", "y" to if (pinchAcc > 0) 120 else -120); Conn.send("ku", "k" to "CTRL"); pinchAcc = 0f }
                    } else {
                        val inv = if (Prefs.invertScroll) -1 else 1
                        scrollAccY += dy * Prefs.scrollSensitivity * 4f * inv
                        scrollAccX += dx * Prefs.scrollSensitivity * 4f * inv
                        if (abs(scrollAccY) >= 30) { Conn.send("ms", "y" to scrollAccY.toInt()); scrollAccY = 0f }
                        if (abs(scrollAccX) >= 60) { Conn.send("ms", "x" to -scrollAccX.toInt()); scrollAccX = 0f }
                    }
                }
                lastX = x; lastY = y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Recalcular el centro sin el dedo que se levantó para que no salte el cursor.
                lastX = avgX(e, e.actionIndex); lastY = avgY(e, e.actionIndex)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                flushMove(true)
                val quick = System.currentTimeMillis() - downTime < 220
                if (dragging) { Conn.send("mu", "b" to if (Prefs.swapButtons) "r" else "l"); dragging = false; lastTapUp = 0 }
                else if (!moved && quick && Prefs.tapToClick && !longPressFired) {
                    when {
                        maxPointers >= 3 -> Conn.send("mc", "b" to "m")
                        maxPointers == 2 && Prefs.multiTouch -> click(true)
                        else -> { click(false); lastTapUp = System.currentTimeMillis() }
                    }
                    context.vibrate()
                }
            }
        }
        return true
    }

    private fun avgX(e: MotionEvent, skip: Int = -1): Float {
        var s = 0f; var n = 0
        for (i in 0 until e.pointerCount) if (i != skip) { s += e.getX(i); n++ }
        return if (n == 0) e.x else s / n
    }

    private fun avgY(e: MotionEvent, skip: Int = -1): Float {
        var s = 0f; var n = 0
        for (i in 0 until e.pointerCount) if (i != skip) { s += e.getY(i); n++ }
        return if (n == 0) e.y else s / n
    }

    override fun onDraw(c: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        paint.style = Paint.Style.FILL; paint.color = Pal.surface
        c.drawRoundRect(rect, dp(24).toFloat(), dp(24).toFloat(), paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1).toFloat(); paint.color = Pal.line
        c.drawRoundRect(rect, dp(24).toFloat(), dp(24).toFloat(), paint)
        paint.style = Paint.Style.FILL; paint.color = Pal.muted; paint.textSize = dp(14).toFloat(); paint.textAlign = Paint.Align.CENTER
        val tips = if (Prefs.multiTouch) listOf(
            "Deslizá un dedo para mover el puntero.",
            "Tocá con un dedo para hacer clic.",
            "Tocá con dos dedos para clic derecho.",
            "Arrastrá con dos dedos para desplazar.",
            "Pellizcá para acercar o alejar.",
            "Doble toque y mové para arrastrar.",
            "Tocá con tres dedos para clic del medio.",
        ) else listOf("Tocá para hacer clic.", "Mantené apretado para clic derecho.")
        val lh = dp(26).toFloat()
        var y = height / 2f - lh * (tips.size - 1) / 2f
        for (t in tips) { c.drawText(t, width / 2f, y, paint); y += lh }
    }
}
