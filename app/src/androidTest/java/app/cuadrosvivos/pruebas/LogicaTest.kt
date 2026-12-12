package app.cuadrosvivos.pruebas

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.ai.Candidate
import app.cuadrosvivos.ai.Gemini
import app.cuadrosvivos.ai.ImageSearch
import app.cuadrosvivos.ai.TrayItem
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Schedule
import app.cuadrosvivos.engine.Look
import app.cuadrosvivos.engine.Renderer
import app.cuadrosvivos.frame.BleWaker
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Cálculos y reglas de la app que no necesitan ni cuadros ni red. */
@RunWith(AndroidJUnit4::class)
class LogicaTest {
    private val izq = Frame("izq", "Marco grande Izq", "10.0.0.1", "", 2160, 3060)
    private val der = Frame("der", "Marco grande Der", "10.0.0.2", "", 2160, 3060)
    private val peq = Frame("peq", "Cuadro pequeño 1", "10.0.0.3", "", 1200, 1600)
    private val cfg = Config(frames = listOf(peq, izq, der))
    private val grande = 2160f / 3060f

    @Before
    fun limpiar() {
        Lab.reset()
    }

    // ------------------------------------------------------------ Encuadre

    @Test
    fun laZonaVisibleDependeDeLaProporcionYDelZoom() {
        // Imagen apaisada en un cuadro vertical: se ve toda la altura y solo una franja del ancho.
        var r = Renderer.regionFraction(4000, 2000, 0.5f, 1f)
        assertEquals(0.25f, r.first, 0.0001f)
        assertEquals(1f, r.second, 0.0001f)
        // Imagen más estrecha que el cuadro: se ve todo el ancho y parte de la altura.
        r = Renderer.regionFraction(1000, 4000, 0.5f, 1f)
        assertEquals(1f, r.first, 0.0001f)
        assertEquals(0.5f, r.second, 0.0001f)
        // Misma proporción: se ve entera.
        r = Renderer.regionFraction(2160, 3060, grande, 1f)
        assertEquals(1f, r.first, 0.0001f)
        assertEquals(1f, r.second, 0.0001f)
        // El zoom reduce la zona en la misma medida; por debajo de 1 no hay zoom.
        r = Renderer.regionFraction(4000, 2000, 0.5f, 2f)
        assertEquals(0.125f, r.first, 0.0001f)
        assertEquals(0.5f, r.second, 0.0001f)
        r = Renderer.regionFraction(4000, 2000, 0.5f, 0.3f)
        assertEquals(0.25f, r.first, 0.0001f)
        assertEquals(1f, r.second, 0.0001f)
    }

    @Test
    fun elRecorteSeCentraDondeSePideSinSalirseDeLaImagen() {
        var c = Renderer.cropRect(4000, 2000, 0.5f, 0.5f, 0.5f, 1f)
        assertEquals(1500f, c.left, 0.5f)
        assertEquals(2500f, c.right, 0.5f)
        assertEquals(0f, c.top, 0.5f)
        assertEquals(2000f, c.bottom, 0.5f)
        assertEquals("El recorte debe tener la proporción del cuadro", 0.5f, c.width() / c.height(), 0.001f)

        // Pedido en el borde izquierdo: se pega al borde, no se sale.
        c = Renderer.cropRect(4000, 2000, 0.5f, 0f, 0.5f, 1f)
        assertEquals(0f, c.left, 0.5f)
        assertEquals(1000f, c.right, 0.5f)
        // Y en el derecho.
        c = Renderer.cropRect(4000, 2000, 0.5f, 1f, 0.5f, 1f)
        assertEquals(3000f, c.left, 0.5f)
        assertEquals(4000f, c.right, 0.5f)

        // Con zoom 2 se ve la mitad en cada dirección, centrado donde se pide.
        c = Renderer.cropRect(4000, 2000, 0.5f, 0.5f, 0.5f, 2f)
        assertEquals(1750f, c.left, 0.5f)
        assertEquals(2250f, c.right, 0.5f)
        assertEquals(500f, c.top, 0.5f)
        assertEquals(1500f, c.bottom, 0.5f)

        // Arriba del todo con zoom: tampoco se sale.
        c = Renderer.cropRect(4000, 2000, 0.5f, 0.5f, 0f, 2f)
        assertEquals(0f, c.top, 0.5f)
        assertEquals(1000f, c.bottom, 0.5f)
    }

