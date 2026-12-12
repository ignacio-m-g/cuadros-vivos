package app.cuadrosvivos.pruebas

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.frame.FrameClient
import app.cuadrosvivos.frame.History
import app.cuadrosvivos.frame.Pusher
import app.cuadrosvivos.frame.WakeResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import java.util.concurrent.atomic.AtomicInteger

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
    fun cadaFalloDejaDichoSuMotivo() {
        val nobody = FrameClient(Lab.direccionMuerta())
        assertNull(nobody.deviceInfo())
        assertTrue("Motivo: ${nobody.lastError}", nobody.lastError.startsWith("no está en la red"))

        cuadro.impostor = true
        val other = FrameClient(cuadro.address)
        assertNull(other.deviceInfo())
        assertEquals("en esa dirección contesta algo que no es un cuadro", other.lastError)
        cuadro.impostor = false

        val client = FrameClient(cuadro.address)
        cuadro.failUpload = true
        assertFalse(client.upload(Img.liso(300, 400, Img.ROJO), "x.jpg", true))
        assertEquals("HTTP 500 sin espacio", client.lastError)
        cuadro.failUpload = false
        assertTrue(client.upload(Img.liso(300, 400, Img.ROJO), "x.jpg", true))
        assertEquals("Tras una llamada buena no queda motivo", "", client.lastError)
        assertTrue("Respuesta del cuadro: ${client.lastReply}", client.lastReply.contains("\"status\":100"))

        assertFalse(client.show("/gallerys/default/no-existe.jpg"))
        assertEquals("HTTP 404 imagen desconocida", client.lastError)
        assertEquals("dirección no válida", FrameClient("esto no es una dirección").also { it.deviceInfo() }.lastError)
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

    /** Da de alta el cuadro simulado con su Bluetooth y lo deja dormido, a la espera de un pulso. */
    private fun altaDormido(tardaMs: Long = 300L): Frame {
        val frame = Frame("izq-1234", cuadro.name, cuadro.address, "DA:13:09:00:00:02")
        Lab.configurar(listOf(frame))
        Lab.bluetooth(cuadro)
        cuadro.dormido = true
        cuadro.tardaEnDespertarMs = tardaMs
        return frame
    }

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
        assertFalse(Pusher.send(ctx, frame, Img.liso(200, 300, Img.ROJO)))
        assertNull(Pusher.listImages(ctx, frame))

        val seconds = (System.currentTimeMillis() - started) / 1000L
        assertTrue("Tardó $seconds s en darlo por perdido", seconds < 90L)
        assertTrue(Lab.registro().contains("Marco apagado"))
        assertEquals("No se inventa una MAC Bluetooth", "", Store.load(ctx).frames[0].bleMac)
    }

    @Test
    fun elEnvioSubeLaImagenYElCuadroLaMuestraDeUnaVez(): Unit = runBlocking {
        val frame = alta()
        val jpeg = Img.liso(2160, 3060, Img.ROJO)

        assertTrue(Pusher.send(ctx, frame, jpeg))

        // Una sola llamada al cuadro: subir y mostrar, la que admite desde el principio.
        val hit = cuadro.uploads().single()
        assertEquals("1", hit.query["show_now"])
        assertEquals("default", hit.query["gallery"])
        val name = hit.query["filename"] ?: ""
        assertTrue("Nombre del fichero en el cuadro: $name", Regex("cv_\\d+\\.jpg").matches(name))
        assertArrayEquals(jpeg, cuadro.files["/gallerys/default/$name"])
        assertEquals("/gallerys/default/$name", cuadro.shown)
        assertTrue("No se usa la orden de mostrar aparte", cuadro.shows().isEmpty())

        assertEquals(name, Store.load(ctx).frames[0].lastFile)
        assertEquals("Las medidas se aprenden al contactar", 2160, Store.load(ctx).frames[0].width)
        assertArrayEquals(jpeg, Pusher.thumbFile(ctx, frame.id).readBytes())
        assertEquals(1, History.list(ctx, frame.id).size)
        assertTrue(Lab.registro().contains("Marco grande Izq: imagen enviada"))
    }

    @Test
    fun alEnviarOtraImagenSeBorraLaAnteriorDelCuadro(): Unit = runBlocking {
        val frame = alta()
        val red = Img.liso(1200, 1600, Img.ROJO)
        val blue = Img.liso(1200, 1600, Img.AZUL)

        assertTrue(Pusher.send(ctx, frame, red))
        val first = Store.load(ctx).frames[0].lastFile
        // El nombre lleva el segundo del envío: se espera para que el siguiente sea distinto.
        Thread.sleep(1100L)
        assertTrue(Pusher.send(ctx, Store.load(ctx).frames[0], blue))
        val second = Store.load(ctx).frames[0].lastFile

        assertNotEquals(first, second)
        assertFalse("La anterior se borra para no llenar la memoria del cuadro", cuadro.files.containsKey("/gallerys/default/$first"))
        assertEquals("/gallerys/default/$second", cuadro.shown)
        Img.exigir("En pantalla", Img.AZUL, Img.color(cuadro.enPantalla(), 0.5f, 0.5f))
        assertEquals("Las dos quedan en el historial del cuadro", 2, History.list(ctx, frame.id).size)
        Img.exigir("Miniatura", Img.AZUL, Img.color(Pusher.thumbFile(ctx, frame.id).readBytes(), 0.5f, 0.5f))
    }

    @Test
    fun unCuadroDormidoSeDespiertaPorBluetoothAntesDeEnviar(): Unit = runBlocking {
        val frame = altaDormido(400L)
        val jpeg = Img.liso(1200, 1600, Img.VERDE)

        assertTrue(Pusher.send(ctx, frame, jpeg))

        assertEquals("Un solo pulso", 1, cuadro.pulsos.get())
        val hit = cuadro.uploads().single()
        assertTrue("La imagen sale cuando el cuadro ya está en la red", cuadro.enLaRedDesde > 0L && hit.at >= cuadro.enLaRedDesde)
        assertEquals("/gallerys/default/${hit.query["filename"]}", cuadro.shown)
        val log = Lab.registro()
        assertTrue(log.contains("Marco grande Izq: despertar por Bluetooth OK (visto en escaneo a -62 dBm; pulso 0x01-0x00 confirmado)"))
        assertTrue(log.contains("Marco grande Izq: en la Wi-Fi a los"))
    }

    @Test
    fun siYaEstaDespiertoNoSeTocaElBluetooth(): Unit = runBlocking {
        val frame = altaDormido()
        cuadro.dormido = false

        assertTrue(Pusher.send(ctx, frame, Img.liso(1200, 1600, Img.VERDE)))

        assertEquals(0, cuadro.intentosDeBluetooth.get())
        assertFalse(Lab.registro().contains("despertar por Bluetooth"))
    }

    @Test
    fun siElBluetoothFallaSeInsisteHastaDespertarlo(): Unit = runBlocking {
        val frame = altaDormido(200L)
        cuadro.fallosDeBluetooth.set(2)

        assertTrue(Pusher.send(ctx, frame, Img.liso(1200, 1600, Img.AZUL)))

        assertEquals("Dos intentos fallidos y el bueno", 3, cuadro.intentosDeBluetooth.get())
        assertEquals(1, cuadro.pulsos.get())
        assertEquals(1, cuadro.uploads().size)
        val log = Lab.registro()
        assertTrue(log.contains("despertar por Bluetooth fallo (visto en escaneo a -62 dBm; no se pudo conectar (estado 147))"))
        assertTrue(log.contains("despertar por Bluetooth fallo (visto en escaneo a -62 dBm; no se pudo conectar (estado 147)) · intento 2"))
        assertTrue(log.contains("pulso 0x01-0x00 confirmado) · intento 3"))
    }

    @Test
    fun siElPulsoLlegaPeroElCuadroNoApareceSeRepite(): Unit = runBlocking {
        val frame = altaDormido(200L)
        cuadro.pulsosSinEfecto.set(1)

        assertTrue(Pusher.send(ctx, frame, Img.liso(1200, 1600, Img.AZUL)))

        assertEquals(2, cuadro.pulsos.get())
        assertEquals(1, cuadro.uploads().size)
    }

    @Test
    fun siNoHayFormaDeDespertarloSeExplicaElMotivo(): Unit = runBlocking {
        // El pulso llega pero el cuadro no aparece en la Wi-Fi.
        val frame = altaDormido()
        cuadro.sordo = true
        val started = System.currentTimeMillis()
        assertEquals(
            "Marco grande Izq: no responde · recibió el pulso Bluetooth pero no apareció en la Wi-Fi",
            Pusher.probe(ctx, frame),
        )
        assertTrue("Insiste más de una vez", cuadro.pulsos.get() >= 2)
        assertTrue(Lab.registro().contains("sigue sin contestar tras"))

        // El Bluetooth no llega a conectar y la señal es mala: se dice que hay que acercarse.
        cuadro.fallosDeBluetooth.set(99)
        cuadro.rssi = -91
        assertEquals(
            "Marco grande Izq: no responde · no se le pudo despertar por Bluetooth (señal muy débil, -91 dBm: acerca el móvil al cuadro)",
            Pusher.probe(ctx, frame),
        )
        assertFalse(Pusher.send(ctx, frame, Img.liso(200, 300, Img.ROJO)))
        assertTrue("Al cuadro no se le sube nada", cuadro.uploads().isEmpty())
        val seconds = (System.currentTimeMillis() - started) / 1000L
        assertTrue("Tardó $seconds s entre los tres intentos", seconds < 60L)
    }

    @Test
    fun conElBluetoothDelMovilApagadoNoSeInsiste(): Unit = runBlocking {
        val frame = altaDormido()
        val tries = AtomicInteger(0)
        Pusher.waker = { _, _, _ ->
            tries.incrementAndGet()
            WakeResult(false, "el Bluetooth del móvil está apagado", 0, true)
        }

        assertEquals(
            "Marco grande Izq: no responde · no se le puede despertar: el Bluetooth del móvil está apagado",
            Pusher.probe(ctx, frame),
        )
        assertEquals("Repetirlo no arreglaría nada", 1, tries.get())
    }

    @Test
    fun unaSubidaRechazadaSeReintenta(): Unit = runBlocking {
        val frame = alta()
        val jpeg = Img.liso(1200, 1600, Img.AMARILLO)
        cuadro.fallosDeSubida.set(1)

        assertTrue(Pusher.send(ctx, frame, jpeg))

        assertEquals(2, cuadro.uploads().size)
        assertTrue(cuadro.uploads().all { it.query["show_now"] == "1" })
        val name = cuadro.uploads().last().query["filename"]
        assertEquals("/gallerys/default/$name", cuadro.shown)
        assertEquals(name, Store.load(ctx).frames[0].lastFile)
        val log = Lab.registro()
        assertTrue("El motivo del fallo queda en el registro", log.contains("fallo al subir la imagen") && log.contains("HTTP 500 sin espacio"))
        assertTrue(log.contains("· al intento 2"))
    }

    @Test
    fun siSoloSePierdeLaRespuestaNoSeRepiteLaSubida(): Unit = runBlocking {
        val frame = alta()
        val jpeg = Img.liso(1200, 1600, Img.MAGENTA)
        cuadro.perderRespuesta = true

        assertTrue(Pusher.send(ctx, frame, jpeg))

        assertEquals("El cuadro no repinta dos veces", 1, cuadro.uploads().size)
        assertArrayEquals(jpeg, cuadro.enPantalla())
        assertEquals(cuadro.uploads()[0].query["filename"], Store.load(ctx).frames[0].lastFile)
        assertEquals(1, History.list(ctx, frame.id).size)
        assertTrue(Lab.registro().contains("el cuadro ya tiene puesta la imagen"))
    }

    @Test
    fun siElCuadroSeCaeAMitadDeLaSubidaSeLeDespiertaYSeRepite(): Unit = runBlocking {
        val frame = altaDormido(300L)
        cuadro.dormido = false
        cuadro.caerseAlSubir = true
        val jpeg = Img.liso(1200, 1600, Img.CIAN)

        assertTrue(Pusher.send(ctx, frame, jpeg))

        assertEquals("La subida cortada y la buena", 2, cuadro.uploads().size)
        assertEquals("Para la segunda hubo que despertarlo", 1, cuadro.pulsos.get())
        assertArrayEquals(jpeg, cuadro.enPantalla())
        val log = Lab.registro()
        assertTrue(log.contains("fallo al subir la imagen"))
        assertTrue(log.contains("despertar por Bluetooth OK"))
    }

    @Test
    fun siElCuadroRechazaLaImagenNoSeDaPorEnviada(): Unit = runBlocking {
        val frame = alta()
        val jpeg = Img.liso(1200, 1600, Img.AMARILLO)
        cuadro.failUpload = true

        assertFalse(Pusher.send(ctx, frame, jpeg))

        assertEquals("Lo intenta tres veces", 3, cuadro.uploads().size)
        assertEquals("", Store.load(ctx).frames[0].lastFile)
        assertFalse(Pusher.thumbFile(ctx, frame.id).exists())
        assertTrue(History.list(ctx, frame.id).isEmpty())
        assertTrue(Lab.registro().contains("fallo al subir la imagen"))
        assertTrue(Lab.registro().contains("no se pudo subir la imagen tras 3 intento(s)"))
    }

    @Test
    fun siSeCancelaMientrasElCuadroDespiertaNoSeLeEnviaNada(): Unit = runBlocking {
        val frame = altaDormido(2500L)
        val job = launch(Dispatchers.Default) { Pusher.send(ctx, frame, Img.liso(1200, 1600, Img.ROJO)) }
        delay(600L)
        job.cancelAndJoin()
        // Aunque después despierte, ya no hay envío en marcha.
        delay(2500L)

        assertEquals(1, cuadro.pulsos.get())
        assertTrue(cuadro.uploads().isEmpty())
        assertEquals("", cuadro.shown)
        assertEquals("", Store.load(ctx).frames[0].lastFile)
    }

    @Test
    fun seListanLasImagenesGuardadasEnElCuadro(): Unit = runBlocking {
        val frame = alta()
        val bytes = Img.liso(1200, 1600, Img.CIAN)
        cuadro.guardar("default", "f1.jpg", bytes, 100L)
        cuadro.guardar("viajes", "playa.jpg", bytes, 300L)

        val list = Pusher.listImages(ctx, frame)
        assertNotNull(list)
        assertEquals(setOf(Pair("/gallerys/default/f1.jpg", 100L), Pair("/gallerys/viajes/playa.jpg", 300L)), list!!.toSet())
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
        assertEquals("Se le dice por cuál empezar, como hace el componente oficial", "r_000.jpg", cuadro.shows().last().json!!.optString("image"))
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

    @Test
    fun siElCuadroDejaDeAceptarFotosLaRotacionSeQuedaConLasQueEntraron(): Unit = runBlocking {
        val frame = alta()
        val photos = listOf(Img.liso(1200, 1600, Img.ROJO), Img.liso(1200, 1600, Img.VERDE), Img.liso(1200, 1600, Img.AZUL))
        // La primera entra; a partir de ahí el cuadro rechaza todo.
        var served = 0
        val uploaded = Pusher.rotation(
            ctx, frame, 3, 3600,
            { i ->
                if (served == 1) cuadro.failUpload = true
                served++
                photos[i]
            },
            { },
        )

        assertEquals(1, uploaded)
        assertTrue("No se insiste con la tercera", served == 2)
        assertEquals("La rotación arranca con lo que hay", 1, cuadro.playType)
        assertTrue(Lab.registro().contains("la foto 2 de 3 no se pudo subir"))
    }
}
