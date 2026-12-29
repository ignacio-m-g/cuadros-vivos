package app.cuadrosvivos.frame

import android.content.Context
import android.os.SystemClock
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Panel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Resultado de un intento de despertar. rssi: señal con que se vio al cuadro (0 si no se le vio).
 * fatal: no tiene sentido repetirlo (Bluetooth apagado, sin permiso…).
 */
class WakeResult(val ok: Boolean, val detail: String, val rssi: Int = 0, val fatal: Boolean = false)

/** Un envío: el cuadro y el JPEG ya compuesto a su medida. */
class Delivery(
    val frame: Frame,
    val jpeg: ByteArray,
    /** Guardarla entre las anteriores del cuadro. No, por ejemplo, para la tarjeta de identificar. */
    val record: Boolean = true,
    /**
     * La misma imagen ya en tintas del panel, punto por punto (véase engine/Panel). Si va, se
     * intenta primero este envío exacto y el JPEG queda de reserva y para la miniatura.
     */
    val raw: ByteArray? = null,
    /** Lo que se guarda entre las anteriores del cuadro, si no es el propio JPEG (el original sin pérdida). */
    val keep: ByteArray? = null,
    /** Solo el envío exacto: si el cuadro no lo admite, no se sustituye por el JPEG (para la prueba). */
    val rawOnly: Boolean = false,
)

/** Cómo acabó un envío; "why" explica el fallo en pocas palabras (puede ir vacío). */
class Outcome(val ok: Boolean, val why: String)

/** Contacto con un cuadro: despertarlo si duerme, leer su estado y subirle una imagen. */
object Pusher {

    /** Tiempos del diálogo con los cuadros. La app usa estos; las pruebas los acortan. */
    class Timing(
        /** Cada cuánto se mira si el cuadro ya está en la Wi-Fi. */
        val pollMs: Long = 1500L,
        /** Espera a que aparezca en la Wi-Fi tras un pulso Bluetooth bueno, antes de repetirlo. */
        val afterPulseMs: Long = 25_000L,
        /** Espera tras un intento Bluetooth fallido, antes de repetirlo. */
        val afterFailMs: Long = 4_000L,
        /** Tiempo total que se insiste en despertar un cuadro. */
        val wakeBudgetMs: Long = 85_000L,
        /** Intentos por Bluetooth como mucho. */
        val maxRounds: Int = 6,
        /** Lo máximo que un cuadro ya listo espera a los demás para repintar a la vez. */
        val syncWaitMs: Long = 45_000L,
        /** Cada cuánto se le habla mientras espera, para que no se duerma. */
        val keepAliveMs: Long = 10_000L,
        /** Pausa antes de reintentar una subida fallida. */
        val retryPauseMs: Long = 2_000L,
        /** Veces que se intenta una subida. */
        val uploadTries: Int = 3,
    )

    @Volatile
    var timing: Timing = Timing()

    /** El despertar de verdad: un pulso por Bluetooth. A partir del segundo intento se esmera más. */
    val bluetooth: suspend (Context, String, Int) -> WakeResult = { ctx, mac, round ->
        val ok = BleWaker.wake(ctx, mac, round > 1)
        WakeResult(ok, BleWaker.lastDetail, BleWaker.lastRssi, BleWaker.lastFatal)
    }

    /** Cómo se despierta un cuadro (contexto, MAC, número de intento). Las pruebas ponen uno simulado. */
    @Volatile
    var waker: suspend (Context, String, Int) -> WakeResult = bluetooth

    // Cada cuadro tiene su cerrojo, así varios se atienden a la vez. El Bluetooth sí va de uno
    // en uno (son segundos); la espera a la Wi-Fi y la subida, que es lo lento, van en paralelo.
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val bleMutex = Mutex()

    private fun lockFor(frameId: String): Mutex = locks.getOrPut(frameId) { Mutex() }

    private fun now(): Long = SystemClock.elapsedRealtime()

