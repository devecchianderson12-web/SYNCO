package com.synco.app

import org.json.JSONArray
import org.json.JSONObject

/** Un botón: lo que se ve y la orden que manda. hold = mantiene la tecla mientras está apretado. */
class Btn(val label: String, val cmd: JSONObject?, val span: Int = 1, val primary: Boolean = false,
          val repeat: Boolean = false, val holdKey: String? = null, val local: String? = null)

/** Fila de botones, o un separador con título (title != null). */
class Row(val buttons: List<Btn>, val title: String? = null)

enum class Kind { MEDIA, TOUCHPAD, KEYBOARD, SCREEN, FILES, TASKS, VOLUME, PERF, TEXT, CLIPBOARD, RUN, POWER, GRID, CUSTOM, CUSTOM_RUN }

class Remote(val id: String, val name: String, val desc: String, val icon: String, val cat: String,
             val kind: Kind, val rows: List<Row> = emptyList(), val proc: List<String> = emptyList())

// --- Pequeño lenguaje para describir órdenes ---
fun cmd(a: String, vararg kv: Pair<String, Any?>): JSONObject = JSONObject().put("a", a).also { o -> kv.forEach { (k, v) -> o.put(k, v) } }
fun key(k: String) = cmd("k", "k" to k)
fun combo(spec: String): JSONObject {
    val parts = spec.split("+").map { it.trim() }
    return if (parts.size == 1) key(parts[0]) else cmd("kc", "keys" to JSONArray(parts))
}
fun appKeys(proc: List<String>, spec: String) =
    if (proc.isEmpty()) combo(spec) else cmd("app", "proc" to JSONArray(proc), "keys" to JSONArray(spec.split("+").map { it.trim() }))

fun b(label: String, spec: String, span: Int = 1, primary: Boolean = false, repeat: Boolean = false) =
    Btn(label, combo(spec), span, primary, repeat)
fun bc(label: String, c: JSONObject, span: Int = 1, primary: Boolean = false, repeat: Boolean = false) = Btn(label, c, span, primary, repeat)
fun row(vararg b: Btn) = Row(b.toList())
fun title(t: String) = Row(emptyList(), t)

object Remotes {
    /** Mando de reproductor: los atajos se mandan a la ventana de ese programa. */
    private fun player(proc: List<String>, play: String, stop: String, prev: String, next: String,
                       back: String, fwd: String, vdown: String, vup: String, mute: String, full: String,
                       extra: List<Row> = emptyList()): List<Row> {
        fun k(label: String, spec: String, span: Int = 1, primary: Boolean = false, repeat: Boolean = false) =
            Btn(label, appKeys(proc, spec), span, primary, repeat)
        return listOf(
            row(k("⏮", prev), k("⏯", play, primary = true), k("⏭", next)),
            row(k("⏪", back, repeat = true), k("⏹", stop), k("⏩", fwd, repeat = true)),
            row(k("🔉", vdown, repeat = true), k("🔇", mute), k("🔊", vup, repeat = true)),
            row(k("⛶ Pantalla completa", full)),
        ) + extra
    }

    private fun web(proc: List<String>, play: String, full: String, mute: String, back: String, fwd: String,
                    extra: List<Row> = emptyList()): List<Row> {
        fun k(label: String, spec: String, span: Int = 1, primary: Boolean = false, repeat: Boolean = false) =
            Btn(label, appKeys(proc, spec), span, primary, repeat)
        return listOf(
            row(k("⏪", back, repeat = true), k("⏯", play, primary = true), k("⏩", fwd, repeat = true)),
            row(k("🔉", "DOWN", repeat = true), k("🔇", mute), k("🔊", "UP", repeat = true)),
            row(k("⛶ Pantalla completa", full), k("Esc", "ESC")),
        ) + extra
    }

    private val browsers = listOf("chrome", "msedge", "firefox", "opera", "brave", "vivaldi")

