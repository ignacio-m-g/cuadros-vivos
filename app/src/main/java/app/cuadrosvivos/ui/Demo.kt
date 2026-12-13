package app.cuadrosvivos.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.ai.Candidate
import app.cuadrosvivos.ai.Pending
import app.cuadrosvivos.ai.TrayItem
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.FrameGroup
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.Room
import app.cuadrosvivos.data.RoomWall
import app.cuadrosvivos.data.SceneEntry
import app.cuadrosvivos.data.Scenes
import app.cuadrosvivos.data.Schedule
import app.cuadrosvivos.data.Schedules
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.frame.History
import app.cuadrosvivos.frame.Pusher
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Datos de demostración para sacar capturas automáticas en el emulador de la compilación.
 * Solo se activa en un emulador: en un móvil real se ignora, porque sustituye la configuración.
 */
object Demo {
    fun isEmulator(): Boolean {
        return Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish") ||
            Build.FINGERPRINT.contains("generic") || Build.FINGERPRINT.contains("emulator") ||
            Build.PRODUCT.contains("sdk")
    }

    private val palettes = listOf(
        intArrayOf(0xFF16324F.toInt(), 0xFFE8A15A.toInt(), 0xFF0B1B2B.toInt(), 0xFFF4E3C1.toInt()),
        intArrayOf(0xFF7A1F2B.toInt(), 0xFFF2C14E.toInt(), 0xFF2A0C12.toInt(), 0xFFFBEFD5.toInt()),
        intArrayOf(0xFF1F5B4C.toInt(), 0xFFF0E6C8.toInt(), 0xFF0E2B24.toInt(), 0xFFE3B565.toInt()),
        intArrayOf(0xFF3B2A5C.toInt(), 0xFFF08A6B.toInt(), 0xFF170F26.toInt(), 0xFFF9E4D4.toInt()),
        intArrayOf(0xFFF3EEE3.toInt(), 0xFF2F6B5A.toInt(), 0xFF9CB8A8.toInt(), 0xFF1E1B16.toInt()),
        intArrayOf(0xFF0F0F12.toInt(), 0xFFD9412F.toInt(), 0xFF2A2A30.toInt(), 0xFFF2F2F2.toInt()),
        intArrayOf(0xFF8EC5E8.toInt(), 0xFFFFF3D6.toInt(), 0xFF3F6F9A.toInt(), 0xFF20364A.toInt()),
        intArrayOf(0xFF2B2B2B.toInt(), 0xFFB8B8B8.toInt(), 0xFF111111.toInt(), 0xFFEDEDED.toInt()),
        intArrayOf(0xFFE9C46A.toInt(), 0xFF264653.toInt(), 0xFFE76F51.toInt(), 0xFF1B1B1B.toInt()),
    )

