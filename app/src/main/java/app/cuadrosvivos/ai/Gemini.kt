package app.cuadrosvivos.ai

import android.util.Base64
import app.cuadrosvivos.data.Config
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.util.concurrent.TimeUnit

/** Orden ya interpretada. mode: "search" (buscar en internet) o "generate" (crear con IA). */
data class Order(
    val mode: String,
    val query: String,
    val prompt: String,
    val frames: List<Int>,
    /** Repartir una sola imagen apaisada entre dos cuadros contiguos. */
    val split: Boolean = false,
    /**
     * La orden dice a qué cuadros va. Si no lo dice, frames solo orienta la búsqueda (tamaño y
     * cuántas generar) y no se pone nada en los cuadros: se arrastra a mano.
     */
    val chosen: Boolean = true,
)

/** Veredicto del revisor sobre una candidata: si sirve como cuadro, nota y punto de interés. */
data class Vet(val ok: Boolean, val score: Int, val cx: Float, val cy: Float)

/** Resultado de comprobar la clave: modelos a usar y un texto para mostrar. */
data class ModelCheck(val textModel: String, val imageModel: String, val message: String)

class ApiException(val code: Int, message: String) : IOException(message)

/** Gemini por REST: interpreta la orden de voz y genera imágenes. */
object Gemini {
    const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"

    /** Dirección de la API. Solo se cambia en las pruebas, para usar un servidor simulado. */
    @Volatile
    var baseUrl: String = DEFAULT_BASE_URL

    // Interpretar debe ser rápido: si tarda más, se corta y se usa el intérprete local.
    // OkHttp corta por su cuenta si no llega nada en 10 s (lectura y escritura), aunque el
    // límite total sea mayor; por eso cada cliente fija también esos dos tiempos.
    private val textHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    // Revisar una docena de imágenes: Gemini puede tardar más de 10 s en empezar a contestar.
    private val visionHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    private val imageHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(150, TimeUnit.SECONDS)
        .callTimeout(170, TimeUnit.SECONDS)
        .build()

    private fun errorDetail(text: String): String {
        return try {
            JSONObject(text).optJSONObject("error")?.optString("message") ?: text.take(200)
        } catch (e: Exception) {
            text.take(200)
        }
    }