    // ------------------------------------------------------------ Ajuste de imagen

    @Test
    fun elAjusteNeutroNoCambiaLosColores() {
        val identity = floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
        assertArrayEquals(identity, Look(1f, 1f, 0f).matrix(), 0.0001f)
    }

    @Test
    fun saturacionContrasteYBrilloSeTraducenALaMatrizDeColor() {
        // Por defecto: un 10 % más de saturación y de contraste, como pidió el usuario.
        val base = Look()
        assertEquals(1.1f, base.saturation, 0.0001f)
        assertEquals(1.1f, base.contrast, 0.0001f)
        assertEquals(0f, base.brightness, 0.0001f)

        // Brillo: desplaza los tres canales por igual.
        val bright = Look(1f, 1f, 0.1f).matrix()
        assertEquals(25.5f, bright[4], 0.01f)
        assertEquals(25.5f, bright[9], 0.01f)
        assertEquals(25.5f, bright[14], 0.01f)
        assertEquals(0f, bright[19], 0.01f)

        // Saturación 0: los tres canales salen iguales (gris con el peso de cada color).
        val gray = Look(0f, 1f, 0f).matrix()
        for (row in 0 until 3) {
            assertEquals(0.213f, gray[row * 5], 0.001f)
            assertEquals(0.715f, gray[row * 5 + 1], 0.001f)
            assertEquals(0.072f, gray[row * 5 + 2], 0.001f)
        }

        // Contraste: escala alrededor del gris medio (127,5 se queda donde está).
        val contrast = Look(1f, 1.2f, 0f).matrix()
        assertEquals(1.2f, contrast[0], 0.001f)
        assertEquals(-25.5f, contrast[4], 0.01f)
        assertEquals(127.5f, contrast[0] * 127.5f + contrast[4], 0.01f)

        // Un ajuste con saturación conserva el gris: cada fila sigue sumando el contraste.
        val mixed = Look(1.4f, 1f, 0f).matrix()
        assertEquals(1f, mixed[0] + mixed[1] + mixed[2], 0.001f)
        assertEquals(1f, mixed[5] + mixed[6] + mixed[7], 0.001f)
        assertEquals(1f, mixed[10] + mixed[11] + mixed[12], 0.001f)
    }

    // ------------------------------------------------------------ Reparto entre dos cuadros

    @Test
    fun elHuecoEntreCuadrosSeMideEnAnchosDeImagen() {
        // 2160 px a 131 ppp son 41,9 cm; 23 cm de separación son 0,55 anchos.
        assertEquals(0.549f, Assistant.gapFraction(cfg, izq), 0.002f)
        assertEquals(0f, Assistant.gapFraction(cfg.copy(gapCm = 0f), izq), 0.0001f)
        // Nunca más de un ancho y medio, por disparatada que sea la separación.
        assertEquals(1.5f, Assistant.gapFraction(cfg.copy(gapCm = 100f), izq), 0.0001f)
        // En el cuadro pequeño el mismo hueco pesa más.
        assertEquals(0.9885f, Assistant.gapFraction(cfg, peq), 0.003f)
    }

    @Test
    fun laGeometriaDelRepartoRespetaElHueco() {
        val gap = Assistant.gapFraction(cfg, izq)
        val g = Assistant.splitCenters(grande, 2.5f, gap, 0.5f, 1f)
        val part = grande / 2.5f
        assertEquals("zoom", 1f, g[2], 0.0001f)
        assertEquals("ancho de cada ventana", part, g[4], 0.0001f)
        assertEquals("ancho total con el hueco", (2f + gap) * part, g[5], 0.0001f)
        assertEquals("centro", 0.5f, g[3], 0.0001f)
        // Las dos ventanas son simétricas respecto al centro y están separadas por el hueco.
        assertEquals(1f, g[0] + g[1], 0.0001f)
        assertEquals((1f + gap) * part, g[1] - g[0], 0.0001f)
        // Y ninguna se sale de la imagen.
        assertTrue(g[0] - part / 2f >= -0.0001f)
        assertTrue(g[1] + part / 2f <= 1.0001f)
        assertEquals(0.2813f, g[0], 0.001f)
        assertEquals(0.7187f, g[1], 0.001f)
    }

