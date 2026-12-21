package dev.nikarh.bthandoff.core

import dev.nikarh.bthandoff.proto.Frame
import dev.nikarh.bthandoff.proto.Household
import dev.nikarh.bthandoff.proto.Inbox
import dev.nikarh.bthandoff.proto.NameAssembler
import dev.nikarh.bthandoff.proto.NameParts
import dev.nikarh.bthandoff.proto.Type
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class Kind { AUDIO, INPUT }

/** A device paired with this host. */
data class LocalDevice(
    val mac: String,
    val name: String,
    val kind: Kind,
    /** The system's own icon for it, by name among the framework's drawables, as Settings shows it. */
    val icon: String = "",
)

sealed interface Where {
    data object Here : Where

    /** On another host: its name, or null until it is known. */
    data class On(
        val host: String?,
    ) : Where

    /** Not connected here, and no other host has said it holds it. */
    data object Free : Where
}

data class DeviceState(
    val device: LocalDevice,
    val where: Where,
    val moving: Boolean,
)

/** What this host can do to its Bluetooth devices; one implementation per tier (ordinary app, root, ...). */
interface Control {
    /** Shown in settings. */
    val tier: String

    /** Whether it can connect and disconnect HID devices (gamepads, keyboards). */
    val canInput: Boolean

    /** Whether [refuse] really stops reconnects; otherwise the agent disconnects the device again when it comes. */
    val refusesNatively: Boolean

    suspend fun connect(mac: String): Boolean

    suspend fun disconnect(mac: String): Boolean

    suspend fun refuse(
        mac: String,
        on: Boolean,
    )
}

/** Where a frame goes. */
enum class Route {
    /** BLE and the local network. */
    LOCAL,

    /** Those and the relay: some host wasn't heard locally lately (docs/protocol.md "Relay"). */
    EVERYWHERE,

    /** The relay only: a claim nobody answered locally. */
    RELAY,
}

/**
 * The behaviour of docs/protocol.md for one host. Every method must be called from [scope], which must run one
 * thing at a time (the main thread, or a dispatcher limited to one thread).
 */