    private fun call(client: OkHttpClient, key: String, model: String, body: JSONObject): JSONObject {
        val url = "$baseUrl/models/${model.trim()}:generateContent"
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", key.trim())
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw ApiException(resp.code, "Gemini ${resp.code}: ${errorDetail(text)}")
            return JSONObject(text)
        }
    }

    private fun parts(root: JSONObject): JSONArray {
        val candidate = root.optJSONArray("candidates")?.optJSONObject(0)
        return candidate?.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
    }

    private fun userText(text: String): JSONArray {
        val part = JSONObject().put("text", text)
        val content = JSONObject().put("role", "user").put("parts", JSONArray().put(part))
        return JSONArray().put(content)
    }

    /** Lista los modelos que admite la clave y corrige los configurados si no existen. */
    fun checkModels(cfg: Config): ModelCheck {
        val req = Request.Builder()
            .url("$baseUrl/models?pageSize=1000")
            .header("x-goog-api-key", cfg.geminiKey.trim())
            .build()
        val names = ArrayList<String>()
        textHttp.newCall(req).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw ApiException(resp.code, "Gemini ${resp.code}: ${errorDetail(text)}")
            val models = JSONObject(text).optJSONArray("models") ?: JSONArray()
            for (i in 0 until models.length()) {
                val m = models.optJSONObject(i) ?: continue
                val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                if (methods.contains("generateContent")) names.add(m.optString("name").removePrefix("models/"))
            }
        }

        val special = listOf("image", "tts", "audio", "live", "embedding", "robotics", "computer")
        val textCandidates = names.filter { n -> n.startsWith("gemini") && special.none { n.contains(it) } }
        val imageCandidates = names.filter { it.startsWith("gemini") && it.contains("image") }

        val text = when {
            names.contains(cfg.textModel) -> cfg.textModel
            else -> textCandidates.filter { it.contains("flash-lite") }.maxOrNull()
                ?: textCandidates.filter { it.contains("flash") }.maxOrNull()
                ?: textCandidates.maxOrNull()
                ?: cfg.textModel
        }
        val image = when {
            names.contains(cfg.imageModel) -> cfg.imageModel
            else -> imageCandidates.filter { it.contains("flash") }.maxOrNull()
                ?: imageCandidates.maxOrNull()
                ?: cfg.imageModel
        }
        val note = if (imageCandidates.isEmpty()) " Esta clave no ofrece ningún modelo de imagen." else ""
        return ModelCheck(text, image, "Clave válida (${names.size} modelos). Texto: $text · Imagen: $image.$note")
    }

    fun parseOrder(cfg: Config, spoken: String): Order {
        val frameList = cfg.frames.mapIndexed { i, f -> "$i: ${f.name.ifBlank { "Cuadro ${i + 1}" }}${whereIs(cfg, f.id)}" }
            .joinToString("\n")
        val instructions = """
Eres el intérprete de órdenes de una app que pone imágenes en cuadros digitales verticales.
Cuadros disponibles (índice: nombre, y dónde cuelga si se sabe):
$frameList

Devuelve solo un objeto JSON con estos campos:
- "mode": "search" si piden una imagen que ya existe (póster de película, portada o arte de un juego, foto, obra conocida); "generate" si piden crear o generar una imagen nueva.
- "query": para "search", consulta de búsqueda de imágenes corta y eficaz: nombre exacto de la obra más un término que lleve a la ilustración limpia y en alta resolución (official poster, key art, artwork, textless poster, 4k wallpaper). No añadas palabras como box, juego de mesa o producto. Cadena vacía para "generate".
- "prompt": para "generate", descripción detallada en inglés de la imagen, en composición vertical, incluyendo cualquier texto que deba aparecer escrito tal cual. Cadena vacía para "search".
- "frames": lista de índices de los cuadros destino. Si no se indica ninguno, o se dice "cada cuadro" o "los cuadros", incluye todos. Si nombran una habitación ("los del salón", "en el dormitorio"), incluye todos los cuadros de esa habitación y ninguno más. Si además dicen una posición ("el de la izquierda del salón", "el del centro"), solo el que ocupa ese puesto en esa habitación: el puesto manda sobre el nombre del cuadro.
- "split": true solo si piden repartir, dividir, partir o extender UNA misma imagen apaisada o panorámica entre dos cuadros que están uno junto a otro. En ese caso la "query" o el "prompt" deben pedir una imagen horizontal y panorámica (wide panoramic landscape). false en cualquier otro caso.

Orden del usuario: $spoken
        """.trimIndent()

        val body = JSONObject()
        body.put("contents", userText(instructions))
        body.put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val root = call(textHttp, cfg.geminiKey, cfg.textModel, body)

        val sb = StringBuilder()
        val p = parts(root)
        for (i in 0 until p.length()) sb.append(p.optJSONObject(i)?.optString("text") ?: "")
        var raw = sb.toString().trim()
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) throw IOException("No se pudo interpretar la orden")
        raw = raw.substring(start, end + 1)
        val json = JSONObject(raw)

        val indexes = ArrayList<Int>()
        val arr = json.optJSONArray("frames")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val n = arr.optInt(i, -1)
                if (n >= 0 && n < cfg.frames.size && !indexes.contains(n)) indexes.add(n)
            }
        }
        if (indexes.isEmpty()) indexes.addAll(cfg.frames.indices)

        val mode = if (json.optString("mode") == "generate") "generate" else "search"
        val query = json.optString("query").ifBlank { spoken }
        val prompt = json.optString("prompt").ifBlank { spoken }
        return Order(mode, query, prompt, indexes, json.optBoolean("split", false))
    }

    /**
     * Revisa las miniaturas candidatas en una sola llamada y dice cuáles son la obra limpia a
     * pantalla completa (y no una caja, un póster fotografiado, un mockup...) y dónde está su
     * centro de interés, para encuadrar sin cortar lo importante.
     */
    fun vetImages(cfg: Config, subject: String, jpegs: List<ByteArray>): List<Vet> {
        val instructions = """
Te paso ${jpegs.size} imágenes numeradas desde 0. Son candidatas para mostrarse a pantalla completa en un cuadro digital vertical. Tema pedido: «$subject».
Devuelve solo un array JSON con un objeto por imagen, con estos campos:
- "i": índice de la imagen.
- "ok": true solo si es la obra, póster o ilustración limpia ocupando toda la imagen. false si es la foto de una caja o de un producto, un póster fotografiado en una pared o enmarcado, un mockup, un collage, una captura de pantalla, una imagen con marcas de agua grandes o algo que no corresponde al tema.
- "score": de 0 a 10, calidad y adecuación para colgarla como cuadro.
- "cx" y "cy": de 0 a 1, centro del contenido importante (caras, título, sujeto) que debe conservarse si hay que recortar.
        """.trimIndent()

        val reqParts = JSONArray()
        reqParts.put(JSONObject().put("text", instructions))
        jpegs.forEachIndexed { i, bytes ->
            reqParts.put(JSONObject().put("text", "Imagen $i"))
            val inline = JSONObject()
                .put("mimeType", "image/jpeg")
                .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
            reqParts.put(JSONObject().put("inlineData", inline))
        }
        val content = JSONObject().put("role", "user").put("parts", reqParts)
        val body = JSONObject()
        body.put("contents", JSONArray().put(content))
        body.put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val root = call(visionHttp, cfg.geminiKey, cfg.textModel, body)

        val sb = StringBuilder()
        val p = parts(root)
        for (i in 0 until p.length()) sb.append(p.optJSONObject(i)?.optString("text") ?: "")
        val raw = sb.toString()
        val start = raw.indexOf('[')
        val end = raw.lastIndexOf(']')
        if (start < 0 || end <= start) throw IOException("El revisor no devolvió una lista")
        val arr = JSONArray(raw.substring(start, end + 1))

        val out = ArrayList<Vet>()
        for (i in jpegs.indices) out.add(Vet(true, 5, 0.5f, 0.5f))
        for (k in 0 until arr.length()) {
            val o = arr.optJSONObject(k) ?: continue
            val i = o.optInt("i", -1)
            if (i < 0 || i >= out.size) continue
            out[i] = Vet(
                ok = o.optBoolean("ok", true),
                score = o.optInt("score", 5),
                cx = o.optDouble("cx", 0.5).toFloat().coerceIn(0f, 1f),
                cy = o.optDouble("cy", 0.5).toFloat().coerceIn(0f, 1f),
            )
        }
        return out
    }

    /** Intérprete de reserva, sin IA: palabras clave y nombres de cuadro. */
    /** En minúsculas y sin acentos, para comparar lo dicho con los nombres dados de alta. */
    private fun plain(text: String): String {
        return Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    }

    /** Dónde cuelga un cuadro, para que el intérprete entienda «los del salón» o «el de la izquierda». */
    private fun whereIs(cfg: Config, frameId: String): String {
        val wall = cfg.wallOf(frameId) ?: return ""
        val room = cfg.rooms.firstOrNull { it.id == wall.roomId }?.name ?: return ""
        val inRoom = cfg.framesIn(wall.roomId)
        val index = inRoom.indexOfFirst { it.id == frameId }
        val place = when {
            inRoom.size < 2 -> "único cuadro"
            index == 0 -> "puesto 1 de ${inRoom.size}, el de la izquierda"
            index == inRoom.size - 1 -> "puesto ${index + 1} de ${inRoom.size}, el de la derecha"
            else -> "puesto ${index + 1} de ${inRoom.size}, en el centro"
        }
        return " — habitación «$room», $place"
    }

    /**
     * Cuadros a los que se refiere una orden que nombra una habitación («los del salón», «el de la
     * izquierda del salón»), como índices de cfg.frames; vacío si no nombra ninguna.
     */
    fun roomTargets(cfg: Config, spoken: String): List<Int> {
        val text = plain(spoken)
        val words = text.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val room = cfg.rooms
            .filter { it.name.isNotBlank() && text.contains(plain(it.name.trim())) }
            .maxByOrNull { it.name.length }
            ?: return emptyList()
        val inRoom = cfg.framesIn(room.id)
        if (inRoom.isEmpty()) return emptyList()
        val chosen = when {
            inRoom.size < 2 -> inRoom
            words.contains("izquierda") || words.contains("izquierdo") -> listOf(inRoom.first())
            words.contains("derecha") || words.contains("derecho") -> listOf(inRoom.last())
            words.contains("centro") || words.contains("medio") || words.contains("central") -> listOf(inRoom[inRoom.size / 2])
            else -> inRoom
        }
        return chosen.map { f -> cfg.frames.indexOfFirst { it.id == f.id } }.filter { it >= 0 }
    }

    fun parseLocally(cfg: Config, spoken: String): Order {
        val text = spoken.lowercase()
        // Por palabras completas: «vista general» o «recrea» no deben tomarse por «genera» o «crea».
        val words = text.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val generateVerbs = setOf(
            "genera", "generar", "genérame", "generame", "crea", "crear", "créa", "créame", "creame",
            "dibuja", "dibujar", "dibújame", "dibujame", "inventa", "inventar", "invéntate", "inventate",
        )
        val withAi = words.zipWithNext().any { it.first == "con" && it.second == "ia" } || text.contains("inteligencia artificial")
        val mode = if (withAi || words.any { generateVerbs.contains(it) }) "generate" else "search"

        val indexes = ArrayList<Int>()
        // Una habitación nombrada manda: sus cuadros, o el del puesto que se diga dentro de ella.
        indexes.addAll(roomTargets(cfg, spoken))
        if (indexes.isEmpty()) {
            cfg.frames.forEachIndexed { i, f ->
                val name = f.name.trim().lowercase()
                if (name.isNotEmpty() && text.contains(name)) indexes.add(i)
            }
        }
        if (indexes.isEmpty()) indexes.addAll(cfg.frames.indices)

        var query = text
        val noise = ArrayList<String>()
        for (room in cfg.rooms.sortedByDescending { it.name.length }) {
            // Tal como está dada de alta y también sin acentos, por si se escribe «salon».
            for (name in setOf(room.name.trim().lowercase(), plain(room.name.trim()))) {
                if (name.isEmpty()) continue
                for (place in listOf("el de la izquierda", "el de la derecha", "el del centro", "el del medio", "los cuadros", "los", "el cuadro")) {
                    noise.add("en $place del $name")
                    noise.add("en $place de la $name")
                    noise.add("en $place de $name")
                }
                noise.add("en el $name")
                noise.add("en la $name")
                noise.add("del $name")
                noise.add("de la $name")
            }
        }
        for (f in cfg.frames) {
            val name = f.name.trim().lowercase()
            if (name.isNotEmpty()) {
                noise.add("en el cuadro de la $name")
                noise.add("en el cuadro de $name")
                noise.add("en el de la $name")
                noise.add("en el cuadro $name")
            }
        }
        noise.addAll(
            listOf(
                "quiero que pongas", "quiero que me pongas", "quiero", "ponme", "pon ", "busca ",
                "en cada cuadro", "en los cuadros", "en cada uno", "en el cuadro",
                "un cuadro de", "una imagen de", "una foto de",
            ),
        )
        for (n in noise) query = query.replace(n, " ")
        query = query.replace(Regex("\\s+"), " ").trim()
        if (query.isBlank()) query = spoken
        val splitWords = listOf("repart", "panor", "dividid", "divide", "partida en dos", "entre los dos", "a lo ancho")
        return Order(mode, query, spoken, indexes, splitWords.any { text.contains(it) })
    }

    /**
     * Pide al modelo de imagen que reproduzca la misma imagen a mayor resolución.
     * No es un escalado exacto: el modelo redibuja y puede alterar detalles finos.
     */
    fun upscale(cfg: Config, jpeg: ByteArray): ByteArray {
        val instruction = "Upscale this image to the highest possible resolution. Reproduce it exactly: " +
            "same composition, framing, aspect ratio, colours, text and details. Do not add, remove, crop or " +
            "restyle anything; only increase sharpness and resolution."
        val inline = JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
        val reqParts = JSONArray()
        reqParts.put(JSONObject().put("inlineData", inline))
        reqParts.put(JSONObject().put("text", instruction))
        val content = JSONObject().put("role", "user").put("parts", reqParts)

        val attempts = listOf(
            JSONObject().put("imageSize", "4K"),
            JSONObject().put("imageSize", "2K"),
            null,
        )
        var lastError: Exception? = null
        for (imageConfig in attempts) {
            val gen = JSONObject()
            gen.put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
            if (imageConfig != null) gen.put("imageConfig", imageConfig)
            val body = JSONObject()
            body.put("contents", JSONArray().put(content))
            body.put("generationConfig", gen)
            try {
                val p = parts(call(imageHttp, cfg.geminiKey, cfg.imageModel, body))
                for (i in 0 until p.length()) {
                    val part = p.optJSONObject(i) ?: continue
                    val data = (part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data") ?: continue)
                        .optString("data")
                    if (data.isNotBlank()) return Base64.decode(data, Base64.DEFAULT)
                }
                throw IOException("El modelo no devolvió ninguna imagen")
            } catch (e: ApiException) {
                lastError = e
                if (e.code != 400) throw e
            }
        }
        throw lastError ?: IOException("No se pudo mejorar la imagen")
    }

    /** Genera una imagen vertical. Devuelve los bytes (PNG o JPEG) tal como los entrega el modelo. */
    fun generateImage(cfg: Config, prompt: String): ByteArray {
        val fullPrompt = "$prompt\n\nVertical portrait poster composition that fills the whole frame, " +
            "strong contrast and vivid saturated colours, suitable for a colour e-ink display."

        // El panel es 12:17; 3:4 es la proporción admitida más cercana y se recorta al ajustar.
        val attempts = listOf(
            JSONObject().put("aspectRatio", "3:4").put("imageSize", "2K"),
            JSONObject().put("aspectRatio", "3:4"),
            null,
        )
        var lastError: Exception? = null
        for (imageConfig in attempts) {
            val gen = JSONObject()
            gen.put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
            if (imageConfig != null) gen.put("imageConfig", imageConfig)
            val body = JSONObject()
            body.put("contents", userText(fullPrompt))
            body.put("generationConfig", gen)
            try {
                val p = parts(call(imageHttp, cfg.geminiKey, cfg.imageModel, body))
                for (i in 0 until p.length()) {
                    val part = p.optJSONObject(i) ?: continue
                    val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data") ?: continue
                    val data = inline.optString("data")
                    if (data.isNotBlank()) return Base64.decode(data, Base64.DEFAULT)
                }
                throw IOException("El modelo no devolvió ninguna imagen")
            } catch (e: ApiException) {
                lastError = e
                // 400 suele indicar que el modelo no admite esa configuración: se prueba la siguiente.
                if (e.code != 400) throw e
            }
        }
        throw lastError ?: IOException("No se pudo generar la imagen")
    }
}