    @Test
    fun elRepartoSeAjustaALoPosible() {
        // Imagen cuadrada sin hueco: hay que ampliar hasta que dos mitades verticales quepan.
        var g = Assistant.splitCenters(grande, 1f, 0f, 0.5f, 1f)
        assertEquals(2f * grande, g[2], 0.001f)
        assertEquals(0.5f, g[4], 0.001f)
        assertEquals(1f, g[5], 0.001f)
        assertEquals(0.25f, g[0], 0.001f)
        assertEquals(0.75f, g[1], 0.001f)

        // Centro pedido en el borde: la ventana conjunta se pega al borde.
        val gap = Assistant.gapFraction(cfg, izq)
        g = Assistant.splitCenters(grande, 2.5f, gap, 0f, 1f)
        assertEquals(0f, g[0] - g[4] / 2f, 0.0001f)
        g = Assistant.splitCenters(grande, 2.5f, gap, 1f, 1f)
        assertEquals(1f, g[1] + g[4] / 2f, 0.0001f)

        // Más zoom: ventanas más pequeñas; y nunca más de 6 aumentos.
        g = Assistant.splitCenters(grande, 2.5f, gap, 0.5f, 3f)
        assertEquals(3f, g[2], 0.0001f)
        assertEquals(grande / 2.5f / 3f, g[4], 0.0001f)
        g = Assistant.splitCenters(grande, 2.5f, gap, 0.5f, 40f)
        assertEquals(6f, g[2], 0.0001f)
    }

    @Test
    fun paraRepartirSeEligenDosCuadrosIguales() {
        // Los dos pedidos, si son iguales.
        val asked = Assistant.splitPair(cfg, listOf(izq, der))
        assertNotNull(asked)
        assertEquals("izq", asked!!.first.id)
        assertEquals("der", asked.second.id)
        // Si los pedidos no hacen pareja, la mayor pareja que haya dada de alta.
        val fallback = Assistant.splitPair(cfg, listOf(peq, izq))
        assertNotNull(fallback)
        assertEquals("izq", fallback!!.first.id)
        assertEquals("der", fallback.second.id)
        // Sin pedir ninguno, igual.
        assertEquals("izq", Assistant.splitPair(cfg, emptyList())!!.first.id)
        // Con dos parejas, la de los cuadros más grandes.
        val peq2 = peq.copy(id = "peq2", name = "Cuadro pequeño 2")
        val both = Config(frames = listOf(peq, peq2, izq, der))
        assertEquals("izq", Assistant.splitPair(both, emptyList())!!.first.id)
        // Sin ninguna pareja no se puede repartir.
        assertNull(Assistant.splitPair(Config(frames = listOf(peq, izq)), emptyList()))
    }

    @Test
    fun repartirUnaImagenApaisadaDaDosEncuadres() {
        val file = Lab.archivo("panoramica.jpg", Img.liso(3000, 1200, Img.AZUL))
        val item = TrayItem(id = "p", thumb = file, full = file, candidate = null, label = "Panorámica", cy = 0.4f)
        val part = grande / 2.5f

        val window = Assistant.splitPendings(cfg, item, file, izq, der, true)
        assertNotNull(window)
        val left = window!!["izq"]
        val right = window["der"]
        assertNotNull(left)
        assertNotNull(right)
        assertEquals("Los dos cuadros comparten los datos del reparto", left!!.split, right!!.split)
        assertEquals("izq", left.split!!.leftId)
        assertEquals("der", left.split!!.rightId)
        assertEquals(Assistant.gapFraction(cfg, izq), left.split!!.gap, 0.0001f)
        assertEquals(file, left.file)
        assertEquals(file, right.file)
        assertEquals(left.zoom, right.zoom, 0.0001f)
        assertEquals("Se conserva la altura de interés de la imagen", 0.4f, left.cy, 0.0001f)
        assertTrue("Con hueco, las ventanas quedan separadas", right.cx - left.cx > part + 0.1f)

        // Como dos mitades seguidas: las ventanas se tocan.
        val halves = Assistant.splitPendings(cfg, item, file, izq, der, false)
        assertNotNull(halves)
        assertEquals(part, halves!!["der"]!!.cx - halves["izq"]!!.cx, 0.001f)
        assertEquals(0f, halves["izq"]!!.split!!.gap, 0.0001f)

        // Una imagen vertical no se puede repartir entre dos cuadros verticales.
        val tall = Lab.archivo("vertical.jpg", Img.liso(1000, 1500, Img.ROJO))
        assertNull(Assistant.splitPendings(cfg, item, tall, izq, der, true))
        // Ni algo que no es una imagen.
        val junk = Lab.archivo("basura.jpg", ByteArray(3000) { 7 })
        assertNull(Assistant.splitPendings(cfg, item, junk, izq, der, true))
    }

