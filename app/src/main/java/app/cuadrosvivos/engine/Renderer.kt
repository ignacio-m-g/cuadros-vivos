package app.cuadrosvivos.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import app.cuadrosvivos.data.Store
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Ajuste de imagen: saturación y contraste como factores (1 = sin cambio) y brillo como
 * desplazamiento (0 = sin cambio). El panel de tinta electrónica agradece algo más de ambos.
 */
data class Look(val saturation: Float = 1.1f, val contrast: Float = 1.1f, val brightness: Float = 0f) {
    /** Matriz de color 4x5 (mismo formato en Android y en Compose). */
    fun matrix(): FloatArray {
        val s = saturation
        val r = 0.213f * (1f - s)
        val g = 0.715f * (1f - s)
        val b = 0.072f * (1f - s)
        val c = contrast
        val t = 127.5f * (1f - c) + 255f * brightness
        return floatArrayOf(
            c * (r + s), c * g, c * b, 0f, t,
            c * r, c * (g + s), c * b, 0f, t,
            c * r, c * g, c * (b + s), 0f, t,
            0f, 0f, 0f, 1f, 0f,
        )
    }
}

/** Último ajuste usado: de él parte cada imagen nueva. Se guarda en la configuración. */
object Looks {
    @Volatile
    var current: Look = Look()

    fun load(ctx: Context) {
        val cfg = Store.load(ctx)
        current = Look(cfg.lookSaturation, cfg.lookContrast, cfg.lookBrightness)
    }

    fun save(ctx: Context, look: Look) {
        current = look
        Store.update(ctx) {
            it.copy(lookSaturation = look.saturation, lookContrast = look.contrast, lookBrightness = look.brightness)
        }
    }
}

object Renderer {

    // Giro EXIF ya consultado de cada fichero, para no releerlo cada vez que se dibuja.
    private val rotations = ConcurrentHashMap<String, Int>()

