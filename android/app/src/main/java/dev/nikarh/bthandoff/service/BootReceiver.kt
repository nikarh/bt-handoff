package dev.nikarh.bthandoff.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.nikarh.bthandoff.core.Store

/** Starts the service after a reboot or an update of the app, unless Settings → Start by itself is off. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(
        ctx: Context,
        intent: Intent,
    ) {
        val action = intent.action
        if ((action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) && Store(ctx).startAtBoot) {
            HandoffService.start(ctx)
        }
    }
}