    // ------------------------------------------------------------ Resultados de búsqueda

    @Test
    fun losResultadosSeOrdenanPorLoBienQueLlenanElCuadro() {
        val exact = Candidate("http://a/1.jpg", 2160, 3060, "Dune official poster", "")
        val wide = Candidate("http://a/2.jpg", 4000, 3000, "Dune wallpaper", "")
        val tiny = Candidate("http://a/3.jpg", 500, 700, "Dune poster", "")
        val framed = Candidate("http://a/4.jpg", 2160, 3060, "Dune poster framed on wall", "")
        val repeated = Candidate("http://a/1.jpg", 2160, 3060, "Dune official poster (copia)", "")
        val half = Candidate("http://a/6.jpg", 1080, 1530, "Dune poster textless", "")

        val ranked = ImageSearch.rank(listOf(wide, tiny, framed, repeated, half, exact), 2160, 3060)
        val urls = ranked.map { it.url }
        assertFalse("Las imágenes demasiado pequeñas se descartan", urls.contains("http://a/3.jpg"))
        assertEquals("Las repetidas cuentan una vez", 4, ranked.size)
        assertEquals(
            "Primero la de resolución nativa, luego la misma proporción a media resolución, " +
                "después la que parece una foto de producto y al final la apaisada",
            listOf("http://a/1.jpg", "http://a/6.jpg", "http://a/4.jpg", "http://a/2.jpg"),
            urls,
        )
        // Para el cuadro pequeño, la de media resolución ya cubre casi todo.
        val small = ImageSearch.rank(listOf(half, wide), 1200, 1600)
        assertEquals("http://a/6.jpg", small[0].url)
        assertTrue(ImageSearch.rank(emptyList(), 2160, 3060).isEmpty())
    }

    // ------------------------------------------------------------ Intérprete local

    @Test
    fun elInterpreteLocalDistingueBuscarDeGenerar() {
        assertEquals("generate", Gemini.parseLocally(cfg, "Genera un bosque nevado para cada cuadro").mode)
        assertEquals("generate", Gemini.parseLocally(cfg, "crea una foto de un gato").mode)
        assertEquals("generate", Gemini.parseLocally(cfg, "Dibújame un dragón").mode)
        assertEquals("generate", Gemini.parseLocally(cfg, "un velero al atardecer hecho con IA").mode)
        assertEquals("generate", Gemini.parseLocally(cfg, "una ciudad futurista con inteligencia artificial").mode)
        assertEquals("search", Gemini.parseLocally(cfg, "pon un póster de Star Wars").mode)
        // Palabras que contienen «genera» o «crea» no son una orden de generar (y generar cuesta dinero).
        assertEquals("search", Gemini.parseLocally(cfg, "una vista general de Madrid").mode)
        assertEquals("search", Gemini.parseLocally(cfg, "cuadros de la generación del 27").mode)
        assertEquals("search", Gemini.parseLocally(cfg, "una máquina recreativa de los 80").mode)
    }

    @Test
    fun elInterpreteLocalReconoceLosCuadrosPorSuNombre() {
        var order = Gemini.parseLocally(cfg, "Pon un póster de Star Wars en el cuadro Marco grande Izq")
        assertEquals(listOf(1), order.frames)
        assertEquals("un póster de star wars", order.query)
        assertFalse(order.split)

        order = Gemini.parseLocally(cfg, "la gran ola de Kanagawa en el cuadro pequeño 1 y en el marco grande der")
        assertEquals(listOf(0, 2), order.frames)

        // Sin nombrar ninguno, van todos.
        order = Gemini.parseLocally(cfg, "Quiero un cuadro de Monet")
        assertEquals(listOf(0, 1, 2), order.frames)
        assertEquals("monet", order.query)

        // La orden original se conserva como descripción para generar.
        order = Gemini.parseLocally(cfg, "Genera un Bosque Nevado")
        assertEquals("Genera un Bosque Nevado", order.prompt)
    }

