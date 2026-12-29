package app.cuadrosvivos.data

import android.content.Context
import app.cuadrosvivos.engine.Ink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Imagen de una escena para un cuadro, con su encuadre. pos: puesto que ocupaba el cuadro, de
 * izquierda a derecha, dentro del ámbito de la escena (-1 si la escena no tiene ámbito).
 */
data class SceneEntry(
    val frameId: String,
    val file: File,
    val cx: Float,
    val cy: Float,
    val zoom: Float,
    val pos: Int = -1,
)

/**
 * Escena guardada: una imagen por cuadro, lista para aplicarse de golpe. Si es de una habitación
 * o de un grupo (su ámbito), cada imagen va al cuadro que ocupe hoy su puesto, no a un cuadro fijo.
 */
data class Scene(
    val id: String,
    val name: String,
    val entries: List<SceneEntry>,
    val roomId: String = "",
    val groupId: String = "",
)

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
                            pos = item.optInt("pos", -1),
                        ),
                    )
                }
                out.add(Scene(dir.name, json.optString("name"), entries, json.optString("room"), json.optString("group")))
            } catch (e: Exception) {
                // escena ilegible: se ignora
            }
        }
        return out.sortedBy { it.name.lowercase() }
    }

    /**
     * Copia las imágenes a almacenamiento permanente y registra la escena. Las preparadas para
     * tinta se copian tal cual, con su nota, para que sigan enviándose sin retoques.
     */
    fun save(ctx: Context, name: String, entries: List<SceneEntry>, roomId: String = "", groupId: String = "") {
        val dir = File(root(ctx), UUID.randomUUID().toString())
        dir.mkdirs()
        val arr = JSONArray()
        entries.forEachIndexed { i, entry ->
            val fileName = "img_$i.img"
            val copy = File(dir, fileName)
            entry.file.copyTo(copy, overwrite = true)
            Ink.copyNotes(entry.file, copy)
            val item = JSONObject()
            item.put("frame", entry.frameId)
            item.put("file", fileName)
            item.put("cx", entry.cx.toDouble())
            item.put("cy", entry.cy.toDouble())
            item.put("zoom", entry.zoom.toDouble())
            item.put("pos", entry.pos)
            arr.put(item)
        }
        val json = JSONObject().put("name", name).put("items", arr).put("room", roomId).put("group", groupId)
        File(dir, "scene.json").writeText(json.toString())
    }

    /** Cambia el nombre de una escena (su programación, si la tiene, sigue con ella). */
    fun rename(ctx: Context, id: String, name: String): Boolean {
        val dir = File(root(ctx), id)
        val meta = File(dir, "scene.json")
        if (dir.parentFile != root(ctx) || !meta.exists() || name.isBlank()) return false
        return try {
            val json = JSONObject(meta.readText())
            json.put("name", name.trim())
            meta.writeText(json.toString())
            true
        } catch (e: Exception) {
            false
        }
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
