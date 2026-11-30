package app.cuadrosvivos.frame

import android.content.Context
import java.io.File

/** Últimas imágenes enviadas a cada cuadro, ya compuestas a su resolución, para volver atrás. */
object History {
    private const val KEEP = 5

    private fun dir(ctx: Context, frameId: String): File {
        val d = File(File(ctx.filesDir, "history"), frameId)
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun add(ctx: Context, frameId: String, jpeg: ByteArray) {
        File(dir(ctx, frameId), "h_${System.currentTimeMillis()}.img").writeBytes(jpeg)
        val all = list(ctx, frameId)
        for (old in all.drop(KEEP)) old.delete()
    }

    /** De la más reciente a la más antigua. */
    fun list(ctx: Context, frameId: String): List<File> {
        val files = dir(ctx, frameId).listFiles() ?: return emptyList()
        return files.filter { it.isFile }.sortedByDescending { it.name }
    }
}
