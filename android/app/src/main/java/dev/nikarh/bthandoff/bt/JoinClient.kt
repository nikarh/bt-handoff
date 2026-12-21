package dev.nikarh.bthandoff.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import dev.nikarh.bthandoff.core.quietly
import dev.nikarh.bthandoff.proto.Pairing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hands the household key to a new host that shows a join code (docs/pairing.md): finds its advertisement by the
 * join id, connects, asks for an MTU that fits the value, and writes it with response.
 */
@SuppressLint("MissingPermission")
class JoinClient(
    private val ctx: Context,
    private val adapter: BluetoothAdapter,
) {
    enum class Step { SEARCHING, CONNECTING, SENDING }

    sealed interface Result {
        data object Done : Result

        data class Failed(
            val reason: String,
        ) : Result
    }

    private sealed interface Event {
        data class Connected(
            val on: Boolean,
            val status: Int,
        ) : Event

        data class Mtu(
            val mtu: Int,
            val status: Int,
        ) : Event

        data class Discovered(
            val status: Int,
        ) : Event

        data class Written(
            val status: Int,
        ) : Event
    }

    /** Runs the handover; [step] is told what it is doing. At most [timeoutMs] in all. */
    suspend fun run(
        key: ByteArray,
        secret: ByteArray,
        step: (Step) -> Unit,
        timeoutMs: Long = 30_000,
    ): Result {
        if (!adapter.isEnabled) return Result.Failed("Bluetooth is off")
        var current = Step.SEARCHING
        val go = { s: Step ->
            current = s
            Log.i(TAG, "join: $s")
            step(s)
        }
        var gatt: BluetoothGatt? = null
        val result =
            withTimeoutOrNull(timeoutMs) {
                go(Step.SEARCHING)
                val device = find(Pairing.joinId(secret)) ?: return@withTimeoutOrNull Result.Failed("Bluetooth scanning failed")
                go(Step.CONNECTING)
                val events = Channel<Event>(Channel.UNLIMITED)
                val cb =
                    object : BluetoothGattCallback() {
                        override fun onConnectionStateChange(
                            g: BluetoothGatt,
                            status: Int,
                            state: Int,
                        ) {
                            events.trySend(Event.Connected(state == BluetoothProfile.STATE_CONNECTED, status))
                        }

                        override fun onMtuChanged(
                            g: BluetoothGatt,
                            mtu: Int,
                            status: Int,
                        ) {
                            events.trySend(Event.Mtu(mtu, status))
                        }

                        override fun onServicesDiscovered(
                            g: BluetoothGatt,
                            status: Int,
                        ) {
                            events.trySend(Event.Discovered(status))
                        }

                        override fun onCharacteristicWrite(
                            g: BluetoothGatt,
                            c: BluetoothGattCharacteristic,
                            status: Int,
                        ) {
                            events.trySend(Event.Written(status))
                        }
                    }

                @Suppress("DEPRECATION")
                val g = device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
                gatt = g

                suspend fun next(): Event {
                    val e = events.receive()
                    if (e is Event.Connected && !e.on) throw Lost()
                    return e
                }
                try {
                    var e = next()
                    while (e !is Event.Connected) e = next()
                    g.requestMtu(REQUESTED_MTU)
                    while (e !is Event.Mtu) e = next()
                    if (e.mtu < Pairing.MIN_MTU) return@withTimeoutOrNull Result.Failed("The connection can't carry the key (MTU ${e.mtu})")
                    g.discoverServices()
                    while (e !is Event.Discovered) e = next()
                    val c =
                        g.getService(Pairing.SERVICE)?.getCharacteristic(Pairing.CHARACTERISTIC)
                            ?: return@withTimeoutOrNull Result.Failed("The host doesn't offer the handover")
                    go(Step.SENDING)
                    if (!write(g, c, Pairing.joinValue(key, secret))) return@withTimeoutOrNull Result.Failed("Sending the key failed")
                    while (e !is Event.Written) e = next()
                    if (e.status == BluetoothGatt.GATT_SUCCESS) {
                        Result.Done
                    } else {
                        Result.Failed("The new host refused the key (it shows a different code?)")
                    }
                } catch (_: Lost) {
                    Result.Failed("The connection dropped")
                }
            }
        gatt?.let {
            quietly { it.disconnect() }
            quietly { it.close() }
        }
        val r =
            result
                ?: Result.Failed(
                    when (current) {
                        Step.SEARCHING -> "No host showing this code was found nearby"
                        Step.CONNECTING -> "Couldn't connect to the new host"
                        Step.SENDING -> "The new host didn't answer"
                    },
                )
        Log.i(TAG, "join: $r")
        return r
    }

    private class Lost : Exception()

    /** The first device advertising this join id; waits until cancelled. Null when scanning can't start. */
    private suspend fun find(id: ByteArray): BluetoothDevice? {
        val scanner = adapter.bluetoothLeScanner ?: return null
        val found = CompletableDeferred<BluetoothDevice?>()
        val cb =
            object : ScanCallback() {
                override fun onScanResult(
                    type: Int,
                    r: ScanResult,
                ) {
                    found.complete(r.device)
                }

                override fun onScanFailed(code: Int) {
                    found.complete(null)
                }
            }
        val filter = ScanFilter.Builder().setServiceData(ParcelUuid(Pairing.SERVICE), id).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter), settings, cb)
        try {
            return found.await()
        } finally {
            quietly { scanner.stopScan(cb) }
        }
    }

    private fun write(
        g: BluetoothGatt,
        c: BluetoothGattCharacteristic,
        value: ByteArray,
    ): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            c.value = value
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            g.writeCharacteristic(c)
        }

    private companion object {
        const val REQUESTED_MTU = 517
        const val TAG = "BtHandoff"
    }
}
