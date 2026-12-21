package dev.nikarh.bthandoff.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import dev.nikarh.bthandoff.R
import dev.nikarh.bthandoff.bt.OrdinaryControl
import dev.nikarh.bthandoff.bt.Registry
import dev.nikarh.bthandoff.bt.RootControl
import dev.nikarh.bthandoff.bt.Simulated
import dev.nikarh.bthandoff.core.Agent
import dev.nikarh.bthandoff.core.LocalDevice
import dev.nikarh.bthandoff.core.Route
import dev.nikarh.bthandoff.core.Store
import dev.nikarh.bthandoff.core.quietly
import dev.nikarh.bthandoff.net.Ble
import dev.nikarh.bthandoff.net.Lan
import dev.nikarh.bthandoff.net.Relay
import dev.nikarh.bthandoff.proto.Frame
import dev.nikarh.bthandoff.proto.Type
import dev.nikarh.bthandoff.ui.PickerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Runs the agent: the transports, the Bluetooth registry and control, and the notifications. A foreground service of
 * type connectedDevice, started at boot and from the app.
 */
class HandoffService : Service() {
    private var scope: CoroutineScope? = null
    private val updates = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var registry: Registry? = null
    private var root: RootControl? = null
    private var ble: Ble? = null
    private var lan: Lan? = null
    private var relay: Relay? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channels(this)
        startForeground(SERVICE_NOTIFICATION, serviceNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        updates.launch { checkForUpdates() }
    }

