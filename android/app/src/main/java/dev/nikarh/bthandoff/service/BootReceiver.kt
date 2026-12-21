package dev.nikarh.bthandoff.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the service after a reboot or an update of the app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(
        ctx: Context,
        intent: Intent,
    ) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            HandoffService.start(ctx)
        }
    }
}
