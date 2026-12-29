package app.cuadrosvivos.pruebas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import app.cuadrosvivos.ai.Gemini
import app.cuadrosvivos.ai.ImageSearch
import app.cuadrosvivos.ai.Pollinations
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Looks
import app.cuadrosvivos.frame.Pusher
import app.cuadrosvivos.frame.WakeResult
import app.cuadrosvivos.ui.Wall
import app.cuadrosvivos.update.SelfUpdate
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Una petición recibida por un servidor simulado. seq: orden global en que se terminó de atender;
 * at: instante en que se atendió (reloj del sistema desde el arranque, en milisegundos).
 */
class Hit(
    val seq: Int,
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val json: JSONObject?,
    val note: String = "",
    val at: Long = SystemClock.elapsedRealtime(),
)

/** Orden global de las peticiones atendidas por todos los servidores simulados. */
object Reloj {
    private val contador = AtomicInteger(0)
    fun siguiente(): Int = contador.incrementAndGet()
}

/** Imágenes de prueba: lisas o por franjas, para poder comprobar después qué llegó a cada sitio. */
object Img {
    val ROJO: Int = Color.rgb(255, 0, 0)
    val VERDE: Int = Color.rgb(0, 255, 0)
    val AZUL: Int = Color.rgb(0, 0, 255)
    val AMARILLO: Int = Color.rgb(255, 255, 0)
    val MAGENTA: Int = Color.rgb(255, 0, 255)
    val CIAN: Int = Color.rgb(0, 255, 255)
    val NEGRO: Int = Color.rgb(0, 0, 0)
    val BLANCO: Int = Color.rgb(255, 255, 255)

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(format, quality, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun plain(w: Int, h: Int, color: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return bitmap
    }

    /** JPEG de un solo color. */
    fun liso(w: Int, h: Int, color: Int): ByteArray = encode(plain(w, h, color), Bitmap.CompressFormat.JPEG, 92)

    /** PNG de un solo color (sin pérdida, para comprobar colores exactos). */
    fun lisoPng(w: Int, h: Int, color: Int): ByteArray = encode(plain(w, h, color), Bitmap.CompressFormat.PNG, 100)

    private fun striped(w: Int, h: Int, stops: Array<out Pair<Float, Int>>): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        var from = 0f
        for (stop in stops) {
            paint.color = stop.second
            canvas.drawRect(from * w, 0f, stop.first * w, h.toFloat(), paint)
            from = stop.first
        }
        return bitmap
    }

    /** JPEG con franjas verticales. Cada par indica hasta qué fracción del ancho llega y su color. */
    fun franjas(w: Int, h: Int, vararg stops: Pair<Float, Int>): ByteArray =
        encode(striped(w, h, stops), Bitmap.CompressFormat.JPEG, 92)

    /** PNG con cuatro cuadrantes de color: arriba izquierda, arriba derecha, abajo izquierda y abajo derecha. */
    fun cuadrantes(w: Int, h: Int, tl: Int, tr: Int, bl: Int, br: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        val mx = w / 2f
        val my = h / 2f
        paint.color = tl
        canvas.drawRect(0f, 0f, mx, my, paint)
        paint.color = tr
        canvas.drawRect(mx, 0f, w.toFloat(), my, paint)
        paint.color = bl
        canvas.drawRect(0f, my, mx, h.toFloat(), paint)
        paint.color = br
        canvas.drawRect(mx, my, w.toFloat(), h.toFloat(), paint)
        return encode(bitmap, Bitmap.CompressFormat.PNG, 100)
    }

    /** Tamaño (ancho, alto) de una imagen codificada; (-1, -1) si no es una imagen. */
    fun medida(bytes: ByteArray): Pair<Int, Int> {
        val opts = BitmapFactory.Options()
        opts.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        return Pair(opts.outWidth, opts.outHeight)
    }

