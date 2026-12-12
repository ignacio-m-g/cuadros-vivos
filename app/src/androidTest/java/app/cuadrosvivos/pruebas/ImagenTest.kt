package app.cuadrosvivos.pruebas

import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuadrosvivos.engine.Look
import app.cuadrosvivos.engine.Renderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.max

/** Composición de la imagen que se manda al cuadro: tamaño, recorte, ajuste de color y orientación. */
@RunWith(AndroidJUnit4::class)
class ImagenTest {
    private val neutro = Look(1f, 1f, 0f)

    @Before
    fun limpiar() {
        Lab.reset()
    }

    @Test
    fun seLeeElTamanoRealDeLasImagenes() {
        assertEquals(Pair(640, 480), Renderer.bounds(Lab.archivo("a.jpg", Img.liso(640, 480, Img.ROJO))))
        assertEquals(Pair(300, 900), Renderer.bounds(Lab.archivo("b.png", Img.lisoPng(300, 900, Img.AZUL))))
        assertNull("Un fichero que no es una imagen", Renderer.bounds(Lab.archivo("c.jpg", ByteArray(5000) { 3 })))
        assertNull("Un fichero que no existe", Renderer.bounds(File(Lab.ctx.cacheDir, "no-existe.jpg")))
        assertNull("Un fichero vacío", Renderer.bounds(Lab.archivo("d.jpg", ByteArray(0))))
    }

    @Test
    fun lasVistasPreviasSeReducenSinDeformar() {
        val file = Lab.archivo("grande.jpg", Img.liso(3200, 2400, Img.VERDE))
        val preview = Renderer.preview(file, 500)
        assertNotNull(preview)
        val side = max(preview!!.width, preview.height)
        assertTrue("Lado mayor de la vista previa: $side", side in 500 until 1000)
        assertEquals(4f / 3f, preview.width / preview.height.toFloat(), 0.01f)
        preview.recycle()

        // Una imagen pequeña no se amplía.
        val small = Renderer.preview(Lab.archivo("chica.jpg", Img.liso(200, 300, Img.VERDE)), 500)
        assertEquals(200, small!!.width)
        assertEquals(300, small.height)
        assertNull(Renderer.preview(Lab.archivo("rota.jpg", ByteArray(100)), 500))
    }

    @Test
    fun lasCopiasParaLaIASonJpegReducidos() {
        val file = Lab.archivo("grande.jpg", Img.liso(2400, 3200, Img.AZUL))
        val small = Renderer.smallJpeg(file, 512)
        assertNotNull(small)
        val size = Img.medida(small!!)
        assertTrue("Tamaño enviado al revisor: $size", max(size.first, size.second) in 512 until 1024)
        Img.exigir("Color de la copia", Img.AZUL, Img.color(small, 0.5f, 0.5f))

        val limited = Renderer.jpegLimited(file, 2048)
        assertNotNull(limited)
        val big = Img.medida(limited!!)
        assertTrue("Tamaño enviado a mejorar: $big", max(big.first, big.second) in 2048 until 4096)
        assertNull(Renderer.smallJpeg(Lab.archivo("rota.jpg", ByteArray(100)), 512))
    }

    @Test
    fun laImagenSeComponeALaResolucionExactaDelCuadro() {
        val file = Lab.archivo("poster.jpg", Img.liso(1400, 2000, Img.ROJO))
        val big = Renderer.fit(file, 2160, 3060, 0.5f, 0.5f, 1f, neutro)
        assertNotNull(big)
        assertEquals(2160, big!!.width)
        assertEquals(3060, big.height)
        val jpeg = Renderer.toJpeg(big)
        big.recycle()
        assertEquals(Pair(2160, 3060), Img.medida(jpeg))
        Img.exigir("Centro", Img.ROJO, Img.color(jpeg, 0.5f, 0.5f))
        // La imagen llena el cuadro entero: sin bandas en los bordes.
        Img.exigir("Esquina superior izquierda", Img.ROJO, Img.color(jpeg, 0.01f, 0.01f))
        Img.exigir("Esquina inferior derecha", Img.ROJO, Img.color(jpeg, 0.99f, 0.99f))

        val small = Renderer.fit(file, 1200, 1600, 0.5f, 0.5f, 1f, neutro)
        assertEquals(1200, small!!.width)
        assertEquals(1600, small.height)
        small.recycle()

        assertNull(Renderer.fit(Lab.archivo("rota.jpg", ByteArray(100)), 1200, 1600, 0.5f, 0.5f, 1f, neutro))
    }

