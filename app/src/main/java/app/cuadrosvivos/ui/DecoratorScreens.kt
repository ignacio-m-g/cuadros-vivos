package app.cuadrosvivos.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.ai.TrayItem
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.FrameGroup
import app.cuadrosvivos.data.Layout
import app.cuadrosvivos.data.RoomWall
import app.cuadrosvivos.engine.Area
import app.cuadrosvivos.engine.Ink
import app.cuadrosvivos.engine.InkScan
import app.cuadrosvivos.engine.InkSpec
import app.cuadrosvivos.engine.Panel
import app.cuadrosvivos.engine.Renderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------------------------------------------------------- Piezas comunes

/** Una opción entre varias: una pastilla que queda marcada al elegirla. */
@Composable
fun Choice(text: String, chosen: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = enabled) { onClick() }
            .semantics { selected = chosen }
            .padding(horizontal = 13.dp, vertical = 8.dp),
        color = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
    )
}

/** Rótulo de los cuadros de una pared en la pantalla principal: «Salón · díptico», «Despacho», «Sin asignar». */
fun wallCaption(config: Config, frameIds: List<String>): String {
    if (config.rooms.isEmpty() || frameIds.isEmpty()) return ""
    val place = config.placeLabel(frameIds[0])
    if (place.isBlank()) return "Sin asignar"
    val group = config.groupOf(frameIds[0])
    val whole = group != null && group.frames.size == frameIds.size && frameIds.all { group.frames.contains(it) }
    return if (group != null && whole) "$place · ${config.kindLabel(group)}" else place
}

/** Punto de partida para preparar una obra para un cuadro: la paleta de su grupo y el lado hacia el que se apoya. */
fun startSpec(config: Config, frame: Frame, base: InkSpec = InkSpec()): InkSpec {
    val group = config.groupOf(frame.id)
    // El modo que se usó la última vez en su grupo; un cuadro suelto empieza en color.
    val mode = if (group != null && FrameGroup.MODES.contains(group.mode)) group.mode else FrameGroup.MODE_COLOR
    // En un díptico o un tríptico cada obra se pega al borde que da al centro del grupo.
    val side = config.centerSide(frame.id)
    val ax = if (side > 0) 1f else if (side < 0) 0f else 0.5f
    return withMode(base.copy(ax = ax), mode)
}

/**
 * Cambia el modo con los valores de partida que le van: en color la imagen entera, sin buscar
 * el papel de la obra ni dejar margen; en tinta y en blanco y negro, recorte de la obra y margen.
 */
fun withMode(spec: InkSpec, mode: String): InkSpec {
    if (spec.mode == mode) return spec
    return if (mode == FrameGroup.MODE_COLOR) {
        spec.copy(mode = mode, autoCrop = false, crop = null, margin = 0f)
    } else {
        spec.copy(mode = mode, autoCrop = true, crop = null, margin = if (spec.isColor) 0.015f else spec.margin)
    }
}

/** Los modos especiales, con lo que hace cada uno y para qué sirve, tal como se enseñan. */
class ModeInfo(val mode: String, val title: String, val inks: List<Color>, val forWhat: String)

val MODE_INFOS = listOf(
    ModeInfo(
        FrameGroup.MODE_COLOR, "Color fiel",
        listOf(Color.Black, Color.White, Color(0xFFFFE000), Color(0xFFD42020), Color(0xFF2050C0), Color(0xFF209040)),
        "Fotos, pósters y cuadros en color",
    ),
    ModeInfo(
        FrameGroup.MODE_INK, "Tinta china",
        listOf(Color.Black, Color.White, Color(0xFFD42020)),
        "Pintura a tinta, caligrafía y sellos rojos",
    ),
    ModeInfo(
        FrameGroup.MODE_MONO, "Blanco y negro",
        listOf(Color.Black, Color.White),
        "Fotos en B/N, dibujos y grabados",
    ),
)

/**
 * Botón de entrada a los modos especiales: se distingue de los demás y dice qué modos hay y que
 * son para dejar la imagen lista para el panel.
 */
@Composable
fun SpecialModesButton(enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (row in MODE_INFOS.first().inks.chunked(3)) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (ink in row) {
                        androidx.compose.foundation.layout.Box(
                            Modifier.width(9.dp).height(9.dp).clip(androidx.compose.foundation.shape.CircleShape).background(ink)
                                .border(1.dp, Color(0x55000000), androidx.compose.foundation.shape.CircleShape),
                        )
                    }
                }
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                "Preparar para el panel…",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                MODE_INFOS.joinToString(" · ") { it.title },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

