package dev.nikarh.bthandoff.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import dev.nikarh.bthandoff.core.DeviceState
import dev.nikarh.bthandoff.core.Kind
import dev.nikarh.bthandoff.core.LocalDevice
import dev.nikarh.bthandoff.core.Usage
import dev.nikarh.bthandoff.core.Where
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Made-up devices for screenshots on an emulator, which has none: debug builds only, started with
 * `adb shell am start -n dev.nikarh.bthandoff/.ui.MainActivity --es dev.nikarh.bthandoff.DEMO app` (or `root`,
 * `empty`, `off`); `--ez dev.nikarh.bthandoff.PICKER true` opens the picker over it. "Move here" moves a demo
 * device after a second and a half.
 */
object Demo {
    private const val EXTRA = "dev.nikarh.bthandoff.DEMO"
    private const val PICKER = "dev.nikarh.bthandoff.PICKER"
    private const val LAPTOP = "gravity-laptop"
    private const val MOVE_MS = 1_500L

    val listing = MutableStateFlow<Listing?>(null)

    /** Made-up usage, for the order of the demo devices. */
    var usage: Map<String, Usage>? = null
        private set

    private val scope = MainScope()

    private fun dev(
        mac: String,
        name: String,
        kind: Kind,
        where: Where,
    ) = DeviceState(
        LocalDevice(mac, name, kind, if (kind == Kind.INPUT) "ic_bt_misc_hid" else "ic_bt_headphones_a2dp"),
        where,
        moving = false,
    )

    fun handle(
        ctx: Context,
        intent: Intent?,
    ) {
        if (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        if (intent?.getBooleanExtra(PICKER, false) == true) ctx.startActivity(Intent(ctx, PickerActivity::class.java))
        val mode = intent?.getStringExtra(EXTRA) ?: return
        val devices =
            listOf(
                dev("00:00:00:00:00:01", "WH-1000XM4", Kind.AUDIO, Where.On(LAPTOP)),
                dev("00:00:00:00:00:02", "JBL Flip 6", Kind.AUDIO, Where.Here),
                dev("00:00:00:00:00:03", "Pixel Buds Pro", Kind.AUDIO, Where.Free),
                dev("00:00:00:00:00:04", "Xbox Wireless Controller", Kind.INPUT, Where.On(LAPTOP)),
                dev("00:00:00:00:00:05", "MX Keys", Kind.INPUT, Where.Free),
                dev("00:00:00:00:00:06", "Sony SRS-XB13 with a name too long to fit the row", Kind.AUDIO, Where.Free),
                dev("00:00:00:00:00:07", "Car kit", Kind.AUDIO, Where.Free),
            )
        usage =
            mapOf(
                "00:00:00:00:00:01" to Usage(1_700_000_300, 40),
                "00:00:00:00:00:03" to Usage(1_700_000_100, 3),
                "00:00:00:00:00:04" to Usage(1_700_000_200, 9),
                "00:00:00:00:00:06" to Usage(1_600_000_000, 1),
            )
        listing.value =
            when (mode) {
                "app" -> Listing(true, devices, "app", bluetooth = true, note = "", demo = true)
                "root" -> Listing(true, devices, "root", bluetooth = true, note = "", demo = true)
                "empty" -> Listing(true, devices.filter { it.device.kind == Kind.INPUT }, "app", bluetooth = true, note = "", demo = true)
                else -> null
            }
        if (listing.value == null) usage = null
    }

    /** True when the demo took it. */
    fun move(mac: String): Boolean {
        val l = listing.value ?: return false
        update(mac) { it.copy(moving = true) }
        scope.launch {
            delay(MOVE_MS)
            listing.value =
                l.copy(
                    devices =
                        listing.value!!.devices.map {
                            if (it.device.mac == mac) it.copy(where = Where.Here, moving = false) else it
                        },
                )
        }
        return true
    }

    private fun update(
        mac: String,
        f: (DeviceState) -> DeviceState,
    ) {
        val l = listing.value ?: return
        listing.value = l.copy(devices = l.devices.map { if (it.device.mac == mac) f(it) else it })
    }
}
