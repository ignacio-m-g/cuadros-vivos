package app.cuadrosvivos.frame

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** Dispositivo visto en un escaneo. isFrame: anuncia el servicio f000 o su nombre parece de un cuadro. */
data class BleDevice(val name: String, val mac: String, val isFrame: Boolean, val rssi: Int)

/**
 * Despierta el cuadro por Bluetooth LE con un pulso 0x01-0x00 en la característica f001 del
 * servicio f000, como hace la integración oficial de Home Assistant.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
object BleWaker {
    private val SERVICE_UUID: UUID = UUID.fromString("0000f000-0000-1000-8000-00805f9b34fb")
    private val ALT_SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    private val WAKE_UUID: UUID = UUID.fromString("0000f001-0000-1000-8000-00805f9b34fb")
    private const val MANUFACTURER_ID = 0x013F

    /** Explicación del último intento, para el registro. */
    @Volatile
    var lastDetail: String = ""

    /** Señal (dBm) con que se vio al cuadro en el último intento de despertar; 0 si no se le vio. */
    @Volatile
    var lastRssi: Int = 0

    /** El último intento falló por algo que no se arregla repitiéndolo (Bluetooth apagado, sin permiso…). */
    @Volatile
    var lastFatal: Boolean = false

    /** Lo que se supo de un cuadro al verlo anunciarse: el dispositivo, su señal, si admite conexión y cuándo fue. */
    private class Sighting(val device: BluetoothDevice, val rssi: Int, val connectable: Boolean, val at: Long)

    /** Últimos avistamientos por MAC, para poder conectar sin repetir el escaneo. */
    private val sightings = ConcurrentHashMap<String, Sighting>()

    /** Código de error del último escaneo dirigido (0 si arrancó bien). */
    @Volatile
    private var scanError: Int = 0

    // Android deja sin resultados a la app que empieza más de cinco escaneos en 30 segundos.
    // Se llevan las cuentas para no pasar de cuatro; llegado el límite se conecta con lo ya visto.
    private val scanStarts = ArrayDeque<Long>()

    private fun noteScan() {
        synchronized(scanStarts) { scanStarts.addLast(SystemClock.elapsedRealtime()) }
    }

    private fun mayScan(): Boolean {
        val now = SystemClock.elapsedRealtime()
        synchronized(scanStarts) {
            while (scanStarts.isNotEmpty() && now - scanStarts.first() > 30_000L) scanStarts.removeFirst()
            return scanStarts.size < 4
        }
    }

    private fun granted(ctx: Context, permission: String): Boolean {
        return ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun canScan(ctx: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 31) {
            granted(ctx, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun canConnect(ctx: Context): Boolean {
        return Build.VERSION.SDK_INT < 31 || granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)
    }

    private fun adapter(ctx: Context): BluetoothAdapter? {
        return ctx.getSystemService(BluetoothManager::class.java)?.adapter
    }

    private fun scanSettings(): ScanSettings {
        return ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
    }

    private fun looksLikeFrame(result: ScanResult, name: String): Boolean {
        val record = result.scanRecord
        val uuids = record?.serviceUuids
        if (uuids != null && uuids.any { it.uuid == SERVICE_UUID || it.uuid == ALT_SERVICE_UUID }) return true
        if (record?.getManufacturerSpecificData(MANUFACTURER_ID) != null) return true
        val n = name.lowercase()
        return n.contains("bloomin") || n.contains("eink") || n.contains("e-ink") ||
            n.contains("canvas") || n.contains("arpobot")
    }

    /**
     * El cuadro se anuncia por Bluetooth con su propio nombre, a veces truncado
     * ("Marco grande Izq" aparece como "Marco grand"). Coinciden si uno es prefijo del otro.
     */
    fun nameMatches(frameName: String, bleName: String): Boolean {
        val a = frameName.trim().lowercase()
        val b = bleName.trim().lowercase()
        if (a.length < 4 || b.length < 4) return false
        return a.startsWith(b) || b.startsWith(a)
    }

    /** Escaneo de todos los dispositivos BLE cercanos; los que parecen cuadros van primero. */
    suspend fun scan(ctx: Context, millis: Long = 7000L): List<BleDevice> {
        if (!canScan(ctx)) {
            lastDetail = "sin permiso de escaneo Bluetooth"
            return emptyList()
        }
        val bt = adapter(ctx)
        if (bt == null || !bt.isEnabled) {
            lastDetail = "Bluetooth apagado"
            return emptyList()
        }
        val scanner = bt.bluetoothLeScanner ?: return emptyList()

        val found = LinkedHashMap<String, BleDevice>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name ?: ""
                val device = BleDevice(name, result.device.address, looksLikeFrame(result, name), result.rssi)
                synchronized(found) { found[device.mac] = device }
                if (device.isFrame) {
                    sightings[device.mac.uppercase()] =
                        Sighting(result.device, result.rssi, result.isConnectable, SystemClock.elapsedRealtime())
                }
            }
        }
        var scanning = false
        try {
            noteScan()
            scanner.startScan(null, scanSettings(), callback)
            scanning = true
            delay(millis)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastDetail = "error de escaneo: ${e.message}"
            return emptyList()
        } finally {
            // El escaneo se para siempre, también si la tarea se cancela a mitad: uno olvidado
            // gasta batería y estorba a los siguientes.
            if (scanning) stop(scanner, callback)
        }
        val list = synchronized(found) { ArrayList(found.values) }
        lastDetail = "${list.size} dispositivos BLE"
        return list.sortedWith(compareByDescending<BleDevice> { it.isFrame }.thenByDescending { it.rssi })
    }

    /**
     * Localiza el dispositivo por escaneo antes de conectar. Android necesita haberlo visto
     * anunciarse para conocer su tipo de dirección; conectar "a ciegas" por MAC suele fallar.
     */
    private suspend fun find(ctx: Context, address: String, millis: Long): Sighting? {
        scanError = 0
        if (!canScan(ctx)) return null
        val scanner = adapter(ctx)?.bluetoothLeScanner ?: return null
        var hit: Sighting? = null
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (result.device.address.equals(address, ignoreCase = true)) {
                    // Se queda con la lectura de mejor señal de las que lleguen.
                    val best = hit
                    if (best == null || result.rssi > best.rssi) {
                        hit = Sighting(result.device, result.rssi, result.isConnectable, SystemClock.elapsedRealtime())
                    }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                scanError = errorCode
            }
        }
        var scanning = false
        try {
            val filter = ScanFilter.Builder().setDeviceAddress(address).build()
            noteScan()
            scanner.startScan(listOf(filter), scanSettings(), callback)
            scanning = true
            var waited = 0L
            while (hit == null && scanError == 0 && waited < millis) {
                delay(250L)
                waited += 250L
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        } finally {
            if (scanning) stop(scanner, callback)
        }
        return hit
    }

    private fun stop(scanner: BluetoothLeScanner, callback: ScanCallback) {
        try {
            scanner.stopScan(callback)
        } catch (e: Exception) {
            // el Bluetooth se apagó entretanto
        }
    }

    private fun findWakeCharacteristic(gatt: BluetoothGatt): BluetoothGattCharacteristic? {
        val direct = gatt.getService(SERVICE_UUID)?.getCharacteristic(WAKE_UUID)
        if (direct != null) return direct
        for (service in gatt.services) {
            for (ch in service.characteristics) {
                if (ch.uuid == WAKE_UUID) return ch
            }
        }
        return null
    }

    /** Escribe un byte en f001, sin respuesta si la característica lo admite (como la app oficial). */
    private fun writeByte(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic, value: Int): Boolean {
        val noResponse = (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val type = if (noResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        val payload = byteArrayOf(value.toByte())
        return if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeCharacteristic(ch, payload, type) == BluetoothStatusCodes.SUCCESS
        } else {
            ch.writeType = type
            ch.value = payload
            gatt.writeCharacteristic(ch)
        }
    }

    /**
     * Conecta, manda el pulso y suelta la conexión. "background": conexión en segundo plano de
     * Android (autoConnect), más lenta pero mucho más tolerante cuando la señal es débil.
     */
    private suspend fun connectAndWrite(ctx: Context, device: BluetoothDevice, background: Boolean, timeoutMs: Long): Boolean {
        var gattRef: BluetoothGatt? = null
        val linked = AtomicBoolean(false)
        val released = CompletableDeferred<Unit>()
        var result: Boolean? = null
        try {
            result = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val done = AtomicBoolean(false)
                    val writeStarted = AtomicBoolean(false)
                    val pulseStep = AtomicInteger(0)
                    fun finish(ok: Boolean, detail: String) {
                        if (done.compareAndSet(false, true)) {
                            lastDetail = detail
                            cont.resume(ok)
                        }
                    }

                    val callback = object : BluetoothGattCallback() {
                        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                            if (newState == BluetoothProfile.STATE_CONNECTED) {
                                linked.set(true)
                                gatt.discoverServices()
                            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                                val was = linked.getAndSet(false)
                                released.complete(Unit)
                                // Si ya se había lanzado la escritura, el cuadro corta al despertar: se da por bueno.
                                if (writeStarted.get()) {
                                    finish(true, "escritura enviada; el cuadro cerró la conexión")
                                } else if (was) {
                                    finish(false, "conectó pero se cortó antes del pulso (estado $status)")
                                } else {
                                    finish(false, "no se pudo conectar (estado $status)")
                                }
                            }
                        }

                        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                            val ch = findWakeCharacteristic(gatt)
                            if (ch == null) {
                                val services = gatt.services.joinToString(",") { it.uuid.toString().substring(4, 8) }
                                finish(false, "sin característica f001 (servicios: $services)")
                                return
                            }
                            if (writeByte(gatt, ch, 0x01)) {
                                writeStarted.set(true)
                            } else {
                                finish(false, "la escritura no arrancó")
                            }
                        }

                        override fun onCharacteristicWrite(
                            gatt: BluetoothGatt,
                            characteristic: BluetoothGattCharacteristic,
                            status: Int,
                        ) {
                            if (status != BluetoothGatt.GATT_SUCCESS) {
                                finish(false, "escritura rechazada (estado $status)")
                                return
                            }
                            // El despertar es un pulso: 0x01 y, a continuación, 0x00.
                            if (pulseStep.getAndIncrement() == 0) {
                                if (!writeByte(gatt, characteristic, 0x00)) finish(true, "0x01 enviado; 0x00 no arrancó")
                            } else {
                                finish(true, "pulso 0x01-0x00 confirmado")
                            }
                        }
                    }

                    try {
                        gattRef = device.connectGatt(ctx, background, callback, BluetoothDevice.TRANSPORT_LE)
                    } catch (e: Exception) {
                        finish(false, "error al conectar: ${e.message}")
                    }
                }
            }
        } finally {
            // La conexión se suelta siempre, también si la tarea se cancela a mitad: una conexión
            // olvidada dejaría al cuadro sin poder aceptar la siguiente.
            val gatt = gattRef
            val sent = result == true
            if (gatt != null) {
                withContext(NonCancellable) {
                    try {
                        // Con el pulso recién escrito se le da un instante para que salga por el aire
                        // antes de colgar. Y se espera a que el enlace se cierre de verdad antes de
                        // liberarlo: si no, puede quedarse a medio cerrar y estorbar al siguiente intento.
                        if (sent) delay(200L)
                        gatt.disconnect()
                        if (linked.get()) withTimeoutOrNull(1500L) { released.await() }
                    } catch (e: Exception) {
                        // nada
                    }
                    try {
                        gatt.close()
                    } catch (e: Exception) {
                        // nada
                    }
                }
            }
        }
        if (result == null) {
            lastDetail = if (background) {
                "tampoco conectó en segundo plano en ${timeoutMs / 1000} s"
            } else {
                "sin respuesta en ${timeoutMs / 1000} s"
            }
        }
        return result == true
    }

    /**
     * Un intento completo de despertar: localizar el cuadro, conectar y mandarle el pulso.
     * "thorough" (a partir del segundo intento del envío) añade un último recurso más lento.
     * El detalle de lo ocurrido queda en lastDetail.
     */
    suspend fun wake(ctx: Context, mac: String, thorough: Boolean = false): Boolean {
        lastRssi = 0
        lastFatal = true
        if (!canConnect(ctx)) {
            lastDetail = "la app no tiene permiso de Bluetooth"
            return false
        }
        val address = mac.trim().uppercase()
        val bt = adapter(ctx)
        if (bt == null || !bt.isEnabled) {
            lastDetail = "el Bluetooth del móvil está apagado"
            return false
        }
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            lastDetail = "MAC no válida"
            return false
        }
        lastFatal = false

        // Primero se le busca anunciándose. Si Android ya no deja escanear más por ahora, se usa
        // lo que se vio de él hace un momento.
        val limited = !mayScan()
        val seen: Sighting? = if (limited) null else find(ctx, address, if (thorough) 12_000L else 10_000L)
        val note = when {
            limited -> "sin escanear (Android limita los escaneos seguidos)"
            scanError != 0 -> "el escaneo falló (código $scanError)"
            else -> "no visto en escaneo"
        }
        if (seen != null) sightings[address] = seen
        val remembered = sightings[address]
        val device = seen?.device ?: remembered?.device ?: bt.getRemoteDevice(address)
        val where = when {
            seen != null && seen.connectable -> "visto en escaneo a ${seen.rssi} dBm"
            seen != null -> "visto en escaneo a ${seen.rssi} dBm, anunciándose como no conectable"
            remembered != null -> {
                val ago = (SystemClock.elapsedRealtime() - remembered.at) / 1000L
                "$note; visto hace $ago s a ${remembered.rssi} dBm"
            }
            else -> note
        }
        // Lo que se sabe de él para decidir cuánto insistir: lo recién visto o, sin escaneo, lo recordado.
        val reference = seen ?: if (limited) remembered else null
        lastRssi = reference?.rssi ?: 0

        var ok = false
        var tries = 0
        // Sin haberlo visto anunciarse (o si dice no admitir conexiones), insistir sirve de poco: un solo intento.
        val direct = if (reference != null && reference.connectable) 2 else 1
        while (!ok && tries < direct) {
            if (tries > 0) delay(1500L)
            tries++
            ok = connectAndWrite(ctx, device, false, 10_000L)
        }
        if (!ok && thorough && reference != null) {
            delay(1000L)
            tries++
            ok = connectAndWrite(ctx, device, true, 12_000L)
        }
        val count = if (tries > 1) " · $tries intentos de conexión" else ""
        lastDetail = "$where; $lastDetail$count"
        return ok
    }
}
