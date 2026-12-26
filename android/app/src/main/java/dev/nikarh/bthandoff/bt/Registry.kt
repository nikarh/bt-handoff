package dev.nikarh.bthandoff.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.nikarh.bthandoff.core.Kind
import dev.nikarh.bthandoff.core.LocalDevice
import dev.nikarh.bthandoff.core.quietly

/**
 * The paired audio and input devices of this phone, and which of them are connected. A device counts as connected
 * when any of its audio or input profiles is.
 */
@SuppressLint("MissingPermission")
class Registry(
    private val ctx: Context,
    private val onConnection: (mac: String, on: Boolean) -> Unit,
    private val onDevicesChanged: () -> Unit,
    private val onAdapter: (on: Boolean) -> Unit,
) {
    val adapter: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private val proxies = HashMap<Int, BluetoothProfile>()
    private val known = HashMap<String, Boolean>()

    val enabled: Boolean get() = adapter?.isEnabled == true

    fun proxy(profile: Int): BluetoothProfile? = proxies[profile]

    private val listener =
        object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(
                profile: Int,
                proxy: BluetoothProfile,
            ) {
                proxies[profile] = proxy
                refreshConnections()
            }

            override fun onServiceDisconnected(profile: Int) {
                proxies.remove(profile)
            }
        }

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                c: Context,
                i: Intent,
            ) {
                when (i.action) {
                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                            BluetoothAdapter.STATE_ON -> {
                                openProxies()
                                onDevicesChanged()
                                onAdapter(true)
                            }

                            BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                                for (mac in known.filterValues { it }.keys) update(mac, false)
                                onAdapter(false)
                            }
                        }
                    }

                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                        onDevicesChanged()
                    }

                    else -> {
                        device(i)?.let { update(it.address, isConnected(it)) }
                    }
                }
            }
        }

    fun start() {
        val f =
            IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
                addAction(HID_CONNECTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
        ContextCompat.registerReceiver(ctx, receiver, f, ContextCompat.RECEIVER_EXPORTED)
        if (enabled) openProxies()
    }

    fun stop() {
        quietly { ctx.unregisterReceiver(receiver) }
        // Closing a proxy calls onServiceDisconnected, which removes it from the map: close a copy.
        val all = proxies.toMap()
        proxies.clear()
        for ((p, proxy) in all) quietly { adapter?.closeProfileProxy(p, proxy) }
    }

    fun devices(): List<LocalDevice> =
        runCatching { adapter?.bondedDevices.orEmpty() }
            .getOrDefault(emptySet())
            .mapNotNull { d -> kind(d)?.let { LocalDevice(d.address, d.alias ?: d.name ?: d.address, it, icon(d)) } }

    fun device(mac: String): BluetoothDevice? = adapter?.getRemoteDevice(mac)

    private fun openProxies() {
        val a = adapter ?: return
        for (p in PROFILES) if (p !in proxies) a.getProfileProxy(ctx, listener, p)
    }

    private fun refreshConnections() {
        for (d in runCatching { adapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())) {
            if (kind(d) != null) update(d.address, isConnected(d))
        }
    }

    private fun isConnected(d: BluetoothDevice): Boolean =
        proxies.values.any { runCatching { it.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED }.getOrDefault(false) }

    private fun update(
        mac: String,
        on: Boolean,
    ) {
        if (known[mac] == on) return
        known[mac] = on
        onConnection(mac, on)
    }

    private fun device(i: Intent): BluetoothDevice? =
        IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

    companion object {
        const val HID_HOST = 4
        const val HID_CONNECTION_STATE_CHANGED = "android.bluetooth.input.profile.action.CONNECTION_STATE_CHANGED"
        val PROFILES = listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP, HID_HOST)
        private val HID_UUIDS = setOf("00001124-0000-1000-8000-00805f9b34fb", "00001812-0000-1000-8000-00805f9b34fb")
        private const val A2DP_SINK = "0000110b-0000-1000-8000-00805f9b34fb"
        private const val ASHA = "0000fdf0-0000-1000-8000-00805f9b34fb"

        /**
         * The framework drawable Settings shows for the device (SettingsLib's BluetoothUtils): headphones for anything
         * that plays music, a headset for calls only, a keyboard, a mouse, other input, a hearing aid.
         */
        fun icon(d: BluetoothDevice): String {
            val cls = runCatching { d.bluetoothClass }.getOrNull()
            val uuids = runCatching { d.uuids.orEmpty().map { it.toString().lowercase() } }.getOrDefault(emptyList())
            return when {
                ASHA in uuids -> {
                    "ic_bt_hearing_aid"
                }

                cls?.majorDeviceClass == BluetoothClass.Device.Major.PERIPHERAL -> {
                    when {
                        cls.deviceClass and 0x40 != 0 -> "ic_lockscreen_ime"
                        cls.deviceClass and 0x80 != 0 -> "ic_bt_pointing_hid"
                        else -> "ic_bt_misc_hid"
                    }
                }

                cls?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO -> {
                    val callsOnly =
                        cls.deviceClass in
                            setOf(BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE, BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET) &&
                            A2DP_SINK !in uuids && uuids.isNotEmpty()
                    if (callsOnly) "ic_bt_headset_hfp" else "ic_bt_headphones_a2dp"
                }

                uuids.any { it in HID_UUIDS } -> {
                    "ic_bt_misc_hid"
                }

                else -> {
                    "ic_settings_bluetooth"
                }
            }
        }

        /** What a device is, or null for one that isn't moved: keyboards stay with the host they pick themselves. */
        fun kind(d: BluetoothDevice): Kind? {
            val cls = runCatching { d.bluetoothClass }.getOrNull()
            val major = cls?.majorDeviceClass
            return when {
                major == BluetoothClass.Device.Major.PERIPHERAL && cls.deviceClass and 0x40 != 0 -> null
                major == BluetoothClass.Device.Major.AUDIO_VIDEO -> Kind.AUDIO
                major == BluetoothClass.Device.Major.PERIPHERAL -> Kind.INPUT
                runCatching { d.uuids.orEmpty().any { it.toString() in HID_UUIDS } }.getOrDefault(false) -> Kind.INPUT
                else -> null
            }
        }
    }
}
