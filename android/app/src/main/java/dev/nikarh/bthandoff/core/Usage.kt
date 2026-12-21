package dev.nikarh.bthandoff.core

/** How the user uses a device: when it last connected to this phone (unix seconds, 0 = never) and how often. */
data class Usage(
    val last: Long = 0,
    val count: Int = 0,
) {
    fun connected(at: Long) = Usage(maxOf(last, at), count + 1)

    fun format() = "$last,$count"

    companion object {
        fun parse(s: String?): Usage? {
            val (last, count) = s?.split(',')?.takeIf { it.size == 2 } ?: return null
            return Usage(last.toLongOrNull() ?: return null, count.toIntOrNull() ?: return null)
        }
    }
}

/**
 * The order of a device list: connected here first, then the most recently connected, then by name; devices never
 * connected go last.
 */
fun usageOrder(usage: Map<String, Usage>): Comparator<DeviceState> =
    compareBy<DeviceState> { it.where != Where.Here }
        .thenByDescending { usage[it.device.mac.uppercase()]?.last ?: 0L }
        .thenBy { it.device.name.lowercase() }
        .thenBy { it.device.mac }

/**
 * Keeps a list in the order it had when it was shown: [order] is that order (addresses), [devices] what there is now.
 * Devices that came since go after, in [comparator] order; devices that went are left out. So nothing moves under the
 * user's finger when a device connects or a name arrives.
 */
fun keepOrder(
    order: List<String>,
    devices: List<DeviceState>,
    comparator: Comparator<DeviceState>,
): List<DeviceState> {
    val byMac = devices.associateBy { it.device.mac }
    val known = order.mapNotNull { byMac[it] }
    val seen = order.toSet()
    return known + devices.filter { it.device.mac !in seen }.sortedWith(comparator)
}
