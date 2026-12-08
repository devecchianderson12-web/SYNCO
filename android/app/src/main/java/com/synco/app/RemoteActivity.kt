package com.synco.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

class RemoteActivity : Activity() {
    private lateinit var remote: Remote
    private lateinit var body: FrameLayout
    private lateinit var banner: TextView
    private lateinit var typer: EditText
    private val msgL: (JSONObject) -> Unit = { onMsg(it) }
    private val stateL: () -> Unit = { paintStatus() }
    private var onMessage: ((JSONObject) -> Unit)? = null
    private var onLeave: (() -> Unit)? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Prefs.init(this); Pal.apply(this)
        window.statusBarColor = Pal.bg; window.navigationBarColor = Pal.bg
        if (!Pal.dark) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (Prefs.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getStringExtra("id") ?: "basic"
        if (id == "nfc") { nfcWriter(); return }
        remote = Remotes.byId(id) ?: Remotes.all.first()
        window.statusBarColor = Pal.surface; window.navigationBarColor = Pal.surface
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val root = column().apply { setBackgroundColor(Pal.bg) }
        root.add(appBar("☰", { openMenuDrawer() }, remote.name, listOf("⧉" to { switchRemote() }, "⋮" to { menu() })))
        banner = connBanner { Conn.server?.let { Conn.connect(it) } ?: Conn.autoFind(force = true) }
        root.add(banner)
        body = FrameLayout(this)
        root.add(body, h = 0, weight = 1f)
        // Barra inferior: teclado, mouse, multimedia, pantalla y voz, siempre a mano.
        typer = typingField({ k -> Conn.send("k", "k" to k) }, { false })
        val bottom = FrameLayout(this)
        bottom.addView(typer, FrameLayout.LayoutParams(1, 1))
        bottom.addView(bottomBar(listOf(
            Triple("⌨", false) { toggleKeyboard() },
            Triple("🖱", remote.id == "basic") { go("basic") },
            Triple("🎵", remote.id == "media") { go("media") },
            Triple("🖥", remote.id == "screen") { go("screen") },
            Triple("🎙", false) { startVoice() },
        )), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.add(bottom)
        setSafeContent(root)
        Conn.onMessage(msgL); Conn.onState(stateL)
        if (!Conn.connected && Conn.state != Conn.State.CONNECTING) Conn.connectLast()
        paintStatus()
        body.fill(build())
    }

    override fun onDestroy() {
        Conn.offMessage(msgL); Conn.offState(stateL); onLeave?.invoke()
        super.onDestroy()
    }

    override fun onPause() { super.onPause(); stopNfc() }

    private fun paintStatus() {
        if (!::banner.isInitialized) return
        banner.paintConn()
        if (Conn.state == Conn.State.OFF) Conn.autoFind()
    }

    /** Abre otro mando sin apilar pantallas. */
    private fun go(id: String) {
        if (id == remote.id) return
        startActivity(Intent(this, RemoteActivity::class.java).putExtra("id", id))
        overridePendingTransition(0, 0); finish()
    }

    private fun openMenuDrawer() {
        startActivity(Intent(this, MainActivity::class.java).putExtra("drawer", true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    /** Cambio rápido entre los mandos de la lista. */
    private fun switchRemote() {
        val all = Remotes.all + Remotes.custom()
        val l = Prefs.selected.mapNotNull { id -> all.firstOrNull { it.id == id } }
        if (l.isEmpty()) return
        choose("Cambiar de mando", l.map { (if (it.id == remote.id) "◉  " else "${it.icon}  ") + it.name }) { i -> go(l[i].id) }
    }

    private fun toggleKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (typer.hasFocus()) { typer.clearFocus(); imm.hideSoftInputFromWindow(typer.windowToken, 0) }
        else { typer.requestFocus(); imm.showSoftInput(typer, InputMethodManager.SHOW_IMPLICIT) }
    }

    @Deprecated("Uso simple de resultados")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        handleVoice(req, res, data)
    }

    private fun onMsg(o: JSONObject) {
        onMessage?.invoke(o)
        if (o.optString("t") == "error") Toast.makeText(this, o.optString("msg"), Toast.LENGTH_SHORT).show()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (Prefs.volumeKeys && (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP || e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) && Conn.connected) {
            if (e.action == KeyEvent.ACTION_DOWN) Conn.send("k", "k" to if (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP) "VOLUME_UP" else "VOLUME_DOWN")
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun menu() {
        val opts = mutableListOf("Reconectar", if (Prefs.isSelected(remote.id)) "Quitar de Mandos" else "Agregar a Mandos",
            "Crear atajo en el inicio", "Escribir en etiqueta NFC")
        if (remote.kind == Kind.SCREEN) opts.add(0, "Calidad de imagen")
        choose(remote.name, opts) { i ->
            when (opts[i]) {
                "Reconectar" -> Conn.server?.let { Conn.connect(it) } ?: Conn.autoFind(force = true)
                "Agregar a Mandos", "Quitar de Mandos" -> Prefs.toggleSelected(remote.id)
                "Calidad de imagen" -> choose("Calidad", listOf("Rápida (baja)", "Normal", "Alta", "Máxima")) { q ->
                    Prefs.screenQuality = intArrayOf(35, 55, 75, 90)[q]; Prefs.screenWidth = intArrayOf(960, 1280, 1600, 1920)[q]
                }
                "Crear atajo en el inicio" -> Shortcuts.pinRemote(this, remote)
                "Escribir en etiqueta NFC" -> startNfc(LinkActivity.remoteUri(remote.id))
            }
        }
    }

    private fun send(o: JSONObject?) { if (o != null) Conn.send(o) }

    private fun build(): View = when (remote.kind) {
        Kind.MEDIA -> mediaPanel()
        Kind.TOUCHPAD -> touchpadPanel()
        Kind.KEYBOARD -> keyboardPanel(true)
        Kind.SCREEN -> screenPanel()
        Kind.FILES -> filesPanel()
        Kind.TASKS -> tasksPanel()
        Kind.VOLUME -> volumePanel()
        Kind.PERF -> perfPanel()
        Kind.TEXT -> textPanel()
        Kind.CLIPBOARD -> clipboardPanel()
        Kind.RUN -> runPanel()
        Kind.CUSTOM_RUN -> commandPanel()
        Kind.POWER -> powerPanel()
        Kind.GRID, Kind.CUSTOM -> if (remote.id in Remotes.tiled) tilePanel(remote.rows) else gridPanel(remote.rows)
    }

    // ---------- Mosaicos que llenan la pantalla (multimedia, lupa, energía) ----------
    private fun tileButton(text: String, kind: Int = 0): TextView = TextView(this).apply {
        gravity = Gravity.CENTER
        setTileText(text)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        val bg = when (kind) { 1 -> Pal.accent; 2 -> Pal.danger; else -> Pal.surface2 }
        setTextColor(when (kind) { 1 -> Pal.onAccent; 2 -> android.graphics.Color.parseColor("#2A0707"); else -> Pal.text })
        val r = dp(18).toFloat()
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(if (kind == 0) Pal.line else Pal.accentPressed),
            rounded(bg, r), rounded(android.graphics.Color.WHITE, r))
        isClickable = true; isFocusable = true
    }

    /** Texto del mosaico: la primera línea (ícono) más grande que el texto de abajo. */
    private fun TextView.setTileText(text: String) {
        textSize = if (text.length <= 2) 30f else 16f
        val nl = text.indexOf('\n')
        this.text = if (nl > 0) android.text.SpannableString(text).apply {
            setSpan(android.text.style.RelativeSizeSpan(2f), 0, nl, 0)
        } else text
    }

    private fun tileGrid(rows: List<List<View>>): View {
        val col = column().apply { setPadding(dp(6), dp(6), dp(6), dp(6)) }
        for (r in rows) {
            val line = row()
            r.forEach { line.add(it, 0, ViewGroup.LayoutParams.MATCH_PARENT, 1f, margin = 3) }
            col.add(line, h = 0, weight = 1f)
        }
        return col
    }

    private fun tilePanel(rows: List<Row>): View = tileGrid(rows.filter { it.title == null }.map { r ->
        r.buttons.map { bt ->
            val v = tileButton(bt.label, if (bt.primary) 1 else 0)
            if (bt.cmd == null) v.isClickable = false
            else if (bt.repeat) v.repeatWhileHeld { send(bt.cmd) }
            else v.setOnClickListener { vibrate(); send(bt.cmd) }
            v
        }
    })

    // ---------- Cuadrícula de botones ----------
    private fun gridPanel(rows: List<Row>): View {
        val col = column().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        if (remote.id == "pixel") {
            val out = label("Mové el puntero y tocá el botón", 18f, Pal.text, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(16)) }
            col.add(out)
            onMessage = { o -> if (o.optString("t") == "pixel") { out.text = "${o.optString("hex")}   (R${o.optInt("r")} G${o.optInt("g")} B${o.optInt("b")})"; out.setTextColor(android.graphics.Color.parseColor(o.optString("hex"))) } }
        }
        for (r in rows) {
            if (r.title != null) { col.add(label(r.title, 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 14); continue }
            val line = row()
            for (bt in r.buttons) {
                if (bt.label.isEmpty()) { line.add(View(this), 0, dp(64), bt.span.toFloat(), margin = 4); continue }
                val v = button(bt.label, bt.primary, size = if (bt.label.length <= 2) 22f else 15f)
                when {
                    bt.holdKey != null -> v.setOnTouchListener { vv, e ->
                        when (e.actionMasked) {
                            MotionEvent.ACTION_DOWN -> { vv.isPressed = true; vibrate(); Conn.send("kd", "k" to bt.holdKey) }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { vv.isPressed = false; Conn.send("ku", "k" to bt.holdKey) }
                        }
                        true
                    }
                    bt.local != null -> v.setOnClickListener { vibrate(); if (bt.local.startsWith("http:")) Actions.http(bt.local.removePrefix("http:")) }
                    bt.repeat -> v.repeatWhileHeld { send(bt.cmd) }
                    else -> v.setOnClickListener { vibrate(); send(bt.cmd) }
                }
                line.add(v, 0, dp(64), bt.span.toFloat(), margin = 4)
            }
            col.add(line)
        }
        if (remote.kind == Kind.CUSTOM) col.add(button("Editar este mando") { CustomEditor.edit(this, remote.id) { recreate() } }, top = 16)
        return scroll(col)
    }

    // ---------- Mouse y teclado ----------
    private fun touchpadPanel(): View {
        val col = column().apply { setPadding(dp(12), dp(4), dp(12), dp(12)) }
        val pad = Touchpad(this)
        col.add(pad, h = 0, weight = 1f)
        if (Prefs.mouseButtons) {
            val btns = row()
            val l = button("Izquierdo"); val m = button("Medio", size = 13f); val r = button("Derecho")
            fun hold(v: View, which: String) = v.setOnTouchListener { vv, e ->
                val w = if (Prefs.swapButtons && which != "m") (if (which == "l") "r" else "l") else which
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { vv.isPressed = true; vibrate(); Conn.send("md", "b" to w) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { vv.isPressed = false; Conn.send("mu", "b" to w) }
                }
                true
            }
            hold(l, "l"); hold(m, "m"); hold(r, "r")
            btns.add(l, 0, dp(60), 2f, margin = 4); btns.add(m, 0, dp(60), 1f, margin = 4); btns.add(r, 0, dp(60), 2f, margin = 4)
            col.add(btns, top = 6)
        }
        return col
    }

    /** Teclado: campo invisible que recibe lo que se escribe + fila de modificadores (teclado extendido). */
    private fun keyboardPanel(standalone: Boolean): View {
        val col = column().apply { if (standalone) setPadding(dp(12), dp(6), dp(12), dp(12)) }
        val mods = linkedMapOf("CTRL" to false, "ALT" to false, "SHIFT" to false, "WIN" to false)
        val modViews = mutableMapOf<String, TextView>()
        fun paintMod(k: String) {
            val on = mods[k] == true; val v = modViews[k] ?: return
            v.background = rounded(if (on) Pal.accent else Pal.surface2, dp(18).toFloat(), if (on) 0 else dp(1), Pal.line)
            v.setTextColor(if (on) Pal.onAccent else Pal.text)
        }
        fun anyMod() = mods.values.any { it }
        fun sendKey(k: String) {
            if (anyMod()) {
                val keys = mods.filter { it.value }.keys.toMutableList(); keys += k
                Conn.send(combo(keys.joinToString("+")))
                mods.keys.forEach { mods[it] = false; paintMod(it) }
            } else Conn.send("k", "k" to k)
        }
        val field = typingField({ k -> sendKey(k) }, { anyMod() }).apply {
            setTextColor(Pal.text); setHintTextColor(Pal.muted); hint = "Tocá ⌨ y escribí: va directo a la PC"; textSize = 15f
            background = rounded(Pal.surface2, dp(16).toFloat(), dp(1), Pal.line); setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val top = row().apply { gravity = Gravity.CENTER_VERTICAL }
        top.add(field, 0, dp(52), 1f, margin = 4)
        top.add(button("⌨", true, 20f) {
            field.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }, dp(56), dp(52), margin = 4)
        col.add(top)
        val modRow = row()
        for (k in mods.keys) {
            val v = button(if (k == "WIN") "Win" else k.lowercase().replaceFirstChar { it.uppercase() }, size = 14f) { mods[k] = !(mods[k] ?: false); paintMod(k) }
            modViews[k] = v; modRow.add(v, 0, dp(48), 1f, margin = 3)
        }
        col.add(modRow)
        val keys1 = row()
        listOf("Esc" to "ESC", "Tab" to "TAB", "⇱" to "HOME", "⇲" to "END", "Supr" to "DELETE", "⌫" to "BACK", "↵" to "ENTER").forEach { (t, k) ->
            val v = button(t, size = 14f); v.repeatWhileHeld { sendKey(k) }; keys1.add(v, 0, dp(48), 1f, margin = 3)
        }
        col.add(keys1)
        val keys2 = row()
        listOf("F" to "", "◀" to "LEFT", "▲" to "UP", "▼" to "DOWN", "▶" to "RIGHT", "⇞" to "PGUP", "⇟" to "PGDN").forEach { (t, k) ->
            val v = button(t, size = 14f)
            if (k.isEmpty()) v.setOnClickListener {
                choose("Teclas de función", (1..12).map { "F$it" }) { i -> sendKey("F${i + 1}") }
            } else v.repeatWhileHeld { sendKey(k) }
            keys2.add(v, 0, dp(48), 1f, margin = 3)
        }
        col.add(keys2)
        if (standalone) {
            col.add(label("Atajos", 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 12)
            listOf(listOf("Copiar" to "CTRL+C", "Pegar" to "CTRL+V", "Cortar" to "CTRL+X"),
                listOf("Deshacer" to "CTRL+Z", "Rehacer" to "CTRL+Y", "Todo" to "CTRL+A"),
                listOf("Guardar" to "CTRL+S", "Buscar" to "CTRL+F", "Alt+Tab" to "ALT+TAB"),
                listOf("Ctrl+Alt+Supr" to "CTRL+ALT+DELETE", "Alt+F4" to "ALT+F4", "Impr" to "PRINTSCREEN")).forEach { r ->
                val line = row(); r.forEach { (t, s) -> line.add(button(t, size = 14f) { Conn.send(combo(s)) }, 0, dp(52), 1f, margin = 3) }
                col.add(line)
            }
            return scroll(col)
        }
        return col
    }

    /**
     * Campo invisible que recibe lo que se escribe con el teclado del celular y lo manda a la PC.
     * Usa un texto «centinela» para detectar el borrado aunque el campo parezca vacío.
     */
    private fun typingField(sendKey: (String) -> Unit, anyMod: () -> Boolean): EditText {
        val f = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setText(" "); setSelection(1)
        }
        var guard = false
        f.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (guard || s == null) return
                if (count > 0) {
                    val added = s.subSequence(start, start + count).toString()
                    val typed = if (before > 0 && before <= added.length) added.substring(before) else added
                    for (bk in 0 until (if (before > count) before - count else 0)) Conn.send("k", "k" to "BACK")
                    if (typed.isNotEmpty()) {
                        if (anyMod() && typed.length == 1 && typed[0].isLetterOrDigit()) sendKey(typed.uppercase())
                        else Conn.send("txt", "s" to typed)
                    }
                } else if (before > 0) repeat(before) { Conn.send("k", "k" to "BACK") }
            }
            override fun afterTextChanged(s: Editable?) {
                if (guard) return
                if (s == null || s.length != 1 || s[0] != ' ') { guard = true; f.setText(" "); f.setSelection(1); guard = false }
            }
        })
        f.setOnEditorActionListener { _, _, _ -> Conn.send("k", "k" to "ENTER"); true }
        f.setOnKeyListener { _, code, e ->
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DEL -> { Conn.send("k", "k" to "BACK"); true }
                KeyEvent.KEYCODE_ENTER -> { Conn.send("k", "k" to "ENTER"); true }
                else -> false
            }
        }
        return f
    }

