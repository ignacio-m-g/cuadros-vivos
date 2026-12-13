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
    /** Modelo de panel, tal como lo dice el propio cuadro (o lo escribe el usuario). */
    val model: String = "",
    /** Lleva paspartú: marco blanco de cartón alrededor de la imagen. */
    val mat: Boolean = false,
    /**
     * Envío exacto: lo ya preparado para tinta viaja al panel punto por punto (en bruto), sin
     * JPEG y sin que el cuadro vuelva a tramarlo. Solo en el panel de 28,5″ y una vez comprobado.
     */
    val raw: Boolean = false,
    /** El envío exacto sale girado media vuelta (según cómo cuelgue el cuadro). */
    val rawFlip: Boolean = false,
    /** Lo último que se le envió fue en bruto: el cuadro no lo guarda entre sus imágenes. */
    val rawShown: Boolean = false,
    /** Imagen que el cuadro decía mostrar justo antes de ese envío en bruto. */
    val rawOver: String = "",
) {
    val targetWidth: Int get() = if (width > 0) width else DEFAULT_WIDTH
    val targetHeight: Int get() = if (height > 0) height else DEFAULT_HEIGHT

    /** Colgado en vertical (más alto que ancho). */
    val vertical: Boolean get() = targetHeight >= targetWidth

    /** Modelo para mostrar: el escrito a mano o, si no hay, el que corresponde a su resolución. */
    val modelLabel: String
        get() {
            if (model.isNotBlank()) return model
            val long = maxOf(targetWidth, targetHeight)
            val short = minOf(targetWidth, targetHeight)
            return when {
                long == 3060 && short == 2160 -> "BLOOMIN8 28,5″ · Spectra 6"
                long == 1600 && short == 1200 -> "BLOOMIN8 13,3″ · Spectra 6"
                else -> ""
            }
        }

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
        o.put("model", model)
        o.put("mat", mat)
        o.put("raw", raw)
        o.put("rawFlip", rawFlip)
        o.put("rawShown", rawShown)
        o.put("rawOver", rawOver)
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
                model = o.optString("model"),
                mat = o.optBoolean("mat", false),
                raw = o.optBoolean("raw", false),
                rawFlip = o.optBoolean("rawFlip", false),
                rawShown = o.optBoolean("rawShown", false),
                rawOver = o.optString("rawOver"),
            )
        }
    }
}

/** Habitación de la casa. */
data class Room(val id: String, val name: String)

/** Pared de una habitación, con los cuadros que cuelgan en ella de izquierda a derecha. */
data class RoomWall(val id: String, val roomId: String, val name: String, val frames: List<String> = emptyList())

/**
 * Cuadros de una pared que se ven juntos, de izquierda a derecha. Guarda además cómo se preparan
 * las imágenes para ese grupo, que es lo que afina la calibración.
 */
