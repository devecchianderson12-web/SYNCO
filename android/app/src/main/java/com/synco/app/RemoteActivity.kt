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
    private lateinit var status: TextView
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
        Prefs.touchRecent(remote.id)
        val root = column().apply { setBackgroundColor(Pal.bg) }
        root.add(toolbar(remote.name, { finish() }, "⋮" to { menu() }))
        status = label("", 13f, Pal.muted).apply { setPadding(dp(20), 0, dp(20), dp(4)) }
        root.add(status)
        body = FrameLayout(this)
        root.add(body, h = 0, weight = 1f)
        setContentView(root)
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
        if (!::status.isInitialized) return
        status.text = when (Conn.state) {
            Conn.State.ON -> "● ${Conn.server?.name}"
            Conn.State.CONNECTING -> "○ Conectando…"
            Conn.State.NEED_PIN -> "🔑 Falta el PIN: volvé a la pantalla principal"
            Conn.State.OFF -> "○ Sin conexión · tocá ⋮ para reconectar"
        }
        status.setTextColor(if (Conn.connected) Pal.accent else Pal.muted)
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
        val opts = mutableListOf("Reconectar", if (remote.id in Prefs.favorites) "Quitar de favoritos" else "Agregar a favoritos",
            "Crear atajo en el inicio", "Escribir en etiqueta NFC")
        choose(remote.name, opts) { i ->
            when (opts[i]) {
                "Reconectar" -> Conn.server?.let { Conn.connect(it) } ?: Conn.connectLast()
                "Agregar a favoritos" -> Prefs.favorites = Prefs.favorites + remote.id
                "Quitar de favoritos" -> Prefs.favorites = Prefs.favorites - remote.id
                "Crear atajo en el inicio" -> Shortcuts.pinRemote(this, remote)
                "Escribir en etiqueta NFC" -> startNfc(LinkActivity.remoteUri(remote.id))
            }
        }
    }

    private fun send(o: JSONObject?) { if (o != null) Conn.send(o) }

    private fun build(): View = when (remote.kind) {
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
        Kind.GRID, Kind.CUSTOM -> gridPanel(remote.rows)
    }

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
        col.add(keyboardPanel(false), top = 2)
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
        val field = EditText(this).apply {
            setTextColor(Pal.text); setHintTextColor(Pal.muted); hint = "Tocá ⌨ y escribí: va directo a la PC"; textSize = 15f
            background = rounded(Pal.surface2, dp(16).toFloat(), dp(1), Pal.line); setPadding(dp(14), dp(10), dp(14), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            // Texto "centinela" para detectar el borrado aunque el campo parezca vacío.
            setText(" "); setSelection(1)
        }
        var guard = false
        field.addTextChangedListener(object : TextWatcher {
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
                if (s == null || s.length != 1 || s[0] != ' ') { guard = true; field.setText(" "); field.setSelection(1); guard = false }
            }
        })
        field.setOnEditorActionListener { _, _, _ -> Conn.send("k", "k" to "ENTER"); true }
        field.setOnKeyListener { _, code, e ->
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DEL -> { Conn.send("k", "k" to "BACK"); true }
                KeyEvent.KEYCODE_ENTER -> { Conn.send("k", "k" to "ENTER"); true }
                else -> false
            }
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

    // ---------- Pantalla remota ----------
    private fun screenPanel(): View {
        val col = column().apply { setPadding(dp(10), dp(4), dp(10), dp(10)) }
        val view = ScreenView(this)
        var mon = 0; var monitors = 1; var running = true; var waiting = false
        var lastAsk = 0L
        fun ask() {
            if (!running || !Conn.connected) return
            waiting = true; lastAsk = System.currentTimeMillis()
            Conn.send("scr", "mon" to mon, "w" to Prefs.screenWidth, "q" to Prefs.screenQuality)
        }
        val info = label("", 13f, Pal.muted)
        val ctrl = row()
        val monBtn = button("Monitor 1", size = 14f) { mon = (mon + 1) % monitors; ask() }
        ctrl.add(monBtn, 0, dp(48), 1f, margin = 3)
        ctrl.add(button("Calidad", size = 14f) {
            choose("Calidad", listOf("Rápida (baja)", "Normal", "Alta", "Máxima")) { i ->
                Prefs.screenQuality = intArrayOf(35, 55, 75, 90)[i]; Prefs.screenWidth = intArrayOf(960, 1280, 1600, 1920)[i]
            }
        }, 0, dp(48), 1f, margin = 3)
        ctrl.add(button("⌨", size = 16f) {
            val f = EditText(this); f.setTextColor(Pal.text)
            dialog("Escribir en la PC", f, "Enviar", { Conn.send("txt", "s" to f.text.toString()) })
        }, dp(56), dp(48), margin = 3)
        col.add(ctrl)
        col.add(view, h = 0, weight = 1f, top = 6)
        col.add(info, top = 4)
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
                waiting = false
                monitors = o.optInt("n", 1); mon = o.optInt("mon")
                monBtn.text = if (monitors > 1) "Monitor ${mon + 1}/$monitors" else "Monitor 1"
                val bytes = Crypto.unb64(o.optString("img"))
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { view.setFrame(it) }
                info.text = "${o.optInt("sw")}×${o.optInt("sh")} · tocá = clic · mantené = clic derecho · 2 dedos = zoom"
                view.postDelayed({ ask() }, 30)
            }
        }
        val watchdog = object : Runnable { override fun run() {
            if (!running) return
            if (Conn.connected && (!waiting || System.currentTimeMillis() - lastAsk > 3000)) ask()
            view.postDelayed(this, 1000)
        } }
        view.post(watchdog)
        onLeave = { running = false }
        return col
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

    // ---------- Volumen ----------
    private fun volumePanel(): View {
        val col = column().apply { setPadding(dp(14), dp(10), dp(14), dp(14)) }
        val big = label("--%", 54f, Pal.accent, true).apply { gravity = Gravity.CENTER }
        col.add(big, top = 20)
        var touching = false
        val sb = SeekBar(this).apply { max = 100 }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) { if (user) { big.text = "$p%"; Conn.send("vol", "set" to p) } }
            override fun onStartTrackingTouch(s: SeekBar?) { touching = true }
            override fun onStopTrackingTouch(s: SeekBar?) { touching = false }
        })
        col.add(sb, top = 24)
        val r = row()
        val down = button("−", size = 24f); down.repeatWhileHeld { Conn.send("vol", "delta" to -2) }
        val up = button("+", true, 24f); up.repeatWhileHeld { Conn.send("vol", "delta" to 2) }
        r.add(down, 0, dp(72), 1f, margin = 4)
        r.add(button("🔇", size = 22f) { Conn.send("vol", "mute" to null) }, 0, dp(72), 1f, margin = 4)
        r.add(up, 0, dp(72), 1f, margin = 4)
        col.add(r, top = 20)
        val presets = row()
        listOf(0, 25, 50, 75, 100).forEach { p -> presets.add(button("$p", size = 14f) { Conn.send("vol", "set" to p) }, 0, dp(52), 1f, margin = 3) }
        col.add(presets, top = 8)
        onMessage = { o ->
            if (o.optString("t") == "vol" && !touching) {
                val v = o.optInt("v"); sb.progress = v
                big.text = if (o.optBoolean("mute")) "🔇 $v%" else "$v%"
            }
        }
        whenConnected { Conn.send("vol?") }
        return scroll(col)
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
        val col = column().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        fun confirm(title: String, op: String) = dialog("¿$title?", label("Se aplica en la PC ahora mismo.", 14f, Pal.muted), title, { Conn.send("pwr", "op" to op) })
        val r1 = row()
        r1.add(button("⏻ Apagar", true) { confirm("Apagar", "shutdown") }, 0, dp(64), 1f, margin = 4)
        r1.add(button("↻ Reiniciar", true) { confirm("Reiniciar", "restart") }, 0, dp(64), 1f, margin = 4)
        col.add(r1)
        val r2 = row()
        r2.add(button("🌙 Suspender") { Conn.send("pwr", "op" to "sleep") }, 0, dp(64), 1f, margin = 4)
        r2.add(button("💤 Hibernar") { Conn.send("pwr", "op" to "hibernate") }, 0, dp(64), 1f, margin = 4)
        col.add(r2)
        val r3 = row()
        r3.add(button("🔒 Bloquear") { Conn.send("pwr", "op" to "lock") }, 0, dp(64), 1f, margin = 4)
        r3.add(button("🚪 Cerrar sesión") { confirm("Cerrar sesión", "logoff") }, 0, dp(64), 1f, margin = 4)
        col.add(r3)
        val r4 = row()
        r4.add(button("🖵 Apagar pantalla") { Conn.send("pwr", "op" to "monoff") }, 0, dp(64), 1f, margin = 4)
        r4.add(button("✋ Cancelar apagado") { Conn.send("pwr", "op" to "abort") }, 0, dp(64), 1f, margin = 4)
        col.add(r4)
        col.add(label("Apagar con temporizador", 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 14)
        val r5 = row()
        listOf(15, 30, 60, 120).forEach { m -> r5.add(button("$m min", size = 14f) { Conn.send("pwr", "op" to "timer", "s" to m * 60); Toast.makeText(this, "La PC se apaga en $m minutos", Toast.LENGTH_SHORT).show() }, 0, dp(52), 1f, margin = 3) }
        col.add(r5)
        col.add(label("Encender a distancia", 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 14)
        col.add(button("⚡ Encender PC (Wake on LAN)", true) {
            val s = Prefs.servers.firstOrNull { it.id == Conn.server?.id || it.id == Prefs.lastServer } ?: Prefs.servers.firstOrNull()
            if (s == null) { Toast.makeText(this, "Primero conectate una vez a la PC", Toast.LENGTH_LONG).show(); return@button }
            Thread { val ok = Wol.wake(s); runOnUiThread { Toast.makeText(this, if (ok) "Señal enviada a ${s.name}" else "Falta la MAC de ${s.name}", Toast.LENGTH_LONG).show() } }.start()
        }, top = 6)
        col.add(label("Para que funcione, activá «Wake on LAN» en la BIOS y en la placa de red de la PC.", 13f, Pal.muted).apply { setPadding(dp(6), dp(6), 0, 0) })
        return scroll(col)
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
        setContentView(root)
    }
}