    @Test
    fun elEncuadreEligeLaParteDeLaImagenQueSeVe() {
        // Apaisada con cuatro cuadrantes; en un cuadro vertical cabe la mitad del ancho.
        val file = Lab.archivo("cuadrantes.png", Img.cuadrantes(400, 300, Img.ROJO, Img.VERDE, Img.AZUL, Img.AMARILLO))

        var out = Renderer.fit(file, 100, 150, 0.25f, 0.5f, 1f, neutro)!!
        Img.exigir("Mitad izquierda, arriba", Img.ROJO, Img.color(out, 0.5f, 0.2f), 6)
        Img.exigir("Mitad izquierda, abajo", Img.AZUL, Img.color(out, 0.5f, 0.8f), 6)
        out.recycle()

        out = Renderer.fit(file, 100, 150, 0.75f, 0.5f, 1f, neutro)!!
        Img.exigir("Mitad derecha, arriba", Img.VERDE, Img.color(out, 0.5f, 0.2f), 6)
        Img.exigir("Mitad derecha, abajo", Img.AMARILLO, Img.color(out, 0.5f, 0.8f), 6)
        out.recycle()

        // Centrada: a la izquierda se ve la mitad izquierda de la imagen y a la derecha, la derecha.
        out = Renderer.fit(file, 100, 150, 0.5f, 0.5f, 1f, neutro)!!
        Img.exigir("Centrada, arriba a la izquierda", Img.ROJO, Img.color(out, 0.2f, 0.2f), 6)
        Img.exigir("Centrada, arriba a la derecha", Img.VERDE, Img.color(out, 0.8f, 0.2f), 6)
        Img.exigir("Centrada, abajo a la izquierda", Img.AZUL, Img.color(out, 0.2f, 0.8f), 6)
        Img.exigir("Centrada, abajo a la derecha", Img.AMARILLO, Img.color(out, 0.8f, 0.8f), 6)
        out.recycle()

        // Con zoom 2 sobre el cuadrante de arriba a la izquierda solo se ve ese cuadrante.
        out = Renderer.fit(file, 100, 150, 0.25f, 0.25f, 2f, neutro)!!
        Img.exigir("Zoom, arriba", Img.ROJO, Img.color(out, 0.5f, 0.1f), 6)
        Img.exigir("Zoom, abajo", Img.ROJO, Img.color(out, 0.5f, 0.9f), 6)
        Img.exigir("Zoom, izquierda", Img.ROJO, Img.color(out, 0.1f, 0.5f), 6)
        Img.exigir("Zoom, derecha", Img.ROJO, Img.color(out, 0.9f, 0.5f), 6)
        out.recycle()

        // Un encuadre pedido fuera de la imagen se corrige al borde.
        out = Renderer.fit(file, 100, 150, 5f, 0.5f, 1f, neutro)!!
        Img.exigir("Pegado al borde derecho", Img.VERDE, Img.color(out, 0.9f, 0.2f), 6)
        out.recycle()
    }

    @Test
    fun elAjusteDeColorSeAplicaALoQueSeEnvia() {
        val file = Lab.archivo("color.png", Img.lisoPng(300, 400, Color.rgb(200, 100, 50)))

        var out = Renderer.fit(file, 150, 200, 0.5f, 0.5f, 1f, neutro)!!
        Img.exigir("Sin filtro", Color.rgb(200, 100, 50), Img.color(out, 0.5f, 0.5f), 3)
        out.recycle()

        // Sin saturación: gris con el peso de cada color (0,213 R + 0,715 G + 0,072 B = 118).
        out = Renderer.fit(file, 150, 200, 0.5f, 0.5f, 1f, Look(0f, 1f, 0f))!!
        Img.exigir("Saturación a cero", Color.rgb(118, 118, 118), Img.color(out, 0.5f, 0.5f), 4)
        out.recycle()

        // Brillo +20 %: 51 niveles más en cada canal.
        out = Renderer.fit(file, 150, 200, 0.5f, 0.5f, 1f, Look(1f, 1f, 0.2f))!!
        Img.exigir("Más brillo", Color.rgb(251, 151, 101), Img.color(out, 0.5f, 0.5f), 4)
        out.recycle()

        // Contraste +50 %: los tonos se alejan del gris medio.
        out = Renderer.fit(file, 150, 200, 0.5f, 0.5f, 1f, Look(1f, 1.5f, 0f))!!
        Img.exigir("Más contraste", Color.rgb(236, 86, 11), Img.color(out, 0.5f, 0.5f), 4)
        out.recycle()

        // El ajuste por defecto (+10 % y +10 %) aviva el color sin cambiarlo de tono.
        out = Renderer.fit(file, 150, 200, 0.5f, 0.5f, 1f, Look())!!
        val vivid = Img.color(out, 0.5f, 0.5f)
        out.recycle()
        assertTrue("El rojo sube: ${Img.nombre(vivid)}", Color.red(vivid) > 205)
        assertTrue("El azul baja: ${Img.nombre(vivid)}", Color.blue(vivid) < 45)
        assertTrue(Color.red(vivid) > Color.green(vivid) && Color.green(vivid) > Color.blue(vivid))
    }