    /**
     * Giro (0, 90, 180 o 270 grados) que pide la etiqueta EXIF de orientación. Las fotos de
     * cámara en vertical suelen guardarse apaisadas con esta etiqueta; sin aplicarla saldrían
     * tumbadas en el cuadro.
     */
    private fun rotationOf(file: File): Int {
        val key = file.path + "|" + file.length() + "|" + file.lastModified()
        val cached = rotations[key]
        if (cached != null) return cached
        val degrees = try {
            val exif = ExifInterface(file.path)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
                else -> 0
            }
        } catch (e: Exception) {
            0
        }
        if (rotations.size > 400) rotations.clear()
        rotations[key] = degrees
        return degrees
    }

    /** Decodifica el fichero reducido por "sample" y ya girado según su orientación EXIF. */
    private fun decode(file: File, sample: Int): Bitmap? {
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sample
        val raw = BitmapFactory.decodeFile(file.path, opts) ?: return null
        val degrees = rotationOf(file)
        if (degrees == 0) return raw
        val matrix = Matrix()
        matrix.postRotate(degrees.toFloat())
        val turned = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (turned != raw) raw.recycle()
        return turned
    }

    /**
     * Un trozo de la imagen (rect en píxeles de la imagen tal como se ve), reducido por "sample".
     * Siempre que se puede se decodifica solo ese trozo: los originales de museo son enormes y
     * abrirlos enteros a tamaño real no cabe en memoria.
     */
    @Suppress("DEPRECATION")
    fun region(file: File, rect: Rect, sample: Int): Bitmap? {
        if (rotationOf(file) == 0) {
            try {
                val decoder = BitmapRegionDecoder.newInstance(file.path, false)
                if (decoder != null) {
                    try {
                        val opts = BitmapFactory.Options()
                        opts.inSampleSize = sample
                        val part = decoder.decodeRegion(rect, opts)
                        if (part != null) return part
                    } finally {
                        decoder.recycle()
                    }
                }
            } catch (e: Throwable) {
                // Formato que no se deja decodificar por trozos (o que pide demasiada memoria
                // al intentarlo, como algunos JPEG progresivos): se abre entera, reducida.
            }
        }
        // Entera no se abre a más de unos 24 megapíxeles: si hace falta, se reduce más de lo pedido.
        val size = bounds(file) ?: return null
        var step = sample
        while ((size.first / step).toLong() * (size.second / step) > 24_000_000L) step *= 2
        val whole = decode(file, step) ?: return null
        val left = (rect.left / step).coerceIn(0, whole.width - 1)
        val top = (rect.top / step).coerceIn(0, whole.height - 1)
        val width = (rect.width() / step).coerceIn(1, whole.width - left)
        val height = (rect.height() / step).coerceIn(1, whole.height - top)
        val cut = Bitmap.createBitmap(whole, left, top, width, height)
        if (cut != whole) whole.recycle()
        return cut
    }

    /** Tamaño real de la imagen tal como debe verse (ya girada), o null si no se puede decodificar. */
    fun bounds(file: File): Pair<Int, Int>? {
        val opts = BitmapFactory.Options()
        opts.inJustDecodeBounds = true
        BitmapFactory.decodeFile(file.path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        val degrees = rotationOf(file)
        return if (degrees == 90 || degrees == 270) {
            Pair(opts.outHeight, opts.outWidth)
        } else {
            Pair(opts.outWidth, opts.outHeight)
        }
    }

    /** Versión reducida para mostrar en la app. */
    fun preview(file: File, maxSide: Int): Bitmap? {
        val size = bounds(file) ?: return null
        var sample = 1
        while (max(size.first, size.second) / (sample * 2) >= maxSide) sample *= 2
        return decode(file, sample)
    }

    /** JPEG pequeño para enviarlo al modelo que revisa las candidatas. */
    fun smallJpeg(file: File, maxSide: Int): ByteArray? {
        val bitmap = preview(file, maxSide) ?: return null
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, stream)
        bitmap.recycle()
        return stream.toByteArray()
    }

    /** JPEG de buena calidad limitado a maxSide, para mandarlo a mejorar con IA. */
    fun jpegLimited(file: File, maxSide: Int): ByteArray? {
        val bitmap = preview(file, maxSide) ?: return null
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)
        bitmap.recycle()
        return stream.toByteArray()
    }

    /**
     * Fracción de la imagen (ancho, alto, entre 0 y 1) que se ve en un cuadro de proporción
     * targetAspect con el zoom dado. Con zoom 1 la imagen cubre el cuadro justo.
     */
    fun regionFraction(iw: Int, ih: Int, targetAspect: Float, zoom: Float): Pair<Float, Float> {
        val imageAspect = iw / ih.toFloat()
        var rw = 1f
        var rh = 1f
        if (imageAspect > targetAspect) rw = targetAspect / imageAspect else rh = imageAspect / targetAspect
        val z = if (zoom < 1f) 1f else zoom
        return Pair(rw / z, rh / z)
    }

    /** Recorte en píxeles de la imagen, centrado en (cx, cy) normalizados y sin salirse de ella. */
    fun cropRect(iw: Int, ih: Int, targetAspect: Float, cx: Float, cy: Float, zoom: Float): RectF {
        val region = regionFraction(iw, ih, targetAspect, zoom)
        val rw = region.first
        val rh = region.second
        val centerX = cx.coerceIn(rw / 2f, 1f - rw / 2f)
        val centerY = cy.coerceIn(rh / 2f, 1f - rh / 2f)
        val left = (centerX - rw / 2f) * iw
        val top = (centerY - rh / 2f) * ih
        return RectF(left, top, left + rw * iw, top + rh * ih)
    }

    /**
     * Compone la imagen a la resolución nativa del cuadro con el encuadre indicado, sobre blanco
     * puro y con algo más de saturación para el panel Spectra 6.
     */
    fun fit(file: File, w: Int, h: Int, cx: Float, cy: Float, zoom: Float, look: Look): Bitmap? {
        val size = bounds(file) ?: return null
        val targetAspect = w / h.toFloat()
        val region = regionFraction(size.first, size.second, targetAspect, zoom)
        var sample = 1
        while (region.first * size.first / (sample * 2) >= w) sample *= 2
        val src = decode(file, sample) ?: return null

        val crop = cropRect(src.width, src.height, targetAspect, cx, cy, zoom)
        val srcRect = Rect(
            crop.left.toInt().coerceIn(0, src.width - 1),
            crop.top.toInt().coerceIn(0, src.height - 1),
            crop.right.toInt().coerceIn(1, src.width),
            crop.bottom.toInt().coerceIn(1, src.height),
        )
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(look.matrix()))
        canvas.drawBitmap(src, srcRect, RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
        src.recycle()
        return out
    }

    fun toJpeg(bitmap: Bitmap): ByteArray {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)
        return stream.toByteArray()
    }
}
