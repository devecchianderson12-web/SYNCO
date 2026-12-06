package com.synco.app

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * Pantalla principal: lista de mandos elegidos, catálogo para agregar o quitar mandos,
 * servidores (guardados y encontrados en la red), preferencias y estado. Menú lateral para moverse.
 */
class MainActivity : Activity() {
    private enum class Screen { MANDOS, CATALOGO, CATEGORIA, SERVIDORES, AJUSTES, ESTADO }

    private lateinit var barHolder: FrameLayout
    private lateinit var banner: TextView
    private lateinit var content: FrameLayout
    private lateinit var bottomHolder: FrameLayout
    private lateinit var drawer: FrameLayout
    private var screen = Screen.MANDOS
    private var category = ""
    private var catScroll: android.widget.ScrollView? = null
    private var keepScroll = 0
    private var update: Updater.Found? = null
    private val stateL: () -> Unit = {
        banner.paintConn()
        if (Conn.state == Conn.State.NEED_PIN) askPin()
        if (Conn.state == Conn.State.OFF) Conn.autoFind()
        if (screen == Screen.SERVIDORES || screen == Screen.ESTADO) show(screen)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Prefs.init(this); Pal.apply(this)
        window.statusBarColor = Pal.surface; window.navigationBarColor = Pal.surface
        if (!Pal.dark) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
        build()
        Conn.onState(stateL)
        // Sin PIN ni pasos: se conecta a la última PC o busca una en la red.
        if (!Prefs.autoConnect || !Conn.connectLast()) Conn.autoFind(force = true)
        show(Screen.MANDOS)
        if (intent?.getBooleanExtra("drawer", false) == true) openDrawer()
        Thread { val f = Updater.check(); if (f != null) runOnUiThread { update = f; if (screen == Screen.MANDOS) show(Screen.MANDOS) } }.start()
    }

    override fun onNewIntent(i: Intent?) {
        super.onNewIntent(i)
        if (i?.getBooleanExtra("drawer", false) == true) openDrawer()
    }

    override fun onDestroy() { Conn.offState(stateL); super.onDestroy() }

    override fun onResume() {
        super.onResume()
        banner.paintConn()
        if (screen == Screen.MANDOS) show(Screen.MANDOS)
    }

    @Deprecated("Navegación hacia atrás simple")
    override fun onBackPressed() {
        when {
            drawer.visibility == View.VISIBLE -> closeDrawer()
            screen == Screen.CATEGORIA -> show(Screen.CATALOGO)
            screen != Screen.MANDOS -> show(Screen.MANDOS)
            else -> super.onBackPressed()
        }
    }

