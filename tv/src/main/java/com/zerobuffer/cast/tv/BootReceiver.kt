package com.zerobuffer.cast.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Starts the receiver when the TV boots or the app is updated, so casting works without opening the app.
 * Some Android versions refuse foreground-service starts from these broadcasts; then the receiver
 * starts the next time the app is opened.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> ReceiverService.start(context)
        }
    }
}
