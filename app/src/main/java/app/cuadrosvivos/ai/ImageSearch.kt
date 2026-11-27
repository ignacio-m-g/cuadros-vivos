package app.cuadrosvivos.ai

import android.content.Context
import app.cuadrosvivos.engine.Renderer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

data class Candidate(val url: String, val width: Int, val height: Int, val title: String)

/** Búsqueda de imágenes en internet (Serper o Brave) y descarga de los resultados. */
object ImageSearch {
    private const val MAX_BYTES = 30L * 1024L * 1024L
    private const val MIN_COVERAGE = 0.25

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()

    /** Google Imágenes a través de Serper (2.500 consultas gratis al registrarse). */
    fun searchSerper(apiKey: String, query: String): List<Candidate> {
        val payload = JSONObject().put("q", query).put("num", 100)
        val req = Request.Builder()
            .url("https://google.serper.dev/images")
            .header("X-API-KEY", apiKey.trim())
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw IOException("Serper ${resp.code}: ${text.take(160)}")
            val images = JSONObject(text).optJSONArray("images") ?: return emptyList()
            val out = ArrayList<Candidate>()
            for (i in 0 until images.length()) {
                val item = images.optJSONObject(i) ?: continue
                val imageUrl = item.optString("imageUrl")
                val w = item.optInt("imageWidth", 0)
                val h = item.optInt("imageHeight", 0)
                if (imageUrl.startsWith("http") && w > 0 && h > 0) {
                    out.add(Candidate(imageUrl, w, h, item.optString("title")))
                }
            }
            return out
        }
    }

    fun searchBrave(apiKey: String, query: String): List<Candidate> {
        val url = "https://api.search.brave.com/res/v1/images/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("count", "100")
            .addQueryParameter("safesearch", "strict")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("X-Subscription-Token", apiKey.trim())
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw IOException("Brave ${resp.code}: ${text.take(160)}")
            val results = JSONObject(text).optJSONArray("results") ?: return emptyList()
            val out = ArrayList<Candidate>()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val props = item.optJSONObject("properties") ?: continue
                val imageUrl = props.optString("url")
                val w = props.optInt("width", 0)
                val h = props.optInt("height", 0)
                if (imageUrl.startsWith("http") && w > 0 && h > 0) {
                    out.add(Candidate(imageUrl, w, h, item.optString("title")))
                }
            }
            return out
        }
    }

    /** Cuánto del cuadro cubre la imagen sin ampliar (1.0 = resolución nativa o más). */
    private fun coverage(w: Int, h: Int, targetW: Int, targetH: Int): Double {
        return min(1.0, min(w / targetW.toDouble(), h / targetH.toDouble()))
    }

    /**
     * Ordena de mejor a peor para un cuadro de targetW x targetH: penaliza la diferencia de
     * proporción (recorte) y la falta de resolución respecto a la nativa.
     */
    fun rank(candidates: List<Candidate>, targetW: Int, targetH: Int): List<Candidate> {
        val targetAspect = targetW / targetH.toDouble()
        return candidates
            .filter { coverage(it.width, it.height, targetW, targetH) >= MIN_COVERAGE }
            .distinctBy { it.url }
            .sortedBy { c ->
                val aspectError = abs(ln((c.width / c.height.toDouble()) / targetAspect))
                aspectError * 2.0 + (1.0 - coverage(c.width, c.height, targetW, targetH))
            }
    }

    /** Descarga a la caché de la app y comprueba que es una imagen decodificable y suficiente. */
    fun download(ctx: Context, candidate: Candidate, targetW: Int, targetH: Int): File? {
        return try {
            val req = Request.Builder()
                .url(candidate.url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android) CuadrosVivos/0.2")
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body
                if (!resp.isSuccessful || body == null || body.contentLength() > MAX_BYTES) {
                    null
                } else {
                    val file = File(ctx.cacheDir, "cand_${System.nanoTime()}.img")
                    body.byteStream().use { input -> file.outputStream().use { input.copyTo(it) } }
                    val size = Renderer.bounds(file)
                    if (size != null && coverage(size.first, size.second, targetW, targetH) >= MIN_COVERAGE) {
                        file
                    } else {
                        file.delete()
                        null
                    }
                }
            }
        } catch (e: Exception) {
            null
        }
    }
}
