package app.cuadrosvivos.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Escena guardada: una imagen por cuadro, lista para aplicarse de golpe. items = (id de cuadro, fichero). */
data class Scene(val id: String, val name: String, val items: List<Pair<String, String>>)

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
                val items = ArrayList<Pair<String, String>>()
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    items.add(Pair(item.getString("frame"), item.getString("file")))
                }
                out.add(Scene(dir.name, json.optString("name"), items))
            } catch (e: Exception) {
                // escena ilegible: se ignora
            }
        }
        return out.sortedBy { it.name.lowercase() }
    }

    /** Copia las imágenes propuestas a almacenamiento permanente y registra la escena. */
    fun save(ctx: Context, name: String, images: List<Pair<Frame, File>>): Scene {
        val id = UUID.randomUUID().toString()
        val dir = File(root(ctx), id)
        dir.mkdirs()
        val arr = JSONArray()
        val items = ArrayList<Pair<String, String>>()
        images.forEachIndexed { i, pair ->
            val fileName = "img_$i.img"
            pair.second.copyTo(File(dir, fileName), overwrite = true)
            arr.put(JSONObject().put("frame", pair.first.id).put("file", fileName))
            items.add(Pair(pair.first.id, fileName))
        }
        File(dir, "scene.json").writeText(JSONObject().put("name", name).put("items", arr).toString())
        return Scene(id, name, items)
    }

    fun delete(ctx: Context, id: String) {
        val dir = File(root(ctx), id)
        if (dir.parentFile == root(ctx)) dir.deleteRecursively()
    }

    fun files(ctx: Context, scene: Scene): List<Pair<String, File>> {
        val dir = File(root(ctx), scene.id)
        return scene.items.map { Pair(it.first, File(dir, it.second)) }.filter { it.second.exists() }
    }

    /** Escena nombrada en una orden hablada del tipo «pon la escena Navidad». */
    fun match(ctx: Context, spoken: String): Scene? {
        val text = spoken.lowercase()
        if (!text.contains("escena")) return null
        return list(ctx).firstOrNull { it.name.isNotBlank() && text.contains(it.name.trim().lowercase()) }
    }
}
