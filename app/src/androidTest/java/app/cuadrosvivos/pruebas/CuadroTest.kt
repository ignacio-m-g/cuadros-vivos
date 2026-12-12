package app.cuadrosvivos.pruebas

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.frame.FrameClient
import app.cuadrosvivos.frame.History
import app.cuadrosvivos.frame.Pusher
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/** Conversación con un cuadro (simulado) por su API local: estado, subida, mostrar, galerías y rotación. */
@RunWith(AndroidJUnit4::class)
class CuadroTest {
    private val ctx get() = Lab.ctx
    private lateinit var cuadro: FakeFrame

    @Before
    fun preparar() {
        Lab.reset()
        cuadro = FakeFrame("Marco grande Izq")
    }

    @After
    fun recoger() {
        cuadro.apagar()
    }

    /** Da de alta el cuadro simulado tal como queda al añadirlo a mano: sin medidas y sin Bluetooth. */
    private fun alta(): Frame {
        val frame = Frame("izq-1234", cuadro.name, cuadro.address)
        Lab.configurar(listOf(frame))
        return frame
    }

    // ------------------------------------------------------------ API del cuadro

    @Test
    fun elCuadroInformaDeSuEstado() {
        cuadro.battery = 64
        val info = FrameClient(cuadro.address).deviceInfo()
        assertNotNull(info)
        assertEquals("Marco grande Izq", info!!.optString("name"))
        assertEquals(2160, info.optInt("width"))
        assertEquals(3060, info.optInt("height"))
        assertEquals(64, info.optInt("battery"))
        assertNotNull("La consulta rápida del barrido de red", FrameClient(cuadro.address).quickInfo())
        assertNotNull("Con espacios alrededor de la dirección", FrameClient("  " + cuadro.address + " ").deviceInfo())
    }

    @Test
    fun loQueNoEsUnCuadroNoSeTomaPorUno() {
        cuadro.impostor = true
        assertNull("Otro aparato en esa dirección", FrameClient(cuadro.address).deviceInfo())
        assertNull("Nadie en esa dirección", FrameClient(Lab.direccionMuerta()).deviceInfo())
        assertNull(FrameClient("esto no es una dirección").deviceInfo())
        assertNull(FrameClient("").deviceInfo())
        assertNull(FrameClient("192.168.1.50:99999").deviceInfo())
        assertFalse(FrameClient("").upload(ByteArray(10), "x.jpg", true))
        assertFalse(FrameClient("").show("/gallerys/default/x.jpg"))
        assertTrue(FrameClient("").galleries().isEmpty())
    }

    @Test
    fun laImagenSeSubeIntactaYSoloSeMuestraSiSePide() {
        val client = FrameClient(cuadro.address)
        val jpeg = Img.liso(1200, 1600, Img.ROJO)

        assertTrue(client.upload(jpeg, "foto.jpg", false))
        assertArrayEquals("El cuadro guarda exactamente lo enviado", jpeg, cuadro.files["/gallerys/default/foto.jpg"])
        val hit = cuadro.uploads().single()
        assertEquals("POST", hit.method)
        assertEquals("foto.jpg", hit.query["filename"])
        assertEquals("default", hit.query["gallery"])
        assertEquals("0", hit.query["show_now"])
        assertEquals("Subir sin mostrar no cambia lo que hay en pantalla", "", cuadro.shown)

        assertTrue(client.upload(jpeg, "otra.jpg", true))
        assertEquals("1", cuadro.uploads().last().query["show_now"])
        assertEquals("/gallerys/default/otra.jpg", cuadro.shown)

        assertTrue(client.upload(jpeg, "r_000.jpg", false, "rotacion"))
        assertTrue(cuadro.files.containsKey("/gallerys/rotacion/r_000.jpg"))

        cuadro.failUpload = true
        assertFalse(client.upload(jpeg, "x.jpg", false))
    }

