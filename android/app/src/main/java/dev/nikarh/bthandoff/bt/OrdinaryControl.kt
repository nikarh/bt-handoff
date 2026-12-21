@file:SuppressLint("MissingPermission", "DiscouragedPrivateApi", "PrivateApi", "SoonBlockedPrivateApi")

package dev.nikarh.bthandoff.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import dev.nikarh.bthandoff.core.Control
import dev.nikarh.bthandoff.core.Kind

/**
 * What an ordinary app may do (docs/feasibility.md): connect and disconnect A2DP and disconnect hands-free through
 * hidden APIs. Android connects a device's other allowed profiles once one is up. It can't touch HID devices, and
 * can't refuse reconnects: the agent disconnects a device given away again when it comes back.
 */
class OrdinaryControl(
    private val registry: Registry,
) : Control {
    override val tier = "app"
    override val canInput = false
    override val refusesNatively = false

    override suspend fun connect(mac: String): Boolean {
        val d = registry.device(mac) ?: return false
        if (Registry.kind(d) != Kind.AUDIO) return false
        return call(registry.proxy(BluetoothProfile.A2DP), "connect", d)
    }

    override suspend fun disconnect(mac: String): Boolean {
        val d = registry.device(mac) ?: return false
        val a2dp = call(registry.proxy(BluetoothProfile.A2DP), "disconnect", d)
        val headset = call(registry.proxy(BluetoothProfile.HEADSET), "disconnect", d)
        return a2dp || headset
    }

    override suspend fun refuse(
        mac: String,
        on: Boolean,
    ) = Unit

    companion object {
        /** Calls a hidden `name(BluetoothDevice): Boolean` of a profile proxy; false when it isn't there or refused. */
        fun call(
            proxy: BluetoothProfile?,
            name: String,
            d: BluetoothDevice,
        ): Boolean {
            proxy ?: return false
            return runCatching {
                val m = proxy.javaClass.getMethod(name, BluetoothDevice::class.java)
                m.invoke(proxy, d) as? Boolean ?: false
            }.getOrDefault(false)
        }
    }
}