    /** Color de la imagen en la posición (fx, fy), dadas como fracciones del ancho y del alto. */
    fun color(bytes: ByteArray, fx: Float, fy: Float): Int {
        val size = medida(bytes)
        val opts = BitmapFactory.Options()
        opts.inSampleSize = if (size.first > 1600) 4 else 1
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: throw AssertionError("La imagen no se puede decodificar (${bytes.size} bytes)")
        val x = (fx * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y = (fy * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val c = bitmap.getPixel(x, y)
        bitmap.recycle()
        return c
    }

    fun color(bitmap: Bitmap, fx: Float, fy: Float): Int {
        val x = (fx * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y = (fy * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        return bitmap.getPixel(x, y)
    }

    fun parecidos(a: Int, b: Int, tolerance: Int = 40): Boolean {
        return abs(Color.red(a) - Color.red(b)) <= tolerance &&
            abs(Color.green(a) - Color.green(b)) <= tolerance &&
            abs(Color.blue(a) - Color.blue(b)) <= tolerance
    }

    fun nombre(c: Int): String = "#%06X".format(c and 0xFFFFFF)

    /** Falla si el color no es (aproximadamente) el esperado. */
    fun exigir(what: String, expected: Int, actual: Int, tolerance: Int = 40) {
        if (!parecidos(expected, actual, tolerance)) {
            throw AssertionError("$what: se esperaba ${nombre(expected)} y hay ${nombre(actual)}")
        }
    }
}

/** Utilidades comunes: contexto de la app, estado limpio y configuración de prueba. */
object Lab {
    /** Dirección local en la que no escucha nadie: cualquier llamada a ella falla al instante. */
    const val NADIE = "http://127.0.0.1:9"

    val ctx: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    private fun wipe(dir: File) {
        val children = dir.listFiles() ?: return
        for (child in children) child.deleteRecursively()
    }

    /** Deja la app como recién instalada y sin acceso a ningún servicio real. */
    fun reset() {
        Wall.job?.cancel()
        Wall.prefetch?.cancel()
        wipe(ctx.filesDir)
        wipe(ctx.cacheDir)
        Gemini.baseUrl = "$NADIE/v1beta"
        ImageSearch.serperUrl = "$NADIE/serper/images"
        ImageSearch.braveUrl = "$NADIE/brave/images"
        Pollinations.baseUrl = "$NADIE/pollinations"
        SelfUpdate.releaseUrl = "$NADIE/release"
        // Los mismos pasos que en la app, con esperas cortas; y sin tocar el Bluetooth del emulador.
        Pusher.timing = Pusher.Timing(
            pollMs = 100L,
            afterPulseMs = 3000L,
            afterFailMs = 300L,
            wakeBudgetMs = 5000L,
            maxRounds = 6,
            syncWaitMs = 4000L,
            keepAliveMs = 500L,
            retryPauseMs = 150L,
            uploadTries = 3,
        )
        Pusher.waker = { _, _, _ -> WakeResult(false, "sin Bluetooth en las pruebas", 0, true) }
        Looks.load(ctx)
        Wall.text = ""
        Wall.busy = false
        Wall.status = ""
        Wall.results = emptyList()
        Wall.pending = emptyMap()
        Wall.segment = 0
        Wall.error = false
        Wall.activeFrames = emptySet()
        Wall.job = null
        Wall.prefetch = null
        Wall.deviceItems = emptyList()
        Wall.demo = null
        Wall.incoming = null
    }

    /**
     * Guarda una configuración con esos cuadros, claves de prueba y el ajuste de imagen neutro
     * (así los colores que llegan a los cuadros son exactamente los de la imagen original).
     */
    fun configurar(
        frames: List<Frame>,
        gemini: String = "clave-gemini",
        serper: String = "clave-serper",
        brave: String = "",
        variants: Int = 1,
    ): Config {
        val cfg = Store.update(ctx) {
            Config(
                frames = frames,
                geminiKey = gemini,
                serperKey = serper,
                braveKey = brave,
                variants = variants,
                lookSaturation = 1f,
                lookContrast = 1f,
                lookBrightness = 0f,
            )
        }
        Looks.load(ctx)
        return cfg
    }

    /**
     * Pone un Bluetooth simulado: el pulso llega al cuadro simulado que esté dado de alta con esa
     * MAC (se busca por su dirección), y a los demás no se les ve.
     */
    fun bluetooth(vararg frames: FakeFrame) {
        Pusher.waker = { context, mac, _ ->
            val known = Store.load(context).frames.firstOrNull { it.bleMac.equals(mac, ignoreCase = true) }
            val fake = frames.firstOrNull { it.address == known?.ip }
            fake?.pulso() ?: WakeResult(false, "no visto en escaneo; no se pudo conectar (estado 147)", 0)
        }
    }

    /** Dirección "host:puerto" en la que no hay ningún cuadro (como uno apagado o fuera de la red). */
    fun direccionMuerta(): String {
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = socket.localPort
        socket.close()
        return "127.0.0.1:$port"
    }

    fun archivo(name: String, bytes: ByteArray): File {
        val dir = File(ctx.cacheDir, "pruebas")
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, name)
        file.writeBytes(bytes)
        return file
    }

    fun registro(): String = Store.readLog(ctx)
}

private fun primeraPosicion(data: ByteArray, pattern: ByteArray): Int {
    var i = 0
    while (i <= data.size - pattern.size) {
        var k = 0
        while (k < pattern.size && data[i + k] == pattern[k]) k++
        if (k == pattern.size) return i
        i++
    }
    return -1
}

private fun ultimaPosicion(data: ByteArray, pattern: ByteArray): Int {
    var i = data.size - pattern.size
    while (i >= 0) {
        var k = 0
        while (k < pattern.size && data[i + k] == pattern[k]) k++
        if (k == pattern.size) return i
        i--
    }
    return -1
}

private fun queryOf(request: RecordedRequest): Map<String, String> {
    val out = HashMap<String, String>()
    val url = request.requestUrl ?: return out
    for (i in 0 until url.querySize) out[url.queryParameterName(i)] = url.queryParameterValue(i) ?: ""
    return out
}

private fun jsonResponse(text: String): MockResponse {
    return MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(text)
}

private fun bytesResponse(bytes: ByteArray, type: String): MockResponse {
    return MockResponse().setResponseCode(200).setHeader("Content-Type", type).setBody(Buffer().write(bytes))
}

/**
 * Un cuadro BLOOMIN8 simulado: atiende la misma API HTTP local que el de verdad, guarda lo que
 * se le sube y apunta cada petición, para comprobar qué le llegó, cuándo y en qué orden.
 */
class FakeFrame(val name: String, val width: Int = 2160, val height: Int = 3060) {
    private val server = MockWebServer()
    val hits = CopyOnWriteArrayList<Hit>()

    /** Ficheros guardados en el cuadro, por su ruta ("/gallerys/galería/nombre"). */
    val files = ConcurrentHashMap<String, ByteArray>()
    private val times = ConcurrentHashMap<String, Long>()
    private val galleries = CopyOnWriteArrayList<String>()

    @Volatile
    var battery: Int = 77

    /** Ruta de la imagen que el cuadro está mostrando. */
    @Volatile
    var shown: String = ""

    @Volatile
    var playType: Int = 0

    @Volatile
    var playGallery: String = ""

    @Volatile
    var playSeconds: Int = 0

    @Volatile
    var failShow: Boolean = false

    @Volatile
    var failUpload: Boolean = false

    /** Subidas que el cuadro rechaza antes de aceptar la siguiente. */
    val fallosDeSubida = AtomicInteger(0)

    /** Admite el envío en bruto (/image/dataUpload), como el panel de 28,5″. Si no, contesta que no existe. */
    @Volatile
    var admiteBruto: Boolean = true

    /** Envíos en bruto recibidos, en orden: lo que el cuadro pintó directamente, sin guardarlo en sus galerías. */
    val brutos = CopyOnWriteArrayList<ByteArray>()

    /** Lo último que pintó fue un envío en bruto (y no una imagen de sus galerías). */
    @Volatile
    var pintaBruto: Boolean = false

    /** La próxima subida se guarda y se muestra, pero su respuesta no llega al móvil. */
    @Volatile
    var perderRespuesta: Boolean = false

    /** Al llegarle la próxima subida se cae de la red sin guardarla (como si se durmiera de golpe). */
    @Volatile
    var caerseAlSubir: Boolean = false

    @Volatile
    var uploadDelayMs: Long = 0L

    /** Dormido: no está en la red hasta que le llega un pulso por Bluetooth. */
    @Volatile
    var dormido: Boolean = false

    /** Lo que tarda en entrar en la Wi-Fi después del pulso. */
    @Volatile
    var tardaEnDespertarMs: Long = 0L

    /** El pulso llega, pero el cuadro no despierta (batería agotada, por ejemplo). */
    @Volatile
    var sordo: Boolean = false

    /** Intentos de despertar por Bluetooth que fallan antes de que uno llegue. */
    val fallosDeBluetooth = AtomicInteger(0)

    /** Pulsos que llegan y se confirman, pero no llegan a despertar al cuadro. */
    val pulsosSinEfecto = AtomicInteger(0)

    /** Intentos de despertar recibidos, hayan llegado o no. */
    val intentosDeBluetooth = AtomicInteger(0)

    /** Pulsos que sí llegaron. */
    val pulsos = AtomicInteger(0)

    /** Señal con que el móvil lo ve por Bluetooth. */
    @Volatile
    var rssi: Int = -62

    /** Si es mayor que cero, se duerme al pasar ese tiempo sin que nadie le hable. */
    @Volatile
    var inactividadMs: Long = 0L

    /** Instante en que entró en la red por última vez (0: está en ella desde el principio). */
    @Volatile
    var enLaRedDesde: Long = 0L

    @Volatile
    private var despiertaA: Long = 0L

    @Volatile
    private var ultimaActividad: Long = SystemClock.elapsedRealtime()

    /** Responde, pero con algo que no es un cuadro (otro aparato en esa IP). */
    @Volatile
    var impostor: Boolean = false

    init {
        galleries.add("default")
        server.dispatcher = object : Dispatcher() {
            // Dormido no admite ni la conexión, igual que un cuadro que no está en la Wi-Fi.
            override fun peek(): MockResponse {
                val policy = if (enLaRed()) SocketPolicy.KEEP_OPEN else SocketPolicy.DISCONNECT_AT_START
                return MockResponse().setSocketPolicy(policy)
            }

            override fun dispatch(request: RecordedRequest): MockResponse {
                // Aviso interno del servidor de pruebas al rechazar una conexión: no es una petición.
                if (request.requestLine.isEmpty()) return MockResponse()
                // Si se durmió con una conexión aún abierta, la corta sin contestar.
                if (!enLaRed()) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                return try {
                    handle(request)
                } catch (e: Exception) {
                    MockResponse().setResponseCode(500).setBody("Fallo del cuadro simulado: $e")
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    /** Pone al día el sueño del cuadro y dice si ahora mismo está en la red. Hablarle cuenta como actividad. */
    @Synchronized
    private fun enLaRed(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (dormido && despiertaA > 0L && now >= despiertaA) {
            dormido = false
            despiertaA = 0L
            enLaRedDesde = now
            ultimaActividad = now
        }
        if (!dormido && inactividadMs > 0L && now - ultimaActividad > inactividadMs) dormido = true
        if (!dormido) ultimaActividad = now
        return !dormido
    }

    /** Sin hablarle (no cuenta como actividad): ¿está despierto ahora mismo? */
    @Synchronized
    fun despierto(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (dormido && despiertaA > 0L && now >= despiertaA) return true
        if (!dormido && inactividadMs > 0L && now - ultimaActividad > inactividadMs) return false
        return !dormido
    }

    /** Un intento de despertarlo por Bluetooth, como el pulso que manda la app. */
    @Synchronized
    fun pulso(): WakeResult {
        intentosDeBluetooth.incrementAndGet()
        if (fallosDeBluetooth.get() > 0) {
            fallosDeBluetooth.decrementAndGet()
            return WakeResult(false, "visto en escaneo a $rssi dBm; no se pudo conectar (estado 147)", rssi)
        }
        pulsos.incrementAndGet()
        val lost = pulsosSinEfecto.getAndUpdate { if (it > 0) it - 1 else 0 } > 0
        if (dormido && !sordo && !lost && despiertaA == 0L) despiertaA = SystemClock.elapsedRealtime() + tardaEnDespertarMs
        return WakeResult(true, "visto en escaneo a $rssi dBm; pulso 0x01-0x00 confirmado", rssi)
    }

    /** Dirección "host:puerto" con la que se da de alta en la app. */
    val address: String
        get() = "127.0.0.1:" + server.port

    fun apagar() {
        try {
            server.shutdown()
        } catch (e: Exception) {
            // ya estaba parado
        }
    }

    /** Guarda una imagen en el cuadro como si la hubiera puesto la app de BLOOMIN8. */
    fun guardar(gallery: String, fileName: String, bytes: ByteArray, time: Long = 1_700_000_000L): String {
        val key = "/gallerys/$gallery/$fileName"
        files[key] = bytes
        times[key] = time
        if (!galleries.contains(gallery)) galleries.add(gallery)
        return key
    }

    fun uploads(): List<Hit> = hits.filter { it.path == "/upload" }

    fun shows(): List<Hit> = hits.filter { it.path == "/show" }

    /** Peticiones de envío en bruto recibidas, las aceptara o no. */
    fun enBruto(): List<Hit> = hits.filter { it.path == "/image/dataUpload" }

    fun count(path: String): Int = hits.count { it.path == path }

    /** Lo que el cuadro tiene ahora mismo en pantalla. */
    fun enPantalla(): ByteArray {
        return files[shown] ?: throw AssertionError("$name no está mostrando ninguna imagen guardada (shown=«$shown»)")
    }

    private fun note(request: RecordedRequest, path: String, json: JSONObject? = null) {
        hits.add(Hit(Reloj.siguiente(), request.method ?: "", path, queryOf(request), json))
    }

    private fun filePart(request: RecordedRequest): ByteArray {
        val type = request.getHeader("Content-Type") ?: ""
        val boundary = type.substringAfter("boundary=", "").trim().trim('"')
        val body = request.body.readByteArray()
        val start = primeraPosicion(body, "\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        val end = ultimaPosicion(body, ("\r\n--$boundary").toByteArray(Charsets.ISO_8859_1))
        if (boundary.isEmpty() || start < 0 || end < start + 4) {
            throw IllegalStateException("La subida no llegó como multipart/form-data")
        }
        return body.copyOfRange(start + 4, end)
    }

    private fun deviceInfo(): String {
        val o = JSONObject()
        o.put("name", name)
        o.put("width", width)
        o.put("height", height)
        o.put("battery", battery)
        o.put("screen_model", "EL285TR1")
        o.put("image", shown)
        o.put("gallery", "default")
        o.put("play_type", playType)
        o.put("sleep_duration", 86400)
        o.put("max_idle", 180)
        return o.toString()
    }

    private fun handle(request: RecordedRequest): MockResponse {
        val path = request.requestUrl?.encodedPath ?: ""
        val method = request.method ?: ""
        val query = queryOf(request)

        if (impostor) {
            note(request, path)
            return jsonResponse("{\"hola\":\"no soy un cuadro\"}")
        }
        if (path == "/deviceInfo") {
            note(request, path)
            return jsonResponse(deviceInfo())
        }
        if (path == "/upload" && method == "POST") {
            val bytes = filePart(request)
            if (uploadDelayMs > 0L) Thread.sleep(uploadDelayMs)
            if (caerseAlSubir) {
                caerseAlSubir = false
                note(request, path)
                synchronized(this) { dormido = true }
                return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
            }
            val rejected = failUpload || fallosDeSubida.getAndUpdate { if (it > 0) it - 1 else 0 } > 0
            if (rejected) {
                note(request, path)
                return MockResponse().setResponseCode(500).setBody("sin espacio")
            }
            val gallery = query["gallery"] ?: "default"
            val key = "/gallerys/$gallery/${query["filename"] ?: "sin_nombre.jpg"}"
            files[key] = bytes
            times[key] = System.currentTimeMillis() / 1000L
            if (!galleries.contains(gallery)) galleries.add(gallery)
            if (query["show_now"] == "1") {
                shown = key
                playType = 0
                pintaBruto = false
            }
            note(request, path)
            if (perderRespuesta) {
                perderRespuesta = false
                return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
            }
            return jsonResponse("{\"status\":100,\"path\":\"$key\"}")
        }
        if (path == "/image/dataUpload" && method == "POST") {
            val bytes = filePart(request)
            note(request, path)
            if (!admiteBruto) return MockResponse().setResponseCode(404).setBody("ruta desconocida")
            // Lo pinta tal cual llega: ni lo guarda en sus galerías ni cambia la imagen que dice mostrar.
            brutos.add(bytes)
            pintaBruto = true
            return jsonResponse("{\"status\":100}")
        }
        if (path == "/show" && method == "POST") {
            val json = JSONObject(request.body.readUtf8())
            note(request, path, json)
            if (failShow) return MockResponse().setResponseCode(500).setBody("no se pudo mostrar")
            if (json.optInt("play_type", 0) == 1) {
                val gallery = json.optString("gallery")
                if (!galleries.contains(gallery)) return MockResponse().setResponseCode(404).setBody("galería desconocida")
                playType = 1
                playGallery = gallery
                playSeconds = json.optInt("duration", 0)
                val first = files.keys.filter { it.startsWith("/gallerys/$gallery/") }.minOrNull()
                if (first != null) shown = first
                return jsonResponse("{\"status\":100}")
            }
            val image = json.optString("image")
            if (!files.containsKey(image)) return MockResponse().setResponseCode(404).setBody("imagen desconocida")
            shown = image
            playType = 0
            return jsonResponse("{\"status\":100}")
        }
        if (path == "/gallery/list") {
            note(request, path)
            val arr = JSONArray()
            for (g in galleries) arr.put(JSONObject().put("name", g))
            return jsonResponse(arr.toString())
        }
        if (path == "/gallery" && method == "GET") {
            note(request, path)
            val prefix = "/gallerys/${query["gallery_name"] ?: ""}/"
            val limit = (query["limit"] ?: "100").toIntOrNull() ?: 100
            val offset = (query["offset"] ?: "0").toIntOrNull() ?: 0
            val data = JSONArray()
            val names = files.keys.filter { it.startsWith(prefix) }.sorted()
            for (key in names.drop(offset).take(limit)) {
                val item = JSONObject()
                item.put("name", key.removePrefix(prefix))
                item.put("size", files[key]?.size ?: 0)
                item.put("time", times[key] ?: 0L)
                data.put(item)
            }
            return jsonResponse(JSONObject().put("data", data).put("total", names.size).toString())
        }
        if (path == "/gallery" && method == "PUT") {
            note(request, path)
            val gallery = query["name"] ?: ""
            if (!galleries.contains(gallery)) galleries.add(gallery)
            return jsonResponse("{\"status\":100}")
        }
        if (path == "/gallery" && method == "DELETE") {
            note(request, path)
            val gallery = query["name"] ?: ""
            galleries.remove(gallery)
            for (key in files.keys.filter { it.startsWith("/gallerys/$gallery/") }) files.remove(key)
            return jsonResponse("{\"status\":100}")
        }
        if (path == "/image/delete") {
            note(request, path)
            files.remove("/gallerys/${query["gallery"] ?: "default"}/${query["image"] ?: ""}")
            return jsonResponse("{\"status\":100}")
        }
        if (path.startsWith("/gallerys/")) {
            note(request, path)
            val bytes = files[path] ?: return MockResponse().setResponseCode(404).setBody("no existe")
            return bytesResponse(bytes, "image/jpeg")
        }
        note(request, path)
        return MockResponse().setResponseCode(404).setBody("ruta desconocida")
    }
}

/** Un resultado de búsqueda simulado, con su imagen completa y su miniatura. */
class Shot(val key: String, val width: Int, val height: Int, val title: String)

/** Nota y encuadre que el revisor simulado da a una candidata. */
class Veredicto(val ok: Boolean, val score: Int, val cx: Float = 0.5f, val cy: Float = 0.5f)

/**
 * Los servicios de internet simulados: Gemini (interpretar, revisar, generar y mejorar), Serper
 * y Brave (buscar), el generador gratuito, las webs que alojan las imágenes y la publicación de
 * actualizaciones. Ninguna prueba sale a internet ni gasta cuota.
 */
class FakeCloud {
    private val server = MockWebServer()
    val hits = CopyOnWriteArrayList<Hit>()
    private val images = ConcurrentHashMap<String, ByteArray>()
    private val thumbs = ConcurrentHashMap<String, ByteArray>()

    /** Lo que devuelve el buscador. */
    @Volatile
    var results: List<Shot> = emptyList()

    /** Lo que devuelve cuando se le piden solo imágenes grandes; null: lo mismo que "results". */
    @Volatile
    var largeResults: List<Shot>? = null

    @Volatile
    var searchStatus: Int = 200

    /** Claves de imágenes cuya descarga completa falla (web caída). */
    val broken: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Imágenes protegidas contra enlaces directos: sin Referer o sin pinta de navegador, HTTP 403. */
    val hotlinked: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Imágenes cuya dirección devuelve una página web en vez de la imagen. */
    val pages: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Respuesta de Gemini al interpretar una orden. */
    @Volatile
    var order: String = "{\"mode\":\"search\",\"query\":\"dune official poster\",\"prompt\":\"\",\"frames\":[0,1],\"split\":false}"

    /** Código HTTP de las llamadas de texto y de revisión. */
    @Volatile
    var textStatus: Int = 200

    /** Lo que tarda el revisor en empezar a contestar, como Gemini con muchas imágenes. */
    @Volatile
    var reviewDelayMs: Long = 0L

    /** Veredictos del revisor, por posición; null: todas válidas con nota 5. */
    @Volatile
    var verdicts: List<Veredicto>? = null

    /** Código HTTP de las llamadas que piden una imagen (generar o mejorar). */
    @Volatile
    var imageStatus: Int = 200

    /** El modelo de imagen rechaza (400) las peticiones que indican "imageSize". */
    @Volatile
    var rejectImageSize: Boolean = false

    /** Imagen que devuelve el modelo de imagen. */
    @Volatile
    var generated: ByteArray = ByteArray(0)

    /** Imagen que devuelve el generador gratuito; vacío: responde con error. */
    @Volatile
    var free: ByteArray = ByteArray(0)

    /** Modelos que la clave dice admitir. */
    @Volatile
    var models: List<String> = listOf("gemini-3.5-flash", "gemini-3.1-flash-image")

    @Volatile
    var modelsStatus: Int = 200

    /** Compilación publicada; 0: no hay publicación (404). */
    @Volatile
    var release: Int = 0

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return try {
                    handle(request)
                } catch (e: Exception) {
                    MockResponse().setResponseCode(500).setBody("Fallo del servicio simulado: $e")
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val base: String
        get() = "http://127.0.0.1:" + server.port

    /** Hace que la app use estos servicios simulados en lugar de los reales. */
    fun conectar() {
        Gemini.baseUrl = "$base/v1beta"
        ImageSearch.serperUrl = "$base/serper/images"
        ImageSearch.braveUrl = "$base/brave/images"
        Pollinations.baseUrl = "$base/pollinations"
        SelfUpdate.releaseUrl = "$base/release"
    }

    fun apagar() {
        try {
            server.shutdown()
        } catch (e: Exception) {
            // ya estaba parado
        }
    }

    /** Crea una imagen alojada en "internet" y su miniatura, y devuelve el resultado de búsqueda. */
    fun imagen(key: String, w: Int, h: Int, title: String, full: ByteArray): Shot {
        images[key] = full
        val scale = 320f / maxOf(w, h)
        val opts = BitmapFactory.Options()
        opts.inSampleSize = if (maxOf(w, h) > 1600) 4 else 2
        val source = BitmapFactory.decodeByteArray(full, 0, full.size, opts)
        val small = Bitmap.createScaledBitmap(source, maxOf(8, (w * scale).toInt()), maxOf(8, (h * scale).toInt()), true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 85, out)
        if (small != source) small.recycle()
        source.recycle()
        thumbs[key] = out.toByteArray()
        return Shot(key, w, h, title)
    }

    /** Imagen de un solo color. */
    fun lisa(key: String, w: Int, h: Int, color: Int, title: String = "Póster $key"): Shot {
        return imagen(key, w, h, title, Img.liso(w, h, color))
    }

    fun count(note: String): Int = hits.count { it.note == note || it.note.startsWith("$note:") }

    fun last(note: String): Hit {
        return hits.lastOrNull { it.note == note || it.note.startsWith("$note:") }
            ?: throw AssertionError("No hubo ninguna llamada de tipo «$note». Hubo: ${hits.map { it.note }}")
    }

    private fun note(request: RecordedRequest, path: String, kind: String, json: JSONObject? = null, extra: Map<String, String> = emptyMap()) {
        hits.add(Hit(Reloj.siguiente(), request.method ?: "", path, queryOf(request) + extra, json, kind))
    }

    private fun apiError(code: Int, message: String): MockResponse {
        val error = JSONObject().put("code", code).put("message", message).put("status", "SIMULADO")
        return MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json")
            .setBody(JSONObject().put("error", error).toString())
    }

    private fun answer(part: JSONObject): MockResponse {
        val content = JSONObject().put("role", "model").put("parts", JSONArray().put(part))
        val candidate = JSONObject().put("content", content)
        return jsonResponse(JSONObject().put("candidates", JSONArray().put(candidate)).toString())
    }

    private fun gemini(request: RecordedRequest, path: String): MockResponse {
        val body = JSONObject(request.body.readUtf8())
        val gen = body.optJSONObject("generationConfig")
        val parts = body.optJSONArray("contents")?.optJSONObject(0)?.optJSONArray("parts") ?: JSONArray()
        var pictures = 0
        val text = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.has("inlineData")) pictures++ else text.append(part.optString("text")).append('\n')
        }
        val extra = mapOf(
            "key" to (request.getHeader("x-goog-api-key") ?: ""),
            "model" to path.substringAfterLast('/').substringBefore(':'),
            "text" to text.toString(),
        )

        if (gen != null && gen.optJSONArray("responseModalities") != null) {
            val kind = if (pictures > 0) "mejora" else "imagen"
            note(request, path, kind, body, extra)
            if (imageStatus != 200) return apiError(imageStatus, "Imagen no disponible (simulado)")
            if (rejectImageSize && gen.optJSONObject("imageConfig")?.has("imageSize") == true) {
                return apiError(400, "imageSize no admitido (simulado)")
            }
            val inline = JSONObject().put("mimeType", "image/jpeg").put("data", Base64.encodeToString(generated, Base64.NO_WRAP))
            return answer(JSONObject().put("inlineData", inline))
        }

        if (pictures > 0) {
            note(request, path, "revision:$pictures", body, extra)
            if (textStatus != 200) return apiError(textStatus, "Revisor no disponible (simulado)")
            val arr = JSONArray()
            val given = verdicts
            for (i in 0 until pictures) {
                val v = given?.getOrNull(i) ?: Veredicto(true, 5)
                arr.put(JSONObject().put("i", i).put("ok", v.ok).put("score", v.score).put("cx", v.cx.toDouble()).put("cy", v.cy.toDouble()))
            }
            val reply = answer(JSONObject().put("text", arr.toString()))
            if (reviewDelayMs > 0) reply.setHeadersDelay(reviewDelayMs, TimeUnit.MILLISECONDS)
            return reply
        }

        note(request, path, "orden", body, extra)
        if (textStatus != 200) return apiError(textStatus, "Intérprete no disponible (simulado)")
        return answer(JSONObject().put("text", order))
    }

    private fun handle(request: RecordedRequest): MockResponse {
        val path = request.requestUrl?.encodedPath ?: ""
        val method = request.method ?: ""

        if (path.startsWith("/v1beta/models/") && method == "POST") return gemini(request, path)

        if (path == "/v1beta/models") {
            note(request, path, "modelos", null, mapOf("key" to (request.getHeader("x-goog-api-key") ?: "")))
            if (modelsStatus != 200) return apiError(modelsStatus, "Clave no válida (simulado)")
            val arr = JSONArray()
            for (m in models) {
                arr.put(JSONObject().put("name", "models/$m").put("supportedGenerationMethods", JSONArray().put("generateContent")))
            }
            return jsonResponse(JSONObject().put("models", arr).toString())
        }

        if (path == "/serper/images") {
            val json = JSONObject(request.body.readUtf8())
            note(request, path, "serper", json, mapOf("key" to (request.getHeader("X-API-KEY") ?: "")))
            if (searchStatus != 200) return MockResponse().setResponseCode(searchStatus).setBody("buscador caído (simulado)")
            val list = if (json.has("tbs")) (largeResults ?: results) else results
            val arr = JSONArray()
            for (s in list) {
                val item = JSONObject()
                item.put("title", s.title)
                item.put("imageUrl", "$base/img/${s.key}.jpg")
                item.put("imageWidth", s.width)
                item.put("imageHeight", s.height)
                item.put("thumbnailUrl", "$base/thumb/${s.key}.jpg")
                arr.put(item)
            }
            return jsonResponse(JSONObject().put("images", arr).toString())
        }

        if (path == "/brave/images") {
            note(request, path, "brave", null, mapOf("key" to (request.getHeader("X-Subscription-Token") ?: "")))
            if (searchStatus != 200) return MockResponse().setResponseCode(searchStatus).setBody("buscador caído (simulado)")
            val arr = JSONArray()
            for (s in results) {
                val props = JSONObject().put("url", "$base/img/${s.key}.jpg").put("width", s.width).put("height", s.height)
                val item = JSONObject()
                item.put("title", s.title)
                item.put("properties", props)
                item.put("thumbnail", JSONObject().put("src", "$base/thumb/${s.key}.jpg"))
                arr.put(item)
            }
            return jsonResponse(JSONObject().put("results", arr).toString())
        }

        if (path.startsWith("/img/")) {
            val key = path.removePrefix("/img/").removeSuffix(".jpg")
            note(request, path, "descarga", null, mapOf("image" to key))
            val bytes = images[key]
            if (bytes == null || broken.contains(key)) return MockResponse().setResponseCode(404).setBody("no existe")
            if (pages.contains(key)) {
                return MockResponse().setResponseCode(200).setHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("<html><body>Inicia sesión para ver la imagen</body></html>")
            }
            if (hotlinked.contains(key)) {
                val agent = request.getHeader("User-Agent") ?: ""
                if (request.getHeader("Referer").isNullOrBlank() || !agent.startsWith("Mozilla/5.0")) {
                    return MockResponse().setResponseCode(403).setBody("hotlinking no permitido")
                }
            }
            return bytesResponse(bytes, "image/jpeg")
        }

        if (path.startsWith("/thumb/")) {
            val key = path.removePrefix("/thumb/").removeSuffix(".jpg")
            note(request, path, "miniatura", null, mapOf("image" to key))
            val bytes = thumbs[key] ?: return MockResponse().setResponseCode(404).setBody("no existe")
            return bytesResponse(bytes, "image/jpeg")
        }

        if (path.startsWith("/pollinations/prompt/")) {
            note(request, path, "gratuito")
            if (free.isEmpty()) return MockResponse().setResponseCode(503).setBody("generador caído (simulado)")
            return bytesResponse(free, "image/jpeg")
        }

        if (path == "/release") {
            note(request, path, "publicacion")
            if (release <= 0) return MockResponse().setResponseCode(404).setBody("{\"message\":\"Not Found\"}")
            val asset = JSONObject().put("browser_download_url", "$base/cuadros-vivos.apk")
            return jsonResponse(JSONObject().put("body", release.toString()).put("assets", JSONArray().put(asset)).toString())
        }

        note(request, path, "desconocida")
        return MockResponse().setResponseCode(404).setBody("ruta desconocida")
    }
}
