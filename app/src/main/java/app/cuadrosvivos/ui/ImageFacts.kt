package app.cuadrosvivos.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.cuadrosvivos.ai.TrayItem
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.FrameGroup
import app.cuadrosvivos.engine.Ink
import app.cuadrosvivos.engine.Renderer
import java.io.File
import android.content.Context
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/** Cómo de bien llena una imagen el cuadro más grande, sin ampliarla. */
enum class Quality(val label: String, val color: Color) {
    GOOD("Óptima", Color(0xFF3FAE5A)),
    FAIR("Aceptable", Color(0xFFE0A526)),
    LOW("Baja", Color(0xFFD9483B)),
}

/**
 * Lo que se enseña de un vistazo de cada imagen: su resolución, si da para el cuadro y si está
 * preparada en algún modo especial.
 */
object ImageFacts {
    /** Sin preparar: filtro de las imágenes que no están en ningún modo especial. */
    const val UNPREPARED = "sin"

    /** Lo que se sabe de un fichero: medida, modo y, para saber si ha cambiado, tamaño y fecha. */
    private class Facts(val w: Int, val h: Int, val mode: String?, val length: Long, val modified: Long)

    /**
     * Lo ya averiguado, por ruta. Se calcula una vez en segundo plano (learn) y se guarda en
     * disco; al pintar solo se consulta, sin leer ficheros. Si un fichero cambia, se recalcula.
     */
    private val cache = ConcurrentHashMap<String, Facts>()
    @Volatile
    private var loaded = false

    /** Cambia cuando se averigua algo nuevo, para que la pantalla se repinte. */
    var version by mutableIntStateOf(0)
        private set

    private fun store(ctx: Context): File = File(ctx.filesDir, "datos-imagenes.json")

    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                val file = store(ctx)
                if (file.exists()) {
                    val o = JSONObject(file.readText())
                    for (path in o.keys()) {
                        val f = o.getJSONObject(path)
                        cache[path] = Facts(
                            f.optInt("w"), f.optInt("h"), f.optString("mode").ifBlank { null },
                            f.optLong("len"), f.optLong("mt"),
                        )
                    }
                }
            } catch (e: Exception) {
                // sin datos guardados: se averiguan de nuevo
            }
            loaded = true
        }
    }

    private fun save(ctx: Context) {
        try {
            val o = JSONObject()
            for ((path, f) in cache) {
                o.put(path, JSONObject().put("w", f.w).put("h", f.h).put("mode", f.mode ?: "").put("len", f.length).put("mt", f.modified))
            }
            store(ctx).writeText(o.toString())
        } catch (e: Exception) {
            // no es grave: se recalculará
        }
    }

    private fun modeOf(file: File): String? {
        if (!Ink.marked(file)) return null
        val mode = Ink.note(file)?.optString("mode") ?: ""
        return if (FrameGroup.MODES.contains(mode)) mode else FrameGroup.MODE_INK
    }

    /** Averigua, en segundo plano, lo que falte o haya cambiado de esos ficheros. */
    suspend fun learnFiles(ctx: Context, files: List<File>) {
        val changed = withContext(Dispatchers.IO) {
            ensureLoaded(ctx)
            var any = false
            for (file in files) {
                if (!file.exists()) continue
                val length = file.length()
                val modified = file.lastModified()
                val known = cache[file.path]
                if (known != null && known.length == length && known.modified == modified) continue
                val size = Renderer.bounds(file) ?: Pair(0, 0)
                cache[file.path] = Facts(size.first, size.second, modeOf(file), length, modified)
                any = true
            }
            if (any) save(ctx)
            any
        }
        if (changed) version++
    }

    suspend fun learn(ctx: Context, items: List<TrayItem>) = learnFiles(ctx, items.mapNotNull { it.full })

    /** El cuadro más grande dado de alta: es el que pide más resolución. */
    fun reference(config: Config): Pair<Int, Int> {
        val biggest = config.frames.maxByOrNull { it.targetWidth.toLong() * it.targetHeight }
        return if (biggest == null) Pair(2160, 3060) else Pair(biggest.targetWidth, biggest.targetHeight)
    }

    /** Resolución de la imagen: la del fichero si ya se averiguó, si no la que anunció la búsqueda. */
    fun size(item: TrayItem): Pair<Int, Int>? {
        val full = item.full
        if (full != null) {
            val known = cache[full.path]
            if (known != null && known.w > 0) return Pair(known.w, known.h)
        }
        val candidate = item.candidate ?: return null
        return if (candidate.width > 0 && candidate.height > 0) Pair(candidate.width, candidate.height) else null
    }

    /**
     * Óptima si llena el cuadro sin ampliarla; aceptable si hay que ampliarla hasta 1,5 veces; baja
     * si más (se verá blanda o pixelada). Da igual si es vertical o apaisada: cuenta lo que se ve.
     */
    fun quality(size: Pair<Int, Int>?, reference: Pair<Int, Int>): Quality? {
        if (size == null || size.first <= 0 || size.second <= 0) return null
        val need = max(reference.first / size.first.toFloat(), reference.second / size.second.toFloat())
        return when {
            need <= 1.02f -> Quality.GOOD
            need <= 1.5f -> Quality.FAIR
            else -> Quality.LOW
        }
    }

    /** Modo especial en que está preparada ("color", "tinta", "mono"), o null si no lo está (o aún no se sabe). */
    fun mode(item: TrayItem): String? {
        val full = item.full ?: return null
        return cache[full.path]?.mode
    }

    fun modeShort(mode: String): String = when (mode) {
        FrameGroup.MODE_COLOR -> "Color fiel"
        FrameGroup.MODE_MONO -> "B/N"
        else -> "Tinta china"
    }

    /** Modo de una escena: el de sus imágenes si todas comparten uno (de lo ya averiguado). */
    fun sceneMode(files: List<File>): String? {
        val modes = files.map { cache[it.path]?.mode }.distinct()
        return if (modes.size == 1) modes[0] else null
    }
}

