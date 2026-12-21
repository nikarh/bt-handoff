package dev.nikarh.bthandoff.net

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import dev.nikarh.bthandoff.core.quietly
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Frames as UDP datagrams to 239.255.43.17:47417 (docs/protocol.md "Transports"), on every network interface that
 * has IPv4 and multicast, and by unicast to the hosts of the household heard from before ([heard]): multicast doesn't
 * always reach them (a phone's hotspot sends it out on mobile data). Holds a Wi-Fi multicast lock, without which many
 * phones drop multicast while asleep.
 */
class Lan(
    ctx: Context,
    private val onFrame: (ByteArray, Inet4Address) -> Unit,
    known: Collection<Inet4Address> = emptyList(),
) {
    /** Addresses a frame of the household came from: sent to directly as well. */
    private val peers: MutableSet<Inet4Address> = ConcurrentHashMap.newKeySet<Inet4Address>().apply { addAll(known) }

    private val lock =
        ctx.getSystemService(WifiManager::class.java)?.createMulticastLock("bt-handoff")?.apply { setReferenceCounted(false) }
    private val sender = Executors.newSingleThreadExecutor()
    private val group = InetAddress.getByName(GROUP)

    @Volatile private var socket: MulticastSocket? = null

    @Volatile private var interfaces: List<NetworkInterface> = emptyList()
    private var thread: Thread? = null

    fun start() {
        lock?.acquire()
        val s =
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(PORT))
                timeToLive = 1
            }
        socket = s
        rejoin()
        thread =
            Thread({
                val buf = ByteArray(512)
                var second = 0L
                var taken = 0
                while (!s.isClosed) {
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(p)
                        // A flood costs a bounded share of a core (each frame needs an HMAC): the rest is dropped unread
                        val t = System.nanoTime() / 1_000_000_000
                        if (t != second) {
                            second = t
                            taken = 0
                        }
                        if (++taken > RECEIVE_PER_SEC) continue
                        val from = p.address as? Inet4Address
                        if (from != null) onFrame(p.data.copyOfRange(p.offset, p.offset + p.length), from)
                    } catch (e: Exception) {
                        if (!s.isClosed) Log.w(TAG, "LAN receive: $e")
                    }
                }
            }, "bt-handoff-lan").apply {
                isDaemon = true
                start()
            }
    }

    /** Joins the group on the interfaces there are now; called again when the networks change. */
    fun rejoin() {
        val s = socket ?: return
        for (i in interfaces) quietly { s.leaveGroup(InetSocketAddress(group, 0), i) }
        interfaces = usable()
        for (i in interfaces) runCatching { s.joinGroup(InetSocketAddress(group, 0), i) }.onFailure { Log.w(TAG, "join on ${i.name}: $it") }
    }

    /** A frame of the household, from another host, came from [from]: send to it directly from now on. */
    fun heard(from: Inet4Address) {
        if (isLocal(from) && (from in peers || peers.size < MAX_PEERS)) peers += from
    }

    fun send(frame: ByteArray) {
        sender.execute {
            val s = socket ?: return@execute
            for (i in interfaces) {
                runCatching {
                    s.networkInterface = i
                    s.send(DatagramPacket(frame, frame.size, group, PORT))
                }.onFailure { Log.w(TAG, "LAN send on ${i.name}: $it") }
            }
            val mine = interfaces.flatMap { it.inetAddresses.toList() }.toSet()
            for (to in peers) {
                if (to in mine) continue
                runCatching { s.send(DatagramPacket(frame, frame.size, to, PORT)) }
                    .onFailure { Log.d(TAG, "LAN send to ${to.hostAddress}: $it") }
            }
        }
    }

    fun stop() {
        socket?.close()
        socket = null
        lock?.release()
    }

    private fun usable(): List<NetworkInterface> =
        runCatching { NetworkInterface.getNetworkInterfaces().toList() }
            .getOrDefault(emptyList())
            .filter { i ->
                runCatching { i.isUp && !i.isLoopback && i.supportsMulticast() }.getOrDefault(false) &&
                    i.inetAddresses.toList().any { it is Inet4Address }
            }

    companion object {
        private const val TAG = "BtHandoff"
        const val GROUP = "239.255.43.17"
        const val PORT = 47417
        const val RECEIVE_PER_SEC = 200
        const val MAX_PEERS = 32

        /** Private, link-local or CGNAT (Tailscale): never a public address, so no frame makes this phone send to the internet. */
        fun isLocal(ip: Inet4Address): Boolean {
            val b = ip.address
            val a0 = b[0].toInt() and 0xFF
            val a1 = b[1].toInt() and 0xFF
            return ip.isSiteLocalAddress || ip.isLinkLocalAddress || (a0 == 100 && (a1 and 0xC0) == 64)
        }
    }
}
