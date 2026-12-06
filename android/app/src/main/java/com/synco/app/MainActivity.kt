package com.synco.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var content: FrameLayout
    private lateinit var status: TextView
    private val tabs = mutableListOf<TextView>()
    private var tab = 0
    private var query = ""
    private var update: Updater.Found? = null
    private val stateL: () -> Unit = { refreshStatus(); if (tab == 1) showTab(1) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Prefs.init(this); Pal.apply(this)
        window.statusBarColor = Pal.bg; window.navigationBarColor = Pal.bg
        if (!Pal.dark) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
        build()
        Conn.onState(stateL)
        if (Prefs.autoConnect) Conn.connectLast()
        if (Prefs.servers.isEmpty()) tab = 1
        showTab(tab)
        Thread { val f = Updater.check(); if (f != null) runOnUiThread { update = f; if (tab == 0) showTab(0) } }.start()
    }

    override fun onDestroy() { Conn.offState(stateL); super.onDestroy() }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        if (tab == 0) showTab(0)
    }

    private fun build() {
        val root = column().apply { setBackgroundColor(Pal.bg) }
        val head = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(14), dp(12), dp(4)) }
        val titles = column()
        titles.add(label("SYNCO", 26f, Pal.text, true))
        status = label("", 13f, Pal.muted)
        titles.add(status)
        head.add(titles, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        head.add(button("🎙", size = 18f) { voice() }, dp(52), dp(52), margin = 3)
        head.add(button("⟳", size = 18f) { Conn.server?.let { Conn.connect(it) } ?: showTab(1) }, dp(52), dp(52), margin = 3)
        root.add(head)
        content = FrameLayout(this)
        root.add(content, h = 0, weight = 1f)
        val nav = row().apply { setPadding(dp(12), dp(6), dp(12), dp(12)) }
        listOf("Mandos", "Equipos", "Ajustes").forEachIndexed { i, t ->
            val v = button(t, size = 15f) { showTab(i) }
            tabs += v; nav.add(v, 0, dp(52), 1f, margin = 4)
        }
        root.add(nav)
        setContentView(root)
        refreshStatus()
    }

    private fun refreshStatus() {
        val s = Conn.server
        status.text = when (Conn.state) {
            Conn.State.ON -> "● Conectado a ${s?.name}"
            Conn.State.CONNECTING -> "○ Conectando con ${s?.name?.ifEmpty { s.host }}…"
            Conn.State.NEED_PIN -> "🔑 ${Conn.lastError}"
            Conn.State.OFF -> if (Conn.lastError.isNotEmpty()) "○ ${Conn.lastError}" else "○ Sin conexión"
        }
        status.setTextColor(if (Conn.connected) Pal.accent else Pal.muted)
        if (Conn.state == Conn.State.NEED_PIN) askPin()
    }

    private fun showTab(i: Int) {
        tab = i
        tabs.forEachIndexed { k, v ->
            val on = k == i
            v.background = rounded(if (on) Pal.accent else Pal.surface2, dp(18).toFloat(), if (on) 0 else dp(1), Pal.line)
            v.setTextColor(if (on) Pal.onAccent else Pal.text)
        }
        content.removeAllViews()
        content.fill(when (i) { 0 -> remotesTab(); 1 -> serversTab(); else -> settingsTab() })
    }

    // ---------------- Mandos ----------------
    private fun remotesTab(): View {
        val col = column().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        update?.let { f ->
            val c = card(false).apply { gravity = Gravity.CENTER_VERTICAL }
            c.add(label("Hay una versión nueva (${f.tag})", 15f, Pal.text, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            c.add(button("Actualizar", true) { Updater.install(this, f) }, ViewGroup.LayoutParams.WRAP_CONTENT)
            col.add(c, top = 4)
        }
        val search = input("Buscar mando…", query)
        col.add(search, top = 6)
        val list = column()
        col.add(list)
        fun fill() {
            list.removeAllViews()
            val q = query.trim().lowercase()
            val all = Remotes.all + Remotes.custom()
            val visible = all.filter { it.id !in Prefs.hidden && (q.isEmpty() || it.name.lowercase().contains(q) || it.desc.lowercase().contains(q)) }
            if (q.isEmpty()) {
                val fav = visible.filter { it.id in Prefs.favorites }
                if (fav.isNotEmpty()) section(list, "Favoritos", fav)
                val rec = Prefs.recent.mapNotNull { id -> visible.firstOrNull { it.id == id } }.filter { it.id !in Prefs.favorites }
                if (rec.isNotEmpty()) section(list, "Recientes", rec)
                for (cat in Remotes.categories) {
                    val items = visible.filter { it.cat == cat && it.id !in Prefs.favorites }
                    if (items.isNotEmpty()) section(list, cat, items)
                }
                val hidden = all.filter { it.id in Prefs.hidden }
                if (hidden.isNotEmpty()) list.add(button("Mostrar ${hidden.size} mandos ocultos") { Prefs.hidden = emptySet(); fill() }, top = 14)
            } else section(list, "Resultados", visible)
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { query = s?.toString().orEmpty(); fill() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        fill()
        return scroll(col)
    }

    private fun section(list: LinearLayout, title: String, items: List<Remote>) {
        list.add(label(title, 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 16)
        for (r in items) list.add(remoteCard(r), top = 8)
    }

    private fun remoteCard(r: Remote): View {
        val c = card(false).apply { gravity = Gravity.CENTER_VERTICAL; isClickable = true }
        val icon = label(r.icon, 22f, Pal.onAccent).apply {
            gravity = Gravity.CENTER; background = rounded(Pal.accent, dp(16).toFloat())
        }
        c.add(icon, dp(52), dp(52))
        val t = column().apply { setPadding(dp(14), 0, 0, 0) }
        t.add(label(r.name, 17f, Pal.text, true))
        if (Prefs.showDescriptions) t.add(label(r.desc, 13f, Pal.muted))
        c.add(t, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        if (r.id in Prefs.favorites) c.add(label("★", 18f, Pal.accent))
        c.setOnClickListener { vibrate(); open(r) }
        c.setOnLongClickListener { remoteMenu(r); true }
        return c
    }

    private fun open(r: Remote) {
        if (r.id == "custom_new") { CustomEditor.create(this) { showTab(0) }; return }
        startActivity(Intent(this, RemoteActivity::class.java).putExtra("id", r.id))
    }

    private fun remoteMenu(r: Remote) {
        val fav = r.id in Prefs.favorites
        val opts = mutableListOf(if (fav) "Quitar de favoritos" else "Agregar a favoritos", "Crear atajo en el inicio", "Ocultar")
        if (r.kind == Kind.CUSTOM && r.id != "custom_new") { opts += "Editar"; opts += "Borrar" }
        choose(r.name, opts) { i ->
            when (opts[i]) {
                "Agregar a favoritos" -> Prefs.favorites = Prefs.favorites + r.id
                "Quitar de favoritos" -> Prefs.favorites = Prefs.favorites - r.id
                "Crear atajo en el inicio" -> Shortcuts.pinRemote(this, r)
                "Ocultar" -> Prefs.hidden = Prefs.hidden + r.id
                "Editar" -> CustomEditor.edit(this, r.id) { showTab(0) }
                "Borrar" -> CustomEditor.delete(r.id)
            }
            showTab(0)
        }
    }

    // ---------------- Equipos ----------------
    private fun serversTab(): View {
        val col = column().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        val found = column()
        col.add(label("En esta red", 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 8)
        col.add(found)
        val searching = label("Buscando receptores…", 14f, Pal.muted).apply { setPadding(dp(6), dp(8), 0, 0) }
        found.add(searching)
        Thread {
            val l = Discovery.search()
            runOnUiThread {
                found.removeAllViews()
                if (l.isEmpty()) found.add(label("No se encontró ninguna PC. Abrí SYNCO Receptor en la PC y fijate que estén en la misma red Wi-Fi.", 14f, Pal.muted).apply { setPadding(dp(6), dp(8), dp(6), 0) })
                for (s in l) found.add(serverCard(s, saved = false), top = 8)
                found.add(button("Buscar de nuevo") { showTab(1) }, top = 10)
            }
        }.start()
        val saved = Prefs.servers
        if (saved.isNotEmpty()) {
            col.add(label("Guardados", 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 18)
            for (s in saved) col.add(serverCard(s, saved = true), top = 8)
        }
        col.add(button("Agregar por dirección IP") { addManual() }, top = 18)
        return scroll(col)
    }

    private fun serverCard(s: Server, saved: Boolean): View {
        val active = Conn.server?.let { it.id == s.id || it.host == s.host } == true && Conn.connected
        val c = card(false).apply { gravity = Gravity.CENTER_VERTICAL; isClickable = true }
        val dot = label(if (active) "●" else "🖥", 20f, if (active) Pal.onAccent else Pal.text).apply {
            gravity = Gravity.CENTER; background = rounded(if (active) Pal.accent else Pal.surface2, dp(16).toFloat())
        }
        c.add(dot, dp(52), dp(52))
        val t = column().apply { setPadding(dp(14), 0, 0, 0) }
        t.add(label(s.name.ifEmpty { s.host }, 17f, Pal.text, true))
        t.add(label(s.host + (if (s.secure) "  ·  con PIN" else "  ·  sin PIN") + (if (active) "  ·  conectado" else ""), 13f, Pal.muted))
        c.add(t, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        c.setOnClickListener { vibrate(); Conn.connect(s); Toast.makeText(this, "Conectando con ${s.name.ifEmpty { s.host }}…", Toast.LENGTH_SHORT).show() }
        c.setOnLongClickListener {
            val opts = mutableListOf("Conectar", "Encender (Wake on LAN)", "Editar")
            if (saved) { opts += "Olvidar PIN"; opts += "Quitar" }
            choose(s.name.ifEmpty { s.host }, opts) { i ->
                when (opts[i]) {
                    "Conectar" -> Conn.connect(s)
                    "Encender (Wake on LAN)" -> Thread { val ok = Wol.wake(Prefs.servers.firstOrNull { it.id == s.id } ?: s); runOnUiThread { Toast.makeText(this, if (ok) "Señal de encendido enviada" else "Falta la dirección MAC (conectate una vez con la PC prendida)", Toast.LENGTH_LONG).show() } }.start()
                    "Editar" -> editServer(s)
                    "Olvidar PIN" -> Prefs.forgetKey(s.id)
                    "Quitar" -> { Prefs.remove(s.id); showTab(1) }
                }
            }
            true
        }
        return c
    }

    private fun addManual() {
        val box = column()
        val ip = input("IP de la PC (ej. 192.168.1.20)")
        box.add(ip)
        dialog("Agregar equipo", box, "Conectar", {
            val h = ip.text.toString().trim()
            if (h.isNotEmpty()) { val s = Server("", h, h); Conn.connect(s) }
        })
    }

    private fun editServer(s: Server) {
        val box = column()
        val name = input("Nombre", s.name); val host = input("IP", s.host)
        val macs = input("MAC para encender (AA:BB:CC:DD:EE:FF)", s.macs.joinToString(","))
        val wan = input("Dirección pública para encender desde afuera (opcional)", s.wanHost)
        listOf(name, host, macs, wan).forEach { box.add(it, top = 8) }
        dialog("Editar equipo", box, "Guardar", {
            s.name = name.text.toString(); s.host = host.text.toString().trim()
            s.macs = macs.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
            s.wanHost = wan.text.toString().trim()
            Prefs.upsert(s); showTab(1)
        })
    }

    private var pinDialogOpen = false
    private fun askPin() {
        if (pinDialogOpen) return
        val s = Conn.server ?: return
        pinDialogOpen = true
        val box = column()
        box.add(label("Escribí el PIN que aparece en la ventana de SYNCO Receptor en ${s.name}.", 14f, Pal.muted))
        val pin = input("PIN", number = true)
        box.add(pin, top = 10)
        if (Conn.lastError.isNotEmpty()) box.add(label(Conn.lastError, 13f, Pal.danger), top = 6)
        val d = dialog("PIN de conexión", box, "Conectar", { Conn.connect(s, pin.text.toString().trim()) })
        d.setOnDismissListener { pinDialogOpen = false }
    }

    // ---------------- Ajustes ----------------
    private fun settingsTab(): View {
        val col = column().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        fun group(t: String): LinearLayout {
            col.add(label(t, 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 16)
            val c = card(); col.add(c, top = 8); return c
        }
        fun toggle(parent: LinearLayout, text: String, get: () -> Boolean, set: (Boolean) -> Unit, after: (() -> Unit)? = null) {
            val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
            r.add(label(text, 15f), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val sw = label("", 14f, Pal.onAccent, true).apply { gravity = Gravity.CENTER; setPadding(dp(14), dp(6), dp(14), dp(6)) }
            fun paint() {
                val on = get(); sw.text = if (on) "Sí" else "No"
                sw.setTextColor(if (on) Pal.onAccent else Pal.text)
                sw.background = rounded(if (on) Pal.accent else Pal.surface2, dp(16).toFloat(), if (on) 0 else dp(1), Pal.line)
            }
            paint(); sw.setOnClickListener { vibrate(); set(!get()); paint(); after?.invoke() }
            r.add(sw, dp(72), ViewGroup.LayoutParams.WRAP_CONTENT)
            parent.add(r)
        }
        fun slider(parent: LinearLayout, text: String, min: Float, max: Float, get: () -> Float, set: (Float) -> Unit) {
            val l = label("", 15f); parent.add(l, top = 8)
            fun show() { l.text = "$text: ${"%.1f".format(get())}" }
            show()
            val sb = SeekBar(this).apply {
                this.max = 100; progress = (((get() - min) / (max - min)) * 100).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { if (u) { set(min + (max - min) * p / 100f); show() } }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            parent.add(sb)
        }

        val look = group("Apariencia")
        val themes = listOf("oscuro", "claro", "sistema")
        look.add(button("Tema: ${Prefs.theme}") {
            Prefs.theme = themes[(themes.indexOf(Prefs.theme) + 1) % themes.size]; Pal.apply(this); recreate()
        })
        toggle(look, "Mostrar descripciones de los mandos", { Prefs.showDescriptions }, { Prefs.showDescriptions = it })

        val beh = group("Comportamiento")
        toggle(beh, "Conectar solo al abrir", { Prefs.autoConnect }, { Prefs.autoConnect = it })
        toggle(beh, "Botones de volumen del celular controlan la PC", { Prefs.volumeKeys }, { Prefs.volumeKeys = it })
        toggle(beh, "Mantener la pantalla encendida en los mandos", { Prefs.keepScreenOn }, { Prefs.keepScreenOn = it })
        toggle(beh, "Vibrar al tocar", { Prefs.vibrate }, { Prefs.vibrate = it })

        val mouse = group("Mouse")
        toggle(mouse, "Gestos con varios dedos", { Prefs.multiTouch }, { Prefs.multiTouch = it })
        toggle(mouse, "Tocar para hacer clic", { Prefs.tapToClick }, { Prefs.tapToClick = it })
        toggle(mouse, "Mostrar botones de mouse", { Prefs.mouseButtons }, { Prefs.mouseButtons = it })
        toggle(mouse, "Invertir la rueda", { Prefs.invertScroll }, { Prefs.invertScroll = it })
        toggle(mouse, "Intercambiar botón izquierdo y derecho", { Prefs.swapButtons }, { Prefs.swapButtons = it })
        toggle(mouse, "Pellizcar para zoom", { Prefs.pinchZoom }, { Prefs.pinchZoom = it })
        toggle(mouse, "Aceleración del puntero", { Prefs.acceleration }, { Prefs.acceleration = it })
        toggle(mouse, "Limitar velocidad (redes lentas)", { Prefs.limitSpeed }, { Prefs.limitSpeed = it })
        slider(mouse, "Sensibilidad del puntero", 0.3f, 4f, { Prefs.sensitivity }, { Prefs.sensitivity = it })
        slider(mouse, "Sensibilidad de la rueda", 0.3f, 4f, { Prefs.scrollSensitivity }, { Prefs.scrollSensitivity = it })

        val quick = group("Acciones rápidas en notificaciones")
        toggle(quick, "Mostrar botones en la barra de notificaciones", { Prefs.quickActions }, { Prefs.quickActions = it }) { QuickActions.refresh(this) }
        quick.add(button("Elegir botones (${Prefs.quickList.size}/5)") { pickQuick() }, top = 6)

        val extra = group("Más")
        extra.add(button("Escribir acción en etiqueta NFC") { startActivity(Intent(this, RemoteActivity::class.java).putExtra("id", "nfc")) })
        extra.add(button("Compartir SYNCO") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "SYNCO: controlá tu PC desde el celular — https://github.com/devecchianderson12-web/SYNCO/releases/latest"), "Compartir"))
        }, top = 8)
        extra.add(button("Buscar actualizaciones") {
            Thread { val f = Updater.check(); runOnUiThread { if (f != null) { update = f; Updater.install(this, f) } else Toast.makeText(this, "Ya tenés la última versión", Toast.LENGTH_SHORT).show() } }.start()
        }, top = 8)
        val info = Conn.info
        extra.add(label("Versión ${BuildConfig.VERSION_NAME}" + (info?.let { "\nPC: ${it.optString("name")} · ${it.optString("os")} · receptor v${it.optString("ver")}" } ?: ""), 13f, Pal.muted)
            .apply { setPadding(dp(4), dp(10), 0, 0); typeface = Typeface.DEFAULT })
        return scroll(col)
    }

    private fun pickQuick() {
        val box = column()
        val chosen = Prefs.quickList.toMutableList()
        for (a in Actions.list) {
            val v = button("${a.glyph}  ${a.name}")
            fun paint() {
                val on = a.id in chosen
                v.background = rounded(if (on) Pal.accent else Pal.surface2, dp(18).toFloat(), if (on) 0 else dp(1), Pal.line)
                v.setTextColor(if (on) Pal.onAccent else Pal.text)
            }
            paint()
            v.setOnClickListener {
                if (a.id in chosen) chosen.remove(a.id) else if (chosen.size < 5) chosen.add(a.id)
                paint()
            }
            box.add(v, top = 6)
        }
        dialog("Hasta 5 botones", box, "Guardar", { Prefs.quickList = chosen; QuickActions.refresh(this); showTab(2) })
    }

    // ---------------- Voz ----------------
    private fun voice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-AR")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Decí una orden: «pausa», «subí el volumen», «abrí chrome»…")
        try { startActivityForResult(i, 41) } catch (_: Exception) { Toast.makeText(this, "Este celular no tiene reconocimiento de voz", Toast.LENGTH_LONG).show() }
    }

    @Deprecated("Uso simple de resultados")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != 41 || res != RESULT_OK) return
        val heard = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) ?: return
        val r = heard.firstNotNullOfOrNull { Voice.parse(it) }
        if (r == null) { Toast.makeText(this, "No entendí «${heard.firstOrNull()}»", Toast.LENGTH_LONG).show(); return }
        r.openRemote?.let { startActivity(Intent(this, RemoteActivity::class.java).putExtra("id", it)) }
        r.cmd?.let { Actions.fire(this, it) }
        Toast.makeText(this, r.text, Toast.LENGTH_SHORT).show()
    }
}