    /** Un póster sencillo (cielo, sol, montañas y título) para que las pantallas no salgan vacías. */
    private fun poster(index: Int, w: Int, h: Int, title: String): ByteArray {
        val c = palettes[index % palettes.size]
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), c[0], c[2], Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        paint.color = c[1]
        canvas.drawCircle(w * (0.3f + 0.05f * (index % 5)), h * 0.3f, w * 0.14f, paint)
        for (layer in 0 until 3) {
            val path = Path()
            val base = h * (0.62f + layer * 0.1f)
            path.moveTo(0f, h.toFloat())
            path.lineTo(0f, base)
            var x = 0f
            var up = true
            val step = w / (4f + layer + index % 3)
            while (x < w) {
                x += step
                val peak = if (up) base - h * (0.16f - layer * 0.04f) else base
                path.lineTo(x - step / 2f, peak)
                path.lineTo(x, base + h * 0.02f)
                up = !up
            }
            path.lineTo(w.toFloat(), h.toFloat())
            path.close()
            paint.color = if (layer == 0) c[2] else if (layer == 1) Color.argb(200, Color.red(c[2]), Color.green(c[2]), Color.blue(c[2])) else Color.BLACK
            paint.alpha = 255 - layer * 30
            canvas.drawPath(path, paint)
        }
        paint.alpha = 255
        paint.color = c[3]
        paint.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        paint.textSize = w * 0.09f
        canvas.drawText(title, w * 0.08f, h * 0.12f, paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    /** Etiqueta de la pintura a tinta de ejemplo en la biblioteca. */
    const val INK_LABEL = "Pintura a tinta de ejemplo"

    /**
     * Una pintura a tinta de ejemplo, fotografiada como en un museo: el fondo, el montaje de seda
     * y, dentro, el papel tostado con una rama, flores de trazo fino, una aguada, una inscripción,
     * dos sellos rojos y una mancha rosada. El papel ocupa del 20 % al 80 % del ancho y del 16 %
     * al 80 % del alto. Sirve para las capturas y para las pruebas de la preparación para tinta.
     */
    fun scroll(w: Int, h: Int, background: Int = 0xFF1C1C1F.toInt(), mount: Int = 0xFF967855.toInt()): ByteArray {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(background)
        paint.color = mount
        canvas.drawRect(w * 0.12f, h * 0.05f, w * 0.88f, h * 0.95f, paint)
        val l = w * 0.20f
        val t = h * 0.16f
        val r = w * 0.80f
        val b = h * 0.80f
        val pw = r - l
        val ph = b - t
        // El papel, más tostado hacia abajo y hacia la derecha, como los de verdad.
        paint.shader = LinearGradient(l, t, r, b, Color.rgb(228, 207, 167), Color.rgb(196, 176, 138), Shader.TileMode.CLAMP)
        canvas.drawRect(l, t, r, b, paint)
        paint.shader = null
        // Aguada gris.
        paint.color = Color.rgb(150, 136, 110)
        canvas.drawOval(RectF(l + pw * 0.10f, b - ph * 0.31f, l + pw * 0.62f, b - ph * 0.11f), paint)
        // Mancha rosada: no es un sello y no debe salir en rojo.
        paint.color = Color.rgb(226, 184, 158)
        canvas.drawOval(RectF(l + pw * 0.62f, b - ph * 0.18f, l + pw * 0.74f, b - ph * 0.14f), paint)
        // Tronco y ramas.
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = Color.rgb(32, 30, 28)
        paint.strokeWidth = pw * 0.055f
        val trunk = Path()
        trunk.moveTo(l + pw * 0.07f, b - ph * 0.03f)
        trunk.lineTo(l + pw * 0.31f, t + ph * 0.42f)
        trunk.lineTo(l + pw * 0.62f, t + ph * 0.16f)
        canvas.drawPath(trunk, paint)
        paint.strokeWidth = pw * 0.021f
        canvas.drawLine(l + pw * 0.31f, t + ph * 0.42f, l + pw * 0.83f, t + ph * 0.37f, paint)
        paint.strokeWidth = pw * 0.011f
        canvas.drawLine(l + pw * 0.50f, t + ph * 0.25f, l + pw * 0.90f, t + ph * 0.11f, paint)
        // Flores: círculos de trazo fino, en gris.
        paint.strokeWidth = pw * 0.005f
        val random = java.util.Random(7L)
        for (i in 0 until 26) {
            val cx = l + pw * (0.24f + random.nextFloat() * 0.66f)
            val cy = t + ph * (0.09f + random.nextFloat() * 0.42f)
            val radius = pw * (0.011f + random.nextFloat() * 0.015f)
            val gray = 95 + random.nextInt(75)
            paint.color = Color.rgb(gray, gray - 3, gray - 8)
            canvas.drawCircle(cx, cy, radius, paint)
        }
        // Inscripción: dos columnas de trazos pequeños.
        paint.color = Color.rgb(36, 34, 32)
        paint.strokeWidth = pw * 0.007f
        for (col in 0 until 2) {
            for (row in 0 until 14) {
                val x = r - pw * 0.11f - col * pw * 0.07f
                val y = t + ph * 0.07f + row * ph * 0.031f
                canvas.drawLine(x, y, x + pw * 0.036f, y + ph * 0.005f, paint)
                canvas.drawLine(x + pw * 0.017f, y - ph * 0.007f, x + pw * 0.014f, y + ph * 0.018f, paint)
            }
        }
        // Sello lleno, con los caracteres calados.
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(176, 38, 30)
        val sx = r - pw * 0.18f
        val sy = t + ph * 0.54f
        val ss = pw * 0.093f
        canvas.drawRect(sx, sy, sx + ss, sy + ss, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.BUTT
        paint.color = Color.rgb(214, 190, 150)
        paint.strokeWidth = ss * 0.09f
        canvas.drawLine(sx + ss * 0.2f, sy + ss * 0.18f, sx + ss * 0.2f, sy + ss * 0.82f, paint)
        canvas.drawLine(sx + ss * 0.5f, sy + ss * 0.23f, sx + ss * 0.8f, sy + ss * 0.23f, paint)
        canvas.drawLine(sx + ss * 0.5f, sy + ss * 0.56f, sx + ss * 0.8f, sy + ss * 0.77f, paint)
        // Sello de trazo: caracteres rojos sobre el papel.
        paint.color = Color.rgb(170, 40, 34)
        paint.strokeWidth = pw * 0.0085f
        val tx = l + pw * 0.083f
        val ty = t + ph * 0.054f
        val ts = pw * 0.076f
        canvas.drawRect(tx, ty, tx + ts, ty + ts, paint)
        canvas.drawLine(tx + ts * 0.31f, ty + ts * 0.22f, tx + ts * 0.31f, ty + ts * 0.78f, paint)
        canvas.drawLine(tx + ts * 0.53f, ty + ts * 0.47f, tx + ts * 0.81f, ty + ts * 0.47f, paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private val titles = listOf("ALPES", "KIOTO", "SELVA", "MARTE", "NIEBLA", "VOLCÁN", "FIORDO", "LUNA", "DESIERTO")
    private val sizes = listOf(
        Pair(2400, 3400), Pair(2160, 3060), Pair(3276, 4096), Pair(1800, 2550), Pair(2210, 3315),
        Pair(1500, 2100), Pair(3888, 5184), Pair(1200, 1700), Pair(2000, 2830),
    )

    /**
     * hosts: direcciones "host:puerto" de cuadros simulados, en el orden pequeño, izquierdo y
     * derecho. Si no se dan, se usan IP de ejemplo que no responden.
     */
    fun apply(ctx: Context, screen: String, hosts: List<String> = emptyList()) {
        // Biblioteca de ejemplo: nueve verticales y una panorámica.
        var gallery = Gallery.list(ctx)
        if (gallery.size < 10) {
            for (g in gallery) Gallery.delete(ctx, g.file)
            Gallery.addBytes(ctx, poster(4, 3000, 1500, "PANORÁMICA"), "Panorámica de ejemplo")
            for (i in titles.indices.reversed()) {
                Gallery.addBytes(ctx, poster(i, 1200, 1700, titles[i]), "Póster de ejemplo · ${titles[i]}")
                Thread.sleep(3)
            }
            gallery = Gallery.list(ctx)
        }
        val wide = gallery.first { it.label.startsWith("Panorámica") }.file
        val files = gallery.filter { !it.label.startsWith("Panorámica") }.map { it.file }

        val small = Frame("demo-s", "Cuadro pequeño", hosts.getOrNull(0) ?: "192.168.1.88", "F4:90:F2:00:00:01", 1200, 1600, 36)
        val left = Frame("demo-l", "Marco grande Izq", hosts.getOrNull(1) ?: "192.168.1.104", "DA:13:09:00:00:02", 2160, 3060, 100)
        val right = Frame("demo-r", "Marco grande Der", hosts.getOrNull(2) ?: "192.168.1.105", "DF:E0:79:00:00:03", 2160, 3060, 18)
        // Con la casa dada de alta: los dos grandes forman un díptico en el salón y el pequeño está en el despacho.
        val housed = screen == "home" || screen == "rooms" || screen == "prep"
        val cfg = Store.update(ctx) {
            val base = it.copy(
                frames = listOf(small, left, right),
                geminiKey = "demo",
                serperKey = "demo",
                rooms = emptyList(),
                walls = emptyList(),
                groups = emptyList(),
            )
            if (housed) {
                base.copy(
                    rooms = listOf(Room("demo-salon", "Salón"), Room("demo-despacho", "Despacho")),
                    walls = listOf(
                        RoomWall("demo-w1", "demo-salon", "", listOf(left.id, right.id)),
                        RoomWall("demo-w2", "demo-despacho", "", listOf(small.id)),
                    ),
                    groups = listOf(FrameGroup("demo-g1", "demo-w1", listOf(left.id, right.id))),
                )
            } else {
                base
            }
        }
        if (screen == "prep" && Gallery.list(ctx).none { it.label.startsWith(INK_LABEL) }) {
            Gallery.addBytes(ctx, scroll(1400, 2600), INK_LABEL)
        }
        files[3].copyTo(Pusher.thumbFile(ctx, small.id), overwrite = true)
        files[1].copyTo(Pusher.thumbFile(ctx, left.id), overwrite = true)
        files[2].copyTo(Pusher.thumbFile(ctx, right.id), overwrite = true)
        if (History.list(ctx, left.id).isEmpty()) {
            for (i in 4..6) {
                History.add(ctx, left.id, files[i].readBytes())
                Thread.sleep(3)
            }
        }
        if (Scenes.list(ctx).isEmpty()) {
            Scenes.save(ctx, "Navidad", listOf(SceneEntry(left.id, files[5], 0.5f, 0.5f, 1f), SceneEntry(right.id, files[6], 0.5f, 0.5f, 1f)))
            Scenes.save(ctx, "Verano", listOf(SceneEntry(left.id, files[0], 0.5f, 0.5f, 1f), SceneEntry(right.id, files[8], 0.5f, 0.5f, 1f), SceneEntry(small.id, files[2], 0.5f, 0.5f, 1f)))
            val first = Scenes.list(ctx).firstOrNull()
            // Se marca como ya aplicada hoy para que la tarea en segundo plano no la dispare durante la demostración.
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            if (first != null) Schedules.set(ctx, Schedule(first.id, 8, 0, "all", today))
        }

        val items = files.take(9).mapIndexed { i, f ->
            val size = sizes[i % sizes.size]
            TrayItem(
                id = f.path,
                thumb = f,
                full = f,
                candidate = Candidate(f.path, size.first, size.second, "Resultado de ejemplo ${i + 1}", ""),
                label = "${size.first}x${size.second} · Póster de ejemplo ${titles[i % titles.size]}",
                ok = i != 7,
            )
        }
        Wall.results = items
        Wall.text = ""
        Wall.error = false
        Wall.busy = false
        Wall.segment = 0
        Wall.status = "Propuesta lista. Arrastra otra imagen si prefieres, toca un cuadro para encuadrar y pulsa Enviar."
        Wall.pending = mapOf(Pair(left.id, Pending(items[0], files[0], 0.5f, 0.5f, 1f)))
        when (screen) {
            "split" -> {
                val wideItem = TrayItem(id = wide.path, thumb = wide, full = wide, candidate = null, label = "Panorámica de ejemplo")
                val parts = Assistant.splitPendings(cfg, wideItem, wide, left, right, true)
                if (parts != null) Wall.pending = parts
            }
            "library" -> Wall.segment = 1
            "scenes" -> Wall.segment = 2
        }
        Wall.demo = screen
    }
}