    /** Copia local de la imagen que muestra cada cuadro, para la miniatura. */
    fun thumbFile(ctx: Context, frameId: String): File {
        val dir = File(ctx.filesDir, "thumbs")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$frameId.img")
    }

    /**
     * Actualiza la miniatura con lo que el cuadro dice estar mostrando. Si es la última imagen
     * enviada desde esta app, ya está guardada; si no, se intenta descargar del propio cuadro.
     */
    private fun refreshThumb(ctx: Context, frame: Frame, info: JSONObject) {
        val path = info.optString("image")
        if (path.isBlank()) return
        val thumb = thumbFile(ctx, frame.id)
        // Un envío en bruto no queda entre las imágenes del cuadro: mientras siga diciendo que
        // muestra lo mismo que antes de ese envío, lo que hay en pantalla es lo nuestro.
        val ours = if (frame.rawShown) {
            path == frame.rawOver || path.endsWith(Panel.RAW_FILE)
        } else {
            frame.lastFile.isNotBlank() && path.endsWith("/" + frame.lastFile)
        }
        if (ours && thumb.exists()) return
        val bytes = FrameClient(frame.ip).fetchImage(path)
        if (bytes != null) {
            thumb.writeBytes(bytes)
            if (frame.rawShown) Store.updateFrame(ctx, frame.id) { it.copy(rawShown = false, rawOver = "") }
        } else if (!ours && thumb.exists()) {
            // El cuadro muestra otra cosa y no se puede descargar: mejor sin miniatura que una falsa.
            thumb.delete()
            Store.log(ctx, "${frame.name}: muestra $path, que no se ha podido descargar para la miniatura")
        }
    }

    /** Mira cada poco si el cuadro ya contesta, durante "millis" como mucho. */
    private suspend fun waitOnline(client: FrameClient, millis: Long): JSONObject? {
        val until = now() + millis
        while (true) {
            val info = client.deviceInfo()
            if (info != null) return info
            if (now() >= until) return null
            delay(timing.pollMs)
        }
    }

    /**
     * MAC Bluetooth candidatas para un cuadro que aún no la tiene: dispositivos cercanos cuyo
     * nombre anunciado coincide con el del cuadro (o, si no hay, los que parecen cuadros),
     * descartando las ya asignadas a otros cuadros. La más cercana primero.
     */
    private suspend fun guessMacs(ctx: Context, frame: Frame): List<String> {
        val taken = Store.load(ctx).frames.filter { it.id != frame.id }.map { it.bleMac.uppercase() }.filter { it.isNotBlank() }
        val nearby = bleMutex.withLock { BleWaker.scan(ctx, 12_000L) }.filter { !taken.contains(it.mac.uppercase()) }
        val byName = nearby.filter { BleWaker.nameMatches(frame.name, it.name) }
        val pool = if (byName.isNotEmpty()) byName else nearby.filter { it.isFrame }
        return pool.sortedByDescending { it.rssi }.map { it.mac }.take(4)
    }

    /** Lo que se consiguió al intentar contactar: el estado del cuadro, o por qué no se pudo. */
    private class Reach(val info: JSONObject?, val why: String)

    /** Consejo según la señal Bluetooth con que se vio (o no) al cuadro. */
    private fun signalHint(result: WakeResult): String {
        return when {
            result.rssi == 0 -> " (no se le ve desde aquí: acerca el móvil al cuadro)"
            result.rssi <= -85 -> " (señal muy débil, ${result.rssi} dBm: acerca el móvil al cuadro)"
            else -> " (señal ${result.rssi} dBm)"
        }
    }