    // ---------- Pantalla remota ----------
    private fun screenPanel(): View {
        val frame = FrameLayout(this)
        val view = ScreenView(this).apply { alignTop = true }
        // mon = monitor elegido. Un solo pedido en vuelo a la vez: las respuestas viejas no arrancan otro ciclo.
        var mon = 0; var monitors = 1; var running = true; var pending = 0
        var lastAsk = 0L
        fun ask() {
            if (!running || !Conn.connected) return
            pending++; lastAsk = System.currentTimeMillis()
            Conn.send("scr", "mon" to mon, "w" to Prefs.screenWidth, "q" to Prefs.screenQuality)
        }
        frame.fill(view)
        fun small(glyph: String, act: () -> Unit) = flatButton(glyph, 18f, Pal.text, act).apply { background = rounded(Pal.surface2, dp(12).toFloat(), dp(1), Pal.line) }
        val monBtn = small("🖥") {
            choose("Monitor", (1..monitors).map { (if (it - 1 == mon) "◉  " else "○  ") + "Monitor #$it" }) { i -> if (i != mon) { mon = i; view.zoomBy(0f); if (pending == 0) ask() } }
        }
        frame.addView(monBtn, FrameLayout.LayoutParams(dp(44), dp(40), Gravity.END or Gravity.TOP).apply { setMargins(0, dp(8), dp(8), 0) })
        val zoom = row()
        zoom.add(small("−") { view.zoomBy(1 / 1.5f) }, dp(44), dp(40), margin = 3)
        zoom.add(small("+") { view.zoomBy(1.5f) }, dp(44), dp(40), margin = 3)
        frame.addView(zoom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(6), dp(6)) })
        Toast.makeText(this, "Tocá = clic · mantené = clic derecho · 2 dedos = zoom", Toast.LENGTH_SHORT).show()
        view.onTap = { fx, fy, right ->
            Conn.send("mabs", "mon" to mon, "fx" to fx, "fy" to fy)
            Conn.send("mc", "b" to if (right) "r" else "l")
            vibrate()
        }
        view.onDrag = { fx, fy, phase ->
            Conn.send("mabs", "mon" to mon, "fx" to fx, "fy" to fy)
            if (phase == 0) Conn.send("md", "b" to "l") else if (phase == 2) Conn.send("mu", "b" to "l")
        }
        onMessage = { o ->
            if (o.optString("t") == "scr") {
                pending = maxOf(0, pending - 1)
                monitors = o.optInt("n", 1)
                if (mon >= monitors) mon = 0
                monBtn.visibility = if (monitors > 1) View.VISIBLE else View.GONE
                // Cuadros de otro monitor (pedidos antes del cambio) se descartan: así no parpadea.
                if (o.optInt("mon") == mon) {
                    val bytes = Crypto.unb64(o.optString("img"))
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { view.setFrame(it) }
                }
                if (pending == 0) view.postDelayed({ if (pending == 0) ask() }, 30)
            }
        }
        val watchdog = object : Runnable { override fun run() {
            if (!running) return
            if (Conn.connected && pending > 0 && System.currentTimeMillis() - lastAsk > 3000) pending = 0
            if (Conn.connected && pending == 0) ask()
            view.postDelayed(this, 1000)
        } }
        view.post(watchdog)
        onLeave = { running = false }
        return frame
    }

    // ---------- Archivos ----------
    private fun filesPanel(): View {
        val col = column().apply { setPadding(dp(14), dp(4), dp(14), dp(14)) }
        val path = label("", 13f, Pal.muted)
        val list = column()
        var current = ""; var parent = ""
        val bar = row()
        bar.add(button("⬆ Subir", size = 14f) { Conn.send("ls", "p" to parent) }, 0, dp(48), 1f, margin = 3)
        bar.add(button("Unidades", size = 14f) { Conn.send("ls", "p" to "") }, 0, dp(48), 1f, margin = 3)
        bar.add(button("Abrir carpeta", size = 14f) { if (current.isNotEmpty()) Conn.send("open", "p" to current) }, 0, dp(48), 1f, margin = 3)
        col.add(bar); col.add(path, top = 6); col.add(list, top = 4)
        onMessage = { o ->
            if (o.optString("t") == "ls") {
                current = o.optString("p"); parent = o.optString("parent")
                path.text = if (current.isEmpty()) "Este equipo" else current
                list.removeAllViews()
                val items = o.optJSONArray("items")
                for (k in 0 until (items?.length() ?: 0)) {
                    val item = items!!.getJSONObject(k)
                    val dir = item.optBoolean("d")
                    val c = card(false).apply { gravity = Gravity.CENTER_VERTICAL; isClickable = true; setPadding(dp(14), dp(10), dp(14), dp(10)) }
                    c.add(label(if (dir) "📁" else fileIcon(item.optString("n")), 20f), dp(36))
                    val t = column()
                    t.add(label(item.optString("n"), 15f, Pal.text, true).apply { maxLines = 2 })
                    val meta = listOfNotNull(if (!dir) size(item.optLong("s")) else null, item.optString("m").ifEmpty { null }).joinToString(" · ")
                    if (meta.isNotEmpty()) t.add(label(meta, 12f, Pal.muted))
                    c.add(t, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    c.setOnClickListener {
                        vibrate()
                        if (dir) Conn.send("ls", "p" to item.optString("p"))
                        else { Conn.send("open", "p" to item.optString("p")); Toast.makeText(this, "Abriendo en la PC…", Toast.LENGTH_SHORT).show() }
                    }
                    c.setOnLongClickListener { Conn.send("open", "p" to item.optString("p")); Toast.makeText(this, "Abriendo en la PC…", Toast.LENGTH_SHORT).show(); true }
                    list.add(c, top = 6)
                }
            }
        }
        whenConnected { Conn.send("ls", "p" to "") }
        return scroll(col)
    }

    private fun fileIcon(n: String): String = when (n.substringAfterLast('.', "").lowercase()) {
        "mp4", "mkv", "avi", "mov", "wmv", "webm" -> "🎬"
        "mp3", "flac", "wav", "ogg", "m4a", "aac" -> "🎵"
        "jpg", "jpeg", "png", "gif", "bmp", "webp" -> "🖼"
        "pdf" -> "📕"; "doc", "docx", "txt", "rtf", "odt" -> "📄"
        "xls", "xlsx", "csv" -> "📊"; "ppt", "pptx" -> "📽"
        "zip", "rar", "7z" -> "🗜"; "exe", "msi", "bat", "lnk" -> "⚙"
        else -> "📄"
    }

    private fun size(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0)
        b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
        b >= 1024 -> "%.0f KB".format(b / 1024.0)
        else -> "$b B"
    }

    // ---------- Tareas ----------
    private fun tasksPanel(): View {
        val col = column().apply { setPadding(dp(14), dp(4), dp(14), dp(14)) }
        var all = false
        val list = column()
        val bar = row()
        val mode = button("Mostrar todos los procesos", size = 14f)
        mode.setOnClickListener { all = !all; mode.text = if (all) "Solo programas con ventana" else "Mostrar todos los procesos"; Conn.send("ps", "all" to all) }
        bar.add(mode, 0, dp(48), 1f, margin = 3)
        bar.add(button("⟳", size = 16f) { Conn.send("ps", "all" to all) }, dp(56), dp(48), margin = 3)
        col.add(bar); col.add(list, top = 6)
        onMessage = { o ->
            if (o.optString("t") == "ps") {
                list.removeAllViews()
                val items = o.optJSONArray("items")
                for (k in 0 until (items?.length() ?: 0)) {
                    val item = items!!.getJSONObject(k)
                    val c = card(false).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(10), dp(10), dp(10)) }
                    val t = column()
                    t.add(label(item.optString("title").ifEmpty { item.optString("n") }, 15f, Pal.text, true).apply { maxLines = 2 })
                    t.add(label("${item.optString("n")} · ${item.optLong("mem")} MB", 12f, Pal.muted))
                    c.add(t, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    if (item.optString("title").isNotEmpty()) c.add(button("Ver", true, 13f) { Conn.send("focus", "pid" to item.optInt("pid")) }, ViewGroup.LayoutParams.WRAP_CONTENT, dp(44), margin = 3)
                    c.add(button("Cerrar", size = 13f) {
                        dialog("¿Cerrar ${item.optString("n")}?", label("Se cierra sin guardar.", 14f, Pal.muted), "Cerrar", { Conn.send("kill", "pid" to item.optInt("pid")) })
                    }, ViewGroup.LayoutParams.WRAP_CONTENT, dp(44), margin = 3)
                    list.add(c, top = 6)
                }
            }
        }
        whenConnected { Conn.send("ps", "all" to false) }
        return scroll(col)
    }

    // ---------- Multimedia real (lo que suena en la PC) ----------
    private fun mediaPanel(): View {
        val col = column().apply { setPadding(dp(8), dp(8), dp(8), dp(4)) }
        // Mitad de arriba: tapa, app, título, artista y barra de tiempo.
        val info = column().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(8), 0, dp(8), 0) }
        val coverBox = FrameLayout(this).apply { background = rounded(Pal.surface2, dp(20).toFloat()) }
        val placeholder = label("🎵", 56f).apply { gravity = Gravity.CENTER }
        val cover = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }
        coverBox.fill(placeholder); coverBox.fill(cover)
        info.add(coverBox, h = 0, weight = 1f)
        val app = label("", 13f, Pal.accent, true).apply { gravity = Gravity.CENTER; maxLines = 1 }
        val title = label("Nada reproduciéndose", 19f, Pal.text, true).apply { gravity = Gravity.CENTER; maxLines = 2 }
        val artist = label("Poné música o un video en la PC", 14f, Pal.muted).apply { gravity = Gravity.CENTER; maxLines = 1 }
        info.add(app, top = 8); info.add(title, top = 2); info.add(artist, top = 2)
        val timeRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val posL = label("0:00", 12f, Pal.muted); val durL = label("0:00", 12f, Pal.muted)
        val seek = SeekBar(this)
        timeRow.add(posL, ViewGroup.LayoutParams.WRAP_CONTENT); timeRow.add(seek, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); timeRow.add(durL, ViewGroup.LayoutParams.WRAP_CONTENT)
        info.add(timeRow, top = 6)
        col.add(info, h = 0, weight = 1f)

        fun fmt(s: Int): String = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        var touching = false
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) { if (user) posL.text = fmt(p) }
            override fun onStartTrackingTouch(s: SeekBar?) { touching = true }
            override fun onStopTrackingTouch(s: SeekBar?) { touching = false; Conn.send("npc", "op" to "seek", "s" to (s?.progress ?: 0)) }
        })

        // Mitad de abajo: controles grandes.
        fun op(o: String, secs: Int = 0) { vibrate(); Conn.send("npc", "op" to o, "s" to secs) }
        fun t(text: String, kind: Int = 0, act: () -> Unit) = tileButton(text, kind).apply { setOnClickListener { act() } }
        val play = t("⏯\nReproducir / Pausa", 1) { op("toggle") }
        val volDown = tileButton("🔉\nBajar").apply { repeatWhileHeld { Conn.send("vol", "delta" to -2) } }
        val volUp = tileButton("🔊\nSubir").apply { repeatWhileHeld { Conn.send("vol", "delta" to 2) } }
        col.add(tileGrid(listOf(
            listOf(t("⏪\n10 s") { op("skip", -10) }, play, t("⏩\n10 s") { op("skip", 10) }),
            listOf(t("⏮\nAnterior") { op("prev") }, t("⏹\nDetener") { op("stop") }, t("⏭\nSiguiente") { op("next") }),
            listOf(volDown, t("🔇\nSilencio") { vibrate(); Conn.send("vol", "mute" to "toggle") }, volUp),
        )), h = 0, weight = 1f)

        var shownKey: String? = null; var askImg = false; var running = true
        onMessage = { o ->
            if (o.optString("t") == "np") {
                if (!o.optBoolean("has")) {
                    shownKey = null; cover.setImageDrawable(null); placeholder.visibility = View.VISIBLE
                    app.text = ""; title.text = "Nada reproduciéndose"; artist.text = "Poné música o un video en la PC"
                    play.setTileText("⏯\nReproducir / Pausa"); seek.isEnabled = false; seek.progress = 0; posL.text = "0:00"; durL.text = "0:00"
                } else {
                    val key = o.optString("key")
                    if (key != shownKey) { shownKey = key; askImg = true; cover.setImageDrawable(null); placeholder.visibility = View.VISIBLE }
                    val img = if (o.isNull("img")) "" else o.optString("img")
                    if (img.isNotEmpty()) {
                        val bytes = Crypto.unb64(img)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { cover.setImageBitmap(it); placeholder.visibility = View.GONE }
                    } else if (askImg) { askImg = false; Conn.send("np?", "img" to true) }
                    app.text = o.optString("app")
                    title.text = o.optString("title").ifEmpty { "Sin título" }
                    artist.text = listOf(o.optString("artist"), o.optString("album")).filter { it.isNotEmpty() }.joinToString(" · ")
                    play.setTileText(if (o.optBoolean("playing")) "⏸\nPausar" else "▶\nReproducir")
                    val dur = o.optDouble("dur", 0.0).toInt(); val pos = o.optDouble("pos", 0.0).toInt()
                    seek.isEnabled = dur > 0 && o.optBoolean("seek")
                    if (!touching) { seek.max = maxOf(1, dur); seek.progress = pos.coerceIn(0, maxOf(1, dur)); posL.text = fmt(pos) }
                    durL.text = if (dur > 0) fmt(dur) else "--:--"
                }
            }
        }
        val tick = object : Runnable { override fun run() { if (!running) return; if (Conn.connected) Conn.send("np?"); col.postDelayed(this, 1000) } }
        col.post(tick)
        onLeave = { running = false }
        return col
    }

    // ---------- Volumen ----------
    private fun volumePanel(): View {
        val col = column().apply { setPadding(dp(8), dp(8), dp(8), dp(4)) }
        // Mitad de arriba: porcentaje grande y barra.
        val top = column().apply { gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0) }
        val big = label("--%", 64f, Pal.accent, true).apply { gravity = Gravity.CENTER }
        val sub = label("Volumen de la PC", 14f, Pal.muted).apply { gravity = Gravity.CENTER }
        top.add(big); top.add(sub, top = 2)
        var touching = false
        val sb = SeekBar(this).apply { max = 100 }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) { if (user) { big.text = "$p%"; Conn.send("vol", "set" to p) } }
            override fun onStartTrackingTouch(s: SeekBar?) { touching = true }
            override fun onStopTrackingTouch(s: SeekBar?) { touching = false }
        })
        top.add(sb, top = 24)
        col.add(top, h = 0, weight = 1f)
        // Mitad de abajo: botones grandes.
        val down = tileButton("🔉\nBajar").apply { repeatWhileHeld { Conn.send("vol", "delta" to -2) } }
        val up = tileButton("🔊\nSubir", 1).apply { repeatWhileHeld { Conn.send("vol", "delta" to 2) } }
        val mute = tileButton("🔇\nSilenciar").apply { setOnClickListener { vibrate(); Conn.send("vol", "mute" to "toggle") } }
        val presets = listOf(0, 25, 50, 75, 100).map { p -> tileButton("$p%").apply { textSize = 18f; setOnClickListener { vibrate(); Conn.send("vol", "set" to p) } } }
        col.add(tileGrid(listOf(listOf(down, up), listOf(mute), presets)), h = 0, weight = 1f)
        onMessage = { o ->
            if (o.optString("t") == "vol" && !touching) {
                val v = o.optInt("v"); val muted = o.optBoolean("mute"); sb.progress = v
                big.text = if (muted) "🔇 $v%" else "$v%"
                mute.setTileText(if (muted) "🔈\nQuitar silencio" else "🔇\nSilenciar")
            }
        }
        whenConnected { Conn.send("vol?") }
        return col
    }

    // ---------- Rendimiento ----------
    private fun perfPanel(): View {
        val col = column().apply { setPadding(dp(14), dp(10), dp(14), dp(14)) }
        val cpu = meter("Procesador"); val ram = meter("Memoria")
        col.add(cpu.first); col.add(ram.first, top = 10)
        val more = label("", 15f, Pal.text); col.add(card().apply { addView(more) }, top = 10)
        var running = true
        onMessage = { o ->
            if (o.optString("t") == "perf") {
                cpu.second(o.optInt("cpu"), "${o.optInt("cpu")}%")
                ram.second(o.optInt("ram"), "${o.optInt("ram")}% · libre %.1f de %.1f GB".format(o.optDouble("ramFree"), o.optDouble("ramTotal")))
                val up = o.optLong("up"); val d = o.optJSONArray("disks")
                val sb = StringBuilder("Encendida hace ${up / 86400} d ${(up % 86400) / 3600} h ${(up % 3600) / 60} min\nProcesos: ${o.optInt("procs")}\n")
                for (k in 0 until (d?.length() ?: 0)) { val x = d!!.getJSONObject(k); sb.append("\nDisco ${x.optString("n")}  libre %.0f de %.0f GB".format(x.optDouble("free"), x.optDouble("total"))) }
                more.text = sb.toString()
            }
        }
        val tick = object : Runnable { override fun run() { if (!running) return; if (Conn.connected) Conn.send("perf"); col.postDelayed(this, 1500) } }
        col.post(tick)
        onLeave = { running = false }
        return scroll(col)
    }

    private fun meter(title: String): Pair<View, (Int, String) -> Unit> {
        val c = card()
        val t = label(title, 14f, Pal.muted, true); val v = label("--", 22f, Pal.text, true)
        val track = FrameLayout(this).apply { background = rounded(Pal.surface2, dp(10).toFloat()) }
        val fill = View(this).apply { background = rounded(Pal.accent, dp(10).toFloat()) }
        track.addView(fill, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        c.add(t); c.add(v, top = 2); c.add(track, h = dp(16), top = 8)
        return c to { pct, text -> v.text = text; track.post { fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply { width = track.width * pct.coerceIn(0, 100) / 100 }; fill.requestLayout() } }
    }

    // ---------- Texto y portapapeles ----------
    private fun textPanel(): View {
        val col = column().apply { setPadding(dp(14), dp(10), dp(14), dp(14)) }
        val f = input("Escribí acá (podés usar el dictado del teclado)").apply { minLines = 5; gravity = Gravity.TOP; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        col.add(f)
        val r = row()
        r.add(button("Enviar", true) { Conn.send("txt", "s" to f.text.toString()) }, 0, dp(56), 1f, margin = 3)
        r.add(button("Enviar + Enter") { Conn.send("txt", "s" to f.text.toString()); Conn.send("k", "k" to "ENTER") }, 0, dp(56), 1f, margin = 3)
        col.add(r, top = 8)
        col.add(button("Borrar campo") { f.setText("") }, top = 4)
        return scroll(col)
    }

    private fun clipboardPanel(): View {
        val col = column().apply { setPadding(dp(14), dp(10), dp(14), dp(14)) }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val f = input("Contenido").apply { minLines = 4; gravity = Gravity.TOP; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        col.add(f)
        col.add(button("⬇ Traer el portapapeles de la PC", true) { Conn.send("clip?") }, top = 8)
        col.add(button("⬆ Mandar este texto al portapapeles de la PC") { Conn.send("clip", "s" to f.text.toString()) }, top = 6)
        col.add(button("Copiar al portapapeles del celular") { cm.setPrimaryClip(android.content.ClipData.newPlainText("SYNCO", f.text)); Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show() }, top = 6)
        col.add(button("Pegar desde el celular") { f.setText(cm.primaryClip?.getItemAt(0)?.coerceToText(this) ?: "") }, top = 6)
        onMessage = { o -> if (o.optString("t") == "clip") f.setText(o.optString("s")) }
        return scroll(col)
    }

    // ---------- Iniciar programas ----------
    private fun runPanel(): View {
        val col = column().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        val f = input("Programa, archivo o página (ej. notepad, chrome, calc)")
        col.add(f)
        col.add(button("Abrir", true) { val t = f.text.toString().trim(); if (t.isNotEmpty()) Conn.send("run", "cmd" to t.substringBefore(" "), "args" to t.substringAfter(" ", "")) }, top = 8)
        col.add(button("Abrir como página web") { Conn.send("url", "u" to f.text.toString()) }, top = 6)
        col.add(label("Accesos", 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 14)
        val apps = listOf("Navegador" to "https://", "Explorador" to "explorer", "Bloc de notas" to "notepad", "Calculadora" to "calc",
            "Paint" to "mspaint", "Configuración" to "ms-settings:", "Panel de control" to "control", "Símbolo del sistema" to "cmd",
            "PowerShell" to "powershell", "Administrador de tareas" to "taskmgr", "Música" to "mswindowsmusic:", "Fotos" to "ms-photos:",
            "Correo" to "outlookmail:", "Spotify" to "spotify:", "Steam" to "steam://open/main", "Descargas" to "shell:Downloads")
        apps.chunked(2).forEach { pair ->
            val r = row()
            pair.forEach { (t, c) -> r.add(button(t, size = 14f) { if (c == "https://") Conn.send("url", "u" to "https://www.google.com") else Conn.send("run", "cmd" to c) }, 0, dp(52), 1f, margin = 3) }
            col.add(r)
        }
        return scroll(col)
    }

    // ---------- Comandos ----------
    private fun commandPanel(): View {
        val col = column().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        val f = input("Comando (ej. ipconfig /flushdns)")
        col.add(f)
        col.add(button("Ejecutar en la PC", true) { val t = f.text.toString().trim(); if (t.isNotEmpty()) Conn.send("run", "cmd" to "cmd", "args" to t) }, top = 8)
        col.add(label("Los comandos corren en segundo plano, sin ventana.", 13f, Pal.muted).apply { setPadding(dp(6), dp(6), 0, 0) })
        col.add(label("Rápidos", 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 14)
        listOf("Vaciar papelera" to "PowerShell -NoProfile -Command Clear-RecycleBin -Force",
            "Limpiar DNS" to "ipconfig /flushdns",
            "Reiniciar Explorador" to "taskkill /f /im explorer.exe & start explorer.exe",
            "Abrir carpeta de usuario" to "start \"\" \"%USERPROFILE%\"").forEach { (t, c) ->
            col.add(button(t) { Conn.send("run", "cmd" to "cmd", "args" to c) }, top = 6)
        }
        return scroll(col)
    }

    // ---------- Energía ----------
    private fun powerPanel(): View {
        fun confirm(title: String, op: String) = dialog("¿$title?", label("Se aplica en la PC ahora mismo.", 14f, Pal.muted), title, { Conn.send("pwr", "op" to op) })
        fun t(text: String, kind: Int = 0, act: () -> Unit) = tileButton(text, kind).apply { setOnClickListener { vibrate(); act() } }
        fun wol() {
            val s = Prefs.servers.firstOrNull { it.id == Conn.server?.id || it.id == Prefs.lastServer } ?: Prefs.servers.firstOrNull()
            if (s == null) { Toast.makeText(this, "Primero conectate una vez a la PC", Toast.LENGTH_LONG).show(); return }
            Thread { val ok = Wol.wake(s); runOnUiThread { Toast.makeText(this, if (ok) "Señal enviada a ${s.name}" else "Falta la MAC de ${s.name}", Toast.LENGTH_LONG).show() } }.start()
        }
        return tileGrid(listOf(
            listOf(t("↻\nReiniciar", 2) { confirm("Reiniciar", "restart") }, t("🔌\nApagar", 2) { confirm("Apagar", "shutdown") }),
            listOf(t("🚪\nCerrar sesión") { confirm("Cerrar sesión", "logoff") }, t("🔒\nBloquear") { Conn.send("pwr", "op" to "lock") }),
            listOf(t("🌙\nSuspender") { Conn.send("pwr", "op" to "sleep") }, t("⚡\nEncender (Wake on LAN)", 1) { wol() }),
            listOf(t("💤\nHibernar") { Conn.send("pwr", "op" to "hibernate") }, t("✋\nCancelar apagado") { Conn.send("pwr", "op" to "abort") }),
            listOf(t("🌑\nApagar pantalla") { Conn.send("pwr", "op" to "monoff") }, t("⏲\nApagar en…") {
                val mins = listOf(15, 30, 60, 120)
                choose("Apagar la PC en", mins.map { "$it minutos" }) { i ->
                    Conn.send("pwr", "op" to "timer", "s" to mins[i] * 60)
                    Toast.makeText(this, "La PC se apaga en ${mins[i]} minutos", Toast.LENGTH_SHORT).show()
                }
            }),
        ))
    }

    private fun whenConnected(f: () -> Unit) {
        if (Conn.connected) { f(); return }
        var l: (() -> Unit)? = null
        l = { if (Conn.connected) { Conn.offState(l!!); f() } }
        Conn.onState(l)
    }

    // ---------- NFC ----------
    private var nfcUri: String? = null

    private fun startNfc(uri: String) {
        val a = NfcAdapter.getDefaultAdapter(this)
        if (a == null) { Toast.makeText(this, "Este celular no tiene NFC", Toast.LENGTH_LONG).show(); return }
        if (!a.isEnabled) { Toast.makeText(this, "Activá el NFC en los ajustes del celular", Toast.LENGTH_LONG).show(); return }
        nfcUri = uri
        Toast.makeText(this, "Acercá una etiqueta NFC al celular…", Toast.LENGTH_LONG).show()
        a.enableReaderMode(this, { tag -> writeTag(tag) }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
    }

    private fun stopNfc() { try { NfcAdapter.getDefaultAdapter(this)?.disableReaderMode(this) } catch (_: Exception) { } }

    private fun writeTag(tag: Tag) {
        val uri = nfcUri ?: return
        val ok = try {
            val n = Ndef.get(tag) ?: throw IllegalStateException()
            n.connect(); n.writeNdefMessage(NdefMessage(arrayOf(NdefRecord.createUri(uri)))); n.close(); true
        } catch (_: Exception) { false }
        runOnUiThread {
            Toast.makeText(this, if (ok) "Etiqueta lista: acercá el celular para usarla" else "No se pudo escribir (¿la etiqueta es NDEF y no está bloqueada?)", Toast.LENGTH_LONG).show()
            if (ok) { nfcUri = null; stopNfc() }
        }
    }

    /** Pantalla para elegir qué guardar en una etiqueta NFC. */
    private fun nfcWriter() {
        val root = column().apply { setBackgroundColor(Pal.bg) }
        root.add(toolbar("Etiqueta NFC", { finish() }))
        val col = column().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        col.add(label("Elegí qué hace la etiqueta. Después, al acercar el celular, se ejecuta en la PC.", 14f, Pal.muted))
        for (a in Actions.list) col.add(button("${a.glyph}  ${a.name}") { startNfc(LinkActivity.actionUri(a.id)) }, top = 6)
        col.add(label("O abrir un mando", 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 14)
        for (r in Remotes.all.filter { it.id != "custom_new" }.take(14)) col.add(button("${r.icon}  ${r.name}") { startNfc(LinkActivity.remoteUri(r.id)) }, top = 6)
        root.add(scroll(col), h = 0, weight = 1f)
        setSafeContent(root)
    }
}