    private fun build() {
        val root = FrameLayout(this).apply { setBackgroundColor(Pal.bg) }
        val main = column()
        barHolder = FrameLayout(this)
        main.add(barHolder)
        banner = connBanner { if (Conn.state == Conn.State.NEED_PIN) askPin() else show(Screen.SERVIDORES) }
        main.add(banner)
        content = FrameLayout(this)
        main.add(content, h = 0, weight = 1f)
        bottomHolder = FrameLayout(this)
        main.add(bottomHolder)
        root.addView(main, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        drawer = buildDrawer()
        root.addView(drawer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setSafeContent(root)
        banner.paintConn()
    }

    private fun show(s: Screen) {
        screen = s
        barHolder.removeAllViews(); content.removeAllViews(); bottomHolder.removeAllViews()
        val back = { onBackPressed() }
        when (s) {
            Screen.MANDOS -> {
                barHolder.fill(appBar("☰", { openDrawer() }, "Mandos"))
                content.fill(remotesScreen())
                bottomHolder.fill(bottomBar(listOf(
                    Triple("🔄", false) { Conn.server?.let { Conn.connect(it) } ?: Conn.autoFind(force = true) },
                    Triple("🖥", false) { show(Screen.SERVIDORES) },
                    Triple("🎙", false) { startVoice() },
                )))
            }
            Screen.CATALOGO -> {
                barHolder.fill(appBar("←", back, "Agregar mandos"))
                content.fill(catalogScreen())
                bottomHolder.fill(textBar(listOf(
                    "Seleccionar todo" to { Prefs.selected = Prefs.selected + allRemotes().map { it.id }.filter { it != "custom_new" }; show(Screen.CATALOGO) },
                    "Quitar todo" to { Prefs.selected = emptyList(); show(Screen.CATALOGO) },
                )))
            }
            Screen.CATEGORIA -> {
                barHolder.fill(appBar("←", back, category))
                content.fill(categoryScreen(category))
                val ids = allRemotes().filter { it.cat == category && it.id != "custom_new" }.map { it.id }
                bottomHolder.fill(textBar(listOf(
                    "Volver" to { show(Screen.CATALOGO) },
                    "Todos" to { Prefs.selected = Prefs.selected + ids; show(Screen.CATEGORIA) },
                    "Ninguno" to { Prefs.selected = Prefs.selected - ids.toSet(); show(Screen.CATEGORIA) },
                )))
            }
            Screen.SERVIDORES -> {
                barHolder.fill(appBar("←", back, "Servidores", listOf("+" to { addManual() }, "🗑" to { removeServers() })))
                content.fill(serversScreen())
            }
            Screen.AJUSTES -> {
                barHolder.fill(appBar("←", back, "Preferencias"))
                content.fill(settingsScreen())
            }
            Screen.ESTADO -> {
                barHolder.fill(appBar("←", back, "Estado"))
                content.fill(statusScreen())
            }
        }
    }

    private fun allRemotes() = Remotes.all + Remotes.custom()

    private fun header(t: String) = label(t.uppercase(), 13f, Pal.accent, true).apply { setPadding(dp(18), dp(18), dp(18), dp(6)); letterSpacing = 0.05f }

    private fun pressable(v: View) { v.isClickable = true; v.background = RippleDrawable(ColorStateList.valueOf(Pal.line), null, rounded(Color.WHITE, 0f)) }

    // ---------------- Mandos elegidos ----------------
    private fun remotesScreen(): View {
        val frame = FrameLayout(this)
        val col = column().apply { setPadding(dp(12), dp(8), dp(12), dp(96)) }
        update?.let { f ->
            val c = card(false).apply { gravity = Gravity.CENTER_VERTICAL }
            c.add(label("Hay una versión nueva (${f.tag})", 15f, Pal.text, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            c.add(button("Actualizar", true) { Updater.install(this, f) }, ViewGroup.LayoutParams.WRAP_CONTENT)
            col.add(c, top = 4)
        }
        val all = allRemotes()
        val list = Prefs.selected.mapNotNull { id -> all.firstOrNull { it.id == id } }
        if (list.isEmpty()) col.add(label("No hay mandos en la lista. Tocá + para agregar.", 15f, Pal.muted).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(40), dp(16), 0) })
        for (r in list) col.add(remoteCard(r), top = 8)
        frame.fill(scroll(col))
        val fab = label("+", 30f, Pal.onAccent, true).apply {
            gravity = Gravity.CENTER; background = rounded(Pal.accent, dp(30).toFloat()); elevation = dp(6).toFloat()
            isClickable = true; setOnClickListener { vibrate(); show(Screen.CATALOGO) }
        }
        frame.addView(fab, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(20), dp(20)) })
        return frame
    }

    private fun remoteCard(r: Remote): View {
        val c = card(false).apply { gravity = Gravity.CENTER_VERTICAL; isClickable = true; setPadding(dp(12), dp(12), dp(14), dp(12)) }
        val icon = label(r.icon, 22f, Pal.onAccent).apply { gravity = Gravity.CENTER; background = rounded(Pal.accent, dp(24).toFloat()) }
        c.add(icon, dp(48), dp(48))
        val t = column().apply { setPadding(dp(14), 0, 0, 0) }
        t.add(label(r.name, 17f, Pal.text, true))
        if (Prefs.showDescriptions) t.add(label(r.desc, 13f, Pal.muted).apply { maxLines = 2 })
        c.add(t, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        c.setOnClickListener { vibrate(); open(r) }
        c.setOnLongClickListener { remoteMenu(r); true }
        return c
    }

    private fun open(r: Remote) {
        if (r.id == "custom_new") { CustomEditor.create(this) { show(screen) }; return }
        startActivity(Intent(this, RemoteActivity::class.java).putExtra("id", r.id))
    }

    private fun remoteMenu(r: Remote) {
        val opts = mutableListOf("Subir", "Bajar", "Crear atajo en el inicio", "Quitar de Mandos")
        if (r.kind == Kind.CUSTOM) { opts += "Editar"; opts += "Borrar" }
        choose(r.name, opts) { i ->
            val l = Prefs.selected.toMutableList(); val k = l.indexOf(r.id)
            when (opts[i]) {
                "Subir" -> if (k > 0) { l.removeAt(k); l.add(k - 1, r.id); Prefs.selected = l }
                "Bajar" -> if (k >= 0 && k < l.size - 1) { l.removeAt(k); l.add(k + 1, r.id); Prefs.selected = l }
                "Crear atajo en el inicio" -> Shortcuts.pinRemote(this, r)
                "Quitar de Mandos" -> Prefs.selected = l - r.id
                "Editar" -> CustomEditor.edit(this, r.id) { show(Screen.MANDOS) }
                "Borrar" -> { CustomEditor.delete(r.id); Prefs.selected = l - r.id }
            }
            show(Screen.MANDOS)
        }
    }

    // ---------------- Catálogo ----------------
    private fun catalogScreen(): View {
        val all = allRemotes()
        val tiles = Remotes.categories.filter { c -> all.any { it.cat == c } }.map { c ->
            val inCat = all.filter { it.cat == c && it.id != "custom_new" }
            val n = inCat.count { Prefs.isSelected(it.id) }
            tile(Remotes.categoryIcons[c] ?: "•", c, if (inCat.isEmpty()) "Creá tus propios mandos" else "$n de ${inCat.size} en Mandos") { category = c; show(Screen.CATEGORIA) }
        }
        val col = column().apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }
        col.add(label("Elegí una categoría y tocá los mandos que querés tener a mano.", 14f, Pal.muted).apply { setPadding(dp(8), dp(4), dp(8), dp(8)) })
        col.add(grid(tiles))
        return scroll(col)
    }