    private fun browser(proc: List<String>, incognito: String): List<Row> {
        fun k(label: String, spec: String, span: Int = 1, primary: Boolean = false, repeat: Boolean = false) =
            Btn(label, appKeys(proc, spec), span, primary, repeat)
        return listOf(
            row(k("← Atrás", "ALT+LEFT"), k("⟳", "F5", primary = true), k("Adelante →", "ALT+RIGHT")),
            row(k("+ Pestaña", "CTRL+T"), k("✕ Pestaña", "CTRL+W"), k("↺ Reabrir", "CTRL+SHIFT+T")),
            row(k("◀ Pestaña", "CTRL+SHIFT+TAB"), k("Pestaña ▶", "CTRL+TAB")),
            row(k("Dirección", "CTRL+L"), k("Buscar", "CTRL+F"), k("Inicio", "ALT+HOME")),
            row(k("Zoom −", "CTRL+MINUS", repeat = true), k("100%", "CTRL+0"), k("Zoom +", "CTRL+PLUS", repeat = true)),
            row(k("⇞ Pág.", "PGUP", repeat = true), k("Espacio", "SPACE"), k("⇟ Pág.", "PGDN", repeat = true)),
            row(k("Historial", "CTRL+H"), k("Descargas", "CTRL+J"), k("Favorito", "CTRL+D")),
            row(k("Incógnito", incognito), k("⛶", "F11"), k("✕ Ventana", "ALT+F4")),
        )
    }

    val all: List<Remote> by lazy { build() }

    fun byId(id: String): Remote? = all.firstOrNull { it.id == id } ?: custom().firstOrNull { it.id == id }

