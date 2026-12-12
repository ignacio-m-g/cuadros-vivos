package app.cuadrosvivos.data

import android.content.Context
import java.io.File
import java.io.InputStream

data class GalleryItem(val file: File, val label: String, val time: Long)

/** Biblioteca permanente: imágenes generadas (siempre) y las enviadas a algún cuadro. */
object Gallery {
    private fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "gallery")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun sidecar(file: File): File = File(file.parentFile, file.name + ".txt")

    fun contains(ctx: Context, file: File): Boolean = file.parentFile == dir(ctx)

    private fun newFile(ctx: Context): File {
        return File(dir(ctx), "g_${System.currentTimeMillis()}_${System.nanoTime() % 1000L}.img")
    }

    fun addBytes(ctx: Context, bytes: ByteArray, label: String): File {
        val file = newFile(ctx)
        file.writeBytes(bytes)
        sidecar(file).writeText(label)
        return file
    }

    /** Guarda una imagen recibida de otra app (por ejemplo, compartida desde Google Fotos). */
    fun addStream(ctx: Context, input: InputStream, label: String): File {
        val file = newFile(ctx)
        file.outputStream().use { input.copyTo(it) }
        sidecar(file).writeText(label)
        return file
    }

    /** Copia una imagen a la biblioteca si aún no está en ella. */
    fun addCopy(ctx: Context, source: File, label: String): File {
        if (contains(ctx, source)) return source
        val file = newFile(ctx)
        source.copyTo(file, overwrite = true)
        sidecar(file).writeText(label)
        return file
    }

    fun list(ctx: Context): List<GalleryItem> {
        val files = dir(ctx).listFiles() ?: return emptyList()
        return files.filter { it.isFile && it.name.endsWith(".img") }
            .map { f ->
                val note = sidecar(f)
                GalleryItem(f, if (note.exists()) note.readText() else "", f.lastModified())
            }
            .sortedByDescending { it.time }
    }

    fun delete(ctx: Context, file: File) {
        if (!contains(ctx, file)) return
        sidecar(file).delete()
        file.delete()
    }
}
