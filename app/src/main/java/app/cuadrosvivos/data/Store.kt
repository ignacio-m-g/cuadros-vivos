package app.cuadrosvivos.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Configuración y registro, guardados como ficheros en el almacenamiento privado de la app. */
object Store {
    private const val CONFIG_FILE = "config.json"
    private const val LOG_FILE = "log.txt"
    private const val LOG_MAX_BYTES = 60_000L
    private val lock = Any()

    fun load(ctx: Context): Config {
        synchronized(lock) {
            val f = File(ctx.filesDir, CONFIG_FILE)
            if (!f.exists()) return Config()
            return try {
                Config.fromJson(JSONObject(f.readText()))
            } catch (e: Exception) {
                Config()
            }
        }
    }

    /** Lee, transforma y guarda de forma atómica; devuelve la configuración resultante. */
    fun update(ctx: Context, transform: (Config) -> Config): Config {
        synchronized(lock) {
            // Si el cambio quita un cuadro o una pared, la distribución se recoloca sola.
            val next = Layout.tidy(transform(load(ctx)))
            File(ctx.filesDir, CONFIG_FILE).writeText(next.toJson().toString())
            return next
        }
    }

    fun updateFrame(ctx: Context, id: String, transform: (Frame) -> Frame): Config {
        return update(ctx) { c ->
            c.copy(frames = c.frames.map { if (it.id == id) transform(it) else it })
        }
    }

    fun log(ctx: Context, line: String) {
        synchronized(lock) {
            val f = File(ctx.filesDir, LOG_FILE)
            if (f.exists() && f.length() > LOG_MAX_BYTES) {
                val keep = f.readLines().takeLast(150)
                f.writeText(keep.joinToString("\n") + "\n")
            }
            val ts = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date())
            f.appendText("$ts  $line\n")
        }
    }

    fun readLog(ctx: Context): String {
        synchronized(lock) {
            val f = File(ctx.filesDir, LOG_FILE)
            if (!f.exists()) return ""
            return f.readLines().takeLast(150).reversed().joinToString("\n")
        }
    }
}
