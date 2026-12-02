package com.subaru.teyesobd.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.subaru.teyesobd.data.AppPreferences
import com.subaru.teyesobd.service.TelemetryOverlayService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            val prefs = AppPreferences(context)
            if (prefs.autoStartOnBoot) {
                TelemetryOverlayService.sendAction(
                    context,
                    if (prefs.overlayEnabled) TelemetryOverlayService.ACTION_SHOW_OVERLAY else null
                )
            }
        }
    }
}
