package dev.nikarh.bthandoff.core

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import dev.nikarh.bthandoff.proto.Household
import java.net.Inet4Address
import java.net.InetAddress
import java.security.SecureRandom

/** Settings and what this host remembers: its sender id, the household key, the names of other hosts. */
class Store(
    ctx: Context,
) {
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val namePrefs = ctx.getSharedPreferences("names", Context.MODE_PRIVATE)
    private val usagePrefs = ctx.getSharedPreferences("usage", Context.MODE_PRIVATE)
    private val peerPrefs = ctx.getSharedPreferences("peers", Context.MODE_PRIVATE)

    /** 4 random bytes chosen on first use and kept. */
    val sender: Int
        get() {
            if (!prefs.contains(SENDER)) prefs.edit { putInt(SENDER, SecureRandom().nextInt()) }
            return prefs.getInt(SENDER, 0)
        }

    var name: String
        get() = prefs.getString(NAME, null) ?: Household.fitName(Build.MODEL)
        set(v) = prefs.edit { putString(NAME, Household.fitName(v)) }

    /** The household key as unpadded base64url, or empty when not set. */
    var key: String
        get() = prefs.getString(KEY, "")!!
        set(v) = prefs.edit { putString(KEY, v.trim()) }

    /** The ntfy-compatible relay, or empty when off. */
    var relay: String
        get() = prefs.getString(RELAY, "")!!
        set(v) = prefs.edit { putString(RELAY, v.trim().trimEnd('/')) }

    /** Every frame through the relay too, not only for hosts not heard otherwise lately. */
    var relayAlways: Boolean
        get() = prefs.getBoolean(RELAY_ALWAYS, false)
        set(v) = prefs.edit { putBoolean(RELAY_ALWAYS, v) }

    /** Whether the app may run su for the root helper. Off until the user turns it on. */
    var useRoot: Boolean
        get() = prefs.getBoolean(USE_ROOT, false)
        set(v) = prefs.edit { putBoolean(USE_ROOT, v) }

    /** Whether the service starts by itself after a reboot or an update of the app (service/BootReceiver.kt). On
     * until turned off; otherwise it starts when the app or its picker is opened. */
    var startAtBoot: Boolean
        get() = prefs.getBoolean(START_AT_BOOT, true)
        set(v) = prefs.edit { putBoolean(START_AT_BOOT, v) }

    /** Whether the app asks GitHub once a day for a newer release (service/Updater.kt). Off until turned on. */
    var checkUpdates: Boolean
        get() = prefs.getBoolean(CHECK_UPDATES, false)
        set(v) = prefs.edit { putBoolean(CHECK_UPDATES, v) }

    /** When it last asked, in milliseconds. */
    var updateChecked: Long
        get() = prefs.getLong(UPDATE_CHECKED, 0)
        set(v) = prefs.edit { putLong(UPDATE_CHECKED, v) }

    /** The release a notification already told about: once per release. */
    var updateNotified: String?
        get() = prefs.getString(UPDATE_NOTIFIED, null)
        set(v) = prefs.edit { putString(UPDATE_NOTIFIED, v) }

    /**
     * Debug builds only: simulated Bluetooth devices instead of the phone's (bt/Simulated.kt), with the addresses of
     * those connected at the start, comma-separated. Null when off. Set by demo/ through `run-as`.
     */
    val simulate: String?
        get() = prefs.getString(SIMULATE, null)

    fun household(): Household? = Household.parseKey(key)?.let(::Household)

    fun names(): Map<Int, String> = namePrefs.all.mapNotNull { (k, v) -> k.toLongOrNull(16)?.toInt()?.let { it to v.toString() } }.toMap()

    fun learn(
        sender: Int,
        name: String,
    ) = namePrefs.edit { putString(Household.idHex(sender), name) }

    /** How each device (by address) was used: for the order of the device lists. */
    fun usage(): Map<String, Usage> = usagePrefs.all.mapNotNull { (k, v) -> Usage.parse(v as? String)?.let { k to it } }.toMap()

    /** A device connected to this phone, through the app or not. */
    fun connected(mac: String) {
        val now = System.currentTimeMillis() / 1000
        val u = Usage.parse(usagePrefs.getString(mac.uppercase(), null)) ?: Usage()
        usagePrefs.edit { putString(mac.uppercase(), u.connected(now).format()) }
    }

    /** The IPv4 addresses frames of the household came from in the last 30 days; older ones are forgotten. */
    fun peers(): List<Inet4Address> {
        val now = System.currentTimeMillis() / 1000
        val (keep, old) = peerPrefs.all.entries.partition { now - ((it.value as? Long) ?: 0) < REMEMBER_PEER_S }
        if (old.isNotEmpty()) peerPrefs.edit { old.forEach { remove(it.key) } }
        return keep
            .mapNotNull { runCatching { InetAddress.getByName(it.key) as? Inet4Address }.getOrNull() }
            .filter {
                dev.nikarh.bthandoff.net.Lan
                    .isLocal(it)
            }
    }

    /** A frame of the household came from [ip]. Written at most once an hour per address. */
    fun heard(ip: Inet4Address) {
        val now = System.currentTimeMillis() / 1000
        val key = ip.hostAddress ?: return
        if (now - peerPrefs.getLong(key, 0) <= 3600) return
        peerPrefs.edit {
            putLong(key, now)
            // At most 32: the oldest goes
            val all = peerPrefs.all.filterKeys { it != key }
            if (all.size >= dev.nikarh.bthandoff.net.Lan.MAX_PEERS) all.minByOrNull { (it.value as? Long) ?: 0 }?.let { remove(it.key) }
        }
    }

    private companion object {
        const val REMEMBER_PEER_S = 30L * 24 * 3600
        const val SENDER = "sender"
        const val NAME = "name"
        const val KEY = "key"
        const val RELAY = "relay"
        const val RELAY_ALWAYS = "relay_always"
        const val USE_ROOT = "use_root"
        const val START_AT_BOOT = "start_at_boot"
        const val SIMULATE = "simulate"
        const val CHECK_UPDATES = "check_updates"
        const val UPDATE_CHECKED = "update_checked"
        const val UPDATE_NOTIFIED = "update_notified"
    }
}
