package app.cuadrosvivos.pruebas

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.SceneEntry
import app.cuadrosvivos.data.Scenes
import app.cuadrosvivos.data.Schedule
import app.cuadrosvivos.data.Schedules
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Look
import app.cuadrosvivos.engine.Looks
import app.cuadrosvivos.frame.History
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Lo que la app guarda en el móvil: configuración, registro, biblioteca, escenas, programación e historial. */
@RunWith(AndroidJUnit4::class)
class AlmacenTest {
    private val ctx get() = Lab.ctx

    @Before
    fun limpiar() {
        Lab.reset()
    }

    // ------------------------------------------------------------ Configuración y registro

    @Test
    fun sinConfiguracionGuardadaSeArrancaConLaDeFabrica() {
        assertEquals(Config(), Store.load(ctx))
    }

    @Test
    fun losCambiosDeConfiguracionPersisten() {
        val a = Frame("a", "Izquierda", "192.168.1.10")
        val b = Frame("b", "Derecha", "192.168.1.11")
        val saved = Store.update(ctx) { it.copy(frames = listOf(a, b), geminiKey = "clave", variants = 2) }
        assertEquals(saved, Store.load(ctx))
        assertEquals(2, Store.load(ctx).frames.size)

        // Cambiar un cuadro no toca al otro ni al resto de la configuración.
        Store.updateFrame(ctx, "b") { it.copy(battery = 55, bleMac = "AA:BB:CC:DD:EE:FF") }
        val after = Store.load(ctx)
        assertEquals(a, after.frames[0])
        assertEquals(55, after.frames[1].battery)
        assertEquals("AA:BB:CC:DD:EE:FF", after.frames[1].bleMac)
        assertEquals("clave", after.geminiKey)
        assertEquals(2, after.variants)

        // Un cuadro que no existe no cambia nada.
        Store.updateFrame(ctx, "no-existe") { it.copy(name = "x") }
        assertEquals(after, Store.load(ctx))
    }

    @Test
    fun unaConfiguracionCorruptaNoRompeLaApp() {
        File(ctx.filesDir, "config.json").writeText("{esto no es json")
        assertEquals(Config(), Store.load(ctx))
        // Y se puede volver a guardar encima.
        Store.update(ctx) { it.copy(geminiKey = "nueva") }
        assertEquals("nueva", Store.load(ctx).geminiKey)
    }