    @Test
    fun elInterpreteLocalDetectaQueSeQuiereRepartirUnaImagen() {
        assertTrue(Gemini.parseLocally(cfg, "una panorámica de los Alpes entre los dos cuadros").split)
        assertTrue(Gemini.parseLocally(cfg, "reparte una foto de Nueva York en los grandes").split)
        assertTrue(Gemini.parseLocally(cfg, "el skyline de Tokio dividido en dos").split)
        assertFalse(Gemini.parseLocally(cfg, "un póster de Alien").split)
    }

    // ------------------------------------------------------------ Bluetooth

    @Test
    fun elNombreBluetoothTruncadoSeReconoce() {
        // Los cuadros grandes se anuncian como «Marco grand».
        assertTrue(BleWaker.nameMatches("Marco grande Izq", "Marco grand"))
        assertTrue(BleWaker.nameMatches("Marco grande Izq", "marco grande izq"))
        assertTrue(BleWaker.nameMatches("Cuadro pequeño 1", "  Cuadro pequeño 1  "))
        assertTrue(BleWaker.nameMatches("Salón", "Salón norte"))
        assertFalse(BleWaker.nameMatches("Marco grande Izq", "Cuadro pequ"))
        // Nombres demasiado cortos no bastan para identificar un cuadro.
        assertFalse(BleWaker.nameMatches("Izq", "Izq"))
        assertFalse(BleWaker.nameMatches("Marco grande Izq", "Mar"))
        assertFalse(BleWaker.nameMatches("Marco grande Izq", ""))
    }

    // ------------------------------------------------------------ Configuración

    @Test
    fun laConfiguracionSeGuardaYSeRecuperaIgual() {
        val full = Config(
            frames = listOf(izq.copy(bleMac = "DA:13:09:F1:26:C5", battery = 80, lastFile = "cv_1_izq.jpg"), peq),
            geminiKey = "clave-g",
            braveKey = "clave-b",
            serperKey = "clave-s",
            textModel = "modelo-texto",
            imageModel = "modelo-imagen",
            variants = 2,
            gapCm = 12.5f,
            lookSaturation = 1.3f,
            lookContrast = 0.9f,
            lookBrightness = 0.1f,
            syncRepaint = false,
        )
        assertEquals(full, Config.fromJson(JSONObject(full.toJson().toString())))
    }

    @Test
    fun losValoresFueraDeRangoSeCorrigenAlLeer() {
        val wild = JSONObject()
        wild.put("variants", 9)
        wild.put("gapCm", 500)
        wild.put("lookSaturation", 7)
        wild.put("lookContrast", 0.1)
        wild.put("lookBrightness", -2)
        wild.put("textModel", "")
        wild.put("imageModel", " ")
        val c = Config.fromJson(wild)
        assertEquals(3, c.variants)
        assertEquals(100f, c.gapCm, 0.001f)
        assertEquals(2f, c.lookSaturation, 0.001f)
        assertEquals(0.5f, c.lookContrast, 0.001f)
        assertEquals(-0.3f, c.lookBrightness, 0.001f)
        assertEquals(Config().textModel, c.textModel)
        assertEquals(Config().imageModel, c.imageModel)
        assertTrue(c.frames.isEmpty())

        // Una configuración antigua, sin los campos nuevos, toma los valores por defecto.
        val old = Config.fromJson(JSONObject().put("geminiKey", "k"))
        assertEquals("k", old.geminiKey)
        assertEquals(1, old.variants)
        assertEquals(23f, old.gapCm, 0.001f)
        assertEquals(1.1f, old.lookSaturation, 0.001f)
        assertEquals(1.1f, old.lookContrast, 0.001f)
        assertEquals(0f, old.lookBrightness, 0.001f)
        assertTrue("Repintar a la vez viene activado", old.syncRepaint)
    }

    @Test
    fun unCuadroSinMedidasUsaLasDelMarcoDe28Pulgadas() {
        val unknown = Frame("x", "Nuevo", "192.168.1.50")
        assertEquals(2160, unknown.targetWidth)
        assertEquals(3060, unknown.targetHeight)
        assertEquals(1200, peq.targetWidth)
        assertEquals(1600, peq.targetHeight)
        assertEquals(-1, unknown.battery)
    }

    @Test
    fun laProgramacionSeDescribeEnClaro() {
        assertEquals("08:05 · de lunes a viernes", Schedule("s", 8, 5, "weekdays").label)
        assertEquals("21:30 · fines de semana", Schedule("s", 21, 30, "weekend").label)
        assertEquals("00:00 · todos los días", Schedule("s", 0, 0, "all").label)
    }
}
