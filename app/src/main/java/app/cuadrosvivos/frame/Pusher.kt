package app.cuadrosvivos.frame

import android.content.Context
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Contacto con un cuadro: despertarlo si duerme, leer su estado y subirle una imagen. */
object Pusher {
    // Cada cuadro tiene su cerrojo, así varios se atienden a la vez. El Bluetooth sí va de uno
    // en uno (son segundos); la espera a la Wi-Fi y la subida, que es lo lento, van en paralelo.
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val bleMutex = Mutex()

    private fun lockFor(frameId: String): Mutex = locks.getOrPut(frameId) { Mutex() }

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
        val ours = frame.lastFile.isNotBlank() && path.endsWith("/" + frame.lastFile)
        if (ours && thumb.exists()) return
        val bytes = FrameClient(frame.ip).fetchImage(path)
        if (bytes != null) {
            thumb.writeBytes(bytes)
        } else if (!ours && thumb.exists()) {
            // El cuadro muestra otra cosa y no se puede descargar: mejor sin miniatura que una falsa.
            thumb.delete()
            Store.log(ctx, "${frame.name}: muestra $path, que no se ha podido descargar para la miniatura")
        }
    }

    /** Tras un despertar, espera a que el cuadro vuelva a la Wi-Fi y responda. */
    private suspend fun waitOnline(client: FrameClient, tries: Int): JSONObject? {
        repeat(tries) {
            delay(3000L)
            val info = client.deviceInfo()
            if (info != null) return info
        }
        return null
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

    private suspend fun reach(ctx: Context, frame: Frame): JSONObject? {
        val client = FrameClient(frame.ip)
        val direct = client.deviceInfo()
        if (direct != null) return direct

        if (frame.bleMac.isNotBlank()) {
            val woke = bleMutex.withLock { BleWaker.wake(ctx, frame.bleMac) }
            Store.log(ctx, "${frame.name}: despertar por Bluetooth ${if (woke) "OK" else "fallo"} (${BleWaker.lastDetail})")
            return waitOnline(client, 20)
        }

        // Sin MAC: se prueban las candidatas una a una; la que consiga despertarlo es la suya y se guarda.
        val candidates = guessMacs(ctx, frame)
        if (candidates.isEmpty()) {
            Store.log(ctx, "${frame.name}: dormido y sin MAC Bluetooth; ningún dispositivo cercano coincide con su nombre (${BleWaker.lastDetail})")
            return null
        }
        for (mac in candidates) {
            val woke = bleMutex.withLock { BleWaker.wake(ctx, mac) }
            Store.log(ctx, "${frame.name}: probando $mac: ${if (woke) "pulso enviado" else "fallo"} (${BleWaker.lastDetail})")
            if (!woke) continue
            val info = waitOnline(client, 10)
            if (info != null) {
                Store.updateFrame(ctx, frame.id) { it.copy(bleMac = mac.uppercase()) }
                Store.log(ctx, "${frame.name}: MAC Bluetooth aprendida ($mac)")
                return info
            }
        }
        Store.log(ctx, "${frame.name}: ninguna candidata lo despertó")
        return null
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
            val info = reach(ctx, frame)
            if (info == null) {
                "${frame.name}: no responde"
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

    /** Sube y muestra el JPEG. Devuelve true si el cuadro lo aceptó. */
    suspend fun push(ctx: Context, frame: Frame, jpeg: ByteArray): Boolean = withContext(Dispatchers.IO) {
        lockFor(frame.id).withLock {
            val info = reach(ctx, frame)
            if (info == null) {
                Store.log(ctx, "${frame.name}: no responde")
                false
            } else {
                saveInfo(ctx, frame, info)
                val client = FrameClient(frame.ip)
                val filename = "cv_${System.currentTimeMillis() / 1000L}.jpg"
                val ok = client.upload(jpeg, filename, true)
                if (ok) {
                    if (frame.lastFile.isNotBlank()) client.delete(frame.lastFile)
                    Store.updateFrame(ctx, frame.id) { it.copy(lastFile = filename) }
                    thumbFile(ctx, frame.id).writeBytes(jpeg)
                    History.add(ctx, frame.id, jpeg)
                    Store.log(ctx, "${frame.name}: imagen enviada (${jpeg.size / 1024} KB)")
                } else {
                    Store.log(ctx, "${frame.name}: fallo al subir la imagen")
                }
                ok
            }
        }
    }

    /**
     * Fase 1 del envío sincronizado: despierta el cuadro y le deja la imagen guardada sin
     * mostrarla. Devuelve el nombre con que quedó, o null si no se pudo.
     */
    suspend fun stage(ctx: Context, frame: Frame, jpeg: ByteArray): String? = withContext(Dispatchers.IO) {
        lockFor(frame.id).withLock {
            val info = reach(ctx, frame)
            if (info == null) {
                Store.log(ctx, "${frame.name}: no responde")
                null
            } else {
                saveInfo(ctx, frame, info)
                val filename = "cv_${System.currentTimeMillis() / 1000L}_${frame.id.take(4)}.jpg"
                if (FrameClient(frame.ip).upload(jpeg, filename, false)) {
                    filename
                } else {
                    Store.log(ctx, "${frame.name}: fallo al subir la imagen")
                    null
                }
            }
        }
    }

    /**
     * Fase 2: ordena mostrar la imagen ya subida. Como todos los cuadros la tienen lista, la
     * orden llega a todos casi a la vez y repintan juntos. Si falla, se reenvía de forma directa.
     */
    suspend fun reveal(ctx: Context, frame: Frame, filename: String, jpeg: ByteArray): Boolean = withContext(Dispatchers.IO) {
        lockFor(frame.id).withLock {
            val client = FrameClient(frame.ip)
            var ok = client.show("/gallerys/${FrameClient.GALLERY}/$filename")
            if (!ok) {
                Store.log(ctx, "${frame.name}: la orden de mostrar falló; se reenvía la imagen directamente")
                val info = reach(ctx, frame)
                ok = info != null && client.upload(jpeg, filename, true)
            }
            if (ok) {
                val previous = Store.load(ctx).frames.firstOrNull { it.id == frame.id }?.lastFile ?: ""
                if (previous.isNotBlank() && previous != filename) client.delete(previous)
                Store.updateFrame(ctx, frame.id) { it.copy(lastFile = filename) }
                thumbFile(ctx, frame.id).writeBytes(jpeg)
                History.add(ctx, frame.id, jpeg)
                Store.log(ctx, "${frame.name}: imagen mostrada (${jpeg.size / 1024} KB)")
            } else {
                Store.log(ctx, "${frame.name}: no se pudo mostrar la imagen")
            }
            ok
        }
    }

    /** Imágenes guardadas en el cuadro (las que puso la app de BLOOMIN8), como (ruta, fecha). */
    suspend fun listImages(ctx: Context, frame: Frame): List<Pair<String, Long>> = withContext(Dispatchers.IO) {
        lockFor(frame.id).withLock {
            val info = reach(ctx, frame)
            val out = ArrayList<Pair<String, Long>>()
            if (info == null) {
                Store.log(ctx, "${frame.name}: no responde; no se pueden leer sus imágenes")
            } else {
                saveInfo(ctx, frame, info)
                val client = FrameClient(frame.ip)
                for (gallery in client.galleries()) {
                    for (entry in client.images(gallery, 60)) {
                        out.add(Pair("/gallerys/$gallery/${entry.first}", entry.second))
                    }
                }
                Store.log(ctx, "${frame.name}: ${out.size} imágenes guardadas en el cuadro")
            }
            out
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
            val info = reach(ctx, frame)
            if (info == null) {
                Store.log(ctx, "${frame.name}: no responde; no se pudo crear la rotación")
                0
            } else {
                saveInfo(ctx, frame, info)
                val client = FrameClient(frame.ip)
                client.resetGallery(ROTATION_GALLERY)
                var uploaded = 0
                var firstJpeg: ByteArray? = null
                for (i in 0 until count) {
                    progress("${frame.name}: subiendo foto ${i + 1} de $count…")
                    val jpeg = produce(i) ?: continue
                    val name = "r_%03d.jpg".format(i)
                    if (client.upload(jpeg, name, false, ROTATION_GALLERY)) {
                        uploaded++
                        if (firstJpeg == null) firstJpeg = jpeg
                    }
                }
                val started = uploaded > 0 && client.showGallery(ROTATION_GALLERY, seconds)
                Store.log(ctx, "${frame.name}: rotación de $uploaded fotos cada $seconds s: ${if (started) "en marcha" else "no arrancó"}")
                val shown = firstJpeg
                if (started && shown != null) thumbFile(ctx, frame.id).writeBytes(shown)
                if (started) uploaded else 0
            }
        }
    }

    private const val ROTATION_GALLERY = "rotacion"
}
