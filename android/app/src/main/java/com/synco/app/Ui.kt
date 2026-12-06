package com.synco.app

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Paleta propia: oscura o clara, siempre con celeste y texto oscuro encima para que se lea bien. */
object Pal {
    var dark = true
    val accent = Color.parseColor("#7DD3FC")
    val onAccent = Color.parseColor("#0B2A3A")
    val accentPressed = Color.parseColor("#5CC4F5")
    val danger = Color.parseColor("#F87171")
    val bg get() = if (dark) Color.parseColor("#0E1116") else Color.parseColor("#F3F7FA")
    val surface get() = if (dark) Color.parseColor("#171C24") else Color.parseColor("#FFFFFF")
    val surface2 get() = if (dark) Color.parseColor("#1F2630") else Color.parseColor("#E8EFF5")
    val line get() = if (dark) Color.parseColor("#263040") else Color.parseColor("#D5DEE7")
    val text get() = if (dark) Color.parseColor("#E6EDF3") else Color.parseColor("#0F1720")
    val muted get() = if (dark) Color.parseColor("#8B98A9") else Color.parseColor("#5B6B7C")

    fun apply(ctx: Context) {
        dark = when (Prefs.theme) {
            "claro" -> false
            "oscuro" -> true
            else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
    }
}

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()
fun View.dp(v: Number): Int = context.dp(v)

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(color); cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

fun Context.vibrate() {
    if (!Prefs.vibrate) return
    try {
        val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        v.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE))
    } catch (_: Exception) { }
}

fun Context.label(text: String, size: Float = 15f, color: Int = Pal.text, bold: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

/** Botón redondeado. primary = celeste con texto oscuro; si no, superficie con texto normal. */
fun Context.button(text: String, primary: Boolean = false, size: Float = 16f, onClick: (() -> Unit)? = null): TextView =
    TextView(this).apply {
        this.text = text; textSize = size; gravity = Gravity.CENTER
        setTextColor(if (primary) Pal.onAccent else Pal.text)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        val r = dp(18).toFloat()
        val base = rounded(if (primary) Pal.accent else Pal.surface2, r, if (primary) 0 else dp(1), Pal.line)
        background = RippleDrawable(ColorStateList.valueOf(if (primary) Pal.accentPressed else Pal.line), base, rounded(Color.WHITE, r))
        setPadding(dp(12), dp(12), dp(12), dp(12))
        minHeight = dp(52)
        isClickable = true; isFocusable = true
        if (onClick != null) setOnClickListener { context.vibrate(); onClick() }
    }

/** Tarjeta redondeada. */
fun Context.card(vertical: Boolean = true): LinearLayout = LinearLayout(this).apply {
    orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
    background = rounded(Pal.surface, dp(20).toFloat(), dp(1), Pal.line)
    setPadding(dp(16), dp(14), dp(16), dp(14))
}

fun Context.column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.row(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

fun Context.scroll(child: View): ScrollView = ScrollView(this).apply {
    isFillViewport = true; addView(child)
}

fun LinearLayout.add(v: View, w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
                     weight: Float = 0f, margin: Int = 0, top: Int = -1): View {
    val p = LinearLayout.LayoutParams(w, h, weight)
    val m = dp(margin); p.setMargins(m, if (top >= 0) dp(top) else m, m, m)
    addView(v, p); return v
}

fun Context.input(hint: String, value: String = "", number: Boolean = false): EditText = EditText(this).apply {
    this.hint = hint; setText(value); setTextColor(Pal.text); setHintTextColor(Pal.muted); textSize = 16f
    background = rounded(Pal.surface2, dp(14).toFloat(), dp(1), Pal.line)
    setPadding(dp(14), dp(12), dp(14), dp(12))
    inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
}

fun Context.dialog(title: String, content: View, ok: String = "Aceptar", onOk: (() -> Unit)? = null, cancel: String? = "Cancelar"): AlertDialog {
    val box = column().apply { setPadding(dp(20), dp(18), dp(20), dp(10)) }
    box.add(label(title, 19f, Pal.text, true))
    box.add(content, top = 12)
    val d = AlertDialog.Builder(this).setView(scroll(box)).create()
    val buttons = row().apply { gravity = Gravity.END }
    if (cancel != null) buttons.add(button(cancel) { d.dismiss() }, ViewGroup.LayoutParams.WRAP_CONTENT, margin = 4)
    buttons.add(button(ok, true) { onOk?.invoke(); d.dismiss() }, ViewGroup.LayoutParams.WRAP_CONTENT, margin = 4)
    box.add(buttons, top = 14)
    d.window?.setBackgroundDrawable(rounded(Pal.surface, dp(24).toFloat(), dp(1), Pal.line))
    d.show(); return d
}

fun Context.choose(title: String, items: List<String>, onPick: (Int) -> Unit) {
    val list = column()
    var d: AlertDialog? = null
    items.forEachIndexed { i, s -> list.add(button(s) { d?.dismiss(); onPick(i) }, top = 6) }
    d = dialog(title, list, ok = "Cerrar", cancel = null)
}

/** Botón que repite mientras se mantiene apretado (volumen, flechas, zoom). */
fun View.repeatWhileHeld(action: () -> Unit) {
    var running = false
    val r = object : Runnable { override fun run() { if (running) { action(); postDelayed(this, 120) } } }
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { v.isPressed = true; context.vibrate(); action(); running = true; postDelayed(r, 420) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; running = false; removeCallbacks(r) }
        }
        true
    }
}

fun Context.toolbar(title: String, onBack: (() -> Unit)?, vararg actions: Pair<String, () -> Unit>): LinearLayout {
    val bar = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(6)) }
    if (onBack != null) bar.add(button("‹", size = 22f) { onBack() }, dp(52), dp(52))
    val t = label(title, 22f, Pal.text, true).apply { setPadding(dp(12), 0, 0, 0); maxLines = 1 }
    bar.add(t, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    for ((glyph, act) in actions) bar.add(button(glyph, size = 18f) { act() }, dp(52), dp(52), margin = 3)
    return bar
}

fun FrameLayout.fill(v: View) = addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
