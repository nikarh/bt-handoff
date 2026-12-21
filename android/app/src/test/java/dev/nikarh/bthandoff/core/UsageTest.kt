package dev.nikarh.bthandoff.core

import org.junit.Assert.assertEquals
import org.junit.Test

class UsageTest {
    private fun d(
        mac: String,
        name: String,
        where: Where = Where.Free,
    ) = DeviceState(LocalDevice(mac, name, Kind.AUDIO), where, moving = false)

    private val usage =
        mapOf(
            "00:00:00:00:00:02" to Usage(200, 1),
            "00:00:00:00:00:03" to Usage(300, 9),
        )

    @Test
    fun connectedFirstThenRecentThenByName() {
        val devices =
            listOf(
                d("00:00:00:00:00:01", "b never"),
                d("00:00:00:00:00:02", "older"),
                d("00:00:00:00:00:03", "recent"),
                d("00:00:00:00:00:04", "a never"),
                d("00:00:00:00:00:05", "here", Where.Here),
                d("00:00:00:00:00:06", "elsewhere", Where.On(null)),
            )
        assertEquals(
            listOf("here", "recent", "older", "a never", "b never", "elsewhere"),
            devices.sortedWith(usageOrder(usage)).map { it.device.name },
        )
    }

    @Test
    fun theShownOrderStays() {
        val order = listOf("00:00:00:00:00:03", "00:00:00:00:00:02", "00:00:00:00:00:09")
        val now =
            listOf(
                d("00:00:00:00:00:02", "older", Where.Here),
                d("00:00:00:00:00:03", "recent"),
                d("00:00:00:00:00:04", "new"),
            )
        assertEquals(listOf("recent", "older", "new"), keepOrder(order, now, usageOrder(usage)).map { it.device.name })
    }

    @Test
    fun usageRoundTrips() {
        val u = Usage().connected(100).connected(50)
        assertEquals(Usage(100, 2), u)
        assertEquals(u, Usage.parse(u.format()))
        assertEquals(null, Usage.parse("x"))
    }
}
