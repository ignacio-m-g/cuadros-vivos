package app.cuadrosvivos.ai

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.FrameGroup
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.Scene
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Ink
import app.cuadrosvivos.engine.InkScan
import app.cuadrosvivos.engine.InkSpec
import app.cuadrosvivos.engine.Look
import app.cuadrosvivos.engine.Looks
import app.cuadrosvivos.engine.Panel
import app.cuadrosvivos.engine.Renderer
import app.cuadrosvivos.frame.Delivery
import app.cuadrosvivos.frame.History
import app.cuadrosvivos.frame.Pusher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Collections
import kotlin.math.max

/**
 * Imagen disponible en la bandeja. thumb: miniatura para mostrar; full: fichero completo si ya
 * está descargado o generado; candidate: de dónde bajarlo si aún no. (cx, cy): centro de interés.
 */
data class TrayItem(
    val id: String,
    val thumb: File?,
    val full: File?,
    val candidate: Candidate?,
    val label: String,
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    val ok: Boolean = true,
)

/** Dos cuadros que comparten una misma imagen repartida. gap: hueco entre ambos, en anchos de imagen. */
data class SplitInfo(val leftId: String, val rightId: String, val gap: Float)

/** Imagen asignada a un cuadro y pendiente de enviar, con su encuadre. */
data class Pending(
    val item: TrayItem,
    val file: File,
    val cx: Float,
    val cy: Float,
    val zoom: Float,
    val split: SplitInfo? = null,
    val look: Look = Looks.current,
)

/** Flujo: orden -> interpretación -> imágenes en la bandeja -> asignación a cuadros -> envío. */
object Assistant {

    suspend fun interpret(ctx: Context, spoken: String): Order = withContext(Dispatchers.IO) {
        val cfg = Store.load(ctx)
        if (cfg.frames.isEmpty()) throw IOException("Primero da de alta los cuadros")
        val started = System.currentTimeMillis()
        val parsed = try {
            if (cfg.geminiKey.isBlank()) throw IOException("sin clave de Gemini")
            Gemini.parseOrder(cfg, spoken)
        } catch (e: Exception) {
            // Si Gemini falla o tarda demasiado, se interpreta en local para no bloquear el flujo.
            Store.log(ctx, "Intérprete IA falló (${e.message}); se usa el intérprete local")
            Gemini.parseLocally(cfg, spoken)
        }
        val order = aimed(cfg, spoken, parsed)
        val what = if (order.mode == "search") "buscar «${order.query}»" else "generar"
        val secs = (System.currentTimeMillis() - started) / 1000
        val where = if (order.chosen) "en ${order.frames.size} cuadro(s)" else "sin cuadro indicado: se elige a mano"
        Store.log(ctx, "Orden: «$spoken» → $what $where ($secs s)")
        order
    }

    private fun plainText(text: String): String =
        java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /**
     * Una orden que no dice a qué cuadros va («dune»): no se pone en ninguno, se enseñan los
     * resultados para arrastrarlos. La búsqueda se orienta al díptico de Casa si lo hay. Para
     * rellenarlos hay que decirlo («en todos los cuadros», «en los del salón», «en el pequeño»).
     */
    fun aimed(cfg: Config, spoken: String, order: Order): Order {
        if (order.frames.size < cfg.frames.size) return order
        val text = plainText(spoken)
        val words = listOf(
            "todos", "todas", "cada", "cuadros", "marcos", "ambos", "los dos", "los tres", "izquierd", "derech",
            "pequen", "grande", "centr",
        )
        if (words.any { text.contains(it) }) return order
        val names = cfg.frames.map { it.name } + cfg.rooms.map { it.name } + cfg.walls.map { it.name }
        if (names.any { it.isNotBlank() && text.contains(plainText(it)) }) return order
        val group = cfg.groups.firstOrNull { it.joint }
        val members = if (group == null) {
            emptyList()
        } else {
            cfg.framesOf(group).map { f -> cfg.frames.indexOfFirst { it.id == f.id } }.filter { it >= 0 }
        }
        return order.copy(frames = members.ifEmpty { order.frames }, chosen = false)
    }

    /** Una imagen del historial de un cuadro: ya está compuesta a su medida y con su ajuste aplicado. */
    private fun fromHistory(file: File): Boolean = file.path.contains("/history/")

    /**
     * Imagen lista para ponerse en un cuadro. Una ya preparada para tinta, o una de las anteriores
     * del cuadro, va entera y sin ajuste de imagen, que es como se envía tal cual; las demás
     * parten de su centro de interés.
     */
    fun pendingOf(item: TrayItem, file: File): Pending {
        return if (Ink.marked(file) || fromHistory(file)) {
            Pending(item, file, 0.5f, 0.5f, 1f, null, Ink.NEUTRAL)
        } else {
            Pending(item, file, item.cx, item.cy, 1f)
        }
    }

    /** Una imagen ya compuesta para su cuadro y lista para salir. */
    private class Composed(
        val frame: Frame,
        val pending: Pending,
        val jpeg: ByteArray,
        val raw: ByteArray? = null,
        val keep: ByteArray? = null,
    )

    /** Lo que viaja de una imagen preparada: el JPEG y, si el cuadro lo tiene comprobado, sus puntos en bruto. */
    private class Exact(val jpeg: ByteArray, val quality: Int, val raw: ByteArray?)

    /**
     * Una imagen ya preparada que mide justo lo que el cuadro, lista para viajar sin tocarla. En
     * un cuadro con el envío exacto comprobado va además punto por punto, que es como llega al
     * panel idéntica; el JPEG queda de reserva y para la miniatura.
     */
    private fun exact(frame: Frame, file: File): Exact? {
        val bitmap = try {
            BitmapFactory.decodeFile(file.path)
        } catch (e: Throwable) {
            null
        } ?: return null
        val fits = bitmap.width == frame.targetWidth && bitmap.height == frame.targetHeight
        val raw = if (fits && frame.raw && Panel.rawFor(frame.targetWidth, frame.targetHeight)) Panel.pack(bitmap, frame.rawFlip) else null
        // Una preparada en color, a un cuadro sin envío exacto, va sin tramar: el cuadro trama él mismo.
        val tone = Ink.toneFile(file)
        val jpeg = if (raw == null && tone.exists()) Pair(tone.readBytes(), 95) else Ink.transport(bitmap)
        bitmap.recycle()
        return Exact(jpeg.first, jpeg.second, raw)
    }

