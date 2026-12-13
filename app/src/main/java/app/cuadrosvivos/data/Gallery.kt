package app.cuadrosvivos.data

import android.content.Context
import app.cuadrosvivos.engine.Ink
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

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

    private val sequence = AtomicInteger(0)

    /** Nombre único aunque se añadan varias imágenes en el mismo milisegundo. */
    private fun newFile(ctx: Context): File {
        return File(dir(ctx), "g_${System.currentTimeMillis()}_${1000 + sequence.incrementAndGet()}.img")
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

    /**
     * Copia una imagen a la biblioteca si aún no está en ella. Si ya hay una con el mismo tamaño
     * y la misma etiqueta (la misma imagen enviada otra vez, o a dos cuadros a la vez) no se duplica.
     */
    @Synchronized
    fun addCopy(ctx: Context, source: File, label: String): File {
        if (contains(ctx, source)) return source
        val length = source.length()
        val existing = list(ctx).firstOrNull { it.label == label && it.file.length() == length }
        if (existing != null) return existing.file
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
            .sortedWith(compareByDescending<GalleryItem> { it.time }.thenByDescending { it.file.name })
    }

    fun delete(ctx: Context, file: File) {
        if (!contains(ctx, file)) return
        sidecar(file).delete()
        Ink.deleteNotes(file)
        file.delete()
    }
}
