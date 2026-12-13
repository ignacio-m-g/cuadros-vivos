package app.cuadrosvivos.data

import java.util.UUID

/**
 * Distribución de la casa: habitaciones, sus paredes y los grupos de cuadros que se ven juntos.
 * Cada operación devuelve una configuración nueva y ya coherente; ninguna toca los cuadros en sí,
 * así que cambiar la distribución nunca pierde imágenes ni historial.
 */
object Layout {
    private fun newId(): String = UUID.randomUUID().toString().take(8)

    /**
     * Deja la distribución coherente: quita lo que apunta a algo que ya no existe, no deja un
     * cuadro en dos paredes ni en dos grupos, y cada grupo queda como un tramo de cuadros
     * contiguos de su pared, de izquierda a derecha y con al menos dos.
     */
    fun tidy(cfg: Config): Config {
        val frameIds = cfg.frames.map { it.id }.toSet()
        val rooms = cfg.rooms.filter { it.id.isNotBlank() }.distinctBy { it.id }
        val roomIds = rooms.map { it.id }.toSet()

        val hung = HashSet<String>()
        val wallIds = HashSet<String>()
        val walls = ArrayList<RoomWall>()
        for (wall in cfg.walls) {
            if (wall.id.isBlank() || !roomIds.contains(wall.roomId) || !wallIds.add(wall.id)) continue
            walls.add(wall.copy(frames = wall.frames.filter { frameIds.contains(it) && hung.add(it) }))
        }

        val grouped = HashSet<String>()
        val groupIds = HashSet<String>()
        val groups = ArrayList<FrameGroup>()
        for (group in cfg.groups) {
            val wall = walls.firstOrNull { it.id == group.wallId } ?: continue
            if (group.id.isBlank() || groupIds.contains(group.id)) continue
            val positions = group.frames.filter { !grouped.contains(it) }
                .map { wall.frames.indexOf(it) }
                .filter { it >= 0 }
                .distinct()
                .sorted()
            val run = firstRun(positions)
            if (run.size < 2) continue
            val members = run.map { wall.frames[it] }
            grouped.addAll(members)
            groupIds.add(group.id)
            groups.add(
                group.copy(
                    frames = members,
                    kind = if (group.kind == FrameGroup.KIND_FREE) FrameGroup.KIND_FREE else "",
                    mode = if (FrameGroup.MODES.contains(group.mode)) group.mode else FrameGroup.MODE_INK,
                    gamma = if (group.gamma <= 0f) 0f else group.gamma.coerceIn(1f, 2f),
                ),
            )
        }
        return cfg.copy(rooms = rooms, walls = walls, groups = groups)
    }

    /** El primer tramo de posiciones consecutivas que tenga al menos dos. */
    private fun firstRun(sorted: List<Int>): List<Int> {
        var run = ArrayList<Int>()
        for (position in sorted) {
            if (run.isNotEmpty() && position != run.last() + 1) {
                if (run.size >= 2) return run
                run = ArrayList()
            }
            run.add(position)
        }
        return if (run.size >= 2) run else emptyList()
    }

    /** Habitación nueva. Nace con una pared, que es lo habitual; se le pueden añadir más. */
    fun addRoom(cfg: Config, name: String): Config {
        val clean = name.trim()
        if (clean.isEmpty()) return cfg
        val room = Room(newId(), clean)
        return tidy(cfg.copy(rooms = cfg.rooms + room, walls = cfg.walls + RoomWall(newId(), room.id, "")))
    }

    fun renameRoom(cfg: Config, roomId: String, name: String): Config {
        val clean = name.trim()
        if (clean.isEmpty()) return cfg
        return cfg.copy(rooms = cfg.rooms.map { if (it.id == roomId) it.copy(name = clean) else it })
    }

    /** Borra la habitación con sus paredes y grupos; sus cuadros quedan sin asignar. */
    fun removeRoom(cfg: Config, roomId: String): Config = tidy(cfg.copy(rooms = cfg.rooms.filter { it.id != roomId }))

    fun addWall(cfg: Config, roomId: String, name: String): Config {
        if (cfg.rooms.none { it.id == roomId }) return cfg
        return tidy(cfg.copy(walls = cfg.walls + RoomWall(newId(), roomId, name.trim())))
    }

    fun renameWall(cfg: Config, wallId: String, name: String): Config {
        return cfg.copy(walls = cfg.walls.map { if (it.id == wallId) it.copy(name = name.trim()) else it })
    }