    /**
     * Lo que muestra ahora cada uno de esos cuadros, según lo último que la app sabe: lo enviado
     * por ella (el original sin pérdida, si fue punto por punto) o lo leído del cuadro al
     * despertarlo. Los cuadros de los que no se sabe nada no aparecen.
     */
    fun shownNow(ctx: Context, frameIds: Collection<String>): Map<String, File> {
        val cfg = Store.load(ctx)
        val out = LinkedHashMap<String, File>()
        for (frame in cfg.ordered()) {
            if (!frameIds.contains(frame.id)) continue
            val exact = if (frame.rawShown) History.list(ctx, frame.id).firstOrNull() else null
            val thumb = Pusher.thumbFile(ctx, frame.id)
            val file = exact ?: (if (thumb.exists() && thumb.length() > 0L) thumb else null)
            if (file != null) out[frame.id] = file
        }
        return out
    }

    /** Nombre de cada modo de preparación, tal como se enseña. */
    fun modeName(mode: String): String = when (mode) {
        FrameGroup.MODE_COLOR -> "Color fiel"
        FrameGroup.MODE_MONO -> "Blanco y negro"
        else -> "Tinta china"
    }

    /** Prefijos con que se etiquetan las imágenes preparadas (también los de versiones anteriores). */
    private val MODE_PREFIXES = listOf("Color fiel · ", "Blanco y negro · ", "Tinta china · ", "Tinta · ", "Monocromo · ")

    /** Una de las anteriores de un cuadro, lista para volver a él sin recomponerla si aún le vale. */
    private fun again(frame: Frame, file: File): Delivery? {
        if (Ink.exactFor(file, frame.targetWidth, frame.targetHeight)) {
            val direct = exact(frame, file)
            if (direct != null) return Delivery(frame, direct.jpeg, false, direct.raw)
        }
        if (!Ink.isPng(file)) return Delivery(frame, file.readBytes(), false)
        // Un PNG que ya no le vale tal cual (el cuadro ha cambiado de tamaño): se compone de nuevo.
        val bitmap = Renderer.fit(file, frame.targetWidth, frame.targetHeight, 0.5f, 0.5f, 1f, Ink.NEUTRAL) ?: return null
        val bytes = Renderer.toJpeg(bitmap)
        bitmap.recycle()
        return Delivery(frame, bytes, false)
    }

    private fun targets(cfg: Config, order: Order): List<Frame> {
        return order.frames.mapNotNull { cfg.frames.getOrNull(it) }
    }

    /** Busca (y revisa con IA) o genera, y devuelve las imágenes para la bandeja, la mejor primero. */
    suspend fun gather(ctx: Context, order: Order, progress: (String) -> Unit): List<TrayItem> =
        withContext(Dispatchers.IO) {
            val cfg = Store.load(ctx)
            val frames = targets(cfg, order)
            if (frames.isEmpty()) throw IOException("No hay cuadros destino")
            if (order.mode == "generate") generate(ctx, cfg, order, frames, progress) else search(ctx, cfg, order, frames[0], progress)
        }

    private fun generate(
        ctx: Context,
        cfg: Config,
        order: Order,
        frames: List<Frame>,
        progress: (String) -> Unit,
    ): List<TrayItem> {
        val out = ArrayList<TrayItem>()
        // Sin clave de Gemini, o si su cuota de imagen está agotada o no existe, se usa el generador gratuito.
        var useFree = cfg.geminiKey.isBlank()
        // Con variantes, se generan varias por cuadro para elegir deslizando.
        val total = frames.size * cfg.variants.coerceIn(1, 3)
        for (n in 0 until total) {
            val frame = frames[n % frames.size]
            var bytes: ByteArray? = null
            if (!useFree) {
                progress("Generando imagen ${out.size + 1} de $total con ${cfg.imageModel}… (hasta 2 min)")
                try {
                    bytes = Gemini.generateImage(cfg, order.prompt)
                } catch (e: ApiException) {
                    if (e.code == 429 || e.code == 403 || e.code == 404) {
                        Store.log(ctx, "Gemini imagen no disponible (${e.code}); se usa el generador gratuito")
                        useFree = true
                    } else {
                        throw e
                    }
                }
            }
            var label = "IA · ${order.prompt.take(120)}"
            if (bytes == null) {
                progress("Generando imagen ${out.size + 1} de $total con el generador gratuito… (hasta 2 min)")
                bytes = Pollinations.generate(order.prompt, frame.targetWidth / 2, frame.targetHeight / 2)
                label = "IA gratuita · ${order.prompt.take(110)}"
            }
            // Las generadas se guardan siempre en la biblioteca: cuestan dinero y se pueden reutilizar.
            val file = Gallery.addBytes(ctx, bytes, label)
            if (Renderer.bounds(file) == null) {
                Gallery.delete(ctx, file)
                throw IOException("La imagen generada no es válida")
            }
            out.add(TrayItem(id = file.path, thumb = file, full = file, candidate = null, label = label))
        }
        return out
    }

