package app.cuadrosvivos.ai

import android.content.Context
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Renderer
import app.cuadrosvivos.frame.Pusher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Imagen propuesta para un cuadro, pendiente de confirmar. */
data class Proposal(val frame: Frame, val file: File, val label: String)

/** cursor: posición en la lista de candidatos, para pedir "otras" sin repetir. */
data class ProposalSet(val proposals: List<Proposal>, val cursor: Int)

/** Flujo completo: orden hablada -> interpretación -> imágenes propuestas -> envío a los cuadros. */
object Assistant {
    private var cachedQuery: String = ""
    private var cachedCandidates: List<Candidate> = emptyList()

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
        Store.log(ctx, "Interpretación en ${(System.currentTimeMillis() - started) / 1000} s con ${cfg.textModel}")
        val what = if (order.mode == "search") "buscar «${order.query}»" else "generar"
        Store.log(ctx, "Orden: «$spoken» → $what en ${order.frames.size} cuadro(s)")
        order
    }

    suspend fun propose(
        ctx: Context,
        order: Order,
        cursor: Int,
        progress: (String) -> Unit,
    ): ProposalSet = withContext(Dispatchers.IO) {
        val cfg = Store.load(ctx)
        val targets = order.frames.mapNotNull { cfg.frames.getOrNull(it) }
        if (targets.isEmpty()) throw IOException("No hay cuadros destino")

        if (order.mode == "generate") {
            val out = ArrayList<Proposal>()
            // Sin clave de Gemini, o si su cuota de imagen está agotada o no existe, se usa el generador gratuito.
            var useFree = cfg.geminiKey.isBlank()
            for (frame in targets) {
                var bytes: ByteArray? = null
                if (!useFree) {
                    progress("Generando imagen para ${frame.name} con ${cfg.imageModel}… (hasta 2 min)")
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
                var label = "Generada con IA (${cfg.imageModel})"
                if (bytes == null) {
                    progress("Generando imagen para ${frame.name} con el generador gratuito… (hasta 2 min)")
                    // Mitad de la resolución nativa, misma proporción 12:17.
                    bytes = Pollinations.generate(order.prompt, frame.targetWidth / 2, frame.targetHeight / 2)
                    label = "Generada con IA (gratuito, calidad de prueba)"
                }
                // Las generadas se guardan siempre en la biblioteca: cuestan dinero y se pueden reutilizar.
                val file = Gallery.addBytes(ctx, bytes, order.prompt.take(160))
                if (Renderer.bounds(file) == null) {
                    Gallery.delete(ctx, file)
                    throw IOException("La imagen generada no es válida")
                }
                out.add(Proposal(frame, file, label))
            }
            ProposalSet(out, cursor)
        } else {
            if (cfg.serperKey.isBlank() && cfg.braveKey.isBlank()) {
                throw IOException("Falta la clave de un buscador en Ajustes (Serper tiene prueba gratuita)")
            }
            if (cachedQuery != order.query || cachedCandidates.isEmpty()) {
                progress("Buscando «${order.query}»…")
                cachedCandidates = if (cfg.serperKey.isNotBlank()) {
                    ImageSearch.searchSerper(cfg.serperKey, order.query)
                } else {
                    ImageSearch.searchBrave(cfg.braveKey, order.query)
                }
                cachedQuery = order.query
                Store.log(ctx, "Búsqueda «${order.query}»: ${cachedCandidates.size} resultados")
            }
            val first = targets[0]
            val ranked = ImageSearch.rank(cachedCandidates, first.targetWidth, first.targetHeight)
            if (ranked.isEmpty()) throw IOException("Sin resultados con resolución suficiente")

            val out = ArrayList<Proposal>()
            var index = cursor
            for (frame in targets) {
                var file: File? = null
                var chosen: Candidate? = null
                // Una imagen distinta por cuadro: se avanza hasta que una descarga funcione.
                while (file == null && index < ranked.size) {
                    val candidate = ranked[index]
                    index++
                    progress("Descargando opción $index de ${ranked.size} para ${frame.name}…")
                    file = ImageSearch.download(ctx, candidate, frame.targetWidth, frame.targetHeight)
                    if (file != null) chosen = candidate
                }
                if (file == null || chosen == null) break
                val size = Renderer.bounds(file)
                val dims = if (size != null) "${size.first}x${size.second}" else "${chosen.width}x${chosen.height}"
                out.add(Proposal(frame, file, "$dims · ${chosen.title.take(60)}"))
            }
            if (out.isEmpty()) throw IOException("No quedan más imágenes descargables")
            ProposalSet(out, index)
        }
    }

    suspend fun send(ctx: Context, proposals: List<Proposal>, progress: (String) -> Unit): String {
        var sent = 0
        for (p in proposals) {
            progress("Enviando a ${p.frame.name}… (puede tardar si hay que despertarlo)")
            val jpeg = withContext(Dispatchers.Default) {
                val bitmap = Renderer.fit(p.file, p.frame.targetWidth, p.frame.targetHeight)
                if (bitmap == null) {
                    null
                } else {
                    val bytes = Renderer.toJpeg(bitmap)
                    bitmap.recycle()
                    bytes
                }
            }
            if (jpeg != null && Pusher.push(ctx, p.frame, jpeg)) {
                sent++
                // Lo enviado también queda en la biblioteca (salvo que venga de una escena guardada).
                if (!p.file.path.contains("/scenes/")) Gallery.addCopy(ctx, p.file, p.label)
            }
        }
        return "Enviadas $sent de ${proposals.size}. El cuadro tarda en torno a medio minuto en repintar."
    }

    /** Borra descargas e imágenes generadas de órdenes anteriores (caché propia de la app). */
    fun clearCache(ctx: Context) {
        val files = ctx.cacheDir.listFiles() ?: return
        for (f in files) {
            if (f.isFile && (f.name.startsWith("cand_") || f.name.startsWith("gen_"))) f.delete()
        }
    }
}
