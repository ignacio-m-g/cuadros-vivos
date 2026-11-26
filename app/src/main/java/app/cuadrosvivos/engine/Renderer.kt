package app.cuadrosvivos.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

object Renderer {

    /** Tamaño real de un fichero de imagen, o null si no se puede decodificar. */
    fun bounds(file: File): Pair<Int, Int>? {
        val opts = BitmapFactory.Options()
        opts.inJustDecodeBounds = true
        BitmapFactory.decodeFile(file.path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        return Pair(opts.outWidth, opts.outHeight)
    }

    /** Miniatura para previsualizar en la app. */
    fun preview(file: File, maxSide: Int): Bitmap? {
        val size = bounds(file) ?: return null
        var sample = 1
        while (max(size.first, size.second) / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sample
        return BitmapFactory.decodeFile(file.path, opts)
    }

    /**
     * Ajusta la imagen a la resolución nativa del cuadro: escala hasta cubrirlo y recorta
     * centrado, sobre blanco puro y con algo más de saturación para el panel Spectra 6.
     */
    fun fit(file: File, w: Int, h: Int): Bitmap? {
        val size = bounds(file) ?: return null
        var sample = 1
        while (size.first / (sample * 2) >= w && size.second / (sample * 2) >= h) sample *= 2
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sample
        val src = BitmapFactory.decodeFile(file.path, opts) ?: return null

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val scale = max(w / src.width.toFloat(), h / src.height.toFloat())
        val dw = src.width * scale
        val dh = src.height * scale
        val dst = RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val matrix = ColorMatrix()
        matrix.setSaturation(1.2f)
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(src, null, dst, paint)
        src.recycle()
        return out
    }

    fun toJpeg(bitmap: Bitmap): ByteArray {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)
        return stream.toByteArray()
    }
}
