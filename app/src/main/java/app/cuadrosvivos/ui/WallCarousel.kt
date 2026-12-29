package app.cuadrosvivos.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cuadrosvivos.ai.Pending
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * Nombre corto de un cuadro para etiquetas pequeñas: las últimas palabras que ya lo distinguen de
 * los demás («Izq» por «Marco grande Izq»). Nunca una sola letra o cifra suelta.
 */
fun shortName(config: Config, frame: Frame): String {
    val words = frame.name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (words.isEmpty()) return "cuadro"
    val others = config.frames.filter { it.id != frame.id }.map { it.name.trim().lowercase() }
    for (n in 1..words.size) {
        val tail = words.takeLast(n).joinToString(" ")
        if (tail.length < 3 && n < words.size) continue
        if (others.none { it.endsWith(tail.lowercase()) }) return tail
    }
    return frame.name.trim()
}

/** Una zona de la pared: los cuadros de una misma pared, en orden, y cómo se llama. */
class WallZone(val caption: String, val frames: List<Frame>)

/** Reparte los cuadros, en el orden de la casa, en zonas: una por pared (y otra para los sin asignar). */
fun wallZones(config: Config): List<WallZone> {
    val order = config.ordered()
    val zones = ArrayList<ArrayList<Frame>>()
    for (i in order.indices) {
        val before = if (i > 0) order[i - 1].id else null
        if (before == null || config.wallOf(before)?.id != config.wallOf(order[i].id)?.id) zones.add(ArrayList())
        zones[zones.size - 1].add(order[i])
    }
    return zones.map { WallZone(wallCaption(config, it.map { f -> f.id }), it) }
}

/**
 * La pared de arriba. Con una sola zona, todos los cuadros a la vez. Con varias (el pasillo, la
 * habitación…), un carrusel: cada página es una zona enmarcada con su nombre y sus cuadros a buen
 * tamaño, y se ve asomar la siguiente para deslizar hacia ella. Mientras se arrastra una imagen,
 * detenerse en el borde pasa a la zona de al lado.
 */
@Composable
fun WallCarousel(
    ctx: Context,
    config: Config,
    pending: Map<String, Pending>,
    active: Set<String>,
    tick: Int,
    dragging: Boolean,
    dragPos: Offset,
    frameBounds: SnapshotStateMap<String, Rect>,
    onTap: (String) -> Unit,
    compact: Boolean = false,
    busy: Boolean = false,
    actions: ZoneActions? = null,
    onExpand: () -> Unit = {},
) {
    val zones = wallZones(config)
    if (zones.isEmpty()) return
    val tallest = max(1, config.frames.maxOfOrNull { it.targetHeight } ?: 1)

    if (compact) {
        CompactWall(ctx, zones, tallest, pending, active, tick, dragging, dragPos, frameBounds, onTap, onExpand)
        return
    }

    if (zones.size == 1) {
        BoxWithConstraints(Modifier.padding(horizontal = 12.dp).fillMaxWidth()) {
            ZonePanel(ctx, zones[0], tallest, maxWidth, 190.dp, pending, active, tick, dragging, dragPos, frameBounds, onTap, busy, actions)
        }
        return
    }

    val state = rememberPagerState { zones.size }
    val scope = rememberCoroutineScope()
    var pagerBounds by remember { mutableStateOf(Rect.Zero) }

    // Al arrastrar una imagen, pararse junto al borde lleva a la zona de al lado.
    LaunchedEffect(dragging) {
        while (dragging) {
            delay(450)
            val edge = 40f * ctx.resources.displayMetrics.density
            val inside = dragPos.y in pagerBounds.top..pagerBounds.bottom
            if (inside && dragPos.x > pagerBounds.right - edge && state.currentPage < zones.size - 1) {
                state.animateScrollToPage(state.currentPage + 1)
            } else if (inside && dragPos.x < pagerBounds.left + edge && state.currentPage > 0) {
                state.animateScrollToPage(state.currentPage - 1)
            }
        }
    }

    // Si aparecen imágenes pendientes (una búsqueda que rellena) y aquí no hay ninguna, se va a donde están.
    val withPending = zones.indexOfFirst { z -> z.frames.any { pending.containsKey(it.id) } }
    LaunchedEffect(pending.keys) {
        val here = zones.getOrNull(state.currentPage)?.frames?.any { pending.containsKey(it.id) } == true
        if (!here && withPending >= 0) state.animateScrollToPage(withPending)
    }

    Column {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val peek = 40.dp
            val pageWidth = maxWidth - 12.dp - peek - 10.dp
            HorizontalPager(
                state = state,
                contentPadding = PaddingValues(start = 12.dp, end = peek + 10.dp),
                pageSpacing = 10.dp,
                beyondViewportPageCount = zones.size,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pared")
                    .onGloballyPositioned { pagerBounds = it.boundsInRoot() },
            ) { page ->
                ZonePanel(ctx, zones[page], tallest, pageWidth, 210.dp, pending, active, tick, dragging, dragPos, frameBounds, onTap, busy, actions)
            }
        }
        // Un punto por zona, con su nombre al tocarlo: dónde estás y cuántas hay.
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            zones.forEachIndexed { i, zone ->
                val current = state.currentPage == i
                val marked = zone.frames.any { pending.containsKey(it.id) }
                Box(
                    Modifier
                        .padding(horizontal = 4.dp)
                        .size(if (current) 10.dp else 7.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                current -> MaterialTheme.colorScheme.primary
                                marked -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.outlineVariant
                            },
                        )
                        .semantics { contentDescription = "Zona ${i + 1}: ${zone.caption.ifBlank { "cuadros" }}" }
                        .clickable { scope.launch { state.animateScrollToPage(i) } },
                )
            }
        }
    }
}