    /**
     * Deja el cuadro despierto y contestando. Si ya lo está, vuelve al momento. Si duerme, le
     * manda el pulso por Bluetooth y espera a que entre en la Wi-Fi; si el pulso falla o el cuadro
     * no aparece, lo repite (el Bluetooth falla a ratos) hasta agotar el tiempo previsto.
     */
    private suspend fun reach(ctx: Context, frame: Frame, say: (String) -> Unit = {}): Reach {
        val client = FrameClient(frame.ip)
        val direct = client.deviceInfo()
        if (direct != null) return Reach(direct, "")
        if (frame.bleMac.isBlank()) return reachUnknown(ctx, frame, client, say)

        val t = timing
        val started = now()
        val deadline = started + t.wakeBudgetMs
        var round = 0
        var pulses = 0
        var last = WakeResult(false, "sin intentos")
        while (true) {
            round++
            say(
                if (round == 1) {
                    "${frame.name}: despertándolo por Bluetooth…"
                } else {
                    "${frame.name}: aún no despierta; nuevo intento por Bluetooth ($round)…"
                },
            )
            val asked = now()
            var awake: JSONObject? = null
            val result = bleMutex.withLock {
                // Si tuvo que esperar su turno de Bluetooth, puede que entretanto ya haya despertado.
                if (now() - asked > 1500L) awake = client.deviceInfo()
                if (awake == null) waker(ctx, frame.bleMac, round) else null
            }
            val already = awake
            if (already != null) return Reach(already, "")
            last = result ?: WakeResult(false, "sin intento")
            if (last.ok) pulses++
            val tag = if (round > 1) " · intento $round" else ""
            Store.log(ctx, "${frame.name}: despertar por Bluetooth ${if (last.ok) "OK" else "fallo"} (${last.detail})$tag")

            val left = deadline - now()
            val wait = if (last.ok) {
                // Tras un pulso bueno se le da siempre un rato para entrar en la Wi-Fi.
                maxOf(minOf(t.afterPulseMs, left), t.afterPulseMs / 2L)
            } else {
                minOf(t.afterFailMs, maxOf(left, 0L))
            }
            val info = waitOnline(client, wait)
            if (info != null) {
                Store.log(ctx, "${frame.name}: en la Wi-Fi a los ${(now() - started) / 1000L} s de empezar a despertarlo")
                return Reach(info, "")
            }
            if (last.fatal || round >= t.maxRounds) break
            if (now() >= deadline && round >= 2) break
        }
        val secs = (now() - started) / 1000L
        Store.log(
            ctx,
            "${frame.name}: sigue sin contestar tras $secs s y $round intento(s) por Bluetooth, $pulses con pulso confirmado; " +
                "última consulta por Wi-Fi: ${client.lastError}",
        )
        // Para el aviso en pantalla, corto; el detalle queda en el registro.
        val why = when {
            last.fatal -> "no se le puede despertar: ${last.detail}"
            pulses == 0 -> "no se le pudo despertar por Bluetooth${signalHint(last)}"
            else -> "recibió el pulso Bluetooth pero no apareció en la Wi-Fi"
        }
        return Reach(null, why)
    }

    /** Cuadro dormido del que aún no se sabe la MAC: se prueban las candidatas; la que lo despierte es la suya. */
    private suspend fun reachUnknown(ctx: Context, frame: Frame, client: FrameClient, say: (String) -> Unit): Reach {
        say("${frame.name}: dormido y sin Bluetooth configurado; buscándolo por su nombre…")
        val candidates = guessMacs(ctx, frame)
        if (candidates.isEmpty()) {
            Store.log(ctx, "${frame.name}: dormido y sin MAC Bluetooth; ningún dispositivo cercano coincide con su nombre (${BleWaker.lastDetail})")
            return Reach(null, "")
        }
        for (mac in candidates) {
            val result = bleMutex.withLock { waker(ctx, mac, 1) }
            Store.log(ctx, "${frame.name}: probando $mac: ${if (result.ok) "pulso enviado" else "fallo"} (${result.detail})")
            if (!result.ok) continue
            val info = waitOnline(client, timing.afterPulseMs)
            if (info != null) {
                Store.updateFrame(ctx, frame.id) { it.copy(bleMac = mac.uppercase()) }
                Store.log(ctx, "${frame.name}: MAC Bluetooth aprendida ($mac)")
                return Reach(info, "")
            }
        }
        Store.log(ctx, "${frame.name}: ninguna candidata lo despertó")
        return Reach(null, "")
    }

