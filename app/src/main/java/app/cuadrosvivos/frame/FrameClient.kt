package app.cuadrosvivos.frame

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Cliente de la API HTTP local del cuadro (openapi.yaml del componente oficial). */
class FrameClient(private val ip: String) {

    /** Dirección base del cuadro. Admite la IP sola (puerto 80) o "host:puerto". */
    private fun url(path: String): HttpUrl.Builder {
        val address = ip.trim()
        val colon = address.lastIndexOf(':')
        val port = if (colon > 0 && address.indexOf(':') == colon) address.substring(colon + 1).toIntOrNull() else null
        val builder = HttpUrl.Builder().scheme("http")
        if (port != null) builder.host(address.substring(0, colon)).port(port) else builder.host(address)
        return builder.addPathSegments(path)
    }

    /** GET /deviceInfo; null si el cuadro no responde (dormido o fuera de la red). */
    fun deviceInfo(): JSONObject? = fetchInfo(http)

    /** Igual que deviceInfo pero con espera muy corta, para barrer la red. */
    fun quickInfo(): JSONObject? = fetchInfo(quick)

    private fun fetchInfo(client: OkHttpClient): JSONObject? {
        return try {
            val req = Request.Builder().url(url("deviceInfo").build()).build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string()
                if (resp.isSuccessful && body != null) {
                    val json = JSONObject(body)
                    // Solo se acepta si tiene la forma de un cuadro BLOOMIN8.
                    if (json.has("width") && json.has("height") && json.has("battery")) json else null
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Descarga un fichero de imagen del cuadro por su ruta (p. ej. /gallerys/default/x.jpg).
     * Esta ruta no está documentada en la API: si el cuadro no la sirve, devuelve null.
     */
    fun fetchImage(path: String): ByteArray? {
        return try {
            val u = url(path.trim().trimStart('/')).build()
            http.newCall(Request.Builder().url(u).build()).execute().use { resp ->
                val body = resp.body
                val type = resp.header("Content-Type") ?: ""
                if (!resp.isSuccessful || body == null || type.contains("json") || type.contains("html")) {
                    null
                } else {
                    val bytes = body.bytes()
                    if (bytes.size > 2000) bytes else null
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /** POST /upload con show_now=1: sube el JPEG y lo muestra de inmediato. */
    fun upload(jpeg: ByteArray, filename: String, showNow: Boolean, gallery: String = GALLERY): Boolean {
        return try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("image", filename, jpeg.toRequestBody("image/jpeg".toMediaType()))
                .build()
            val u = url("upload")
                .addQueryParameter("filename", filename)
                .addQueryParameter("gallery", gallery)
                .addQueryParameter("show_now", if (showNow) "1" else "0")
                .build()
            http.newCall(Request.Builder().url(u).post(body).build()).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    /** POST /show: muestra una imagen que ya está guardada en el cuadro. */
    fun show(path: String): Boolean {
        return try {
            val payload = JSONObject().put("play_type", 0).put("image", path)
            val body = payload.toString().toRequestBody("application/json".toMediaType())
            http.newCall(Request.Builder().url(url("show").build()).post(body).build()).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    /** DELETE y PUT /gallery: deja una galería vacía y recién creada con ese nombre. */
    fun resetGallery(name: String): Boolean {
        return try {
            val u = url("gallery").addQueryParameter("name", name).build()
            http.newCall(Request.Builder().url(u).delete().build()).execute().close()
            val empty = ByteArray(0).toRequestBody(null)
            http.newCall(Request.Builder().url(u).put(empty).build()).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    /** POST /show con play_type 1: el propio cuadro va cambiando entre las imágenes de la galería. */
    fun showGallery(gallery: String, seconds: Int): Boolean {
        return try {
            val payload = JSONObject().put("play_type", 1).put("gallery", gallery).put("duration", seconds)
            val body = payload.toString().toRequestBody("application/json".toMediaType())
            http.newCall(Request.Builder().url(url("show").build()).post(body).build()).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    /** GET /gallery/list: nombres de las galerías guardadas en el cuadro. */
    fun galleries(): List<String> {
        return try {
            http.newCall(Request.Builder().url(url("gallery/list").build()).build()).execute().use { resp ->
                val text = resp.body?.string()
                val out = ArrayList<String>()
                if (resp.isSuccessful && text != null) {
                    val arr = JSONArray(text)
                    for (i in 0 until arr.length()) {
                        val name = arr.optJSONObject(i)?.optString("name") ?: ""
                        if (name.isNotBlank()) out.add(name)
                    }
                }
                out
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** GET /gallery: imágenes de una galería, como pares (nombre, fecha). */
    fun images(gallery: String, limit: Int): List<Pair<String, Long>> {
        return try {
            val u = url("gallery")
                .addQueryParameter("gallery_name", gallery)
                .addQueryParameter("offset", "0")
                .addQueryParameter("limit", limit.toString())
                .build()
            http.newCall(Request.Builder().url(u).build()).execute().use { resp ->
                val text = resp.body?.string()
                val out = ArrayList<Pair<String, Long>>()
                if (resp.isSuccessful && text != null) {
                    val data = JSONObject(text).optJSONArray("data") ?: JSONArray()
                    for (i in 0 until data.length()) {
                        val item = data.optJSONObject(i) ?: continue
                        val name = item.optString("name")
                        if (name.isNotBlank()) out.add(Pair(name, item.optLong("time", 0L)))
                    }
                }
                out
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** POST /image/delete: borra la imagen anterior para no llenar la memoria del cuadro. */
    fun delete(filename: String) {
        try {
            val u = url("image/delete")
                .addQueryParameter("image", filename)
                .addQueryParameter("gallery", GALLERY)
                .build()
            val empty = ByteArray(0).toRequestBody(null)
            http.newCall(Request.Builder().url(u).post(empty).build()).execute().close()
        } catch (e: Exception) {
            // no crítico
        }
    }

    companion object {
        const val GALLERY = "default"

        private val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()

        private val quick: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(700, TimeUnit.MILLISECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
    }
}