/** Una zona enmarcada: su nombre arriba y sus cuadros tan grandes como quepan. */
@Composable
private fun ZonePanel(
    ctx: Context,
    zone: WallZone,
    tallest: Int,
    width: Dp,
    maxTile: Dp,
    pending: Map<String, Pending>,
    active: Set<String>,
    tick: Int,
    dragging: Boolean,
    dragPos: Offset,
    frameBounds: SnapshotStateMap<String, Rect>,
    onTap: (String) -> Unit,
    busy: Boolean,
    actions: ZoneActions?,
) {
    val frames = zone.frames
    // Separación: más juntos los de un mismo grupo.
    val gaps = FloatArray(max(0, frames.size - 1)) { 16f }
    // Alto relativo de cada cuadro (el pequeño, más pequeño), sin quedar diminuto.
    val relative = frames.map { (it.targetHeight / tallest.toFloat()).coerceIn(0.55f, 1f) }
    val inner = width.value - 28f
    var widthAtOne = 0f
    frames.forEachIndexed { i, f -> widthAtOne += relative[i] * f.targetWidth / f.targetHeight.toFloat() }
    val fit = if (widthAtOne > 0f) (inner - gaps.sum()) / widthAtOne else maxTile.value
    val base = min(maxTile.value, max(70f, fit))
    val waiting = frames.count { pending.containsKey(it.id) }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.verticalGradient(
                    listOf(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.surfaceContainerLow),
                ),
            )
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(22.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (zone.caption.isNotBlank() || actions != null) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    zone.caption,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        waiting == 1 -> "1 pendiente"
                        waiting > 1 -> "$waiting pendientes"
                        frames.size == 1 -> "1 cuadro"
                        else -> "${frames.size} cuadros"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (waiting > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (actions != null) {
                    // Menú de la zona: lo que se hace con lo que ya muestran sus cuadros.
                    var menuOpen by remember { mutableStateOf(false) }
                    val all = frames.map { it.id }.toSet()
                    val menuName = "Menú de " + zone.caption.ifBlank { "los cuadros" }
                    Box {
                        Text(
                            "\u22EE",
                            modifier = Modifier
                                .clip(CircleShape)
                                .semantics { contentDescription = menuName }
                                .clickable { menuOpen = true }
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Guardar como escena lo que muestran") },
                                enabled = !busy,
                                onClick = {
                                    menuOpen = false
                                    actions.saveShown(all)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Ver qué muestran ahora") },
                                enabled = !busy,
                                onClick = {
                                    menuOpen = false
                                    actions.refresh(all)
                                },
                            )
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            frames.forEachIndexed { i, frame ->
                DisposableEffect(frame.id) { onDispose { frameBounds.remove(frame.id) } }
                FrameTile(
                    ctx = ctx,
                    frame = frame,
                    tileHeight = (base * relative[i]).dp,
                    pending = pending[frame.id],
                    highlighted = dragging && frameBounds[frame.id]?.contains(dragPos) == true,
                    active = active.contains(frame.id),
                    tick = tick,
                    onBounds = { frameBounds[frame.id] = it },
                    onTap = { onTap(frame.id) },
                )
                if (i < frames.size - 1) Spacer(Modifier.width(gaps[i].dp))
            }
        }
        // Lo pendiente de esta zona se envía, se guarda o se quita aquí mismo, sin tocar las demás.
        val ids = frames.filter { pending.containsKey(it.id) }.map { it.id }.toSet()
        if (actions != null && ids.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    enabled = !busy,
                    onClick = { actions.send(ids) },
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                ) { Text("Enviar (${ids.size})") }
                TextButton(onClick = { actions.scene(ids) }) { Text("Guardar escena") }
                TextButton(enabled = !busy, onClick = { actions.clear(ids) }) { Text("Limpiar") }
            }
        }
    }
}