    private fun conOrientacion(name: String, orientation: Int): File {
        // Tal como la guarda el sensor: apaisada, con la mitad izquierda roja y la derecha azul.
        val file = Lab.archivo(name, Img.franjas(600, 400, Pair(0.5f, Img.ROJO), Pair(1f, Img.AZUL)))
        val exif = ExifInterface(file.path)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.saveAttributes()
        val check = ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, -1)
        assertEquals("No se pudo preparar la foto de prueba con orientación", orientation, check)
        return file
    }

    @Test
    fun lasFotosDeCamaraEnVerticalNoSalenTumbadas() {
        // Orientación 6: hay que girarla 90° a la derecha para verla derecha (foto hecha en vertical).
        val file = conOrientacion("vertical.jpg", ExifInterface.ORIENTATION_ROTATE_90)
        assertEquals("La foto cuenta como vertical", Pair(400, 600), Renderer.bounds(file))

        val preview = Renderer.preview(file, 2000)
        assertNotNull(preview)
        assertEquals(400, preview!!.width)
        assertEquals(600, preview.height)
        Img.exigir("Vista previa, arriba", Img.ROJO, Img.color(preview, 0.5f, 0.15f))
        Img.exigir("Vista previa, abajo", Img.AZUL, Img.color(preview, 0.5f, 0.85f))
        preview.recycle()

        // Y así llega al cuadro: llenándolo, con lo de arriba arriba.
        val out = Renderer.fit(file, 300, 450, 0.5f, 0.5f, 1f, neutro)!!
        assertEquals(300, out.width)
        assertEquals(450, out.height)
        Img.exigir("En el cuadro, arriba", Img.ROJO, Img.color(out, 0.5f, 0.15f))
        Img.exigir("En el cuadro, abajo", Img.AZUL, Img.color(out, 0.5f, 0.85f))
        Img.exigir("En el cuadro, arriba a la izquierda", Img.ROJO, Img.color(out, 0.1f, 0.15f))
        Img.exigir("En el cuadro, abajo a la derecha", Img.AZUL, Img.color(out, 0.9f, 0.85f))
        out.recycle()
    }

    @Test
    fun seRespetanLasDemasOrientacionesDeLaCamara() {
        // 8: girada 90° a la izquierda.
        val left = conOrientacion("izquierda.jpg", ExifInterface.ORIENTATION_ROTATE_270)
        assertEquals(Pair(400, 600), Renderer.bounds(left))
        var bitmap = Renderer.preview(left, 2000)!!
        Img.exigir("Girada a la izquierda, arriba", Img.AZUL, Img.color(bitmap, 0.5f, 0.15f))
        Img.exigir("Girada a la izquierda, abajo", Img.ROJO, Img.color(bitmap, 0.5f, 0.85f))
        bitmap.recycle()

        // 3: cabeza abajo.
        val down = conOrientacion("cabeza-abajo.jpg", ExifInterface.ORIENTATION_ROTATE_180)
        assertEquals(Pair(600, 400), Renderer.bounds(down))
        bitmap = Renderer.preview(down, 2000)!!
        Img.exigir("Cabeza abajo, izquierda", Img.AZUL, Img.color(bitmap, 0.15f, 0.5f))
        Img.exigir("Cabeza abajo, derecha", Img.ROJO, Img.color(bitmap, 0.85f, 0.5f))
        bitmap.recycle()

        // 1: normal; no se toca.
        val normal = conOrientacion("normal.jpg", ExifInterface.ORIENTATION_NORMAL)
        assertEquals(Pair(600, 400), Renderer.bounds(normal))
        bitmap = Renderer.preview(normal, 2000)!!
        Img.exigir("Normal, izquierda", Img.ROJO, Img.color(bitmap, 0.15f, 0.5f))
        Img.exigir("Normal, derecha", Img.AZUL, Img.color(bitmap, 0.85f, 0.5f))
        bitmap.recycle()
    }

    @Test
    fun elJpegQueSeEnviaEsValido() {
        val file = Lab.archivo("poster.jpg", Img.franjas(900, 1275, Pair(0.5f, Img.AMARILLO), Pair(1f, Img.NEGRO)))
        val bitmap = Renderer.fit(file, 1200, 1600, 0.5f, 0.5f, 1f, neutro)!!
        val jpeg = Renderer.toJpeg(bitmap)
        bitmap.recycle()
        assertTrue("Empieza como un JPEG", jpeg.size > 3 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte())
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertNotNull(decoded)
        assertEquals(1200, decoded.width)
        assertEquals(1600, decoded.height)
        Img.exigir("Izquierda", Img.AMARILLO, Img.color(decoded, 0.2f, 0.5f))
        Img.exigir("Derecha", Img.NEGRO, Img.color(decoded, 0.8f, 0.5f))
        decoded.recycle()
    }
}