/** Un modo, como tarjeta para elegirlo: sus tintas, su nombre y para qué sirve. */
@Composable
fun ModeCard(info: ModeInfo, chosen: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val edge = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(if (chosen) 2.dp else 1.dp, edge, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onClick() }
            .semantics { selected = chosen }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (ink in info.inks) {
                androidx.compose.foundation.layout.Box(
                    Modifier
                        .width(10.dp)
                        .height(10.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(ink)
                        .border(1.dp, Color(0x55000000), androidx.compose.foundation.shape.CircleShape),
                )
            }
        }
        Text(
            info.title,
            style = MaterialTheme.typography.labelLarge,
            color = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            info.forWhat,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 2,
        )
    }
}

private fun decimals(value: Float): String = "%.2f".format(value)

/** Dónde queda una imagen de iw por ih al encajarla entera y centrada en un hueco de w por h. */
private fun fitRect(w: Float, h: Float, iw: Int, ih: Int): Rect {
    if (w <= 0f || h <= 0f || iw <= 0 || ih <= 0) return Rect(0f, 0f, 1f, 1f)
    val k = min(w / iw, h / ih)
    val dw = iw * k
    val dh = ih * k
    val left = (w - dw) / 2f
    val top = (h - dh) / 2f
    return Rect(left, top, left + dw, top + dh)
}

// ---------------------------------------------------------------- Recorte a mano

/**
 * Recorte a mano sobre la imagen original: se arrastra una esquina para ajustarla o el interior
 * para mover el rectángulo entero. Lo de fuera queda oscurecido.
 */
@Composable
fun CropEditor(image: ImageBitmap, area: Area, modifier: Modifier, onChange: (Area) -> Unit) {
    val current by rememberUpdatedState(area)
    val report by rememberUpdatedState(onChange)
    val accent = MaterialTheme.colorScheme.primary
    Canvas(
        modifier
            .testTag("recorte")
            .pointerInput(image) {
                var grab = 4
                var start = current
                var total = Offset.Zero
                detectDragGestures(
                    onDragStart = { pos ->
                        val fit = fitRect(size.width.toFloat(), size.height.toFloat(), image.width, image.height)
                        val a = current
                        val xs = floatArrayOf(a.left, a.right, a.left, a.right)
                        val ys = floatArrayOf(a.top, a.top, a.bottom, a.bottom)
                        var best = 4
                        var bestDistance = 56.dp.toPx()
                        for (i in 0 until 4) {
                            val corner = Offset(fit.left + xs[i] * fit.width, fit.top + ys[i] * fit.height)
                            val distance = (corner - pos).getDistance()
                            if (distance < bestDistance) {
                                bestDistance = distance
                                best = i
                            }
                        }
                        grab = best
                        start = a
                        total = Offset.Zero
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        total += amount
                        val fit = fitRect(size.width.toFloat(), size.height.toFloat(), image.width, image.height)
                        val dx = total.x / fit.width
                        val dy = total.y / fit.height
                        val a = start
                        val least = 0.05f
                        val next = when (grab) {
                            0 -> Area((a.left + dx).coerceIn(0f, a.right - least), (a.top + dy).coerceIn(0f, a.bottom - least), a.right, a.bottom)
                            1 -> Area(a.left, (a.top + dy).coerceIn(0f, a.bottom - least), (a.right + dx).coerceIn(a.left + least, 1f), a.bottom)
                            2 -> Area((a.left + dx).coerceIn(0f, a.right - least), a.top, a.right, (a.bottom + dy).coerceIn(a.top + least, 1f))
                            3 -> Area(a.left, a.top, (a.right + dx).coerceIn(a.left + least, 1f), (a.bottom + dy).coerceIn(a.top + least, 1f))
                            else -> {
                                val mx = dx.coerceIn(-a.left, 1f - a.right)
                                val my = dy.coerceIn(-a.top, 1f - a.bottom)
                                Area(a.left + mx, a.top + my, a.right + mx, a.bottom + my)
                            }
                        }
                        report(next)
                    },
                )
            },
    ) {
        val fit = fitRect(size.width, size.height, image.width, image.height)
        drawImage(
            image = image,
            dstOffset = IntOffset(fit.left.roundToInt(), fit.top.roundToInt()),
            dstSize = IntSize(max(1, fit.width.roundToInt()), max(1, fit.height.roundToInt())),
        )
        val left = fit.left + area.left * fit.width
        val top = fit.top + area.top * fit.height
        val right = fit.left + area.right * fit.width
        val bottom = fit.top + area.bottom * fit.height
        val shade = Color.Black.copy(alpha = 0.55f)
        drawRect(shade, Offset(fit.left, fit.top), Size(fit.width, max(0f, top - fit.top)))
        drawRect(shade, Offset(fit.left, bottom), Size(fit.width, max(0f, fit.bottom - bottom)))
        drawRect(shade, Offset(fit.left, top), Size(max(0f, left - fit.left), max(0f, bottom - top)))
        drawRect(shade, Offset(right, top), Size(max(0f, fit.right - right), max(0f, bottom - top)))
        drawRect(accent, Offset(left, top), Size(max(0f, right - left), max(0f, bottom - top)), style = Stroke(width = 2.dp.toPx()))
        val radius = 9.dp.toPx()
        drawCircle(accent, radius, Offset(left, top))
        drawCircle(accent, radius, Offset(right, top))
        drawCircle(accent, radius, Offset(left, bottom))
        drawCircle(accent, radius, Offset(right, bottom))
    }
}

