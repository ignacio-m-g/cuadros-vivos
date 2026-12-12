package app.cuadrosvivos.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.ai.Candidate
import app.cuadrosvivos.ai.Pending
import app.cuadrosvivos.ai.TrayItem
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Gallery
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
        val cfg = Store.update(ctx) {
            it.copy(frames = listOf(small, left, right), geminiKey = "demo", serperKey = "demo")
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