    /** Once a day while the setting is on; not in the recordings of demo/, whose devices are simulated. */
    private suspend fun checkForUpdates() {
        val store = Store(this)
        while (true) {
            val now = System.currentTimeMillis()
            if (store.checkUpdates && store.simulate == null && now - store.updateChecked >= Updater.CHECK_EVERY_MS) {
                if (Updater.check(this)) store.updateChecked = now
            }
            delay(UPDATE_TICK_MS)
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_RESTART || scope == null) {
            teardown()
            setup()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        updates.cancel()
        teardown()
        super.onDestroy()
    }

    private fun setup() {
        // Restarted by the system after the permissions were taken away: nothing works without them.
        if (!permitted(this)) {
            status.value = Status(running = false, tier = "", note = getString(R.string.status_no_permission))
            stopSelf()
            return
        }
        val store = Store(this)
        val household = store.household()
        if (household == null) {
            status.value = Status(running = false, tier = "", note = getString(R.string.status_no_key))
            return
        }
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        var agent: Agent? = null
        var devices: () -> List<LocalDevice> = { emptyList() }
        val reg =
            Registry(
                this,
                onConnection = { mac, on ->
                    // For the order of the device lists: whatever connected it, the app or not.
                    if (on) store.connected(mac)
                    agent?.onConnection(mac, on)
                },
                onDevicesChanged = { agent?.setDevices(devices()) },
                onAdapter = { on ->
                    if (on) ble?.start() else ble?.stop()
                    status.value = status.value.copy(bluetooth = on)
                },
            )
        registry = reg
        // Debug builds can simulate the devices, for the recordings in demo/ (bt/Simulated.kt)
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val sim =
            store.simulate.takeIf { debuggable }?.let { connected ->
                Simulated(connected.split(',').filter { it.isNotBlank() }.toSet()) { mac, on ->
                    if (on) store.connected(mac)
                    agent?.onConnection(mac, on)
                }
            }
        devices = sim?.let { it::devices } ?: reg::devices
        val deliver: (ByteArray) -> Unit = { b -> s.launch { agent?.receive(b) } }
        val bleT = reg.adapter?.let { Ble(it, deliver) }
        ble = bleT
        val lanT =
            Lan(this, { b, from ->
                s.launch {
                    // A new frame of the household from another host: its address is sent to directly from now on.
                    agent?.receive(b) {
                        if (Lan.isLocal(from)) {
                            lan?.heard(from)
                            store.heard(from)
                        }
                    }
                }
            }, known = store.peers())
        lan = lanT
        val relayT =
            store.relay.takeIf { it.isNotEmpty() }?.let {
                Relay(it, household) { b -> s.launch { agent?.receive(b, viaRelay = true) } }
            }
        relay = relayT
        s.launch {
            // su only when the user turned root on: it may show a Superuser prompt.
            val r = if (store.useRoot && sim == null) RootControl.start(this@HandoffService) else null
            root = r
            val control = sim ?: r ?: OrdinaryControl(reg)
            val a =
                Agent(
                    household,
                    store.sender,
                    store.name,
                    control,
                    s,
                    now = { System.currentTimeMillis() / 1000 },
                    transmit = { f, route -> send(household.encode(f), f, route) },
                    moved = { d, to -> movedNotification(d, to) },
                    names = store.names(),
                    nameLearned = store::learn,
                    log = { Log.d(TAG, it) },
                    relay = relayT != null,
                    relayAlways = store.relayAlways,
                )
            agent = a
            agent0.value = a
            a.setDevices(devices())
            reg.start()
            bleT?.start()
            runCatching { lanT.start() }.onFailure { Log.w(TAG, "LAN: $it") }
            relayT?.start()
            watchNetworks()
            a.start()
            sim?.initiallyConnected?.forEach { a.onConnection(it, true) }
            status.value = Status(running = true, tier = control.tier, bluetooth = reg.enabled, note = "")
        }
    }

    private fun send(
        bytes: ByteArray,
        f: Frame,
        route: Route,
    ) {
        // HELLO doesn't fit a BLE advertisement: its NAME parts go there instead, and only there.
        if (f.type != Type.NAME && route != Route.LOCAL) relay?.send(bytes)
        if (route == Route.RELAY) return
        if (f.type != Type.NAME) lan?.send(bytes)
        if (f.type != Type.HELLO) ble?.send(bytes)
    }

    private fun watchNetworks() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = changed()

                override fun onLost(network: Network) = changed()

                private fun changed() {
                    scope?.launch {
                        lan?.rejoin()
                        relay?.reconnect()
                    }
                }
            }
        cm.registerDefaultNetworkCallback(cb)
        netCallback = cb
    }

    private fun teardown() {
        agent0.value = null
        netCallback?.let { cb -> quietly { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        netCallback = null
        ble?.stop()
        lan?.stop()
        relay?.stop()
        registry?.stop()
        root?.close()
        ble = null
        lan = null
        relay = null
        registry = null
        root = null
        scope?.cancel()
        scope = null
    }

    private fun serviceNotification(): Notification {
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, PickerActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        return Notification
            .Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_bluetooth)
            .setContentTitle(getString(R.string.service_title))
            .setContentText(getString(R.string.service_text))
            .setContentIntent(open)
            .setOngoing(true)
            // A group of its own: Android would bundle it with the moves, and a tap on the bundle opens the app, not the picker
            .setGroup(CHANNEL_SERVICE)
            .build()
    }

    private fun movedNotification(
        d: LocalDevice,
        to: String,
    ) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val n =
            Notification
                .Builder(this, CHANNEL_MOVES)
                .setSmallIcon(R.drawable.ic_bluetooth)
                .setContentTitle(getString(R.string.moved, d.name, to))
                .setAutoCancel(true)
                .setTimeoutAfter(MOVED_TIMEOUT_MS)
                .setGroup(CHANNEL_MOVES)
                .build()
        nm.notify(d.mac.hashCode(), n)
    }

    data class Status(
        val running: Boolean,
        val tier: String,
        val bluetooth: Boolean = false,
        val note: String,
    )

    companion object {
        private const val TAG = "BtHandoff"
        private const val ACTION_RESTART = "dev.nikarh.bthandoff.RESTART"
        private const val CHANNEL_SERVICE = "service"
        private const val CHANNEL_MOVES = "moves"
        const val CHANNEL_UPDATES = "updates"
        private const val SERVICE_NOTIFICATION = 1
        private const val MOVED_TIMEOUT_MS = 30_000L
        private const val UPDATE_TICK_MS = 3_600_000L

        private val agent0 = MutableStateFlow<Agent?>(null)

        /** The running agent, null while the service isn't set up (no key, no permissions, starting). */
        val agent: StateFlow<Agent?> = agent0.asStateFlow()

        val status = MutableStateFlow(Status(running = false, tier = "", note = ""))

        val PERMISSIONS =
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            )

        fun permitted(ctx: Context) = PERMISSIONS.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

        /** Starts the service, or restarts it with the settings as they are now. */
        fun start(
            ctx: Context,
            restart: Boolean = false,
        ) {
            if (!permitted(ctx)) return
            val i = Intent(ctx, HandoffService::class.java)
            if (restart) i.action = ACTION_RESTART
            ctx.startForegroundService(i)
        }

        fun channels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SERVICE, ctx.getString(R.string.channel_service), NotificationManager.IMPORTANCE_MIN),
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_MOVES, ctx.getString(R.string.channel_moves), NotificationManager.IMPORTANCE_DEFAULT),
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_UPDATES, ctx.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
    }
}