    @Test
    fun seOrdenaMostrarUnaImagenYaGuardada() {
        val client = FrameClient(cuadro.address)
        assertTrue(client.upload(Img.liso(1200, 1600, Img.AZUL), "foto.jpg", false))

        assertTrue(client.show("/gallerys/default/foto.jpg"))
        assertEquals("/gallerys/default/foto.jpg", cuadro.shown)
        val json = cuadro.shows().single().json
        assertNotNull(json)
        assertEquals(0, json!!.getInt("play_type"))
        assertEquals("/gallerys/default/foto.jpg", json.getString("image"))

        assertFalse("Una imagen que el cuadro no tiene", client.show("/gallerys/default/no-existe.jpg"))
        cuadro.failShow = true
        assertFalse(client.show("/gallerys/default/foto.jpg"))
    }

    @Test
    fun lasGaleriasSeListanSeVacianYSePonenARotar() {
        val client = FrameClient(cuadro.address)
        val bytes = Img.liso(800, 1000, Img.VERDE)
        cuadro.guardar("default", "a.jpg", bytes, 100L)
        cuadro.guardar("viajes", "playa.jpg", bytes, 300L)
        cuadro.guardar("viajes", "monte.jpg", bytes, 200L)

        assertEquals(listOf("default", "viajes"), client.galleries())
        assertEquals(listOf(Pair("monte.jpg", 200L), Pair("playa.jpg", 300L)), client.images("viajes", 60))
        assertEquals(1, client.images("viajes", 1).size)
        assertTrue(client.images("no-existe", 60).isEmpty())

        // Vaciar: se borra la galería y se vuelve a crear, en ese orden.
        assertTrue(client.resetGallery("viajes"))
        assertTrue(client.images("viajes", 60).isEmpty())
        assertEquals(listOf("default", "viajes"), client.galleries())
        val calls = cuadro.hits.filter { it.path == "/gallery" && it.method != "GET" }.map { it.method + " " + it.query["name"] }
        assertEquals(listOf("DELETE viajes", "PUT viajes"), calls)
        assertTrue("Lo de las demás galerías no se toca", cuadro.files.containsKey("/gallerys/default/a.jpg"))

        // Rotación: el cuadro cambia solo entre las imágenes de la galería.
        assertTrue(client.upload(bytes, "r_000.jpg", false, "viajes"))
        assertTrue(client.showGallery("viajes", 3600))
        val json = cuadro.shows().last().json
        assertEquals(1, json!!.getInt("play_type"))
        assertEquals("viajes", json.getString("gallery"))
        assertEquals(3600, json.getInt("duration"))
        assertEquals(1, cuadro.playType)
        assertFalse("Una galería que no existe", client.showGallery("fantasma", 3600))
    }

    @Test
    fun seDescarganYSeBorranImagenesDelCuadro() {
        val client = FrameClient(cuadro.address)
        val bytes = Img.liso(1200, 1600, Img.AZUL)
        cuadro.guardar("default", "f1.jpg", bytes)

        assertArrayEquals(bytes, client.fetchImage("/gallerys/default/f1.jpg"))
        assertArrayEquals("Sin la barra inicial también", bytes, client.fetchImage("gallerys/default/f1.jpg"))
        assertNull(client.fetchImage("/gallerys/default/no-existe.jpg"))
        cuadro.guardar("default", "mini.jpg", ByteArray(500) { 1 })
        assertNull("Una respuesta diminuta no es una imagen", client.fetchImage("/gallerys/default/mini.jpg"))

        client.delete("f1.jpg")
        assertFalse(cuadro.files.containsKey("/gallerys/default/f1.jpg"))
        assertNull(client.fetchImage("/gallerys/default/f1.jpg"))
    }

    // ------------------------------------------------------------ Despertar, comprobar y enviar

    @Test
    fun comprobarUnCuadroLeeSusMedidasSuBateriaYLoQueMuestra(): Unit = runBlocking {
        val frame = alta()
        val showing = Img.liso(1200, 1600, Img.VERDE)
        cuadro.shown = cuadro.guardar("default", "f1.jpg", showing)
        cuadro.battery = 41

        assertEquals("Marco grande Izq: OK · 2160x3060 · batería 41% · EL285TR1", Pusher.probe(ctx, frame))

        val saved = Store.load(ctx).frames[0]
        assertEquals(2160, saved.width)
        assertEquals(3060, saved.height)
        assertEquals(41, saved.battery)
        assertArrayEquals("La miniatura es lo que el cuadro tiene en pantalla", showing, Pusher.thumbFile(ctx, frame.id).readBytes())
        assertTrue(Lab.registro().contains("Marco grande Izq deviceInfo"))
    }