    private fun saveInfo(ctx: Context, frame: Frame, info: JSONObject) {
        Store.updateFrame(ctx, frame.id) {
            it.copy(
                width = info.optInt("width", it.width),
                height = info.optInt("height", it.height),
                battery = info.optInt("battery", it.battery),
            )
        }
    }

    suspend fun probe(ctx: Context, frame: Frame): String = withContext(Dispatchers.IO) {
        lockFor(frame.id).withLock {
            val reached = reach(ctx, frame)
            val info = reached.info
            if (info == null) {
                if (reached.why.isBlank()) "${frame.name}: no responde" else "${frame.name}: no responde · ${reached.why}"
            } else {
                saveInfo(ctx, frame, info)
                refreshThumb(ctx, frame, info)
                Store.log(ctx, "${frame.name} deviceInfo: ${info.toString().take(700)}")
                val w = info.optInt("width", 0)
                val h = info.optInt("height", 0)
                "${frame.name}: OK · ${w}x$h · batería ${info.optInt("battery", -1)}% · ${info.optString("screen_model")}"
            }
        }
    }

    /** Hace una llamada larga al cuadro de forma que, si se cancela el envío, se corte al momento. */
    private suspend fun <T> abortable(client: FrameClient, work: () -> T): T = coroutineScope {
        val task = async(Dispatchers.IO) { work() }
        try {
            task.await()
        } catch (e: CancellationException) {
            client.abort()
            throw e
        }
    }

    /**
     * Sube un fichero al cuadro, con reintentos. Si una subida falla se le pregunta al cuadro:
     * puede que la imagen sí llegara y solo se perdiera la respuesta (entonces no se repite), o
     * que se haya dormido a mitad, y entonces se le vuelve a despertar antes de reintentar.
     */
    private suspend fun put(
        ctx: Context,
        frame: Frame,
        client: FrameClient,
        jpeg: ByteArray,
        name: String,
        showNow: Boolean,
        gallery: String,
        quiet: Boolean,
    ): Outcome {
        val t = timing
        val kb = jpeg.size / 1024
        var attempt = 0
        var why = ""
        var gone = false
        while (attempt < t.uploadTries) {
            attempt++
            val began = now()
            val ok = abortable(client) { client.upload(jpeg, name, showNow, gallery) }
            val secs = (now() - began) / 1000L
            if (ok) {
                val reply = client.lastReply
                val odd = if (reply.isNotBlank() && !reply.replace(" ", "").contains("\"status\":100")) "; respuesta del cuadro: $reply" else ""
                val tag = if (attempt > 1) " · al intento $attempt" else ""
                if (!quiet || attempt > 1 || odd.isNotBlank()) {
                    Store.log(ctx, "${frame.name}: imagen enviada ($kb KB en $secs s$odd)$tag")
                }
                return Outcome(true, "")
            }
            why = client.lastError
            Store.log(ctx, "${frame.name}: fallo al subir la imagen ($kb KB, a los $secs s): $why")
            if (attempt >= t.uploadTries) break
            delay(t.retryPauseMs)
            val info = client.deviceInfo() ?: reach(ctx, frame).info
            if (info == null) {
                gone = true
                break
            }
            if (showNow && info.optString("image").endsWith("/$name")) {
                Store.log(ctx, "${frame.name}: el cuadro ya tiene puesta la imagen (solo se perdió su respuesta); no se reenvía")
                return Outcome(true, "")
            }
        }
        Store.log(ctx, "${frame.name}: no se pudo subir la imagen tras $attempt intento(s); último motivo: $why")
        return Outcome(false, if (gone) "dejó de contestar a mitad del envío" else "no aceptó la imagen")
    }

