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
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Dispositivo visto en un escaneo. isFrame: anuncia el servicio f000 o su nombre parece de un cuadro. */
data class BleDevice(val name: String, val mac: String, val isFrame: Boolean, val rssi: Int)

/**
 * Despierta el cuadro por Bluetooth LE escribiendo 0x01 (con respuesta) en la característica
 * f001 del servicio f000, igual que la integración bloomin8_bt_wake.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
object BleWaker {
    private val SERVICE_UUID: UUID = UUID.fromString("0000f000-0000-1000-8000-00805f9b34fb")
    private val WAKE_UUID: UUID = UUID.fromString("0000f001-0000-1000-8000-00805f9b34fb")

    /** Explicación del último intento, para el registro. */
    @Volatile
    var lastDetail: String = ""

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
        val uuids = result.scanRecord?.serviceUuids
        if (uuids != null && uuids.any { it.uuid == SERVICE_UUID }) return true
        val n = name.lowercase()
        return n.contains("bloomin") || n.contains("eink") || n.contains("e-ink") ||
            n.contains("canvas") || n.contains("arpobot")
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
            }
        }
        try {
            scanner.startScan(null, scanSettings(), callback)
            delay(millis)
            scanner.stopScan(callback)
        } catch (e: Exception) {
            lastDetail = "error de escaneo: ${e.message}"
            return emptyList()
        }
        val list = synchronized(found) { ArrayList(found.values) }
        lastDetail = "${list.size} dispositivos BLE"
        return list.sortedWith(compareByDescending<BleDevice> { it.isFrame }.thenByDescending { it.rssi })
    }

    /**
     * Localiza el dispositivo por escaneo antes de conectar. Android necesita haberlo visto
     * anunciarse para conocer su tipo de dirección; conectar "a ciegas" por MAC suele fallar.
     */
    private suspend fun find(ctx: Context, address: String, millis: Long): BluetoothDevice? {
        if (!canScan(ctx)) return null
        val scanner = adapter(ctx)?.bluetoothLeScanner ?: return null
        var hit: BluetoothDevice? = null
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (result.device.address.equals(address, ignoreCase = true)) hit = result.device
            }
        }
        try {
            val filter = ScanFilter.Builder().setDeviceAddress(address).build()
            scanner.startScan(listOf(filter), scanSettings(), callback)
            var waited = 0L
            while (hit == null && waited < millis) {
                delay(250L)
                waited += 250L
            }
            scanner.stopScan(callback)
        } catch (e: Exception) {
            return null
        }
        return hit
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

    private suspend fun connectAndWrite(ctx: Context, device: BluetoothDevice): Boolean {
        var gattRef: BluetoothGatt? = null
        val result = withTimeoutOrNull(15_000L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val done = AtomicBoolean(false)
                val writeStarted = AtomicBoolean(false)
                fun finish(ok: Boolean, detail: String) {
                    if (done.compareAndSet(false, true)) {
                        lastDetail = detail
                        cont.resume(ok)
                    }
                }

                val callback = object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            gatt.discoverServices()
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            // Si ya se había lanzado la escritura, el cuadro corta al despertar: se da por bueno.
                            if (writeStarted.get()) {
                                finish(true, "escritura enviada; el cuadro cerró la conexión")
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
                        val props = ch.properties
                        val canWriteWithResponse = (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                        val type = if (canWriteWithResponse) {
                            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        } else {
                            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        }
                        val payload = byteArrayOf(0x01)
                        val started = if (Build.VERSION.SDK_INT >= 33) {
                            gatt.writeCharacteristic(ch, payload, type) == BluetoothStatusCodes.SUCCESS
                        } else {
                            ch.writeType = type
                            ch.value = payload
                            gatt.writeCharacteristic(ch)
                        }
                        if (started) writeStarted.set(true) else finish(false, "la escritura no arrancó")
                    }

                    override fun onCharacteristicWrite(
                        gatt: BluetoothGatt,
                        characteristic: BluetoothGattCharacteristic,
                        status: Int,
                    ) {
                        if (status == BluetoothGatt.GATT_SUCCESS) {
                            finish(true, "escritura confirmada")
                        } else {
                            finish(false, "escritura rechazada (estado $status)")
                        }
                    }
                }

                try {
                    gattRef = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
                } catch (e: Exception) {
                    finish(false, "error al conectar: ${e.message}")
                }
            }
        }
        try {
            gattRef?.disconnect()
            gattRef?.close()
        } catch (e: Exception) {
            // nada
        }
        if (result == null) lastDetail = "sin respuesta en 15 s"
        return result == true
    }

    suspend fun wake(ctx: Context, mac: String): Boolean {
        if (!canConnect(ctx)) {
            lastDetail = "sin permiso de conexión Bluetooth"
            return false
        }
        val address = mac.trim().uppercase()
        val bt = adapter(ctx)
        if (bt == null || !bt.isEnabled) {
            lastDetail = "Bluetooth apagado"
            return false
        }
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            lastDetail = "MAC no válida"
            return false
        }
        val seen = find(ctx, address, 10_000L)
        val device = seen ?: bt.getRemoteDevice(address)
        val prefix = if (seen != null) "visto en escaneo" else "no visto en escaneo"

        var ok = false
        for (attempt in 1..2) {
            ok = connectAndWrite(ctx, device)
            if (ok) break
            delay(1000L)
        }
        lastDetail = "$prefix; $lastDetail"
        return ok
    }
}