    @Test
    fun unCuadroQueNoRespondeSeDaPorPerdidoSinColgarLaApp(): Unit = runBlocking {
        val frame = Frame("apagado", "Marco apagado", Lab.direccionMuerta())
        Lab.configurar(listOf(frame))
        val started = System.currentTimeMillis()

        assertEquals("Marco apagado: no responde", Pusher.probe(ctx, frame))
        assertNull(Pusher.stage(ctx, frame, Img.liso(200, 300, Img.ROJO)))
        assertTrue(Pusher.listImages(ctx, frame).isEmpty())

        val seconds = (System.currentTimeMillis() - started) / 1000L
        assertTrue("Tardó $seconds s en darlo por perdido", seconds < 90L)
        assertTrue(Lab.registro().contains("Marco apagado"))
        assertEquals("No se inventa una MAC Bluetooth", "", Store.load(ctx).frames[0].bleMac)
    }

    @Test
    fun elEnvioEnDosFasesDejaLaImagenYLuegoLaMuestra(): Unit = runBlocking {
        val frame = alta()
        val jpeg = Img.liso(2160, 3060, Img.ROJO)

        val name = Pusher.stage(ctx, frame, jpeg)
        assertNotNull(name)
        assertTrue("Nombre del fichero en el cuadro: $name", Regex("cv_\\d+_izq-\\.jpg").matches(name!!))
        assertArrayEquals(jpeg, cuadro.files["/gallerys/default/$name"])
        assertEquals("0", cuadro.uploads().single().query["show_now"])
        assertEquals("Tras la primera fase el cuadro aún no cambia", "", cuadro.shown)
        assertEquals("", Store.load(ctx).frames[0].lastFile)
        assertEquals("Las medidas se aprenden al contactar", 2160, Store.load(ctx).frames[0].width)

        assertTrue(Pusher.reveal(ctx, frame, name, jpeg))
        assertEquals("/gallerys/default/$name", cuadro.shown)
        assertEquals(1, cuadro.shows().size)
        assertEquals(name, Store.load(ctx).frames[0].lastFile)
        assertArrayEquals(jpeg, Pusher.thumbFile(ctx, frame.id).readBytes())
        assertEquals(1, History.list(ctx, frame.id).size)
        assertTrue(Lab.registro().contains("Marco grande Izq: imagen mostrada"))
    }

    @Test
    fun alEnviarOtraImagenSeBorraLaAnteriorDelCuadro(): Unit = runBlocking {
        val frame = alta()
        val red = Img.liso(1200, 1600, Img.ROJO)
        val blue = Img.liso(1200, 1600, Img.AZUL)

        val first = Pusher.stage(ctx, frame, red)
        assertNotNull(first)
        assertTrue(Pusher.reveal(ctx, frame, first!!, red))
        // El nombre lleva el segundo del envío: se espera para que el siguiente sea distinto.
        Thread.sleep(1100L)
        val current = Store.load(ctx).frames[0]
        val second = Pusher.stage(ctx, current, blue)
        assertNotNull(second)
        assertNotEquals(first, second)
        assertTrue(Pusher.reveal(ctx, current, second!!, blue))

        assertFalse("La anterior se borra para no llenar la memoria del cuadro", cuadro.files.containsKey("/gallerys/default/$first"))
        assertEquals("/gallerys/default/$second", cuadro.shown)
        Img.exigir("En pantalla", Img.AZUL, Img.color(cuadro.enPantalla(), 0.5f, 0.5f))
        assertEquals("Las dos quedan en el historial del cuadro", 2, History.list(ctx, frame.id).size)
        Img.exigir("Miniatura", Img.AZUL, Img.color(Pusher.thumbFile(ctx, frame.id).readBytes(), 0.5f, 0.5f))
    }

