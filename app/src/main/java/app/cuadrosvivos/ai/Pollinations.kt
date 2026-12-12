package app.cuadrosvivos.ai

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Generación de imágenes gratuita y sin clave (endpoint clásico de Pollinations).
 * Solo para pruebas: calidad y resolución menores que un modelo de pago, y uso no comercial.
 */
object Pollinations {
    const val DEFAULT_BASE_URL = "https://image.pollinations.ai"

    /** Dirección del servicio. Solo se cambia en las pruebas. */
    @Volatile
    var baseUrl: String = DEFAULT_BASE_URL

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(150, TimeUnit.SECONDS)
        .build()

    fun generate(prompt: String, width: Int, height: Int): ByteArray {
        val text = "$prompt. Vertical portrait poster composition, strong contrast, vivid saturated colours."
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("prompt")
            .addPathSegment(text.take(900))
            .addQueryParameter("width", width.toString())
            .addQueryParameter("height", height.toString())
            .addQueryParameter("model", "flux")
            .addQueryParameter("nologo", "true")
            .addQueryParameter("seed", (System.nanoTime() % 1_000_000L).toString())
            .build()
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            val body = resp.body
            if (!resp.isSuccessful || body == null) throw IOException("Pollinations ${resp.code}")
            val type = resp.header("Content-Type") ?: ""
            val bytes = body.bytes()
            if (!type.startsWith("image") || bytes.size < 5000) throw IOException("Pollinations no devolvió una imagen")
            return bytes
        }
    }
}