/** Un filtro, como chip: con un punto de color si lo lleva y cuántas imágenes caen en él. */
@Composable
fun FactChip(text: String, count: Int, chosen: Boolean, dot: Color? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable { onClick() }
            .semantics { selected = chosen }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (dot != null) Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Text(
            "$text $count",
            style = MaterialTheme.typography.labelMedium,
            color = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * Filtros de una lista de imágenes: por resolución y, si se pide, por modo especial. Tocar un
 * filtro ya elegido lo quita. Cada chip dice cuántas imágenes hay de esa clase.
 */
@Composable
fun FilterRow(
    items: List<TrayItem>,
    reference: Pair<Int, Int>,
    quality: Quality?,
    onQuality: (Quality?) -> Unit,
    mode: String?,
    onMode: (String?) -> Unit,
    withModes: Boolean,
) {
    val ctx = LocalContext.current
    LaunchedEffect(items) { ImageFacts.learn(ctx, items) }
    // Se lee para repintar cuando se averigua algo nuevo.
    @Suppress("UNUSED_VARIABLE")
    val seen = ImageFacts.version
    val qualities = items.map { ImageFacts.quality(ImageFacts.size(it), reference) }
    val modes = if (withModes) items.map { ImageFacts.mode(it) ?: ImageFacts.UNPREPARED } else emptyList()
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (q in Quality.values()) {
            FactChip(q.label, qualities.count { it == q }, quality == q, q.color) {
                onQuality(if (quality == q) null else q)
            }
        }
        if (withModes) {
            Box(Modifier.size(width = 1.dp, height = 20.dp).background(MaterialTheme.colorScheme.outlineVariant))
            for (m in listOf(FrameGroup.MODE_COLOR, FrameGroup.MODE_INK, FrameGroup.MODE_MONO, ImageFacts.UNPREPARED)) {
                val name = if (m == ImageFacts.UNPREPARED) "Sin preparar" else ImageFacts.modeShort(m)
                FactChip(name, modes.count { it == m }, mode == m) { onMode(if (mode == m) null else m) }
            }
        }
    }
}

/** Aplica los filtros elegidos a una lista de imágenes. */
fun filtered(items: List<TrayItem>, reference: Pair<Int, Int>, quality: Quality?, mode: String?): List<TrayItem> {
    return items.filter { item ->
        (quality == null || ImageFacts.quality(ImageFacts.size(item), reference) == quality) &&
            (mode == null || (ImageFacts.mode(item) ?: ImageFacts.UNPREPARED) == mode)
    }
}
