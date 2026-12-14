package com.example.obdalerts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts auto-connect after the phone reboots, if it was switched on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs.auto(context)) {
            try {
                ObdService.start(context)
            } catch (_: Exception) {
                // Android may refuse a background start; the app will start it when opened.
            }
        }
    }
}