    private suspend fun search(
        ctx: Context,
        cfg: Config,
        order: Order,
        first: Frame,
        progress: (String) -> Unit,
    ): List<TrayItem> {
        if (cfg.serperKey.isBlank() && cfg.braveKey.isBlank()) {
            throw IOException("Falta la clave de un buscador en Ajustes (Serper tiene prueba gratuita)")
        }
        progress("Buscando «${order.query}»…")
        // Si la imagen se va a repartir entre dos cuadros, se busca apaisada y del doble de ancho.
        val tall = !order.split && first.targetHeight >= first.targetWidth
        val rankW = if (order.split) first.targetWidth * 2 else first.targetWidth
        var found: List<Candidate>
        if (cfg.serperKey.isNotBlank()) {
            // Primero solo imágenes grandes y de la orientación del cuadro; si hay pocas, se amplía.
            found = try {
                ImageSearch.searchSerper(cfg.serperKey, order.query, true, tall)
            } catch (e: Exception) {
                emptyList()
            }
            if (ImageSearch.rank(found, rankW, first.targetHeight).size < 8) {
                found = found + ImageSearch.searchSerper(cfg.serperKey, order.query, false, tall)
            }
        } else {
            found = ImageSearch.searchBrave(cfg.braveKey, order.query)
        }
        val ranked = ImageSearch.rank(found, rankW, first.targetHeight).take(12)
        Store.log(ctx, "Búsqueda «${order.query}»: ${found.size} resultados, ${ranked.size} con resolución suficiente")
        if (ranked.isEmpty()) throw IOException("Sin resultados con resolución suficiente")

        progress("Descargando miniaturas…")
        val thumbs = coroutineScope {
            ranked.map { c -> async(Dispatchers.IO) { ImageSearch.downloadThumb(ctx, c) } }.awaitAll()
        }
        val usable = ArrayList<Pair<Candidate, File>>()
        ranked.forEachIndexed { i, c ->
            val t = thumbs[i]
            if (t != null) usable.add(Pair(c, t))
        }
        if (usable.isEmpty()) throw IOException("No se pudieron descargar las miniaturas de los resultados")

        // Revisión con IA: descarta cajas, pósters fotografiados, mockups... y da el centro de interés.
        var vets: List<Vet>? = null
        val vetStart = System.currentTimeMillis()
        if (cfg.geminiKey.isNotBlank()) {
            progress("Revisando ${usable.size} candidatas con IA…")
            try {
                val jpegs = usable.map { Renderer.smallJpeg(it.second, 512) ?: ByteArray(0) }
                if (jpegs.all { it.isNotEmpty() }) vets = Gemini.vetImages(cfg, order.query, jpegs)
            } catch (e: Exception) {
                val secs = (System.currentTimeMillis() - vetStart) / 1000L
                Store.log(ctx, "Revisión con IA falló a los $secs s (${e.message}); se usan los resultados sin revisar")
            }
        }

        val scored = usable.mapIndexed { i, pair ->
            val vet = vets?.getOrNull(i) ?: Vet(true, 5, 0.5f, 0.5f)
            val c = pair.first
            val mark = if (vet.ok) "" else "dudosa · "
            val item = TrayItem(
                id = c.url,
                thumb = pair.second,
                full = null,
                candidate = c,
                label = "$mark${c.width}x${c.height} · ${c.title.take(60)}",
                cx = vet.cx,
                cy = vet.cy,
                ok = vet.ok,
            )
            Triple(item, vet.score, i)
        }
        val good = scored.count { it.first.ok }
        if (vets != null) {
            val secs = (System.currentTimeMillis() - vetStart) / 1000L
            Store.log(ctx, "Revisión con IA: $good de ${scored.size} válidas ($secs s)")
        }
        // Válidas primero; dentro de cada grupo, mejor nota y después mejor resolución/proporción.
        return scored.sortedWith(
            compareByDescending<Triple<TrayItem, Int, Int>> { it.first.ok }
                .thenByDescending { it.second }
                .thenBy { it.third },
        ).map { it.first }
    }

    /** Motivo del último fallo de ensureFull, para decírselo al usuario. */
    @Volatile
    var lastProblem: String = ""
        private set

    /** Fichero completo de una imagen de la bandeja; lo descarga si todavía no está. */
    suspend fun ensureFull(ctx: Context, item: TrayItem, frame: Frame): File? = withContext(Dispatchers.IO) {
        lastProblem = ""
        val ready = item.full
        if (ready != null && ready.exists()) {
            ready
        } else {
            val candidate = item.candidate
            if (candidate == null) {
                lastProblem = "la imagen ya no está en el móvil"
                null
            } else {
                val got = ImageSearch.fetchFull(ctx, candidate, frame.targetWidth, frame.targetHeight)
                if (got.first == null) {
                    lastProblem = got.second
                    val host = try {
                        java.net.URI(candidate.url).host ?: candidate.url.take(60)
                    } catch (e: Exception) {
                        candidate.url.take(60)
                    }
                    Store.log(ctx, "No se pudo descargar la imagen de $host: ${got.second}")
                }
                got.first
            }
        }
    }

    /** Frase para el usuario cuando no se ha podido descargar una imagen. */
    fun downloadFailure(): String {
        val why = lastProblem
        return if (why.isBlank()) "No se pudo descargar esa imagen; prueba con otra." else "No se pudo descargar esa imagen: $why. Prueba con otra."
    }

    /**
     * Descarga en segundo plano la versión completa de las mejores candidatas, para que el
     * carrusel las enseñe nítidas y elegir una sea inmediato. onReady recibe cada una al llegar.
     */
    suspend fun prefetch(
        ctx: Context,
        items: List<TrayItem>,
        frame: Frame,
        limit: Int,
        onReady: (TrayItem) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val wanted = items.filter { it.ok && it.full == null && it.candidate != null }.take(limit)
        for (item in wanted) {
            ensureActive()
            val candidate = item.candidate ?: continue
            val file = ImageSearch.download(ctx, candidate, frame.targetWidth, frame.targetHeight)
            if (file != null) onReady(item.copy(full = file))
        }
    }

    /**
     * Dos cuadros del mismo tamaño entre los que repartir una imagen: los dos primeros de
     * "preferred" si coinciden; si no, la pareja de mayor tamaño que haya dada de alta.
     * El primero es el de la izquierda (orden en que aparecen en la pared).
     */
    fun splitPair(cfg: Config, preferred: List<Frame>): Pair<Frame, Frame>? {
        if (preferred.size >= 2 &&
            preferred[0].targetWidth == preferred[1].targetWidth &&
            preferred[0].targetHeight == preferred[1].targetHeight
        ) {
            // Si los dos son de un mismo grupo, manda el orden en que cuelgan: izquierda y derecha.
            val shared = cfg.groupOf(preferred[0].id)
            if (shared != null && shared.frames.contains(preferred[1].id) &&
                shared.frames.indexOf(preferred[1].id) < shared.frames.indexOf(preferred[0].id)
            ) {
                return Pair(preferred[1], preferred[0])
            }
            return Pair(preferred[0], preferred[1])
        }
        // Un díptico dado de alta en la distribución de la casa es la pareja natural.
        for (declared in cfg.groups) {
            val members = cfg.framesOf(declared)
            if (members.size == 2 && members[0].targetWidth == members[1].targetWidth &&
                members[0].targetHeight == members[1].targetHeight
            ) {
                return Pair(members[0], members[1])
            }
        }
        val group = cfg.frames.groupBy { Pair(it.targetWidth, it.targetHeight) }.values
            .filter { it.size >= 2 }
            .maxByOrNull { it[0].targetHeight }
            ?: return null
        return Pair(group[0], group[1])
    }

