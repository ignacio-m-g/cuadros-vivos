package app.cuadrosvivos.pruebas

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.ai.Gemini
import app.cuadrosvivos.ai.Pending
import app.cuadrosvivos.ai.TrayItem
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.FrameGroup
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.Layout
import app.cuadrosvivos.data.SceneEntry
import app.cuadrosvivos.data.Scenes
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Area
import app.cuadrosvivos.engine.Ink
import app.cuadrosvivos.engine.InkScan
import app.cuadrosvivos.engine.InkSpec
import app.cuadrosvivos.engine.Look
import app.cuadrosvivos.engine.Looks
import app.cuadrosvivos.engine.Panel
import app.cuadrosvivos.engine.Renderer
import app.cuadrosvivos.frame.History
import app.cuadrosvivos.frame.Pusher
import app.cuadrosvivos.ui.Demo
import app.cuadrosvivos.ui.startSpec
import app.cuadrosvivos.ui.withMode
import app.cuadrosvivos.ui.wallCaption
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * El Decorador, fase 1: la casa (habitaciones, paredes y grupos), la voz y las escenas que la
 * entienden, la preparación de obras para tinta electrónica, el envío de lo preparado sin
 * retoques y el botón de identificar. Todo contra cuadros simulados.
 */
@RunWith(AndroidJUnit4::class)
class DecoradorTest {
    private val ctx get() = Lab.ctx
    private lateinit var nube: FakeCloud
    private lateinit var izq: FakeFrame
    private lateinit var der: FakeFrame
    private lateinit var peq: FakeFrame
    private lateinit var cuadros: List<Frame>

    private val ancho = 2160
    private val alto = 3060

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

    /** La casa de las pruebas: los dos grandes forman un díptico en el salón y el pequeño está en el despacho. */
    private fun casa(): Config {
        var cfg = Store.update(ctx) { Layout.addRoom(it, "Salón") }
        val salon = cfg.rooms.first { it.name == "Salón" }
        val pared = cfg.walls.first { it.roomId == salon.id }
        cfg = Store.update(ctx) { Layout.link(Layout.place(Layout.place(it, "izq", pared.id), "der", pared.id), "izq") }
        cfg = Store.update(ctx) { Layout.addRoom(it, "Despacho") }
        val despacho = cfg.rooms.first { it.name == "Despacho" }
        val otra = cfg.walls.first { it.roomId == despacho.id }
        return Store.update(ctx) { Layout.place(it, "peq", otra.id) }
    }

    /** La pintura a tinta de ejemplo de la app, como fichero. */
    private fun pintura(name: String = "pintura.jpg", background: Int = 0xFF1C1C1F.toInt()): File {
        return Lab.archivo(name, Demo.scroll(1400, 2600, background))
    }

