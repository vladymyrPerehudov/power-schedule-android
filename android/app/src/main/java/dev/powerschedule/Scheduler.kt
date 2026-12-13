package dev.powerschedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.ZonedDateTime

/** Schedules the next automatic check with the system alarm clock. */
object Scheduler {
    private const val REQUEST_CODE = 42

    private fun pendingIntent(context: Context, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, PollReceiver::class.java),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

    /** True when an alarm for the next check is already registered. */
    fun isScheduled(context: Context): Boolean =
        pendingIntent(context.applicationContext, PendingIntent.FLAG_NO_CREATE) != null

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(AlarmManager::class.java)!!.canScheduleExactAlarms()

    /**
     * Registers the next check (or cancels it when automatic checks are off), replacing any
     * earlier one. Called after every check, after settings change and after a reboot.
     */
    fun scheduleNext(context: Context) {
        val appContext = context.applicationContext
        val config = Store(appContext).loadConfig()
        val alarmManager = appContext.getSystemService(AlarmManager::class.java)!!
        val intent = pendingIntent(appContext, PendingIntent.FLAG_UPDATE_CURRENT)!!
        if (!config.autoEnabled) {
            alarmManager.cancel(intent)
            return
        }
        val now = ZonedDateTime.now(KYIV)
        val plan = fastPlanFor(Store(appContext).loadState(), now.toLocalDate(), config.reminderMinutes)
        val at = nextCheckAt(now, config.intervalMinutes, config.activeWindow(), plan)
        val triggerAtMillis = at.toInstant().toEpochMilli()
        if (canScheduleExact(appContext)) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, intent)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, intent)
        }
    }
}