    /**
     * Encuadres para repartir una imagen apaisada entre dos cuadros contiguos. Con withGap se
     * oculta la franja que caería en el hueco entre ambos, como si fueran dos hojas de una
     * ventana; sin él, cada cuadro muestra una mitad pegada a la otra. Devuelve null si la
     * imagen no es lo bastante apaisada.
     */
    fun splitPendings(
        cfg: Config,
        item: TrayItem,
        file: File,
        left: Frame,
        right: Frame,
        withGap: Boolean,
    ): Map<String, Pending>? {
        val size = Renderer.bounds(file) ?: return null
        val frameAspect = left.targetWidth / left.targetHeight.toFloat()
        val imageAspect = size.first / size.second.toFloat()
        if (imageAspect < frameAspect * 1.15f) return null

        val gap = if (withGap) gapFraction(cfg, left) else 0f
        val g = splitCenters(frameAspect, imageAspect, gap, item.cx, 1f)
        val ready = item.copy(full = file)
        val info = SplitInfo(left.id, right.id, gap)
        val out = LinkedHashMap<String, Pending>()
        out[left.id] = Pending(ready, file, g[0], item.cy, g[2], info)
        out[right.id] = Pending(ready, file, g[1], item.cy, g[2], info)
        return out
    }

    /** Hueco entre las imágenes de dos cuadros contiguos, en anchos de imagen (131 ppp en el de 28,5"). */
    fun gapFraction(cfg: Config, frame: Frame): Float {
        val widthCm = frame.targetWidth / 131f * 2.54f
        return (cfg.gapCm / widthCm).coerceIn(0f, 1.5f)
    }

    /**
     * Geometría del reparto para un centro y un zoom dados, ya ajustados a lo posible.
     * Devuelve [cx izquierdo, cx derecho, zoom, centro, ancho de cada mitad, ancho total],
     * todo en fracciones de la imagen. Vale para imágenes más apaisadas que el cuadro.
     */
    fun splitCenters(frameAspect: Float, imageAspect: Float, gap: Float, center: Float, zoom: Float): FloatArray {
        val minZoom = max(1f, (2f + gap) * frameAspect / imageAspect)
        val z = zoom.coerceIn(minZoom, max(minZoom, 6f))
        val part = (frameAspect / imageAspect) / z
        val span = ((2f + gap) * part).coerceAtMost(1f)
        val c = center.coerceIn(span / 2f, 1f - span / 2f)
        return floatArrayOf(c - span / 2f + part / 2f, c + span / 2f - part / 2f, z, c, part, span)
    }

    /** Reparte las mejores imágenes entre los cuadros que pedía la orden, una distinta por cuadro. */
    suspend fun autoAssign(
        ctx: Context,
        order: Order,
        items: List<TrayItem>,
        progress: (String) -> Unit,
    ): Map<String, Pending> {
        val cfg = Store.load(ctx)
        val out = LinkedHashMap<String, Pending>()
        val pool = items.filter { it.ok }.ifEmpty { items }
        if (order.split) {
            val pair = splitPair(cfg, targets(cfg, order))
            if (pair != null) {
                for (item in pool) {
                    progress("Preparando la imagen para repartirla…")
                    val file = ensureFull(ctx, item, pair.first) ?: continue
                    val parts = splitPendings(cfg, item, file, pair.first, pair.second, true)
                    if (parts != null) return parts
                }
            }
        }
        var index = 0
        for (frame in targets(cfg, order)) {
            var file: File? = null
            var chosen: TrayItem? = null
            while (file == null && index < pool.size) {
                val item = pool[index]
                index++
                progress("Preparando imagen para ${frame.name}…")
                file = ensureFull(ctx, item, frame)
                if (file != null) chosen = item
            }
            if (file != null && chosen != null) {
                val ready = chosen.copy(full = file)
                out[frame.id] = pendingOf(ready, file)
            }
        }
        return out
    }

