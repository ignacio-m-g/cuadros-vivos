package app.cuadrosvivos.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import app.cuadrosvivos.data.Store
import java.io.File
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

    /** Tamaño real de un fichero de imagen, o null si no se puede decodificar. */
    fun bounds(file: File): Pair<Int, Int>? {
        val opts = BitmapFactory.Options()
        opts.inJustDecodeBounds = true
        BitmapFactory.decodeFile(file.path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        return Pair(opts.outWidth, opts.outHeight)
    }

    /** Versión reducida para mostrar en la app. */
    fun preview(file: File, maxSide: Int): Bitmap? {
        val size = bounds(file) ?: return null
        var sample = 1
        while (max(size.first, size.second) / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sample
        return BitmapFactory.decodeFile(file.path, opts)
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
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sample
        val src = BitmapFactory.decodeFile(file.path, opts) ?: return null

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
