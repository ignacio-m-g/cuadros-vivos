package app.cuadrosvivos.frame

import android.content.Context
import android.net.ConnectivityManager
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.Inet4Address
import java.util.UUID

/**
 * Alta automática: barre la red local buscando /deviceInfo y, para los cuadros dormidos,
 * los despierta por Bluetooth y observa qué IP nueva aparece (así se empareja MAC BLE e IP).
 */
object Discovery {

    private fun localPrefix(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = cm.activeNetwork ?: return null
        val props = cm.getLinkProperties(network) ?: return null
        for (link in props.linkAddresses) {
            val address = link.address
            if (address is Inet4Address && address.isSiteLocalAddress) {
                val host = address.hostAddress ?: continue
                return host.substringBeforeLast('.')
            }
        }
        return null
    }

    private suspend fun sweep(prefix: String): Map<String, JSONObject> = coroutineScope {
        val gate = Semaphore(48)
        val jobs = (1..254).map { i ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val ip = "$prefix.$i"
                    val info = FrameClient(ip).quickInfo()
                    if (info != null) Pair(ip, info) else null
                }
            }
        }
        jobs.awaitAll().filterNotNull().toMap()
    }

    /** Direcciones MAC que aparezcan en cualquier campo del deviceInfo, como 12 dígitos hex. */
    private fun macsIn(info: JSONObject): List<String> {
        val regex = Regex("(?i)\\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\\b")
        return regex.findAll(info.toString()).map { it.value.replace(":", "").replace("-", "").lowercase() }.toList()
    }

    /**
     * En muchos dispositivos la MAC Bluetooth es la de la Wi-Fi con el último byte desplazado.
     * Si el cuadro declara una MAC casi igual a la de un dispositivo BLE cercano, es el suyo.
     */
    private fun pairByInfo(info: JSONObject, devices: List<BleDevice>): String? {
        val declared = macsIn(info)
        if (declared.isEmpty()) return null
        for (d in devices) {
            val ble = d.mac.replace(":", "").lowercase()
            if (ble.length != 12) continue
            for (m in declared) {
                if (m.substring(0, 10) != ble.substring(0, 10)) continue
                val diff = m.substring(10).toInt(16) - ble.substring(10).toInt(16)
                if (diff >= -3 && diff <= 3) return d.mac
            }
        }
        return null
    }

    suspend fun run(ctx: Context, progress: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val prefix = localPrefix(ctx)
        if (prefix == null) {
            "Conecta el móvil a la Wi-Fi de casa"
        } else {
            val known = Store.load(ctx).frames
            progress("Buscando cuadros despiertos en $prefix.x…")
            val found = HashMap(sweep(prefix))
            val macByIp = HashMap<String, String>()
            val spareMacs = ArrayList<String>()

            progress("Buscando cuadros por Bluetooth…")
            val nearby = BleWaker.scan(ctx)
            if (nearby.isEmpty()) Store.log(ctx, "Bluetooth: ${BleWaker.lastDetail}")
            for (d in nearby.take(25)) {
                val mark = if (d.isFrame) "CUADRO" else "otro"
                Store.log(ctx, "BLE $mark · ${d.name.ifBlank { "(sin nombre)" }} · ${d.mac} · ${d.rssi} dBm")
            }
            val candidates = nearby.filter { it.isFrame }
            val knownByIpEarly = known.associateBy { it.ip }
            for (candidate in candidates) {
                val mac = candidate.mac
                if (known.any { it.bleMac.equals(mac, ignoreCase = true) }) continue
                progress("Despertando ${candidate.name.ifBlank { mac }}…")
                val woke = BleWaker.wake(ctx, mac)
                Store.log(ctx, "Despertar $mac: ${if (woke) "OK" else "fallo"} (${BleWaker.lastDetail})")
                var fresh: Set<String> = emptySet()
                for (attempt in 1..6) {
                    delay(5000L)
                    val now = sweep(prefix)
                    fresh = now.keys - found.keys
                    found.putAll(now)
                    if (fresh.isNotEmpty()) break
                }
                if (fresh.size == 1) macByIp[fresh.first()] = mac else spareMacs.add(mac)
            }

            // Emparejamiento por nombre: el cuadro se anuncia por Bluetooth con su nombre (quizá truncado).
            val usedMacs = HashSet<String>()
            for (k in known) if (k.bleMac.isNotBlank()) usedMacs.add(k.bleMac.uppercase())
            usedMacs.addAll(macByIp.values.map { it.uppercase() })
            for ((ip, info) in found) {
                if (macByIp.containsKey(ip) || !knownByIpEarly[ip]?.bleMac.isNullOrBlank()) continue
                val matches = nearby.filter {
                    BleWaker.nameMatches(info.optString("name"), it.name) && !usedMacs.contains(it.mac.uppercase())
                }
                // Solo si es inequívoco; con dos cuadros de nombre parecido se aprende al despertarlos.
                if (matches.size == 1) {
                    macByIp[ip] = matches[0].mac
                    usedMacs.add(matches[0].mac.uppercase())
                    Store.log(ctx, "Emparejado $ip con BLE ${matches[0].mac} por nombre")
                }
            }

            // Emparejamiento directo por la MAC que declara cada cuadro despierto.
            for ((ip, info) in found) {
                if (macByIp.containsKey(ip)) continue
                val guess = pairByInfo(info, nearby)
                if (guess != null) {
                    macByIp[ip] = guess
                    spareMacs.remove(guess)
                    Store.log(ctx, "Emparejado $ip con BLE $guess por similitud de MAC")
                }
            }

            // Si queda exactamente un cuadro sin MAC y una MAC sin cuadro, se emparejan.
            val knownByIp = known.associateBy { it.ip }
            val withoutMac = found.keys.filter { ip ->
                !macByIp.containsKey(ip) && knownByIp[ip]?.bleMac.isNullOrBlank()
            }
            if (withoutMac.size == 1 && spareMacs.size == 1) macByIp[withoutMac[0]] = spareMacs[0]

            var added = 0
            Store.update(ctx) { c ->
                val frames = ArrayList(c.frames)
                for ((ip, info) in found) {
                    val index = frames.indexOfFirst { it.ip == ip }
                    val mac = macByIp[ip] ?: ""
                    if (index >= 0) {
                        val old = frames[index]
                        frames[index] = old.copy(
                            bleMac = if (old.bleMac.isBlank()) mac else old.bleMac,
                            width = info.optInt("width", old.width),
                            height = info.optInt("height", old.height),
                            battery = info.optInt("battery", old.battery),
                        )
                    } else {
                        added++
                        frames.add(
                            Frame(
                                id = UUID.randomUUID().toString(),
                                name = info.optString("name").ifBlank { "Cuadro ${frames.size + 1}" },
                                ip = ip,
                                bleMac = mac,
                                width = info.optInt("width", 0),
                                height = info.optInt("height", 0),
                                battery = info.optInt("battery", -1),
                            ),
                        )
                    }
                }
                c.copy(frames = frames)
            }
            val summary = "Encontrados ${found.size} cuadros ($added nuevos), ${candidates.size} por Bluetooth"
            Store.log(ctx, "Detección: $summary")
            summary
        }
    }
}