    /**
     * Envía cada imagen pendiente a su cuadro, todos a la vez. Devuelve el mensaje y los ids de
     * cuadro que sí la recibieron. onFrames recibe en cada momento los cuadros aún en curso.
     */
    suspend fun send(
        ctx: Context,
        list: List<Pair<Frame, Pending>>,
        onFrames: (Set<String>) -> Unit = {},
        progress: (String) -> Unit,
    ): Pair<String, List<String>> {
        if (list.isEmpty()) return Pair("No hay nada que enviar.", emptyList())

        // Primero se componen las imágenes de una en una (es rápido y evita picos de memoria).
        progress("Preparando ${list.size} imagen(es)…")
        // Si el envío exacto está activado en un cuadro se lee de lo guardado, no de la copia que
        // traiga la pantalla: puede haberse desactivado solo en el envío anterior.
        val stored = Store.load(ctx).frames.associateBy { it.id }
        val ready = ArrayList<Composed>()
        for (pair in list) {
            val frame = pair.first
            val p = pair.second
            val composed = withContext(Dispatchers.Default) {
                // Una imagen ya preparada para este panel viaja tal cual: ni se reescala ni se le
                // aplica el ajuste de imagen, que es lo que le haría perder la tinta pura.
                val whole = p.split == null && p.zoom <= 1.001f
                val prepared = Ink.isPrepared(p.file)
                val direct = if (prepared && whole && Ink.exactFor(p.file, frame.targetWidth, frame.targetHeight)) {
                    val known = stored[frame.id]
                    exact(if (known != null) frame.copy(raw = known.raw, rawFlip = known.rawFlip) else frame, p.file)
                } else {
                    null
                }
                // Una de las anteriores de este cuadro ya es exactamente lo que se le envió: se reenvía
                // el mismo fichero, sin componerla ni aplicarle el ajuste por segunda vez.
                val size = if (whole && direct == null && fromHistory(p.file) && !Ink.isPng(p.file)) Renderer.bounds(p.file) else null
                val past = size != null && size.first == frame.targetWidth && size.second == frame.targetHeight
                if (direct != null) {
                    val bare = direct.raw
                    if (bare != null) {
                        Store.log(
                            ctx,
                            "${frame.name}: imagen preparada para tinta; se envía tal cual, punto por punto " +
                                "(${bare.size / 1024} KB en bruto)",
                        )
                    } else {
                        Store.log(
                            ctx,
                            "${frame.name}: imagen preparada para tinta; se envía sin reescalar ni ajustar " +
                                "(JPEG de calidad ${direct.quality}, ${direct.jpeg.size / 1024} KB)",
                        )
                    }
                    // Entre las anteriores del cuadro queda el original, sin pérdida.
                    Composed(frame, p, direct.jpeg, bare, p.file.readBytes())
                } else if (past) {
                    Store.log(ctx, "${frame.name}: imagen ya compuesta en un envío anterior; se reenvía tal cual")
                    Composed(frame, p, p.file.readBytes())
                } else {
                    if (Ink.marked(p.file)) {
                        Store.log(
                            ctx,
                            "${frame.name}: la imagen estaba preparada para tinta, pero para otro tamaño o con otro " +
                                "encuadre; se recompone y puede perder la tinta pura",
                        )
                    }
                    val bitmap = Renderer.fit(p.file, frame.targetWidth, frame.targetHeight, p.cx, p.cy, p.zoom, p.look)
                    if (bitmap == null) {
                        null
                    } else {
                        val bytes = Renderer.toJpeg(bitmap)
                        bitmap.recycle()
                        Composed(frame, p, bytes)
                    }
                }
            }
            if (composed != null) ready.add(composed)
        }

        // Después, a los cuadros: se despiertan todos y, cuando están listos, la imagen sale hacia
        // todos a la vez para que repinten juntos (lo hace Pusher.sendAll).
        val active = Collections.synchronizedSet(HashSet<String>())
        for (t in ready) active.add(t.frame.id)
        onFrames(HashSet(active))
        progress(
            if (ready.size > 1) {
                "Despertando ${ready.size} cuadros… (si están dormidos puede tardar un minuto)"
            } else {
                "Enviando a ${ready.firstOrNull()?.frame?.name ?: "el cuadro"}… (si está dormido puede tardar un minuto)"
            },
        )
        val sync = Store.load(ctx).syncRepaint
        val deliveries = ready.map { Delivery(it.frame, it.jpeg, true, it.raw, it.keep) }
        val outcomes = Pusher.sendAll(ctx, deliveries, sync, progress) { frameId, _ ->
            active.remove(frameId)
            onFrames(HashSet(active))
        }
        onFrames(emptySet())
        val sent = ArrayList<String>()
        val reasons = ArrayList<String>()
        for (t in ready) {
            val outcome = outcomes[t.frame.id]
            if (outcome != null && outcome.ok) {
                sent.add(t.frame.id)
                // Lo enviado también queda en la biblioteca (salvo escenas, historial y lo leído de los cuadros).
                val path = t.pending.file.path
                val own = path.contains("/scenes/") || path.contains("/history/") || path.contains("/en-cuadros/")
                if (!own) Gallery.addCopy(ctx, t.pending.file, t.pending.item.label)
            } else if (outcome != null && outcome.why.isNotBlank()) {
                reasons.add("${t.frame.name}: ${outcome.why}")
            }
        }
        val failed = list.size - sent.size
        val message = if (failed == 0) {
            "Enviadas ${sent.size}. El cuadro tarda en torno a medio minuto en repintar."
        } else {
            val detail = if (reasons.isEmpty()) "" else reasons.joinToString(". ") + ". "
            "Enviadas ${sent.size}; $failed no respondieron. ${detail}Mira ⚙ → Log para el detalle."
        }
        return Pair(message, sent)
    }

    /** Lo leído de los cuadros: las imágenes y los nombres de los cuadros que no respondieron. */
    class FrameImages(val items: List<TrayItem>, val missing: List<String>)

    /** Carpeta donde se guardan, para siempre, las imágenes traídas de un cuadro. */
    private fun frameFolder(ctx: Context, frameId: String): File {
        val safe = frameId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(File(ctx.filesDir, "en-cuadros"), safe)
    }

    private fun safeName(path: String): String = path.trimStart('/').replace(Regex("[^A-Za-z0-9._-]"), "_")