    /** Fracción de negro, blanco y rojo puros, y de cualquier otro color, en una zona en píxeles. */
    private fun mezclaEn(bitmap: Bitmap, left: Int, top: Int, right: Int, bottom: Int): FloatArray {
        val l = left.coerceIn(0, bitmap.width - 1)
        val t = top.coerceIn(0, bitmap.height - 1)
        val w = (right - l).coerceIn(1, bitmap.width - l)
        val h = (bottom - t).coerceIn(1, bitmap.height - t)
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, l, t, w, h)
        var black = 0
        var white = 0
        var red = 0
        var other = 0
        for (c in px) {
            when (c) {
                Color.BLACK -> black++
                Color.WHITE -> white++
                Color.RED -> red++
                else -> other++
            }
        }
        val n = px.size.toFloat()
        return floatArrayOf(black / n, white / n, red / n, other / n)
    }

    /**
     * Lo mismo en una zona de la obra dada en fracciones de su rectángulo (place: el que devuelve
     * Ink.layout). En la pintura de ejemplo el rectángulo de la obra es el papel.
     */
    private fun mezcla(bitmap: Bitmap, place: FloatArray, u0: Float, v0: Float, u1: Float, v1: Float): FloatArray {
        return mezclaEn(
            bitmap,
            (place[0] + u0 * place[2]).toInt(),
            (place[1] + v0 * place[3]).toInt(),
            (place[0] + u1 * place[2]).toInt(),
            (place[1] + v1 * place[3]).toInt(),
        )
    }

    /** Luminosidad media (0 negro, 255 blanco) de una zona de la obra, para imágenes en tonos continuos. */
    private fun tono(bitmap: Bitmap, place: FloatArray, u0: Float, v0: Float, u1: Float, v1: Float): Float {
        val l = (place[0] + u0 * place[2]).toInt().coerceIn(0, bitmap.width - 1)
        val t = (place[1] + v0 * place[3]).toInt().coerceIn(0, bitmap.height - 1)
        val w = ((place[0] + u1 * place[2]).toInt() - l).coerceIn(1, bitmap.width - l)
        val h = ((place[1] + v1 * place[3]).toInt() - t).coerceIn(1, bitmap.height - t)
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, l, t, w, h)
        var sum = 0L
        for (c in px) sum += (Color.red(c) * 77 + Color.green(c) * 150 + Color.blue(c) * 29) shr 8
        return sum / px.size.toFloat()
    }

    /** Guarda una imagen junto a los resultados de las pruebas, para poder verla después. */
    private fun guardar(name: String, bitmap: Bitmap) {
        try {
            val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
            val folder = File(dir)
            folder.mkdirs()
            FileOutputStream(File(folder, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Throwable) {
            // sin sitio donde dejarla: la prueba sigue
        }
    }

    private fun apuntar(name: String, text: String) {
        try {
            val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
            val folder = File(dir)
            folder.mkdirs()
            File(folder, name).writeText(text)
        } catch (e: Throwable) {
            // sin sitio donde dejarlo
        }
    }

    private fun examen(file: File): InkScan = Ink.scan(file) ?: throw AssertionError("No se pudo examinar ${file.name}")

    private fun pendienteDe(item: TrayItem): Pending {
        val file = item.full ?: throw AssertionError("La imagen preparada no tiene fichero")
        return Assistant.pendingOf(item, file)
    }

    /** Un PNG de colores puros del panel hecho fuera de la app: damero en negro y blanco con un bloque rojo. */
    private fun pngPuro(name: String, w: Int, h: Int): File {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inRed = x > w / 3 && x < w / 2 && y > h / 3 && y < h / 2
                px[y * w + x] = if (inRed) Color.RED else if (((x / 3) + (y / 3)) % 2 == 0) Color.BLACK else Color.WHITE
            }
        }
        bitmap.setPixels(px, 0, w, 0, 0, w, h)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return Lab.archivo(name, out.toByteArray())
    }

    private fun bandeja(file: File, label: String): TrayItem {
        return TrayItem(id = file.path, thumb = file, full = file, candidate = null, label = label)
    }

    private fun cerca(what: String, expected: Float, actual: Float, tolerance: Float) {
        assertTrue("$what: se esperaba cerca de $expected y es $actual", abs(expected - actual) <= tolerance)
    }

    // ------------------------------------------------------------ La casa

    @Test
    fun laCasaSeOrganizaEnHabitacionesParedesYGrupos() {
        val cfg = casa()
        assertEquals(listOf("Salón", "Despacho"), cfg.rooms.map { it.name })
        assertEquals(listOf("izq", "der", "peq"), cfg.ordered().map { it.id })
        assertEquals("Salón", cfg.roomOf("izq")?.name)
        assertEquals("Despacho", cfg.roomOf("peq")?.name)
        assertTrue(cfg.unplaced().isEmpty())

        val grupo = cfg.groupOf("izq")
        assertNotNull(grupo)
        assertEquals(listOf("izq", "der"), grupo!!.frames)
        assertEquals("díptico", cfg.kindLabel(grupo))
        assertTrue(grupo.joint)
        assertNull("El pequeño va suelto", cfg.groupOf("peq"))

        // En un díptico cada cuadro sabe hacia dónde queda el centro; un cuadro suelto, no.
        assertEquals(1, cfg.centerSide("izq"))
        assertEquals(-1, cfg.centerSide("der"))
        assertEquals(0, cfg.centerSide("peq"))
        assertEquals(1f, startSpec(cfg, cuadros[0]).ax, 0.001f)
        assertEquals(0f, startSpec(cfg, cuadros[1]).ax, 0.001f)
        assertEquals(0.5f, startSpec(cfg, cuadros[2]).ax, 0.001f)

        assertEquals("Salón", cfg.placeLabel("izq"))
        assertEquals("Salón · díptico", wallCaption(cfg, listOf("izq", "der")))
        assertEquals("Despacho", wallCaption(cfg, listOf("peq")))
        assertEquals("Salón · díptico", cfg.scopeLabel(cfg.scopeOf(listOf("izq", "der")).first, cfg.scopeOf(listOf("izq", "der")).second))
        assertEquals(Pair("", ""), cfg.scopeOf(listOf("izq", "peq")))
    }

    @Test
    fun sinHabitacionesTodoSigueComoAntes() {
        val cfg = Store.load(ctx)
        assertTrue(cfg.rooms.isEmpty())
        assertEquals(listOf("izq", "der", "peq"), cfg.ordered().map { it.id })
        assertEquals(3, cfg.unplaced().size)
        assertEquals("", wallCaption(cfg, listOf("izq", "der", "peq")))
        assertEquals(0, cfg.centerSide("izq"))
        assertEquals(Pair("", ""), cfg.scopeOf(listOf("izq", "der")))
        // Sin grupos dados de alta, repartir una panorámica sigue encontrando la pareja de grandes.
        val pareja = Assistant.splitPair(cfg, emptyList())
        assertEquals("izq", pareja?.first?.id)
        assertEquals("der", pareja?.second?.id)
    }

    @Test
    fun moverSepararYDesemparejarNoPierdeCuadrosNiHistorial() {
        casa()
        History.add(ctx, "izq", Img.liso(216, 306, Img.ROJO))
        Gallery.addBytes(ctx, Img.liso(300, 400, Img.AZUL), "Una imagen")

        // Intercambiar los dos del díptico: siguen siendo un díptico, en el orden nuevo.
        var cfg = Store.update(ctx) { Layout.move(it, "izq", 1) }
        assertEquals(listOf("der", "izq"), cfg.walls.first { it.frames.contains("izq") }.frames)
        assertEquals(listOf("der", "izq"), cfg.groupOf("izq")?.frames)
        assertEquals(-1, cfg.centerSide("izq"))
        assertEquals(1, cfg.centerSide("der"))
        // Repartir una panorámica respeta el orden en que cuelgan: ahora el de la izquierda es «der».
        assertEquals("der", Assistant.splitPair(cfg, emptyList())?.first?.id)

        // Desemparejar: el cuadro queda suelto en la misma pared.
        cfg = Store.update(ctx) { Layout.detach(it, "izq") }
        assertNull(cfg.groupOf("izq"))
        assertNull(cfg.groupOf("der"))
        assertEquals("Salón", cfg.roomOf("izq")?.name)
        assertEquals(0, cfg.centerSide("der"))

        // Volver a unir y separar por el enlace.
        cfg = Store.update(ctx) { Layout.link(it, "der") }
        assertEquals(listOf("der", "izq"), cfg.groupOf("der")?.frames)
        cfg = Store.update(ctx) { Layout.unlink(it, "der") }
        assertTrue(cfg.groups.isEmpty())

        // Borrar la habitación deja sus cuadros sin asignar, con todo lo suyo.
        val salon = cfg.rooms.first { it.name == "Salón" }
        cfg = Store.update(ctx) { Layout.removeRoom(it, salon.id) }
        assertEquals(listOf("Despacho"), cfg.rooms.map { it.name })
        assertEquals(3, cfg.frames.size)
        assertEquals(setOf("izq", "der"), cfg.unplaced().map { it.id }.toSet())
        assertEquals(1, History.list(ctx, "izq").size)
        assertEquals(1, Gallery.list(ctx).size)
    }

    @Test
    fun unTripticoSeComponeYSeParte() {
        var cfg = Store.update(ctx) { Layout.addRoom(it, "Pasillo") }
        val pared = cfg.walls.first().id
        cfg = Store.update(ctx) { c ->
            var next = c
            for (id in listOf("izq", "peq", "der")) next = Layout.place(next, id, pared)
            Layout.link(Layout.link(next, "izq"), "peq")
        }
        val grupo = cfg.groupOf("peq")
        assertEquals(listOf("izq", "peq", "der"), grupo?.frames)
        assertEquals("tríptico", cfg.kindLabel(grupo!!))
        assertEquals(1, cfg.centerSide("izq"))
        assertEquals(0, cfg.centerSide("peq"))
        assertEquals(-1, cfg.centerSide("der"))

        // Como conjunto libre deja de componerse hacia el centro.
        cfg = Store.update(ctx) { Layout.setGroup(it, grupo.id) { g -> g.copy(kind = FrameGroup.KIND_FREE) } }
        assertEquals("conjunto libre", cfg.kindLabel(cfg.groupOf("izq")!!))
        assertEquals(0, cfg.centerSide("izq"))
        cfg = Store.update(ctx) { Layout.setGroup(it, grupo.id) { g -> g.copy(kind = "") } }

        // Partirlo entre el primero y el segundo deja un díptico con los otros dos.
        cfg = Store.update(ctx) { Layout.unlink(it, "izq") }
        assertNull(cfg.groupOf("izq"))
        assertEquals(listOf("peq", "der"), cfg.groupOf("peq")?.frames)

        // Mover un cuadro a otra pared lo saca de su grupo.
        cfg = Store.update(ctx) { Layout.addWall(it, cfg.rooms.first().id, "Fondo") }
        val fondo = cfg.walls.first { it.name == "Fondo" }.id
        cfg = Store.update(ctx) { Layout.place(it, "der", fondo) }
        assertTrue(cfg.groups.isEmpty())
        assertEquals("Pasillo · Fondo", cfg.placeLabel("der"))
        assertEquals(listOf("izq", "peq", "der"), cfg.ordered().map { it.id })
    }

    @Test
    fun laDistribucionSeGuardaYSeRecolocaSiDesapareceUnCuadro() {
        casa()
        Store.update(ctx) { c -> Layout.setGroup(c, c.groups.first().id) { g -> g.copy(mode = FrameGroup.MODE_MONO) } }
        // Recién leída del almacenamiento es la misma.
        var cfg = Store.load(ctx)
        assertEquals(listOf("Salón", "Despacho"), cfg.rooms.map { it.name })
        assertEquals(listOf("izq", "der"), cfg.groups.first().frames)
        assertEquals(FrameGroup.MODE_MONO, cfg.groups.first().mode)
        assertEquals(FrameGroup.MODE_MONO, startSpec(cfg, cuadros[0]).mode)
        val again = Config.fromJson(cfg.toJson())
        assertEquals(cfg.walls, again.walls)
        assertEquals(cfg.groups, again.groups)

        // Los datos físicos del cuadro también se conservan.
        Store.updateFrame(ctx, "peq") { it.copy(model = "BLOOMIN8 13,3", mat = true) }
        cfg = Store.load(ctx)
        assertEquals("BLOOMIN8 13,3", cfg.frames.first { it.id == "peq" }.model)
        assertTrue(cfg.frames.first { it.id == "peq" }.mat)
        assertTrue(cfg.frames.first { it.id == "izq" }.modelLabel.contains("28,5"))
        assertTrue(cfg.frames.first { it.id == "izq" }.vertical)

        // Al quitar un cuadro de la app, su grupo deja de existir y nada apunta a él.
        cfg = Store.update(ctx) { c -> c.copy(frames = c.frames.filter { it.id != "der" }) }
        assertTrue(cfg.groups.isEmpty())
        assertEquals(listOf("izq"), cfg.walls.first { it.roomId == cfg.rooms.first().id }.frames)
        assertEquals(listOf("izq", "peq"), cfg.ordered().map { it.id })
    }

    // ------------------------------------------------------------ La voz y las escenas

    @Test
    fun laVozEntiendeHabitacionesYPosiciones() {
        val cfg = casa()
        var order = Gemini.parseLocally(cfg, "Pon un bodegón de Zurbarán en los del salón")
        assertEquals(listOf(0, 1), order.frames)
        assertFalse("La habitación no forma parte de lo que se busca: «${order.query}»", order.query.contains("salón"))
        assertTrue(order.query.contains("bodegón"))

        order = Gemini.parseLocally(cfg, "un grabado de Durero en el de la izquierda del salón")
        assertEquals(listOf(0), order.frames)
        order = Gemini.parseLocally(cfg, "un grabado de Durero en el de la derecha del salon")
        assertEquals("Sin acento también se entiende", listOf(1), order.frames)
        order = Gemini.parseLocally(cfg, "un mapa antiguo en el despacho")
        assertEquals(listOf(2), order.frames)
        assertEquals(listOf(2), Gemini.roomTargets(cfg, "ponlo en el Despacho"))

        // Sin nombrar habitación sigue mandando el nombre del cuadro, y sin nada, todos.
        order = Gemini.parseLocally(cfg, "un póster de Alien en el cuadro Marco grande Der")
        assertEquals(listOf(1), order.frames)
        order = Gemini.parseLocally(cfg, "un póster de Alien")
        assertEquals(listOf(0, 1, 2), order.frames)
        assertTrue(Gemini.roomTargets(cfg, "un póster de Alien").isEmpty())

        // El puesto es el de la pared, no el nombre: si se intercambian, «el de la izquierda» cambia.
        val swapped = Store.update(ctx) { Layout.move(it, "izq", 1) }
        assertEquals(listOf(1), Gemini.parseLocally(swapped, "una marina en el de la izquierda del salón").frames)
    }

    @Test
    fun elInterpreteDeIASabeDondeCuelgaCadaCuadro() {
        val cfg = casa()
        nube.order = "{\"mode\":\"search\",\"query\":\"zurbaran still life\",\"prompt\":\"\",\"frames\":[0,1],\"split\":false}"
        val order = Gemini.parseOrder(cfg, "un bodegón en los del salón")
        assertEquals(listOf(0, 1), order.frames)
        val sent = nube.hits.mapNotNull { it.json?.toString() }.firstOrNull { it.contains("Cuadros disponibles") }
        assertNotNull("No se llegó a preguntar al intérprete", sent)
        assertTrue(sent!!.contains("habitación «Salón», puesto 1 de 2, el de la izquierda"))
        assertTrue(sent.contains("habitación «Salón», puesto 2 de 2, el de la derecha"))
        assertTrue(sent.contains("habitación «Despacho», único cuadro"))
        assertTrue(sent.contains("el puesto manda sobre el nombre"))
    }

    @Test
    fun unaOrdenQueNoDiceCuadrosNoRellenaNinguno() = runBlocking {
        casa()
        // El intérprete, si no se dice ningún cuadro, los pone todos.
        nube.order = "{\"mode\":\"search\",\"query\":\"Dune official poster\",\"prompt\":\"\",\"frames\":[0,1,2],\"split\":false}"
        val ids = { o: app.cuadrosvivos.ai.Order -> o.frames.map { Store.load(ctx).frames[it].id } }
        val bare = Assistant.interpret(ctx, "dune")
        assertFalse("Sin cuadros dichos no se rellena ninguno", bare.chosen)
        assertEquals("La búsqueda se orienta al díptico", listOf("izq", "der"), ids(bare))
        assertTrue(Lab.registro().contains("→ buscar «Dune official poster» sin cuadro indicado: se elige a mano"))
        // Diciendo todos, o nombrando cuadros o habitaciones, se rellenan los que diga el intérprete.
        for (said in listOf("dune en todos los cuadros", "dune, también en el pequeño", "dune en el despacho y el salón")) {
            val o = Assistant.interpret(ctx, said)
            assertTrue(said, o.chosen)
            assertEquals(said, listOf("izq", "der", "peq"), ids(o))
        }
        // Si el intérprete ya ha elegido unos cuadros, no se toca.
        nube.order = "{\"mode\":\"search\",\"query\":\"x\",\"prompt\":\"\",\"frames\":[2],\"split\":false}"
        val one = Assistant.interpret(ctx, "algo")
        assertTrue(one.chosen)
        assertEquals(listOf("peq"), ids(one))
    }

    @Test
    fun unaEscenaDeUnGrupoSigueLosPuestosNoLosCuadros() = runBlocking {
        var cfg = casa()
        val rojo = Lab.archivo("rojo.jpg", Img.liso(1080, 1530, Img.ROJO))
        val azul = Lab.archivo("azul.jpg", Img.liso(1080, 1530, Img.AZUL))
        val reach = cfg.scopeOf(listOf("izq", "der"))
        val places = cfg.framesOfScope(reach.first, reach.second).map { it.id }
        assertEquals(listOf("izq", "der"), places)
        Scenes.save(
            ctx, "Dúo",
            listOf(
                SceneEntry("izq", rojo, 0.5f, 0.5f, 1f, places.indexOf("izq")),
                SceneEntry("der", azul, 0.5f, 0.5f, 1f, places.indexOf("der")),
            ),
            reach.first, reach.second,
        )
        val scene = Scenes.list(ctx).first { it.name == "Dúo" }
        assertEquals(reach.second, scene.groupId)
        assertEquals("Salón · díptico", cfg.scopeLabel(scene.roomId, scene.groupId))

        // Tal como se guardó: rojo a la izquierda.
        var list = Assistant.scenePendings(cfg, scene)
        assertEquals(listOf("izq", "der"), list.map { it.first.id })

        // Se intercambian los cuadros en la pared: el rojo sigue yendo al que ahora está a la izquierda.
        cfg = Store.update(ctx) { Layout.move(it, "izq", 1) }
        list = Assistant.scenePendings(cfg, scene)
        assertEquals(listOf("der", "izq"), list.map { it.first.id })
        val result = Assistant.send(ctx, list) { }
        assertEquals(2, result.second.size)
        Img.exigir("El cuadro que ahora cuelga a la izquierda", Img.ROJO, Img.color(der.enPantalla(), 0.5f, 0.5f))
        Img.exigir("El cuadro que ahora cuelga a la derecha", Img.AZUL, Img.color(izq.enPantalla(), 0.5f, 0.5f))

        // Si el grupo deja de existir, la escena vuelve a ir a sus cuadros de siempre.
        cfg = Store.update(ctx) { Layout.unlink(it, "der") }
        val salon = cfg.rooms.first { it.name == "Salón" }
        cfg = Store.update(ctx) { Layout.removeRoom(it, salon.id) }
        assertEquals(listOf("izq", "der"), Assistant.scenePendings(cfg, scene).map { it.first.id })
    }

    // ------------------------------------------------------------ Preparar para tinta

    @Test
    fun seEncuentraElPapelDentroDeLaFotoDelMuseo() {
        // Sobre fondo negro, sobre fondo claro y sobre fondo gris: siempre el papel, sin el montaje.
        for (background in listOf(0xFF1C1C1F.toInt(), 0xFFECECEA.toInt(), 0xFFAAAAAC.toInt())) {
            val scan = examen(pintura("pintura-${Img.nombre(background)}.jpg", background))
            val box = scan.box
            val what = "Fondo ${Img.nombre(background)}: recorte $box"
            assertEquals(1400, scan.width)
            assertEquals(2600, scan.height)
            cerca("$what · izquierda", 0.20f, box.left, 0.02f)
            cerca("$what · arriba", 0.16f, box.top, 0.02f)
            cerca("$what · derecha", 0.80f, box.right, 0.02f)
            cerca("$what · abajo", 0.80f, box.bottom, 0.02f)
            assertTrue("$what · tinta medida ${scan.density}", scan.density > 0.03f && scan.density < 0.15f)
            assertTrue("$what · gamma ${scan.gamma}", scan.gamma in 1.15f..1.6f)
        }

        // Si la foto ya es solo la obra, no se recorta nada (aunque dentro haya una aguada grande).
        val bytes = Demo.scroll(1400, 2600)
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val paper = Bitmap.createBitmap(full, 294, 440, 812, 1616)
        val out = ByteArrayOutputStream()
        paper.compress(Bitmap.CompressFormat.JPEG, 92, out)
        full.recycle()
        paper.recycle()
        val only = examen(Lab.archivo("solo-papel.jpg", out.toByteArray()))
        assertTrue("Una foto que ya es solo la obra no se recorta: ${only.box}", only.box.isFull())

        // Una imagen lisa tampoco.
        assertTrue(examen(Lab.archivo("lisa.jpg", Img.liso(600, 800, Color.rgb(230, 220, 200)))).box.isFull())
    }

    @Test
    fun laObraPreparadaSoloTieneLosColoresDelPanelYElPapelQuedaBlanco() {
        val file = pintura()
        val scan = examen(file)
        // Como el cuadro izquierdo de un díptico: apoyada a la derecha, con el blanco hacia fuera.
        val spec = InkSpec(ax = 1f)
        val started = System.currentTimeMillis()
        val result = Ink.render(file, scan, spec, ancho, alto, true) ?: throw AssertionError("No se pudo preparar")
        val took = System.currentTimeMillis() - started
        val bitmap = result.bitmap
        guardar("tinta-ejemplo-izquierda.png", bitmap)
        apuntar("tinta-tiempos.txt", "Preparar la pintura de ejemplo a ${ancho}x$alto: $took ms en el emulador\n")

        assertEquals(ancho, bitmap.width)
        assertEquals(alto, bitmap.height)
        val all = mezclaEn(bitmap, 0, 0, ancho, alto)
        assertEquals("Solo negro, blanco y rojo puros: sobra un ${all[3] * 100f} % de otros colores", 0f, all[3], 0f)
        assertTrue("Hay rojo (${all[2]})", all[2] > 0.001f)

        val place = Ink.layout(scan, spec, ancho, alto)
        // El papel, donde no hay nada pintado, es blanco del todo.
        var m = mezcla(bitmap, place, 0.70f, 0.62f, 0.95f, 0.78f)
        assertTrue("Papel limpio junto al sello: blanco ${m[1]}", m[1] >= 0.995f)
        m = mezcla(bitmap, place, 0.04f, 0.16f, 0.20f, 0.36f)
        assertTrue("Papel limpio arriba a la izquierda: blanco ${m[1]}", m[1] >= 0.995f)
        // La aguada conserva su gris: una trama de puntos, ni vacía ni negra.
        m = mezcla(bitmap, place, 0.30f, 0.74f, 0.55f, 0.84f)
        assertTrue("Aguada: negro ${m[0]}", m[0] > 0.15f && m[0] < 0.6f)
        assertEquals("En la aguada no hay rojo", 0f, m[2], 0f)
        // El tronco es negro macizo, también donde cruza la aguada.
        m = mezcla(bitmap, place, 0.243f, 0.54f, 0.263f, 0.56f)
        assertTrue("Tronco: negro ${m[0]}", m[0] >= 0.97f)
        m = mezcla(bitmap, place, 0.140f, 0.78f, 0.156f, 0.80f)
        assertTrue("Tronco sobre la aguada: negro ${m[0]}", m[0] >= 0.97f)
        // Los sellos salen en rojo puro; sus caracteres calados, en blanco.
        m = mezcla(bitmap, place, 0.83f, 0.545f, 0.90f, 0.582f)
        assertTrue("Sello lleno: rojo ${m[2]}, negro ${m[0]}", m[2] >= 0.6f && m[0] < 0.02f)
        m = mezcla(bitmap, place, 0.083f, 0.054f, 0.159f, 0.092f)
        assertTrue("Sello de trazo: rojo ${m[2]}, negro ${m[0]}", m[2] >= 0.15f && m[0] < 0.02f)
        assertEquals("Sellos contados (los caracteres de dentro de un sello no cuentan aparte)", 2, result.seals)
        // La mancha rosada no es un sello: ni rojo ni puntos.
        m = mezcla(bitmap, place, 0.62f, 0.82f, 0.74f, 0.86f)
        assertEquals("La mancha rosada no sale en rojo", 0f, m[2], 0f)
        assertTrue("La mancha rosada desaparece con el papel: blanco ${m[1]}", m[1] >= 0.97f)

        // Apoyada a la derecha: la obra llega al borde derecho y el blanco queda a la izquierda.
        cerca("Borde derecho de la obra", ancho.toFloat(), place[0] + place[2], 1.5f)
        assertTrue("Blanco a la izquierda: ${result.blank}", result.blank > 0.2f && result.blank < 0.45f)
        m = mezclaEn(bitmap, 0, 0, (place[0] - 3f).toInt(), alto)
        assertEquals("La franja libre es blanca del todo", 1f, m[1], 0f)
        // Margen arriba y abajo.
        assertTrue("Margen superior ${place[1]}", place[1] >= alto * 0.014f && place[1] <= alto * 0.02f)
        assertTrue("El original se amplía (${result.upscale}): queda anotado", result.upscale > 1.5f)
        bitmap.recycle()
        assertTrue("Preparar tardó $took ms", took < 120_000L)
    }

    @Test
    fun enMonocromoNoHayRojoYSinPapelABlancoElFondoSeQueda() {
        val file = pintura()
        val scan = examen(file)
        val w = 540
        val h = 765
        val mono = InkSpec(mode = FrameGroup.MODE_MONO)
        var result = Ink.render(file, scan, mono, w, h, true) ?: throw AssertionError("No se pudo preparar")
        var place = Ink.layout(scan, mono, w, h)
        var all = mezclaEn(result.bitmap, 0, 0, w, h)
        assertEquals("En monocromo no hay rojo", 0f, all[2], 0f)
        assertEquals("Ni otros colores", 0f, all[3], 0f)
        assertEquals(0, result.seals)
        // El sello pasa a tinta: zona oscura en vez de roja.
        var m = mezcla(result.bitmap, place, 0.83f, 0.545f, 0.90f, 0.582f)
        assertTrue("Sello en monocromo: negro ${m[0]}", m[0] > 0.4f)
        result.bitmap.recycle()

        // Con los sellos desactivados en modo tinta ocurre lo mismo.
        val noSeals = InkSpec(seals = false)
        result = Ink.render(file, scan, noSeals, w, h, true) ?: throw AssertionError("No se pudo preparar")
        all = mezclaEn(result.bitmap, 0, 0, w, h)
        assertEquals(0f, all[2], 0f)
        result.bitmap.recycle()

        // Sin llevar el papel a blanco, el fondo tostado se queda como una trama de puntos.
        val raw = InkSpec(paperWhite = false)
        result = Ink.render(file, scan, raw, w, h, true) ?: throw AssertionError("No se pudo preparar")
        place = Ink.layout(scan, raw, w, h)
        m = mezcla(result.bitmap, place, 0.70f, 0.62f, 0.95f, 0.78f)
        assertTrue("Sin papel a blanco hay puntos en el fondo: negro ${m[0]}", m[0] > 0.03f)
        result.bitmap.recycle()

        // Y con él, a este tamaño reducido, el papel también queda limpio.
        val clean = InkSpec()
        result = Ink.render(file, scan, clean, w, h, true) ?: throw AssertionError("No se pudo preparar")
        place = Ink.layout(scan, clean, w, h)
        m = mezcla(result.bitmap, place, 0.70f, 0.62f, 0.95f, 0.78f)
        assertTrue("Papel limpio a tamaño reducido: blanco ${m[1]}", m[1] >= 0.99f)
        m = mezcla(result.bitmap, place, 0.83f, 0.545f, 0.90f, 0.582f)
        assertTrue("Sello a tamaño reducido: rojo ${m[2]}", m[2] >= 0.5f)
        guardar("tinta-ejemplo-reducida.png", result.bitmap)
        result.bitmap.recycle()
    }

    @Test
    fun laObraSeColocaDondeSePideYElRecorteAManoManda() {
        val file = pintura()
        val scan = examen(file)
        val w = 540
        val h = 765

        // A la izquierda, centrada y a la derecha.
        val left = Ink.layout(scan, InkSpec(ax = 0f), w, h)
        val centre = Ink.layout(scan, InkSpec(ax = 0.5f), w, h)
        val right = Ink.layout(scan, InkSpec(ax = 1f), w, h)
        cerca("Apoyada a la izquierda", 0f, left[0], 0.01f)
        cerca("Centrada", (w - centre[2]) / 2f, centre[0], 0.6f)
        cerca("Apoyada a la derecha", w.toFloat(), right[0] + right[2], 0.6f)
        assertEquals("El tamaño no cambia al moverla", left[2], right[2], 0.01f)

        val onLeft = Ink.render(file, scan, InkSpec(ax = 0f), w, h, true) ?: throw AssertionError("No se pudo preparar")
        val free = mezclaEn(onLeft.bitmap, (left[2] + 3f).toInt(), 0, w, h)
        assertEquals("A la izquierda, el blanco queda a la derecha", 1f, free[1], 0f)
        onLeft.bitmap.recycle()

        // Sin margen la obra llena el alto; con el 3 % deja un 3 % arriba y otro abajo.
        val tight = Ink.layout(scan, InkSpec(margin = 0f), w, h)
        cerca("Sin margen llena el alto", h.toFloat(), tight[3], 0.6f)
        val loose = Ink.layout(scan, InkSpec(margin = 0.03f), w, h)
        cerca("Con margen del 3 %", h * 0.94f, loose[3], 0.6f)
        cerca("Margen superior del 3 %", h * 0.03f, loose[1], 0.6f)

        // Ampliada al doble se sale del panel y ay elige qué parte se ve.
        val big = Ink.layout(scan, InkSpec(size = 2f, ay = 0f), w, h)
        assertTrue("Ampliada: alto ${big[3]}", big[3] > h * 1.9f)
        cerca("Con ay 0 se ve la parte de arriba", 0f, big[1], 0.01f)
        val low = Ink.layout(scan, InkSpec(size = 2f, ay = 1f), w, h)
        cerca("Con ay 1 se ve la parte de abajo", h.toFloat(), low[1] + low[3], 0.6f)
        assertTrue("Holgura negativa cuando se sale: ${big[6]}", big[6] < 0f)

        // El recorte a mano sustituye al automático: solo la mitad de arriba de la obra.
        val manual = Area(0.20f, 0.16f, 0.80f, 0.48f)
        val cut = Ink.layout(scan, InkSpec(crop = manual, margin = 0f), w, h)
        cerca("Proporción del recorte a mano", (0.60f * 1400f) / (0.32f * 2600f), cut[2] / cut[3], 0.02f)
        // Y «toda la imagen» incluye el montaje y el fondo.
        val whole = Ink.layout(scan, InkSpec(autoCrop = false, margin = 0f), w, h)
        cerca("Proporción de la imagen entera", 1400f / 2600f, whole[2] / whole[3], 0.01f)

        // Esta obra llena bastante el panel: no se propone ampliarla. Una muy estrecha, sí.
        assertNull(Ink.fillProposal(scan, InkSpec(), 2160, 3060))
        val narrow = Area(0.20f, 0.16f, 0.36f, 0.80f)
        val proposal = Ink.fillProposal(scan, InkSpec(crop = narrow), 2160, 3060)
        assertNotNull("Una obra muy estrecha se propone ampliada", proposal)
        assertTrue("Tamaño propuesto ${proposal!!.first}", proposal.first > 1.2f && proposal.first <= 2f)
        assertTrue("Posición propuesta ${proposal.second}", proposal.second in 0f..1f)

        // Los ajustes se guardan y se recuperan con la imagen.
        val spec = InkSpec(mode = FrameGroup.MODE_MONO, autoCrop = false, crop = manual, paperWhite = false, seals = false, gamma = 1.3f, size = 1.4f, ax = 1f, ay = 0.2f, margin = 0.02f)
        assertEquals(spec, InkSpec.fromJson(spec.toJson()))
    }

    @Test
    fun laVistaPreviaAnticipaLaImagenDefinitiva() {
        val file = pintura()
        val small = Renderer.preview(file, 1000) ?: throw AssertionError("No se pudo abrir la pintura")
        val scan = Ink.scan(small, 1400, 2600, null)
        val direct = examen(file)
        cerca("El examen sobre la copia reducida da el mismo recorte", direct.box.left, scan.box.left, 0.01f)
        cerca("y la misma gamma", direct.gamma, scan.gamma, 0.08f)

        val spec = InkSpec(ax = 1f)
        val pw = 565
        val ph = 800
        val preview = Ink.render(file, scan, spec, pw, ph, false, small) ?: throw AssertionError("Sin vista previa")
        val place = Ink.layout(scan, spec, pw, ph)
        guardar("tinta-vista-previa.png", preview.bitmap)
        // En tonos continuos: papel blanco, tronco negro, aguada gris y sello rojo.
        assertTrue("Papel en la vista previa: ${tono(preview.bitmap, place, 0.70f, 0.62f, 0.95f, 0.78f)}", tono(preview.bitmap, place, 0.70f, 0.62f, 0.95f, 0.78f) >= 253f)
        assertTrue("Tronco en la vista previa", tono(preview.bitmap, place, 0.243f, 0.54f, 0.263f, 0.56f) <= 12f)
        val wash = tono(preview.bitmap, place, 0.30f, 0.74f, 0.55f, 0.84f)
        assertTrue("Aguada en la vista previa: $wash", wash > 110f && wash < 225f)
        val seal = Img.color(preview.bitmap, (place[0] + 0.852f * place[2]) / pw, (place[1] + 0.559f * place[3]) / ph)
        Img.exigir("Sello en la vista previa", Img.ROJO, seal, 5)
        assertTrue("Sellos en la vista previa: ${preview.seals}", preview.seals >= 2)

        // La definitiva, promediada, da el mismo gris en la aguada que anunciaba la vista previa.
        val full = Ink.render(file, scan, spec, ancho, alto, true) ?: throw AssertionError("No se pudo preparar")
        val fullPlace = Ink.layout(scan, spec, ancho, alto)
        val dots = mezcla(full.bitmap, fullPlace, 0.30f, 0.74f, 0.55f, 0.84f)
        cerca("Gris de la aguada: vista previa frente a definitiva", wash, 255f * dots[1], 14f)
        cerca("Misma gamma en las dos", preview.gamma, full.gamma, 0.001f)
        preview.bitmap.recycle()
        full.bitmap.recycle()
        small.recycle()
    }

    @Test
    fun unaFotoGuardadaTumbadaSePreparaDerecha() {
        // La misma pintura como la guarda una cámara: apaisada y con la etiqueta de que hay que girarla.
        val bytes = Demo.scroll(1400, 2600)
        val upright = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val turn = Matrix()
        turn.postRotate(-90f)
        val lying = Bitmap.createBitmap(upright, 0, 0, upright.width, upright.height, turn, true)
        val out = ByteArrayOutputStream()
        lying.compress(Bitmap.CompressFormat.JPEG, 92, out)
        upright.recycle()
        lying.recycle()
        val file = Lab.archivo("tumbada.jpg", out.toByteArray())
        val exif = ExifInterface(file.path)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
        exif.saveAttributes()
        assertEquals("Cuenta como vertical", Pair(1400, 2600), Renderer.bounds(file))

        val scan = examen(file)
        cerca("Recorte ${scan.box} · izquierda", 0.20f, scan.box.left, 0.02f)
        cerca("Recorte ${scan.box} · arriba", 0.16f, scan.box.top, 0.02f)
        cerca("Recorte ${scan.box} · derecha", 0.80f, scan.box.right, 0.02f)
        cerca("Recorte ${scan.box} · abajo", 0.80f, scan.box.bottom, 0.02f)

        val spec = InkSpec()
        val result = Ink.render(file, scan, spec, 540, 765, true) ?: throw AssertionError("No se pudo preparar")
        val place = Ink.layout(scan, spec, 540, 765)
        var m = mezcla(result.bitmap, place, 0.70f, 0.62f, 0.95f, 0.78f)
        assertTrue("Papel limpio: blanco ${m[1]}", m[1] >= 0.99f)
        m = mezcla(result.bitmap, place, 0.243f, 0.54f, 0.263f, 0.56f)
        assertTrue("El tronco está donde debe: negro ${m[0]}", m[0] >= 0.9f)
        m = mezcla(result.bitmap, place, 0.83f, 0.545f, 0.90f, 0.582f)
        assertTrue("Y el sello también: rojo ${m[2]}", m[2] >= 0.5f)
        assertEquals(0f, mezclaEn(result.bitmap, 0, 0, 540, 765)[3], 0f)
        result.bitmap.recycle()
    }

    // ------------------------------------------------------------ Enviar lo preparado, tal cual

    @Test
    fun laImagenPreparadaViajaTalCualAunqueHayaUnAjusteDeImagenPuesto() = runBlocking {
        val cfg = casa()
        val file = pintura()
        val frame = cfg.frames.first { it.id == "izq" }
        val item = Assistant.prepare(ctx, file, "Rama de ciruelo", frame, examen(file), startSpec(cfg, frame))
        val made = item.full ?: throw AssertionError("Sin fichero")

        // Queda en la biblioteca: PNG a la resolución exacta del panel, con su nota y su vista reducida.
        assertEquals("Tinta china · Rama de ciruelo", item.label)
        assertTrue(Gallery.contains(ctx, made))
        assertEquals(Pair(2160, 3060), Renderer.bounds(made))
        assertTrue(Ink.marked(made))
        assertTrue(Ink.exactFor(made, 2160, 3060))
        assertFalse(Ink.exactFor(made, 1200, 1600))
        val note = Ink.note(made)
        assertEquals("izq", note?.optString("frame"))
        assertEquals(FrameGroup.MODE_INK, note?.optString("mode"))
        assertEquals(1.0, note?.optJSONObject("spec")?.optDouble("ax") ?: -1.0, 0.001)
        val blank = note?.optDouble("blank", -1.0) ?: -1.0
        assertTrue("Blanco anotado: $blank", blank > 0.2 && blank < 0.45)
        assertTrue(Ink.previewFile(made).exists())
        assertEquals(Ink.previewFile(made).path, item.thumb?.path)
        assertEquals(Pair(540, 765), Renderer.bounds(Ink.previewFile(made)))
        assertTrue(Lab.registro().contains("Preparada para tinta (Tinta china) para Marco grande Izq"))

        // Aunque el último ajuste usado sea fuerte, a lo preparado no se le aplica.
        Looks.save(ctx, Look(1.6f, 1.4f, 0.2f))
        val pending = pendienteDe(item)
        assertEquals(Ink.NEUTRAL, pending.look)
        val result = Assistant.send(ctx, listOf(Pair(frame, pending))) { }
        assertEquals(listOf("izq"), result.second)

        // Lo que recibe el cuadro es, byte a byte, el PNG pasado a JPEG de máxima calidad: nada más.
        val expected = Ink.transport(made) ?: throw AssertionError("No se pudo codificar")
        assertEquals(100, expected.second)
        assertArrayEquals(expected.first, izq.enPantalla())
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))
        assertTrue(Lab.registro().contains("Marco grande Izq: imagen preparada para tinta; se envía sin reescalar ni ajustar (JPEG de calidad 100"))
        // Sin el envío exacto activado no se intenta el envío en bruto.
        assertEquals(0, izq.enBruto().size)
        assertFalse(Store.load(ctx).frames.first { it.id == "izq" }.rawShown)

        // Y en ese JPEG los colores siguen siendo los del panel.
        val got = BitmapFactory.decodeByteArray(expected.first, 0, expected.first.size)
        val place = Ink.layout(examen(file), startSpec(cfg, frame), 2160, 3060)
        Img.exigir("Papel", Img.BLANCO, Img.color(got, (place[0] + 0.82f * place[2]) / 2160f, (place[1] + 0.70f * place[3]) / 3060f), 3)
        Img.exigir("Tronco", Img.NEGRO, Img.color(got, (place[0] + 0.253f * place[2]) / 2160f, (place[1] + 0.55f * place[3]) / 3060f), 3)
        Img.exigir("Sello", Img.ROJO, Img.color(got, (place[0] + 0.852f * place[2]) / 2160f, (place[1] + 0.559f * place[3]) / 3060f), 12)
        Img.exigir("Franja libre", Img.BLANCO, Img.color(got, 0.05f, 0.5f), 3)
        got.recycle()
    }

    @Test
    fun loPreparadoParaOtroTamanoOConOtroEncuadreSeRecompone() = runBlocking {
        val cfg = casa()
        val file = pintura()
        val big = cfg.frames.first { it.id == "izq" }
        val small = cfg.frames.first { it.id == "peq" }
        val item = Assistant.prepare(ctx, file, "Rama", big, examen(file), startSpec(cfg, big))
        val made = item.full ?: throw AssertionError("Sin fichero")

        // En el cuadro pequeño no puede ir tal cual: se recompone a su tamaño y se avisa.
        var result = Assistant.send(ctx, listOf(Pair(small, pendienteDe(item)))) { }
        assertEquals(listOf("peq"), result.second)
        assertEquals(Pair(1200, 1600), Img.medida(peq.enPantalla()))
        assertTrue(Lab.registro().contains("Cuadro pequeño 1: la imagen estaba preparada para tinta, pero para otro tamaño"))

        // Ampliada a mano en su propio cuadro tampoco es ya la misma imagen.
        result = Assistant.send(ctx, listOf(Pair(big, pendienteDe(item).copy(zoom = 1.5f)))) { }
        assertEquals(listOf("izq"), result.second)
        val exact = Ink.transport(made) ?: throw AssertionError("No se pudo codificar")
        assertFalse("Con otro encuadre no viaja tal cual", exact.first.contentEquals(izq.enPantalla()))
        assertEquals(Pair(2160, 3060), Img.medida(izq.enPantalla()))

        // Preparada para el pequeño, sí: a su resolución exacta.
        val forSmall = Assistant.prepare(ctx, file, "Rama", small, examen(file), startSpec(cfg, small).copy(mode = FrameGroup.MODE_INK))
        val smallFile = forSmall.full ?: throw AssertionError("Sin fichero")
        assertEquals(Pair(1200, 1600), Renderer.bounds(smallFile))
        assertEquals(Pair(300, 400), Renderer.bounds(Ink.previewFile(smallFile)))
        result = Assistant.send(ctx, listOf(Pair(small, pendienteDe(forSmall)))) { }
        assertEquals(listOf("peq"), result.second)
        assertArrayEquals(Ink.transport(smallFile)?.first, peq.enPantalla())
    }

    @Test
    fun unPngDeColoresPurosHechoFueraDeLaAppTambienViajaTalCual() = runBlocking {
        val cfg = Store.load(ctx)
        val frame = cfg.frames.first { it.id == "der" }
        val outside = pngPuro("de-fuera.png", 2160, 3060)
        assertFalse("Aún no lleva nota", Ink.marked(outside))
        assertTrue("Pero se reconoce por sus colores", Ink.isPrepared(outside))
        assertTrue(Ink.exactFor(outside, 2160, 3060))

        // Con el ajuste de imagen que sea, llega tal cual.
        Looks.save(ctx, Look(0.4f, 1.5f, -0.2f))
        val pending = Pending(bandeja(outside, "De fuera"), outside, 0.5f, 0.5f, 1f)
        val result = Assistant.send(ctx, listOf(Pair(frame, pending))) { }
        assertEquals(listOf("der"), result.second)
        assertArrayEquals(Ink.transport(outside)?.first, der.enPantalla())

        // Al recibirla en la biblioteca se le pone su nota y su vista reducida.
        val stored = Gallery.addBytes(ctx, outside.readBytes(), "Compartida")
        assertTrue(Ink.adopt(stored))
        assertTrue(Ink.marked(stored))
        assertEquals(Pair(540, 765), Renderer.bounds(Ink.previewFile(stored)))
        assertEquals(2160, Ink.note(stored)?.optInt("w"))
        assertEquals(Ink.NEUTRAL, Assistant.pendingOf(bandeja(stored, "Compartida"), stored).look)
        // Borrarla de la biblioteca se lleva también la nota y la vista reducida.
        Gallery.delete(ctx, stored)
        assertFalse(stored.exists())
        assertFalse(Ink.noteFile(stored).exists())
        assertFalse(Ink.previewFile(stored).exists())

        // Una foto normal no se toma por preparada: ni en JPEG ni en PNG con medios tonos.
        val photo = Lab.archivo("foto.jpg", Img.liso(2160, 3060, Img.ROJO))
        assertFalse(Ink.isPrepared(photo))
        assertFalse(Ink.adopt(photo))
        val grayish = Lab.archivo("gris.png", Img.lisoPng(2160, 3060, Color.rgb(200, 200, 200)))
        assertFalse(Ink.isPrepared(grayish))
        assertFalse(Ink.exactFor(grayish, 2160, 3060))
        val normal = Pending(bandeja(grayish, "Gris"), grayish, 0.5f, 0.5f, 1f, null, Look(1f, 1f, 0.2f))
        Assistant.send(ctx, listOf(Pair(frame, normal))) { }
        // A una imagen normal sí se le aplica su ajuste: el gris sale más claro.
        val centre = Img.color(der.enPantalla(), 0.5f, 0.5f)
        assertTrue("El ajuste se aplica a lo no preparado: ${Img.nombre(centre)}", Color.red(centre) > 235)
    }

    @Test
    fun lasEscenasGuardanLoPreparadoYLoEnvianTalCual() = runBlocking {
        val cfg = casa()
        val file = pintura()
        val left = cfg.frames.first { it.id == "izq" }
        val right = cfg.frames.first { it.id == "der" }
        val a = Assistant.prepare(ctx, file, "Rama", left, examen(file), startSpec(cfg, left))
        val b = Assistant.prepare(ctx, file, "Rama", right, examen(file), startSpec(cfg, right))
        val fa = a.full ?: throw AssertionError("Sin fichero")
        val fb = b.full ?: throw AssertionError("Sin fichero")
        // Las dos mitades del díptico se apoyan hacia el centro: no son la misma imagen.
        assertFalse(fa.readBytes().contentEquals(fb.readBytes()))

        val reach = cfg.scopeOf(listOf("izq", "der"))
        Scenes.save(
            ctx, "Ciruelos",
            listOf(SceneEntry("izq", fa, 0.5f, 0.5f, 1f, 0), SceneEntry("der", fb, 0.5f, 0.5f, 1f, 1)),
            reach.first, reach.second,
        )
        // Aunque se borren de la biblioteca, la escena conserva su copia, con nota incluida.
        Gallery.delete(ctx, fa)
        Gallery.delete(ctx, fb)
        val scene = Scenes.list(ctx).first { it.name == "Ciruelos" }
        assertEquals(2, scene.entries.size)
        assertTrue(scene.entries.all { Ink.marked(it.file) && Ink.previewFile(it.file).exists() })

        Looks.save(ctx, Look(1.5f, 1.5f, 0.1f))
        val list = Assistant.scenePendings(Store.load(ctx), scene)
        assertTrue(list.all { it.second.look == Ink.NEUTRAL })
        val result = Assistant.send(ctx, list) { }
        assertEquals(2, result.second.size)
        assertArrayEquals(Ink.transport(scene.entries.first { it.frameId == "izq" }.file)?.first, izq.enPantalla())
        assertArrayEquals(Ink.transport(scene.entries.first { it.frameId == "der" }.file)?.first, der.enPantalla())

        // En el cuadro izquierdo el blanco queda a la izquierda; en el derecho, a la derecha.
        Img.exigir("Izquierdo, borde exterior", Img.BLANCO, Img.color(izq.enPantalla(), 0.04f, 0.5f), 3)
        Img.exigir("Derecho, borde exterior", Img.BLANCO, Img.color(der.enPantalla(), 0.96f, 0.5f), 3)
    }

    @Test
    fun unaImagenAnteriorDelCuadroSeReenviaTalCual() = runBlocking {
        val cfg = Store.load(ctx)
        val left = cfg.frames.first { it.id == "izq" }
        val right = cfg.frames.first { it.id == "der" }
        val small = cfg.frames.first { it.id == "peq" }
        val source = Lab.archivo("foto.jpg", Img.franjas(1080, 1530, Pair(0.5f, Img.ROJO), Pair(1f, Img.AZUL)))
        Assistant.send(ctx, listOf(Pair(left, Pending(bandeja(source, "Foto"), source, 0.5f, 0.5f, 1f)))) { }
        val past = History.list(ctx, "izq").first()
        val sent = past.readBytes()
        assertArrayEquals(sent, izq.enPantalla())

        // Con un ajuste fuerte puesto, volver a poner la anterior no la retoca por segunda vez.
        Looks.save(ctx, Look(1.8f, 1.4f, 0.2f))
        val again = Assistant.pendingOf(bandeja(past, "Anterior"), past)
        assertEquals(Ink.NEUTRAL, again.look)
        var result = Assistant.send(ctx, listOf(Pair(left, again))) { }
        assertEquals(listOf("izq"), result.second)
        assertEquals(2, izq.uploads().size)
        assertArrayEquals(sent, izq.enPantalla())
        assertTrue(Lab.registro().contains("Marco grande Izq: imagen ya compuesta en un envío anterior; se reenvía tal cual"))

        // En el otro cuadro grande, que mide lo mismo, llega igual; en el pequeño hay que recomponerla.
        result = Assistant.send(
            ctx,
            listOf(
                Pair(right, Assistant.pendingOf(bandeja(past, "Anterior"), past)),
                Pair(small, Assistant.pendingOf(bandeja(past, "Anterior"), past)),
            ),
        ) { }
        assertEquals(2, result.second.size)
        assertArrayEquals(sent, der.enPantalla())
        assertEquals(Pair(1200, 1600), Img.medida(peq.enPantalla()))
        assertFalse(sent.contentEquals(peq.enPantalla()))
    }

    // ------------------------------------------------------------ Envío exacto, punto por punto

    /** Factores de muestreo de cada componente (Y, Cb, Cr), leídos de la cabecera de un JPEG. */
    private fun muestreo(jpeg: ByteArray): String {
        var i = 2
        while (i + 9 < jpeg.size) {
            if ((jpeg[i].toInt() and 0xFF) != 0xFF) return "cabecera no reconocida"
            val marker = jpeg[i + 1].toInt() and 0xFF
            val length = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            if (marker == 0xC0 || marker == 0xC1 || marker == 0xC2) {
                val parts = ArrayList<String>()
                val count = jpeg[i + 9].toInt() and 0xFF
                for (c in 0 until count) {
                    val at = i + 11 + c * 3
                    if (at >= jpeg.size) break
                    val hv = jpeg[at].toInt() and 0xFF
                    parts.add("${hv shr 4}x${hv and 0x0F}")
                }
                return parts.joinToString(", ") + (if (marker == 0xC2) " (progresivo)" else "")
            }
            if (marker == 0xDA) break
            i += 2 + length
        }
        return "sin segmento SOF"
    }

    @Test
    fun lasSeisTintasSeEmpaquetanDosPorByte() {
        // El mismo caso que comprueba el proyecto del que sale el formato: negro, blanco, amarillo,
        // rojo, azul y verde dan los bytes 12, 34 y 67 (en hexadecimal).
        val inks = intArrayOf(Panel.BLACK, Panel.WHITE, Panel.YELLOW, Panel.RED, Panel.BLUE, Panel.GREEN)
        assertArrayEquals(byteArrayOf(0x12, 0x34, 0x67), Panel.pack(inks, 6, 1))
        // Girada media vuelta, el último punto pasa a ser el primero.
        assertArrayEquals(byteArrayOf(0x76, 0x43, 0x21), Panel.pack(inks, 6, 1, true))
        // Dos filas: de arriba abajo, y cada una de izquierda a derecha.
        val two = intArrayOf(Panel.RED, Panel.WHITE, Panel.BLACK, Panel.BLUE)
        assertArrayEquals(byteArrayOf(0x42, 0x16), Panel.pack(two, 2, 2))
        assertArrayEquals(byteArrayOf(0x61, 0x24), Panel.pack(two, 2, 2, true))
        // Ida y vuelta sin perder nada.
        assertArrayEquals(inks, Panel.unpack(Panel.pack(inks, 6, 1) ?: ByteArray(0), 6, 1))
        assertArrayEquals(two, Panel.unpack(Panel.pack(two, 2, 2) ?: ByteArray(0), 2, 2))
        // Un punto que no es tinta pura, o un ancho impar, no se empaqueta.
        assertNull(Panel.pack(intArrayOf(Panel.BLACK, Color.rgb(200, 200, 200)), 2, 1))
        assertNull(Panel.pack(intArrayOf(Panel.BLACK, Panel.WHITE, Panel.RED), 3, 1))
        assertNull(Panel.unpack(byteArrayOf(0x12), 6, 1))
        // Solo existe para el panel de 28,5″ colgado en vertical.
        assertTrue(Panel.rawFor(2160, 3060))
        assertFalse(Panel.rawFor(3060, 2160))
        assertFalse(Panel.rawFor(1200, 1600))
    }

    @Test
    fun elJpegDelSistemaTocaElBordeDelRojoYElEnvioExactoNo() {
        // Rayas rojas de tres puntos sobre blanco, como los trazos de un sello.
        val w = 96
        val h = 96
        val px = IntArray(w * h) { i -> if ((i % w) % 6 < 3) Panel.RED else Panel.WHITE }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(px, 0, w, 0, 0, w, h)
        val jpeg = Ink.transport(bitmap).first
        val back = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(Pair(w, h), Pair(back.width, back.height))
        val got = IntArray(w * h)
        back.getPixels(got, 0, w, 0, 0, w, h)
        var worst = 0
        var off = 0
        for (i in px.indices) {
            val d = maxOf(
                abs(Color.red(px[i]) - Color.red(got[i])),
                abs(Color.green(px[i]) - Color.green(got[i])),
                abs(Color.blue(px[i]) - Color.blue(got[i])),
            )
            if (d > worst) worst = d
            if (d > 32) off++
        }
        // Lo que hace el codificador del sistema queda apuntado junto a los resultados, para saberlo.
        apuntar(
            "jpeg-del-sistema.txt",
            "muestreo de color (Y, Cb, Cr): ${muestreo(jpeg)}\n" +
                "rayas rojas de 3 puntos, calidad 100: error máximo $worst de 255; " +
                "$off de ${px.size} puntos se apartan más de 32\n",
        )
        // En bruto no hay nada que se pueda apartar: cada punto vuelve tal como salió.
        assertArrayEquals(px, Panel.unpack(Panel.pack(bitmap) ?: ByteArray(0), w, h))
        bitmap.recycle()
        back.recycle()
    }

    @Test
    fun conElEnvioExactoLoPreparadoLlegaAlPanelPuntoPorPunto() = runBlocking {
        val cfg = casa()
        val file = pintura()
        val frame = cfg.frames.first { it.id == "izq" }
        val item = Assistant.prepare(ctx, file, "Rama de ciruelo", frame, examen(file), startSpec(cfg, frame))
        val made = item.full ?: throw AssertionError("Sin fichero")
        // Activado solo en el izquierdo. A enviar se le pasa el cuadro como lo tenía la pantalla, sin
        // la marca: lo que cuenta es lo guardado.
        Assistant.setExact(ctx, listOf("izq"), true)
        val result = Assistant.send(ctx, listOf(Pair(frame, pendienteDe(item)))) { }
        assertEquals(listOf("izq"), result.second)

        // No ha habido JPEG: un único envío en bruto, de medio byte por punto.
        assertEquals(0, izq.uploads().size)
        assertEquals(1, izq.enBruto().size)
        assertEquals(Panel.RAW_FILE, izq.enBruto().first().query["filename"])
        val raw = izq.brutos.first()
        assertEquals(2160 * 3060 / 2, raw.size)
        assertTrue(izq.pintaBruto)

        // Y lo que recibe el panel es, punto por punto, la imagen preparada: ni uno distinto.
        val bitmap = BitmapFactory.decodeFile(made.path)
        val expected = IntArray(2160 * 3060)
        bitmap.getPixels(expected, 0, 2160, 0, 0, 2160, 3060)
        bitmap.recycle()
        val got = Panel.unpack(raw, 2160, 3060) ?: throw AssertionError("El envío no mide lo que el panel")
        assertTrue("El panel recibe exactamente los puntos preparados", expected.contentEquals(got))
        assertTrue("Con el rojo de los sellos", got.count { it == Panel.RED } > 500)
        assertTrue(Lab.registro().contains("Marco grande Izq: imagen preparada para tinta; se envía tal cual, punto por punto"))
        assertTrue(Lab.registro().contains("Marco grande Izq: imagen enviada punto por punto, en bruto (3227 KB"))

        // Entre las anteriores del cuadro queda el original sin pérdida; la miniatura, hecha.
        val past = History.list(ctx, "izq").first()
        assertArrayEquals(made.readBytes(), past.readBytes())
        assertTrue(Pusher.thumbFile(ctx, "izq").exists())
        val stored = Store.load(ctx).frames.first { it.id == "izq" }
        assertTrue(stored.rawShown)
        assertEquals("", stored.lastFile)

        // Volver a ponerla desde las anteriores también va punto por punto, idéntica.
        val again = Assistant.send(ctx, listOf(Pair(frame, Assistant.pendingOf(bandeja(past, "Anterior"), past)))) { }
        assertEquals(listOf("izq"), again.second)
        assertEquals(2, izq.brutos.size)
        assertArrayEquals(raw, izq.brutos[1])
        assertEquals(0, izq.uploads().size)

        // El otro grande no lo tiene activado: la misma clase de imagen le llega como JPEG.
        val right = cfg.frames.first { it.id == "der" }
        val forRight = Assistant.prepare(ctx, file, "Rama de ciruelo", right, examen(file), startSpec(cfg, right))
        val rightFile = forRight.full ?: throw AssertionError("Sin fichero")
        Assistant.send(ctx, listOf(Pair(right, pendienteDe(forRight)))) { }
        assertEquals(0, der.enBruto().size)
        assertEquals(1, der.uploads().size)
        assertArrayEquals(Ink.transport(rightFile)?.first, der.enPantalla())
    }

    @Test
    fun siElCuadroNoAdmiteElEnvioExactoLaImagenVaComoJpegYSeDesactiva() = runBlocking {
        val cfg = casa()
        val file = pintura()
        val frame = cfg.frames.first { it.id == "izq" }
        val item = Assistant.prepare(ctx, file, "Rama", frame, examen(file), startSpec(cfg, frame))
        val made = item.full ?: throw AssertionError("Sin fichero")
        Assistant.setExact(ctx, listOf("izq"), true)
        izq.admiteBruto = false

        val result = Assistant.send(ctx, listOf(Pair(frame, pendienteDe(item)))) { }
        assertEquals("La imagen llega de todos modos", listOf("izq"), result.second)
        assertEquals(1, izq.enBruto().size)
        assertEquals(0, izq.brutos.size)
        assertEquals(1, izq.uploads().size)
        assertArrayEquals(Ink.transport(made)?.first, izq.enPantalla())
        assertFalse("Queda desactivado en ese cuadro", Store.load(ctx).frames.first { it.id == "izq" }.raw)
        assertTrue(Lab.registro().contains("Marco grande Izq: no admite el envío exacto (HTTP 404"))
        assertTrue(Lab.registro().contains("Marco grande Izq: la imagen va como JPEG"))

        // La vez siguiente ya ni lo intenta.
        Assistant.send(ctx, listOf(Pair(frame, pendienteDe(item)))) { }
        assertEquals(1, izq.enBruto().size)
        assertEquals(2, izq.uploads().size)
    }

    @Test
    fun trasIdentificarLoPreparadoVuelveAlCuadroSinPerdida() = runBlocking {
        val cfg = casa()
        val file = pintura()
        val left = cfg.frames.first { it.id == "izq" }
        val right = cfg.frames.first { it.id == "der" }
        val a = Assistant.prepare(ctx, file, "Rama", left, examen(file), startSpec(cfg, left))
        val b = Assistant.prepare(ctx, file, "Rama", right, examen(file), startSpec(cfg, right))
        Assistant.setExact(ctx, listOf("izq"), true)
        Assistant.send(ctx, listOf(Pair(left, pendienteDe(a)), Pair(right, pendienteDe(b)))) { }
        assertEquals(1, izq.brutos.size)
        assertEquals(1, der.uploads().size)
        val jpegRight = der.enPantalla()

        // Identificar pone su tarjeta como JPEG en todos, y no entra en las anteriores.
        Assistant.identify(ctx) { }
        assertEquals(1, izq.uploads().size)
        assertFalse(izq.pintaBruto)
        assertFalse(Store.load(ctx).frames.first { it.id == "izq" }.rawShown)
        assertEquals(2, der.uploads().size)

        // Al reponer, el izquierdo recibe otra vez sus puntos exactos y el derecho, su mismo JPEG:
        // lo guardado entre las anteriores es el PNG original, que nunca se sube como tal.
        val back = Assistant.restore(ctx) { }
        assertTrue(back, back.startsWith("Imagen anterior repuesta en 2 cuadro(s)."))
        assertEquals(2, izq.brutos.size)
        assertArrayEquals(izq.brutos[0], izq.brutos[1])
        assertTrue(izq.pintaBruto)
        assertEquals(1, izq.uploads().size)
        assertEquals(3, der.uploads().size)
        assertArrayEquals(jpegRight, der.enPantalla())
        assertEquals(0xFF, der.enPantalla()[0].toInt() and 0xFF)
        assertEquals(0xD8, der.enPantalla()[1].toInt() and 0xFF)
    }

    @Test
    fun laTarjetaDePruebaSoloLlevaTintasPurasYCadaColorEnSuSitio() {
        val card = Panel.testCard(2, "Marco grande Der", 2160, 3060)
        assertEquals(2160, card.width)
        assertEquals(3060, card.height)
        guardar("tarjeta-prueba.png", card)
        // Todos sus puntos son tinta pura: se puede empaquetar entera.
        val raw = Panel.pack(card) ?: throw AssertionError("La tarjeta tiene puntos que no son tinta pura")
        assertEquals(2160 * 3060 / 2, raw.size)

        // Franja roja arriba y, en dos filas de tres, cada tinta en su recuadro.
        assertEquals(Panel.RED, card.getPixel(1080, 30))
        val centres = floatArrayOf(0.2f, 0.5f, 0.8f)
        val rows = floatArrayOf(0.23f, 0.23f + 0.31f * 2160f / 3060f)
        for (k in 0 until 6) {
            val x = (2160 * centres[k % 3]).toInt()
            val y = (3060 * rows[k / 3]).toInt()
            assertEquals("Recuadro ${Panel.INK_NAMES[k]}", Panel.INKS[k], card.getPixel(x, y))
        }

        // Los grises son solo puntos negros sobre blanco: una cuarta parte, la mitad y tres cuartas partes.
        val grayTop = (3060 * 0.615f).toInt()
        val grayHeight = (3060 * 0.075f).toInt()
        val grayWidth = (2160 * 0.26f).toInt()
        val shares = floatArrayOf(0.25f, 0.5f, 0.75f)
        for (k in 0 until 3) {
            val left = (2160 * centres[k] - grayWidth / 2f).toInt()
            val mix = mezclaEn(card, left, grayTop, left + grayWidth, grayTop + grayHeight)
            cerca("Negro del gris ${k + 1}", shares[k], mix[0], 0.01f)
            cerca("Blanco del gris ${k + 1}", 1f - shares[k], mix[1], 0.01f)
            assertEquals("Los grises no llevan color", 0f, mix[2] + mix[3], 0f)
        }

        // Líneas de un punto de ancho, una de cada cuatro columnas: negras a la izquierda, rojas a la derecha.
        val lineTop = (3060 * 0.765f).toInt()
        val lineHeight = (3060 * 0.05f).toInt()
        val lineWidth = (2160 * 0.38f).toInt()
        val blackLeft = (2160 * 0.08f).toInt()
        val redLeft = (2160 * 0.54f).toInt()
        val blackLines = mezclaEn(card, blackLeft, lineTop, blackLeft + lineWidth, lineTop + lineHeight)
        cerca("Líneas negras", 0.25f, blackLines[0], 0.01f)
        assertEquals(0f, blackLines[2] + blackLines[3], 0f)
        val redLines = mezclaEn(card, redLeft, lineTop, redLeft + lineWidth, lineTop + lineHeight)
        cerca("Líneas rojas", 0.25f, redLines[2], 0.01f)
        assertEquals(0f, redLines[0] + redLines[3], 0f)

        // Y está rotulada: hay tinta negra en el título y bajo los recuadros.
        val title = mezclaEn(card, 200, (3060 * 0.05f).toInt(), 1960, (3060 * 0.13f).toInt())
        assertTrue("El título está escrito (${title[0]})", title[0] > 0.02f)
        val names = mezclaEn(card, 100, 930, 2060, 1060)
        assertTrue("Los nombres de las tintas están escritos (${names[0]})", names[0] > 0.01f)
        card.recycle()
    }

    @Test
    fun laPruebaDelEnvioExactoSoloTocaLosCuadrosDe28YNoActivaNadaPorSiSola() = runBlocking {
        casa()
        val first = Assistant.testExact(ctx) { }
        assertEquals("Tarjeta de prueba enviada punto por punto a 2 cuadro(s). Tardan en torno a medio minuto en repintar.", first.first)
        assertEquals(listOf("izq", "der"), first.second)
        assertEquals(1, izq.brutos.size)
        assertEquals(1, der.brutos.size)
        assertEquals(0, izq.uploads().size)
        assertEquals("El pequeño no tiene envío exacto: ni se le despierta", 0, peq.hits.size)
        // Cada cuadro recibe su tarjeta, con su número, tal como se dibujó.
        val card = Panel.testCard(1, "Marco grande Izq", 2160, 3060)
        assertArrayEquals(Panel.pack(card), izq.brutos.first())
        assertFalse(izq.brutos.first().contentEquals(der.brutos.first()))
        // Probar no activa nada ni entra en las anteriores.
        assertTrue(Store.load(ctx).frames.none { it.raw })
        assertEquals(0, History.list(ctx, "izq").size)

        // «Sale cabeza abajo»: queda girada media vuelta y sin activar; la prueba siguiente ya va girada.
        Assistant.setExact(ctx, listOf("izq"), false, true)
        var left = Store.load(ctx).frames.first { it.id == "izq" }
        assertTrue(left.rawFlip)
        assertFalse(left.raw)
        Assistant.testExact(ctx) { }
        assertArrayEquals(Panel.pack(card, true), izq.brutos[1])
        val straight = Panel.unpack(izq.brutos[0], 2160, 3060) ?: throw AssertionError("Tamaño inesperado")
        val turned = Panel.unpack(izq.brutos[1], 2160, 3060) ?: throw AssertionError("Tamaño inesperado")
        assertEquals(straight[0], turned[turned.size - 1])
        assertEquals(Panel.RED, turned[turned.size - 1 - (2160 * 40 + 1000)])
        card.recycle()

        // «Se ve bien»: activado. «No se ve bien»: desactivado, sin tocar el giro.
        Assistant.setExact(ctx, listOf("izq", "der"), true)
        assertTrue(Store.load(ctx).frames.filter { it.id != "peq" }.all { it.raw })
        assertTrue(Lab.registro().contains("Envío exacto en Marco grande Izq, Marco grande Der: activado"))
        Assistant.setExact(ctx, listOf("der"), false)
        left = Store.load(ctx).frames.first { it.id == "izq" }
        assertTrue(left.raw && left.rawFlip)
        assertFalse(Store.load(ctx).frames.first { it.id == "der" }.raw)

        // Si un cuadro no lo admite, se dice cuál y no se le manda la tarjeta de otra forma.
        der.admiteBruto = false
        val second = Assistant.testExact(ctx) { }
        assertTrue(second.first, second.first.startsWith("Tarjeta de prueba enviada a 1 de 2. Marco grande Der: no admite el envío exacto."))
        assertEquals(listOf("izq"), second.second)
        assertEquals(0, der.uploads().size)
    }

    // ------------------------------------------------------------ Color fiel

    /** Póster de prueba: cuatro franjas de color vivo y un degradado de gris abajo. Apaisado, para recortarlo. */
    private fun poster(): File {
        val w = 1800
        val h = 1500
        val px = IntArray(w * h)
        val bands = intArrayOf(
            Color.rgb(230, 40, 40), Color.rgb(40, 70, 210), Color.rgb(240, 220, 40), Color.rgb(40, 160, 70),
        )
        for (y in 0 until h) {
            for (x in 0 until w) {
                px[y * w + x] = if (y < h * 3 / 4) {
                    bands[x * 4 / w]
                } else {
                    val v = x * 255 / (w - 1)
                    Color.rgb(v, v, v)
                }
            }
        }
        val bitmap = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val bytes = Ink.png(bitmap)
        bitmap.recycle()
        return Lab.archivo("poster.png", bytes)
    }

    @Test
    fun enColorFielSalenLasSeisTintasLlenandoElPanelYCadaColorEnSuSitio() = runBlocking {
        val cfg = casa()
        val file = poster()
        val frame = cfg.frames.first { it.id == "izq" }
        val scan = examen(file)
        // Al cambiar a color: imagen entera, sin margen, y tamaño para llenar el panel.
        val base = withMode(startSpec(cfg, frame), FrameGroup.MODE_COLOR)
        assertFalse(base.autoCrop)
        assertEquals(0f, base.margin, 0f)
        val spec = base.copy(size = Ink.coverSize(scan, base, 2160, 3060), ay = 0.5f)
        val place = Ink.layout(scan, spec, 2160, 3060)
        assertTrue("Llena el ancho (${place[2]})", place[2] >= 2159f)
        assertTrue("Llena el alto (${place[3]})", place[3] >= 3059f)

        val started = System.currentTimeMillis()
        val item = Assistant.prepare(ctx, file, "Póster", frame, scan, spec)
        val millis = System.currentTimeMillis() - started
        val made = item.full ?: throw AssertionError("Sin fichero")
        assertEquals("Color fiel · Póster", item.label)
        assertEquals("color", Ink.note(made)?.optString("mode"))
        assertTrue(Ink.isPrepared(made))
        assertTrue("Lleva la versión sin tramar para los cuadros sin envío exacto", Ink.toneFile(made).exists())
        val bitmap = BitmapFactory.decodeFile(made.path)
        guardar("color-ejemplo.png", bitmap)
        apuntar("color-tiempos.txt", "Color fiel 2160x3060: $millis ms\n")
        // Todos los puntos son tintas puras: se puede empaquetar para el envío exacto.
        assertNotNull(Panel.pack(bitmap))
        // Cada franja sale sobre todo de su tinta: rojo, azul, amarillo, verde.
        val inks = intArrayOf(Panel.RED, Panel.BLUE, Panel.YELLOW, Panel.GREEN)
        val names = listOf("rojo", "azul", "amarillo", "verde")
        // El panel recorta los lados del póster apaisado: se mira el centro de cada franja que se ve.
        val shown = Ink.layout(scan, spec, 2160, 3060)
        for (k in 0 until 4) {
            val cx = (shown[0] + shown[2] * (k + 0.5f) / 4f).toInt()
            if (cx < 40 || cx > 2120) continue
            val px = IntArray(60 * 60)
            bitmap.getPixels(px, 0, 60, cx - 30, 900, 60, 60)
            val share = px.count { it == inks[k] } / px.size.toFloat()
            assertTrue("Franja ${names[k]}: $share", share > 0.5f)
        }
        // El degradado de abajo es de grises: solo negro y blanco, sin colores.
        val gray = IntArray(200 * 60)
        bitmap.getPixels(gray, 0, 200, 980, 2800, 200, 60)
        val coloured = gray.count { it != Panel.BLACK && it != Panel.WHITE }
        assertTrue("El gris no saca color ($coloured de ${gray.size})", coloured < gray.size / 20)
        bitmap.recycle()

        // Con el envío exacto va punto por punto; sin él, el cuadro recibe la versión sin tramar.
        Assistant.setExact(ctx, listOf("izq"), true)
        Assistant.send(ctx, listOf(Pair(frame, pendienteDe(item)))) { }
        assertEquals(1, izq.brutos.size)
        val right = cfg.frames.first { it.id == "der" }
        val forRight = Assistant.prepare(ctx, file, "Póster", right, scan, spec)
        val rightFile = forRight.full ?: throw AssertionError("Sin fichero")
        Assistant.send(ctx, listOf(Pair(right, pendienteDe(forRight)))) { }
        assertEquals(0, der.brutos.size)
        assertArrayEquals(Ink.toneFile(rightFile).readBytes(), der.enPantalla())
    }

    @Test
    fun seReconoceSiUnaImagenTieneColor() {
        val poster = BitmapFactory.decodeFile(poster().path)
        assertTrue(Ink.colorful(poster))
        // Una pintura a tinta sobre papel envejecido no cuenta como imagen en color.
        val painting = BitmapFactory.decodeFile(pintura().path)
        assertFalse(Ink.colorful(painting))
        poster.recycle()
        painting.recycle()
    }

    // ------------------------------------------------------------ Identificar

    @Test
    fun identificarMuestraUnNumeroEnCadaCuadroYLuegoSeReponeLoQueHabia() = runBlocking {
        casa()
        // El izquierdo ya tenía una imagen puesta desde la app.
        val before = Lab.archivo("antes.jpg", Img.liso(1080, 1530, Img.VERDE))
        val cfg = Store.load(ctx)
        val left = cfg.frames.first { it.id == "izq" }
        Assistant.send(ctx, listOf(Pair(left, Pending(bandeja(before, "Antes"), before, 0.5f, 0.5f, 1f)))) { }
        assertEquals(1, History.list(ctx, "izq").size)
        val shownBefore = izq.enPantalla()

        val message = Assistant.identify(ctx) { }
        assertTrue(message, message.startsWith("Tarjeta con su número en 3 cuadro(s)."))
        assertEquals(2, izq.uploads().size)
        assertEquals(1, der.uploads().size)
        assertEquals(1, peq.uploads().size)
        // Cada tarjeta va a la medida de su cuadro: blanca, con la franja roja arriba y el número en negro.
        assertEquals(Pair(2160, 3060), Img.medida(der.enPantalla()))
        assertEquals(Pair(1200, 1600), Img.medida(peq.enPantalla()))
        for (frame in listOf(izq, der, peq)) {
            Img.exigir("${frame.name}: franja", Img.ROJO, Img.color(frame.enPantalla(), 0.5f, 0.008f), 30)
            Img.exigir("${frame.name}: fondo", Img.BLANCO, Img.color(frame.enPantalla(), 0.05f, 0.3f), 10)
        }
        // El «1» es el primero de la casa (el izquierdo) y el «3», el del despacho: no son la misma tarjeta.
        assertFalse(izq.enPantalla().contentEquals(der.enPantalla()))
        // La tarjeta no entra en las anteriores del cuadro.
        assertEquals(1, History.list(ctx, "izq").size)
        assertEquals(0, History.list(ctx, "der").size)
        assertTrue(Assistant.canRestore(ctx))

        // Volver a poner lo que había: solo en el que tenía algo enviado desde la app.
        val back = Assistant.restore(ctx) { }
        assertTrue(back, back.startsWith("Imagen anterior repuesta en 1 cuadro(s)."))
        assertEquals(3, izq.uploads().size)
        assertArrayEquals(shownBefore, izq.enPantalla())
        assertEquals(1, der.uploads().size)
        assertEquals(1, History.list(ctx, "izq").size)
    }

    @Test
    fun siUnCuadroNoRespondeAlIdentificarSeDiceCual() = runBlocking {
        casa()
        der.dormido = true
        val message = Assistant.identify(ctx) { }
        assertTrue(message, message.startsWith("Tarjeta con su número en 2; 1 no respondieron."))
        assertTrue(message, message.contains("Marco grande Der"))
        assertEquals(0, der.uploads().size)
        assertEquals(1, izq.uploads().size)
    }

    @Test
    fun laTarjetaDeIdentificarLlevaNumeroNombreYLugar() {
        val card = Ink.numberCard(2, "Marco grande Der", "Salón", 540, 765)
        assertEquals(540, card.width)
        assertEquals(765, card.height)
        guardar("tarjeta-identificar.png", card)
        // Franja roja arriba, fondo blanco y tinta negra en el centro (el número) y debajo (el nombre).
        Img.exigir("Franja", Img.ROJO, Img.color(card, 0.5f, 0.01f), 2)
        Img.exigir("Fondo", Img.BLANCO, Img.color(card, 0.03f, 0.2f), 2)
        val px = IntArray(540 * 765)
        card.getPixels(px, 0, 540, 0, 0, 540, 765)
        var number = 0
        var name = 0
        var place = 0
        for (y in 0 until 765) {
            for (x in 0 until 540) {
                val dark = Color.red(px[y * 540 + x]) < 80 && Color.green(px[y * 540 + x]) < 80
                if (dark && y in 230..500) number++
                if (dark && y in 535..592) name++
                if (dark && y in 598..640) place++
            }
        }
        assertTrue("El número ocupa el centro ($number puntos)", number > 8000)
        assertTrue("El nombre va debajo ($name puntos)", name > 600)
        assertTrue("Y el lugar, más abajo ($place puntos)", place > 100)
        card.recycle()

        // Un número de dos cifras y un nombre larguísimo se encogen hasta caber: los bordes quedan libres.
        val wide = Ink.numberCard(12, "Cuadro del pasillo de la entrada, el que está junto a la puerta", "Pasillo · Pared de la entrada", 300, 400)
        for (y in 12 until 400) {
            assertEquals("Borde izquierdo libre en la fila $y", Color.WHITE, wide.getPixel(1, y))
            assertEquals("Borde derecho libre en la fila $y", Color.WHITE, wide.getPixel(298, y))
        }
        wide.recycle()
    }

    @Test
    fun unDibujoSobreFondoBlancoSaleIgualYSinRecortar() {
        // Trazo negro sobre blanco, con un palo que cruza casi todo el alto: ni se recorta ni se parte.
        val bitmap = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint()
        paint.color = Color.BLACK
        canvas.drawRect(Rect(100, 100, 500, 160), paint)
        canvas.drawRect(Rect(270, 160, 330, 700), paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        val file = Lab.archivo("te.png", out.toByteArray())
        val scan = examen(file)
        assertTrue("Sin montaje no hay recorte: ${scan.box}", scan.box.isFull())

        val spec = InkSpec(margin = 0f)
        val result = Ink.render(file, scan, spec, 600, 800, true) ?: throw AssertionError("No se pudo preparar")
        val all = mezclaEn(result.bitmap, 0, 0, 600, 800)
        assertEquals(0f, all[3], 0f)
        assertEquals(0f, all[2], 0f)
        cerca("La tinta ocupa lo mismo", (400f * 60f + 60f * 540f) / (600f * 800f), all[0], 0.004f)
        assertEquals("Negro macizo en el travesaño", 1f, mezclaEn(result.bitmap, 110, 110, 490, 150)[0], 0f)
        assertEquals("Negro macizo en el palo", 1f, mezclaEn(result.bitmap, 280, 200, 320, 690)[0], 0f)
        assertEquals("Blanco limpio arriba", 1f, mezclaEn(result.bitmap, 0, 0, 600, 90)[1], 0f)
        assertEquals("Blanco limpio a la izquierda del palo", 1f, mezclaEn(result.bitmap, 0, 170, 260, 800)[1], 0f)
        assertEquals(0, result.seals)
        result.bitmap.recycle()

        // Una foto con borde blanco, en cambio, sí es un objeto sobre un fondo: se recorta a la foto.
        val framed = Bitmap.createBitmap(800, 1000, Bitmap.Config.ARGB_8888)
        val other = Canvas(framed)
        other.drawColor(Color.WHITE)
        paint.color = Color.rgb(90, 120, 150)
        other.drawRect(Rect(100, 150, 700, 850), paint)
        val bytes = ByteArrayOutputStream()
        framed.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        framed.recycle()
        val box = examen(Lab.archivo("con-borde.png", bytes.toByteArray())).box
        cerca("Foto con borde: izquierda de $box", 0.125f, box.left, 0.025f)
        cerca("Foto con borde: arriba de $box", 0.15f, box.top, 0.025f)
        cerca("Foto con borde: derecha de $box", 0.875f, box.right, 0.025f)
        cerca("Foto con borde: abajo de $box", 0.85f, box.bottom, 0.025f)
    }
}