class Agent(
    private val household: Household,
    private val self: Int,
    selfName: String,
    private val control: Control,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val transmit: (Frame, Route) -> Unit,
    private val moved: (device: LocalDevice, to: String) -> Unit,
    names: Map<Int, String>,
    private val nameLearned: (sender: Int, name: String) -> Unit,
    private val log: (String) -> Unit = {},
    /** Whether a relay is set: a claim nobody answers locally goes through it. */
    private val relay: Boolean = false,
    /** Every frame through the relay too, whoever was heard. */
    private val relayAlways: Boolean = false,
) {
    private val inbox = Inbox(self, now)
    private val assembler = NameAssembler(now)
    private var seq = 0
    private var name = Household.fitName(selfName)
    private var devices: Map<Int, LocalDevice> = emptyMap()
    private val connected = MutableStateFlow<Set<String>>(emptySet())
    private val holders = HashMap<Int, Int>()
    private val holderSeen = HashMap<Int, Long>()
    private val waiting = HashMap<Int, CompletableDeferred<Unit>>()
    private val givenAway = HashMap<String, Job>()
    private val moving = HashSet<String>()
    private val names = HashMap(names)
    private val helloSent = HashMap<Int, Long>()

    /** When each host was last heard other than through the relay. */
    private val heardLocally = HashMap<Int, Long>()
    private val state0 = MutableStateFlow<List<DeviceState>>(emptyList())

    val state: StateFlow<List<DeviceState>> = state0.asStateFlow()

    fun start() {
        hello()
        send(frame(Type.WHERE))
        for ((id, d) in devices) if (d.mac in connected.value) send(frame(Type.HELD, id))
    }

    /** This host was renamed: every host hears it at once. */
    fun setName(n: String) {
        name = Household.fitName(n)
        hello()
    }

    fun setDevices(list: List<LocalDevice>) {
        devices = list.associateBy { household.deviceId(it.mac) }
        publish()
    }

    /** Asks every host what it holds; holders that don't answer within 2.5 s are forgotten. */
    fun where() {
        val asked = now()
        send(frame(Type.WHERE))
        scope.launch {
            delay(STALE_AFTER_WHERE_MS)
            val stale = holders.keys.filter { (holderSeen[it] ?: 0) < asked }
            stale.forEach { holders.remove(it) }
            if (stale.isNotEmpty()) publish()
        }
    }

    /** A frame from a transport; [viaRelay] when it came through the relay. */
    fun receive(
        bytes: ByteArray,
        viaRelay: Boolean = false,
        onNew: (() -> Unit)? = null,
    ) {
        val f = household.decode(bytes) ?: return
        // Every copy counts, the first one or not: the host is reachable without the relay.
        if (!viaRelay && f.sender != self) heardLocally[f.sender] = now()
        if (!inbox.accept(f)) return
        // Only a frame first seen now, before it is answered (so the answer goes to its sender directly too): a copy
        // replayed from a forged address must not make this phone send there.
        if (f.sender != self) onNew?.invoke()
        log("in  $f")
        handle(f)
    }

    /** The platform saw a device connect or disconnect (any of its audio or input profiles). */
    fun onConnection(
        mac: String,
        on: Boolean,
    ) {
        val id = household.deviceId(mac)
        if (on) {
            if (mac in givenAway && !control.refusesNatively) {
                scope.launch { control.disconnect(mac) }
                return
            }
            if (mac in connected.value) return
            connected.value += mac
            holders.remove(id)
            if (id in devices) send(frame(Type.HELD, id))
        } else {
            if (mac !in connected.value) return
            connected.value -= mac
            if (mac !in givenAway && id in devices) send(frame(Type.RELEASED, id))
        }
        publish()
    }

    /** Takes a device to this host (docs/protocol.md "Taking"). True when it is connected here. */
    fun take(mac: String): Deferred<Boolean> =
        scope.async {
            if (mac in connected.value) return@async true
            if (!moving.add(mac)) return@async false
            publish()
            try {
                endGiveAway(mac)
                val id = household.deviceId(mac)
                val holder = holders[id]
                val released = CompletableDeferred<Unit>()
                waiting[id] = released
                val relayed = send(frame(Type.CLAIM, id))
                // A holder that may be out of reach of BLE and the network gets the claim through the relay too.
                val limit = if (holder != null) RELEASE_WAIT_MS else RELEASE_WAIT_UNKNOWN_MS
                val answered = withTimeoutOrNull(ESCALATE_MS) { released.await() } != null
                if (!answered) {
                    if (!relayed && relay) {
                        transmit(frame(Type.CLAIM, id), Route.RELAY)
                        withTimeoutOrNull(limit) { released.await() }
                    } else {
                        withTimeoutOrNull(limit - ESCALATE_MS) { released.await() }
                    }
                }
                waiting.remove(id)
                repeat(CONNECT_ATTEMPTS) { attempt ->
                    if (attempt > 0) delay(RETRY_MS)
                    if (control.connect(mac)) {
                        val ok = withTimeoutOrNull(CONNECT_WAIT_MS) { connected.first { mac in it } } != null
                        if (ok) return@async true
                    }
                }
                mac in connected.value
            } finally {
                moving.remove(mac)
                publish()
            }
        }

    private fun handle(f: Frame) {
        if (f.type != Type.HELLO && f.type != Type.NAME && f.sender !in names) helloTo(f.sender)
        when (f.type) {
            Type.HELLO -> {
                learn(f.sender, f.name?.trim() ?: return)
            }

            Type.NAME -> {
                learn(f.sender, assembler.add(f) ?: return)
            }

            Type.CLAIM -> {
                val d = devices[f.device] ?: return
                if (d.mac in connected.value) giveAway(d, f.device, f.sender)
            }

            Type.RELEASED -> {
                if (holders[f.device] == f.sender) holders.remove(f.device)
                waiting[f.device]?.complete(Unit)
                publish()
            }

            Type.WHERE -> {
                for ((id, d) in devices) {
                    if (d.mac in connected.value && (f.device == 0 || f.device == id)) send(frame(Type.HELD, id))
                }
            }

            Type.HELD -> {
                holders[f.device] = f.sender
                holderSeen[f.device] = now()
                devices[f.device]?.let { endGiveAway(it.mac) }
                publish()
            }
        }
    }

    /**
     * A host told its name. It is answered with ours (at most once a minute) whether the name is new or not: a host
     * that started after us, or heard only part of an earlier exchange, learns our name this way.
     */
    private fun learn(
        sender: Int,
        n: String,
    ) {
        if (names[sender] != n) {
            names[sender] = n
            nameLearned(sender, n)
            publish()
        }
        helloTo(sender)
    }

    /** HELLO in reply to [sender], at most once a minute per sender. */
    private fun helloTo(sender: Int) {
        val last = helloSent[sender]
        if (last != null && now() - last < HELLO_INTERVAL) return
        helloSent[sender] = now()
        hello()
    }

    /**
     * HELLO, then the same name as NAME parts with the same time: the transport sends HELLO where it fits (the
     * network, the relay) and the parts over BLE, where it doesn't.
     */
    private fun hello() {
        val hello = frame(Type.HELLO, name = name)
        send(hello)
        for ((device, part) in NameParts.of(name)) send(frame(Type.NAME, device, part = part, time = hello.time))
    }

    private fun giveAway(
        d: LocalDevice,
        id: Int,
        to: Int,
    ) {
        if (d.mac in givenAway) return
        holders[id] = to
        holderSeen[id] = now()
        givenAway[d.mac] =
            scope.launch {
                control.refuse(d.mac, true)
                control.disconnect(d.mac)
                send(frame(Type.RELEASED, id))
                moved(d, nameOf(to))
                delay(REFUSE_WINDOW_MS)
                givenAway.remove(d.mac)
                control.refuse(d.mac, false)
            }
        publish()
    }

    private fun endGiveAway(mac: String) {
        val job = givenAway.remove(mac) ?: return
        job.cancel()
        scope.launch { control.refuse(mac, false) }
    }

    /**
     * The relay is the last resort: needed when some known host (named, or holding a device) wasn't heard over BLE or
     * the network lately, or no host is known yet.
     */
    private fun needsRelay(): Boolean {
        if (relayAlways) return true
        val others = names.keys + holders.values
        val t = now()
        return others.isEmpty() || others.any { t - (heardLocally[it] ?: Long.MIN_VALUE / 2) >= HEARD_LOCALLY_S }
    }

    /** Sends a frame on every transport, the relay only when needed. True when it went through the relay. */
    private fun send(f: Frame): Boolean {
        val everywhere = relay && needsRelay()
        transmit(f, if (everywhere) Route.EVERYWHERE else Route.LOCAL)
        return everywhere
    }

    private fun nameOf(sender: Int) = names[sender] ?: "another device"

    private fun frame(
        type: Type,
        device: Int = 0,
        name: String? = null,
        part: List<Byte> = emptyList(),
        time: Long = now(),
    ): Frame {
        val f = Frame(type, self, time, seq, device, name, part)
        seq = (seq + 1) and 0xff
        log("out $f")
        return f
    }

    private fun publish() {
        state0.value =
            devices
                .map { (id, d) ->
                    val where =
                        when {
                            d.mac in connected.value -> Where.Here
                            holders[id] != null -> Where.On(names[holders[id]!!])
                            else -> Where.Free
                        }
                    DeviceState(d, where, d.mac in moving)
                }.sortedWith(compareBy({ it.device.kind }, { it.device.name.lowercase() }))
    }

    companion object {
        const val RELEASE_WAIT_MS = 3_000L

        /** How long to wait for a RELEASED when no host is known to hold the device: one not heard of may answer. */
        const val RELEASE_WAIT_UNKNOWN_MS = 1_000L

        /** A claim with no RELEASED this soon goes through the relay as well. */
        const val ESCALATE_MS = 700L

        /** A host heard over BLE or the network this recently (seconds) is reachable without the relay. */
        const val HEARD_LOCALLY_S = 600L
        const val CONNECT_ATTEMPTS = 4
        const val RETRY_MS = 2_000L
        const val CONNECT_WAIT_MS = 8_000L
        const val REFUSE_WINDOW_MS = 60_000L
        const val HELLO_INTERVAL = 60L
        const val STALE_AFTER_WHERE_MS = 2_500L
    }
}
