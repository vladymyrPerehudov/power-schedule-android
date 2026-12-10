package dev.powerschedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Re-registers the automatic check after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Scheduler.scheduleNext(context)
    }
}
