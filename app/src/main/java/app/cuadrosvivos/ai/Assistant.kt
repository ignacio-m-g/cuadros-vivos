package app.cuadrosvivos.ai

import android.content.Context
import android.net.Uri
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.Scene
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Look
import app.cuadrosvivos.engine.Looks
import app.cuadrosvivos.engine.Renderer
import app.cuadrosvivos.frame.Delivery
import app.cuadrosvivos.frame.Pusher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
        val order = try {
            if (cfg.geminiKey.isBlank()) throw IOException("sin clave de Gemini")
            Gemini.parseOrder(cfg, spoken)
        } catch (e: Exception) {
            // Si Gemini falla o tarda demasiado, se interpreta en local para no bloquear el flujo.
            Store.log(ctx, "Intérprete IA falló (${e.message}); se usa el intérprete local")
            Gemini.parseLocally(cfg, spoken)
        }
        val what = if (order.mode == "search") "buscar «${order.query}»" else "generar"
        val secs = (System.currentTimeMillis() - started) / 1000
        Store.log(ctx, "Orden: «$spoken» → $what en ${order.frames.size} cuadro(s) ($secs s)")
        order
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
        if (cfg.geminiKey.isNotBlank()) {
            progress("Revisando ${usable.size} candidatas con IA…")
            try {
                val jpegs = usable.map { Renderer.smallJpeg(it.second, 512) ?: ByteArray(0) }
                if (jpegs.all { it.isNotEmpty() }) vets = Gemini.vetImages(cfg, order.query, jpegs)
            } catch (e: Exception) {
                Store.log(ctx, "Revisión con IA falló (${e.message}); se usan los resultados sin revisar")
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
        if (vets != null) Store.log(ctx, "Revisión con IA: $good de ${scored.size} válidas")
        // Válidas primero; dentro de cada grupo, mejor nota y después mejor resolución/proporción.
        return scored.sortedWith(
            compareByDescending<Triple<TrayItem, Int, Int>> { it.first.ok }
                .thenByDescending { it.second }
                .thenBy { it.third },
        ).map { it.first }
    }

    /** Fichero completo de una imagen de la bandeja; lo descarga si todavía no está. */
    suspend fun ensureFull(ctx: Context, item: TrayItem, frame: Frame): File? = withContext(Dispatchers.IO) {
        val ready = item.full
        if (ready != null && ready.exists()) {
            ready
        } else {
            val candidate = item.candidate
            if (candidate == null) null else ImageSearch.download(ctx, candidate, frame.targetWidth, frame.targetHeight)
        }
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
            return Pair(preferred[0], preferred[1])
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
                out[frame.id] = Pending(ready, file, ready.cx, ready.cy, 1f)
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
        val ready = ArrayList<Triple<Frame, Pending, ByteArray>>()
        for (pair in list) {
            val frame = pair.first
            val p = pair.second
            val jpeg = withContext(Dispatchers.Default) {
                val bitmap = Renderer.fit(p.file, frame.targetWidth, frame.targetHeight, p.cx, p.cy, p.zoom, p.look)
                if (bitmap == null) {
                    null
                } else {
                    val bytes = Renderer.toJpeg(bitmap)
                    bitmap.recycle()
                    bytes
                }
            }
            if (jpeg != null) ready.add(Triple(frame, p, jpeg))
        }

        // Después, a los cuadros: se despiertan todos y, cuando están listos, la imagen sale hacia
        // todos a la vez para que repinten juntos (lo hace Pusher.sendAll).
        val active = Collections.synchronizedSet(HashSet<String>())
        for (t in ready) active.add(t.first.id)
        onFrames(HashSet(active))
        progress(
            if (ready.size > 1) {
                "Despertando ${ready.size} cuadros… (si están dormidos puede tardar un minuto)"
            } else {
                "Enviando a ${ready.firstOrNull()?.first?.name ?: "el cuadro"}… (si está dormido puede tardar un minuto)"
            },
        )
        val sync = Store.load(ctx).syncRepaint
        val outcomes = Pusher.sendAll(ctx, ready.map { Delivery(it.first, it.third) }, sync, progress) { frameId, _ ->
            active.remove(frameId)
            onFrames(HashSet(active))
        }
        onFrames(emptySet())
        val sent = ArrayList<String>()
        val reasons = ArrayList<String>()
        for (t in ready) {
            val outcome = outcomes[t.first.id]
            if (outcome != null && outcome.ok) {
                sent.add(t.first.id)
                // Lo enviado también queda en la biblioteca (salvo escenas, historial y lo leído de los cuadros).
                val path = t.second.file.path
                val own = path.contains("/scenes/") || path.contains("/history/") || t.second.file.name.startsWith("dev_")
                if (!own) Gallery.addCopy(ctx, t.second.file, t.second.item.label)
            } else if (outcome != null && outcome.why.isNotBlank()) {
                reasons.add("${t.first.name}: ${outcome.why}")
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

    /**
     * Trae las imágenes que ya están guardadas en los cuadros (las puestas con la app de
     * BLOOMIN8) para poder reutilizarlas en cualquiera. Despierta los cuadros si hace falta.
     */
    suspend fun loadFromFrames(ctx: Context, progress: (String) -> Unit): FrameImages = withContext(Dispatchers.IO) {
        val cfg = Store.load(ctx)
        progress("Despertando los cuadros y leyendo sus imágenes… (puede tardar un par de minutos)")
        // Primero se despiertan todos y después se leen: con el móvil bajando imágenes por la
        // Wi-Fi, a su Bluetooth le cuesta mucho más conectar con los cuadros que faltan.
        val awake = Pusher.rouse(ctx, cfg.frames, progress)
        progress("Leyendo las imágenes de los cuadros…")
        val perFrame = coroutineScope {
            cfg.frames.map { frame ->
                async {
                    val out = ArrayList<TrayItem>()
                    val listed = if (awake.contains(frame.id)) Pusher.listImages(ctx, frame) else null
                    if (!awake.contains(frame.id)) Store.log(ctx, "${frame.name}: no responde; no se pueden leer sus imágenes")
                    val entries = (listed ?: emptyList())
                        .filter { !it.first.substringAfterLast('/').startsWith("cv_") }
                        .sortedByDescending { it.second }
                        .take(24)
                    for (entry in entries) {
                        val safe = entry.first.replace(Regex("[^A-Za-z0-9._-]"), "_")
                        val file = File(ctx.cacheDir, "dev_${frame.id.take(8)}_$safe")
                        if (!file.exists() || file.length() == 0L) {
                            val bytes = Pusher.fetch(frame, entry.first) ?: continue
                            file.writeBytes(bytes)
                        }
                        if (Renderer.bounds(file) == null) {
                            file.delete()
                            continue
                        }
                        val name = entry.first.substringAfterLast('/')
                        out.add(TrayItem(id = file.path, thumb = file, full = file, candidate = null, label = "${frame.name} · $name"))
                    }
                    Pair(out, if (listed == null) frame.name else null)
                }
            }.awaitAll()
        }
        FrameImages(perFrame.flatMap { it.first }, perFrame.mapNotNull { it.second })
    }

    /** Copia a la biblioteca las fotos elegidas en el selector del sistema (incluye Google Fotos). */
    suspend fun importUris(ctx: Context, uris: List<Uri>): List<File> = withContext(Dispatchers.IO) {
        val out = ArrayList<File>()
        for (uri in uris) {
            try {
                val input = ctx.contentResolver.openInputStream(uri) ?: continue
                val file = input.use { Gallery.addStream(ctx, it, "Foto importada") }
                if (Renderer.bounds(file) == null) Gallery.delete(ctx, file) else out.add(file)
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

    /** Convierte una escena guardada en envíos, emparejando cada imagen con su cuadro actual. */
    fun scenePendings(config: Config, scene: Scene): List<Pair<Frame, Pending>> {
        val frames = config.frames.associateBy { it.id }
        val out = ArrayList<Pair<Frame, Pending>>()
        for (entry in scene.entries) {
            val frame = frames[entry.frameId] ?: continue
            val item = TrayItem(id = entry.file.path, thumb = entry.file, full = entry.file, candidate = null, label = scene.name)
            out.add(Pair(frame, Pending(item, entry.file, entry.cx, entry.cy, entry.zoom)))
        }
        return out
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
