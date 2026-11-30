package app.cuadrosvivos.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Imagen de una escena para un cuadro, con su encuadre. */
data class SceneEntry(val frameId: String, val file: File, val cx: Float, val cy: Float, val zoom: Float)

/** Escena guardada: una imagen por cuadro, lista para aplicarse de golpe. */
data class Scene(val id: String, val name: String, val entries: List<SceneEntry>)

object Scenes {
    private fun root(ctx: Context): File {
        val dir = File(ctx.filesDir, "scenes")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun list(ctx: Context): List<Scene> {
        val out = ArrayList<Scene>()
        val dirs = root(ctx).listFiles() ?: return out
        for (dir in dirs) {
            val meta = File(dir, "scene.json")
            if (!dir.isDirectory || !meta.exists()) continue
            try {
                val json = JSONObject(meta.readText())
                val arr = json.optJSONArray("items") ?: JSONArray()
                val entries = ArrayList<SceneEntry>()
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val file = File(dir, item.getString("file"))
                    if (!file.exists()) continue
                    entries.add(
                        SceneEntry(
                            frameId = item.getString("frame"),
                            file = file,
                            cx = item.optDouble("cx", 0.5).toFloat(),
                            cy = item.optDouble("cy", 0.5).toFloat(),
                            zoom = item.optDouble("zoom", 1.0).toFloat(),
                        ),
                    )
                }
                out.add(Scene(dir.name, json.optString("name"), entries))
            } catch (e: Exception) {
                // escena ilegible: se ignora
            }
        }
        return out.sortedBy { it.name.lowercase() }
    }

    /** Copia las imágenes a almacenamiento permanente y registra la escena. */
    fun save(ctx: Context, name: String, entries: List<SceneEntry>) {
        val dir = File(root(ctx), UUID.randomUUID().toString())
        dir.mkdirs()
        val arr = JSONArray()
        entries.forEachIndexed { i, entry ->
            val fileName = "img_$i.img"
            entry.file.copyTo(File(dir, fileName), overwrite = true)
            val item = JSONObject()
            item.put("frame", entry.frameId)
            item.put("file", fileName)
            item.put("cx", entry.cx.toDouble())
            item.put("cy", entry.cy.toDouble())
            item.put("zoom", entry.zoom.toDouble())
            arr.put(item)
        }
        File(dir, "scene.json").writeText(JSONObject().put("name", name).put("items", arr).toString())
    }

    fun delete(ctx: Context, id: String) {
        val dir = File(root(ctx), id)
        if (dir.parentFile == root(ctx)) dir.deleteRecursively()
    }

    /** Escena nombrada en una orden hablada del tipo «pon la escena Navidad». */
    fun match(ctx: Context, spoken: String): Scene? {
        val text = spoken.lowercase()
        if (!text.contains("escena")) return null
        return list(ctx).firstOrNull { it.name.isNotBlank() && text.contains(it.name.trim().lowercase()) }
    }
}