// ---------------------------------------------------------------- Preparar para tinta

/**
 * Prepara una obra para un cuadro de tinta electrónica: recorte, papel a blanco, tinta en gris
 * neutro, sellos en rojo y colocación en el panel. Enseña cómo quedará y, al guardar, deja la
 * imagen en la biblioteca a la resolución exacta del cuadro, lista para enviarse tal cual.
 */
@Composable
fun PrepDialog(
    ctx: Context,
    config: Config,
    item: TrayItem,
    file: File,
    initialFrame: Frame,
    onDone: (Frame, TrayItem, InkSpec) -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var frame by remember { mutableStateOf(initialFrame) }
    var spec by remember { mutableStateOf(startSpec(config, initialFrame)) }
    var small by remember { mutableStateOf<Bitmap?>(null) }
    var dims by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var scan by remember { mutableStateOf<InkScan?>(null) }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var seals by remember { mutableIntStateOf(0) }
    var usedGamma by remember { mutableFloatStateOf(0f) }
    var blank by remember { mutableFloatStateOf(0f) }
    var problem by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    // El tamaño lo ha elegido la persona: ya no se le propone otro.
    var sized by remember { mutableStateOf(false) }
    // Recorte que se está ajustando a mano; null si no se está recortando.
    var draft by remember { mutableStateOf<Area?>(null) }
    // La imagen tiene color: si el modo elegido no es Color fiel, se avisa.
    var inColor by remember { mutableStateOf(false) }

    // Se abre una copia reducida de la imagen: de ella salen el examen y la vista previa.
    LaunchedEffect(file.path) {
        val loaded = withContext(Dispatchers.Default) {
            val size = Renderer.bounds(file)
            val bitmap = if (size != null) Renderer.preview(file, 1000) else null
            if (size == null || bitmap == null) null else Pair(size, bitmap)
        }
        if (loaded == null) {
            problem = "No se puede abrir esta imagen."
        } else {
            dims = loaded.first
            small = loaded.second
            inColor = withContext(Dispatchers.Default) { Ink.colorful(loaded.second) }
        }
    }

    // Examen de la obra: dónde está, cuánta tinta lleva. Se repite si cambia el recorte.
    LaunchedEffect(small, spec.crop, spec.autoCrop) {
        val bitmap = small ?: return@LaunchedEffect
        val size = dims ?: return@LaunchedEffect
        val crop = spec.crop ?: if (spec.autoCrop) null else Area.FULL
        scan = withContext(Dispatchers.Default) { Ink.scan(bitmap, size.first, size.second, crop) }
    }

    // Una obra mucho más estrecha que el panel se propone ampliada, enseñando su parte con más peso.
    // En color, la imagen llena el panel (se recorta lo que sobra); «Entera» la enseña completa.
    LaunchedEffect(scan, frame.id, spec.mode) {
        val examined = scan ?: return@LaunchedEffect
        if (!sized) {
            spec = if (spec.isColor) {
                spec.copy(size = Ink.coverSize(examined, spec.copy(size = 1f), frame.targetWidth, frame.targetHeight), ay = 0.5f)
            } else {
                val proposal = Ink.fillProposal(examined, spec.copy(size = 1f), frame.targetWidth, frame.targetHeight)
                if (proposal != null) spec.copy(size = proposal.first, ay = proposal.second) else spec.copy(size = 1f, ay = 0.5f)
            }
        }
    }

    // Vista previa, a tamaño reducido y en tonos continuos.
    LaunchedEffect(scan, spec, frame.id, small) {
        val examined = scan ?: return@LaunchedEffect
        val bitmap = small ?: return@LaunchedEffect
        delay(30)
        val k = 800f / max(frame.targetWidth, frame.targetHeight)
        val pw = max(1, (frame.targetWidth * k).roundToInt())
        val ph = max(1, (frame.targetHeight * k).roundToInt())
        val result = withContext(Dispatchers.Default) { Ink.render(file, examined, spec, pw, ph, false, bitmap) }
        if (result != null) {
            preview = result.bitmap.asImageBitmap()
            seals = result.seals
            usedGamma = result.gamma
            blank = result.blank
        }
    }

    val save: () -> Unit = {
        val examined = scan
        if (examined != null && !saving) {
            saving = true
            problem = ""
            val target = frame
            val chosen = spec
            scope.launch {
                try {
                    val made = Assistant.prepare(ctx, file, item.label, target, examined, chosen)
                    onDone(target, made, chosen)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    problem = "No hay memoria suficiente para preparar esta imagen. Cierra otras apps y vuelve a intentarlo."
                } catch (e: Exception) {
                    problem = "No se pudo preparar: ${e.message ?: "error desconocido"}"
                }
                saving = false
            }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Preparar para el panel", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onClose) { Text("Cancelar") }
                }
                // Los modos, como tres tarjetas: sus tintas, su nombre y para qué sirve cada uno.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (info in MODE_INFOS) {
                        ModeCard(info, spec.mode == info.mode, !saving, Modifier.weight(1f)) {
                            draft = null
                            sized = false
                            spec = withMode(spec, info.mode)
                        }
                    }
                }
                val exactHere = frame.raw && Panel.rawFor(frame.targetWidth, frame.targetHeight)
                val explain = when (spec.mode) {
                    FrameGroup.MODE_COLOR ->
                        "La app reparte cada punto entre las seis tintas del panel, en vez de dejárselo al cuadro. " +
                            if (exactHere) {
                                "Llega al cuadro punto por punto, tal cual se calcula aquí."
                            } else {
                                "Este cuadro no tiene el envío exacto: recibe la imagen ya avivada y recortada, y el tramado lo hace él."
                            }
                    FrameGroup.MODE_MONO ->
                        "Solo negro y blanco, con el papel limpio y los grises hechos de puntos."
                    else ->
                        "Deja el papel blanco, la tinta en negro y los sellos en rojo. Una foto en color saldría en blanco y negro."
                }
                Text(explain, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (inColor && !spec.isColor) {
                    Text(
                        "Esta imagen tiene color: para conservarlo, elige «Color fiel».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Para", style = MaterialTheme.typography.labelMedium)
                    for (option in config.ordered()) {
                        Choice(option.name.ifBlank { "Cuadro" }, option.id == frame.id, !saving) {
                            frame = option
                            spec = startSpec(config, option, spec)
                        }
                    }
                }

                val aspect = frame.targetWidth / frame.targetHeight.toFloat()
                val editing = draft
                val source = small
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val shown = preview
                    if (editing != null && source != null) {
                        val original = remember(source) { source.asImageBitmap() }
                        CropEditor(original, editing, Modifier.fillMaxSize()) { draft = it }
                    } else if (shown != null) {
                        val fitWidth = minOf(maxWidth, maxHeight * aspect)
                        Image(
                            bitmap = shown,
                            contentDescription = "Vista previa de la imagen preparada",
                            modifier = Modifier
                                .width(fitWidth)
                                .height(fitWidth / aspect)
                                .border(1.dp, MaterialTheme.colorScheme.outline)
                                .testTag("vista-tinta")
                                .pointerInput(Unit) {
                                    detectDragGestures { change, amount ->
                                        change.consume()
                                        val examined = scan
                                        if (examined != null) {
                                            // Arrastrar mueve la obra dentro del panel, hasta donde haya sitio.
                                            val w = frame.targetWidth
                                            val h = frame.targetHeight
                                            val place = Ink.layout(examined, spec, w, h)
                                            var ax = spec.ax
                                            var ay = spec.ay
                                            if (abs(place[5]) > 1f) ax = (ax + amount.x / max(1, size.width) * w / place[5]).coerceIn(0f, 1f)
                                            if (abs(place[6]) > 1f) ay = (ay + amount.y / max(1, size.height) * h / place[6]).coerceIn(0f, 1f)
                                            spec = spec.copy(ax = ax, ay = ay)
                                        }
                                    }
                                },
                        )
                    } else {
                        Text(problem.ifBlank { "Examinando la obra…" })
                    }
                }

                // Lo que ya hay preparado en los otros cuadros del mismo grupo, y el blanco que deja.
                val pendingNow = Wall.pending
                val siblings = remember(frame.id, pendingNow) {
                    val out = ArrayList<String>()
                    val group = config.groupOf(frame.id)
                    if (group != null) {
                        for (other in config.framesOf(group)) {
                            if (other.id == frame.id) continue
                            val prepared = pendingNow[other.id]?.file ?: continue
                            val left = Ink.note(prepared)?.optDouble("blank", -1.0) ?: -1.0
                            if (left >= 0.0) out.add("en ${other.name.ifBlank { "el otro cuadro" }}: ${(left * 100.0).roundToInt()} %")
                        }
                    }
                    out
                }
                val examined = scan
                if (editing != null) {
                    Text(
                        "Arrastra las esquinas hasta dejar dentro solo la obra: sin el montaje, la seda ni el fondo.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (examined != null && preview != null) {
                    val parts = ArrayList<String>()
                    if (!spec.isColor) {
                        parts.add(if (spec.gamma > 0f) "Tinta ${decimals(usedGamma)}" else "Tinta ${decimals(usedGamma)} (automática)")
                    }
                    if (spec.mode == FrameGroup.MODE_INK && spec.seals) parts.add(if (seals == 1) "1 sello en rojo" else "$seals sellos en rojo")
                    parts.add("blanco a los lados: ${(blank * 100f).roundToInt()} %")
                    // En un díptico conviene que a las dos obras les sobre un blanco parecido.
                    parts.addAll(siblings)
                    val grow = Ink.layout(examined, spec, frame.targetWidth, frame.targetHeight)[4]
                    if (grow > 1.03f) {
                        val soft = if (grow > Ink.MAX_UPSCALE) " (poca resolución: saldrá blanda)" else ""
                        parts.add("original ampliado ×${decimals(grow)}$soft")
                    }
                    Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
                if (problem.isNotBlank() && (preview != null || editing != null)) {
                    Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                // Los controles ocupan lo justo para verse todos en un móvil alto; en uno bajo se desplazan.
                val controlsMax = max(300, (LocalConfiguration.current.screenHeightDp * 0.39f).roundToInt()).dp
                Column(
                    Modifier.heightIn(max = controlsMax).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Recorte", modifier = Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
                        Choice("Automático", editing == null && spec.crop == null && spec.autoCrop) {
                            draft = null
                            spec = spec.copy(autoCrop = true, crop = null)
                        }
                        Choice("Toda la imagen", editing == null && spec.crop == null && !spec.autoCrop) {
                            draft = null
                            spec = spec.copy(autoCrop = false, crop = null)
                        }
                        Choice(if (editing != null) "Hecho" else "A mano", editing != null || spec.crop != null) {
                            if (editing != null) {
                                spec = spec.copy(crop = editing.sane())
                                draft = null
                            } else {
                                draft = spec.crop ?: if (spec.autoCrop) (scan?.box ?: Area.FULL) else Area.FULL
                            }
                        }
                    }
                    if (spec.isColor) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = spec.vivid, onCheckedChange = { spec = spec.copy(vivid = it) })
                            Text("  Avivar un 10 % (contraste y saturación)", modifier = Modifier.weight(1f))
                        }
                    }
                    if (!spec.isColor) Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = spec.paperWhite, onCheckedChange = { spec = spec.copy(paperWhite = it) })
                        Text("  Papel a blanco", modifier = Modifier.weight(1f))
                        Switch(
                            checked = spec.seals && spec.mode == FrameGroup.MODE_INK,
                            onCheckedChange = { spec = spec.copy(seals = it) },
                            enabled = spec.mode == FrameGroup.MODE_INK,
                        )
                        Text("  Sellos en rojo", modifier = Modifier.weight(1f))
                    }
                    if (!spec.isColor) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Tinta", modifier = Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = (if (spec.gamma > 0f) spec.gamma else usedGamma).coerceIn(1f, 2f),
                            onValueChange = { spec = spec.copy(gamma = it) },
                            valueRange = 1f..2f,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(enabled = spec.gamma > 0f, onClick = { spec = spec.copy(gamma = 0f) }) { Text("Auto") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Tamaño", modifier = Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = spec.size.coerceIn(1f, 2.5f),
                            onValueChange = {
                                sized = true
                                spec = spec.copy(size = it)
                            },
                            valueRange = 1f..2.5f,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(enabled = spec.size > 1.001f, onClick = {
                            sized = true
                            spec = spec.copy(size = 1f, ay = 0.5f)
                        }) { Text("Entera") }
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Apoyada", modifier = Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
                        Choice("A la izquierda", spec.ax <= 0.01f) { spec = spec.copy(ax = 0f) }
                        Choice("Centrada", abs(spec.ax - 0.5f) <= 0.01f) { spec = spec.copy(ax = 0.5f) }
                        Choice("A la derecha", spec.ax >= 0.99f) { spec = spec.copy(ax = 1f) }
                    }
                    if (!spec.isColor) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Margen", modifier = Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = spec.margin.coerceIn(0f, 0.03f),
                            onValueChange = { spec = spec.copy(margin = it) },
                            valueRange = 0f..0.03f,
                            modifier = Modifier.weight(1f),
                        )
                        Text("${decimals(spec.margin * 100f)} %", style = MaterialTheme.typography.labelMedium)
                    }
                }
                Button(
                    enabled = scan != null && !saving && editing == null,
                    onClick = save,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (saving) "Preparando la imagen…" else "Guardar y poner en ${frame.name.ifBlank { "el cuadro" }}")
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Casa: habitaciones, paredes y grupos