data class FrameGroup(
    val id: String,
    val wallId: String,
    val frames: List<String>,
    /** "" = según cuántos son (díptico, tríptico…); "libre" = conjunto sin composición común. */
    val kind: String = "",
    /** Paleta con la que se preparan sus imágenes: "tinta", "mono" o "color". */
    val mode: String = MODE_INK,
    /** Gamma de la tinta; 0 = la elige la app según lo densa que sea la obra. */
    val gamma: Float = 0f,
) {
    /** Las imágenes se componen para que parezcan salir del centro del grupo. */
    val joint: Boolean get() = kind != KIND_FREE && frames.size in 2..3

    companion object {
        const val KIND_FREE = "libre"
        const val MODE_INK = "tinta"
        const val MODE_MONO = "mono"
        const val MODE_COLOR = "color"
        val MODES = listOf(MODE_INK, MODE_MONO, MODE_COLOR)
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
    /** Dónde está cada cuadro: habitaciones, sus paredes y los grupos que se ven juntos. */
    val rooms: List<Room> = emptyList(),
    val walls: List<RoomWall> = emptyList(),
    val groups: List<FrameGroup> = emptyList(),
) {
    /** Pared en la que cuelga un cuadro, o null si aún no se le ha asignado ninguna. */
    fun wallOf(frameId: String): RoomWall? = walls.firstOrNull { it.frames.contains(frameId) }

    fun roomOf(frameId: String): Room? {
        val wall = wallOf(frameId) ?: return null
        return rooms.firstOrNull { it.id == wall.roomId }
    }

    /** Grupo dado de alta al que pertenece un cuadro, o null si va suelto. */
    fun groupOf(frameId: String): FrameGroup? = groups.firstOrNull { it.frames.contains(frameId) }

    /** Cuadros de un grupo, de izquierda a derecha (solo los que siguen dados de alta). */
    fun framesOf(group: FrameGroup): List<Frame> = group.frames.mapNotNull { id -> frames.firstOrNull { it.id == id } }

    /** Cuadros de una habitación en el orden en que se ven: pared a pared y de izquierda a derecha. */
    fun framesIn(roomId: String): List<Frame> {
        val ids = walls.filter { it.roomId == roomId }.flatMap { it.frames }
        return ids.mapNotNull { id -> frames.firstOrNull { it.id == id } }
    }

    /** Cuadros que aún no están en ninguna pared. */
    fun unplaced(): List<Frame> = frames.filter { wallOf(it.id) == null }

    /** Todos los cuadros en el orden de la casa: habitación a habitación y, al final, los sin asignar. */
    fun ordered(): List<Frame> = rooms.flatMap { framesIn(it.id) } + unplaced()

    /**
     * Hacia dónde queda el centro del grupo visto desde un cuadro: 1 si el centro está a su
     * derecha (es de los de la izquierda), -1 si está a su izquierda y 0 si va suelto, está en
     * medio o el grupo no se compone en conjunto.
     */
    fun centerSide(frameId: String): Int {
        val group = groupOf(frameId) ?: return 0
        if (!group.joint) return 0
        val index = group.frames.indexOf(frameId)
        val middle = (group.frames.size - 1) / 2f
        return if (index < middle) 1 else if (index > middle) -1 else 0
    }

    /** Nombre para mostrar de un grupo según cuántos cuadros lo forman. */
    fun kindLabel(group: FrameGroup): String {
        return when {
            group.kind == FrameGroup.KIND_FREE -> "conjunto libre"
            group.frames.size == 2 -> "díptico"
            group.frames.size == 3 -> "tríptico"
            else -> "conjunto de ${group.frames.size}"
        }
    }

    /**
     * A qué pertenecen en común unos cuadros: (habitación, grupo). Si todos son de un mismo grupo
     * se devuelven ambos; si solo comparten habitación, el grupo va vacío; si no, los dos vacíos.
     */
    fun scopeOf(frameIds: Collection<String>): Pair<String, String> {
        if (frameIds.isEmpty()) return Pair("", "")
        val roomIds = frameIds.map { roomOf(it)?.id ?: "" }.distinct()
        val room = if (roomIds.size == 1) roomIds[0] else ""
        val groupIds = frameIds.map { groupOf(it)?.id ?: "" }.distinct()
        val group = if (groupIds.size == 1) groupIds[0] else ""
        return Pair(room, if (room.isBlank()) "" else group)
    }

    /** Cuadros a los que se refiere un ámbito, de izquierda a derecha; vacío si ya no existe. */
    fun framesOfScope(roomId: String, groupId: String): List<Frame> {
        if (groupId.isNotBlank()) {
            val group = groups.firstOrNull { it.id == groupId }
            if (group != null) return framesOf(group)
        }
        if (roomId.isNotBlank() && rooms.any { it.id == roomId }) return framesIn(roomId)
        return emptyList()
    }

    /** Nombre de un ámbito para enseñarlo: «Salón · díptico», «Salón» o vacío. */
    fun scopeLabel(roomId: String, groupId: String): String {
        val room = rooms.firstOrNull { it.id == roomId }?.name ?: ""
        val group = groups.firstOrNull { it.id == groupId }
        return if (group != null && room.isNotBlank()) "$room · ${kindLabel(group)}" else room
    }

    /** Dónde está un cuadro, en pocas palabras: «Salón · Pared del banco», o vacío si no se sabe. */
    fun placeLabel(frameId: String): String {
        val wall = wallOf(frameId) ?: return ""
        val room = rooms.firstOrNull { it.id == wall.roomId }?.name ?: ""
        return if (wall.name.isBlank() || wall.name.equals(room, ignoreCase = true)) room else "$room · ${wall.name}"
    }

    fun toJson(): JSONObject {
        val arr = JSONArray()
        for (f in frames) arr.put(f.toJson())
        val o = JSONObject()
        o.put("frames", arr)
        val roomArr = JSONArray()
        for (r in rooms) roomArr.put(JSONObject().put("id", r.id).put("name", r.name))
        o.put("rooms", roomArr)
        val wallArr = JSONArray()
        for (w in walls) {
            wallArr.put(JSONObject().put("id", w.id).put("room", w.roomId).put("name", w.name).put("frames", JSONArray(w.frames)))
        }
        o.put("walls", wallArr)
        val groupArr = JSONArray()
        for (g in groups) {
            groupArr.put(
                JSONObject().put("id", g.id).put("wall", g.wallId).put("frames", JSONArray(g.frames))
                    .put("kind", g.kind).put("mode", g.mode).put("gamma", g.gamma.toDouble()),
            )
        }
        o.put("groups", groupArr)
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
            val rooms = ArrayList<Room>()
            val roomArr = o.optJSONArray("rooms") ?: JSONArray()
            for (i in 0 until roomArr.length()) {
                val r = roomArr.optJSONObject(i) ?: continue
                rooms.add(Room(r.optString("id"), r.optString("name")))
            }
            val walls = ArrayList<RoomWall>()
            val wallArr = o.optJSONArray("walls") ?: JSONArray()
            for (i in 0 until wallArr.length()) {
                val w = wallArr.optJSONObject(i) ?: continue
                walls.add(RoomWall(w.optString("id"), w.optString("room"), w.optString("name"), strings(w.optJSONArray("frames"))))
            }
            val groups = ArrayList<FrameGroup>()
            val groupArr = o.optJSONArray("groups") ?: JSONArray()
            for (i in 0 until groupArr.length()) {
                val g = groupArr.optJSONObject(i) ?: continue
                groups.add(
                    FrameGroup(
                        id = g.optString("id"),
                        wallId = g.optString("wall"),
                        frames = strings(g.optJSONArray("frames")),
                        kind = g.optString("kind"),
                        mode = g.optString("mode", FrameGroup.MODE_INK),
                        gamma = g.optDouble("gamma", 0.0).toFloat(),
                    ),
                )
            }
            val defaults = Config()
            val loaded = Config(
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
                rooms = rooms,
                walls = walls,
                groups = groups,
            )
            // Lo guardado puede venir de una versión anterior o haberse quedado con referencias sueltas.
            return Layout.tidy(loaded)
        }

        private fun strings(arr: JSONArray?): List<String> {
            val out = ArrayList<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i)
                    if (value.isNotBlank()) out.add(value)
                }
            }
            return out
        }
    }
}
