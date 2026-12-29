package app.cuadrosvivos.frame

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/** Cliente de la API HTTP local del cuadro (openapi.yaml del componente oficial). */
class FrameClient(private val ip: String) {

    /** Por qué falló la última llamada, para el registro. Vacío si fue bien. */
    @Volatile
    var lastError: String = ""
        private set

    /** Código HTTP con que el cuadro rechazó la última llamada; 0 si no llegó a contestar o fue bien. */
    @Volatile
    var lastStatus: Int = 0
        private set

    /** Lo que contestó el cuadro a la última subida aceptada (recortado). */
    @Volatile
    var lastReply: String = ""
        private set

    @Volatile
    private var inFlight: Call? = null

    /** Corta la llamada en curso (una subida, por ejemplo) cuando el usuario cancela. */
    fun abort() {
        try {
            inFlight?.cancel()
        } catch (e: Exception) {
            // ya había terminado
        }
    }

    /** Dirección base del cuadro. Admite la IP sola (puerto 80) o "host:puerto". */
    private fun url(path: String): HttpUrl.Builder {
        val address = ip.trim()
        val colon = address.lastIndexOf(':')
        val port = if (colon > 0 && address.indexOf(':') == colon) address.substring(colon + 1).toIntOrNull() else null
        val builder = HttpUrl.Builder().scheme("http")
        if (port != null) builder.host(address.substring(0, colon)).port(port) else builder.host(address)
        return builder.addPathSegments(path)
    }

    /** Traduce un fallo de red a algo que se entienda al leer el registro. */
    private fun explain(e: Exception): String {
        val msg = (e.message ?: "").replace('\n', ' ').take(110)
        return when {
            e is IllegalArgumentException -> "dirección no válida"
            e is SocketTimeoutException && msg.contains("connect", ignoreCase = true) -> "no está en la red ($msg)"
            e is SocketTimeoutException -> "conectó pero no contestó a tiempo ($msg)"
            e is NoRouteToHostException -> "no está en la red ($msg)"
            e is ConnectException -> "no está en la red ($msg)"
            msg.contains("Canceled") -> "cancelado"
            else -> "${e.javaClass.simpleName}: $msg"
        }
    }

