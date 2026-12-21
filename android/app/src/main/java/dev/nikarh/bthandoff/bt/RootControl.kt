package dev.nikarh.bthandoff.bt

import android.content.Context
import android.util.Log
import dev.nikarh.bthandoff.core.Control
import dev.nikarh.bthandoff.core.quietly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.Writer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Everything, through a helper running as root (dev.nikarh.bthandoff.root.Helper, started with su and app_process
 * from this APK): connect and disconnect any device, HID included, and refuse reconnects with connection policies.
 */
class RootControl private constructor(
    private val process: Process,
    private val input: BufferedReader,
    private val output: Writer,
) : Control {
    override val tier = "root"
    override val canInput = true
    override val refusesNatively = true
    private val lock = Mutex()

    override suspend fun connect(mac: String) = call("connect $mac")

    override suspend fun disconnect(mac: String) = call("disconnect $mac")

    override suspend fun refuse(
        mac: String,
        on: Boolean,
    ) {
        call("refuse $mac ${if (on) "on" else "off"}")
    }

    private suspend fun call(cmd: String): Boolean =
        withContext(Dispatchers.IO) {
            lock.withLock {
                runCatching {
                    output.write(cmd + "\n")
                    output.flush()
                    val reply = input.readLine() ?: "eof"
                    Log.i(TAG, "$cmd -> $reply")
                    reply.startsWith("ok")
                }.getOrDefault(false)
            }
        }

    fun close() {
        quietly {
            output.write("quit\n")
            output.flush()
            process.waitFor(2, TimeUnit.SECONDS)
        }
        process.destroy()
    }

    companion object {
        private const val TAG = "BtHandoff"

        /** The root helper, or null when su isn't there, is refused, or the helper doesn't come up in 15 s. */
        suspend fun start(ctx: Context): RootControl? =
            withContext(Dispatchers.IO) {
                val apk = ctx.applicationInfo.sourceDir
                val state = ctx.filesDir.resolve("root-refused").absolutePath
                val cmd = "CLASSPATH=$apk exec app_process /system/bin dev.nikarh.bthandoff.root.Helper $state"
                val p = runCatching { ProcessBuilder("su", "-c", cmd).start() }.getOrNull() ?: return@withContext null
                val input = p.inputStream.bufferedReader()
                // readLine blocks and can't be cancelled: wait for it on its own thread.
                val pool = Executors.newSingleThreadExecutor()
                val ready = runCatching { pool.submit<String?> { input.readLine() }.get(15, TimeUnit.SECONDS) }.getOrNull()
                pool.shutdown()
                if (ready != "ready") {
                    Log.i(TAG, "root helper not available: $ready")
                    p.destroy()
                    return@withContext null
                }
                RootControl(p, input, p.outputStream.writer())
            }
    }
}