    /**
     * El envío exacto: los puntos ya en tintas del panel, que el cuadro pinta sin más. Un solo
     * intento; si no sale, quien llama decide si la imagen va entonces como JPEG. Si el cuadro
     * contesta que no lo admite, se le desactiva para no insistir en cada envío.
     */
    private suspend fun putRaw(ctx: Context, frame: Frame, client: FrameClient, raw: ByteArray): Outcome {
        val kb = raw.size / 1024
        val began = now()
        val ok = abortable(client) { client.dataUpload(raw, Panel.RAW_FILE) }
        val secs = (now() - began) / 1000L
        if (ok) {
            val reply = client.lastReply
            val odd = if (reply.isNotBlank() && !reply.replace(" ", "").contains("\"status\":100")) "; respuesta del cuadro: $reply" else ""
            Store.log(ctx, "${frame.name}: imagen enviada punto por punto, en bruto ($kb KB en $secs s$odd)")
            return Outcome(true, "")
        }
        val why = client.lastError
        if (client.lastStatus in 400..599) {
            Store.updateFrame(ctx, frame.id) { it.copy(raw = false) }
            Store.log(ctx, "${frame.name}: no admite el envío exacto ($why); queda desactivado en este cuadro")
            return Outcome(false, "no admite el envío exacto")
        }
        Store.log(ctx, "${frame.name}: fallo en el envío exacto ($kb KB, a los $secs s): $why")
        return Outcome(false, "falló el envío exacto")
    }

    /** Lo máximo que este cuadro puede esperar a los demás sin arriesgarse a dormirse por inactividad. */
    private fun syncWait(info: JSONObject): Long {
        val idle = info.optInt("max_idle", 0)
        if (idle <= 0) return timing.syncWaitMs
        return minOf(timing.syncWaitMs, maxOf(0L, (idle - 40) * 1000L))
    }

    /** Espera a que se abra la puerta, hablándole al cuadro de vez en cuando para que no se duerma. */
    private suspend fun hold(client: FrameClient, gate: CompletableDeferred<Unit>, maxMs: Long) {
        val until = now() + maxMs
        while (!gate.isCompleted) {
            val left = until - now()
            if (left <= 0L) return
            withTimeoutOrNull(minOf(left, timing.keepAliveMs)) { gate.await() }
            if (!gate.isCompleted && until - now() > 0L) client.deviceInfo()
        }
    }

    /** El envío a un cuadro: despertarlo, esperar a los demás si hace falta y subirle la imagen. */
    private suspend fun deliver(
        ctx: Context,
        delivery: Delivery,
        gate: CompletableDeferred<Unit>?,
        awake: () -> Unit,
        say: (String) -> Unit,
    ): Outcome {
        val frame = delivery.frame
        val reached = try {
            reach(ctx, frame, say)
        } finally {
            // Despierto o dado por perdido, este cuadro ya no hace esperar a los demás.
            awake()
        }
        val info = reached.info
        if (info == null) {
            Store.log(ctx, "${frame.name}: no responde")
            return Outcome(false, reached.why)
        }
        saveInfo(ctx, frame, info)
        val client = FrameClient(frame.ip)
        if (gate != null && !gate.isCompleted) {
            say("${frame.name} está listo; esperando a los demás para que repinten a la vez…")
            hold(client, gate, syncWait(info))
            // Si se agotó su espera, él y los que ya estén listos salen juntos; el resto, al llegar.
            gate.complete(Unit)
        }
        val raw = delivery.raw
        var exact = false
        if (raw != null) {
            say("Enviando la imagen a ${frame.name}, punto por punto…")
            val tried = putRaw(ctx, frame, client, raw)
            if (tried.ok) {
                exact = true
            } else if (delivery.rawOnly) {
                return tried
            } else {
                Store.log(ctx, "${frame.name}: la imagen va como JPEG")
            }
        }
        if (exact) {
            // El cuadro pinta estos datos directamente y no los guarda entre sus imágenes: no hay
            // fichero nuevo que apuntar ni anterior que borrar. Se anota qué decía mostrar antes.
            Store.updateFrame(ctx, frame.id) { it.copy(rawShown = true, rawOver = info.optString("image")) }
            thumbFile(ctx, frame.id).writeBytes(delivery.jpeg)
            if (delivery.record) History.add(ctx, frame.id, delivery.keep ?: delivery.jpeg)
            return Outcome(true, "")
        }
        say("Enviando la imagen a ${frame.name}…")
        val filename = "cv_${System.currentTimeMillis() / 1000L}.jpg"
        val outcome = put(ctx, frame, client, delivery.jpeg, filename, true, FrameClient.GALLERY, false)
        if (outcome.ok) {
            val previous = Store.load(ctx).frames.firstOrNull { it.id == frame.id }?.lastFile ?: ""
            Store.updateFrame(ctx, frame.id) { it.copy(lastFile = filename, rawShown = false, rawOver = "") }
            thumbFile(ctx, frame.id).writeBytes(delivery.jpeg)
            if (delivery.record) History.add(ctx, frame.id, delivery.keep ?: delivery.jpeg)
            if (previous.isNotBlank() && previous != filename) client.delete(previous)
        }
        return outcome
    }

