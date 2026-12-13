package app.cuadrosvivos.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min

/**
 * Envío exacto al panel de 28,5″ (EL285TW2, 2160 × 3060): cada punto viaja ya como una de las
 * seis tintas, cuatro bits por punto, y el cuadro lo pinta sin descomprimir ni volver a tramar.
 *
 * La API del fabricante solo dice que /image/dataUpload admite «datos ya tramados». El formato
 * (dos puntos por byte y el código de cada tinta) es el que usa, para este mismo panel, el
 * proyecto público EarlOu/bloomin8-esp32-photoframe-server-bridge. Por eso no se da por bueno
 * hasta comprobarlo en cada cuadro con la tarjeta de prueba.
 */
object Panel {
    const val RAW_WIDTH = 2160
    const val RAW_HEIGHT = 3060

    /** Siempre el mismo nombre: cada envío sustituye al anterior y no llena la memoria del cuadro. */
    const val RAW_FILE = "cuadrosvivos.bin"

    const val BLACK = 0xFF000000.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val YELLOW = 0xFFFFFF00.toInt()
    const val RED = 0xFFFF0000.toInt()
    const val BLUE = 0xFF0000FF.toInt()
    const val GREEN = 0xFF00FF00.toInt()

    /** Las seis tintas, en el orden en que salen en la tarjeta de prueba, y sus nombres. */
    val INKS = intArrayOf(BLACK, WHITE, YELLOW, RED, BLUE, GREEN)
    val INK_NAMES = listOf("negro", "blanco", "amarillo", "rojo", "azul", "verde")

    /** ¿Admite un panel de ese tamaño el envío exacto? Solo el de 28,5″ en vertical. */
    fun rawFor(w: Int, h: Int): Boolean = w == RAW_WIDTH && h == RAW_HEIGHT

    /** Código de cuatro bits de una tinta pura; 0 si el color no es ninguna de las seis. */
    fun code(color: Int): Int {
        return when (color) {
            BLACK -> 1
            WHITE -> 2
            YELLOW -> 3
            RED -> 4
            BLUE -> 6
            GREEN -> 7
            else -> 0
        }
    }

    private fun ink(code: Int): Int {
        return when (code) {
            1 -> BLACK
            2 -> WHITE
            3 -> YELLOW
            4 -> RED
            6 -> BLUE
            7 -> GREEN
            else -> 0
        }
    }

    /**
     * Empaqueta puntos de tinta pura, fila a fila desde arriba: dos por byte, el de la izquierda
     * en los cuatro bits altos. Con flip, la imagen va girada media vuelta. Devuelve null si el
     * ancho es impar o si algún punto no es una tinta pura.
     */
    fun pack(pixels: IntArray, w: Int, h: Int, flip: Boolean = false): ByteArray? {
        if (w <= 0 || h <= 0 || w % 2 != 0 || pixels.size < w * h) return null
        val n = w * h
        val out = ByteArray(n / 2)
        var o = 0
        var i = 0
        while (i < n) {
            val a = code(pixels[if (flip) n - 1 - i else i])
            val b = code(pixels[if (flip) n - 2 - i else i + 1])
            if (a == 0 || b == 0) return null
            out[o] = ((a shl 4) or b).toByte()
            o++
            i += 2
        }
        return out
    }

