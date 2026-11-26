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
import android.bluetooth.le.ScanResult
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

/**
 * Despierta el cuadro por Bluetooth LE escribiendo 0x01 en la característica f001
 * (mismo mecanismo que la integración bloomin8_bt_wake).
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
object BleWaker {
    private val WAKE_UUID: UUID = UUID.fromString("0000f001-0000-1000-8000-00805f9b34fb")

    private fun granted(ctx: Context, permission: String): Boolean {
        return ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun adapter(ctx: Context): BluetoothAdapter? {
        return ctx.getSystemService(BluetoothManager::class.java)?.adapter
    }

    private fun findWakeCharacteristic(gatt: BluetoothGatt): BluetoothGattCharacteristic? {
        for (service in gatt.services) {
            for (ch in service.characteristics) {
                if (ch.uuid == WAKE_UUID) return ch
            }
        }
        // Por si f001 fuese el servicio: primera característica escribible dentro de él.
        val service = gatt.getService(WAKE_UUID) ?: return null
        val writable = BluetoothGattCharacteristic.PROPERTY_WRITE or
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
        return service.characteristics.firstOrNull { (it.properties and writable) != 0 }
    }

    suspend fun wake(ctx: Context, mac: String): Boolean {
        if (Build.VERSION.SDK_INT >= 31 && !granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)) return false
        val address = mac.trim().uppercase()
        val bt = adapter(ctx) ?: return false
        if (!bt.isEnabled || !BluetoothAdapter.checkBluetoothAddress(address)) return false
        val device = bt.getRemoteDevice(address)

        var gattRef: BluetoothGatt? = null
        val result = withTimeoutOrNull(20_000L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val done = AtomicBoolean(false)
                fun finish(ok: Boolean) {
                    if (done.compareAndSet(false, true)) cont.resume(ok)
                }

                val callback = object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            gatt.discoverServices()
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            finish(false)
                        }
                    }

                    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                        val ch = findWakeCharacteristic(gatt)
                        if (ch == null) {
                            finish(false)
                            return
                        }
                        val props = ch.properties
                        val onlyNoResponse =
                            (props and BluetoothGattCharacteristic.PROPERTY_WRITE) == 0 &&
                                (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                        val type = if (onlyNoResponse) {
                            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        } else {
                            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        }
                        val payload = byteArrayOf(0x01)
                        val started = if (Build.VERSION.SDK_INT >= 33) {
                            gatt.writeCharacteristic(ch, payload, type) == BluetoothStatusCodes.SUCCESS
                        } else {
                            ch.writeType = type
                            ch.value = payload
                            gatt.writeCharacteristic(ch)
                        }
                        if (!started) finish(false)
                    }

                    override fun onCharacteristicWrite(
                        gatt: BluetoothGatt,
                        characteristic: BluetoothGattCharacteristic,
                        status: Int,
                    ) {
                        finish(status == BluetoothGatt.GATT_SUCCESS)
                    }
                }

                try {
                    gattRef = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
                } catch (e: Exception) {
                    finish(false)
                }
            }
        }
        try {
            gattRef?.disconnect()
            gattRef?.close()
        } catch (e: Exception) {
            // nada
        }
        return result == true
    }

    /** Escaneo corto para elegir la MAC Bluetooth del cuadro. Devuelve pares (nombre, MAC). */
    suspend fun scan(ctx: Context, millis: Long = 6000L): List<Pair<String, String>> {
        if (Build.VERSION.SDK_INT >= 31) {
            if (!granted(ctx, Manifest.permission.BLUETOOTH_SCAN)) return emptyList()
        } else {
            if (!granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)) return emptyList()
        }
        val bt = adapter(ctx) ?: return emptyList()
        if (!bt.isEnabled) return emptyList()
        val scanner = bt.bluetoothLeScanner ?: return emptyList()

        val found = LinkedHashMap<String, String>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name ?: return
                synchronized(found) { found[result.device.address] = name }
            }
        }
        try {
            scanner.startScan(callback)
            delay(millis)
            scanner.stopScan(callback)
        } catch (e: Exception) {
            return emptyList()
        }
        synchronized(found) {
            return found.map { Pair(it.value, it.key) }
        }
    }
}