    /** Borra la pared y sus grupos; sus cuadros quedan sin asignar. */
    fun removeWall(cfg: Config, wallId: String): Config = tidy(cfg.copy(walls = cfg.walls.filter { it.id != wallId }))

    /**
     * Cuelga un cuadro en una pared, a la derecha de los que ya tenga. Con wallId vacío lo deja
     * sin asignar. Al cambiar de pared sale del grupo en el que estuviera.
     */
    fun place(cfg: Config, frameId: String, wallId: String): Config {
        if (cfg.wallOf(frameId)?.id == wallId) return cfg
        val walls = cfg.walls.map { wall ->
            val rest = wall.frames.filter { it != frameId }
            if (wall.id == wallId) wall.copy(frames = rest + frameId) else wall.copy(frames = rest)
        }
        val groups = cfg.groups.map { group -> group.copy(frames = group.frames.filter { it != frameId }) }
        return tidy(cfg.copy(walls = walls, groups = groups))
    }

    /**
     * Mueve un cuadro un puesto a la izquierda (-1) o a la derecha (1) dentro de su pared. Dos
     * cuadros de un mismo grupo se intercambian sin más; si el movimiento separa a un cuadro de
     * su grupo, deja de pertenecer a él.
     */
    fun move(cfg: Config, frameId: String, delta: Int): Config {
        val wall = cfg.wallOf(frameId) ?: return cfg
        val from = wall.frames.indexOf(frameId)
        val to = from + delta
        if (from < 0 || to < 0 || to >= wall.frames.size) return cfg
        val order = wall.frames.toMutableList()
        order[from] = order[to]
        order[to] = frameId
        return tidy(cfg.copy(walls = cfg.walls.map { if (it.id == wall.id) it.copy(frames = order) else it }))
    }

    /** Une un cuadro con el que tiene a su derecha en la pared: forman un grupo o amplían el que hubiera. */
    fun link(cfg: Config, frameId: String): Config {
        val wall = cfg.wallOf(frameId) ?: return cfg
        val index = wall.frames.indexOf(frameId)
        if (index < 0 || index + 1 >= wall.frames.size) return cfg
        val right = wall.frames[index + 1]
        val a = cfg.groupOf(frameId)
        val b = cfg.groupOf(right)
        val groups = when {
            a != null && b != null && a.id == b.id -> cfg.groups
            a != null && b != null -> cfg.groups.filter { it.id != b.id }.map { if (it.id == a.id) it.copy(frames = a.frames + b.frames) else it }
            a != null -> cfg.groups.map { if (it.id == a.id) it.copy(frames = a.frames + right) else it }
            b != null -> cfg.groups.map { if (it.id == b.id) it.copy(frames = listOf(frameId) + b.frames) else it }
            else -> cfg.groups + FrameGroup(newId(), wall.id, listOf(frameId, right))
        }
        return tidy(cfg.copy(groups = groups))
    }

    /** Separa un cuadro del que tiene a su derecha: el grupo se parte por ahí. */
    fun unlink(cfg: Config, frameId: String): Config {
        val group = cfg.groupOf(frameId) ?: return cfg
        val index = group.frames.indexOf(frameId)
        if (index < 0 || index + 1 >= group.frames.size) return cfg
        val left = group.frames.subList(0, index + 1).toList()
        val right = group.frames.subList(index + 1, group.frames.size).toList()
        // La parte mayor conserva el grupo (y con él su calibración); la otra, si sigue siendo un grupo, nace con los mismos ajustes.
        val keep = if (right.size > left.size) right else left
        val other = if (right.size > left.size) left else right
        val groups = ArrayList<FrameGroup>()
        for (g in cfg.groups) {
            if (g.id != group.id) {
                groups.add(g)
            } else {
                groups.add(g.copy(frames = keep))
                if (other.size >= 2) groups.add(g.copy(id = newId(), frames = other))
            }
        }
        return tidy(cfg.copy(groups = groups))
    }

    /** Saca un cuadro de su grupo: queda suelto en la misma pared, con sus imágenes y su historial. */
    fun detach(cfg: Config, frameId: String): Config {
        val group = cfg.groupOf(frameId) ?: return cfg
        val groups = cfg.groups.map { if (it.id == group.id) it.copy(frames = it.frames.filter { id -> id != frameId }) else it }
        return tidy(cfg.copy(groups = groups))
    }

    fun setGroup(cfg: Config, groupId: String, transform: (FrameGroup) -> FrameGroup): Config {
        return tidy(cfg.copy(groups = cfg.groups.map { if (it.id == groupId) transform(it) else it }))
    }
}