    /**
     * Hace la llamada y pasa la respuesta a "read". Ante cualquier fallo apunta el motivo en
     * lastError y devuelve null. "read" devuelve null si la respuesta no vale.
     */
    private fun <T> run(client: OkHttpClient, build: () -> Request, read: (Response) -> T?): T? {
        lastStatus = 0
        return try {
            val call = client.newCall(build())
            inFlight = call
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    lastStatus = resp.code
                    val body = try {
                        resp.body?.string() ?: ""
                    } catch (e: Exception) {
                        ""
                    }
                    lastError = ("HTTP ${resp.code} " + body.replace('\n', ' ').take(80)).trim()
                    null
                } else {
                    val out = read(resp)
                    if (out != null) lastError = ""
                    out
                }
            }
        } catch (e: Exception) {
            lastError = explain(e)
            null
        } finally {
            inFlight = null
        }
    }

    /** GET /deviceInfo; null si el cuadro no responde (dormido o fuera de la red). */
    fun deviceInfo(): JSONObject? = fetchInfo(status)

    /** Igual que deviceInfo pero con espera muy corta, para barrer la red. */
    fun quickInfo(): JSONObject? = fetchInfo(quick)

    private fun fetchInfo(client: OkHttpClient): JSONObject? {
        return run(client, { Request.Builder().url(url("deviceInfo").build()).build() }) { resp ->
            val body = resp.body?.string()
            val json = if (body != null) JSONObject(body) else null
            // Solo se acepta si tiene la forma de un cuadro BLOOMIN8.
            if (json != null && json.has("width") && json.has("height") && json.has("battery")) {
                json
            } else {
                lastError = "en esa dirección contesta algo que no es un cuadro"
                null
            }
        }
    }

    /**
     * Descarga un fichero de imagen del cuadro por su ruta (p. ej. /gallerys/default/x.jpg).
     * Esta ruta no está documentada en la API: si el cuadro no la sirve, devuelve null.
     */
    fun fetchImage(path: String): ByteArray? {
        return run(transfer, { Request.Builder().url(url(path.trim().trimStart('/')).build()).build() }) { resp ->
            val body = resp.body
            val type = resp.header("Content-Type") ?: ""
            if (body == null || type.contains("json") || type.contains("html")) {
                lastError = "lo que devuelve no es una imagen ($type)"
                null
            } else {
                val bytes = body.bytes()
                if (bytes.size > 2000) {
                    bytes
                } else {
                    lastError = "lo que devuelve no es una imagen (${bytes.size} bytes)"
                    null
                }
            }
        }
    }

    /** POST /upload: sube el JPEG y, con showNow, el cuadro lo muestra de inmediato. */
    fun upload(jpeg: ByteArray, filename: String, showNow: Boolean, gallery: String = GALLERY): Boolean {
        val reply = run(
            uploader,
            {
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("image", filename, jpeg.toRequestBody("image/jpeg".toMediaType()))
                    .build()
                val u = url("upload")
                    .addQueryParameter("filename", filename)
                    .addQueryParameter("gallery", gallery)
                    .addQueryParameter("show_now", if (showNow) "1" else "0")
                    .build()
                Request.Builder().url(u).post(body).build()
            },
        ) { resp ->
            // La imagen ya está aceptada (HTTP 200). El texto de la respuesta solo interesa para el
            // registro, y se lee únicamente si el cuadro dice cuánto ocupa: así nunca se queda esperando.
            val body = resp.body
            val length = body?.contentLength() ?: -1L
            try {
                if (body != null && length in 1L..4096L) body.string() else ""
            } catch (e: Exception) {
                ""
            }
        }
        if (reply == null) return false
        lastReply = reply.replace('\n', ' ').take(90)
        return true
    }

    /**
     * POST /image/dataUpload: datos ya tramados, cuatro bits por punto, que el cuadro pinta
     * directamente, sin descomprimir ni volver a tramar (véase engine/Panel).
     */
    fun dataUpload(raw: ByteArray, filename: String): Boolean {
        val reply = run(
            rawUploader,
            {
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("dithered_image", filename, raw.toRequestBody("application/octet-stream".toMediaType()))
                    .build()
                val u = url("image/dataUpload").addQueryParameter("filename", filename).build()
                Request.Builder().url(u).post(body).build()
            },
        ) { resp ->
            val body = resp.body
            val length = body?.contentLength() ?: -1L
            try {
                if (body != null && length in 1L..4096L) body.string() else ""
            } catch (e: Exception) {
                ""
            }
        }
        if (reply == null) return false
        lastReply = reply.replace('\n', ' ').take(90)
        return true
    }

    /** POST /show: muestra una imagen que ya está guardada en el cuadro. */
    fun show(path: String): Boolean {
        return order(JSONObject().put("play_type", 0).put("image", path))
    }

    /**
     * POST /show con play_type 1: el propio cuadro va cambiando entre las imágenes de la galería.
     * "first" es el nombre del fichero por el que empezar, como lo manda el componente oficial.
     */
    fun showGallery(gallery: String, seconds: Int, first: String = ""): Boolean {
        val payload = JSONObject().put("play_type", 1).put("gallery", gallery).put("duration", seconds)
        if (first.isNotBlank()) payload.put("image", first)
        return order(payload)
    }

    private fun order(payload: JSONObject): Boolean {
        val done = run(
            transfer,
            {
                val body = payload.toString().toRequestBody("application/json".toMediaType())
                Request.Builder().url(url("show").build()).post(body).build()
            },
        ) { true }
        return done == true
    }

    /** DELETE y PUT /gallery: deja una galería vacía y recién creada con ese nombre. */
    fun resetGallery(name: String): Boolean {
        // Si la galería no existía, el borrado falla y no pasa nada: lo que cuenta es crearla.
        run(transfer, { Request.Builder().url(url("gallery").addQueryParameter("name", name).build()).delete().build() }) { true }
        val made = run(
            transfer,
            {
                val empty = ByteArray(0).toRequestBody(null)
                Request.Builder().url(url("gallery").addQueryParameter("name", name).build()).put(empty).build()
            },
        ) { true }
        return made == true
    }

    /** GET /gallery/list: nombres de las galerías guardadas en el cuadro. */
    fun galleries(): List<String> {
        val found = run(transfer, { Request.Builder().url(url("gallery/list").build()).build() }) { resp ->
            val out = ArrayList<String>()
            val text = resp.body?.string()
            if (text != null) {
                val arr = JSONArray(text)
                for (i in 0 until arr.length()) {
                    val name = arr.optJSONObject(i)?.optString("name") ?: ""
                    if (name.isNotBlank()) out.add(name)
                }
            }
            out
        }
        return found ?: emptyList()
    }

    /** Todas las imágenes de una galería, pidiéndolas por páginas (hasta "most"). */
    fun allImages(gallery: String, most: Int = 1000): List<Pair<String, Long>> {
        val out = ArrayList<Pair<String, Long>>()
        val page = 60
        while (out.size < most) {
            val got = images(gallery, page, out.size)
            out.addAll(got)
            if (got.size < page) break
        }
        return out
    }

    /** GET /gallery: imágenes de una galería, como pares (nombre, fecha). */
    fun images(gallery: String, limit: Int, offset: Int = 0): List<Pair<String, Long>> {
        val found = run(
            transfer,
            {
                val u = url("gallery")
                    .addQueryParameter("gallery_name", gallery)
                    .addQueryParameter("offset", offset.toString())
                    .addQueryParameter("limit", limit.toString())
                    .build()
                Request.Builder().url(u).build()
            },
        ) { resp ->
            val out = ArrayList<Pair<String, Long>>()
            val text = resp.body?.string()
            if (text != null) {
                val data = JSONObject(text).optJSONArray("data") ?: JSONArray()
                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    val name = item.optString("name")
                    if (name.isNotBlank()) out.add(Pair(name, item.optLong("time", 0L)))
                }
            }
            out
        }
        return found ?: emptyList()
    }

    /** POST /image/delete: borra la imagen anterior para no llenar la memoria del cuadro. No es crítico. */
    fun delete(filename: String) {
        run(
            status,
            {
                val u = url("image/delete")
                    .addQueryParameter("image", filename)
                    .addQueryParameter("gallery", GALLERY)
                    .build()
                Request.Builder().url(u).post(ByteArray(0).toRequestBody(null)).build()
            },
        ) { true }
    }

    companion object {
        const val GALLERY = "default"

        // Las conexiones se sueltan a los pocos segundos: un cuadro que se duerme no cierra la
        // suya, y reutilizarla después dejaría la llamada colgada hasta agotar la espera.
        private val pool = ConnectionPool(4, 5, TimeUnit.SECONDS)

        /** Consultas breves: si el cuadro no contesta enseguida es que duerme o está ocupado. */
        private val status: OkHttpClient = OkHttpClient.Builder()
            .connectionPool(pool)
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()

        /** Subidas, descargas y órdenes, que pueden tardar (el cuadro es lento con ficheros grandes). */
        private val transfer: OkHttpClient = status.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
            .build()

        /**
         * Subidas de imágenes. Sin el reintento automático de la librería: si una subida falla se
         * decide aquí qué hacer (preguntar al cuadro, despertarlo, repetir) y queda en el registro,
         * en vez de reenviarse a escondidas y hacer repintar al cuadro dos veces.
         */
        private val uploader: OkHttpClient = transfer.newBuilder()
            .retryOnConnectionFailure(false)
            .build()

        /**
         * Envío en bruto: son más de 3 MB y puede que el cuadro no conteste hasta haber pintado,
         * así que se le espera más antes de darlo por perdido.
         */
        private val rawUploader: OkHttpClient = uploader.newBuilder()
            .readTimeout(100, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        private val quick: OkHttpClient = OkHttpClient.Builder()
            .connectionPool(pool)
            .connectTimeout(700, TimeUnit.MILLISECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
    }
}