    /** Lo mismo desde una imagen, leyéndola por filas para no tenerla dos veces en memoria. */
    fun pack(bitmap: Bitmap, flip: Boolean = false): ByteArray? {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0 || w % 2 != 0) return null
        val half = w / 2
        val out = ByteArray(half * h)
        val row = IntArray(w)
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, if (flip) h - 1 - y else y, w, 1)
            var o = y * half
            var x = 0
            while (x < w) {
                val a = code(row[if (flip) w - 1 - x else x])
                val b = code(row[if (flip) w - 2 - x else x + 1])
                if (a == 0 || b == 0) return null
                out[o] = ((a shl 4) or b).toByte()
                o++
                x += 2
            }
        }
        return out
    }

    /** Deshace el empaquetado: el color de cada punto. Sirve para comprobar lo que recibe un cuadro. */
    fun unpack(raw: ByteArray, w: Int, h: Int): IntArray? {
        if (w <= 0 || h <= 0 || w % 2 != 0 || raw.size != w / 2 * h) return null
        val out = IntArray(w * h)
        var i = 0
        for (packed in raw) {
            val v = packed.toInt() and 0xFF
            out[i] = ink(v shr 4)
            out[i + 1] = ink(v and 0x0F)
            i += 2
        }
        return out
    }

    /** Lleva cada punto a la tinta más cercana, sin tramar: para rótulos y tarjetas, no para fotos. */
    fun snap(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            var changed = false
            for (x in 0 until w) {
                val c = row[x]
                if (code(c) != 0) continue
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                var best = WHITE
                var bestDistance = Int.MAX_VALUE
                for (candidate in INKS) {
                    val dr = r - ((candidate shr 16) and 0xFF)
                    val dg = g - ((candidate shr 8) and 0xFF)
                    val db = b - (candidate and 0xFF)
                    val distance = dr * dr + dg * dg + db * db
                    if (distance < bestDistance) {
                        bestDistance = distance
                        best = candidate
                    }
                }
                row[x] = best
                changed = true
            }
            if (changed) bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
    }

    // ---------------------------------------------------------------- Tarjeta de prueba

    private fun label(canvas: Canvas, paint: Paint, text: String, cx: Float, baseline: Float, size: Float, room: Float, bold: Boolean = false) {
        paint.color = Color.BLACK
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.textSize = size
        while (paint.measureText(text) > room && paint.textSize > 5f) paint.textSize *= 0.92f
        canvas.drawText(text, cx, baseline, paint)
    }

    private fun block(canvas: Canvas, paint: Paint, left: Int, top: Int, right: Int, bottom: Int, color: Int) {
        paint.color = color
        paint.style = Paint.Style.FILL
        canvas.drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), paint)
    }

    /** Rellena un rectángulo punto a punto: "dark" dice, para cada punto, si lleva la tinta dada. */
    private fun pattern(bitmap: Bitmap, left: Int, top: Int, w: Int, h: Int, color: Int, dark: (Int, Int) -> Boolean) {
        val l = left.coerceIn(0, bitmap.width - 1)
        val t = top.coerceIn(0, bitmap.height - 1)
        val pw = w.coerceIn(1, bitmap.width - l)
        val ph = h.coerceIn(1, bitmap.height - t)
        val px = IntArray(pw * ph)
        for (y in 0 until ph) {
            for (x in 0 until pw) px[y * pw + x] = if (dark(x, y)) color else WHITE
        }
        bitmap.setPixels(px, 0, pw, l, t, pw, ph)
    }

    /**
     * Tarjeta para comprobar el envío exacto en un cuadro: las seis tintas con su nombre, tres
     * grises hechos solo de puntos negros y blancos, y líneas de un punto de ancho. Todos sus
     * puntos son tinta pura, así que lo que se vea en el panel es justo lo que se le mandó.
     */
    fun testCard(number: Int, name: String, w: Int, h: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint()
        paint.isAntiAlias = false
        val side = min(w, h).toFloat()
        val middle = w / 2f

        block(canvas, paint, 0, 0, w, (h * 0.025f).toInt(), RED)
        label(canvas, paint, "Prueba de envío exacto", middle, h * 0.085f, side * 0.062f, w * 0.9f, true)
        val shownName = if (name.length > 40) name.take(39) + "…" else name
        label(canvas, paint, "$number · $shownName", middle, h * 0.125f, side * 0.045f, w * 0.9f)

        // Las seis tintas, en dos filas de tres, cada una con su nombre debajo.
        val swatch = (side * 0.2f).toInt()
        val edge = max(2, (side * 0.004f).toInt())
        val centres = floatArrayOf(w * 0.2f, w * 0.5f, w * 0.8f)
        val firstRow = (h * 0.16f).toInt()
        for (k in INKS.indices) {
            val left = (centres[k % 3] - swatch / 2f).toInt()
            val top = firstRow + (k / 3) * (swatch + (side * 0.11f).toInt())
            block(canvas, paint, left - edge, top - edge, left + swatch + edge, top + swatch + edge, BLACK)
            block(canvas, paint, left, top, left + swatch, top + swatch, INKS[k])
            label(canvas, paint, INK_NAMES[k], centres[k % 3], top + swatch + side * 0.055f, side * 0.042f, w * 0.28f)
        }

        // Grises: solo puntos negros sobre blanco. En el panel deben verse neutros.
        val grayTop = (h * 0.615f).toInt()
        val grayHeight = (h * 0.075f).toInt()
        val grayWidth = (w * 0.26f).toInt()
        label(
            canvas, paint, "Grises hechos solo de negro y blanco: no deben tener color",
            middle, grayTop - side * 0.02f, side * 0.034f, w * 0.92f,
        )
        val grays = listOf("gris claro", "gris medio", "gris oscuro")
        for (k in 0 until 3) {
            val left = (centres[k] - grayWidth / 2f).toInt()
            block(canvas, paint, left - edge, grayTop - edge, left + grayWidth + edge, grayTop + grayHeight + edge, BLACK)
            label(canvas, paint, grays[k], centres[k], grayTop + grayHeight + side * 0.05f, side * 0.038f, w * 0.28f)
        }

        // Líneas de un punto de ancho, negras y rojas.
        val lineTop = (h * 0.765f).toInt()
        val lineHeight = (h * 0.05f).toInt()
        val lineWidth = (w * 0.38f).toInt()
        val blackLeft = (w * 0.08f).toInt()
        val redLeft = (w * 0.54f).toInt()
        label(canvas, paint, "líneas finas negras", blackLeft + lineWidth / 2f, lineTop + lineHeight + side * 0.05f, side * 0.038f, w * 0.4f)
        label(canvas, paint, "líneas finas rojas", redLeft + lineWidth / 2f, lineTop + lineHeight + side * 0.05f, side * 0.038f, w * 0.4f)

        label(canvas, paint, "Debe verse así: fondo blanco, cada recuadro del color", middle, h * 0.895f, side * 0.036f, w * 0.92f)
        label(canvas, paint, "que dice su nombre y los grises sin puntos de color.", middle, h * 0.925f, side * 0.036f, w * 0.92f)

        // Los rótulos, a tinta pura; después los tramados, que se pintan ya punto a punto.
        snap(bitmap)
        for (k in 0 until 3) {
            val left = (centres[k] - grayWidth / 2f).toInt()
            pattern(bitmap, left, grayTop, grayWidth, grayHeight, BLACK) { x, y ->
                when (k) {
                    0 -> x % 2 == 0 && y % 2 == 0
                    1 -> (x + y) % 2 == 0
                    else -> !(x % 2 == 0 && y % 2 == 0)
                }
            }
        }
        pattern(bitmap, blackLeft, lineTop, lineWidth, lineHeight, BLACK) { x, _ -> x % 4 == 0 }
        pattern(bitmap, redLeft, lineTop, lineWidth, lineHeight, RED) { x, _ -> x % 4 == 0 }
        return bitmap
    }
}
