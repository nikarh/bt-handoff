package dev.nikarh.bthandoff.core

/**
 * Runs [block] for what it does, whatever it throws: for letting go of what may be gone already (a receiver, a scan, a
 * socket's group, a process that quit), where a failure leaves nothing to do.
 */
inline fun quietly(block: () -> Unit) {
    val _ = runCatching(block)
}
