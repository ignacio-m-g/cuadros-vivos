package app.cuadrosvivos.pruebas

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.StrictMode
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.Scenes
import app.cuadrosvivos.data.Schedule
import app.cuadrosvivos.data.Schedules
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Ink
import app.cuadrosvivos.engine.Look
import app.cuadrosvivos.engine.Renderer
import app.cuadrosvivos.frame.History
import app.cuadrosvivos.frame.Pusher
import app.cuadrosvivos.ui.Demo
import app.cuadrosvivos.ui.MainActivity
import app.cuadrosvivos.ui.Wall
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar

/**
 * La app manejada como lo haría una persona: se abre la pantalla de verdad en el emulador, se
 * tocan botones, se escribe y se desliza, y se comprueba lo que se ve y lo que llega a los
 * cuadros (simulados). Parte de los datos de demostración: un cuadro pequeño y dos grandes.
 */
@RunWith(AndroidJUnit4::class)
class InterfazTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val nombre = TestName()

    private var escenario: ActivityScenario<MainActivity>? = null
    private var abierta: Activity? = null
    private lateinit var nube: FakeCloud
    private lateinit var peq: FakeFrame
    private lateinit var izq: FakeFrame
    private lateinit var der: FakeFrame
    private val creadas = ArrayList<Uri>()
    private val enviadasTodas = "El cuadro tarda en torno a medio minuto en repintar."

    @Before
    fun preparar() {
        Lab.reset()
        nube = FakeCloud()
        nube.conectar()
        peq = FakeFrame("Cuadro pequeño", 1200, 1600)
        izq = FakeFrame("Marco grande Izq")
        der = FakeFrame("Marco grande Der")
    }

    @After
    fun recoger() {
        Wall.job?.cancel()
        Wall.prefetch?.cancel()
        escenario?.close()
        val extra = abierta
        if (extra != null) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { extra.finish() }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
        nube.apagar()
        peq.apagar()
        izq.apagar()
        der.apagar()
        for (uri in creadas) {
            try {
                Lab.ctx.contentResolver.delete(uri, null, null)
            } catch (e: Exception) {
                // la foto de prueba ya no está
            }
        }
    }

    // ------------------------------------------------------------ Utilidades

    /** Direcciones de los cuadros simulados en el orden de la demostración: pequeño, izquierdo y derecho. */
    private fun direcciones(): List<String> = listOf(peq.address, izq.address, der.address)

    /**
     * Abre la app; con "demo" arranca con los datos de demostración apuntando a los cuadros
     * simulados. visible: texto que debe verse cuando la pantalla de arranque ya está lista.
     */
    private fun abrir(demo: String? = null, visible: String = "Cuadros Vivos") {
        val intent = Intent(Lab.ctx, MainActivity::class.java)
        if (demo != null) {
            intent.putExtra("demo", demo)
            intent.putExtra("demoHosts", direcciones().joinToString(","))
        }
        escenario = ActivityScenario.launch(intent)
        esperar(30, "que aparezca la pantalla de arranque") { hay(visible) }
    }

    private fun hay(text: String, parcial: Boolean = false): Boolean {
        return compose.onAllNodesWithText(text, substring = parcial).fetchSemanticsNodes(false).isNotEmpty()
    }

    private fun hayDescripcion(text: String): Boolean {
        return compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes(false).isNotEmpty()
    }

    /** El elemento con esa descripción está a la vista (no solo existe fuera de la pantalla). */
    private fun seVe(description: String): Boolean {
        return try {
            compose.onNodeWithContentDescription(description).assertIsDisplayed()
            true
        } catch (e: AssertionError) {
            false
        }
    }

    private fun tecladoAbierto(): Boolean {
        var visible = false
        escenario?.onActivity { activity ->
            val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
            visible = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime())
        }
        return visible
    }

    private fun esperar(segundos: Int, que: String, condicion: () -> Boolean) {
        try {
            compose.waitUntil(segundos * 1000L, condicion)
        } catch (e: Throwable) {
            throw AssertionError("No llegó a ocurrir en $segundos s: $que", e)
        }
    }

    private fun pantalla(): String {
        return try {
            compose.onAllNodes(isRoot()).printToString(40).take(9000)
        } catch (e: Throwable) {
            "(no se pudo leer la pantalla: ${e.message})"
        }
    }

    /** Guarda una captura de la pantalla cuando una prueba falla, para ver qué había. */
    private fun captura() {
        try {
            val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
            val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
            val small = Bitmap.createScaledBitmap(shot, shot.width / 2, shot.height / 2, true)
            val folder = File(dir)
            folder.mkdirs()
            FileOutputStream(File(folder, "fallo-${nombre.methodName}.png")).use { small.compress(Bitmap.CompressFormat.PNG, 90, it) }
        } catch (e: Throwable) {
            // sin captura
        }
    }

    /** Ejecuta la prueba y, si falla, añade al error lo que había en pantalla. */
    private fun prueba(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            captura()
            throw AssertionError(
                "${e.message}\n--- Estado: «${Wall.status}» (ocupada: ${Wall.busy}, error: ${Wall.error})\n--- En pantalla:\n${pantalla()}",
                e,
            )
        }
    }

    private fun terminado(prefix: String): Boolean = Wall.status.startsWith(prefix) && !Wall.busy

    private fun centro(frame: FakeFrame): Int = Img.color(frame.enPantalla(), 0.5f, 0.5f)

    /** Deja una foto en la galería del sistema, como las que comparte Google Fotos. */
    private fun fotoDelSistema(bytes: ByteArray): Uri {
        val resolver = Lab.ctx.contentResolver
        try {
            val values = ContentValues()
            values.put(MediaStore.Images.Media.DISPLAY_NAME, "cuadros-vivos-prueba-" + System.currentTimeMillis() + ".jpg")
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                val out = resolver.openOutputStream(uri)
                if (out != null) {
                    out.use { it.write(bytes) }
                    creadas.add(uri)
                    return uri
                }
            }
        } catch (e: Exception) {
            // sin galería del sistema en este emulador: se comparte como fichero
        }
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
        return Uri.fromFile(Lab.archivo("compartida.jpg", bytes))
    }

    // ------------------------------------------------------------ La pared

    @Test
    fun laParedMuestraLosCuadrosYLaPropuesta() = prueba {
        abrir("wall")
        compose.onNodeWithText("Cuadros Vivos").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cuadro Cuadro pequeño").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cuadro Marco grande Izq, con imagen pendiente de enviar").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cuadro Marco grande Der").assertIsDisplayed()
        compose.onNodeWithText("pendiente").assertIsDisplayed()
        compose.onNodeWithText("batería baja 18%").assertIsDisplayed()
        compose.onNodeWithText("Enviar (1)").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Guardar escena").assertIsDisplayed()
        compose.onNodeWithText("Resultados (9)").assertIsDisplayed()
        assertTrue(hay("Propuesta lista", parcial = true))
        compose.onNodeWithContentDescription("Dictar la petición").assertIsDisplayed()
        compose.onNodeWithContentDescription("Enviar la petición").assertIsNotEnabled()

        // Quitar la propuesta deja la pared como estaba.
        compose.onNodeWithText("Limpiar").performClick()
        esperar(5, "que desaparezca el botón de enviar") { !hay("Enviar (1)") }
        compose.onNodeWithContentDescription("Cuadro Marco grande Izq").assertIsDisplayed()
        assertTrue(Wall.pending.isEmpty())
    }

    @Test
    fun lasPestanasCambianLoQueSeVeEnLaBandeja() = prueba {
        abrir("wall")
        assertTrue(hay("Mantén pulsada una imagen", parcial = true))

        compose.onNodeWithText("Biblioteca").performClick()
        esperar(5, "la biblioteca") { hay("Buscar en la biblioteca") }
        assertTrue(hay("10 imágenes", parcial = true))
        compose.onNodeWithText("Seleccionar").assertIsDisplayed()
        compose.onNodeWithText("Añadir fotos").assertIsDisplayed()
        assertTrue(hayDescripcion("Póster de ejemplo · ALPES"))

        compose.onNodeWithText("Escenas").performClick()
        esperar(5, "las escenas") { hay("Navidad") }
        compose.onNodeWithText("Verano").assertIsDisplayed()
        compose.onNodeWithText("Programada · 08:00 · todos los días").assertIsDisplayed()
        compose.onNodeWithText("3 cuadro(s) · sin programar").assertIsDisplayed()
        assertEquals(2, compose.onAllNodesWithText("Aplicar").fetchSemanticsNodes().size)

        compose.onNodeWithText("En cuadros").performClick()
        esperar(5, "la pestaña de lo guardado en los cuadros") { hay("Cargar") }

        compose.onNodeWithText("Resultados (9)").performClick()
        esperar(5, "los resultados") { hay("Mantén pulsada una imagen", parcial = true) }
    }

    // ------------------------------------------------------------ Ficha del cuadro y encuadre

    @Test
    fun enLaFichaDelCuadroSeEligeOtraImagenDeslizando() = prueba {
        abrir("wall")
        compose.onNodeWithContentDescription("Cuadro Marco grande Izq, con imagen pendiente de enviar").performClick()
        esperar(5, "la ficha del cuadro") { hay("Desliza para ver alternativas · 1 de 9") }
        compose.onNodeWithText("2160x3060 · batería 100% · Bluetooth configurado").assertIsDisplayed()
        compose.onNodeWithText("Es la elegida para este cuadro").assertIsNotEnabled()
        compose.onNodeWithText("Enviar ahora a este cuadro").assertIsDisplayed()
        compose.onNodeWithText("Anteriores en este cuadro (toca para volver a ponerla)").assertIsDisplayed()
        compose.onNodeWithText("Despertar y comprobar").assertIsDisplayed()

        // Deslizar el carrusel a la siguiente alternativa y quedarse con ella.
        compose.onNodeWithTag("carrusel").performTouchInput { swipeLeft() }
        esperar(10, "que el carrusel pase a la segunda imagen") { hay("Desliza para ver alternativas · 2 de 9") }
        compose.onNodeWithText("Usar esta").assertIsEnabled().performClick()
        esperar(15, "que la segunda imagen quede elegida") { hay("Es la elegida para este cuadro") && !Wall.busy }
        val chosen = Wall.pending["demo-l"]
        assertNotNull(chosen)
        assertEquals("2160x3060 · Póster de ejemplo KIOTO", chosen!!.item.label)

        // Y se envía solo a ese cuadro desde la propia ficha.
        compose.onNodeWithText("Enviar ahora a este cuadro").assertIsEnabled().performClick()
        esperar(90, "que termine el envío") { terminado("Enviadas") }
        assertEquals("Enviadas 1. $enviadasTodas", Wall.status)
        assertFalse("La ficha se cierra al enviar", hay("Despertar y comprobar"))
        assertEquals(1, izq.uploads().size)
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
        assertTrue(Wall.pending.isEmpty())
    }

    @Test
    fun arrastrarUnaImagenAUnCuadroLaDejaPendiente() = prueba {
        abrir("wall")
        val thumb = compose.onNodeWithContentDescription("2160x3060 · Póster de ejemplo KIOTO")
        val from = thumb.fetchSemanticsNode().boundsInRoot.center
        val to = compose.onNodeWithContentDescription("Cuadro Marco grande Der").fetchSemanticsNode().boundsInRoot.center

        // Mantener pulsada la miniatura y llevarla hasta el cuadro derecho.
        thumb.performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 300L)
            val steps = 15
            for (i in 0 until steps) moveBy((to - from) / steps.toFloat())
            up()
        }

        esperar(20, "que la imagen arrastrada quede pendiente en el cuadro derecho") { Wall.pending.containsKey("demo-r") && !Wall.busy }
        assertEquals("2160x3060 · Póster de ejemplo KIOTO", Wall.pending["demo-r"]!!.item.label)
        compose.onNodeWithText("Enviar (2)").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cuadro Marco grande Der, con imagen pendiente de enviar").assertIsDisplayed()
        assertTrue("El cuadro izquierdo conserva su propuesta", Wall.pending.containsKey("demo-l"))
    }

    @Test
    fun elEncuadreSeAjustaConLosDedosYElFiltroSeRecuerda() = prueba {
        abrir("wall")
        compose.onNodeWithContentDescription("Cuadro Marco grande Izq, con imagen pendiente de enviar").performClick()
        esperar(5, "la ficha del cuadro") { hay("Encuadrar") }
        compose.onNodeWithText("Encuadrar").performClick()
        esperar(5, "el diálogo de encuadre") { hay("Encuadre para Marco grande Izq") }
        assertTrue(hay("Imagen de 1200x1700; el cuadro es de 2160x3060.", parcial = true))
        compose.onNodeWithText("Saturación +10 %").assertIsDisplayed()
        compose.onNodeWithText("Contraste +10 %").assertIsDisplayed()
        compose.onNodeWithText("Brillo 0 %").assertIsDisplayed()

        // El botón de aceptar se ve entero (llegó a salir aplastado).
        val density = Lab.ctx.resources.displayMetrics.density
        val done = compose.onNodeWithText("Listo").assertIsDisplayed().fetchSemanticsNode().size
        assertTrue("«Listo» mide ${done.height / density} dp de alto", done.height / density >= 36f)
        assertTrue("«Listo» mide ${done.width / density} dp de ancho", done.width / density >= 200f)

        // Pellizcar para ampliar y arrastrar para mover.
        compose.onNodeWithTag("encuadre").performTouchInput {
            pinch(
                Offset(centerX - width * 0.05f, centerY),
                Offset(centerX - width * 0.4f, centerY),
                Offset(centerX + width * 0.05f, centerY),
                Offset(centerX + width * 0.4f, centerY),
            )
        }
        compose.onNodeWithTag("encuadre").performTouchInput { swipeLeft() }

        // Quitar el filtro y aceptar.
        compose.onNodeWithText("Sin filtro").performScrollTo().performClick()
        esperar(5, "que los deslizadores vuelvan a cero") { hay("Saturación 0 %") && hay("Contraste 0 %") }
        compose.onNodeWithText("Listo").performClick()
        esperar(5, "que se cierre el encuadre") { !hay("Encuadre para Marco grande Izq") }

        val p = Wall.pending["demo-l"]
        assertNotNull(p)
        assertTrue("Zoom tras pellizcar: ${p!!.zoom}", p.zoom > 2f)
        assertTrue("Centro tras arrastrar: ${p.cx}", p.cx > 0.55f)
        assertEquals(Look(1f, 1f, 0f), p.look)
        // El último filtro usado es el punto de partida de la siguiente imagen.
        assertEquals(1f, Store.load(Lab.ctx).lookSaturation, 0.0001f)
        assertEquals(1f, Store.load(Lab.ctx).lookContrast, 0.0001f)
    }

    @Test
    fun desdeLaFichaSeDespiertaYCompruebaUnCuadro() = prueba {
        der.battery = 63
        abrir("wall")
        compose.onNodeWithContentDescription("Cuadro Marco grande Der").performClick()
        esperar(5, "la ficha del cuadro") { hay("2160x3060 · batería 18% · Bluetooth configurado") }
        compose.onNodeWithText("Despertar y comprobar").performClick()
        esperar(30, "el resultado de la comprobación") { terminado("Marco grande Der: OK") }
        assertEquals("Marco grande Der: OK · 2160x3060 · batería 63% · EL285TR1", Wall.status)
        esperar(5, "la batería recién leída") { hay("2160x3060 · batería 63% · Bluetooth configurado") }
        compose.onNodeWithText("Cerrar").performClick()
        esperar(5, "la batería en la pared") { hay("63%") && !hay("batería baja 18%") }
    }

    // ------------------------------------------------------------ Enviar

    @Test
    fun enviarDesdeLaParedLlevaLaImagenAlCuadro() = prueba {
        abrir("wall")
        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(90, "que termine el envío") { terminado("Enviadas") }

        assertEquals("Enviadas 1. $enviadasTodas", Wall.status)
        assertFalse(Wall.error)
        compose.onNodeWithText("Enviadas 1. $enviadasTodas").assertIsDisplayed()
        assertEquals(1, izq.uploads().size)
        assertEquals("Sube y muestra en una sola llamada", "1", izq.uploads()[0].query["show_now"])
        assertTrue(izq.shows().isEmpty())
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
        assertTrue("Los demás cuadros no reciben nada", peq.uploads().isEmpty() && der.uploads().isEmpty())
        esperar(5, "que desaparezca el botón de enviar") { !hay("Enviar (1)") }
        compose.onNodeWithContentDescription("Cuadro Marco grande Izq").assertIsDisplayed()
    }

    @Test
    fun conElCuadroDormidoElEnvioLoDespiertaPrimero() = prueba {
        Lab.bluetooth(peq, izq, der)
        izq.dormido = true
        izq.tardaEnDespertarMs = 700L
        abrir("wall")
        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(90, "que termine el envío") { terminado("Enviadas") }

        assertEquals("Enviadas 1. $enviadasTodas", Wall.status)
        assertEquals("Un pulso por Bluetooth", 1, izq.pulsos.get())
        assertEquals(1, izq.uploads().size)
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
        assertTrue(Lab.registro().contains("Marco grande Izq: despertar por Bluetooth OK"))
    }

    @Test
    fun siElCuadroNoDespiertaLaPantallaDiceElMotivo() = prueba {
        Lab.bluetooth(peq, izq, der)
        izq.dormido = true
        izq.fallosDeBluetooth.set(99)
        izq.rssi = -90
        abrir("wall")
        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(90, "que termine el envío") { terminado("Enviadas 0") }

        val expected = "Enviadas 0; 1 no respondieron. Marco grande Izq: no se le pudo despertar por Bluetooth " +
            "(señal muy débil, -90 dBm: acerca el móvil al cuadro). Mira ⚙ → Log para el detalle."
        assertEquals(expected, Wall.status)
        assertTrue(Wall.error)
        compose.onNodeWithText(expected).assertIsDisplayed()
        assertTrue("Al cuadro no se le sube nada", izq.uploads().isEmpty())
        assertTrue("La propuesta sigue ahí para volver a intentarlo", Wall.pending.containsKey("demo-l"))
        compose.onNodeWithText("Enviar (1)").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun unEnvioEnCursoSePuedeCancelar() = prueba {
        // El cuadro está dormido y no llega a despertar: el envío se queda insistiendo un buen rato.
        Lab.bluetooth(peq, izq, der)
        izq.dormido = true
        izq.sordo = true
        Pusher.timing = Pusher.Timing(pollMs = 100L, afterPulseMs = 15_000L, afterFailMs = 300L, wakeBudgetMs = 45_000L)
        abrir("wall")
        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(20, "el botón de cancelar") { hay("Cancelar") }
        esperar(20, "que esté despertando al cuadro") { izq.pulsos.get() >= 1 }
        compose.onNodeWithText("Cancelar").performClick()
        esperar(30, "que la tarea quede cancelada") { Wall.status == "Cancelado." && !Wall.busy }

        assertTrue("Al cuadro no se le envía nada", izq.uploads().isEmpty())
        assertEquals("", izq.shown)
        assertTrue("La propuesta sigue ahí para volver a intentarlo", Wall.pending.containsKey("demo-l"))
        compose.onNodeWithText("Enviar (1)").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun unaPeticionEscritaBuscaProponeYEnvia() = prueba {
        val colors = listOf(
            Img.ROJO, Img.AZUL, Img.VERDE, Img.AMARILLO, Img.MAGENTA, Img.CIAN, Img.NEGRO, Img.BLANCO, Img.ROJO, Img.AZUL,
        )
        nube.results = colors.mapIndexed { i, c -> nube.lisa("p$i", 1080, 1530, c, "Dune poster $i") }
        nube.verdicts = listOf(Veredicto(true, 9), Veredicto(true, 8))
        // En la demostración los cuadros son: 0 el pequeño, 1 el grande izquierdo y 2 el grande derecho.
        nube.order = "{\"mode\":\"search\",\"query\":\"dune official poster\",\"prompt\":\"\",\"frames\":[1,2],\"split\":false}"
        abrir("wall")

        compose.onNode(hasSetTextAction()).performTextInput("pon un póster de Dune en los dos marcos grandes")
        compose.onNodeWithContentDescription("Enviar la petición").assertIsEnabled().performClick()
        esperar(90, "que llegue la propuesta") { Wall.results.size == 10 && terminado("Propuesta lista") }

        compose.onNodeWithText("Resultados (10)").assertIsDisplayed()
        assertEquals(setOf("demo-l", "demo-r"), Wall.pending.keys)
        compose.onNodeWithContentDescription("Cuadro Marco grande Izq, con imagen pendiente de enviar").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cuadro Marco grande Der, con imagen pendiente de enviar").assertIsDisplayed()
        assertEquals("dune official poster", nube.last("serper").json!!.getString("q"))
        assertEquals("demo", nube.last("orden").query["key"])

        compose.onNodeWithText("Enviar (2)").assertIsDisplayed().performClick()
        esperar(120, "que termine el envío") { terminado("Enviadas") }

        assertEquals("Enviadas 2. $enviadasTodas", Wall.status)
        Img.exigir("Cuadro izquierdo: la mejor valorada", Img.ROJO, centro(izq))
        Img.exigir("Cuadro derecho: la segunda", Img.AZUL, centro(der))
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
        assertTrue(peq.uploads().isEmpty())
        assertTrue(Wall.pending.isEmpty())
    }

    @Test
    fun unaPeticionDeGenerarCreaLaImagenLaGuardaYLaEnvia() = prueba {
        nube.generated = Img.liso(1536, 2048, Img.MAGENTA)
        nube.order = "{\"mode\":\"generate\",\"query\":\"\",\"prompt\":\"A birthday poster with balloons\",\"frames\":[2],\"split\":false}"
        abrir("wall")
        compose.onNodeWithText("Limpiar").performClick()

        compose.onNode(hasSetTextAction()).performTextInput("genera un póster de cumpleaños con globos para el marco derecho")
        // El teclado puede tardar en entregar el texto; hasta entonces el botón está desactivado.
        esperar(10, "que el texto llegue a la petición") { Wall.text.endsWith("marco derecho") }
        compose.onNodeWithContentDescription("Enviar la petición").assertIsEnabled().performClick()
        esperar(90, "que llegue la imagen generada") { Wall.results.size == 1 && terminado("Propuesta lista") }

        compose.onNodeWithText("Resultados (1)").assertIsDisplayed()
        assertEquals(setOf("demo-r"), Wall.pending.keys)
        assertEquals("IA · A birthday poster with balloons", Wall.pending["demo-r"]!!.item.label)
        assertEquals(1, nube.count("imagen"))
        assertEquals("Lo generado se guarda en la biblioteca", 11, Gallery.list(Lab.ctx).size)

        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(90, "que termine el envío") { terminado("Enviadas") }
        Img.exigir("La imagen generada, en el cuadro derecho", Img.MAGENTA, centro(der))
        assertEquals("Al enviarla no se duplica", 11, Gallery.list(Lab.ctx).size)
    }

    @Test
    fun siAndroidRecreaLaPantallaEnPlenoEnvioLaAppNoSeQuedaBloqueada() = prueba {
        // Sin el arranque de demostración, para que al recrearse la pantalla nada reponga el estado.
        Demo.apply(Lab.ctx, "wall", direcciones())
        izq.uploadDelayMs = 3000L
        abrir()
        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(20, "que el envío esté en curso") { Wall.busy }

        escenario!!.recreate()

        esperar(60, "que la app quede libre tras recrearse la pantalla") { !Wall.busy }
        esperar(20, "la pared de nuevo, con la propuesta") { hay("Enviar (1)") }
        compose.onNodeWithText("Enviar (1)").assertIsDisplayed().assertIsEnabled()

        // Y el envío se puede repetir con normalidad.
        izq.uploadDelayMs = 0L
        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(90, "que termine el envío") { terminado("Enviadas") }
        assertEquals("Enviadas 1. $enviadasTodas", Wall.status)
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
    }

    @Test
    fun lasImagenesQueYaTienenLosCuadrosSeReutilizanEnOtro() = prueba {
        peq.guardar("default", "playa.jpg", Img.liso(1200, 1600, Img.CIAN), 300L)
        izq.guardar("viajes", "monte.jpg", Img.liso(1200, 1600, Img.VERDE), 200L)
        abrir("wall")
        compose.onNodeWithText("Limpiar").performClick()
        compose.onNodeWithText("En cuadros").performClick()
        esperar(5, "la pestaña de lo guardado en los cuadros") { hay("Cargar") }

        compose.onNodeWithText("Cargar").performClick()
        esperar(60, "que se lean las imágenes de los cuadros") { terminado("2 imágenes de los cuadros, al día. El detalle de cada cuadro está en ⚙ → Log.") }
        esperar(5, "las miniaturas de lo leído") {
            hayDescripcion("Cuadro pequeño · playa.jpg") && hayDescripcion("Marco grande Izq · monte.jpg")
        }
        assertTrue(hay("Buscar nuevas"))

        // La del cuadro pequeño se pone en el grande derecho.
        compose.onNodeWithContentDescription("Cuadro pequeño · playa.jpg").performClick()
        esperar(5, "la ficha de la imagen") { hay("Poner en Marco grande Der") }
        assertFalse("Lo leído de un cuadro no se puede borrar de la biblioteca", hay("Borrar de la biblioteca"))
        compose.onNodeWithText("Poner en Marco grande Der").performScrollTo().performClick()
        esperar(20, "que quede pendiente en el cuadro derecho") { Wall.pending.containsKey("demo-r") && !Wall.busy }
        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(90, "que termine el envío") { terminado("Enviadas") }

        Img.exigir("La imagen del cuadro pequeño, ahora en el derecho", Img.CIAN, centro(der))
        assertEquals(Pair(2160, 3060), Img.medida(der.enPantalla()))
        assertEquals("Lo leído de los cuadros no ensucia la biblioteca", 10, Gallery.list(Lab.ctx).size)
    }

    // ------------------------------------------------------------ Escenas

    @Test
    fun unaEscenaSeCargaEnLaParedParaRevisarlaYSeBorraConConfirmacion() = prueba {
        abrir("scenes")
        esperar(5, "las escenas") { hay("Verano") }

        // «Verano» es la segunda de la lista y usa los tres cuadros.
        compose.onAllNodesWithText("Ver en pared")[1].performScrollTo().performClick()
        esperar(5, "la escena cargada en la pared") { Wall.pending.size == 3 }
        assertEquals("Escena «Verano» cargada en la pared. Pulsa Enviar.", Wall.status)
        compose.onNodeWithText("Enviar (3)").assertIsDisplayed()
        assertTrue("Cargarla no envía nada", peq.uploads().isEmpty() && izq.uploads().isEmpty() && der.uploads().isEmpty())

        compose.onAllNodesWithContentDescription("Borrar la escena")[0].performScrollTo().performClick()
        esperar(5, "la confirmación") { hay("¿Borrar la escena «Navidad»?") }
        compose.onNodeWithText("Borrar").performClick()
        esperar(5, "que la escena desaparezca") { !hay("Navidad") }
        assertEquals(listOf("Verano"), Scenes.list(Lab.ctx).map { it.name })
        assertTrue("Su programación se borra con ella", Schedules.load(Lab.ctx).isEmpty())
    }

    @Test
    fun lasEscenasSeRenombranYSeCreanEligiendoLosCuadros() = prueba {
        abrir("scenes")
        esperar(5, "las escenas") { hay("Verano") }
        // Cambiar el nombre.
        compose.onAllNodesWithContentDescription("Cambiar el nombre de la escena")[1].performScrollTo().performClick()
        esperar(5, "el diálogo de nombre") { hay("Cambiar el nombre") }
        val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextClearance()
        field.performTextInput("Verano 2026")
        compose.onNodeWithText("Guardar").performClick()
        esperar(5, "el nombre nuevo") { Scenes.list(Lab.ctx).any { it.name == "Verano 2026" } }
        assertFalse(Scenes.list(Lab.ctx).any { it.name == "Verano" })

        // Crear una escena eligiendo los cuadros, con lo que muestran ahora.
        compose.onNodeWithText("Crear escena").performClick()
        esperar(5, "el diálogo de crear") { hay("Con qué cuadros") }
        compose.onNode(hasText("Cuadro pequeño") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("Lo que muestran ahora").assertIsDisplayed()
        compose.onNodeWithText("Siguiente").performClick()
        esperar(5, "el nombre de la escena") { hay("Con lo que muestran ahora 2 cuadro(s)", parcial = true) }
        compose.onNodeWithText("Nombre (p. ej. Navidad)").performTextInput("Dos grandes")
        compose.onNodeWithText("Guardar").performClick()
        esperar(5, "la escena creada") { Scenes.list(Lab.ctx).any { it.name == "Dos grandes" } }
        val made = Scenes.list(Lab.ctx).first { it.name == "Dos grandes" }
        assertEquals(setOf("demo-l", "demo-r"), made.entries.map { it.frameId }.toSet())
    }

    @Test
    fun unaEscenaSeAplicaDesdeSuPestanaOPidiendolaPorSuNombre() = prueba {
        abrir("scenes")
        esperar(5, "las escenas") { hay("Navidad") }

        // «Navidad» es la primera de la lista y tiene los dos cuadros grandes.
        compose.onAllNodesWithText("Aplicar")[0].performClick()
        esperar(120, "que se aplique la escena") { terminado("Enviadas") }
        assertEquals("Enviadas 2. $enviadasTodas", Wall.status)
        assertEquals(1, izq.uploads().size)
        assertEquals(1, der.uploads().size)
        assertTrue(peq.uploads().isEmpty())

        // Por su nombre, escrito o dictado. «Verano» incluye también el cuadro pequeño.
        compose.onNode(hasSetTextAction()).performTextInput("pon la escena verano")
        compose.onNodeWithContentDescription("Enviar la petición").performClick()
        esperar(120, "que se aplique la escena pedida por su nombre") { terminado("Enviadas 3") }
        assertEquals(1, peq.uploads().size)
        assertEquals(2, izq.uploads().size)
        assertEquals(Pair(1200, 1600), Img.medida(peq.enPantalla()))
    }

    @Test
    fun laParedSeGuardaComoEscenaYSeProgramaSuHora() = prueba {
        abrir("wall")
        compose.onNodeWithText("Guardar escena").performClick()
        esperar(5, "el diálogo para nombrar la escena") { hay("Nombre (p. ej. Navidad)") }
        compose.onNodeWithText("Guardar").assertIsNotEnabled()
        compose.onNodeWithText("Nombre (p. ej. Navidad)").performTextInput("Otoño")
        compose.onNodeWithText("Guardar").assertIsEnabled().performClick()
        esperar(5, "la confirmación") { hay("Escena «Otoño» guardada.") }
        val saved = Scenes.list(Lab.ctx).firstOrNull { it.name == "Otoño" }
        assertNotNull(saved)
        assertEquals(listOf("demo-l"), saved!!.entries.map { it.frameId })

        compose.onNodeWithText("Escenas").performClick()
        esperar(5, "la escena nueva en la lista") { hay("Otoño") }

        // Programarla lejos de la hora actual, para que no se dispare durante la prueba.
        val cal = Calendar.getInstance()
        cal.add(Calendar.HOUR_OF_DAY, 6)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val time = "%02d:%02d".format(hour, minute)
        // Por orden alfabético: Navidad, Otoño, Verano.
        compose.onAllNodesWithContentDescription("Programar la escena")[1].performScrollTo().performClick()
        esperar(5, "el diálogo de programación") { hay("Programar «Otoño»") }
        compose.onNodeWithText("Hora (HH:MM)").performTextReplacement(time)
        compose.onNodeWithText("Fines de semana").performClick()
        compose.onNodeWithText("Guardar").performClick()
        esperar(5, "la programación en la lista") { hay("Programada · $time · fines de semana") }
        assertEquals(Schedule(saved.id, hour, minute, "weekend"), Schedules.load(Lab.ctx).first { it.sceneId == saved.id })
    }

    // ------------------------------------------------------------ Biblioteca

    @Test
    fun unaImagenDeLaBibliotecaSePoneEnUnCuadroOSeBorra() = prueba {
        abrir("library")
        esperar(5, "la biblioteca") { hay("10 imágenes", parcial = true) }

        compose.onNodeWithContentDescription("Póster de ejemplo · KIOTO").performClick()
        esperar(5, "la ficha de la imagen") { hay("Poner en Marco grande Der") }
        compose.onNodeWithText("Poner en Marco grande Der").performScrollTo().performClick()
        esperar(20, "que quede pendiente en el cuadro derecho") { Wall.pending.containsKey("demo-r") && !Wall.busy }
        assertEquals("Póster de ejemplo · KIOTO", Wall.pending["demo-r"]!!.item.label)
        compose.onNodeWithText("Enviar (2)").assertIsDisplayed()
        assertTrue(Wall.status.startsWith("Pendiente en Marco grande Der."))

        compose.onNodeWithContentDescription("Póster de ejemplo · SELVA").performClick()
        esperar(5, "la ficha de la imagen") { hay("Borrar de la biblioteca") }
        compose.onNodeWithText("Borrar de la biblioteca").performClick()
        esperar(5, "que la biblioteca tenga una imagen menos") { hay("9 imágenes", parcial = true) }
        assertEquals(9, Gallery.list(Lab.ctx).size)
        assertFalse(hayDescripcion("Póster de ejemplo · SELVA"))
    }

    @Test
    fun variasImagenesDeLaBibliotecaSeBorranALaVez() = prueba {
        abrir("library")
        esperar(5, "la biblioteca") { hay("Seleccionar") }
        compose.onNodeWithText("Seleccionar").performClick()
        esperar(5, "el modo de selección") { hay("Hecho") }
        compose.onNodeWithContentDescription("Póster de ejemplo · KIOTO").performClick()
        compose.onNodeWithContentDescription("Póster de ejemplo · SELVA").performClick()
        esperar(5, "el botón de borrar la selección") { hay("Borrar (2)") }
        assertFalse("Al seleccionar, tocar una imagen no abre su ficha", hay("Poner en Marco grande Der"))

        compose.onNodeWithText("Borrar (2)").performClick()
        esperar(5, "la confirmación") { hay("¿Borrar 2 imágenes de la biblioteca?") }
        compose.onNodeWithText("Borrar").performClick()
        esperar(5, "que queden ocho imágenes") { hay("8 imágenes", parcial = true) }

        assertEquals(8, Gallery.list(Lab.ctx).size)
        assertTrue("Se sale del modo de selección", hay("Seleccionar"))
        assertFalse(hayDescripcion("Póster de ejemplo · KIOTO"))
        assertFalse(hayDescripcion("Póster de ejemplo · SELVA"))
        assertTrue(hayDescripcion("Póster de ejemplo · ALPES"))
    }

    @Test
    fun unaPanoramicaDeLaBibliotecaSeReparteEntreLosDosGrandes() = prueba {
        abrir("library")
        esperar(5, "la biblioteca") { hay("Seleccionar") }
        compose.onNodeWithText("Limpiar").performClick()
        esperar(5, "la pared sin propuesta") { Wall.pending.isEmpty() }

        // El buscador de la biblioteca deja solo lo que coincide.
        compose.onNodeWithText("Buscar en la biblioteca").performTextInput("panor")
        esperar(5, "que solo quede la panorámica") { hayDescripcion("Panorámica de ejemplo") && !hayDescripcion("Póster de ejemplo · ALPES") }

        // Con el teclado abierto no hay sitio para todo: la pared se recoge y el resultado sigue a la vista.
        esperar(10, "que salga el teclado al escribir en el buscador") { tecladoAbierto() }
        esperar(8, "que el resultado de la búsqueda se vea mientras se escribe") { seVe("Panorámica de ejemplo") }
        assertFalse("Mientras se busca con el teclado, la pared se recoge", hayDescripcion("Cuadro Cuadro pequeño"))

        // Al abrir la imagen se cierra el teclado y la pared vuelve.
        compose.onNodeWithContentDescription("Panorámica de ejemplo").performClick()
        esperar(5, "la ficha de la imagen") { hay("Como una ventana (respeta el hueco)") }
        esperar(8, "que el teclado se cierre al abrir la imagen") { !tecladoAbierto() }
        assertTrue(hay("Repartir entre Marco grande Izq y Marco grande Der (para imágenes apaisadas)"))
        compose.onNodeWithText("Como una ventana (respeta el hueco)").performScrollTo().performClick()
        esperar(20, "que la imagen quede repartida") { Wall.pending.size == 2 && !Wall.busy }
        assertTrue(Wall.status.startsWith("Repartida entre Marco grande Izq y Marco grande Der."))
        compose.onNodeWithText("Enviar (2)").assertIsDisplayed()

        // El encuadre de una imagen repartida se ajusta en conjunto.
        esperar(8, "que la pared vuelva a verse al cerrar el teclado") { seVe("Cuadro Marco grande Izq, con imagen pendiente de enviar") }
        val before = Wall.pending["demo-l"]!!.cx
        compose.onNodeWithContentDescription("Cuadro Marco grande Izq, con imagen pendiente de enviar").performClick()
        esperar(5, "la ficha del cuadro") { hay("Encuadrar") }
        compose.onNodeWithText("Encuadrar").performClick()
        esperar(5, "el encuadre conjunto") { hay("Encuadre conjunto") }
        compose.onNodeWithText("Quitar hueco (mitades seguidas)").assertIsDisplayed()
        compose.onNodeWithTag("reparto").performTouchInput { swipeRight() }
        compose.onNodeWithText("Listo").performClick()
        esperar(5, "que se cierre el encuadre conjunto") { !hay("Encuadre conjunto") }
        val left = Wall.pending["demo-l"]!!
        val right = Wall.pending["demo-r"]!!
        assertTrue("La ventana conjunta se movió: ${left.cx} frente a $before", left.cx < before - 0.01f)
        assertEquals(left.zoom, right.zoom, 0.0001f)
        assertEquals(left.split, right.split)
        assertTrue(right.cx > left.cx)

        compose.onNodeWithText("Enviar (2)").performClick()
        esperar(120, "que termine el envío") { terminado("Enviadas") }
        assertEquals("Enviadas 2. $enviadasTodas", Wall.status)
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
        assertEquals(Pair(2160, 3060), Img.medida(der.enPantalla()))
        assertTrue(peq.uploads().isEmpty())
    }

    @Test
    fun unasFotosDeLaBibliotecaSeConviertenEnRotacion() = prueba {
        abrir("library")
        esperar(5, "la biblioteca") { hay("Seleccionar") }
        compose.onNodeWithText("Seleccionar").performClick()
        compose.onNodeWithContentDescription("Póster de ejemplo · ALPES").performClick()
        compose.onNodeWithContentDescription("Póster de ejemplo · KIOTO").performClick()
        esperar(5, "el botón de rotación") { hay("Rotación (2)") }
        compose.onNodeWithText("Borrar (2)").assertIsDisplayed()

        compose.onNodeWithText("Rotación (2)").performClick()
        esperar(5, "las opciones de la rotación") { hay("Rotación de 2 fotos") }
        compose.onNodeWithText("Cambiar cada (horas)").performTextReplacement("3")
        compose.onNodeWithText("Crear rotación").assertIsEnabled().performClick()
        esperar(150, "que la rotación quede en marcha") { terminado("Rotación en marcha") }

        assertEquals(
            "Rotación en marcha en Cuadro pequeño, Marco grande Izq, Marco grande Der: 2 fotos, cambio cada 3 h. La hace el propio cuadro.",
            Wall.status,
        )
        for (f in listOf(peq, izq, der)) {
            assertEquals("${f.name}: modo rotación", 1, f.playType)
            assertEquals("rotacion", f.playGallery)
            assertEquals(10800, f.playSeconds)
            assertEquals(2, f.uploads().size)
            assertTrue(f.uploads().all { it.query["gallery"] == "rotacion" })
            assertEquals(Pair(f.width, f.height), Img.medida(f.files["/gallerys/rotacion/r_000.jpg"]!!))
        }
        assertEquals("El encuadre automático consulta a la IA una vez", "revision:2", nube.last("revision").note)
    }

    // ------------------------------------------------------------ Compartir desde otra app

    @Test
    fun unaFotoCompartidaDesdeOtraAppSePoneEnUnCuadro() = prueba {
        // La app ya está configurada (los cuadros de la demostración) y sin nada pendiente.
        Demo.apply(Lab.ctx, "wall", direcciones())
        Wall.pending = emptyMap()
        val intent = Intent(Lab.ctx, MainActivity::class.java)
        intent.action = Intent.ACTION_SEND
        intent.type = "image/jpeg"
        intent.putExtra(Intent.EXTRA_STREAM, fotoDelSistema(Img.liso(900, 1200, Img.MAGENTA)))
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Al recibir la foto la app marca el aviso como atendido (cambia su propio intent), y
        // ActivityScenario deja de reconocerla: se abre directamente.
        abierta = InstrumentationRegistry.getInstrumentation().startActivitySync(intent)
        esperar(30, "que se abra la ficha de la foto recibida") { hay("Poner en Marco grande Izq") }

        assertEquals("1 imagen(es) añadidas a la biblioteca. Elige en qué cuadro ponerla.", Wall.status)
        assertTrue(Gallery.list(Lab.ctx).any { it.label == "Compartida" })
        compose.onNodeWithText("Poner en Marco grande Izq").performScrollTo().performClick()
        esperar(20, "que quede pendiente en el cuadro") { Wall.pending.containsKey("demo-l") && !Wall.busy }
        assertEquals("Compartida", Wall.pending["demo-l"]!!.item.label)

        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(90, "que termine el envío") { terminado("Enviadas") }
        assertEquals("Enviadas 1. $enviadasTodas", Wall.status)
        Img.exigir("La foto compartida, en el cuadro", Img.MAGENTA, centro(izq))
    }

    // ------------------------------------------------------------ Configuración

    @Test
    fun elPrimerArranqueGuiaHaciaLaConfiguracion() = prueba {
        abrir()
        assertTrue(hay("Dar de alta los cuadros: ⚙ → Cuadros → Detectar cuadros."))
        assertTrue(hay("Clave de Gemini, para entender lo que pides y generar imágenes."))
        assertTrue(hay("Clave de Serper, para buscar imágenes en internet."))
        assertTrue(hay("Pide algo abajo, por voz o escrito", parcial = true))

        // Pedir algo sin cuadros no se queda colgado: se explica qué falta.
        compose.onNode(hasSetTextAction()).performTextInput("un póster de Alien")
        esperar(10, "que el texto llegue a la petición") { Wall.text == "un póster de Alien" }
        compose.onNodeWithContentDescription("Enviar la petición").assertIsEnabled().performClick()
        esperar(30, "el aviso de que faltan los cuadros") { hay("Error: Primero da de alta los cuadros") && !Wall.busy }
        assertTrue(Wall.error)

        // El aviso lleva a la configuración, por la pestaña de los cuadros.
        compose.onNodeWithText("Configurar").performClick()
        esperar(5, "la configuración") { hay("Detectar cuadros") }
        compose.onNodeWithText("Añadir a mano").assertIsDisplayed()
        compose.onNodeWithText("← Volver").assertIsDisplayed()
    }

    @Test
    fun seDaDeAltaUnCuadroAManoYSeComprueba() = prueba {
        peq.battery = 58
        abrir()
        compose.onNodeWithContentDescription("Configuración").performClick()
        esperar(5, "la configuración") { hay("Añadir a mano") }
        compose.onNodeWithText("Añadir a mano").performClick()
        esperar(5, "el diálogo del cuadro") { hay("MAC Bluetooth") }
        compose.onNodeWithText("Nombre (p. ej. Izquierda)").performTextInput("Salón")
        compose.onNodeWithText("IP").performTextInput(peq.address)
        compose.onNodeWithText("Guardar").assertIsEnabled().performClick()
        esperar(5, "que el cuadro aparezca en la lista") { hay("IP ${peq.address} · BLE —") }
        assertTrue(hay("2160x3060 (por defecto) · batería —"))

        compose.onNodeWithText("Probar").performClick()
        esperar(40, "el resultado de la comprobación") { hay("Salón: OK · 1200x1600 · batería 58% · EL285TR1") }
        esperar(5, "las medidas leídas del cuadro") { hay("1200x1600 (leído del cuadro) · batería 58%") }
        val saved = Store.load(Lab.ctx).frames.single()
        assertEquals("Salón", saved.name)
        assertEquals(peq.address, saved.ip)
        assertEquals(1200, saved.width)
        assertEquals(1600, saved.height)

        compose.onNodeWithText("← Volver").performClick()
        esperar(5, "la pared con el cuadro nuevo") { hayDescripcion("Cuadro Salón") }
        assertTrue(hay("sin Bluetooth"))
    }

    @Test
    fun laConfiguracionEnsenaCuadrosAjustesYRegistro() = prueba {
        abrir("wall")
        Store.log(Lab.ctx, "línea de prueba en el registro")
        compose.onNodeWithContentDescription("Configuración").performClick()
        esperar(5, "la pantalla de configuración") { hay("← Volver") }
        // Con cuadros ya dados de alta se abre por los ajustes.
        assertTrue(hay("Clave de Gemini API (interpretar y generar)"))
        assertTrue(hay("Comprobar clave de Gemini"))

        compose.onNodeWithText("Cuadros").performClick()
        esperar(5, "la lista de cuadros") { hay("Detectar cuadros") }
        assertTrue(hay("IP ${izq.address} · BLE DA:13:09:00:00:02"))
        assertTrue(hay("2160x3060 (leído del cuadro) · batería 100%"))

        compose.onNodeWithText("Log").performClick()
        esperar(5, "el registro") { hay("Copiar todo") }
        assertTrue(hay("línea de prueba en el registro", parcial = true))

        compose.onNodeWithText("← Volver").performClick()
        esperar(5, "la pared") { hay("Cuadros Vivos") }
        compose.onNodeWithText("Enviar (1)").assertIsDisplayed()
    }

    @Test
    fun enAjustesSeGuardanLasClavesYSeCompruebaLaDeGemini() = prueba {
        nube.models = listOf("gemini-3.5-flash", "gemini-3.1-flash-image", "gemini-3.5-flash-lite")
        abrir("wall")
        compose.onNodeWithContentDescription("Configuración").performClick()
        esperar(5, "los ajustes") { hay("Clave de Serper (buscar imágenes; prueba gratis)") }

        compose.onNodeWithText("Clave de Serper (buscar imágenes; prueba gratis)").performTextReplacement("clave-nueva-serper")
        compose.onNodeWithText("Separación entre las imágenes de dos cuadros contiguos (cm)").performScrollTo().performTextReplacement("18,5")
        compose.onNodeWithText("Variantes por cuadro al generar (1 a 3; multiplica el coste)").performScrollTo().performTextReplacement("7")
        compose.onNodeWithText("Guardar").performScrollTo().performClick()
        esperar(5, "la confirmación del guardado") { hay("Guardado") }
        val cfg = Store.load(Lab.ctx)
        assertEquals("clave-nueva-serper", cfg.serperKey)
        assertEquals(18.5f, cfg.gapCm, 0.001f)
        assertEquals("Las variantes se limitan a tres", 3, cfg.variants)
        assertEquals("demo", cfg.geminiKey)
        assertEquals("Los cuadros no se tocan", 3, cfg.frames.size)

        compose.onNodeWithText("Comprobar clave de Gemini").performScrollTo().performClick()
        esperar(20, "el resultado de comprobar la clave") {
            hay("Clave válida (3 modelos). Texto: gemini-3.5-flash · Imagen: gemini-3.1-flash-image.")
        }
        assertEquals("demo", nube.last("modelos").query["key"])

        compose.onNodeWithText("Buscar actualización", substring = true).performScrollTo().performClick()
        esperar(20, "el resultado de buscar actualización") { hay("No hay nada más nuevo que la compilación", parcial = true) }
    }

    @Test
    fun unCuadroSeRenombraYSeQuitaConConfirmacion() = prueba {
        abrir("wall")
        compose.onNodeWithContentDescription("Configuración").performClick()
        esperar(5, "la configuración") { hay("← Volver") }
        compose.onNodeWithText("Cuadros").performClick()
        esperar(5, "la lista de cuadros") { hay("Detectar cuadros") }

        compose.onAllNodesWithText("Editar")[0].performScrollTo().performClick()
        esperar(5, "el diálogo del cuadro") { hay("MAC Bluetooth") }
        compose.onNodeWithText("Nombre (p. ej. Izquierda)").performTextReplacement("Entrada")
        compose.onNodeWithText("Guardar").performClick()
        esperar(5, "el nombre nuevo en la lista") { hay("Entrada") }
        assertEquals("Entrada", Store.load(Lab.ctx).frames[0].name)
        assertEquals("Lo demás del cuadro no cambia", peq.address, Store.load(Lab.ctx).frames[0].ip)

        compose.onAllNodesWithText("Quitar")[0].performScrollTo().performClick()
        esperar(5, "la confirmación") { hay("¿Quitar «Entrada»?") }
        compose.onNode(hasText("Quitar") and hasAnyAncestor(isDialog())).performClick()
        esperar(5, "que el cuadro desaparezca de la lista") { !hay("Entrada") }
        assertEquals(listOf("demo-l", "demo-r"), Store.load(Lab.ctx).frames.map { it.id })

        compose.onNodeWithText("← Volver").performClick()
        esperar(5, "la pared sin ese cuadro") { hay("Cuadros Vivos") && !hayDescripcion("Cuadro Entrada") }
        assertTrue(hayDescripcion("Cuadro Marco grande Der"))
    }

    @Test
    fun seAvisaCuandoHayUnaVersionNueva() = prueba {
        nube.release = 99999
        abrir("wall")
        esperar(30, "el aviso de versión nueva") { hay("Hay una versión nueva (compilación 99999)") }
        compose.onNodeWithText("Actualizar").assertIsDisplayed()
    }

    // ------------------------------------------------------------ La casa y la tinta

    @Test
    fun laParedAgrupaLosCuadrosPorHabitacionYLasEscenasLoRecuerdan() = prueba {
        abrir("home")
        esperar(10, "los rótulos de las habitaciones") { hay("Salón · díptico") }
        // Cada zona es una página del carrusel: primero el díptico, de izquierda a derecha y a buen tamaño.
        val a = compose.onNodeWithContentDescription("Cuadro Marco grande Izq, con imagen pendiente de enviar").fetchSemanticsNode().boundsInRoot
        val b = compose.onNodeWithContentDescription("Cuadro Marco grande Der").fetchSemanticsNode().boundsInRoot
        assertTrue("Orden en la pared: $a, $b", a.right <= b.left)
        val density = Lab.ctx.resources.displayMetrics.density
        assertTrue("Cuadros grandes a la vista (${a.height / density} dp)", a.height / density >= 170f)
        assertTrue(hayDescripcion("Zona 2: Despacho"))
        // Deslizando se pasa a la zona siguiente, el despacho.
        compose.onNodeWithTag("pared").performTouchInput { swipeLeft() }
        esperar(5, "la zona del despacho") { seVe("Cuadro Cuadro pequeño") }
        compose.onNodeWithText("Despacho").assertIsDisplayed()
        compose.onNodeWithContentDescription("Zona 1: Salón · díptico").performClick()
        esperar(5, "vuelta al salón") { seVe("Cuadro Marco grande Der") }

        // Al guardar la escena se dice de dónde es, y queda ligada a ese grupo y a sus puestos.
        compose.onNodeWithText("Guardar escena").performClick()
        esperar(5, "el diálogo para nombrar la escena") { hay("Nombre (p. ej. Navidad)") }
        assertTrue(hay("Escena de Salón · díptico", parcial = true))
        compose.onNodeWithText("Nombre (p. ej. Navidad)").performTextInput("Tarde")
        compose.onNodeWithText("Guardar").assertIsEnabled().performClick()
        esperar(5, "la confirmación") { hay("Escena «Tarde» guardada.") }
        val saved = Scenes.list(Lab.ctx).first { it.name == "Tarde" }
        assertEquals("demo-g1", saved.groupId)
        assertEquals("demo-salon", saved.roomId)
        assertEquals(listOf(0), saved.entries.map { it.pos })

        compose.onNodeWithText("Escenas").performClick()
        esperar(5, "la escena con su habitación") { hay("Salón · díptico · 1 cuadro(s) · sin programar") }
    }

    @Test
    fun desdeElMenuDeUnaZonaSeGuardaComoEscenaLoQueMuestranSusCuadros() = prueba {
        abrir("home")
        esperar(10, "la pared por zonas") { hay("Salón · díptico") }
        compose.onNodeWithContentDescription("Menú de Salón · díptico").performClick()
        esperar(5, "el menú de la zona") { hay("Guardar como escena lo que muestran") }
        assertTrue(hay("Ver qué muestran ahora"))
        compose.onNodeWithText("Guardar como escena lo que muestran").performClick()
        esperar(5, "el diálogo de la escena") { hay("Con lo que muestran ahora 2 cuadro(s)", parcial = true) }
        compose.onNodeWithText("Nombre (p. ej. Navidad)").performTextInput("Tal como está")
        compose.onNodeWithText("Guardar").performClick()
        esperar(5, "la escena guardada") { Scenes.list(Lab.ctx).any { it.name == "Tal como está" } }
        val scene = Scenes.list(Lab.ctx).first { it.name == "Tal como está" }
        // Las dos imágenes que muestran los cuadros del salón, y no lo pendiente.
        assertEquals(setOf("demo-l", "demo-r"), scene.entries.map { it.frameId }.toSet())
        for (entry in scene.entries) {
            assertArrayEquals(Pusher.thumbFile(Lab.ctx, entry.frameId).readBytes(), entry.file.readBytes())
        }
        assertEquals("El salón es un díptico: la escena va por puestos", "demo-g1", scene.groupId)
    }

    @Test
    fun alRecorrerLosResultadosLaParedSePliegaYSigueAdmitiendoImagenes() = prueba {
        abrir("home")
        esperar(10, "la pared por zonas") { hay("Salón · díptico") }
        // Lo pendiente del salón se envía desde su propia zona; no hay botones generales.
        compose.onNodeWithText("Enviar (1)").assertIsDisplayed()
        assertFalse(hay("Enviar todo (1)"))

        // Al subir los resultados con el dedo, la pared se pliega a una franja.
        compose.onRoot().performTouchInput {
            swipe(Offset(centerX, height * 0.85f), Offset(centerX, height * 0.5f), 400)
        }
        esperar(5, "la pared plegada") { compose.onAllNodesWithTag("pared-plegada").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Enviar todo (1)").assertIsDisplayed()
        // Los cuadros siguen ahí, en miniatura, para soltar imágenes y abrir su ficha.
        compose.onNodeWithContentDescription("Cuadro Marco grande Der").assertIsDisplayed()

        // Tocar la franja la despliega.
        compose.onNodeWithTag("pared-plegada").performClick()
        esperar(5, "la pared en grande") { hay("Salón · díptico") }
        compose.onNodeWithText("Enviar (1)").assertIsDisplayed()

        // Limpiar en la zona quita solo lo de esa zona.
        compose.onNodeWithText("Limpiar").performClick()
        esperar(5, "sin pendientes") { Wall.pending.isEmpty() }
    }

    @Test
    fun enLaPestanaCasaSeOrdenanUnenYMuevenLosCuadros() = prueba {
        abrir("rooms", "Identificar cuadros")
        assertTrue(hay("Salón"))
        assertTrue(hay("Despacho"))
        assertTrue(hay("1 · Marco grande Izq"))
        assertTrue(hay("2 · Marco grande Der"))
        assertTrue(hay("3 · Cuadro pequeño"))
        assertTrue(hay("2160×3060 · vertical · BLOOMIN8 28,5″ · Spectra 6"))
        assertTrue(hay("Díptico: Marco grande Izq + Marco grande Der"))
        assertTrue(hay("┃ se ven juntos"))

        // Separarlos deshace el díptico; unirlos lo rehace.
        compose.onNodeWithText("Separar").performScrollTo().performClick()
        esperar(5, "que el díptico desaparezca") { hay("┊ sueltos") && !hay("Díptico: Marco grande Izq + Marco grande Der") }
        assertTrue(Store.load(Lab.ctx).groups.isEmpty())
        compose.onNodeWithText("Unir con el siguiente").performScrollTo().performClick()
        esperar(5, "que vuelva el díptico") { hay("Díptico: Marco grande Izq + Marco grande Der") }

        // Pasar el primero a la derecha: el díptico sigue, en el orden nuevo.
        compose.onAllNodesWithText("▶")[0].performScrollTo().performClick()
        esperar(5, "el orden nuevo") { hay("1 · Marco grande Der") && hay("Díptico: Marco grande Der + Marco grande Izq") }
        assertEquals(listOf("demo-r", "demo-l"), Store.load(Lab.ctx).groups.first().frames)

        // La paleta del grupo.
        compose.onNodeWithText("Blanco y negro").performScrollTo().performClick()
        esperar(5, "el modo del grupo") { Store.load(Lab.ctx).groups.first().mode == "mono" }

        // Una habitación nueva, y el cuadro pequeño se cuelga en ella.
        compose.onNodeWithText("+ Nueva habitación").performScrollTo().performClick()
        esperar(5, "el diálogo de la habitación") { hay("Nombre (p. ej. Salón)") }
        compose.onNodeWithText("Nombre (p. ej. Salón)").performTextInput("Cocina")
        compose.onNodeWithText("Guardar").performClick()
        esperar(5, "la habitación nueva") { Store.load(Lab.ctx).rooms.any { it.name == "Cocina" } && hay("Cocina") }
        compose.onAllNodesWithText("Mover")[2].performScrollTo().performClick()
        esperar(5, "la lista de paredes") { hay("¿Dónde cuelga «Cuadro pequeño»?") }
        compose.onNode(hasText("Cocina") and hasAnyAncestor(isDialog())).performClick()
        esperar(5, "el cuadro en la cocina") { Store.load(Lab.ctx).roomOf("demo-s")?.name == "Cocina" }
        assertEquals("Los cuadros no se pierden al moverlos", 3, Store.load(Lab.ctx).frames.size)

        // De vuelta en la pared, cada habitación con su rótulo.
        compose.onNodeWithText("← Volver").performClick()
        esperar(10, "la pared con las habitaciones") { hay("Cocina") && hay("Salón · díptico") }
    }

    @Test
    fun identificarEnviaLasTarjetasYLuegoSeReponeLoQueHabia() = prueba {
        abrir("rooms", "Identificar cuadros")
        val before = History.list(Lab.ctx, "demo-l").size
        compose.onNodeWithText("Identificar cuadros").performClick()
        esperar(120, "que termine de identificar") { hay("Tarjeta con su número en 3 cuadro(s).", parcial = true) }
        assertEquals(1, izq.uploads().size)
        assertEquals(1, der.uploads().size)
        assertEquals(1, peq.uploads().size)
        assertEquals(Pair(1200, 1600), Img.medida(peq.enPantalla()))
        Img.exigir("Franja de la tarjeta", Img.ROJO, Img.color(izq.enPantalla(), 0.5f, 0.008f), 30)
        assertEquals("La tarjeta no entra en las anteriores", before, History.list(Lab.ctx, "demo-l").size)

        // Solo el izquierdo tenía imágenes puestas desde la app: a él se le devuelve la última.
        compose.onNodeWithText("Volver a poner lo que había").assertIsDisplayed().performClick()
        esperar(120, "que se reponga la imagen anterior") { hay("Imagen anterior repuesta en 1 cuadro(s).", parcial = true) }
        assertEquals(2, izq.uploads().size)
        assertArrayEquals(History.list(Lab.ctx, "demo-l").first().readBytes(), izq.enPantalla())
        assertEquals(1, der.uploads().size)
    }

    @Test
    fun laPruebaDelEnvioExactoPreguntaComoSeVeYLoActiva() = prueba {
        abrir("rooms", "Identificar cuadros")
        assertTrue(hay("Está sin activar: pruébalo una vez y di cómo se ve.", parcial = true))
        compose.onNodeWithText("Probar envío exacto").performScrollTo().performClick()
        esperar(120, "la pregunta de cómo se ve") { hay("¿Cómo se ve la tarjeta de prueba?") }
        // La tarjeta ha ido punto por punto a los dos grandes y a nadie más; aún no hay nada activado.
        assertEquals(1, izq.brutos.size)
        assertEquals(1, der.brutos.size)
        assertEquals(0, izq.uploads().size)
        assertEquals(0, peq.uploads().size)
        assertTrue(Store.load(Lab.ctx).frames.none { it.raw })

        compose.onNodeWithText("Se ve bien: activar").performClick()
        esperar(5, "que quede activado") { hay("Activado en Marco grande Izq, Marco grande Der.", parcial = true) }
        assertTrue(Store.load(Lab.ctx).frames.filter { it.id != "demo-s" }.all { it.raw })
        assertFalse(Store.load(Lab.ctx).frames.first { it.id == "demo-s" }.raw)
        assertTrue(hay("2160×3060 · vertical · BLOOMIN8 28,5″ · Spectra 6 · envío exacto"))
        assertTrue(hay("Envío exacto activado", parcial = true))
        // Después de la prueba se ofrece volver a poner lo que había.
        compose.onNodeWithText("Volver a poner lo que había").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun sePreparaUnaObraParaTintaYSeEnviaTalCual() = prueba {
        abrir("prep")
        esperar(20, "el diálogo de preparar") { hay("Preparar para el panel") }
        esperar(90, "la vista previa") { compose.onAllNodesWithTag("vista-tinta").fetchSemanticsNodes(false).isNotEmpty() }
        esperar(30, "el resumen de la preparación") { hay("sellos en rojo", parcial = true) && hay("(automática)", parcial = true) }
        compose.onNodeWithText("Guardar y poner en Marco grande Izq").assertIsDisplayed()
        // En el cuadro izquierdo de un díptico la obra se apoya a la derecha; en el derecho, a la izquierda.
        compose.onNodeWithText("A la derecha").assertIsSelected()
        compose.onNode(hasText("Marco grande Der") and hasAnyAncestor(isDialog())).performClick()
        esperar(5, "el cambio de cuadro") { hay("Guardar y poner en Marco grande Der") }
        compose.onNodeWithText("A la izquierda").assertIsSelected()
        compose.onNode(hasText("Marco grande Izq") and hasAnyAncestor(isDialog())).performClick()
        esperar(5, "la vuelta al cuadro izquierdo") { hay("Guardar y poner en Marco grande Izq") }
        compose.onNodeWithText("A la derecha").assertIsSelected()
        compose.onNodeWithText("Automático").assertIsSelected()

        compose.onNodeWithText("Guardar y poner en Marco grande Izq").performClick()
        esperar(150, "que se prepare la imagen") { Wall.status.startsWith("Preparada para tinta y pendiente en Marco grande Izq") }
        val pending = Wall.pending["demo-l"]
        assertNotNull(pending)
        assertTrue(Ink.marked(pending!!.file))
        assertEquals(Pair(2160, 3060), Renderer.bounds(pending.file))
        assertEquals("Tinta china · Pintura a tinta de ejemplo", pending.item.label)
        assertTrue("Queda en la biblioteca", Gallery.contains(Lab.ctx, pending.file))
        assertFalse("El diálogo se cierra", hay("Guardar y poner en Marco grande Izq"))

        // En su ficha ya no se ofrece ajuste de imagen: se envía tal cual.
        compose.onNodeWithContentDescription("Cuadro Marco grande Izq, con imagen pendiente de enviar").performClick()
        esperar(5, "la ficha del cuadro") { hay("Encuadrar") }
        assertFalse("Lo ya preparado no se vuelve a preparar", hay("Preparar para el panel…"))
        compose.onNodeWithText("Encuadrar").performClick()
        esperar(5, "el diálogo de encuadre") { hay("Imagen preparada para tinta: se envía tal cual.", parcial = true) }
        assertFalse(hay("Saturación", parcial = true))
        compose.onNodeWithText("Listo").performClick()
        esperar(5, "que se cierre el encuadre") { !hay("Imagen preparada para tinta: se envía tal cual.", parcial = true) }

        compose.onNodeWithText("Enviar (1)").performClick()
        esperar(120, "que termine el envío") { terminado("Enviadas") }
        assertEquals("Enviadas 1. $enviadasTodas", Wall.status)
        assertArrayEquals(Ink.transport(pending.file)!!.first, izq.enPantalla())
        assertTrue(Lab.registro().contains("imagen preparada para tinta; se envía sin reescalar ni ajustar"))
    }

    @Test
    fun desdeLaFichaDeUnaImagenSeAbreLaPreparacionParaTinta() = prueba {
        abrir("wall")
        compose.onNodeWithText("Biblioteca").performClick()
        esperar(5, "la biblioteca") { hayDescripcion("Póster de ejemplo · ALPES") }
        compose.onNodeWithContentDescription("Póster de ejemplo · ALPES").performClick()
        esperar(5, "la ficha de la imagen") { hay("Preparar para el panel…") }
        compose.onNodeWithText("Preparar para el panel…").performScrollTo().performClick()
        esperar(30, "el diálogo de preparar") { hay("Guardar y poner en", parcial = true) }
        esperar(90, "la vista previa") { compose.onAllNodesWithTag("vista-tinta").fetchSemanticsNodes(false).isNotEmpty() }
        // Sin la casa dada de alta no hay centro de grupo: la obra va centrada.
        // Un cuadro suelto empieza en Color fiel: no hay aviso, y no se ofrecen los controles de la tinta.
        compose.onNodeWithText("Color fiel").assertIsSelected()
        assertFalse(hay("Esta imagen tiene color", parcial = true))
        assertTrue(hay("Avivar un 10 % (contraste y saturación)", parcial = true))
        assertFalse(hay("Sellos en rojo", parcial = true))
        // Al elegir Tinta china, el póster (en color) avisa de que lo perdería y aparecen sus controles.
        compose.onNodeWithText("Tinta china").performClick()
        esperar(5, "el aviso de color") { hay("Esta imagen tiene color: para conservarlo, elige «Color fiel».") }
        compose.onNodeWithText("Tinta china").assertIsSelected()
        assertTrue(hay("Sellos en rojo", parcial = true))
        compose.onNodeWithText("Centrada").assertIsSelected()

        // Recorte a mano: aparece el editor y al terminar queda marcado.
        compose.onNodeWithText("A mano").performScrollTo().performClick()
        esperar(5, "el editor de recorte") { compose.onAllNodesWithTag("recorte").fetchSemanticsNodes(false).isNotEmpty() && hay("Hecho") }
        compose.onNodeWithText("Hecho").performScrollTo().performClick()
        esperar(30, "volver a la vista previa") { compose.onAllNodesWithTag("vista-tinta").fetchSemanticsNodes(false).isNotEmpty() }
        compose.onNodeWithText("A mano").assertIsSelected()

        compose.onNodeWithText("Cancelar").performClick()
        esperar(5, "que se cierre") { !hay("Guardar y poner en", parcial = true) }
        assertEquals("No se ha guardado nada", 10, Gallery.list(Lab.ctx).size)
    }
}
