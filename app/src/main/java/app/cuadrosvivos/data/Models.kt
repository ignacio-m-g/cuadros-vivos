package app.cuadrosvivos.data

import org.json.JSONArray
import org.json.JSONObject

/** Resolución nativa del BLOOMIN8 de 28,5" (vertical). Se usa si el cuadro aún no ha informado la suya. */
const val DEFAULT_WIDTH = 2160
const val DEFAULT_HEIGHT = 3060

data class Frame(
    val id: String,
    val name: String,
    val ip: String,
    val bleMac: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val battery: Int = -1,
    val lastFile: String = "",
) {
    val targetWidth: Int get() = if (width > 0) width else DEFAULT_WIDTH
    val targetHeight: Int get() = if (height > 0) height else DEFAULT_HEIGHT

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("name", name)
        o.put("ip", ip)
        o.put("bleMac", bleMac)
        o.put("width", width)
        o.put("height", height)
        o.put("battery", battery)
        o.put("lastFile", lastFile)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): Frame {
            return Frame(
                id = o.getString("id"),
                name = o.optString("name"),
                ip = o.optString("ip"),
                bleMac = o.optString("bleMac"),
                width = o.optInt("width", 0),
                height = o.optInt("height", 0),
                battery = o.optInt("battery", -1),
                lastFile = o.optString("lastFile"),
            )
        }
    }
}

data class Config(
    val frames: List<Frame> = emptyList(),
    val geminiKey: String = "",
    val braveKey: String = "",
    val serperKey: String = "",
    val textModel: String = "gemini-3.5-flash",
    val imageModel: String = "gemini-3.1-flash-image",
    /** Cuántas imágenes se generan por cuadro para elegir (1 a 3). */
    val variants: Int = 1,
    /** Distancia en cm entre las zonas de imagen de dos cuadros colgados uno junto a otro. */
    val gapCm: Float = 23f,
    /** Último ajuste de imagen usado; es el punto de partida de la siguiente. */
    val lookSaturation: Float = 1.1f,
    val lookContrast: Float = 1.1f,
    val lookBrightness: Float = 0f,
    /**
     * Al enviar a varios cuadros, los que ya están despiertos esperan al resto para repintar a la
     * vez. Desactivado, cada cuadro recibe su imagen en cuanto despierta.
     */
    val syncRepaint: Boolean = true,
) {
    fun toJson(): JSONObject {
        val arr = JSONArray()
        for (f in frames) arr.put(f.toJson())
        val o = JSONObject()
        o.put("frames", arr)
        o.put("geminiKey", geminiKey)
        o.put("braveKey", braveKey)
        o.put("serperKey", serperKey)
        o.put("textModel", textModel)
        o.put("imageModel", imageModel)
        o.put("variants", variants)
        o.put("gapCm", gapCm.toDouble())
        o.put("lookSaturation", lookSaturation.toDouble())
        o.put("lookContrast", lookContrast.toDouble())
        o.put("lookBrightness", lookBrightness.toDouble())
        o.put("syncRepaint", syncRepaint)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): Config {
            val list = ArrayList<Frame>()
            val arr = o.optJSONArray("frames")
            if (arr != null) {
                for (i in 0 until arr.length()) list.add(Frame.fromJson(arr.getJSONObject(i)))
            }
            val defaults = Config()
            return Config(
                frames = list,
                geminiKey = o.optString("geminiKey"),
                braveKey = o.optString("braveKey"),
                serperKey = o.optString("serperKey"),
                textModel = o.optString("textModel", defaults.textModel).ifBlank { defaults.textModel },
                imageModel = o.optString("imageModel", defaults.imageModel).ifBlank { defaults.imageModel },
                variants = o.optInt("variants", 1).coerceIn(1, 3),
                gapCm = o.optDouble("gapCm", 23.0).toFloat().coerceIn(0f, 100f),
                lookSaturation = o.optDouble("lookSaturation", 1.1).toFloat().coerceIn(0f, 2f),
                lookContrast = o.optDouble("lookContrast", 1.1).toFloat().coerceIn(0.5f, 1.5f),
                lookBrightness = o.optDouble("lookBrightness", 0.0).toFloat().coerceIn(-0.3f, 0.3f),
                syncRepaint = o.optBoolean("syncRepaint", true),
            )
        }
    }
}