    /**
     * Envía a cada cuadro su imagen. Primero se despiertan todos; con "sync", los que ya están
     * listos esperan (un tiempo limitado) a los demás y entonces la imagen sale hacia todos a la
     * vez, para que repinten juntos; sin él, cada uno la recibe en cuanto despierta. La subida es
     * siempre la directa, "subir y mostrar". Devuelve, por id de cuadro, cómo acabó. onDone avisa
     * según termina cada uno.
     */
    suspend fun sendAll(
        ctx: Context,
        list: List<Delivery>,
        sync: Boolean = true,
        say: (String) -> Unit = {},
        onDone: (String, Boolean) -> Unit = { _, _ -> },
    ): Map<String, Outcome> = withContext(Dispatchers.IO) {
        val out = ConcurrentHashMap<String, Outcome>()
        val gate = if (sync && list.size > 1) CompletableDeferred<Unit>() else null
        val waking = AtomicInteger(list.size)
        coroutineScope {
            list.map { delivery ->
                async {
                    val outcome = lockFor(delivery.frame.id).withLock {
                        deliver(ctx, delivery, gate, { if (waking.decrementAndGet() <= 0) gate?.complete(Unit) }, say)
                    }
                    out[delivery.frame.id] = outcome
                    onDone(delivery.frame.id, outcome.ok)
                }
            }.awaitAll()
        }
        out
    }