    private fun categoryScreen(cat: String): View {
        val tiles = allRemotes().filter { it.cat == cat }.map { r ->
            tile(r.icon, r.name, r.desc, Prefs.isSelected(r.id)) {
                if (r.id == "custom_new") CustomEditor.create(this) { show(Screen.CATEGORIA) }
                else {
                    // Mantiene la posición de la lista al marcar o desmarcar.
                    Prefs.toggleSelected(r.id); keepScroll = catScroll?.scrollY ?: 0; show(Screen.CATEGORIA)
                }
            }
        }
        val col = column().apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }
        col.add(grid(tiles))
        val sc = scroll(col)
        catScroll = sc
        val y = keepScroll; keepScroll = 0
        if (y > 0) sc.post { sc.scrollTo(0, y) }
        return sc
    }

    // ---------------- Servidores ----------------
    private fun serversScreen(): View {
        val col = column().apply { setPadding(0, 0, 0, dp(16)) }
        col.add(header("Servidores guardados"))
        val saved = Prefs.servers
        if (saved.isEmpty()) col.add(label("No se agregaron servidores.", 15f, Pal.muted).apply { setPadding(dp(18), dp(6), dp(18), dp(6)) })
        for (s in saved) col.add(serverRow(s, true))
        col.add(header("Buscar servidores"))
        val found = column()
        col.add(found)
        found.add(label("Buscando en la red…", 15f, Pal.muted).apply { setPadding(dp(18), dp(6), dp(18), dp(6)) })
        Thread {
            val l = Discovery.search()
            runOnUiThread {
                if (screen != Screen.SERVIDORES) return@runOnUiThread
                found.removeAllViews()
                val fresh = l.filter { f -> saved.none { it.id == f.id && it.host == f.host } }
                if (fresh.isEmpty()) found.add(label(if (l.isEmpty()) "No se encontró ninguna PC. Abrí SYNCO Receptor en la PC y fijate que estén en la misma red Wi-Fi." else "No hay otras PC en la red.", 14f, Pal.muted).apply { setPadding(dp(18), dp(6), dp(18), dp(6)) })
                for (s in fresh) found.add(serverRow(s, false))
                val again = button("Buscar de nuevo") { show(Screen.SERVIDORES) }
                found.add(again)
                (again.layoutParams as LinearLayout.LayoutParams).setMargins(dp(16), dp(12), dp(16), 0)
            }
        }.start()
        return scroll(col)
    }

    private fun isCurrent(s: Server) = Prefs.lastServer.isNotEmpty() && (s.id == Prefs.lastServer || s.host == Prefs.lastServer)

    private fun serverRow(s: Server, saved: Boolean): View {
        val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(10)) }
        pressable(r)
        val live = isCurrent(s) && Conn.connected
        r.add(label(if (live) "📶" else "🖥", 22f, Pal.text), dp(40))
        val t = column().apply { setPadding(dp(12), 0, 0, 0) }
        t.add(label(s.name.ifEmpty { s.host }, 17f, Pal.text, true))
        val st = if (live) "  ·  conectado" else if (isCurrent(s) && Conn.state == Conn.State.CONNECTING) "  ·  conectando…" else ""
        t.add(label("${s.host}:${s.port}$st", 13f, Pal.muted))
        r.add(t, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        if (saved) {
            val on = isCurrent(s)
            r.add(label(if (on) "◉" else "○", 22f, if (on) Pal.accent else Pal.muted).apply { gravity = Gravity.CENTER }, dp(40))
        }
        r.setOnClickListener { vibrate(); Conn.connect(s); show(Screen.SERVIDORES) }
        r.setOnLongClickListener {
            choose(s.name.ifEmpty { s.host }, listOf("Conectar", "Encender (Wake on LAN)", "Editar")) { i ->
                when (i) {
                    0 -> { Conn.connect(s); show(Screen.SERVIDORES) }
                    1 -> wake(s)
                    2 -> editServer(s)
                }
            }
            true
        }
        return r
    }

    private fun wake(s: Server) = Thread {
        val ok = Wol.wake(Prefs.servers.firstOrNull { it.id == s.id } ?: s)
        runOnUiThread { Toast.makeText(this, if (ok) "Señal de encendido enviada" else "Falta la dirección MAC (conectate una vez con la PC prendida)", Toast.LENGTH_LONG).show() }
    }.start()

    private fun removeServers() {
        val l = Prefs.servers
        if (l.isEmpty()) { Toast.makeText(this, "No hay servidores guardados", Toast.LENGTH_SHORT).show(); return }
        val box = column(); val chosen = mutableSetOf<String>()
        for (s in l) {
            val name = s.name.ifEmpty { s.host }
            val v = button("○  $name").apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }
            v.setOnClickListener {
                vibrate()
                if (!chosen.add(s.id)) chosen.remove(s.id)
                val on = s.id in chosen
                v.text = (if (on) "◉  " else "○  ") + name
                v.background = rounded(if (on) Pal.accent else Pal.surface2, dp(18).toFloat(), if (on) 0 else dp(1), Pal.line)
                v.setTextColor(if (on) Pal.onAccent else Pal.text)
            }
            box.add(v, top = 6)
        }
        dialog("Quitar servidor(es)", box, "Quitar", {
            for (id in chosen) { if (Conn.server?.id == id) Conn.disconnect(); Prefs.remove(id) }
            if (Prefs.servers.none { isCurrent(it) }) Prefs.lastServer = ""
            show(Screen.SERVIDORES)
        })
    }

    private fun addManual() {
        val box = column()
        val ip = input("IP de la PC (ej. 192.168.1.20)")
        box.add(ip)
        dialog("Agregar servidor", box, "Conectar", {
            val h = ip.text.toString().trim()
            if (h.isNotEmpty()) { Conn.connect(Server("", h, h)); show(Screen.SERVIDORES) }
        })
    }

    private fun editServer(s: Server) {
        val box = column()
        val name = input("Nombre", s.name); val host = input("IP", s.host)
        val macs = input("MAC para encender (AA:BB:CC:DD:EE:FF)", s.macs.joinToString(","))
        val wan = input("Dirección pública para encender desde afuera (opcional)", s.wanHost)
        listOf(name, host, macs, wan).forEach { box.add(it, top = 8) }
        dialog("Editar servidor", box, "Guardar", {
            s.name = name.text.toString(); s.host = host.text.toString().trim()
            s.macs = macs.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
            s.wanHost = wan.text.toString().trim()
            Prefs.upsert(s); show(Screen.SERVIDORES)
        })
    }

    // Solo si en la PC se activó «Pedir PIN» (por defecto no se pide).
    private var pinDialogOpen = false
    private fun askPin() {
        if (pinDialogOpen) return
        val s = Conn.server ?: return
        pinDialogOpen = true
        val box = column()
        box.add(label("En ${s.name} está activado «Pedir PIN». Escribí el que muestra la ventana de SYNCO Receptor.", 14f, Pal.muted))
        val pin = input("PIN", number = true)
        box.add(pin, top = 10)
        val d = dialog("PIN de conexión", box, "Conectar", { Conn.connect(s, pin.text.toString().trim()) })
        d.setOnDismissListener { pinDialogOpen = false }
    }

    // ---------------- Menú lateral ----------------
    private fun buildDrawer(): FrameLayout {
        val d = FrameLayout(this).apply { visibility = View.GONE; setBackgroundColor(Color.argb(140, 0, 0, 0)); isClickable = true; setOnClickListener { closeDrawer() } }
        val panel = column().apply { setBackgroundColor(Pal.surface); isClickable = true; tag = "panel" }
        val head = row().apply {
            gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Pal.accent); setPadding(dp(18), dp(22), dp(14), dp(18)); isClickable = true; tag = "head"
            setOnClickListener { vibrate(); pickServer() }
        }
        panel.add(head)
        val items = column()
        fun item(icon: String, text: String, act: () -> Unit) {
            val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(13), dp(18), dp(13)) }
            pressable(r)
            r.setOnClickListener { vibrate(); closeDrawer(); act() }
            r.add(label(icon, 18f, Pal.text).apply { gravity = Gravity.CENTER }, dp(34))
            r.add(label(text, 16f, Pal.text, true).apply { setPadding(dp(14), 0, 0, 0) }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            items.add(r)
        }
        fun sep(t: String) {
            items.add(View(this).apply { setBackgroundColor(Pal.line) }, h = dp(1), top = 6)
            items.add(label(t, 13f, Pal.muted, true).apply { setPadding(dp(18), dp(12), dp(18), dp(4)) })
        }
        item("🎛", "Mandos") { show(Screen.MANDOS) }
        item("🖥", "Servidores") { show(Screen.SERVIDORES) }
        sep("Personalizar")
        item("⚙", "Preferencias") { show(Screen.AJUSTES) }
        item("▦", "Widgets") { addWidget() }
        item("⚡", "Acciones rápidas") { quickActions() }
        sep("Otros")
        item("↗", "Compartir") { share() }
        item("ⓘ", "Estado") { show(Screen.ESTADO) }
        item("🚪", "Salir") { Conn.disconnect(); finishAffinity() }
        panel.add(scroll(items), h = 0, weight = 1f)
        d.addView(panel, FrameLayout.LayoutParams(dp(290), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
        return d
    }

    private fun paintDrawerHead() {
        val head = drawer.findViewWithTag<LinearLayout>("head") ?: return
        head.removeAllViews()
        val s = Conn.server ?: Prefs.servers.firstOrNull { isCurrent(it) }
        head.add(label(if (Conn.connected) "📶" else "○", 18f, Pal.onAccent), ViewGroup.LayoutParams.WRAP_CONTENT)
        val t = column().apply { setPadding(dp(12), 0, 0, 0) }
        t.add(label(s?.let { it.name.ifEmpty { it.host } } ?: "Sin servidor", 18f, Pal.onAccent, true))
        t.add(label(if (Conn.connected) "Conectado" else "Tocá para elegir una PC", 13f, Pal.onAccent))
        head.add(t, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        head.add(label("▾", 20f, Pal.onAccent), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun openDrawer() {
        paintDrawerHead()
        val panel = drawer.findViewWithTag<View>("panel")
        drawer.visibility = View.VISIBLE; drawer.alpha = 0f
        drawer.animate().alpha(1f).setDuration(160).start()
        panel.translationX = -dp(290).toFloat()
        panel.animate().translationX(0f).setDuration(200).start()
    }

    private fun closeDrawer() {
        val panel = drawer.findViewWithTag<View>("panel")
        panel.animate().translationX(-dp(290).toFloat()).setDuration(180).start()
        drawer.animate().alpha(0f).setDuration(180).withEndAction { drawer.visibility = View.GONE }.start()
    }

    private fun pickServer() {
        val l = Prefs.servers
        if (l.isEmpty()) { closeDrawer(); show(Screen.SERVIDORES); return }
        choose("Elegí la PC", l.map { (if (isCurrent(it)) "◉  " else "○  ") + it.name.ifEmpty { it.host } } + "Administrar servidores…") { i ->
            closeDrawer()
            if (i < l.size) Conn.connect(l[i]) else show(Screen.SERVIDORES)
        }
    }

    private fun addWidget() {
        val m = getSystemService(AppWidgetManager::class.java)
        if (m != null && m.isRequestPinAppWidgetSupported) m.requestPinAppWidget(ComponentName(this, MediaWidget::class.java), null, null)
        else Toast.makeText(this, "Mantené apretado el escritorio → Widgets → SYNCO", Toast.LENGTH_LONG).show()
    }

    private fun quickActions() {
        val box = column()
        val sw = button("")
        fun paint() {
            val on = Prefs.quickActions
            sw.text = if (on) "Botones en notificaciones: Sí" else "Botones en notificaciones: No"
            sw.background = rounded(if (on) Pal.accent else Pal.surface2, dp(18).toFloat(), if (on) 0 else dp(1), Pal.line)
            sw.setTextColor(if (on) Pal.onAccent else Pal.text)
        }
        paint()
        sw.setOnClickListener { vibrate(); Prefs.quickActions = !Prefs.quickActions; paint(); QuickActions.refresh(this) }
        box.add(sw)
        box.add(button("Elegir botones (${Prefs.quickList.size}/5)") { pickQuick() }, top = 8)
        dialog("Acciones rápidas", box, "Listo", cancel = null)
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
        dialog("Hasta 5 botones", box, "Guardar", { Prefs.quickList = chosen; QuickActions.refresh(this) })
    }

    private fun share() {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "SYNCO: controlá tu PC desde el celular — https://github.com/devecchianderson12-web/SYNCO/releases/latest"), "Compartir"))
    }

    // ---------------- Estado ----------------
    private fun statusScreen(): View {
        val col = column().apply { setPadding(dp(14), dp(10), dp(14), dp(14)) }
        val c = card()
        val s = Conn.server
        val info = Conn.info
        fun line(k: String, v: String) {
            val r = row(); r.add(label(k, 15f, Pal.muted), dp(120)); r.add(label(v, 15f, Pal.text, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); c.add(r, top = 6)
        }
        line("Conexión", when (Conn.state) { Conn.State.ON -> "Conectado"; Conn.State.CONNECTING -> "Conectando…"; Conn.State.NEED_PIN -> "Falta el PIN"; Conn.State.OFF -> "Sin conexión" })
        line("PC", s?.let { it.name.ifEmpty { it.host } } ?: "—")
        line("Dirección", s?.let { "${it.host}:${it.port}" } ?: "—")
        line("Sistema", info?.optString("os")?.ifEmpty { null } ?: "—")
        line("Monitores", info?.optInt("monitors")?.takeIf { it > 0 }?.toString() ?: "—")
        line("Receptor", info?.optString("ver")?.ifEmpty { null }?.let { "v$it" } ?: "—")
        line("App", "v${BuildConfig.VERSION_NAME}")
        col.add(c)
        col.add(button("Reconectar") { Conn.server?.let { Conn.connect(it) } ?: Conn.autoFind(force = true) }, top = 12)
        col.add(button("Buscar actualizaciones", true) {
            Thread { val f = Updater.check(); runOnUiThread { if (f != null) { update = f; Updater.install(this, f) } else Toast.makeText(this, "Ya tenés la última versión", Toast.LENGTH_SHORT).show() } }.start()
        }, top = 8)
        return scroll(col)
    }

    // ---------------- Preferencias ----------------
    private fun settingsScreen(): View {
        val col = column().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        fun group(t: String): LinearLayout {
            col.add(label(t, 14f, Pal.muted, true).apply { setPadding(dp(6), 0, 0, 0) }, top = 16)
            val c = card(); col.add(c, top = 8); return c
        }
        fun toggle(parent: LinearLayout, text: String, get: () -> Boolean, set: (Boolean) -> Unit) {
            val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
            r.add(label(text, 15f), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val sw = label("", 14f, Pal.onAccent, true).apply { gravity = Gravity.CENTER; setPadding(dp(14), dp(6), dp(14), dp(6)) }
            fun paint() {
                val on = get(); sw.text = if (on) "Sí" else "No"
                sw.setTextColor(if (on) Pal.onAccent else Pal.text)
                sw.background = rounded(if (on) Pal.accent else Pal.surface2, dp(16).toFloat(), if (on) 0 else dp(1), Pal.line)
            }
            paint(); sw.setOnClickListener { vibrate(); set(!get()); paint() }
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

        val extra = group("Más")
        extra.add(button("Escribir acción en etiqueta NFC") { startActivity(Intent(this, RemoteActivity::class.java).putExtra("id", "nfc")) })
        extra.add(label("Versión ${BuildConfig.VERSION_NAME}", 13f, Pal.muted).apply { setPadding(dp(4), dp(10), 0, 0); typeface = Typeface.DEFAULT })
        return scroll(col)
    }

    @Deprecated("Uso simple de resultados")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        handleVoice(req, res, data)
    }
}
