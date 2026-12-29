package app.cuadrosvivos.pruebas

import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuadrosvivos.ai.ApiException
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.ai.Gemini
import app.cuadrosvivos.ai.Order
import app.cuadrosvivos.ai.Pending
import app.cuadrosvivos.ai.TrayItem
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.SceneEntry
import app.cuadrosvivos.data.Scenes
import app.cuadrosvivos.data.Schedule
import app.cuadrosvivos.data.Schedules
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Look
import app.cuadrosvivos.engine.Renderer
import app.cuadrosvivos.engine.Scheduler
import app.cuadrosvivos.frame.History
import app.cuadrosvivos.frame.Pusher
import app.cuadrosvivos.update.SelfUpdate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * El recorrido completo de la app, de la petición a los cuadros, contra servicios y cuadros
 * simulados: interpretar, buscar o generar, revisar, asignar, enviar, escenas, programación,
 * rotaciones, imágenes de los propios cuadros, mejora con IA y actualización.
 */
@RunWith(AndroidJUnit4::class)
class FlujoTest {
    private val ctx get() = Lab.ctx
    private lateinit var nube: FakeCloud
    private lateinit var izq: FakeFrame
    private lateinit var der: FakeFrame
    private lateinit var peq: FakeFrame
    private lateinit var cuadros: List<Frame>

    private val colores = listOf(
        Img.ROJO, Img.AZUL, Img.VERDE, Img.AMARILLO, Img.MAGENTA, Img.CIAN, Img.NEGRO, Img.BLANCO,
        Color.rgb(255, 128, 0), Color.rgb(128, 0, 255),
    )
    private val enviadasTodas = "El cuadro tarda en torno a medio minuto en repintar."

    @Before
    fun preparar() {
        Lab.reset()
        nube = FakeCloud()
        nube.conectar()
        izq = FakeFrame("Marco grande Izq")
        der = FakeFrame("Marco grande Der")
        peq = FakeFrame("Cuadro pequeño 1", 1200, 1600)
        cuadros = listOf(
            Frame("izq", izq.name, izq.address, "", 2160, 3060),
            Frame("der", der.name, der.address, "", 2160, 3060),
            Frame("peq", peq.name, peq.address, "", 1200, 1600),
        )
        Lab.configurar(cuadros)
    }

    @After
    fun recoger() {
        nube.apagar()
        izq.apagar()
        der.apagar()
        peq.apagar()
    }

    // ------------------------------------------------------------ Utilidades

    /** Diez pósters verticales con resolución suficiente, cada uno de un color (p0 rojo, p1 azul...). */
    private fun diezPosters(): List<Shot> {
        return colores.mapIndexed { i, c -> nube.lisa("p$i", 1080, 1530, c, "Dune poster $i") }
    }

    private fun clave(item: TrayItem): String = item.id.substringAfterLast('/').removeSuffix(".jpg")

    private fun pendiente(
        index: Int,
        file: File,
        label: String,
        cx: Float = 0.5f,
        cy: Float = 0.5f,
        zoom: Float = 1f,
    ): Pair<Frame, Pending> {
        val item = TrayItem(id = file.path, thumb = file, full = file, candidate = null, label = label)
        return Pair(cuadros[index], Pending(item, file, cx, cy, zoom))
    }

    private fun liso(name: String, color: Int): File = Lab.archivo(name, Img.liso(1080, 1530, color))

    /** Ejecuta algo que debe fallar y devuelve el mensaje del error. */
    private suspend fun fallo(block: suspend () -> Unit): String {
        try {
            block()
        } catch (e: Exception) {
            return e.message ?: ""
        }
        throw AssertionError("Se esperaba un error y no lo hubo")
    }

    private fun centro(frame: FakeFrame): Int = Img.color(frame.enPantalla(), 0.5f, 0.5f)