    /** Lo ya traído de los cuadros, sin despertarlos: lo que se enseña al abrir la app. */
    fun storedFrameImages(ctx: Context): List<TrayItem> {
        val cfg = Store.load(ctx)
        val out = ArrayList<TrayItem>()
        for (frame in cfg.ordered()) {
            val folder = frameFolder(ctx, frame.id)
            val index = File(folder, "indice.json")
            if (!index.exists()) continue
            val arr = try {
                JSONArray(index.readText())
            } catch (e: Exception) {
                continue
            }
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val file = File(folder, o.optString("file"))
                if (!file.exists()) continue
                val name = o.optString("path").substringAfterLast('/')
                out.add(TrayItem(id = file.path, thumb = file, full = file, candidate = null, label = "${frame.name} · $name"))
            }
        }
        return out
    }

    /**
     * Pone al día las imágenes guardadas en los cuadros (las puestas con la app de BLOOMIN8) para
     * reutilizarlas en cualquiera. Lo ya traído se conserva: de cada cuadro solo se descarga lo
     * nuevo y se olvida lo que el cuadro ya no tiene. Un cuadro que no responde conserva lo suyo.
     */
    suspend fun loadFromFrames(ctx: Context, progress: (String) -> Unit): FrameImages = withContext(Dispatchers.IO) {
        val cfg = Store.load(ctx)
        progress("Despertando los cuadros y leyendo sus imágenes… (puede tardar un par de minutos)")
        // Primero se despiertan todos y después se leen: con el móvil bajando imágenes por la
        // Wi-Fi, a su Bluetooth le cuesta mucho más conectar con los cuadros que faltan.
        val awake = Pusher.rouse(ctx, cfg.frames, progress)
        progress("Comprobando qué hay de nuevo en los cuadros…")
        val missing = coroutineScope {
            cfg.frames.map { frame ->
                async {
                    val listed = if (awake.contains(frame.id)) Pusher.listImages(ctx, frame) else null
                    if (listed == null) {
                        if (!awake.contains(frame.id)) Store.log(ctx, "${frame.name}: no responde; no se pueden leer sus imágenes (se conserva lo ya traído)")
                        return@async frame.name
                    }
                    val folder = frameFolder(ctx, frame.id)
                    folder.mkdirs()
                    // Fuera lo que puso esta misma app y lo que no es una imagen (los datos del envío exacto).
                    val entries = listed
                        .filter {
                            val name = it.first.substringAfterLast('/')
                            !name.startsWith("cv_") && !name.endsWith(".bin")
                        }
                        .sortedByDescending { it.second }
                    val kept = JSONArray()
                    val keepFiles = HashSet<String>()
                    var fresh = 0
                    var already = 0
                    val problems = ArrayList<String>()
                    for (entry in entries) {
                        val local = safeName(entry.first)
                        val file = File(folder, local)
                        if (file.exists() && file.length() > 0L && Renderer.bounds(file) != null) {
                            already++
                        } else {
                            progress("${frame.name}: descargando ${entry.first.substringAfterLast('/')}…")
                            val bytes = Pusher.fetch(frame, entry.first)
                            if (bytes == null) {
                                problems.add("${entry.first.substringAfterLast('/')} (no se pudo descargar)")
                                continue
                            }
                            file.writeBytes(bytes)
                            if (Renderer.bounds(file) == null) {
                                problems.add("${entry.first.substringAfterLast('/')} (no es una imagen legible, ${bytes.size / 1024} KB)")
                                file.delete()
                                continue
                            }
                            fresh++
                        }
                        keepFiles.add(local)
                        kept.put(JSONObject().put("path", entry.first).put("time", entry.second).put("file", local))
                    }
                    // Lo que el cuadro ya no tiene se olvida.
                    folder.listFiles()?.forEach { f -> if (f.name != "indice.json" && !keepFiles.contains(f.name)) f.delete() }
                    File(folder, "indice.json").writeText(kept.toString())
                    val skipped = listed.size - entries.size
                    Store.log(
                        ctx,
                        "${frame.name}: $fresh nuevas, $already ya traídas" +
                            (if (skipped > 0) ", $skipped puestas por esta app (no se traen)" else "") +
                            (if (problems.isNotEmpty()) "; sin traer: ${problems.joinToString(", ")}" else ""),
                    )
                    null
                }
            }.awaitAll().filterNotNull()
        }
        FrameImages(storedFrameImages(ctx), missing)
    }

    /** Copia a la biblioteca las fotos elegidas en el selector del sistema (incluye Google Fotos). */
    suspend fun importUris(ctx: Context, uris: List<Uri>): List<File> = withContext(Dispatchers.IO) {
        val out = ArrayList<File>()
        for (uri in uris) {
            try {
                val input = ctx.contentResolver.openInputStream(uri) ?: continue
                val file = input.use { Gallery.addStream(ctx, it, "Foto importada") }
                if (Renderer.bounds(file) == null) {
                    Gallery.delete(ctx, file)
                } else {
                    Ink.adopt(file)
                    out.add(file)
                }
            } catch (e: Exception) {
                Store.log(ctx, "No se pudo importar una foto: ${e.message}")
            }
        }
        out
    }

    /**
     * Convierte un grupo de fotos en una rotación dentro de los cuadros elegidos: cada foto se
     * encuadra (con IA si se pide), se le aplica el ajuste de imagen actual y se sube; después
     * es el propio cuadro quien las va cambiando cada "hours" horas.
     */
    suspend fun createRotation(
        ctx: Context,
        files: List<File>,
        frameIds: Set<String>,
        hours: Float,
        autoFrame: Boolean,
        progress: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val cfg = Store.load(ctx)
        val frames = cfg.frames.filter { frameIds.contains(it.id) }
        if (frames.isEmpty() || files.isEmpty()) throw IOException("Elige al menos una foto y un cuadro")

        // Centro de interés de cada foto, para no cortar caras al pasar a vertical.
        val focus = ArrayList<Pair<Float, Float>>()
        for (f in files) focus.add(Pair(0.5f, 0.5f))
        if (autoFrame && cfg.geminiKey.isNotBlank()) {
            var done = 0
            for (chunk in files.indices.chunked(10)) {
                progress("Encuadrando con IA… ($done de ${files.size})")
                try {
                    val jpegs = chunk.map { Renderer.smallJpeg(files[it], 512) ?: ByteArray(0) }
                    if (jpegs.all { it.isNotEmpty() }) {
                        val vets = Gemini.vetImages(cfg, "fotografías personales; solo importa el centro de interés para recortarlas", jpegs)
                        chunk.forEachIndexed { k, index -> focus[index] = Pair(vets[k].cx, vets[k].cy) }
                    }
                } catch (e: Exception) {
                    Store.log(ctx, "Encuadre con IA falló en un lote (${e.message}); esas fotos van centradas")
                }
                done += chunk.size
            }
        }

        val look = Looks.current
        val seconds = (hours * 3600f).toInt().coerceAtLeast(300)
        // Antes de subir nada se despiertan todos (mismo motivo que al leer los cuadros).
        val awake = Pusher.rouse(ctx, frames, progress)
        val asleep = frames.filter { !awake.contains(it.id) }
        for (frame in asleep) Store.log(ctx, "${frame.name}: no responde; no se pudo crear la rotación")
        val results = coroutineScope {
            frames.filter { awake.contains(it.id) }.map { frame ->
                async {
                    val uploaded = Pusher.rotation(
                        ctx, frame, files.size, seconds,
                        { i ->
                            val bitmap = Renderer.fit(files[i], frame.targetWidth, frame.targetHeight, focus[i].first, focus[i].second, 1f, look)
                            if (bitmap == null) {
                                null
                            } else {
                                val bytes = Renderer.toJpeg(bitmap)
                                bitmap.recycle()
                                bytes
                            }
                        },
                        progress,
                    )
                    Pair(frame.name, uploaded)
                }
            }.awaitAll()
        }
        val ok = results.filter { it.second > 0 }
        if (ok.isEmpty()) throw IOException("Ningún cuadro aceptó la rotación. Mira ⚙ → Log.")
        // Se informa del intervalo real: por debajo de cinco minutos el cuadro no rota.
        val every = if (hours >= 1f) "${hours.toString().removeSuffix(".0")} h" else "${seconds / 60} min"
        val failed = frames.map { it.name }.filter { name -> ok.none { it.first == name } }
        val missing = if (failed.isEmpty()) "" else " No se pudo en ${failed.joinToString(", ")}: mira ⚙ → Log."
        "Rotación en marcha en ${ok.joinToString(", ") { it.first }}: ${ok[0].second} fotos, cambio cada $every. La hace el propio cuadro.$missing"
    }

    /**
     * Convierte una escena guardada en envíos. Si la escena es de una habitación o de un grupo,
     * cada imagen va al cuadro que ocupa hoy su puesto (el de la izquierda sigue yendo a la
     * izquierda aunque los cuadros se hayan cambiado de sitio); si no, a su cuadro de siempre.
     */
    fun scenePendings(config: Config, scene: Scene): List<Pair<Frame, Pending>> {
        val frames = config.frames.associateBy { it.id }
        val scope = config.framesOfScope(scene.roomId, scene.groupId)
        val byPlace = scope.isNotEmpty() && scene.entries.all { it.pos >= 0 && it.pos < scope.size }
        val taken = HashSet<String>()
        val out = ArrayList<Pair<Frame, Pending>>()
        for (entry in scene.entries) {
            val frame = (if (byPlace) scope[entry.pos] else frames[entry.frameId]) ?: continue
            if (!taken.add(frame.id)) continue
            val item = TrayItem(
                id = entry.file.path,
                thumb = Ink.shown(entry.file),
                full = entry.file,
                candidate = null,
                label = scene.name,
            )
            val look = if (Ink.marked(entry.file)) Ink.NEUTRAL else Looks.current
            out.add(Pair(frame, Pending(item, entry.file, entry.cx, entry.cy, entry.zoom, null, look)))
        }
        return out
    }

    /**
     * Prepara una obra para un cuadro de tinta electrónica y la guarda en la biblioteca, a la
     * resolución exacta del panel y solo con sus colores, lista para enviarse sin más retoques.
     */
    suspend fun prepare(
        ctx: Context,
        source: File,
        label: String,
        frame: Frame,
        scan: InkScan,
        spec: InkSpec,
    ): TrayItem = withContext(Dispatchers.Default) {
        val started = System.currentTimeMillis()
        val w = frame.targetWidth
        val h = frame.targetHeight
        val full = Ink.render(source, scan, spec, w, h, true) ?: throw IOException("No se pudo leer la imagen original")
        val png = Ink.png(full.bitmap)
        full.bitmap.recycle()
        val kind = modeName(spec.mode)
        val plain = MODE_PREFIXES.fold(label) { acc, prefix -> acc.removePrefix(prefix) }
        val text = "$kind · ${plain.ifBlank { "obra" }}".take(160)
        val file = Gallery.addBytes(ctx, png, text)
        // Vista reducida en tonos continuos: es lo que se enseña en la app (el tramado, reducido, se ve a puntos).
        val small = Ink.render(source, scan, spec, max(1, w / 4), max(1, h / 4), false)
        if (small != null) {
            Ink.previewFile(file).writeBytes(Ink.jpeg(small.bitmap, 90))
            small.bitmap.recycle()
        }
        // En color, también la versión sin tramar a tamaño completo: es la que va a un cuadro sin envío exacto.
        if (spec.isColor) {
            val tone = Ink.render(source, scan, spec, w, h, false)
            if (tone != null) {
                Ink.toneFile(file).writeBytes(Ink.jpeg(tone.bitmap, 95))
                tone.bitmap.recycle()
            }
        }
        val note = JSONObject()
        note.put("w", w)
        note.put("h", h)
        note.put("mode", spec.mode)
        note.put("frame", frame.id)
        note.put("source", plain.take(160))
        note.put("gamma", full.gamma.toDouble())
        note.put("blank", full.blank.toDouble())
        note.put("spec", spec.toJson())
        Ink.noteFile(file).writeText(note.toString())
        val secs = (System.currentTimeMillis() - started) / 100L / 10f
        val grown = if (full.upscale > 1.03f) ", original ampliado x${(full.upscale * 100f).toInt() / 100f}" else ""
        Store.log(
            ctx,
            if (spec.isColor) {
                "Preparada en $kind para ${frame.name}: ${w}x$h, seis tintas$grown, ${png.size / 1024} KB en $secs s"
            } else {
                "Preparada para tinta ($kind) para ${frame.name}: ${w}x$h, gamma ${(full.gamma * 100f).toInt() / 100f}, " +
                    "${full.seals} sello(s) en rojo$grown, ${png.size / 1024} KB en $secs s"
            },
        )
        TrayItem(id = file.path, thumb = Ink.shown(file), full = file, candidate = null, label = text)
    }

    /** Resumen de un envío a varios cuadros que no son imágenes de la biblioteca (identificar, restaurar). */
    private fun summary(done: String, frames: List<Frame>, outcomes: Map<String, app.cuadrosvivos.frame.Outcome>): String {
        val ok = frames.filter { outcomes[it.id]?.ok == true }
        val failed = frames.filter { outcomes[it.id]?.ok != true }
        if (failed.isEmpty()) return "$done en ${ok.size} cuadro(s). Tardan en torno a medio minuto en repintar."
        val reasons = failed.joinToString(". ") { f ->
            val why = outcomes[f.id]?.why ?: ""
            if (why.isBlank()) f.name else "${f.name}: $why"
        }
        return "$done en ${ok.size}; ${failed.size} no respondieron. $reasons. Mira ⚙ → Log para el detalle."
    }

    /**
     * Identificar: cada cuadro enseña un número grande, su nombre y dónde está dado de alta, para
     * saber cuál es cuál en la pared. La tarjeta no pasa a sus imágenes anteriores.
     */
    suspend fun identify(ctx: Context, progress: (String) -> Unit): String {
        val cfg = Store.load(ctx)
        val frames = cfg.ordered()
        if (frames.isEmpty()) return "No hay cuadros dados de alta."
        progress("Preparando las tarjetas…")
        val deliveries = withContext(Dispatchers.Default) {
            frames.mapIndexed { i, frame ->
                val card = Ink.numberCard(
                    i + 1,
                    frame.name.ifBlank { "Cuadro ${i + 1}" },
                    cfg.placeLabel(frame.id),
                    frame.targetWidth,
                    frame.targetHeight,
                )
                val bytes = Renderer.toJpeg(card)
                card.recycle()
                Delivery(frame, bytes, false)
            }
        }
        progress("Despertando ${frames.size} cuadro(s) para identificarlos… (si duermen, puede tardar un minuto)")
        val outcomes = Pusher.sendAll(ctx, deliveries, cfg.syncRepaint, progress)
        Store.log(ctx, "Identificar: tarjetas enviadas a ${outcomes.values.count { it.ok }} de ${frames.size} cuadro(s)")
        return summary("Tarjeta con su número", frames, outcomes)
    }

    /** Si hay algo que restaurar: algún cuadro con una imagen anterior enviada desde la app. */
    fun canRestore(ctx: Context): Boolean = Store.load(ctx).frames.any { History.list(ctx, it.id).isNotEmpty() }

    /** Vuelve a poner en cada cuadro la última imagen que se le envió desde la app (después de identificar). */
    suspend fun restore(ctx: Context, progress: (String) -> Unit): String {
        val cfg = Store.load(ctx)
        val deliveries = withContext(Dispatchers.IO) {
            cfg.ordered().mapNotNull { frame ->
                val last = History.list(ctx, frame.id).firstOrNull()
                if (last == null) null else again(frame, last)
            }
        }
        if (deliveries.isEmpty()) return "Ningún cuadro tiene una imagen anterior enviada desde esta app."
        progress("Devolviendo a ${deliveries.size} cuadro(s) su imagen anterior…")
        val outcomes = Pusher.sendAll(ctx, deliveries, cfg.syncRepaint, progress)
        return summary("Imagen anterior repuesta", deliveries.map { it.frame }, outcomes)
    }

    /** Cuadros en los que existe el envío exacto: los de 28,5″ colgados en vertical. */
    fun exactCapable(cfg: Config): List<Frame> = cfg.ordered().filter { Panel.rawFor(it.targetWidth, it.targetHeight) }

    /**
     * Prueba del envío exacto: manda a cada cuadro de 28,5″ una tarjeta con las seis tintas, punto
     * por punto, sin recurrir al JPEG si no la admite. No activa nada: es el usuario quien dice
     * después cómo se ve. Devuelve el mensaje y los ids de los cuadros que aceptaron la tarjeta.
     */
    suspend fun testExact(ctx: Context, progress: (String) -> Unit): Pair<String, List<String>> {
        val cfg = Store.load(ctx)
        val order = cfg.ordered()
        val frames = exactCapable(cfg)
        if (frames.isEmpty()) {
            return Pair("El envío exacto solo existe para el panel de 28,5″ (2160 × 3060) y no hay ninguno dado de alta.", emptyList())
        }
        progress("Preparando la tarjeta de prueba…")
        val deliveries = withContext(Dispatchers.Default) {
            frames.mapNotNull { frame ->
                val number = order.indexOfFirst { it.id == frame.id } + 1
                val card = Panel.testCard(number, frame.name.ifBlank { "Cuadro $number" }, frame.targetWidth, frame.targetHeight)
                val raw = Panel.pack(card, frame.rawFlip)
                val jpeg = Renderer.toJpeg(card)
                card.recycle()
                if (raw == null) null else Delivery(frame, jpeg, false, raw, null, true)
            }
        }
        progress("Despertando ${frames.size} cuadro(s) para la prueba… (si duermen, puede tardar un minuto)")
        val outcomes = Pusher.sendAll(ctx, deliveries, cfg.syncRepaint, progress)
        val ok = frames.filter { outcomes[it.id]?.ok == true }
        Store.log(ctx, "Prueba de envío exacto: tarjeta enviada punto por punto a ${ok.size} de ${frames.size} cuadro(s)")
        val message = if (ok.size == frames.size) {
            "Tarjeta de prueba enviada punto por punto a ${ok.size} cuadro(s). Tardan en torno a medio minuto en repintar."
        } else {
            val reasons = frames.filter { outcomes[it.id]?.ok != true }.joinToString(". ") { f ->
                val why = outcomes[f.id]?.why ?: ""
                if (why.isBlank()) "${f.name}: no respondió" else "${f.name}: $why"
            }
            "Tarjeta de prueba enviada a ${ok.size} de ${frames.size}. $reasons. Mira ⚙ → Log para el detalle."
        }
        return Pair(message, ok.map { it.id })
    }

    /**
     * Lo que el usuario dice tras la prueba (o al tocar el interruptor de un cuadro): activar o
     * desactivar el envío exacto. Con turn, en vez de eso se le da media vuelta a la imagen, y
     * queda sin activar hasta que se vuelva a probar.
     */
    fun setExact(ctx: Context, ids: List<String>, on: Boolean, turn: Boolean = false) {
        if (ids.isEmpty()) return
        for (id in ids) {
            Store.updateFrame(ctx, id) { if (turn) it.copy(raw = false, rawFlip = !it.rawFlip) else it.copy(raw = on) }
        }
        val names = Store.load(ctx).frames.filter { ids.contains(it.id) }.joinToString(", ") { it.name }
        val what = when {
            turn -> "se gira media vuelta; pendiente de volver a probar"
            on -> "activado"
            else -> "desactivado"
        }
        Store.log(ctx, "Envío exacto en $names: $what")
    }

    /** Sustituye la imagen pendiente por una versión de más resolución hecha con el modelo de imagen. */
    suspend fun upscale(ctx: Context, p: Pending): Pending = withContext(Dispatchers.IO) {
        val cfg = Store.load(ctx)
        if (cfg.geminiKey.isBlank()) throw IOException("Para mejorar la resolución hace falta la clave de Gemini")
        val before = Renderer.bounds(p.file)
        val jpeg = Renderer.jpegLimited(p.file, 2048) ?: throw IOException("No se pudo leer la imagen")
        val bytes = Gemini.upscale(cfg, jpeg)
        val label = "Mejorada · ${p.item.label}".take(160)
        val file = Gallery.addBytes(ctx, bytes, label)
        val after = Renderer.bounds(file)
        if (after == null) {
            Gallery.delete(ctx, file)
            throw IOException("La imagen mejorada no es válida")
        }
        Store.log(ctx, "Mejora con IA: ${before?.first}x${before?.second} → ${after.first}x${after.second}")
        if (before != null && after.first <= before.first) {
            Gallery.delete(ctx, file)
            throw IOException("El modelo no devolvió más resolución (${after.first}x${after.second})")
        }
        p.copy(item = p.item.copy(id = file.path, thumb = file, full = file, candidate = null, label = label), file = file)
    }

    /** Limpia descargas temporales de más de un día (caché propia de la app). */
    fun clearCache(ctx: Context) {
        val files = ctx.cacheDir.listFiles() ?: return
        val limit = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        for (f in files) {
            val temp = f.name.startsWith("cand_") || f.name.startsWith("th_") || f.name.startsWith("gen_")
            if (f.isFile && temp && f.lastModified() < limit) f.delete()
        }
    }
}
