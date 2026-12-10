package dev.powerschedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import java.time.ZonedDateTime

/** Runs one automatic check when the alarm fires, then schedules the next one. */
class PollReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        // Schedule first so that the chain survives even if the check below crashes.
        Scheduler.scheduleNext(appContext)

        val config = Store(appContext).loadConfig()
        val window = config.activeWindow()
        val insideWindow = window == null || window.contains(minuteOfDay(ZonedDateTime.now(KYIV)))
        if (!config.autoEnabled || !insideWindow) return

        val pending = goAsync()
        val wakeLock = appContext.getSystemService(PowerManager::class.java)!!
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "powerschedule:poll")
        wakeLock.acquire(60_000L)
        Thread {
            try {
                Fetcher.run(appContext, manual = false)
            } catch (e: Exception) {
                Log.e(TAG, "Background check crashed", e)
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
                pending.finish()
            }
        }.start()
    }

    private companion object {
        const val TAG = "PollReceiver"
    }
}