    private fun hoy(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    /** Hora y minuto de ahora, desplazados los minutos indicados. */
    private fun ahora(offsetMinutes: Int = 0): Pair<Int, Int> {
        val cal = Calendar.getInstance()
        cal.add(Calendar.MINUTE, offsetMinutes)
        return Pair(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    /** Las pruebas de programación comparan con la hora actual: se evita el cambio de día. */
    private fun evitarMedianoche() {
        val cal = Calendar.getInstance()
        if (cal.get(Calendar.HOUR_OF_DAY) == 23 && cal.get(Calendar.MINUTE) >= 58) Thread.sleep(125_000L)
    }

    // ------------------------------------------------------------ Interpretar la petición

    @Test
    fun geminiInterpretaLaPeticionYEligeLosCuadros(): Unit = runBlocking {
        nube.order = "{\"mode\":\"search\",\"query\":\"star wars official poster\",\"prompt\":\"\",\"frames\":[0],\"split\":false}"
        val spoken = "pon en el cuadro de la izquierda un póster de Star Wars"
        val order = Assistant.interpret(ctx, spoken)
        assertEquals(Order("search", "star wars official poster", spoken, listOf(0), false), order)

        val call = nube.last("orden")
        assertEquals("clave-gemini", call.query["key"])
        assertEquals("gemini-3.5-flash", call.query["model"])
        val text = call.query["text"] ?: ""
        assertTrue("Se le dicen los cuadros que hay", text.contains("0: Marco grande Izq"))
        assertTrue(text.contains("1: Marco grande Der"))
        assertTrue(text.contains("2: Cuadro pequeño 1"))
        assertTrue(text.contains(spoken))
        assertEquals("application/json", call.json!!.getJSONObject("generationConfig").getString("responseMimeType"))

        // Cuadros repetidos o que no existen se descartan.
        nube.order = "{\"mode\":\"search\",\"query\":\"x\",\"prompt\":\"\",\"frames\":[1,1,7,-2]}"
        assertEquals(listOf(1), Assistant.interpret(ctx, "algo").frames)
        // Sin indicar ninguno, van todos.
        nube.order = "{\"mode\":\"search\",\"query\":\"x\",\"prompt\":\"\",\"frames\":[]}"
        val loose = Assistant.interpret(ctx, "algo")
        assertEquals(listOf(0, 1, 2), loose.frames)
        assertFalse("Sin cuadros dichos, nada se rellena solo", loose.chosen)
        assertTrue(Assistant.interpret(ctx, "algo en cada cuadro").chosen)
        // La respuesta puede venir envuelta en texto.
        nube.order = "Claro:\n```json\n{\"mode\":\"generate\",\"query\":\"\",\"prompt\":\"A red dragon\",\"frames\":[2],\"split\":false}\n```"
        val wrapped = Assistant.interpret(ctx, "un dragón rojo para el pequeño")
        assertEquals("generate", wrapped.mode)
        assertEquals("A red dragon", wrapped.prompt)
        assertEquals(listOf(2), wrapped.frames)
        assertTrue(Lab.registro().contains("Orden: «un dragón rojo para el pequeño» → generar en 1 cuadro(s)"))
    }

    @Test
    fun siGeminiFallaLaPeticionSeInterpretaEnElMovil(): Unit = runBlocking {
        nube.textStatus = 500
        var order = Assistant.interpret(ctx, "genera un bosque nevado en el marco grande der")
        assertEquals("generate", order.mode)
        assertEquals(listOf(1), order.frames)
        assertTrue(Lab.registro().contains("Intérprete IA falló"))

        // Una respuesta que no se entiende tampoco bloquea.
        nube.textStatus = 200
        nube.order = "no sé qué quieres"
        order = Assistant.interpret(ctx, "un póster de Alien")
        assertEquals("search", order.mode)
        assertEquals(listOf(0, 1, 2), order.frames)

        // Sin clave de Gemini ni se intenta.
        Lab.configurar(cuadros, gemini = "")
        val before = nube.count("orden")
        assertEquals("search", Assistant.interpret(ctx, "un póster de Alien").mode)
        assertEquals(before, nube.count("orden"))

        // Sin cuadros dados de alta no hay nada que hacer, y se dice.
        Lab.configurar(emptyList())
        assertEquals("Primero da de alta los cuadros", fallo { Assistant.interpret(ctx, "algo") })
    }

    // ------------------------------------------------------------ Buscar y revisar

    @Test
    fun laBusquedaRevisaConIAYOrdenaLasCandidatas(): Unit = runBlocking {
        // Un resultado cuya miniatura no se puede descargar no llega a la bandeja.
        nube.results = diezPosters() + Shot("fantasma", 1080, 1530, "Sin miniatura")
        nube.verdicts = listOf(
            Veredicto(true, 6), Veredicto(true, 9, 0.3f, 0.7f), Veredicto(false, 10), Veredicto(true, 6), Veredicto(true, 8),
        )
        val said = CopyOnWriteArrayList<String>()
        val items = Assistant.gather(ctx, Order("search", "dune official poster", "", listOf(0, 1))) { said.add(it) }

        // Válidas primero, por nota (a igual nota, la mejor por resolución); la dudosa, al final.
        assertEquals(listOf("p1", "p4", "p0", "p3", "p5", "p6", "p7", "p8", "p9", "p2"), items.map { clave(it) })
        assertEquals("1080x1530 · Dune poster 1", items[0].label)
        assertEquals("El revisor indica dónde está lo importante", 0.3f, items[0].cx, 0.0001f)
        assertEquals(0.7f, items[0].cy, 0.0001f)
        assertFalse(items[9].ok)
        assertEquals("dudosa · 1080x1530 · Dune poster 2", items[9].label)
        for (item in items) {
            assertTrue("Cada candidata trae su miniatura", item.thumb != null && item.thumb!!.exists())
            assertNull("La imagen completa aún no se ha bajado", item.full)
            assertNotNull(item.candidate)
        }

        // Una sola búsqueda, pidiendo imágenes grandes y verticales.
        assertEquals(1, nube.count("serper"))
        val search = nube.last("serper")
        assertEquals("clave-serper", search.query["key"])
        assertEquals("dune official poster", search.json!!.getString("q"))
        assertEquals("isz:l,iar:t", search.json!!.getString("tbs"))
        // Una sola llamada al revisor con las diez miniaturas y el tema pedido.
        assertEquals(1, nube.count("revision"))
        assertEquals("revision:10", nube.last("revision").note)
        assertTrue((nube.last("revision").query["text"] ?: "").contains("dune official poster"))
        assertTrue(Lab.registro().contains("Revisión con IA: 9 de 10 válidas ("))
        assertTrue(said.contains("Buscando «dune official poster»…"))
    }

    @Test
    fun unaRevisionQueTardaMasDeDiezSegundosNoSeDaPorPerdida(): Unit = runBlocking {
        // Lo que pasaba con los cuadros de verdad: Gemini tarda en contestar con doce imágenes y
        // la revisión se cortaba siempre a los 10 s («timeout»).
        nube.results = diezPosters()
        nube.verdicts = listOf(Veredicto(false, 2))
        nube.reviewDelayMs = 13_000L
        val items = Assistant.gather(ctx, Order("search", "dune official poster", "", listOf(0, 1))) { }
        assertFalse(Lab.registro(), Lab.registro().contains("Revisión con IA falló"))
        assertTrue(Lab.registro().contains("Revisión con IA: 9 de 10 válidas ("))
        assertFalse("La que el revisor descarta queda al final", items.last().ok)
    }

    @Test
    fun siHayPocasImagenesGrandesSeAmpliaLaBusqueda(): Unit = runBlocking {
        val all = diezPosters()
        nube.results = all
        nube.largeResults = all.take(3)

        val items = Assistant.gather(ctx, Order("search", "dune", "", listOf(0))) { }

        assertEquals(10, items.size)
        val calls = nube.hits.filter { it.note == "serper" }
        assertEquals(2, calls.size)
        assertEquals("isz:l,iar:t", calls[0].json!!.optString("tbs"))
        assertFalse("La segunda búsqueda ya no exige tamaño grande", calls[1].json!!.has("tbs"))
    }

    @Test
    fun sinClaveDeSerperSeBuscaConBrave(): Unit = runBlocking {
        Lab.configurar(cuadros, serper = "", brave = "clave-brave")
        nube.results = diezPosters()

        val items = Assistant.gather(ctx, Order("search", "dune", "", listOf(0))) { }

        assertEquals(10, items.size)
        assertEquals(0, nube.count("serper"))
        assertEquals("clave-brave", nube.last("brave").query["key"])
        assertEquals("dune", nube.last("brave").query["q"])
    }

    @Test
    fun losProblemasAlBuscarSeExplican(): Unit = runBlocking {
        val busca = Order("search", "dune", "", listOf(0))

        Lab.configurar(cuadros, serper = "", brave = "")
        assertEquals("Falta la clave de un buscador en Ajustes (Serper tiene prueba gratuita)", fallo { Assistant.gather(ctx, busca) { } })

        Lab.configurar(cuadros)
        nube.results = listOf(nube.lisa("mini", 400, 560, Img.ROJO))
        assertEquals("Sin resultados con resolución suficiente", fallo { Assistant.gather(ctx, busca) { } })

        nube.results = emptyList()
        assertEquals("Sin resultados con resolución suficiente", fallo { Assistant.gather(ctx, busca) { } })

        nube.searchStatus = 500
        assertTrue(fallo { Assistant.gather(ctx, busca) { } }.startsWith("Serper 500"))

        assertEquals("No hay cuadros destino", fallo { Assistant.gather(ctx, Order("search", "dune", "", listOf(9))) { } })
    }

    @Test
    fun siElRevisorFallaSeUsanLosResultadosSinRevisar(): Unit = runBlocking {
        nube.results = diezPosters()
        nube.textStatus = 503

        val items = Assistant.gather(ctx, Order("search", "dune", "", listOf(0))) { }

        assertEquals(listOf("p0", "p1", "p2", "p3", "p4", "p5", "p6", "p7", "p8", "p9"), items.map { clave(it) })
        assertTrue(items.all { it.ok })
        assertTrue(Lab.registro().contains("Revisión con IA falló"))
    }

    @Test
    fun sinClaveDeGeminiSeBuscaSinRevisor(): Unit = runBlocking {
        Lab.configurar(cuadros, gemini = "")
        nube.results = diezPosters()

        val items = Assistant.gather(ctx, Order("search", "dune", "", listOf(0))) { }

        assertEquals(10, items.size)
        assertEquals(0, nube.count("revision"))
    }

    // ------------------------------------------------------------ Asignar a los cuadros

    @Test
    fun cadaCuadroRecibeUnaImagenDistinta(): Unit = runBlocking {
        nube.results = diezPosters()
        nube.verdicts = listOf(Veredicto(true, 9, 0.4f, 0.6f), Veredicto(true, 8), Veredicto(false, 10))
        val order = Order("search", "dune", "", listOf(0, 1))
        val items = Assistant.gather(ctx, order) { }

        val pend = Assistant.autoAssign(ctx, order, items) { }

        assertEquals(setOf("izq", "der"), pend.keys)
        val left = pend["izq"]!!
        val right = pend["der"]!!
        assertEquals("p0", clave(left.item))
        assertEquals("p1", clave(right.item))
        assertTrue(left.file.exists())
        assertEquals("Se baja la imagen completa", Pair(1080, 1530), Renderer.bounds(left.file))
        assertEquals(left.file, left.item.full)
        assertEquals("Encuadre automático en el centro de interés", 0.4f, left.cx, 0.0001f)
        assertEquals(0.6f, left.cy, 0.0001f)
        assertEquals(1f, left.zoom, 0.0001f)
        assertNull(left.split)
        assertEquals("Solo se bajan las que se van a usar", 2, nube.count("descarga"))
    }

    @Test
    fun siUnaImagenNoSePuedeBajarONoEsLoQueDecianSeUsaLaSiguiente(): Unit = runBlocking {
        // El buscador dice 2000x2800, pero la web sirve una imagen diminuta.
        val liar = nube.imagen("falsa", 2000, 2800, "Dune poster HD", Img.liso(300, 420, Img.NEGRO))
        nube.results = listOf(liar) + diezPosters()
        // Y la siguiente mejor está caída.
        nube.broken.add("p0")
        val order = Order("search", "dune", "", listOf(0, 1))
        val items = Assistant.gather(ctx, order) { }
        assertEquals("falsa", clave(items[0]))

        val pend = Assistant.autoAssign(ctx, order, items) { }

        assertEquals("p1", clave(pend["izq"]!!.item))
        assertEquals("p2", clave(pend["der"]!!.item))
    }

    @Test
    fun unaWebQueNiegaLosEnlacesDirectosSeDescargaIgualYSiNoSeDiceElMotivo(): Unit = runBlocking {
        nube.results = diezPosters()
        nube.hotlinked.add("p0")
        nube.pages.add("p1")
        val items = Assistant.gather(ctx, Order("search", "dune", "", listOf(0))) { }
        val frame = cuadros.first { it.id == "izq" }

        // Protegida contra enlaces directos: al segundo intento, como si viniera de la propia web, llega.
        val first = Assistant.ensureFull(ctx, items.first { clave(it) == "p0" }, frame)
        assertNotNull("La protegida debía descargarse", first)
        assertEquals(Pair(1080, 1530), Renderer.bounds(first!!))
        assertEquals("", Assistant.lastProblem)

        // La que devuelve una página: no se puede, y se dice por qué, en pantalla y en el registro.
        val second = Assistant.ensureFull(ctx, items.first { clave(it) == "p1" }, frame)
        assertNull(second)
        assertEquals(
            "No se pudo descargar esa imagen: la web devuelve una página, no la imagen. Prueba con otra.",
            Assistant.downloadFailure(),
        )
        assertTrue(Lab.registro(), Lab.registro().contains("No se pudo descargar la imagen de 127.0.0.1: la web devuelve una página, no la imagen"))

        // Una caída dice el código que contestó la web.
        nube.broken.add("p2")
        assertNull(Assistant.ensureFull(ctx, items.first { clave(it) == "p2" }, frame))
        assertTrue(Assistant.downloadFailure(), Assistant.downloadFailure().contains("la web contesta HTTP 404"))
    }

    // ------------------------------------------------------------ Enviar

    /** Vuelve a dar de alta los tres cuadros simulados, ahora con Bluetooth, y los deja dormidos. */
    private fun dormirTodos() {
        cuadros = listOf(
            Frame("izq", izq.name, izq.address, "DA:13:09:00:00:02", 2160, 3060),
            Frame("der", der.name, der.address, "DF:E0:79:00:00:03", 2160, 3060),
            Frame("peq", peq.name, peq.address, "F4:90:F2:00:00:01", 1200, 1600),
        )
        Lab.configurar(cuadros)
        Lab.bluetooth(izq, der, peq)
        for (f in listOf(izq, der, peq)) f.dormido = true
    }

    private fun tresColores(): List<Pair<Frame, Pending>> {
        return listOf(
            pendiente(0, liso("rojo.jpg", Img.ROJO), "Rojo"),
            pendiente(1, liso("azul.jpg", Img.AZUL), "Azul"),
            pendiente(2, liso("verde.jpg", Img.VERDE), "Verde"),
        )
    }

    @Test
    fun elEnvioLlegaATodosLosCuadros(): Unit = runBlocking {
        val seen = CopyOnWriteArrayList<Set<String>>()
        val said = CopyOnWriteArrayList<String>()

        val result = Assistant.send(ctx, tresColores(), { seen.add(it) }) { said.add(it) }

        assertEquals("Enviadas 3. $enviadasTodas", result.first)
        assertEquals(setOf("izq", "der", "peq"), result.second.toSet())

        // Cada cuadro recibe su imagen, a su resolución nativa.
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
        assertEquals(Pair(2160, 3060), Img.medida(der.enPantalla()))
        assertEquals(Pair(1200, 1600), Img.medida(peq.enPantalla()))
        Img.exigir("Cuadro izquierdo", Img.ROJO, centro(izq))
        Img.exigir("Cuadro derecho", Img.AZUL, centro(der))
        Img.exigir("Cuadro pequeño", Img.VERDE, centro(peq))

        // Una sola subida por cuadro, la de "subir y mostrar"; sin órdenes de mostrar aparte.
        for (f in listOf(izq, der, peq)) {
            assertEquals("${f.name}: subidas", 1, f.uploads().size)
            assertEquals("1", f.uploads()[0].query["show_now"])
            assertTrue("${f.name}: no se usa la orden de mostrar", f.shows().isEmpty())
        }

        assertEquals(setOf("izq", "der", "peq"), seen.first())
        assertTrue(seen.last().isEmpty())
        assertTrue(said.any { it.contains("Despertando 3 cuadros") })

        // Lo enviado queda en la biblioteca, en la miniatura y en el historial de cada cuadro.
        assertEquals(setOf("Rojo", "Azul", "Verde"), Gallery.list(ctx).map { it.label }.toSet())
        for (id in listOf("izq", "der", "peq")) {
            assertTrue(Pusher.thumbFile(ctx, id).exists())
            assertEquals(1, History.list(ctx, id).size)
        }
        assertTrue(Store.load(ctx).frames.all { it.lastFile.startsWith("cv_") })
        Img.exigir("Miniatura del izquierdo", Img.ROJO, Img.color(Pusher.thumbFile(ctx, "izq").readBytes(), 0.5f, 0.5f))
    }

    @Test
    fun losCuadrosDormidosSeDespiertanYRepintanALaVez(): Unit = runBlocking {
        // Cada uno tarda lo suyo en entrar en la Wi-Fi tras el pulso, como pasa en casa.
        dormirTodos()
        izq.tardaEnDespertarMs = 200L
        der.tardaEnDespertarMs = 1600L
        peq.tardaEnDespertarMs = 900L
        val said = CopyOnWriteArrayList<String>()

        val result = Assistant.send(ctx, tresColores()) { said.add(it) }

        assertEquals("Enviadas 3. $enviadasTodas", result.first)
        val all = listOf(izq, der, peq)
        for (f in all) {
            assertEquals("${f.name}: un pulso", 1, f.pulsos.get())
            assertEquals("${f.name}: una subida", 1, f.uploads().size)
        }
        Img.exigir("Cuadro izquierdo", Img.ROJO, centro(izq))
        Img.exigir("Cuadro derecho", Img.AZUL, centro(der))
        Img.exigir("Cuadro pequeño", Img.VERDE, centro(peq))

        // Ninguna imagen sale hasta que el más lento está despierto: así empiezan a repintar juntos...
        val lastAwake = all.maxOf { it.enLaRedDesde }
        val arrivals = all.map { it.uploads()[0].at }
        assertTrue(
            "La primera imagen salió ${lastAwake - arrivals.min()} ms antes de que despertara el último cuadro",
            arrivals.min() >= lastAwake,
        )
        // ...y las tres llegan prácticamente a la vez, aunque despertaran con más de un segundo de diferencia.
        assertTrue("Diferencia entre llegadas: ${arrivals.max() - arrivals.min()} ms", arrivals.max() - arrivals.min() < 700L)
        assertTrue(all.maxOf { it.enLaRedDesde } - all.minOf { it.enLaRedDesde } > 1000L)
        assertTrue(said.any { it.contains("está listo; esperando a los demás") })
    }

    @Test
    fun conLaSincroniaDesactivadaCadaCuadroRecibeSuImagenEnCuantoDespierta(): Unit = runBlocking {
        dormirTodos()
        Store.update(ctx) { it.copy(syncRepaint = false) }
        izq.tardaEnDespertarMs = 150L
        der.tardaEnDespertarMs = 2200L

        val result = Assistant.send(ctx, tresColores().take(2)) { }

        assertEquals("Enviadas 2. $enviadasTodas", result.first)
        val gap = der.uploads()[0].at - izq.uploads()[0].at
        assertTrue("El izquierdo no espera al derecho (llegaron con $gap ms de diferencia)", gap > 1200L)
        assertTrue("Al izquierdo le llega antes de que el derecho despierte", izq.uploads()[0].at < der.enLaRedDesde)
    }

    @Test
    fun mientrasEsperaALosDemasElCuadroNoSeDuerme(): Unit = runBlocking {
        // El izquierdo se dormiría a los 1,2 s sin que nadie le hable; el derecho tarda 2,5 s en despertar.
        dormirTodos()
        izq.tardaEnDespertarMs = 100L
        izq.inactividadMs = 1200L
        der.tardaEnDespertarMs = 2500L

        val result = Assistant.send(ctx, tresColores().take(2)) { }

        assertEquals("Enviadas 2. $enviadasTodas", result.first)
        assertEquals("No hizo falta volver a despertarlo", 1, izq.pulsos.get())
        assertEquals(1, izq.uploads().size)
        assertTrue("Se le fue hablando mientras esperaba", izq.count("/deviceInfo") >= 4)
        Img.exigir("Cuadro izquierdo", Img.ROJO, centro(izq))
        Img.exigir("Cuadro derecho", Img.AZUL, centro(der))
    }

    @Test
    fun unCuadroQueNoDespiertaNoRetieneALosDemasMasDeLaCuenta(): Unit = runBlocking {
        dormirTodos()
        izq.tardaEnDespertarMs = 150L
        peq.tardaEnDespertarMs = 300L
        // El derecho recibe el pulso pero no llega a despertar.
        der.sordo = true
        val started = System.currentTimeMillis()

        val result = Assistant.send(ctx, tresColores()) { }

        assertEquals(
            "Enviadas 2; 1 no respondieron. Marco grande Der: recibió el pulso Bluetooth pero no apareció en la Wi-Fi. " +
                "Mira ⚙ → Log para el detalle.",
            result.first,
        )
        assertEquals(setOf("izq", "peq"), result.second.toSet())
        Img.exigir("Cuadro izquierdo", Img.ROJO, centro(izq))
        Img.exigir("Cuadro pequeño", Img.VERDE, centro(peq))
        assertTrue(der.uploads().isEmpty())

        // Los dos que sí despertaron salen juntos al agotarse la espera, sin aguardar a que el otro se dé por perdido.
        val arrivals = listOf(izq.uploads()[0].at, peq.uploads()[0].at)
        assertTrue("Diferencia entre llegadas: ${arrivals.max() - arrivals.min()} ms", arrivals.max() - arrivals.min() < 700L)
        val waited = arrivals.min() - izq.enLaRedDesde
        assertTrue("El izquierdo esperó $waited ms", waited in 3000L..5500L)
        assertTrue("Tardó ${System.currentTimeMillis() - started} ms en total", System.currentTimeMillis() - started < 30_000L)
        assertTrue(Lab.registro().contains("Marco grande Der: no responde"))
    }

    @Test
    fun siElBluetoothNoLlegaSeDiceQueHayQueAcercarse(): Unit = runBlocking {
        dormirTodos()
        izq.fallosDeBluetooth.set(99)
        izq.rssi = -93

        val result = Assistant.send(ctx, tresColores().take(1)) { }

        assertEquals(
            "Enviadas 0; 1 no respondieron. Marco grande Izq: no se le pudo despertar por Bluetooth " +
                "(señal muy débil, -93 dBm: acerca el móvil al cuadro). Mira ⚙ → Log para el detalle.",
            result.first,
        )
        assertTrue(izq.uploads().isEmpty())
    }

    @Test
    fun siUnCuadroEstaApagadoLosDemasRecibenSuImagen(): Unit = runBlocking {
        val off = Frame("der", "Marco grande Der", Lab.direccionMuerta(), "", 2160, 3060)
        cuadros = listOf(cuadros[0], off, cuadros[2])
        Lab.configurar(cuadros)

        val result = Assistant.send(
            ctx,
            listOf(pendiente(0, liso("rojo.jpg", Img.ROJO), "Rojo"), pendiente(1, liso("azul.jpg", Img.AZUL), "Azul")),
        ) { }

        assertEquals("Enviadas 1; 1 no respondieron. Mira ⚙ → Log para el detalle.", result.first)
        assertEquals(listOf("izq"), result.second)
        Img.exigir("Cuadro izquierdo", Img.ROJO, centro(izq))
        assertTrue(Lab.registro().contains("Marco grande Der: no responde"))
        assertEquals("Solo lo que llegó a un cuadro entra en la biblioteca", listOf("Rojo"), Gallery.list(ctx).map { it.label })
        assertEquals("", Store.load(ctx).frames[1].lastFile)
    }

    @Test
    fun losEnviosImposiblesSeCuentanComoFallidos(): Unit = runBlocking {
        assertEquals("No hay nada que enviar.", Assistant.send(ctx, emptyList()) { }.first)

        val junk = Lab.archivo("no-es-imagen.jpg", ByteArray(4000) { 4 })
        val result = Assistant.send(ctx, listOf(pendiente(0, junk, "Rota"))) { }
        assertEquals("Enviadas 0; 1 no respondieron. Mira ⚙ → Log para el detalle.", result.first)
        assertTrue(result.second.isEmpty())
        assertTrue("Al cuadro no se le manda nada", izq.uploads().isEmpty())
    }

    @Test
    fun elEncuadreElegidoEsElQueLlegaAlCuadro(): Unit = runBlocking {
        // Apaisada en tres tercios: rojo, verde y azul. En el cuadro pequeño cabe la mitad del ancho.
        val file = Lab.archivo(
            "tercios.jpg",
            Img.franjas(3000, 2000, Pair(1f / 3f, Img.ROJO), Pair(2f / 3f, Img.VERDE), Pair(1f, Img.AZUL)),
        )

        // Pegado a la izquierda: se ve del 0 al 50 % de la imagen.
        Assistant.send(ctx, listOf(pendiente(2, file, "Tercios", cx = 0f))) { }
        Img.exigir("A la izquierda, zona izquierda", Img.ROJO, Img.color(peq.enPantalla(), 0.3f, 0.5f))
        Img.exigir("A la izquierda, zona derecha", Img.VERDE, Img.color(peq.enPantalla(), 0.9f, 0.5f))

        // Centrado: del 25 al 75 %.
        Assistant.send(ctx, listOf(pendiente(2, file, "Tercios"))) { }
        Img.exigir("Centrado, borde izquierdo", Img.ROJO, Img.color(peq.enPantalla(), 0.08f, 0.5f))
        Img.exigir("Centrado, centro", Img.VERDE, Img.color(peq.enPantalla(), 0.5f, 0.5f))
        Img.exigir("Centrado, borde derecho", Img.AZUL, Img.color(peq.enPantalla(), 0.92f, 0.5f))

        // Con zoom 2 en el centro solo queda la franja verde.
        Assistant.send(ctx, listOf(pendiente(2, file, "Tercios", zoom = 2f))) { }
        Img.exigir("Con zoom, borde izquierdo", Img.VERDE, Img.color(peq.enPantalla(), 0.05f, 0.5f))
        Img.exigir("Con zoom, borde derecho", Img.VERDE, Img.color(peq.enPantalla(), 0.95f, 0.5f))

        assertEquals("La misma imagen enviada tres veces está una vez en la biblioteca", 1, Gallery.list(ctx).size)
    }

    @Test
    fun elAjusteDeImagenViajaConCadaEnvio(): Unit = runBlocking {
        val file = Lab.archivo("color.png", Img.lisoPng(900, 1200, Color.rgb(200, 100, 50)))
        val item = TrayItem(id = file.path, thumb = file, full = file, candidate = null, label = "Color")

        Assistant.send(ctx, listOf(Pair(cuadros[2], Pending(item, file, 0.5f, 0.5f, 1f, null, Look(0f, 1f, 0f))))) { }
        Img.exigir("Sin saturación llega en gris", Color.rgb(118, 118, 118), centro(peq), 8)

        Assistant.send(ctx, listOf(Pair(cuadros[2], Pending(item, file, 0.5f, 0.5f, 1f, null, Look(1f, 1f, 0f))))) { }
        Img.exigir("Sin filtro llega tal cual", Color.rgb(200, 100, 50), centro(peq), 8)
    }

    // ------------------------------------------------------------ Repartir entre dos cuadros

    @Test
    fun unaPanoramicaSeReparteEntreLosDosCuadrosGrandes(): Unit = runBlocking {
        // Panorámica: izquierda roja, una franja verde justo en el centro y derecha azul.
        val pano = nube.imagen(
            "pano", 3750, 1500, "Alpes panorama",
            Img.franjas(3750, 1500, Pair(0.45f, Img.ROJO), Pair(0.55f, Img.VERDE), Pair(1f, Img.AZUL)),
        )
        nube.results = listOf(pano)
        nube.order = "{\"mode\":\"search\",\"query\":\"alps wide panoramic landscape\",\"prompt\":\"\",\"frames\":[0,1],\"split\":true}"

        val order = Assistant.interpret(ctx, "reparte una panorámica de los Alpes entre los dos cuadros grandes")
        assertTrue(order.split)
        val items = Assistant.gather(ctx, order) { }
        assertEquals("Para repartir se buscan imágenes apaisadas", "isz:l,iar:w", nube.hits.first { it.note == "serper" }.json!!.optString("tbs"))
        val pend = Assistant.autoAssign(ctx, order, items) { }
        assertEquals(setOf("izq", "der"), pend.keys)
        assertNotNull(pend["izq"]!!.split)
        assertEquals(pend["izq"]!!.split, pend["der"]!!.split)

        // Como una ventana: lo que cae en el hueco de la pared (la franja verde) no se ve.
        var result = Assistant.send(ctx, listOf(Pair(cuadros[0], pend["izq"]!!), Pair(cuadros[1], pend["der"]!!))) { }
        assertEquals("Enviadas 2. $enviadasTodas", result.first)
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
        Img.exigir("Ventana: izquierdo, borde exterior", Img.ROJO, Img.color(izq.enPantalla(), 0.05f, 0.5f))
        Img.exigir("Ventana: izquierdo, borde interior", Img.ROJO, Img.color(izq.enPantalla(), 0.95f, 0.5f))
        Img.exigir("Ventana: derecho, borde interior", Img.AZUL, Img.color(der.enPantalla(), 0.05f, 0.5f))
        Img.exigir("Ventana: derecho, borde exterior", Img.AZUL, Img.color(der.enPantalla(), 0.95f, 0.5f))

        // Como dos mitades seguidas: la franja central se reparte entre los dos bordes interiores.
        val halves = Assistant.splitPendings(Store.load(ctx), pend["izq"]!!.item, pend["izq"]!!.file, cuadros[0], cuadros[1], false)
        assertNotNull(halves)
        result = Assistant.send(ctx, listOf(Pair(cuadros[0], halves!!["izq"]!!), Pair(cuadros[1], halves["der"]!!))) { }
        assertEquals("Enviadas 2. $enviadasTodas", result.first)
        Img.exigir("Mitades: izquierdo, zona exterior", Img.ROJO, Img.color(izq.enPantalla(), 0.3f, 0.5f))
        Img.exigir("Mitades: izquierdo, borde interior", Img.VERDE, Img.color(izq.enPantalla(), 0.93f, 0.5f))
        Img.exigir("Mitades: derecho, borde interior", Img.VERDE, Img.color(der.enPantalla(), 0.07f, 0.5f))
        Img.exigir("Mitades: derecho, zona exterior", Img.AZUL, Img.color(der.enPantalla(), 0.7f, 0.5f))

        assertEquals("Una imagen repartida entre dos cuadros cuenta una vez en la biblioteca", 1, Gallery.list(ctx).size)
    }

    // ------------------------------------------------------------ Generar con IA

    @Test
    fun generarCreaUnaImagenPorCuadroYLaGuardaEnLaBiblioteca(): Unit = runBlocking {
        nube.generated = Img.liso(1536, 2048, Img.MAGENTA)
        nube.order = "{\"mode\":\"generate\",\"query\":\"\",\"prompt\":\"A snowy forest, vertical poster\",\"frames\":[0,1],\"split\":false}"

        val order = Assistant.interpret(ctx, "genera un bosque nevado para los dos grandes")
        assertEquals("generate", order.mode)
        val items = Assistant.gather(ctx, order) { }

        assertEquals(2, items.size)
        assertEquals(2, nube.count("imagen"))
        val call = nube.last("imagen")
        assertEquals("gemini-3.1-flash-image", call.query["model"])
        assertTrue((call.query["text"] ?: "").contains("A snowy forest, vertical poster"))
        val imageConfig = call.json!!.getJSONObject("generationConfig").getJSONObject("imageConfig")
        assertEquals("Se pide en vertical", "3:4", imageConfig.getString("aspectRatio"))
        for (item in items) {
            assertEquals("IA · A snowy forest, vertical poster", item.label)
            assertTrue("Lo generado cuesta dinero: se guarda siempre", Gallery.contains(ctx, item.full!!))
        }
        assertEquals(2, Gallery.list(ctx).size)
        assertEquals(0, nube.count("gratuito"))

        val pend = Assistant.autoAssign(ctx, order, items) { }
        assertEquals(setOf("izq", "der"), pend.keys)
        assertNotEquals(pend["izq"]!!.file, pend["der"]!!.file)

        val result = Assistant.send(ctx, cuadros.mapNotNull { f -> pend[f.id]?.let { Pair(f, it) } }) { }
        assertEquals("Enviadas 2. $enviadasTodas", result.first)
        Img.exigir("Cuadro izquierdo", Img.MAGENTA, centro(izq))
        assertEquals("Al enviarlas no se duplican en la biblioteca", 2, Gallery.list(ctx).size)
    }

    @Test
    fun conVariantesSeGeneranVariasParaElegir(): Unit = runBlocking {
        Lab.configurar(cuadros, variants = 3)
        nube.generated = Img.liso(900, 1200, Img.CIAN)

        val items = Assistant.gather(ctx, Order("generate", "", "a lighthouse", listOf(2))) { }

        assertEquals(3, items.size)
        assertEquals(3, nube.count("imagen"))
        assertEquals(3, items.map { it.id }.toSet().size)
    }

    @Test
    fun siElModeloNoAdmiteElTamanoPedidoSeReintentaSinEl(): Unit = runBlocking {
        nube.generated = Img.liso(900, 1200, Img.CIAN)
        nube.rejectImageSize = true

        val items = Assistant.gather(ctx, Order("generate", "", "a lighthouse", listOf(0))) { }

        assertEquals(1, items.size)
        assertEquals(2, nube.count("imagen"))
        val retry = nube.last("imagen").json!!.getJSONObject("generationConfig").getJSONObject("imageConfig")
        assertFalse(retry.has("imageSize"))
        assertEquals("3:4", retry.getString("aspectRatio"))
    }

    @Test
    fun sinCuotaDeImagenSeUsaElGeneradorGratuito(): Unit = runBlocking {
        nube.imageStatus = 429
        nube.free = Img.liso(1080, 1530, Img.CIAN)

        val items = Assistant.gather(ctx, Order("generate", "", "a cat", listOf(0, 1))) { }

        assertEquals(2, items.size)
        assertEquals("Al modelo de pago solo se le pregunta una vez", 1, nube.count("imagen"))
        assertEquals(2, nube.count("gratuito"))
        assertTrue(items.all { it.label == "IA gratuita · a cat" })
        val call = nube.last("gratuito")
        assertEquals("1080", call.query["width"])
        assertEquals("1530", call.query["height"])
        assertTrue(Lab.registro().contains("se usa el generador gratuito"))
        Img.exigir("Imagen del generador gratuito", Img.CIAN, Img.color(items[0].full!!.readBytes(), 0.5f, 0.5f))
    }

    @Test
    fun sinClaveDeGeminiSeGeneraConElGratuito(): Unit = runBlocking {
        Lab.configurar(cuadros, gemini = "")
        nube.free = Img.liso(1500, 2000, Img.AMARILLO)

        val items = Assistant.gather(ctx, Order("generate", "", "a cat", listOf(2))) { }

        assertEquals(1, items.size)
        assertEquals(0, nube.count("imagen"))
        assertEquals("600", nube.last("gratuito").query["width"])
        assertEquals("800", nube.last("gratuito").query["height"])
    }

    @Test
    fun losFallosAlGenerarSeExplicanYNoDejanBasura(): Unit = runBlocking {
        val genera = Order("generate", "", "a cat", listOf(0))

        nube.imageStatus = 500
        assertTrue(fallo { Assistant.gather(ctx, genera) { } }.startsWith("Gemini 500"))

        // Sin cuota y con el gratuito caído.
        nube.imageStatus = 429
        assertEquals("Pollinations 503", fallo { Assistant.gather(ctx, genera) { } })

        // El modelo devuelve algo que no es una imagen.
        nube.imageStatus = 200
        nube.generated = ByteArray(6000) { 1 }
        assertEquals("La imagen generada no es válida", fallo { Assistant.gather(ctx, genera) { } })

        assertTrue("Nada de eso llega a la biblioteca", Gallery.list(ctx).isEmpty())
    }

    // ------------------------------------------------------------ Escenas y programación

    @Test
    fun unaEscenaGuardadaSeAplicaDeGolpe(): Unit = runBlocking {
        val entries = listOf(
            SceneEntry("izq", liso("rojo.jpg", Img.ROJO), 0.5f, 0.5f, 1f),
            SceneEntry("der", liso("azul.jpg", Img.AZUL), 0.5f, 0.5f, 1f),
            SceneEntry("cuadro-que-ya-no-existe", liso("verde.jpg", Img.VERDE), 0.5f, 0.5f, 1f),
        )
        Scenes.save(ctx, "Navidad", entries)

        val scene = Scenes.match(ctx, "pon la escena navidad")
        assertNotNull(scene)
        val list = Assistant.scenePendings(Store.load(ctx), scene!!)
        assertEquals(listOf("izq", "der"), list.map { it.first.id })
        val result = Assistant.send(ctx, list) { }

        assertEquals("Enviadas 2. $enviadasTodas", result.first)
        Img.exigir("Cuadro izquierdo", Img.ROJO, centro(izq))
        Img.exigir("Cuadro derecho", Img.AZUL, centro(der))
        assertTrue("El pequeño no forma parte de la escena", peq.hits.isEmpty())
        assertTrue("Las imágenes de una escena no se duplican en la biblioteca", Gallery.list(ctx).isEmpty())
    }

    @Test
    fun laEscenaProgramadaSeAplicaASuHoraYUnaSolaVezAlDia(): Unit = runBlocking {
        evitarMedianoche()
        Scenes.save(ctx, "Mañanas", listOf(SceneEntry("izq", liso("rojo.jpg", Img.ROJO), 0.5f, 0.5f, 1f), SceneEntry("der", liso("azul.jpg", Img.AZUL), 0.5f, 0.5f, 1f)))
        val scene = Scenes.list(ctx)[0]
        val t = ahora()
        Schedules.set(ctx, Schedule(scene.id, t.first, t.second, "all"))

        Scheduler.runDue(ctx)

        assertEquals(1, izq.uploads().size)
        assertEquals(1, der.uploads().size)
        Img.exigir("Cuadro izquierdo", Img.ROJO, centro(izq))
        Img.exigir("Cuadro derecho", Img.AZUL, centro(der))
        assertEquals(hoy(), Schedules.load(ctx)[0].lastRun)
        assertTrue(Schedules.lastChecked(ctx) > 0L)
        assertTrue(Lab.registro().contains("Programación «Mañanas»: Enviadas 2"))

        // Otra pasada el mismo día no la repite.
        Scheduler.runDue(ctx)
        assertEquals(1, izq.uploads().size)
        assertEquals(1, der.uploads().size)
    }

    @Test
    fun laProgramacionRespetaLaHoraYLosDias(): Unit = runBlocking {
        evitarMedianoche()
        Scenes.save(ctx, "Tardes", listOf(SceneEntry("izq", liso("rojo.jpg", Img.ROJO), 0.5f, 0.5f, 1f)))
        val scene = Scenes.list(ctx)[0]

        // Todavía no es la hora.
        var t = ahora(5)
        Schedules.set(ctx, Schedule(scene.id, t.first, t.second, "all"))
        Scheduler.runDue(ctx)
        assertEquals("Antes de la hora no se aplica", 0, izq.uploads().size)

        // Ya pasó el margen de tres horas.
        t = ahora(-185)
        Schedules.set(ctx, Schedule(scene.id, t.first, t.second, "all"))
        Scheduler.runDue(ctx)
        assertEquals("Pasado el margen no se aplica", 0, izq.uploads().size)

        // Es la hora, pero no el día.
        val dow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        val weekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
        t = ahora()
        Schedules.set(ctx, Schedule(scene.id, t.first, t.second, if (weekend) "weekdays" else "weekend"))
        Scheduler.runDue(ctx)
        assertEquals("El día que no toca no se aplica", 0, izq.uploads().size)
        assertEquals("", Schedules.load(ctx)[0].lastRun)

        // La hora y el día.
        Schedules.set(ctx, Schedule(scene.id, t.first, t.second, if (weekend) "weekend" else "weekdays"))
        Scheduler.runDue(ctx)
        assertEquals(1, izq.uploads().size)
        assertEquals(hoy(), Schedules.load(ctx)[0].lastRun)

        // Con margen: una hora tarde (el móvil no estaba en casa) todavía se aplica.
        if (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) >= 2) {
            t = ahora(-60)
            Schedules.set(ctx, Schedule(scene.id, t.first, t.second, "all"))
            Scheduler.runDue(ctx)
            assertEquals("Dentro del margen se recupera", 2, izq.uploads().size)
        }
    }

    @Test
    fun siNingunCuadroRespondeLaEscenaProgramadaSeReintenta(): Unit = runBlocking {
        evitarMedianoche()
        Lab.configurar(listOf(Frame("izq", "Marco grande Izq", Lab.direccionMuerta(), "", 2160, 3060)))
        Scenes.save(ctx, "Noches", listOf(SceneEntry("izq", liso("rojo.jpg", Img.ROJO), 0.5f, 0.5f, 1f)))
        val scene = Scenes.list(ctx)[0]
        val t = ahora()
        Schedules.set(ctx, Schedule(scene.id, t.first, t.second, "all"))

        Scheduler.runDue(ctx)
        assertEquals("Si no llegó a ningún cuadro no se da por hecha", "", Schedules.load(ctx)[0].lastRun)

        // El cuadro vuelve a estar en la red: la siguiente pasada sí la aplica.
        Lab.configurar(listOf(cuadros[0]))
        Scheduler.runDue(ctx)
        assertEquals(1, izq.uploads().size)
        assertEquals(hoy(), Schedules.load(ctx)[0].lastRun)
    }

    // ------------------------------------------------------------ Rotación de fotos

    @Test
    fun lasFotosElegidasSeConviertenEnUnaRotacion(): Unit = runBlocking {
        // Apaisada con lo importante (rojo) en el cuarto izquierdo.
        val photo1 = Lab.archivo("f1.jpg", Img.franjas(1600, 1200, Pair(0.25f, Img.ROJO), Pair(1f, Img.AZUL)))
        val photo2 = Lab.archivo("f2.jpg", Img.liso(1200, 1600, Img.VERDE))
        val photo3 = Lab.archivo("f3.jpg", Img.liso(1500, 2000, Img.AMARILLO))
        // El encuadre con IA localiza lo importante de la primera foto a la izquierda.
        nube.verdicts = listOf(Veredicto(true, 5, 0.1f, 0.5f))

        val text = Assistant.createRotation(ctx, listOf(photo1, photo2, photo3), setOf("izq", "peq"), 2f, true) { }

        assertEquals(
            "Rotación en marcha en Marco grande Izq, Cuadro pequeño 1: 3 fotos, cambio cada 2 h. La hace el propio cuadro.",
            text,
        )
        for (f in listOf(izq, peq)) {
            assertEquals("${f.name}: modo rotación", 1, f.playType)
            assertEquals("rotacion", f.playGallery)
            assertEquals(7200, f.playSeconds)
            assertEquals(3, f.uploads().size)
            assertTrue(f.uploads().all { it.query["gallery"] == "rotacion" && it.query["show_now"] == "0" })
            assertEquals(setOf("r_000.jpg", "r_001.jpg", "r_002.jpg"), f.uploads().map { it.query["filename"] }.toSet())
            val first = f.files["/gallerys/rotacion/r_000.jpg"]
            assertNotNull(first)
            assertEquals("${f.name}: cada foto a la resolución del cuadro", Pair(f.width, f.height), Img.medida(first!!))
            Img.exigir("${f.name}: encuadre con IA hacia lo importante", Img.ROJO, Img.color(first, 0.2f, 0.5f))
            Img.exigir("${f.name}: segunda foto", Img.VERDE, Img.color(f.files["/gallerys/rotacion/r_001.jpg"]!!, 0.5f, 0.5f))
        }
        assertTrue("El cuadro que no se eligió no recibe nada", der.hits.isEmpty())
        assertEquals("Una sola consulta de encuadre para las tres fotos", "revision:3", nube.last("revision").note)
        assertTrue((nube.last("revision").query["text"] ?: "").contains("fotografías personales"))
    }

    @Test
    fun sinEncuadreConIALasFotosVanCentradasYElIntervaloMinimoSonCincoMinutos(): Unit = runBlocking {
        val photo = Lab.archivo("f1.jpg", Img.franjas(1600, 1200, Pair(0.25f, Img.ROJO), Pair(1f, Img.AZUL)))

        val text = Assistant.createRotation(ctx, listOf(photo), setOf("peq"), 0.01f, false) { }

        assertEquals(0, nube.count("revision"))
        Img.exigir("Centrada: lo de la izquierda queda fuera", Img.AZUL, Img.color(peq.files["/gallerys/rotacion/r_000.jpg"]!!, 0.2f, 0.5f))
        assertEquals(300, peq.playSeconds)
        assertTrue("Se informa del intervalo real: $text", text.contains("cambio cada 5 min"))
    }

    @Test
    fun laRotacionDespiertaATodosAntesDeSubirNada(): Unit = runBlocking {
        dormirTodos()
        izq.tardaEnDespertarMs = 150L
        peq.tardaEnDespertarMs = 1800L
        val photos = listOf(liso("f1.jpg", Img.ROJO), liso("f2.jpg", Img.VERDE))

        val text = Assistant.createRotation(ctx, photos, setOf("izq", "peq"), 1f, false) { }

        assertEquals(
            "Rotación en marcha en Marco grande Izq, Cuadro pequeño 1: 2 fotos, cambio cada 1 h. La hace el propio cuadro.",
            text,
        )
        for (f in listOf(izq, peq)) {
            assertEquals("${f.name}: un pulso", 1, f.pulsos.get())
            assertEquals("${f.name}: modo rotación", 1, f.playType)
            assertEquals(2, f.uploads().size)
        }
        // El izquierdo despertó mucho antes, pero no recibe fotos hasta que el pequeño también está despierto:
        // así el Bluetooth no tiene que competir con las subidas por la Wi-Fi.
        val firstUpload = izq.uploads().minOf { it.at }
        assertTrue("La primera subida salió ${peq.enLaRedDesde - firstUpload} ms antes de despertar el otro cuadro", firstUpload >= peq.enLaRedDesde)
        assertEquals("El cuadro que no se eligió sigue dormido", 0, der.intentosDeBluetooth.get())
    }

    @Test
    fun siUnCuadroNoDespiertaLaRotacionSeCreaEnLosDemasYSeAvisa(): Unit = runBlocking {
        dormirTodos()
        izq.tardaEnDespertarMs = 150L
        der.fallosDeBluetooth.set(99)
        val photos = listOf(liso("f1.jpg", Img.ROJO), liso("f2.jpg", Img.VERDE))

        val text = Assistant.createRotation(ctx, photos, setOf("izq", "der"), 1f, false) { }

        assertEquals(
            "Rotación en marcha en Marco grande Izq: 2 fotos, cambio cada 1 h. La hace el propio cuadro. " +
                "No se pudo en Marco grande Der: mira ⚙ → Log.",
            text,
        )
        assertEquals(1, izq.playType)
        assertEquals("No hizo falta volver a despertarlo tras la espera", 1, izq.pulsos.get())
        assertTrue(der.uploads().isEmpty())
        assertTrue(Lab.registro().contains("Marco grande Der: no responde; no se pudo crear la rotación"))
    }

    @Test
    fun laRotacionAvisaSiNoSePuedeCrear(): Unit = runBlocking {
        val photo = liso("f1.jpg", Img.ROJO)
        assertEquals("Elige al menos una foto y un cuadro", fallo { Assistant.createRotation(ctx, emptyList(), setOf("izq"), 1f, false) { } })
        assertEquals("Elige al menos una foto y un cuadro", fallo { Assistant.createRotation(ctx, listOf(photo), emptySet(), 1f, false) { } })

        Lab.configurar(listOf(Frame("izq", "Marco grande Izq", Lab.direccionMuerta(), "", 2160, 3060)))
        assertEquals(
            "Ningún cuadro aceptó la rotación. Mira ⚙ → Log.",
            fallo { Assistant.createRotation(ctx, listOf(photo), setOf("izq"), 1f, false) { } },
        )
    }

    // ------------------------------------------------------------ Imágenes de los propios cuadros

    @Test
    fun seRecuperanLasImagenesQueYaTienenLosCuadros(): Unit = runBlocking {
        val beach = Img.liso(1200, 1600, Img.CIAN)
        izq.guardar("default", "playa.jpg", beach, 300L)
        izq.guardar("viajes", "monte.jpg", Img.liso(1200, 1600, Img.VERDE), 200L)
        // Lo que envió esta misma app no se repite, y lo que no es una imagen se salta.
        izq.guardar("default", "cv_1700000000_izq.jpg", Img.liso(1200, 1600, Img.ROJO), 400L)
        izq.guardar("default", "rota.jpg", ByteArray(3000) { 9 }, 100L)
        peq.guardar("default", "retrato.jpg", Img.liso(1200, 1600, Img.MAGENTA), 50L)

        val loaded = Assistant.loadFromFrames(ctx) { }
        val items = loaded.items
        assertTrue("Todos los cuadros respondieron", loaded.missing.isEmpty())

        assertEquals(
            listOf("Marco grande Izq · playa.jpg", "Marco grande Izq · monte.jpg", "Cuadro pequeño 1 · retrato.jpg"),
            items.map { it.label },
        )
        val first = items[0].full
        assertNotNull(first)
        assertArrayEquals(beach, first!!.readBytes())
        assertTrue("Se guardan para siempre, no en la caché", first.path.contains("/en-cuadros/"))
        // Lo que no se pudo traer queda dicho en el registro, con el motivo.
        assertTrue(Lab.registro(), Lab.registro().contains("Marco grande Izq: 2 nuevas, 0 ya traídas, 1 puestas por esta app (no se traen); sin traer: rota.jpg (no es una imagen legible"))

        // Una imagen de un cuadro se puede poner en otro, sin ensuciar la biblioteca.
        val result = Assistant.send(ctx, listOf(Pair(cuadros[1], Pending(items[0], first, 0.5f, 0.5f, 1f)))) { }
        assertEquals("Enviadas 1. $enviadasTodas", result.first)
        Img.exigir("Cuadro derecho", Img.CIAN, centro(der))
        assertTrue(Gallery.list(ctx).isEmpty())

        // La segunda vez no se vuelven a descargar.
        val downloads = izq.count("/gallerys/default/playa.jpg")
        assertEquals(3, Assistant.loadFromFrames(ctx) { }.items.size)
        assertEquals(downloads, izq.count("/gallerys/default/playa.jpg"))
        assertTrue(Lab.registro().contains("Marco grande Izq: 0 nuevas, 2 ya traídas"))

        // Al abrir la app están sin despertar a nadie.
        val hitsBefore = izq.hits.size
        assertEquals(items.map { it.label }, Assistant.storedFrameImages(ctx).map { it.label })
        assertEquals(hitsBefore, izq.hits.size)

        // Lo que el cuadro ya no tiene se olvida; lo nuevo se añade; un cuadro que no responde conserva lo suyo.
        izq.files.remove("/gallerys/viajes/monte.jpg")
        izq.guardar("default", "nueva.jpg", Img.liso(1200, 1600, Img.AMARILLO), 500L)
        peq.dormido = true
        val again = Assistant.loadFromFrames(ctx) { }
        assertEquals(listOf("Cuadro pequeño 1"), again.missing)
        assertEquals(
            listOf("Marco grande Izq · nueva.jpg", "Marco grande Izq · playa.jpg", "Cuadro pequeño 1 · retrato.jpg"),
            again.items.map { it.label },
        )
    }

    @Test
    fun seTraenTodasLasImagenesDeUnaGaleriaGrandePorPaginas(): Unit = runBlocking {
        val image = Img.liso(1200, 1600, Img.CIAN)
        for (i in 0 until 75) izq.guardar("default", "obra_${100 + i}.jpg", image, i.toLong())
        val loaded = Assistant.loadFromFrames(ctx) { }
        assertEquals(75, loaded.items.count { it.label.startsWith("Marco grande Izq") })
        assertTrue(Lab.registro().contains("Marco grande Izq: 75 imágenes guardadas en el cuadro (default: 75)"))
    }

    @Test
    fun alLeerLosCuadrosSeAvisaDeLosQueNoResponden(): Unit = runBlocking {
        dormirTodos()
        izq.tardaEnDespertarMs = 200L
        izq.guardar("default", "playa.jpg", Img.liso(1200, 1600, Img.CIAN), 300L)
        der.fallosDeBluetooth.set(99)
        peq.sordo = true
        val started = System.currentTimeMillis()

        val loaded = Assistant.loadFromFrames(ctx) { }

        assertEquals(listOf("Marco grande Izq · playa.jpg"), loaded.items.map { it.label })
        assertEquals(setOf("Marco grande Der", "Cuadro pequeño 1"), loaded.missing.toSet())
        // Al izquierdo no se le empieza a leer hasta haber terminado de intentarlo con los otros dos.
        val listing = izq.hits.first { it.path == "/gallery/list" }.at
        assertTrue("Empezó a leer a los ${listing - izq.enLaRedDesde} ms de despertar", listing - izq.enLaRedDesde >= 2000L)
        assertEquals("Mientras esperaba no se durmió", 1, izq.pulsos.get())
        assertTrue("Tardó ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 30_000L)
        val log = Lab.registro()
        assertTrue(log.contains("Marco grande Der: no responde; no se pueden leer sus imágenes"))
        assertTrue(log.contains("Cuadro pequeño 1: no responde; no se pueden leer sus imágenes"))
    }

    // ------------------------------------------------------------ Mejorar con IA e importar

    @Test
    fun mejorarConIASustituyeLaImagenPorUnaDeMasResolucion(): Unit = runBlocking {
        val small = Lab.archivo("pequena.jpg", Img.liso(600, 850, Img.AMARILLO))
        val before = pendiente(0, small, "Póster pequeño", cx = 0.4f, cy = 0.6f, zoom = 1.5f).second
        nube.generated = Img.liso(2400, 3400, Img.AMARILLO)

        val after = Assistant.upscale(ctx, before)

        assertEquals(Pair(2400, 3400), Renderer.bounds(after.file))
        assertEquals("Mejorada · Póster pequeño", after.item.label)
        assertTrue(Gallery.contains(ctx, after.file))
        assertEquals("El encuadre elegido se conserva", 0.4f, after.cx, 0.0001f)
        assertEquals(0.6f, after.cy, 0.0001f)
        assertEquals(1.5f, after.zoom, 0.0001f)
        val call = nube.hits.first { it.note == "mejora" }
        assertEquals("gemini-3.1-flash-image", call.query["model"])
        assertEquals("4K", call.json!!.getJSONObject("generationConfig").getJSONObject("imageConfig").getString("imageSize"))
        assertTrue(Lab.registro().contains("Mejora con IA: 600x850 → 2400x3400"))

        // Si el modelo no devuelve más resolución se avisa y no se guarda nada.
        nube.generated = Img.liso(600, 850, Img.AMARILLO)
        assertTrue(fallo { Assistant.upscale(ctx, before) }.startsWith("El modelo no devolvió más resolución"))
        assertEquals(1, Gallery.list(ctx).size)

        Lab.configurar(cuadros, gemini = "")
        assertEquals("Para mejorar la resolución hace falta la clave de Gemini", fallo { Assistant.upscale(ctx, before) })
    }

    @Test
    fun lasFotosImportadasEntranEnLaBiblioteca(): Unit = runBlocking {
        val good = Lab.archivo("foto.jpg", Img.liso(800, 1000, Img.VERDE))
        val notImage = Lab.archivo("documento.pdf", ByteArray(4000) { 5 })
        val missing = File(ctx.cacheDir, "no-existe.jpg")

        val files = Assistant.importUris(ctx, listOf(Uri.fromFile(good), Uri.fromFile(notImage), Uri.fromFile(missing)))

        assertEquals(1, files.size)
        assertEquals(listOf("Foto importada"), Gallery.list(ctx).map { it.label })
        Img.exigir("Foto importada", Img.VERDE, Img.color(files[0].readBytes(), 0.5f, 0.5f))
        assertTrue(Lab.registro().contains("No se pudo importar una foto"))
    }

    // ------------------------------------------------------------ Clave de Gemini y actualización

    @Test
    fun comprobarLaClaveCorrigeLosModelosQueYaNoExisten() {
        nube.models = listOf(
            "gemini-3.5-flash", "gemini-3.5-flash-lite", "gemini-3.5-pro", "gemini-3.1-flash-image",
            "gemini-embedding-001", "gemini-2.5-flash-preview-tts",
        )
        var check = Gemini.checkModels(Store.load(ctx))
        assertEquals("gemini-3.5-flash", check.textModel)
        assertEquals("gemini-3.1-flash-image", check.imageModel)
        assertEquals("Clave válida (6 modelos). Texto: gemini-3.5-flash · Imagen: gemini-3.1-flash-image.", check.message)
        assertEquals("clave-gemini", nube.last("modelos").query["key"])

        // Los modelos configurados ya no existen: se eligen de entre los que la clave admite.
        val stale = Store.load(ctx).copy(textModel = "gemini-1.0-pro", imageModel = "gemini-1.0-image")
        check = Gemini.checkModels(stale)
        assertEquals("gemini-3.5-flash-lite", check.textModel)
        assertEquals("gemini-3.1-flash-image", check.imageModel)

        // Una clave sin modelos de imagen: se avisa.
        nube.models = listOf("gemini-3.5-flash")
        check = Gemini.checkModels(stale)
        assertEquals("gemini-3.5-flash", check.textModel)
        assertTrue(check.message.endsWith("Esta clave no ofrece ningún modelo de imagen."))

        // Una clave rechazada.
        nube.modelsStatus = 403
        try {
            Gemini.checkModels(stale)
            fail("Una clave rechazada debe dar error")
        } catch (e: ApiException) {
            assertEquals(403, e.code)
        }
    }

    @Test
    fun soloSeOfreceActualizarSiHayUnaCompilacionMasNueva(): Unit = runBlocking {
        val installed = SelfUpdate.installedBuild(ctx).toInt()

        nube.release = installed + 5
        val info = SelfUpdate.check(ctx)
        assertNotNull(info)
        assertEquals(installed + 5, info!!.build)
        assertEquals(nube.base + "/cuadros-vivos.apk", info.url)

        nube.release = installed
        assertNull("La misma compilación no es una actualización", SelfUpdate.check(ctx))
        nube.release = installed - 1
        assertNull(SelfUpdate.check(ctx))
        nube.release = 0
        assertNull("Sin publicación", SelfUpdate.check(ctx))
        SelfUpdate.releaseUrl = Lab.NADIE + "/release"
        assertNull("Sin red", SelfUpdate.check(ctx))
    }

    // ------------------------------------------------------------ De principio a fin

    @Test
    fun deLaPeticionALosCuadrosDePrincipioAFin(): Unit = runBlocking {
        // «Quiero que pongas un cuadro de ISS Vanguard en cada cuadro».
        nube.results = diezPosters()
        nube.verdicts = listOf(Veredicto(true, 9), Veredicto(true, 8), Veredicto(true, 7))
        nube.order = "{\"mode\":\"search\",\"query\":\"ISS Vanguard key art\",\"prompt\":\"\",\"frames\":[0,1,2],\"split\":false}"

        val order = Assistant.interpret(ctx, "quiero que pongas un cuadro de ISS Vanguard en cada cuadro")
        val items = Assistant.gather(ctx, order) { }
        val pend = Assistant.autoAssign(ctx, order, items) { }
        val result = Assistant.send(ctx, cuadros.mapNotNull { f -> pend[f.id]?.let { Pair(f, it) } }) { }

        assertEquals("ISS Vanguard key art", nube.last("serper").json!!.getString("q"))
        assertEquals("Enviadas 3. $enviadasTodas", result.first)
        // Tres imágenes distintas, la mejor en el primer cuadro.
        Img.exigir("Cuadro izquierdo", colores[0], centro(izq))
        Img.exigir("Cuadro derecho", colores[1], centro(der))
        Img.exigir("Cuadro pequeño", colores[2], centro(peq))
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
        assertEquals(Pair(2160, 3060), Img.medida(der.enPantalla()))
        assertEquals(Pair(1200, 1600), Img.medida(peq.enPantalla()))
        assertEquals(
            setOf("1080x1530 · Dune poster 0", "1080x1530 · Dune poster 1", "1080x1530 · Dune poster 2"),
            Gallery.list(ctx).map { it.label }.toSet(),
        )
    }
}
