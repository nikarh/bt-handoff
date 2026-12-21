@file:SuppressLint("MissingPermission", "DiscouragedPrivateApi", "PrivateApi", "SoonBlockedPrivateApi", "BlockedPrivateApi")

package dev.nikarh.bthandoff.root

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.os.Process
import dev.nikarh.bthandoff.core.quietly
import java.io.File
import kotlin.system.exitProcess

/**
 * Runs as root (or the shell user), started by the app through su and app_process:
 * `CLASSPATH=<apk> app_process /system/bin dev.nikarh.bthandoff.root.Helper <state file>`.
 *
 * Reads one command per line on stdin and answers one line on stdout:
 * - `connect MAC`, `disconnect MAC`: every profile of the device (BluetoothDevice.connect/disconnect)
 * - `refuse MAC on|off`: set the connection policy of each of its allowed profiles to forbidden, or back
 * - `quit`
 *
 * Profiles it forbade are written to the state file, so they are allowed again when the helper starts next, after a
 * crash or a reboot; and when stdin closes (the app died) or on quit.
 */
object Helper {
    private const val ALLOWED = 100
    private const val FORBIDDEN = 0
    private val PROFILES = intArrayOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP, 4, 22)

    private lateinit var adapter: BluetoothAdapter
    private lateinit var state: File
    private val proxies = HashMap<Int, BluetoothProfile>()

    /** MAC to the profiles it forbade. */
    private val refused = HashMap<String, MutableSet<Int>>()

    @JvmStatic
    fun main(args: Array<String>) {
        state = File(args.getOrElse(0) { "/data/local/tmp/bthandoff-refused" })
        // An app_process process has no main looper; ActivityThread and the profile proxies need one.
        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        val ctx = ShellContext(systemContext())
        adapter = createAdapter(ctx)
        val handler = Handler(Looper.getMainLooper())
        var pending = PROFILES.size
        val ready = {
            restoreAll()
            reply("ready")
            Thread {
                val input = System.`in`.bufferedReader()
                while (true) {
                    val line = input.readLine() ?: break
                    handler.post { command(line.trim()) }
                }
                handler.post { quit() }
            }.start()
        }
        var started = false
        val start = {
            if (!started) {
                started = true
                ready()
            }
        }
        val listener =
            object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(
                    profile: Int,
                    proxy: BluetoothProfile,
                ) {
                    proxies[profile] = proxy
                    if (--pending == 0) start()
                }

                override fun onServiceDisconnected(profile: Int) {
                    proxies.remove(profile)
                }
            }
        for (p in PROFILES) if (!runCatching { adapter.getProfileProxy(ctx, listener, p) }.getOrDefault(false)) pending--
        if (pending <= 0) start() else handler.postDelayed(start, 2000)
        Looper.loop()
    }

    private fun command(line: String) {
        val a = line.split(' ')
        try {
            when (a[0]) {
                "connect" -> status(call(device(a[1]), "connect"))
                "disconnect" -> status(call(device(a[1]), "disconnect"))
                "refuse" -> refuse(a[1].uppercase(), a[2] == "on")
                "quit" -> quit()
                else -> reply("err unknown command")
            }
        } catch (e: Throwable) {
            reply("err ${e.javaClass.simpleName}: ${e.message?.lineSequence()?.firstOrNull()}")
        }
    }

    private fun status(r: Any?) = reply(if (r == 0 || r == true) "ok" else "err $r")

    private fun refuse(
        mac: String,
        on: Boolean,
    ) {
        val d = device(mac)
        if (on) {
            val set = refused.getOrPut(mac) { mutableSetOf() }
            for ((p, proxy) in proxies) {
                if (call(proxy, "getConnectionPolicy", d) == ALLOWED && call(proxy, "setConnectionPolicy", d, FORBIDDEN) == true) {
                    set += p
                }
            }
            save()
            reply("ok ${set.size}")
        } else {
            val n = allow(mac)
            save()
            reply("ok $n")
        }
    }

    private fun allow(mac: String): Int {
        val set = refused.remove(mac) ?: return 0
        val d = device(mac)
        for (p in set) proxies[p]?.let { call(it, "setConnectionPolicy", d, ALLOWED) }
        return set.size
    }

    private fun restoreAll() {
        if (state.exists()) {
            for (line in state.readLines()) {
                val parts = line.split(' ')
                if (parts.size >= 2) refused.getOrPut(parts[0]) { mutableSetOf() } += parts.drop(1).mapNotNull { it.toIntOrNull() }
            }
        }
        for (mac in refused.keys.toList()) allow(mac)
        save()
    }

    private fun save() {
        quietly {
            if (refused.isEmpty()) {
                state.delete()
            } else {
                state.writeText(refused.entries.joinToString("") { (mac, ps) -> "$mac ${ps.joinToString(" ")}\n" })
            }
        }
    }

    private fun quit() {
        for (mac in refused.keys.toList()) allow(mac)
        save()
        System.out.flush()
        exitProcess(0)
    }

    private fun reply(s: String) {
        println(s)
        System.out.flush()
    }

    private fun device(mac: String): BluetoothDevice = adapter.getRemoteDevice(mac.uppercase())

    /** Calls a public or hidden method by name and argument count. */
    private fun call(
        target: Any,
        name: String,
        vararg args: Any,
    ): Any? {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            val m = c.declaredMethods.firstOrNull { it.name == name && it.parameterTypes.size == args.size }
            if (m != null) {
                m.isAccessible = true
                return m.invoke(target, *args)
            }
            c = c.superclass
        }
        throw NoSuchMethodException(name)
    }

    private fun systemContext(): Context {
        val at = Class.forName("android.app.ActivityThread")
        // Registers the service managers of the mainline modules (Bluetooth among them), as an app process does.
        at.getDeclaredMethod("initializeMainlineModules").invoke(null)
        val ctor = at.getDeclaredConstructor().apply { isAccessible = true }
        val thread = ctor.newInstance()
        at.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
        at.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(thread, true)
        return at.getDeclaredMethod("getSystemContext").invoke(thread) as Context
    }

    private fun createAdapter(ctx: Context): BluetoothAdapter {
        val ctor = BluetoothManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
        ctor.newInstance(ctx).adapter?.let { return it }
        val create = BluetoothAdapter::class.java.getDeclaredMethod("createAdapter", AttributionSource::class.java)
        create.isAccessible = true
        return create.invoke(null, ctx.attributionSource) as BluetoothAdapter
    }

    /** A context that names the caller as itself (root or shell) to the Bluetooth service. */
    private class ShellContext(
        base: Context,
    ) : ContextWrapper(base) {
        private val pkg = if (Process.myUid() == 0) "root" else "com.android.shell"

        override fun getPackageName() = pkg

        override fun getOpPackageName() = pkg

        override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(Process.myUid()).setPackageName(pkg).build()

        override fun getApplicationContext(): Context = this
    }
}
