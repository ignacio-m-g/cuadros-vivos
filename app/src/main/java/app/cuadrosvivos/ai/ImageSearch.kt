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

data class Candidate(
    val url: String,
    val width: Int,
    val height: Int,
    val title: String,
    val thumbUrl: String,
)

/** Búsqueda de imágenes en internet (Serper o Brave), puntuación y descarga. */
object ImageSearch {
    private const val MAX_BYTES = 40L * 1024L * 1024L
    private const val MIN_COVERAGE = 0.3

    const val DEFAULT_SERPER_URL = "https://google.serper.dev/images"
    const val DEFAULT_BRAVE_URL = "https://api.search.brave.com/res/v1/images/search"

    /** Direcciones de los buscadores. Solo se cambian en las pruebas. */
    @Volatile
    var serperUrl: String = DEFAULT_SERPER_URL

    @Volatile
    var braveUrl: String = DEFAULT_BRAVE_URL

    /** Palabras en el título que suelen indicar foto de producto y no la obra limpia. */
    private val suspicious = listOf(
        "unboxing", "mockup", "mock-up", "framed", "in frame", "on wall", "t-shirt", "shirt", "mug",
        "sticker", "puzzle", "review", "amazon", "ebay", "etsy", "aliexpress", "for sale", "buy ",
        "box art", "boxed", "3d print", "canvas print", "wall art", "home decor", "phone case",
    )

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()

    /**
     * Google Imágenes a través de Serper. Con large=true pide solo imágenes grandes y de la
     * orientación del cuadro, que es lo que más acerca los resultados a la resolución nativa.
     */
    fun searchSerper(apiKey: String, query: String, large: Boolean, tall: Boolean): List<Candidate> {
        val payload = JSONObject().put("q", query).put("num", 100)
        if (large) payload.put("tbs", if (tall) "isz:l,iar:t" else "isz:l,iar:w")
        val req = Request.Builder()
            .url(serperUrl)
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
                    out.add(Candidate(imageUrl, w, h, item.optString("title"), item.optString("thumbnailUrl")))
                }
            }
            return out
        }
    }

    fun searchBrave(apiKey: String, query: String): List<Candidate> {
        val url = braveUrl.toHttpUrl().newBuilder()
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
                val thumb = item.optJSONObject("thumbnail")?.optString("src") ?: ""
                if (imageUrl.startsWith("http") && w > 0 && h > 0) {
                    out.add(Candidate(imageUrl, w, h, item.optString("title"), thumb))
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
     * proporción (recorte), la falta de resolución y los títulos con pinta de foto de producto.
     */
    fun rank(candidates: List<Candidate>, targetW: Int, targetH: Int): List<Candidate> {
        val targetAspect = targetW / targetH.toDouble()
        return candidates
            .filter { coverage(it.width, it.height, targetW, targetH) >= MIN_COVERAGE }
            .distinctBy { it.url }
            .sortedBy { c ->
                val aspectError = abs(ln((c.width / c.height.toDouble()) / targetAspect))
                val title = c.title.lowercase()
                val penalty = if (suspicious.any { title.contains(it) }) 1.0 else 0.0
                aspectError * 2.0 + (1.0 - coverage(c.width, c.height, targetW, targetH)) * 1.5 + penalty
            }
    }

    /** Las webs suelen negar las imágenes a lo que no parece un navegador. */
    private const val BROWSER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    /**
     * Descarga url en file. Devuelve "" si ha ido bien o el motivo del fallo. Si la web la niega
     * (protección contra enlaces directos), lo intenta otra vez como si viniera de la propia web.
     */
    private fun fetchTo(url: String, file: File): String {
        var why = ""
        for (attempt in 0 until 2) {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", BROWSER_AGENT)
                .header("Accept", "image/jpeg,image/png,image/webp,image/*;q=0.8,*/*;q=0.5")
            if (attempt == 1) {
                val u = url.toHttpUrl()
                builder.header("Referer", "${u.scheme}://${u.host}/")
            }
            why = http.newCall(builder.build()).execute().use { resp ->
                val body = resp.body
                val type = resp.header("Content-Type") ?: ""
                when {
                    !resp.isSuccessful -> "la web contesta HTTP ${resp.code}"
                    body == null -> "la web no devuelve nada"
                    body.contentLength() > MAX_BYTES -> "pesa más de ${MAX_BYTES / (1024 * 1024)} MB"
                    type.startsWith("text/") -> "la web devuelve una página, no la imagen"
                    else -> {
                        body.byteStream().use { input -> file.outputStream().use { input.copyTo(it) } }
                        ""
                    }
                }
            }
            if (why.isEmpty()) return ""
            if (!why.contains("HTTP 40")) return why
        }
        return why
    }

    /** Miniatura del resultado, para enseñarla en la bandeja y pasarla al revisor. */
    fun downloadThumb(ctx: Context, candidate: Candidate): File? {
        if (!candidate.thumbUrl.startsWith("http")) return null
        return try {
            val file = File(ctx.cacheDir, "th_${System.nanoTime()}.img")
            if (fetchTo(candidate.thumbUrl, file).isEmpty() && Renderer.bounds(file) != null) {
                file
            } else {
                file.delete()
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Imagen completa; se comprueba que es decodificable y con resolución suficiente. */
    fun download(ctx: Context, candidate: Candidate, targetW: Int, targetH: Int): File? = fetchFull(ctx, candidate, targetW, targetH).first

    /** Como download, pero con el motivo si no se ha podido (vacío si ha ido bien). */
    fun fetchFull(ctx: Context, candidate: Candidate, targetW: Int, targetH: Int): Pair<File?, String> {
        val file = File(ctx.cacheDir, "cand_${System.nanoTime()}.img")
        val why = try {
            val failed = fetchTo(candidate.url, file)
            if (failed.isNotEmpty()) {
                failed
            } else {
                val size = Renderer.bounds(file)
                when {
                    size == null -> "lo descargado no es una imagen que el móvil sepa leer (${file.length() / 1024} KB)"
                    coverage(size.first, size.second, targetW, targetH) < MIN_COVERAGE ->
                        "es de ${size.first}x${size.second}, mucho menor de lo que anunciaba la búsqueda"
                    else -> ""
                }
            }
        } catch (e: Exception) {
            "no se pudo conectar (${e.message ?: e.javaClass.simpleName})"
        }
        if (why.isEmpty()) return Pair(file, "")
        file.delete()
        return Pair(null, why)
    }
}