/** Lo que pide un diálogo de nombre: título, etiqueta del campo, valor inicial y qué hacer con lo escrito. */
private class Naming(val title: String, val label: String, val initial: String, val action: (String) -> Unit)

/** Una confirmación pendiente: la pregunta y lo que se hace si se acepta. */
private class Asking(val question: String, val action: () -> Unit)

/**
 * Dónde cuelga cada cuadro: habitaciones, paredes y grupos. Los cuadros de una pared se ordenan
 * de izquierda a derecha y los que se ven juntos se unen en un grupo (díptico, tríptico…).
 */
@Composable
fun RoomsTab(ctx: Context, config: Config, change: ((Config) -> Config) -> Unit, reload: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var identified by remember { mutableStateOf(false) }
    // Cuadros que acaban de recibir la tarjeta de prueba del envío exacto y esperan veredicto.
    var tested by remember { mutableStateOf<List<String>>(emptyList()) }
    var naming by remember { mutableStateOf<Naming?>(null) }
    var asking by remember { mutableStateOf<Asking?>(null) }
    var placing by remember { mutableStateOf<Frame?>(null) }

    val runTask: (suspend () -> String) -> Unit = { task ->
        if (!busy) {
            busy = true
            scope.launch {
                status = try {
                    task()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "Error: ${e.message}"
                }
                reload()
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Di dónde cuelga cada cuadro, de izquierda a derecha, y une los que se ven juntos. " +
                "Así las escenas, la voz («el de la izquierda del salón») y la preparación para tinta saben cuál es cuál.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(enabled = !busy && config.frames.isNotEmpty(), onClick = {
                runTask {
                    val message = Assistant.identify(ctx) { status = it }
                    identified = true
                    message
                }
            }) { Text("Identificar cuadros") }
            if (identified) {
                OutlinedButton(enabled = !busy, onClick = {
                    runTask {
                        val message = Assistant.restore(ctx) { status = it }
                        identified = false
                        message
                    }
                }) { Text("Volver a poner lo que había") }
            }
        }
        Text(
            if (status.isNotBlank()) status else "Identificar envía a cada cuadro un número grande y su nombre, para reconocerlo en la pared.",
            style = MaterialTheme.typography.bodySmall,
        )
        // El envío exacto solo existe en el panel de 28,5″ y hay que comprobarlo una vez en cada cuadro.
        val capable = Assistant.exactCapable(config)
        if (capable.isNotEmpty()) {
            val active = capable.filter { it.raw }
            Text(
                "Envío exacto (cuadros de 28,5″): lo preparado para tinta llega al panel punto por punto, sin pasar por JPEG. " +
                    if (active.isEmpty()) {
                        "Está sin activar: pruébalo una vez y di cómo se ve."
                    } else {
                        "Activado en ${active.joinToString(", ") { it.name.ifBlank { "Cuadro" } }}."
                    },
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(enabled = !busy, onClick = {
                runTask {
                    val result = Assistant.testExact(ctx) { status = it }
                    if (result.second.isNotEmpty()) {
                        tested = result.second
                        identified = true
                    }
                    result.first
                }
            }) { Text("Probar envío exacto") }
        }

        val order = config.ordered()
        for (room in config.rooms) {
            val walls = config.walls.filter { it.roomId == room.id }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(room.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = {
                            naming = Naming("Renombrar habitación", "Nombre", room.name) { name -> change { Layout.renameRoom(it, room.id, name) } }
                        }) { Text("Renombrar") }
                        TextButton(onClick = {
                            asking = Asking("¿Borrar «${room.name}»? Sus cuadros quedan sin asignar; no se pierden imágenes ni historial.") {
                                change { Layout.removeRoom(it, room.id) }
                            }
                        }) { Text("Borrar") }
                    }
                    walls.forEachIndexed { wallIndex, wall ->
                        if (walls.size > 1 || wall.name.isNotBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    wall.name.ifBlank { "Pared ${wallIndex + 1}" },
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                TextButton(onClick = {
                                    naming = Naming("Nombre de la pared", "Nombre (p. ej. Pared del sofá)", wall.name) { name ->
                                        change { Layout.renameWall(it, wall.id, name) }
                                    }
                                }) { Text("Renombrar") }
                                if (walls.size > 1) {
                                    TextButton(onClick = { change { Layout.removeWall(it, wall.id) } }) { Text("Quitar") }
                                }
                            }
                        }
                        WallRows(config, wall, order, change) { placing = it }
                    }
                    Row {
                        TextButton(onClick = {
                            naming = Naming("Otra pared en ${room.name}", "Nombre (p. ej. Pared del sofá)", "") { name ->
                                change { Layout.addWall(it, room.id, name) }
                            }
                        }) { Text("+ Otra pared") }
                        if (walls.size == 1 && walls[0].name.isBlank()) {
                            TextButton(onClick = {
                                naming = Naming("Nombre de la pared", "Nombre (p. ej. Pared del sofá)", "") { name ->
                                    change { Layout.renameWall(it, walls[0].id, name) }
                                }
                            }) { Text("Nombrar la pared") }
                        }
                    }
                }
            }
        }

        val loose = config.unplaced()
        if (loose.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Sin asignar", style = MaterialTheme.typography.titleMedium)
                    if (config.rooms.isEmpty()) {
                        Text("Crea una habitación y cuelga en ella sus cuadros.", style = MaterialTheme.typography.bodySmall)
                    }
                    for (frame in loose) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${order.indexOfFirst { it.id == frame.id } + 1} · ${frame.name.ifBlank { "Cuadro" }}")
                                Text(physical(frame), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(enabled = config.rooms.isNotEmpty(), onClick = { placing = frame }) { Text("Poner en…") }
                        }
                    }
                }
            }
        }

        OutlinedButton(onClick = {
            naming = Naming("Nueva habitación", "Nombre (p. ej. Salón)", "") { name -> change { Layout.addRoom(it, name) } }
        }) { Text("+ Nueva habitación") }
    }

    val judged = tested
    if (judged.isNotEmpty() && !busy) {
        val names = config.frames.filter { judged.contains(it.id) }.joinToString(" y ") { it.name.ifBlank { "Cuadro" } }
        AlertDialog(
            onDismissRequest = { tested = emptyList() },
            title = { Text("¿Cómo se ve la tarjeta de prueba?") },
            text = {
                Text(
                    "Espera a que repinte $names (medio minuto). Debe verse el fondo blanco, una franja roja arriba, " +
                        "seis recuadros del color que dice su nombre y tres grises sin puntos de color.",
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = {
                        Assistant.setExact(ctx, judged, true)
                        tested = emptyList()
                        status = "Envío exacto activado: lo preparado para tinta irá a esos cuadros punto por punto."
                        reload()
                    }) { Text("Se ve bien: activar") }
                    TextButton(onClick = {
                        Assistant.setExact(ctx, judged, false, true)
                        tested = emptyList()
                        status = "Girada media vuelta. Pulsa otra vez «Probar envío exacto» para comprobarla."
                        reload()
                    }) { Text("Sale cabeza abajo") }
                    TextButton(onClick = {
                        Assistant.setExact(ctx, judged, false)
                        tested = emptyList()
                        status = "Envío exacto sin activar: lo preparado seguirá yendo como JPEG."
                        reload()
                    }) { Text("No se ve bien") }
                }
            },
        )
    }

    val name = naming
    if (name != null) {
        var text by remember(name) { mutableStateOf(name.initial) }
        AlertDialog(
            onDismissRequest = { naming = null },
            title = { Text(name.title) },
            text = { OutlinedTextField(text, { text = it }, label = { Text(name.label) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    name.action(text)
                    naming = null
                }) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancelar") } },
        )
    }

    val question = asking
    if (question != null) {
        AlertDialog(
            onDismissRequest = { asking = null },
            text = { Text(question.question) },
            confirmButton = {
                TextButton(onClick = {
                    question.action()
                    asking = null
                }) { Text("Borrar") }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancelar") } },
        )
    }

    val moving = placing
    if (moving != null) {
        AlertDialog(
            onDismissRequest = { placing = null },
            title = { Text("¿Dónde cuelga «${moving.name.ifBlank { "el cuadro" }}»?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (room in config.rooms) {
                        val walls = config.walls.filter { it.roomId == room.id }
                        walls.forEachIndexed { i, wall ->
                            val label = if (walls.size == 1 && wall.name.isBlank()) room.name else "${room.name} · ${wall.name.ifBlank { "Pared ${i + 1}" }}"
                            OutlinedButton(onClick = {
                                change { Layout.place(it, moving.id, wall.id) }
                                placing = null
                            }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                        }
                    }
                    if (config.wallOf(moving.id) != null) {
                        TextButton(onClick = {
                            change { Layout.place(it, moving.id, "") }
                            placing = null
                        }) { Text("Dejarlo sin asignar") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { placing = null }) { Text("Cancelar") } },
        )
    }
}

/** Datos físicos de un cuadro en una línea: resolución, orientación, modelo y paspartú. */
private fun physical(frame: Frame): String {
    val parts = ArrayList<String>()
    parts.add("${frame.targetWidth}×${frame.targetHeight}")
    parts.add(if (frame.vertical) "vertical" else "apaisado")
    if (frame.modelLabel.isNotBlank()) parts.add(frame.modelLabel)
    if (frame.mat) parts.add("con paspartú")
    if (frame.raw) parts.add("envío exacto")
    return parts.joinToString(" · ")
}

/** Los cuadros de una pared, de izquierda a derecha, con sus uniones y los ajustes de cada grupo. */
@Composable
private fun WallRows(
    config: Config,
    wall: RoomWall,
    order: List<Frame>,
    change: ((Config) -> Config) -> Unit,
    onPlace: (Frame) -> Unit,
) {
    if (wall.frames.isEmpty()) {
        Text(
            "Sin cuadros todavía: pulsa «Poner en…» en uno de los de abajo.",
            modifier = Modifier.padding(vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        return
    }
    wall.frames.forEachIndexed { i, id ->
        val frame = config.frames.firstOrNull { it.id == id }
        if (frame != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${order.indexOfFirst { it.id == id } + 1} · ${frame.name.ifBlank { "Cuadro" }}")
                    Text(physical(frame), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(enabled = i > 0, onClick = { change { Layout.move(it, id, -1) } }) { Text("◀") }
                TextButton(enabled = i < wall.frames.size - 1, onClick = { change { Layout.move(it, id, 1) } }) { Text("▶") }
                TextButton(onClick = { onPlace(frame) }) { Text("Mover") }
            }
            if (i < wall.frames.size - 1) {
                val group = config.groupOf(id)
                val joined = group != null && group.frames.contains(wall.frames[i + 1])
                Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (joined) "┃ se ven juntos" else "┊ sueltos",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (joined) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { change { if (joined) Layout.unlink(it, id) else Layout.link(it, id) } }) {
                        Text(if (joined) "Separar" else "Unir con el siguiente")
                    }
                }
            }
        }
    }
    for (group in config.groups.filter { it.wallId == wall.id }) {
        val names = config.framesOf(group).joinToString(" + ") { it.name.ifBlank { "Cuadro" } }
        Column(
            Modifier
                .padding(top = 4.dp, end = 8.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("${config.kindLabel(group).replaceFirstChar { it.uppercase() }}: $names", style = MaterialTheme.typography.labelLarge)
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Modo especial", style = MaterialTheme.typography.labelMedium)
                for (info in MODE_INFOS) {
                    Choice(info.title, group.mode == info.mode) {
                        change { Layout.setGroup(it, group.id) { g -> g.copy(mode = info.mode) } }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = group.kind != FrameGroup.KIND_FREE,
                    onCheckedChange = { on ->
                        change { Layout.setGroup(it, group.id) { g -> g.copy(kind = if (on) "" else FrameGroup.KIND_FREE) } }
                    },
                )
                Text(
                    "  Componer hacia el centro: cada obra se pega al borde que da al otro cuadro",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