/** Lo que se puede hacer con lo pendiente de una zona. */
class ZoneActions(
    val send: (Set<String>) -> Unit,
    val scene: (Set<String>) -> Unit,
    val clear: (Set<String>) -> Unit,
    /** Guardar como escena lo que muestran ahora esos cuadros. */
    val saveShown: (Set<String>) -> Unit = {},
    /** Despertar esos cuadros y ver qué muestran de verdad (por si se cambió desde otra app). */
    val refresh: (Set<String>) -> Unit = {},
)

/**
 * La pared plegada mientras se recorren los resultados: una franja con todos los cuadros en
 * miniatura, que siguen sirviendo para soltar imágenes. Tocar la franja la despliega.
 */
@Composable
private fun CompactWall(
    ctx: Context,
    zones: List<WallZone>,
    tallest: Int,
    pending: Map<String, Pending>,
    active: Set<String>,
    tick: Int,
    dragging: Boolean,
    dragPos: Offset,
    frameBounds: SnapshotStateMap<String, Rect>,
    onTap: (String) -> Unit,
    onExpand: () -> Unit,
) {
    Row(
        Modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .testTag("pared-plegada")
            .semantics { contentDescription = "Mostrar los cuadros en grande" }
            .clickable { onExpand() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.Bottom,
        ) {
            zones.forEachIndexed { z, zone ->
                if (z > 0) {
                    Box(
                        Modifier.padding(horizontal = 10.dp).width(1.dp).height(52.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (zone.caption.isNotBlank()) {
                        Text(
                            zone.caption.substringBefore(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        zone.frames.forEachIndexed { i, frame ->
                            DisposableEffect(frame.id) { onDispose { frameBounds.remove(frame.id) } }
                            val relative = (frame.targetHeight / tallest.toFloat()).coerceIn(0.6f, 1f)
                            FrameTile(
                                ctx = ctx,
                                frame = frame,
                                tileHeight = (56f * relative).dp,
                                pending = pending[frame.id],
                                highlighted = dragging && frameBounds[frame.id]?.contains(dragPos) == true,
                                active = active.contains(frame.id),
                                tick = tick,
                                onBounds = { frameBounds[frame.id] = it },
                                onTap = { onTap(frame.id) },
                                compact = true,
                            )
                            if (i < zone.frames.size - 1) Spacer(Modifier.width(6.dp))
                        }
                    }
                }
            }
        }
        Text(
            "▾",
            modifier = Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