    @Test
    fun siLaOrdenDeMostrarFallaSeReenviaLaImagenDirectamente(): Unit = runBlocking {
        val frame = alta()
        val jpeg = Img.liso(1200, 1600, Img.AMARILLO)
        val name = Pusher.stage(ctx, frame, jpeg)
        assertNotNull(name)
        cuadro.failShow = true

        assertTrue(Pusher.reveal(ctx, frame, name!!, jpeg))

        assertEquals(2, cuadro.uploads().size)
        assertEquals("1", cuadro.uploads().last().query["show_now"])
        assertEquals("/gallerys/default/$name", cuadro.shown)
        assertEquals(name, Store.load(ctx).frames[0].lastFile)
        assertTrue(Lab.registro().contains("la orden de mostrar falló"))
    }

    @Test
    fun siElCuadroRechazaLaImagenNoSeDaPorEnviada(): Unit = runBlocking {
        val frame = alta()
        val jpeg = Img.liso(1200, 1600, Img.AMARILLO)
        cuadro.failUpload = true
        cuadro.failShow = true

        assertNull(Pusher.stage(ctx, frame, jpeg))
        assertFalse(Pusher.reveal(ctx, frame, "cv_1_izq-.jpg", jpeg))

        assertEquals("", Store.load(ctx).frames[0].lastFile)
        assertFalse(Pusher.thumbFile(ctx, frame.id).exists())
        assertTrue(History.list(ctx, frame.id).isEmpty())
        assertTrue(Lab.registro().contains("fallo al subir la imagen"))
        assertTrue(Lab.registro().contains("no se pudo mostrar la imagen"))
    }

    @Test
    fun seListanLasImagenesGuardadasEnElCuadro(): Unit = runBlocking {
        val frame = alta()
        val bytes = Img.liso(1200, 1600, Img.CIAN)
        cuadro.guardar("default", "f1.jpg", bytes, 100L)
        cuadro.guardar("viajes", "playa.jpg", bytes, 300L)

        val list = Pusher.listImages(ctx, frame)
        assertEquals(setOf(Pair("/gallerys/default/f1.jpg", 100L), Pair("/gallerys/viajes/playa.jpg", 300L)), list.toSet())
        assertArrayEquals(bytes, Pusher.fetch(frame, "/gallerys/viajes/playa.jpg"))
        assertTrue(Lab.registro().contains("2 imágenes guardadas en el cuadro"))
    }

    @Test
    fun laRotacionSustituyeALaAnteriorYLaPoneEnMarcha(): Unit = runBlocking {
        val frame = alta()
        cuadro.guardar("rotacion", "vieja.jpg", Img.liso(1200, 1600, Img.NEGRO))
        val photos = listOf(Img.liso(1200, 1600, Img.ROJO), Img.liso(1200, 1600, Img.VERDE), Img.liso(1200, 1600, Img.AZUL))
        val said = ArrayList<String>()

        // La segunda foto no se puede componer: se salta y el resto sigue.
        val uploaded = Pusher.rotation(ctx, frame, 3, 7200, { i -> if (i == 1) null else photos[i] }, { said.add(it) })

        assertEquals(2, uploaded)
        assertFalse("Las fotos de la rotación anterior desaparecen", cuadro.files.containsKey("/gallerys/rotacion/vieja.jpg"))
        assertArrayEquals(photos[0], cuadro.files["/gallerys/rotacion/r_000.jpg"])
        assertFalse(cuadro.files.containsKey("/gallerys/rotacion/r_001.jpg"))
        assertArrayEquals(photos[2], cuadro.files["/gallerys/rotacion/r_002.jpg"])
        assertEquals(1, cuadro.playType)
        assertEquals("rotacion", cuadro.playGallery)
        assertEquals(7200, cuadro.playSeconds)
        assertArrayEquals("La miniatura es la primera foto", photos[0], Pusher.thumbFile(ctx, frame.id).readBytes())
        assertEquals(3, said.size)
        assertTrue(said[0].contains("subiendo foto 1 de 3"))
        assertTrue(Lab.registro().contains("rotación de 2 fotos cada 7200 s: en marcha"))
    }

    @Test
    fun sinFotosValidasNoSeArrancaNingunaRotacion(): Unit = runBlocking {
        val frame = alta()
        val uploaded = Pusher.rotation(ctx, frame, 2, 3600, { null }, { })
        assertEquals(0, uploaded)
        assertTrue("No se manda la orden de rotar", cuadro.shows().isEmpty())
        assertFalse(Pusher.thumbFile(ctx, frame.id).exists())
    }
}