    /**
     * Despierta varios cuadros antes de empezar a mover datos con ninguno: mientras el móvil sube
     * o baja imágenes por la Wi-Fi, a su Bluetooth le cuesta mucho más conectar con los que
     * faltan. A los que ya contestan se les va hablando para que no se duerman mientras tanto.
     * Devuelve los ids de los que contestaron.
     */
    suspend fun rouse(ctx: Context, frames: List<Frame>, say: (String) -> Unit = {}): Set<String> = withContext(Dispatchers.IO) {
        val ready: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val gate = CompletableDeferred<Unit>()
        val waking = AtomicInteger(frames.size)
        coroutineScope {
            frames.map { frame ->
                async {
                    lockFor(frame.id).withLock {
                        val info = try {
                            reach(ctx, frame, say).info
                        } finally {
                            if (waking.decrementAndGet() <= 0) gate.complete(Unit)
                        }
                        if (info != null) {
                            saveInfo(ctx, frame, info)
                            ready.add(frame.id)
                            if (!gate.isCompleted) {
                                say("${frame.name} está listo; esperando a los demás…")
                                hold(FrameClient(frame.ip), gate, timing.wakeBudgetMs * 2L)
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        ready
    }

    /** Envía una imagen a un solo cuadro. */
    suspend fun send(ctx: Context, frame: Frame, jpeg: ByteArray): Boolean {
        return sendAll(ctx, listOf(Delivery(frame, jpeg)))[frame.id]?.ok == true
    }

    /**
     * Imágenes guardadas en el cuadro (las que puso la app de BLOOMIN8), como (ruta, fecha).
     * Devuelve null si el cuadro no respondió.
     */
    suspend fun listImages(ctx: Context, frame: Frame): List<Pair<String, Long>>? = withContext(Dispatchers.IO) {
        lockFor(frame.id).withLock {
            val info = reach(ctx, frame).info
            if (info == null) {
                Store.log(ctx, "${frame.name}: no responde; no se pueden leer sus imágenes")
                null
            } else {
                saveInfo(ctx, frame, info)
                val out = ArrayList<Pair<String, Long>>()
                val client = FrameClient(frame.ip)
                val counts = ArrayList<String>()
                for (gallery in client.galleries()) {
                    val inGallery = client.allImages(gallery)
                    counts.add("$gallery: ${inGallery.size}")
                    for (entry in inGallery) {
                        out.add(Pair("/gallerys/$gallery/${entry.first}", entry.second))
                    }
                }
                val showing = info.optString("image")
                val listed = out.any { it.first == showing }
                Store.log(
                    ctx,
                    "${frame.name}: ${out.size} imágenes guardadas en el cuadro (${counts.joinToString(", ")}); " +
                        "en pantalla: ${showing.ifBlank { "nada" }}" + if (showing.isNotBlank() && !listed) " (no está entre las guardadas)" else "",
                )
                out
            }
        }
    }

    fun fetch(frame: Frame, path: String): ByteArray? = FrameClient(frame.ip).fetchImage(path)

    /**
     * Deja en el cuadro una galería con las imágenes dadas y le pide que vaya rotando entre
     * ellas cada cierto tiempo. La rotación la hace el propio cuadro, sin depender del móvil.
     * produce(i) devuelve el JPEG i ya compuesto para este cuadro, o null si esa imagen falla.
     */
    suspend fun rotation(
        ctx: Context,
        frame: Frame,
        count: Int,
        seconds: Int,
        produce: (Int) -> ByteArray?,
        progress: (String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        lockFor(frame.id).withLock {
            val info = reach(ctx, frame, progress).info
            if (info == null) {
                Store.log(ctx, "${frame.name}: no responde; no se pudo crear la rotación")
                0
            } else {
                saveInfo(ctx, frame, info)
                val client = FrameClient(frame.ip)
                if (!client.resetGallery(ROTATION_GALLERY)) {
                    Store.log(ctx, "${frame.name}: no se pudo preparar la galería de la rotación (${client.lastError})")
                }
                var uploaded = 0
                var firstJpeg: ByteArray? = null
                var firstName = ""
                for (i in 0 until count) {
                    progress("${frame.name}: subiendo foto ${i + 1} de $count…")
                    val jpeg = produce(i) ?: continue
                    val name = "r_%03d.jpg".format(i)
                    val outcome = put(ctx, frame, client, jpeg, name, false, ROTATION_GALLERY, true)
                    if (outcome.ok) {
                        uploaded++
                        if (firstJpeg == null) {
                            firstJpeg = jpeg
                            firstName = name
                        }
                    } else {
                        // Si el cuadro ha dejado de aceptar fotos, insistir con las demás solo gasta batería.
                        Store.log(ctx, "${frame.name}: la foto ${i + 1} de $count no se pudo subir; se deja la rotación con las $uploaded anteriores")
                        break
                    }
                }
                var started = false
                if (uploaded > 0) {
                    started = client.showGallery(ROTATION_GALLERY, seconds, firstName)
                    if (!started) {
                        // Puede haberse dormido mientras se preparaban las fotos: un segundo intento tras despertarlo.
                        val why = client.lastError
                        Store.log(ctx, "${frame.name}: la orden de rotar falló ($why); se reintenta")
                        if (reach(ctx, frame, progress).info != null) started = client.showGallery(ROTATION_GALLERY, seconds, firstName)
                    }
                }
                val result = if (started) "en marcha" else "no arrancó" + if (uploaded > 0) " (${client.lastError})" else ""
                Store.log(ctx, "${frame.name}: rotación de $uploaded fotos cada $seconds s: $result")
                val shown = firstJpeg
                if (started && shown != null) thumbFile(ctx, frame.id).writeBytes(shown)
                if (started) uploaded else 0
            }
        }
    }

    private const val ROTATION_GALLERY = "rotacion"
}