    /** Mandos personalizados creados por el usuario. */
    fun custom(): List<Remote> {
        val a = Prefs.customRemotes; val out = mutableListOf<Remote>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val btns = o.optJSONArray("buttons") ?: JSONArray()
            val list = (0 until btns.length()).map { j -> customButton(btns.getJSONObject(j)) }
            out += Remote(o.getString("id"), o.optString("name", "Mi mando"), "Mando personalizado", o.optString("icon", "★"), "Personalizados",
                Kind.CUSTOM, list.chunked(3).map { Row(it) })
        }
        return out
    }

    fun customButton(o: JSONObject): Btn {
        val v = o.optString("value")
        return when (o.optString("type")) {
            "keys" -> Btn(o.optString("label"), combo(v.uppercase()))
            "text" -> Btn(o.optString("label"), cmd("txt", "s" to v))
            "run" -> Btn(o.optString("label"), cmd("run", "cmd" to v.substringBefore(" "), "args" to v.substringAfter(" ", "")))
            "cmd" -> Btn(o.optString("label"), cmd("run", "cmd" to "cmd", "args" to v))
            "url" -> Btn(o.optString("label"), cmd("url", "u" to v))
            "http" -> Btn(o.optString("label"), null, local = "http:$v")
            else -> Btn(o.optString("label"), null)
        }
    }

    private fun build(): List<Remote> {
        val l = mutableListOf<Remote>()
        fun add(id: String, name: String, desc: String, icon: String, cat: String, kind: Kind, rows: List<Row> = emptyList()) =
            l.add(Remote(id, name, desc, icon, cat, kind, rows))

        // ---------- Esenciales ----------
        add("basic", "Mouse y teclado", "Touchpad con gestos y teclado completo", "🖱️", "Esenciales", Kind.TOUCHPAD)
        add("media", "Multimedia", "Reproducir, pausar, pistas y volumen para cualquier programa", "⏯️", "Esenciales", Kind.MEDIA)
        add("power", "Energía", "Apagar, reiniciar, suspender, bloquear y encender a distancia", "🔌", "Esenciales", Kind.POWER)
        add("screen", "Pantalla", "Ver la pantalla de la PC y tocar para hacer clic", "🖥️", "Esenciales", Kind.SCREEN)
        add("magnifier", "Lupa", "Controla la lupa de Windows", "🔍", "Esenciales", Kind.GRID, listOf(
            row(bc("🔍−\nAlejar", cmd("mag", "op" to "out"), repeat = true), bc("▲", cmd("mag", "op" to "up"), repeat = true), bc("🔍+\nAcercar", cmd("mag", "op" to "in"), primary = true, repeat = true)),
            row(bc("◀", cmd("mag", "op" to "left"), repeat = true), bc("⊞\nAbrir lupa", cmd("mag", "op" to "start"), primary = true), bc("▶", cmd("mag", "op" to "right"), repeat = true)),
            row(bc("◐\nInvertir", cmd("mag", "op" to "invert")), bc("▼", cmd("mag", "op" to "down"), repeat = true), bc("✕\nCerrar", cmd("mag", "op" to "exit"))),
            row(bc("Completa", cmd("mag", "op" to "full")), bc("Acoplada", cmd("mag", "op" to "dock")), bc("Lente", cmd("mag", "op" to "lens"))),
        ))
        add("volume", "Volumen", "Barra de volumen exacta y silencio", "🔊", "Esenciales", Kind.VOLUME)
        add("keyboard", "Teclado", "Teclado del celular con Ctrl, Alt, Shift y Win", "⌨️", "Esenciales", Kind.KEYBOARD)

        // ---------- Sistema ----------
        add("files", "Archivos", "Explorá las carpetas de la PC y abrí archivos", "📁", "Sistema", Kind.FILES)
        add("tasks", "Administrador de tareas", "Ver programas abiertos, traerlos al frente o cerrarlos", "📋", "Sistema", Kind.TASKS)
        add("perf", "Rendimiento", "CPU, memoria, discos y tiempo encendido", "📈", "Sistema", Kind.PERF)
        add("start", "Iniciar programas", "Abrí programas y carpetas de Windows", "🚀", "Sistema", Kind.RUN)
        add("command", "Comandos", "Ejecutá comandos en la PC", "💻", "Sistema", Kind.CUSTOM_RUN)
        add("text", "Enviar texto", "Escribí en el celular y se tipea en la PC", "✉️", "Sistema", Kind.TEXT)
        add("clipboard", "Portapapeles", "Copiá y pegá entre el celular y la PC", "📎", "Sistema", Kind.CLIPBOARD)
        add("windows", "Windows", "Atajos de Windows: escritorio, ventanas, capturas", "🪟", "Sistema", Kind.GRID, listOf(
            row(b("Inicio", "WIN", primary = true), b("Escritorio", "WIN+D"), b("Explorador", "WIN+E")),
            row(b("Vista tareas", "WIN+TAB"), b("Alt+Tab", "ALT+TAB"), b("Cerrar", "ALT+F4")),
            title("Ventana"),
            row(b("◧ Izq.", "WIN+LEFT"), b("▣ Max.", "WIN+UP"), b("◨ Der.", "WIN+RIGHT")),
            row(b("▁ Minimizar", "WIN+DOWN"), b("Minimizar todo", "WIN+M")),
            title("Escritorios"),
            row(b("◀ Escritorio", "WIN+CTRL+LEFT"), b("+ Nuevo", "WIN+CTRL+D"), b("Escritorio ▶", "WIN+CTRL+RIGHT")),
            title("Herramientas"),
            row(b("Recorte", "WIN+SHIFT+S"), b("Captura", "WIN+PRINTSCREEN"), b("Portapapeles", "WIN+V")),
            row(b("Configuración", "WIN+I"), b("Ajustes rápidos", "WIN+A"), b("Notificaciones", "WIN+N")),
            row(b("Ejecutar", "WIN+R"), b("Menú Win+X", "WIN+X"), b("Emojis", "WIN+PERIOD")),
            row(b("Administrador", "CTRL+SHIFT+ESC"), b("Bloquear", "WIN+L"), b("Proyectar", "WIN+P")),
        ))
        add("monitor", "Monitor", "Apagar la pantalla y elegir cómo se usan los monitores", "🌗", "Sistema", Kind.GRID, listOf(
            row(bc("Apagar pantalla", cmd("pwr", "op" to "monoff"), primary = true)),
            title("Proyectar"),
            row(bc("Solo PC", cmd("run", "cmd" to "DisplaySwitch.exe", "args" to "/internal")), bc("Duplicar", cmd("run", "cmd" to "DisplaySwitch.exe", "args" to "/clone"))),
            row(bc("Extender", cmd("run", "cmd" to "DisplaySwitch.exe", "args" to "/extend")), bc("Solo segunda", cmd("run", "cmd" to "DisplaySwitch.exe", "args" to "/external"))),
            row(bc("Configuración de pantalla", cmd("run", "cmd" to "ms-settings:display"))),
        ))
        add("cdtray", "Bandeja de CD", "Abrir y cerrar la lectora", "💿", "Sistema", Kind.GRID, listOf(
            row(bc("⏏ Abrir", cmd("cd", "op" to "open"), primary = true), bc("Cerrar", cmd("cd", "op" to "close"))),
        ))
        add("pixel", "Color del píxel", "Muestra el color que está bajo el puntero", "🎨", "Sistema", Kind.GRID, listOf(
            row(bc("Leer color bajo el puntero", cmd("pixel"), primary = true)),
        ))

        // ---------- Entrada ----------
        add("navigation", "Navegación", "Flechas, Enter, Esc, Tab y más", "🧭", "Entrada", Kind.GRID, listOf(
            row(b("Esc", "ESC"), b("▲", "UP", primary = true, repeat = true), b("⌫", "BACK", repeat = true)),
            row(b("◀", "LEFT", primary = true, repeat = true), b("OK", "ENTER", primary = true), b("▶", "RIGHT", primary = true, repeat = true)),
            row(b("Tab", "TAB", repeat = true), b("▼", "DOWN", primary = true, repeat = true), b("Menú", "APPS")),
            row(b("Inicio", "HOME"), b("⇞", "PGUP", repeat = true), b("⇟", "PGDN", repeat = true), b("Fin", "END")),
            row(b("Insert", "INSERT"), b("Supr", "DELETE", repeat = true), b("Espacio", "SPACE")),
        ))
        add("numpad", "Teclado numérico", "Números y operaciones", "🔢", "Entrada", Kind.GRID, listOf(
            row(b("Bloq", "NUMLOCK"), b("/", "DIVIDE"), b("*", "MULTIPLY"), b("−", "SUBTRACT")),
            row(b("7", "NUM7"), b("8", "NUM8"), b("9", "NUM9"), b("+", "ADD")),
            row(b("4", "NUM4"), b("5", "NUM5"), b("6", "NUM6"), b("⌫", "BACK", repeat = true)),
            row(b("1", "NUM1"), b("2", "NUM2"), b("3", "NUM3"), b("↵", "ENTER", primary = true)),
            row(b("0", "NUM0", span = 2), b(",", "DECIMAL"), b("Tab", "TAB")),
        ))
        add("fkeys", "Teclas de función", "F1 a F12 y especiales", "🎛️", "Entrada", Kind.GRID,
            (1..12).chunked(4).map { r -> Row(r.map { b("F$it", "F$it") }) } + listOf(
                row(b("Impr Pant", "PRINTSCREEN"), b("Bloq Despl", "SCROLLLOCK"), b("Pausa", "PAUSE")),
            ))
        add("scroll", "Rueda", "Desplazamiento grande y preciso", "📜", "Entrada", Kind.GRID, listOf(
            row(bc("▲ Arriba", cmd("ms", "y" to 120), primary = true, repeat = true)),
            row(bc("◀", cmd("ms", "x" to -120), repeat = true), bc("Clic rueda", cmd("mc", "b" to "m")), bc("▶", cmd("ms", "x" to 120), repeat = true)),
            row(bc("▼ Abajo", cmd("ms", "y" to -120), primary = true, repeat = true)),
            row(b("Zoom −", "CTRL+MINUS", repeat = true), b("Zoom +", "CTRL+PLUS", repeat = true)),
        ))

        // ---------- Presentaciones ----------
        val ppt = listOf("POWERPNT")
        fun pk(label: String, spec: String, span: Int = 1, primary: Boolean = false) = Btn(label, appKeys(ppt, spec), span, primary)
        add("powerpoint", "PowerPoint", "Iniciar y manejar presentaciones", "📊", "Presentaciones", Kind.GRID, listOf(
            row(pk("▶ Desde el inicio", "F5", primary = true), pk("▶ Desde aquí", "SHIFT+F5")),
            row(pk("◀ Anterior", "LEFT"), pk("Siguiente ▶", "RIGHT", primary = true)),
            row(pk("Negro", "B"), pk("Blanco", "W"), pk("Terminar", "ESC")),
            row(pk("Lápiz", "CTRL+P"), pk("Puntero", "CTRL+A"), pk("Borrar tinta", "E")),
            row(pk("Primera", "HOME"), pk("Última", "END")),
        ))
        add("slides", "Presentación web", "Google Slides y otras en el navegador", "🖼️", "Presentaciones", Kind.GRID, listOf(
            row(b("▶ Presentar", "CTRL+F5", primary = true), b("Terminar", "ESC")),
            row(b("◀ Anterior", "LEFT"), b("Siguiente ▶", "RIGHT", primary = true)),
            row(b("Negro", "B"), b("Blanco", "W"), b("Láser", "L")),
        ))
        add("photos", "Fotos", "Visor de fotos de Windows, IrfanView y similares", "📷", "Presentaciones", Kind.GRID, listOf(
            row(b("◀ Anterior", "LEFT"), b("Siguiente ▶", "RIGHT", primary = true)),
            row(b("Zoom −", "CTRL+MINUS", repeat = true), b("Ajustar", "CTRL+0"), b("Zoom +", "CTRL+PLUS", repeat = true)),
            row(b("Girar", "CTRL+R"), b("Pantalla completa", "F11"), b("Presentación", "F5")),
            row(b("Borrar", "DELETE"), b("Esc", "ESC")),
        ))

        // ---------- Reproductores ----------
        add("vlc", "VLC", "Reproductor VLC", "🔶", "Reproductores", Kind.GRID, player(listOf("vlc"), "SPACE", "S", "P", "N",
            "ALT+LEFT", "ALT+RIGHT", "CTRL+DOWN", "CTRL+UP", "M", "F", listOf(
                row(Btn("Más lento", appKeys(listOf("vlc"), "LBRACKET")), Btn("Normal", appKeys(listOf("vlc"), "EQUALS")), Btn("Más rápido", appKeys(listOf("vlc"), "RBRACKET"))),
                row(Btn("Audio", appKeys(listOf("vlc"), "B")), Btn("Subtítulos", appKeys(listOf("vlc"), "V")), Btn("Cuadro", appKeys(listOf("vlc"), "E"))),
            )))
        add("spotify", "Spotify", "Spotify de escritorio", "💚", "Reproductores", Kind.GRID, player(listOf("Spotify"), "SPACE", "SPACE", "CTRL+LEFT", "CTRL+RIGHT",
            "SHIFT+LEFT", "SHIFT+RIGHT", "CTRL+DOWN", "CTRL+UP", "VOLUME_MUTE", "F11", listOf(
                row(Btn("Aleatorio", appKeys(listOf("Spotify"), "CTRL+S")), Btn("Repetir", appKeys(listOf("Spotify"), "CTRL+R")), Btn("Me gusta", appKeys(listOf("Spotify"), "ALT+SHIFT+B"))),
                row(Btn("Buscar", appKeys(listOf("Spotify"), "CTRL+K"))),
            )))
        add("wmp", "Reproductor de Windows", "Windows Media Player", "▶️", "Reproductores", Kind.GRID, player(listOf("wmplayer"), "CTRL+P", "CTRL+S", "CTRL+B", "CTRL+F",
            "CTRL+SHIFT+B", "CTRL+SHIFT+F", "F9", "F10", "F8", "ALT+ENTER"))
        add("mediaplayer", "Multimedia (Windows 11)", "Reproductor multimedia y Películas y TV", "🎞️", "Reproductores", Kind.GRID, player(listOf("Microsoft.Media.Player", "Video.UI"),
            "SPACE", "CTRL+S", "CTRL+B", "CTRL+F", "CTRL+LEFT", "CTRL+RIGHT", "F9", "F10", "F8", "F11"))
        add("mpc", "MPC-HC / MPC-BE", "Media Player Classic", "🎬", "Reproductores", Kind.GRID, player(listOf("mpc-hc64", "mpc-hc", "mpc-be64", "mpc-be"),
            "SPACE", "PERIOD", "PGUP", "PGDN", "LEFT", "RIGHT", "DOWN", "UP", "CTRL+M", "ALT+ENTER"))
        add("potplayer", "PotPlayer", "Daum PotPlayer", "🍯", "Reproductores", Kind.GRID, player(listOf("PotPlayerMini64", "PotPlayerMini"),
            "SPACE", "F4", "PGUP", "PGDN", "LEFT", "RIGHT", "DOWN", "UP", "M", "ENTER", listOf(
                row(Btn("Más lento", appKeys(listOf("PotPlayerMini64", "PotPlayerMini"), "X")), Btn("Normal", appKeys(listOf("PotPlayerMini64", "PotPlayerMini"), "Z")), Btn("Más rápido", appKeys(listOf("PotPlayerMini64", "PotPlayerMini"), "C"))),
            )))
        add("kmplayer", "KMPlayer", "KMPlayer y KMPlayer 64", "🎦", "Reproductores", Kind.GRID, player(listOf("KMPlayer", "KMPlayer64"),
            "SPACE", "CTRL+SPACE", "PGUP", "PGDN", "LEFT", "RIGHT", "DOWN", "UP", "M", "ENTER"))
        add("gom", "GOM Player", "GOM Player", "📼", "Reproductores", Kind.GRID, player(listOf("GOM", "GOM64"),
            "SPACE", "CTRL+SPACE", "PGUP", "PGDN", "LEFT", "RIGHT", "DOWN", "UP", "M", "ENTER"))
        add("bsplayer", "BSPlayer", "BSPlayer", "📀", "Reproductores", Kind.GRID, player(listOf("bsplayer"),
            "C", "V", "B", "N", "LEFT", "RIGHT", "DOWN", "UP", "M", "F"))
        add("foobar", "foobar2000", "foobar2000", "🎧", "Reproductores", Kind.GRID, player(listOf("foobar2000"),
            "MEDIA_PLAY_PAUSE", "MEDIA_STOP", "MEDIA_PREV", "MEDIA_NEXT", "LEFT", "RIGHT", "VOLUME_DOWN", "VOLUME_UP", "VOLUME_MUTE", "F11"))
        add("winamp", "Winamp", "Winamp clásico", "⚡", "Reproductores", Kind.GRID, player(listOf("winamp"),
            "C", "V", "Z", "B", "LEFT", "RIGHT", "DOWN", "UP", "VOLUME_MUTE", "CTRL+F"))
        add("musicbee", "MusicBee", "MusicBee", "🐝", "Reproductores", Kind.GRID, player(listOf("MusicBee"),
            "MEDIA_PLAY_PAUSE", "MEDIA_STOP", "MEDIA_PREV", "MEDIA_NEXT", "CTRL+LEFT", "CTRL+RIGHT", "VOLUME_DOWN", "VOLUME_UP", "VOLUME_MUTE", "F11"))
        add("mediamonkey", "MediaMonkey", "MediaMonkey", "🐒", "Reproductores", Kind.GRID, player(listOf("MediaMonkey"),
            "MEDIA_PLAY_PAUSE", "MEDIA_STOP", "MEDIA_PREV", "MEDIA_NEXT", "CTRL+LEFT", "CTRL+RIGHT", "VOLUME_DOWN", "VOLUME_UP", "VOLUME_MUTE", "F11"))
        add("itunes", "iTunes", "iTunes para Windows", "🍎", "Reproductores", Kind.GRID, player(listOf("iTunes"),
            "SPACE", "SPACE", "CTRL+LEFT", "CTRL+RIGHT", "CTRL+ALT+LEFT", "CTRL+ALT+RIGHT", "CTRL+DOWN", "CTRL+UP", "CTRL+ALT+DOWN", "CTRL+F"))
        add("jriver", "J. River", "J. River Media Center", "🎼", "Reproductores", Kind.GRID, player(listOf("Media Center", "MC"),
            "MEDIA_PLAY_PAUSE", "MEDIA_STOP", "MEDIA_PREV", "MEDIA_NEXT", "LEFT", "RIGHT", "VOLUME_DOWN", "VOLUME_UP", "VOLUME_MUTE", "CTRL+F"))
        add("kodi", "Kodi", "Kodi con teclado", "📡", "Reproductores", Kind.GRID, player(listOf("kodi"),
            "SPACE", "X", "COMMA", "PERIOD", "R", "F", "MINUS", "PLUS", "F8", "TAB", listOf(
                title("Menú"),
                row(Btn("Atrás", appKeys(listOf("kodi"), "BACK")), Btn("▲", appKeys(listOf("kodi"), "UP"), repeat = true), Btn("Info", appKeys(listOf("kodi"), "I"))),
                row(Btn("◀", appKeys(listOf("kodi"), "LEFT"), repeat = true), Btn("OK", appKeys(listOf("kodi"), "ENTER"), primary = true), Btn("▶", appKeys(listOf("kodi"), "RIGHT"), repeat = true)),
                row(Btn("Menú", appKeys(listOf("kodi"), "C")), Btn("▼", appKeys(listOf("kodi"), "DOWN"), repeat = true), Btn("OSD", appKeys(listOf("kodi"), "M"))),
                row(Btn("Subtítulos", appKeys(listOf("kodi"), "T")), Btn("Inicio", appKeys(listOf("kodi"), "ESC")), Btn("Apagar", appKeys(listOf("kodi"), "S"))),
            )))
        add("plex", "Plex", "Plex para Windows y HTPC", "🎟️", "Reproductores", Kind.GRID, player(listOf("Plex", "Plex HTPC"),
            "SPACE", "X", "P", "N", "LEFT", "RIGHT", "MINUS", "PLUS", "M", "F", listOf(
                row(Btn("Atrás", appKeys(listOf("Plex", "Plex HTPC"), "ESC")), Btn("▲", appKeys(listOf("Plex", "Plex HTPC"), "UP")), Btn("OK", appKeys(listOf("Plex", "Plex HTPC"), "ENTER"), primary = true)),
                row(Btn("◀", appKeys(listOf("Plex", "Plex HTPC"), "LEFT")), Btn("▼", appKeys(listOf("Plex", "Plex HTPC"), "DOWN")), Btn("▶", appKeys(listOf("Plex", "Plex HTPC"), "RIGHT"))),
            )))
        add("stremio", "Stremio", "Stremio", "🍿", "Reproductores", Kind.GRID, web(listOf("stremio"), "SPACE", "F", "M", "LEFT", "RIGHT"))

        // ---------- Streaming en el navegador ----------
        add("youtube", "YouTube", "YouTube en el navegador", "📺", "Streaming web", Kind.GRID, web(browsers, "K", "F", "M", "J", "L", listOf(
            row(b("◀ Anterior", "SHIFT+P"), b("Siguiente ▶", "SHIFT+N")),
            row(b("Más lento", "SHIFT+COMMA"), b("Subtítulos", "C"), b("Más rápido", "SHIFT+PERIOD")),
            row(b("Cine", "T"), b("Minirreproductor", "I")),
        )))
        add("netflix", "Netflix", "Netflix en el navegador o la app", "🎥", "Streaming web", Kind.GRID, web(browsers + "Netflix", "SPACE", "F", "M", "LEFT", "RIGHT", listOf(
            row(b("Saltar intro", "S")),
        )))
        add("prime", "Prime Video", "Amazon Prime Video", "📦", "Streaming web", Kind.GRID, web(browsers + "PrimeVideo", "SPACE", "F", "M", "LEFT", "RIGHT"))
        add("disney", "Disney+", "Disney+ en el navegador", "🏰", "Streaming web", Kind.GRID, web(browsers, "SPACE", "F", "M", "LEFT", "RIGHT"))
        add("max", "Max / HBO", "Max en el navegador", "🎭", "Streaming web", Kind.GRID, web(browsers, "SPACE", "F", "M", "LEFT", "RIGHT"))
        add("twitch", "Twitch", "Twitch en el navegador", "👾", "Streaming web", Kind.GRID, web(browsers, "SPACE", "F", "M", "LEFT", "RIGHT", listOf(
            row(b("Modo cine", "ALT+T")),
        )))
        add("crunchyroll", "Crunchyroll", "Crunchyroll en el navegador", "🍥", "Streaming web", Kind.GRID, web(browsers, "SPACE", "F", "M", "LEFT", "RIGHT"))
        add("hulu", "Hulu", "Hulu en el navegador", "💠", "Streaming web", Kind.GRID, web(browsers, "SPACE", "F", "M", "LEFT", "RIGHT"))
        add("soundcloud", "SoundCloud", "SoundCloud en el navegador", "☁️", "Streaming web", Kind.GRID, listOf(
            row(b("⏮", "SHIFT+LEFT"), b("⏯", "SPACE", primary = true), b("⏭", "SHIFT+RIGHT")),
            row(b("🔉", "SHIFT+DOWN", repeat = true), b("🔇", "M"), b("🔊", "SHIFT+UP", repeat = true)),
            row(b("Me gusta", "L"), b("Repetir", "R")),
        ))

        // ---------- Navegadores ----------
        add("chrome", "Chrome", "Google Chrome", "🌐", "Navegadores", Kind.GRID, browser(listOf("chrome"), "CTRL+SHIFT+N"))
        add("edge", "Edge", "Microsoft Edge", "🌀", "Navegadores", Kind.GRID, browser(listOf("msedge"), "CTRL+SHIFT+N"))
        add("firefox", "Firefox", "Mozilla Firefox", "🦊", "Navegadores", Kind.GRID, browser(listOf("firefox"), "CTRL+SHIFT+P"))
        add("opera", "Opera", "Opera y Opera GX", "⭕", "Navegadores", Kind.GRID, browser(listOf("opera"), "CTRL+SHIFT+N"))
        add("brave", "Brave", "Brave", "🦁", "Navegadores", Kind.GRID, browser(listOf("brave"), "CTRL+SHIFT+N"))

        // ---------- Otros programas ----------
        val zoom = listOf("Zoom")
        fun zk(label: String, spec: String, primary: Boolean = false) = Btn(label, appKeys(zoom, spec), primary = primary)
        add("zoom", "Zoom", "Reuniones de Zoom", "📹", "Programas", Kind.GRID, listOf(
            row(zk("🎙 Micrófono", "ALT+A", true), zk("📷 Cámara", "ALT+V", true)),
            row(zk("Compartir", "ALT+S"), zk("Grabar", "ALT+R"), zk("Chat", "ALT+H")),
            row(zk("Participantes", "ALT+U"), zk("Levantar mano", "ALT+Y"), zk("Pantalla completa", "ALT+F")),
            row(zk("Salir de la reunión", "ALT+Q")),
        ))
        add("teams", "Teams", "Microsoft Teams", "👥", "Programas", Kind.GRID, listOf(
            row(b("🎙 Micrófono", "CTRL+SHIFT+M", primary = true), b("📷 Cámara", "CTRL+SHIFT+O", primary = true)),
            row(b("Compartir", "CTRL+SHIFT+E"), b("Levantar mano", "CTRL+SHIFT+K"), b("Colgar", "CTRL+SHIFT+H")),
        ))
        val anki = listOf("anki")
        add("anki", "Anki", "Repasar tarjetas", "🗂️", "Programas", Kind.GRID, listOf(
            row(Btn("Mostrar respuesta", appKeys(anki, "SPACE"), primary = true)),
            row(Btn("1 Otra vez", appKeys(anki, "1")), Btn("2 Difícil", appKeys(anki, "2")), Btn("3 Bien", appKeys(anki, "3")), Btn("4 Fácil", appKeys(anki, "4"))),
            row(Btn("Deshacer", appKeys(anki, "CTRL+Z")), Btn("Editar", appKeys(anki, "E")), Btn("Marcar", appKeys(anki, "SHIFT+8"))),
        ))
        val blender = listOf("blender")
        fun bk(label: String, spec: String, primary: Boolean = false) = Btn(label, appKeys(blender, spec), primary = primary)
        add("blender", "Blender", "Vistas del teclado numérico para Blender", "🧊", "Programas", Kind.GRID, listOf(
            row(bk("7 Arriba", "NUM7"), bk("8 ▲", "NUM8"), bk("9 Opuesta", "NUM9")),
            row(bk("4 ◀", "NUM4"), bk("5 Persp.", "NUM5"), bk("6 ▶", "NUM6")),
            row(bk("1 Frente", "NUM1"), bk("2 ▼", "NUM2"), bk("3 Lado", "NUM3")),
            row(bk("0 Cámara", "NUM0", true), bk(". Centrar", "DECIMAL"), bk("/ Local", "DIVIDE")),
            row(bk("Zoom −", "SUBTRACT"), bk("Zoom +", "ADD")),
            row(bk("Ctrl+1 Atrás", "CTRL+NUM1"), bk("Ctrl+3 Lado opuesto", "CTRL+NUM3"), bk("Ctrl+7 Abajo", "CTRL+NUM7")),
        ))
        add("game", "Juego (WASD)", "Teclas que se mantienen: caminar, saltar, agacharse", "🎮", "Programas", Kind.GRID, listOf(
            row(Btn("Q", null, holdKey = "Q"), Btn("W", null, holdKey = "W", primary = true), Btn("E", null, holdKey = "E")),
            row(Btn("A", null, holdKey = "A", primary = true), Btn("S", null, holdKey = "S", primary = true), Btn("D", null, holdKey = "D", primary = true)),
            row(Btn("Shift", null, holdKey = "SHIFT"), Btn("Espacio", null, holdKey = "SPACE", span = 2), Btn("Ctrl", null, holdKey = "CTRL")),
            row(Btn("Esc", combo("ESC")), Btn("Tab", null, holdKey = "TAB"), Btn("F", null, holdKey = "F"), Btn("R", null, holdKey = "R")),
        ))

        // ---------- Personalizados (plantillas) ----------
        add("custom_new", "Crear mando", "Armá tu propio mando con teclas, textos, comandos, páginas o pedidos HTTP", "➕", "Personalizados", Kind.CUSTOM)
        return l
    }

    val categories = listOf("Esenciales", "Sistema", "Entrada", "Presentaciones", "Reproductores", "Streaming web", "Navegadores", "Programas", "Personalizados")
    val categoryIcons = mapOf("Esenciales" to "⭐", "Sistema" to "🛠", "Entrada" to "⌨", "Presentaciones" to "📊", "Reproductores" to "🎬",
        "Streaming web" to "📺", "Navegadores" to "🌐", "Programas" to "🧩", "Personalizados" to "✏")

    /** Color propio de cada mando: el ícono se ve sobre un fondo de su color, distinto del celeste de la interfaz. */
    private val hues = intArrayOf(0xFFEF5350.toInt(), 0xFFAB47BC.toInt(), 0xFF5C6BC0.toInt(), 0xFF26A69A.toInt(), 0xFF66BB6A.toInt(),
        0xFFFFCA28.toInt(), 0xFFFF7043.toInt(), 0xFFEC407A.toInt(), 0xFF8D6E63.toInt(), 0xFF78909C.toInt(), 0xFF9CCC65.toInt(), 0xFFFFA726.toInt())
    private val fixed = mapOf("basic" to 0xFF78909C.toInt(), "media" to 0xFFEC407A.toInt(), "power" to 0xFFEF5350.toInt(),
        "screen" to 0xFF26A69A.toInt(), "magnifier" to 0xFF5C6BC0.toInt(), "volume" to 0xFFFFA726.toInt(), "keyboard" to 0xFFAB47BC.toInt())
    fun colorOf(id: String): Int = fixed[id] ?: hues[(id.hashCode() and 0x7fffffff) % hues.size]

    /** Mandos que se muestran como mosaicos que llenan la pantalla. */
    val tiled = setOf("magnifier")
}
