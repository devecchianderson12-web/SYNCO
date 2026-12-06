package com.synco.app

import org.json.JSONObject
import java.text.Normalizer

/** Convierte una frase dicha en español en una orden para la PC. Devuelve (orden, descripción) o null. */
object Voice {
    class Result(val cmd: JSONObject?, val text: String, val openRemote: String? = null)

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").trim()

    private val numbers = mapOf("diez" to 10, "veinte" to 20, "treinta" to 30, "cuarenta" to 40, "cincuenta" to 50,
        "sesenta" to 60, "setenta" to 70, "ochenta" to 80, "noventa" to 90, "cien" to 100, "cero" to 0)

    fun parse(raw: String): Result? {
        val s = norm(raw)
        fun has(vararg w: String) = w.any { s.contains(it) }
        val num = Regex("(\\d+)").find(s)?.value?.toIntOrNull() ?: numbers.entries.firstOrNull { s.contains(it.key) }?.value

        // Texto libre primero: "escribí hola", "buscá recetas", "abrí chrome"
        Regex("^(escribi|escribe|escribir|tipea|tipear) (.+)").find(s)?.let { return Result(cmd("txt", "s" to raw.substringAfter(" ").trim()), "Escribiendo") }
        Regex("^(busca|buscar|googlea|googlear) (.+)").find(s)?.let { return Result(cmd("url", "u" to it.groupValues[2]), "Buscando ${it.groupValues[2]}") }
        Regex("^(abri|abre|abrir|inicia|iniciar|ejecuta|ejecutar) (el |la )?mando (de )?(.+)").find(s)?.let { m ->
            val q = m.groupValues[4]
            val r = (Remotes.all + Remotes.custom()).firstOrNull { norm(it.name).contains(q) }
            if (r != null) return Result(null, "Abriendo ${r.name}", r.id)
        }
        Regex("^(abri|abre|abrir|inicia|iniciar|ejecuta|ejecutar) (.+)").find(s)?.let { m ->
            val app = m.groupValues[2].removePrefix("el ").removePrefix("la ").trim()
            if (app.startsWith("http") || app.contains(".com")) return Result(cmd("url", "u" to app), "Abriendo $app")
            return Result(cmd("run", "cmd" to app.replace(" ", "")), "Abriendo $app")
        }
        // Volumen
        if (has("volumen") && num != null && has("pone", "pon", "poner", "al ", "en ")) return Result(cmd("vol", "set" to num), "Volumen al $num%")
        if (has("subi", "sube", "subir", "mas volumen", "mas fuerte")) return Result(cmd("vol", "delta" to (num ?: 10)), "Subiendo volumen")
        if (has("baja", "bajar", "menos volumen", "mas bajo", "mas despacio")) return Result(cmd("vol", "delta" to -(num ?: 10)), "Bajando volumen")
        if (has("silencio", "silencia", "mute", "mutea", "callate")) return Result(key("VOLUME_MUTE"), "Silencio")
        // Reproducción
        if (has("siguiente", "proxima", "proximo", "adelante")) return Result(key("MEDIA_NEXT"), "Siguiente")
        if (has("anterior", "atras", "volver")) return Result(key("MEDIA_PREV"), "Anterior")
        if (has("deten", "detener", "parar", "para la")) return Result(key("MEDIA_STOP"), "Detenido")
        if (has("pausa", "pausar", "reproduci", "reproducir", "play", "segui", "continua", "dale")) return Result(key("MEDIA_PLAY_PAUSE"), "Reproducir / pausa")
        // Energía
        if (has("cancela", "cancelar", "aborta")) return Result(cmd("pwr", "op" to "abort"), "Apagado cancelado")
        if (has("apaga") && has("pantalla", "monitor")) return Result(cmd("pwr", "op" to "monoff"), "Pantalla apagada")
        if (has("apaga", "apagar")) return if (num != null && has("minuto")) Result(cmd("pwr", "op" to "timer", "s" to num * 60), "Apagando en $num minutos")
            else Result(cmd("pwr", "op" to "shutdown"), "Apagando la PC")
        if (has("reinicia", "reiniciar")) return Result(cmd("pwr", "op" to "restart"), "Reiniciando")
        if (has("suspende", "suspender", "dormir", "a dormir")) return Result(cmd("pwr", "op" to "sleep"), "Suspendiendo")
        if (has("hiberna")) return Result(cmd("pwr", "op" to "hibernate"), "Hibernando")
        if (has("bloquea", "bloquear")) return Result(cmd("pwr", "op" to "lock"), "PC bloqueada")
        if (has("cerrar sesion", "cierra sesion")) return Result(cmd("pwr", "op" to "logoff"), "Cerrando sesión")
        // Ventanas
        if (has("pantalla completa")) return Result(combo("F11"), "Pantalla completa")
        if (has("cerra", "cierra", "cerrar")) return Result(combo("ALT+F4"), "Ventana cerrada")
        if (has("escritorio", "minimiza todo", "minimizar todo")) return Result(combo("WIN+D"), "Escritorio")
        if (has("captura", "recorte")) return Result(combo("WIN+SHIFT+S"), "Recorte de pantalla")
        if (has("cambia ventana", "cambiar ventana", "otra ventana")) return Result(combo("ALT+TAB"), "Cambiando de ventana")
        if (has("enter", "aceptar", "intro")) return Result(key("ENTER"), "Enter")
        if (has("escape")) return Result(key("ESC"), "Escape")
        if (has("copia", "copiar")) return Result(combo("CTRL+C"), "Copiado")
        if (has("pega", "pegar")) return Result(combo("CTRL+V"), "Pegado")
        if (has("deshace", "deshacer")) return Result(combo("CTRL+Z"), "Deshecho")
        if (has("zoom") && has("mas", "acerca", "agranda")) return Result(cmd("mag", "op" to "in"), "Lupa: más zoom")
        if (has("zoom") && has("menos", "aleja", "achica")) return Result(cmd("mag", "op" to "out"), "Lupa: menos zoom")
        return null
    }
}

/** Dictado por voz compartido por la pantalla principal y los mandos. */
const val VOICE_REQ = 41

fun android.app.Activity.startVoice() {
    val i = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "es-AR")
        .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Decí una orden: «pausa», «subí el volumen», «abrí chrome»…")
    try { startActivityForResult(i, VOICE_REQ) } catch (_: Exception) {
        android.widget.Toast.makeText(this, "Este celular no tiene reconocimiento de voz", android.widget.Toast.LENGTH_LONG).show()
    }
}

/** Devuelve true si el resultado era del dictado. */
fun android.app.Activity.handleVoice(req: Int, res: Int, data: android.content.Intent?): Boolean {
    if (req != VOICE_REQ) return false
    if (res != android.app.Activity.RESULT_OK) return true
    val heard = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS) ?: return true
    val r = heard.firstNotNullOfOrNull { Voice.parse(it) }
    if (r == null) { android.widget.Toast.makeText(this, "No entendí «${heard.firstOrNull()}»", android.widget.Toast.LENGTH_LONG).show(); return true }
    r.openRemote?.let { startActivity(android.content.Intent(this, RemoteActivity::class.java).putExtra("id", it)) }
    r.cmd?.let { Actions.fire(this, it) }
    android.widget.Toast.makeText(this, r.text, android.widget.Toast.LENGTH_SHORT).show()
    return true
}
