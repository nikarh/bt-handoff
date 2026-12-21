package dev.nikarh.bthandoff.bt

import dev.nikarh.bthandoff.core.Control
import dev.nikarh.bthandoff.core.Kind
import dev.nikarh.bthandoff.core.LocalDevice
import kotlinx.coroutines.delay

/**
 * Bluetooth devices that exist only in this app, for the recordings in demo/: an emulator has no headphones. Debug
 * builds only (HandoffService), turned on by the `simulate` setting, which names the devices connected at the start.
 * Everything else is real: the agent, the transports, the notifications. The same devices, by address, are in the
 * laptop's simulated BlueZ (demo/guest/bluez.py).
 */
class Simulated(
    connectedAtStart: Set<String>,
    private val onConnection: (mac: String, on: Boolean) -> Unit,
) : Control {
    override val tier = "simulated"
    override val canInput = false
    override val refusesNatively = true

    val initiallyConnected = connectedAtStart.map { it.uppercase() }.filter { mac -> DEVICES.any { it.mac == mac } }

    fun devices(): List<LocalDevice> = DEVICES

    override suspend fun connect(mac: String): Boolean {
        if (DEVICES.none { it.mac == mac }) return false
        delay(CONNECT_MS)
        onConnection(mac, true)
        return true
    }

    override suspend fun disconnect(mac: String): Boolean {
        delay(DISCONNECT_MS)
        onConnection(mac, false)
        return true
    }

    override suspend fun refuse(
        mac: String,
        on: Boolean,
    ) = Unit

    companion object {
        private const val CONNECT_MS = 1_200L
        private const val DISCONNECT_MS = 300L
        val DEVICES =
            listOf(
                LocalDevice("4C:87:5D:1A:2B:3C", "WH-1000XM5", Kind.AUDIO, "ic_bt_headphones_a2dp"),
                LocalDevice("F8:5C:7D:4E:5F:60", "JBL Flip 6", Kind.AUDIO, "ic_bt_headphones_a2dp"),
                LocalDevice("3C:28:6D:7E:8F:90", "Pixel Buds Pro 2", Kind.AUDIO, "ic_bt_headphones_a2dp"),
            )
    }
}