    @Test
    fun elRegistroMuestraLoUltimoPrimeroYNoCreceSinLimite() {
        assertEquals("", Store.readLog(ctx))
        Store.log(ctx, "primera línea")
        Store.log(ctx, "segunda línea")
        val lines = Store.readLog(ctx).lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].endsWith("segunda línea"))
        assertTrue(lines[1].endsWith("primera línea"))

        val filler = "x".repeat(100)
        for (i in 0 until 1500) Store.log(ctx, "línea $i $filler")
        val file = File(ctx.filesDir, "log.txt")
        assertTrue("El registro ocupa ${file.length()} bytes", file.length() < 80_000L)
        val recent = Store.readLog(ctx).lines()
        assertTrue(recent.size <= 150)
        assertTrue(recent[0].contains("línea 1499 "))
    }

    // ------------------------------------------------------------ Biblioteca

    @Test
    fun laBibliotecaGuardaEtiquetaYOrdenaPorLoMasReciente() {
        assertTrue(Gallery.list(ctx).isEmpty())
        val first = Gallery.addBytes(ctx, Img.liso(300, 400, Img.ROJO), "Primera")
        val second = Gallery.addBytes(ctx, Img.liso(300, 400, Img.VERDE), "Segunda")
        val third = Gallery.addStream(ctx, Img.liso(300, 400, Img.AZUL).inputStream(), "Tercera")

        val list = Gallery.list(ctx)
        assertEquals(listOf("Tercera", "Segunda", "Primera"), list.map { it.label })
        assertEquals(third, list[0].file)
        assertTrue(Gallery.contains(ctx, first))
        assertTrue(Gallery.contains(ctx, second))
        Img.exigir("La imagen guardada", Img.AZUL, Img.color(third.readBytes(), 0.5f, 0.5f))

        Gallery.delete(ctx, second)
        assertEquals(listOf("Tercera", "Primera"), Gallery.list(ctx).map { it.label })
        assertFalse(second.exists())
        assertFalse("La etiqueta se borra con la imagen", File(second.path + ".txt").exists())
    }

    @Test
    fun laBibliotecaNoBorraFicherosAjenos() {
        val outside = Lab.archivo("ajeno.jpg", Img.liso(200, 200, Img.ROJO))
        assertFalse(Gallery.contains(ctx, outside))
        Gallery.delete(ctx, outside)
        assertTrue("Solo puede borrar lo que está en la biblioteca", outside.exists())
    }

    @Test
    fun muchasImagenesSeguidasNoSePisanEntreSi() {
        val bytes = Img.liso(64, 64, Img.ROJO)
        val names = HashSet<String>()
        for (i in 0 until 60) names.add(Gallery.addBytes(ctx, bytes, "Imagen $i").name)
        assertEquals(60, names.size)
        val list = Gallery.list(ctx)
        assertEquals(60, list.size)
        assertEquals("La última añadida va primero", "Imagen 59", list[0].label)
        assertEquals("Imagen 0", list[59].label)
    }

    @Test
    fun copiarALaBibliotecaNoDuplicaLaMismaImagen() {
        val source = Lab.archivo("descargada.jpg", Img.liso(600, 800, Img.MAGENTA))
        val copy = Gallery.addCopy(ctx, source, "Póster de Dune")
        assertTrue(Gallery.contains(ctx, copy))
        assertNotEquals(source, copy)
        assertArrayEquals(source.readBytes(), copy.readBytes())

        // Enviar otra vez la misma imagen (o a un segundo cuadro) no añade otra copia.
        assertEquals(copy, Gallery.addCopy(ctx, source, "Póster de Dune"))
        assertEquals(1, Gallery.list(ctx).size)
        // Una imagen que ya es de la biblioteca se devuelve tal cual.
        assertEquals(copy, Gallery.addCopy(ctx, copy, "Otra etiqueta"))
        assertEquals(1, Gallery.list(ctx).size)
        // Otra imagen distinta sí se añade.
        val other = Lab.archivo("otra.jpg", Img.liso(700, 900, Img.CIAN))
        Gallery.addCopy(ctx, other, "Póster de Alien")
        assertEquals(2, Gallery.list(ctx).size)
    }

    // ------------------------------------------------------------ Escenas

    @Test
    fun unaEscenaGuardaSusPropiasCopiasDeLasImagenes() {
        val red = Lab.archivo("rojo.jpg", Img.liso(600, 800, Img.ROJO))
        val blue = Lab.archivo("azul.jpg", Img.liso(600, 800, Img.AZUL))
        Scenes.save(ctx, "Navidad", listOf(SceneEntry("izq", red, 0.3f, 0.6f, 1.5f), SceneEntry("der", blue, 0.5f, 0.5f, 1f)))
        // Aunque las originales desaparezcan (la caché se limpia), la escena sigue entera.
        red.delete()
        blue.delete()

        val scenes = Scenes.list(ctx)
        assertEquals(1, scenes.size)
        val scene = scenes[0]
        assertEquals("Navidad", scene.name)
        assertEquals(2, scene.entries.size)
        val left = scene.entries.first { it.frameId == "izq" }
        assertEquals(0.3f, left.cx, 0.0001f)
        assertEquals(0.6f, left.cy, 0.0001f)
        assertEquals(1.5f, left.zoom, 0.0001f)
        assertTrue(left.file.exists())
        Img.exigir("Imagen del cuadro izquierdo", Img.ROJO, Img.color(left.file.readBytes(), 0.5f, 0.5f))
        val right = scene.entries.first { it.frameId == "der" }
        Img.exigir("Imagen del cuadro derecho", Img.AZUL, Img.color(right.file.readBytes(), 0.5f, 0.5f))
    }

    @Test
    fun lasEscenasSeListanPorNombreYSeRecuperanAlNombrarlas() {
        val image = Lab.archivo("img.jpg", Img.liso(300, 400, Img.VERDE))
        val entry = listOf(SceneEntry("izq", image, 0.5f, 0.5f, 1f))
        Scenes.save(ctx, "verano", entry)
        Scenes.save(ctx, "Navidad", entry)
        Scenes.save(ctx, "Cumpleaños", entry)
        assertEquals(listOf("Cumpleaños", "Navidad", "verano"), Scenes.list(ctx).map { it.name })

        assertEquals("Navidad", Scenes.match(ctx, "Pon la escena Navidad")?.name)
        assertEquals("verano", Scenes.match(ctx, "aplica la escena de VERANO en casa")?.name)
        // Sin decir «escena» es una petición normal, aunque coincida el nombre.
        assertNull(Scenes.match(ctx, "pon algo de Navidad"))
        assertNull(Scenes.match(ctx, "pon la escena Halloween"))

        val navidad = Scenes.list(ctx).first { it.name == "Navidad" }
        Scenes.delete(ctx, navidad.id)
        assertEquals(listOf("Cumpleaños", "verano"), Scenes.list(ctx).map { it.name })
        assertNull(Scenes.match(ctx, "pon la escena Navidad"))
    }

    @Test
    fun unaEscenaALaQueLeFaltaUnaImagenSigueSirviendoParaElResto() {
        val image = Lab.archivo("img.jpg", Img.liso(300, 400, Img.VERDE))
        Scenes.save(ctx, "Incompleta", listOf(SceneEntry("izq", image, 0.5f, 0.5f, 1f), SceneEntry("der", image, 0.5f, 0.5f, 1f)))
        val scene = Scenes.list(ctx)[0]
        scene.entries[1].file.delete()
        val again = Scenes.list(ctx)[0]
        assertEquals(1, again.entries.size)
        assertEquals("izq", again.entries[0].frameId)
    }

    // ------------------------------------------------------------ Programación

    @Test
    fun cadaEscenaTieneUnaSolaProgramacion() {
        assertTrue(Schedules.load(ctx).isEmpty())
        Schedules.set(ctx, Schedule("navidad", 8, 0, "all"))
        Schedules.set(ctx, Schedule("verano", 21, 30, "weekend"))
        // Volver a programar la misma escena sustituye la anterior.
        Schedules.set(ctx, Schedule("navidad", 7, 15, "weekdays", "2026-12-01"))

        val list = Schedules.load(ctx)
        assertEquals(2, list.size)
        val navidad = list.first { it.sceneId == "navidad" }
        assertEquals(7, navidad.hour)
        assertEquals(15, navidad.minute)
        assertEquals("weekdays", navidad.days)
        assertEquals("2026-12-01", navidad.lastRun)
        assertEquals(Schedule("verano", 21, 30, "weekend"), list.first { it.sceneId == "verano" })

        Schedules.remove(ctx, "navidad")
        assertEquals(listOf("verano"), Schedules.load(ctx).map { it.sceneId })
    }

    @Test
    fun quedaConstanciaDeLaUltimaComprobacionAutomatica() {
        assertEquals(0L, Schedules.lastChecked(ctx))
        val before = System.currentTimeMillis()
        Schedules.markChecked(ctx)
        assertTrue(Schedules.lastChecked(ctx) >= before)
    }

    // ------------------------------------------------------------ Historial y ajuste

    @Test
    fun elHistorialGuardaLasCincoUltimasDeCadaCuadro() {
        val colors = listOf(Img.ROJO, Img.VERDE, Img.AZUL, Img.AMARILLO, Img.MAGENTA, Img.CIAN, Img.NEGRO)
        for (c in colors) {
            History.add(ctx, "izq", Img.liso(120, 170, c))
            Thread.sleep(5)
        }
        History.add(ctx, "der", Img.liso(120, 170, Img.BLANCO))

        val left = History.list(ctx, "izq")
        assertEquals(5, left.size)
        // De la más reciente a la más antigua; las dos primeras que se enviaron ya no están.
        val expected = listOf(Img.NEGRO, Img.CIAN, Img.MAGENTA, Img.AMARILLO, Img.AZUL)
        for (i in expected.indices) {
            Img.exigir("Historial, posición $i", expected[i], Img.color(left[i].readBytes(), 0.5f, 0.5f))
        }
        assertEquals("Cada cuadro tiene su historial", 1, History.list(ctx, "der").size)
        assertTrue(History.list(ctx, "otro").isEmpty())
    }

    @Test
    fun elUltimoAjusteDeImagenSeRecuerda() {
        Looks.load(ctx)
        assertEquals("De fábrica, +10 % de saturación y contraste", Look(1.1f, 1.1f, 0f), Looks.current)

        Looks.save(ctx, Look(1.3f, 0.9f, 0.1f))
        assertEquals(Look(1.3f, 0.9f, 0.1f), Looks.current)
        val cfg = Store.load(ctx)
        assertEquals(1.3f, cfg.lookSaturation, 0.0001f)
        assertEquals(0.9f, cfg.lookContrast, 0.0001f)
        assertEquals(0.1f, cfg.lookBrightness, 0.0001f)

        // Al volver a abrir la app se parte de ese ajuste.
        Looks.current = Look(1f, 1f, 0f)
        Looks.load(ctx)
        assertEquals(Look(1.3f, 0.9f, 0.1f), Looks.current)
    }

    // ------------------------------------------------------------ Caché

    @Test
    fun laLimpiezaSoloQuitaDescargasTemporalesAntiguas() {
        val old = System.currentTimeMillis() - 25L * 60L * 60L * 1000L
        val names = listOf("cand_1.img", "th_1.img", "gen_1.img", "dev_abc_foto.jpg", "update.apk")
        for (n in names) {
            val f = File(ctx.cacheDir, n)
            f.writeBytes(ByteArray(10))
            assertTrue(f.setLastModified(old))
        }
        val fresh = File(ctx.cacheDir, "cand_reciente.img")
        fresh.writeBytes(ByteArray(10))

        Assistant.clearCache(ctx)

        assertFalse(File(ctx.cacheDir, "cand_1.img").exists())
        assertFalse(File(ctx.cacheDir, "th_1.img").exists())
        assertFalse(File(ctx.cacheDir, "gen_1.img").exists())
        assertTrue("Lo leído de los cuadros no se toca", File(ctx.cacheDir, "dev_abc_foto.jpg").exists())
        assertTrue(File(ctx.cacheDir, "update.apk").exists())
        assertTrue("Lo descargado hoy se conserva", fresh.exists())
        assertNotNull(ctx.cacheDir.listFiles())
    }
}
