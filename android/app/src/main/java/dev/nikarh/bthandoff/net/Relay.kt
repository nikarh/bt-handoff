package dev.nikarh.bthandoff.net

import android.util.Log
import dev.nikarh.bthandoff.proto.Household
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Frames through an ntfy-compatible relay (docs/protocol.md "Transports"), encrypted with the household's relay key:
 * POST to send (neither kept nor passed to Firebase), a streaming GET of `/json` to receive, reconnecting with a
 * growing pause (1 s up to a minute) when it drops. Messages that don't decrypt are dropped.
 */
class Relay(
    private val base: String,
    private val household: Household,
    private val onFrame: (ByteArray) -> Unit,
) {
    private val topic = household.topic
    private val sender = Executors.newSingleThreadExecutor()

    @Volatile private var running = false

    @Volatile private var connection: HttpURLConnection? = null
    private var thread: Thread? = null

    fun start() {
        running = true
        thread =
            Thread({ receiveLoop() }, "bt-handoff-relay").apply {
                isDaemon = true
                start()
            }
    }

    fun stop() {
        running = false
        connection?.disconnect()
        thread?.interrupt()
        sender.shutdown()
    }

    /** Wakes a reconnect at once, after the networks changed. */
    fun reconnect() {
        connection?.disconnect()
    }

    fun send(frame: ByteArray) {
        val text = household.sealRelay(frame)
        if (sender.isShutdown) return
        sender.execute {
            runCatching {
                val c = URL("$base/$topic").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Cache", "no")
                c.setRequestProperty("Firebase", "no")
                c.connectTimeout = 10_000
                c.readTimeout = 10_000
                c.outputStream.use { it.write(text.toByteArray()) }
                val code = c.responseCode
                c.disconnect()
                if (code !in 200..299) Log.w(TAG, "relay send: HTTP $code")
            }.onFailure { Log.w(TAG, "relay send: $it") }
        }
    }

    private fun receiveLoop() {
        var pause = 1_000L
        while (running) {
            try {
                val c = URL("$base/$topic/json").openConnection() as HttpURLConnection
                connection = c
                c.connectTimeout = 15_000
                // ntfy sends a keepalive every 45 s.
                c.readTimeout = 120_000
                c.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        pause = 1_000L
                        val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                        if (o.optString("event") != "message") continue
                        household.openRelay(o.optString("message"))?.let(onFrame)
                    }
                }
            } catch (e: Exception) {
                if (running) Log.w(TAG, "relay: $e")
            }
            if (!running) break
            try {
                Thread.sleep(pause)
            } catch (_: InterruptedException) {
                break
            }
            pause = (pause * 2).coerceAtMost(60_000L)
        }
    }

    private companion object {
        const val TAG = "BtHandoff"
    }
}
