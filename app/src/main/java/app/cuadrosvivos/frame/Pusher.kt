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

/** Contacto con un cuadro: despertarlo si duerme, leer su estado y subirle una imagen. */
object Pusher {
    private val mutex = Mutex()

    private suspend fun reach(ctx: Context, frame: Frame): JSONObject? {
        val client = FrameClient(frame.ip)
        val direct = client.deviceInfo()
        if (direct != null) return direct
        if (frame.bleMac.isBlank()) {
            Store.log(ctx, "${frame.name}: dormido y sin MAC Bluetooth configurada; no se puede despertar")
            return null
        }

        val woke = BleWaker.wake(ctx, frame.bleMac)
        Store.log(ctx, "${frame.name}: despertar por Bluetooth ${if (woke) "OK" else "fallo"} (${BleWaker.lastDetail})")
        // Tras despertar, el cuadro tarda unos segundos en volver a la Wi-Fi.
        repeat(15) {
            delay(3000L)
            val info = client.deviceInfo()
            if (info != null) return info
        }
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
        mutex.withLock {
            val info = reach(ctx, frame)
            if (info == null) {
                "${frame.name}: no responde"
            } else {
                saveInfo(ctx, frame, info)
                Store.log(ctx, "${frame.name} deviceInfo: ${info.toString().take(700)}")
                val w = info.optInt("width", 0)
                val h = info.optInt("height", 0)
                "${frame.name}: OK · ${w}x$h · batería ${info.optInt("battery", -1)}% · ${info.optString("screen_model")}"
            }
        }
    }

    /** Sube y muestra el JPEG. Devuelve true si el cuadro lo aceptó. */
    suspend fun push(ctx: Context, frame: Frame, jpeg: ByteArray): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val info = reach(ctx, frame)
            if (info == null) {
                Store.log(ctx, "${frame.name}: no responde")
                false
            } else {
                saveInfo(ctx, frame, info)
                val client = FrameClient(frame.ip)
                val filename = "cv_${System.currentTimeMillis() / 1000L}.jpg"
                val ok = client.upload(jpeg, filename)
                if (ok) {
                    if (frame.lastFile.isNotBlank()) client.delete(frame.lastFile)
                    Store.updateFrame(ctx, frame.id) { it.copy(lastFile = filename) }
                    Store.log(ctx, "${frame.name}: imagen enviada (${jpeg.size / 1024} KB)")
                } else {
                    Store.log(ctx, "${frame.name}: fallo al subir la imagen")
                }
                ok
            }
        }
    }
}
