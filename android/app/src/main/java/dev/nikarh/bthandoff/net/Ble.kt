package dev.nikarh.bthandoff.net

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.nikarh.bthandoff.core.quietly

/**
 * Frames as BLE advertisements (docs/protocol.md "Transports"): legacy, non-connectable, manufacturer data of company
 * 0xFFFF, each sent for 3 s as its own advertising set, so the NAME parts of a name go out together. Scans with a
 * filter on that company and the frame's magic byte, which Android keeps running with the screen off.
 */
@SuppressLint("MissingPermission")
class Ble(
    private val adapter: BluetoothAdapter,
    private val onFrame: (ByteArray) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var scanning = false

    private val scanCallback =
        object : ScanCallback() {
            override fun onScanResult(
                type: Int,
                r: ScanResult,
            ) {
                r.scanRecord?.getManufacturerSpecificData(COMPANY)?.let(onFrame)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(0, it) }
            }

            override fun onScanFailed(code: Int) {
                Log.w(TAG, "BLE scan failed: $code")
                scanning = false
            }
        }

    fun start() {
        if (scanning || !adapter.isEnabled) return
        val scanner = adapter.bluetoothLeScanner ?: return
        val filter =
            ScanFilter
                .Builder()
                .setManufacturerData(COMPANY, byteArrayOf(MAGIC), byteArrayOf(-1))
                .build()
        val settings =
            ScanSettings
                .Builder()
                .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                .build()
        runCatching { scanner.startScan(listOf(filter), settings, scanCallback) }
            .onSuccess { scanning = true }
            .onFailure { Log.w(TAG, "BLE scan: $it") }
    }

    fun stop() {
        if (scanning) quietly { adapter.bluetoothLeScanner?.stopScan(scanCallback) }
        scanning = false
    }

    fun send(frame: ByteArray) {
        if (frame.size > MAX_FRAME || !adapter.isEnabled) return
        val advertiser = adapter.bluetoothLeAdvertiser ?: return
        val params =
            AdvertisingSetParameters
                .Builder()
                .setLegacyMode(true)
                .setConnectable(false)
                .setScannable(false)
                .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
                .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
                .build()
        val data = AdvertiseData.Builder().addManufacturerData(COMPANY, frame).build()
        val cb =
            object : AdvertisingSetCallback() {
                override fun onAdvertisingSetStarted(
                    set: AdvertisingSet?,
                    txPower: Int,
                    status: Int,
                ) {
                    if (status != ADVERTISE_SUCCESS) Log.w(TAG, "BLE advertise failed: $status")
                }
            }
        runCatching { advertiser.startAdvertisingSet(params, data, null, null, null, cb) }
            .onSuccess { handler.postDelayed({ quietly { advertiser.stopAdvertisingSet(cb) } }, SEND_MS) }
            .onFailure { Log.w(TAG, "BLE advertise: $it") }
    }

    companion object {
        private const val TAG = "BtHandoff"
        const val COMPANY = 0xFFFF
        const val MAGIC: Byte = 0xB7.toByte()

        /** What fits a legacy advertisement: a frame with at most 4 bytes of payload (NAME). HELLO goes as NAME parts. */
        const val MAX_FRAME = 27
        const val SEND_MS = 3_000L
    }
}
