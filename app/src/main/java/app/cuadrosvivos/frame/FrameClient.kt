package app.cuadrosvivos.frame

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Cliente de la API HTTP local del cuadro (openapi.yaml del componente oficial). */
class FrameClient(private val ip: String) {

    private fun url(path: String): HttpUrl.Builder {
        return HttpUrl.Builder().scheme("http").host(ip.trim()).addPathSegments(path)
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
    fun upload(jpeg: ByteArray, filename: String): Boolean {
        return try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("image", filename, jpeg.toRequestBody("image/jpeg".toMediaType()))
                .build()
            val u = url("upload")
                .addQueryParameter("filename", filename)
                .addQueryParameter("gallery", GALLERY)
                .addQueryParameter("show_now", "1")
                .build()
            http.newCall(Request.Builder().url(u).post(body).build()).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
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
