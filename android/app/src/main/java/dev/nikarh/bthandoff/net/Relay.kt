package dev.nikarh.bthandoff.net

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.Executors

/**
 * Frames through an ntfy-compatible relay (docs/protocol.md "Transports"): POST to send, a streaming GET of
 * `/json` to receive, reconnecting with a growing pause (1 s up to a minute) when it drops.
 */
class Relay(
    private val base: String,
    private val topic: String,
    private val onFrame: (ByteArray) -> Unit,
) {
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
        val text = Base64.getUrlEncoder().withoutPadding().encodeToString(frame)
        if (sender.isShutdown) return
        sender.execute {
            runCatching {
                val c = URL("$base/$topic").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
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
                        runCatching { Base64.getUrlDecoder().decode(o.optString("message").trim()) }.getOrNull()?.let(onFrame)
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
