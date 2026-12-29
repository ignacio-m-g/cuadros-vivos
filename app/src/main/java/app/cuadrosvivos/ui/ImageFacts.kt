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

    private val sizes = ConcurrentHashMap<String, Pair<Int, Int>>()

    /** El cuadro más grande dado de alta: es el que pide más resolución. */
    fun reference(config: Config): Pair<Int, Int> {
        val biggest = config.frames.maxByOrNull { it.targetWidth.toLong() * it.targetHeight }
        return if (biggest == null) Pair(2160, 3060) else Pair(biggest.targetWidth, biggest.targetHeight)
    }

    /** Resolución de la imagen: la del fichero si ya está descargada, si no la que anunció la búsqueda. */
    fun size(item: TrayItem): Pair<Int, Int>? {
        val full = item.full
        if (full != null && full.exists()) {
            val key = full.path + "|" + full.length()
            val known = sizes[key]
            if (known != null) return known
            val read = Renderer.bounds(full)
            if (read != null) {
                if (sizes.size > 2000) sizes.clear()
                sizes[key] = read
                return read
            }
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

    /** Modo especial en que está preparada ("color", "tinta", "mono"), o null si no lo está. */
    fun mode(item: TrayItem): String? {
        val full = item.full ?: return null
        if (!Ink.marked(full)) return null
        val mode = Ink.note(full)?.optString("mode") ?: ""
        return if (FrameGroup.MODES.contains(mode)) mode else FrameGroup.MODE_INK
    }

    fun modeShort(mode: String): String = when (mode) {
        FrameGroup.MODE_COLOR -> "Color fiel"
        FrameGroup.MODE_MONO -> "B/N"
        else -> "Tinta china"
    }

    /** Modo de una escena: el de sus imágenes si todas comparten uno. */
    fun sceneMode(files: List<File>): String? {
        val modes = files.map { f ->
            if (!Ink.marked(f)) {
                null
            } else {
                Ink.note(f)?.optString("mode")?.takeIf { FrameGroup.MODES.contains(it) } ?: FrameGroup.MODE_INK
            }
        }.distinct()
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
