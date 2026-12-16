package dev.powerschedule

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import java.time.ZonedDateTime

/** Posts the push notifications of the background checks. */
object Notifier {
    private const val CHANNEL_SCHEDULE = "schedule_changes"
    private const val CHANNEL_PROBLEMS = "monitor_problems"
    private const val CHANNEL_REMINDERS = "outage_reminders"
    private const val REMINDER_COLOR = "#D32F2F"
    private const val ID_FAILURE = 1

    private fun manager(context: Context): NotificationManager =
        context.getSystemService(NotificationManager::class.java)!!

    fun ensureChannels(context: Context) {
        val manager = manager(context)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SCHEDULE, "Schedule changes", NotificationManager.IMPORTANCE_HIGH),
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDERS, "Outage reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 500, 250, 500, 250, 500)
                enableLights(true)
                lightColor = Color.parseColor(REMINDER_COLOR)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_PROBLEMS, "Monitor problems", NotificationManager.IMPORTANCE_LOW),
        )
    }

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** False when the person has not allowed full-screen alerts (Android 14 and later). */
    fun canUseFullScreen(context: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || manager(context).canUseFullScreenIntent()

    private fun reminderScreenIntent(context: Context, key: String, start: Int, end: Int, startAtMillis: Long): PendingIntent =
        PendingIntent.getActivity(
            context,
            key.hashCode(),
            Intent(context, ReminderActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(ReminderActivity.EXTRA_KEY, key)
                .putExtra(ReminderActivity.EXTRA_START, start)
                .putExtra(ReminderActivity.EXTRA_END, end)
                .putExtra(ReminderActivity.EXTRA_START_AT, startAtMillis),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )!!

    private fun openAppIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )!!

    /** One notification per changed day; a newer change of the same day replaces the old one. */
    fun notifyChanges(context: Context, changes: List<Change>) {
        ensureChannels(context)
        val manager = manager(context)
        val now = ZonedDateTime.now(KYIV)
        val today = now.toLocalDate().toString()
        for (change in changes) {
            val title = (if (change.kind == "New") "New schedule: " else "Schedule updated: ") +
                dayLabel(change.day)
            val published = formatTimestamp(change.published)
            // Blocks of today that are already over are left out; other days are shown whole.
            val nowMinute = if (change.day == today) minuteOfDay(now) else null
            val body = formatSchedule(change.schedule, nowMinute) +
                (if (published.isEmpty()) "" else "\nPublished: $published")
            val outages = buildBlocks(change.schedule).filter { it.kind == Kind.OFF }
            val nextOutage = outages.firstOrNull { !isPast(it, nowMinute) }
            val summary = when {
                nextOutage != null -> formatBlock(nextOutage)
                outages.isNotEmpty() -> "No more outages today"
                else -> formatSchedule(change.schedule).lines().first()
            }
            val notification = Notification.Builder(context, CHANNEL_SCHEDULE)
                .setSmallIcon(R.drawable.ic_stat_power)
                .setContentTitle(title)
                .setContentText(summary)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setContentIntent(openAppIntent(context))
                .setAutoCancel(true)
                .build()
            manager.notify(notificationId(change.day), notification)
        }
    }

    /**
     * One reminder per outage. It shows a live countdown to the start [startAtMillis], also on
     * the lock screen, and stays until the person dismisses it (swipe or tap) or the outage
     * starts, when it removes itself. Where allowed, it also opens [ReminderActivity] over the
     * lock screen.
     */
    fun notifyOutageSoon(context: Context, key: String, start: Int, end: Int, startAtMillis: Long) {
        ensureChannels(context)
        val red = Color.parseColor(REMINDER_COLOR)
        val title = redText("\u26A1 Power outage at ${formatMinutes(start)}", red, bold = true)
        val range = redText("${formatMinutes(start)}-${formatMinutes(end)}", red, bold = false)
        val untilStart = startAtMillis - System.currentTimeMillis()
        val builder = Notification.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_power)
            .setColor(red)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentTitle(title)
            .setContentText(range)
            .setWhen(startAtMillis)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openAppIntent(context))
            .setFullScreenIntent(reminderScreenIntent(context, key, start, end, startAtMillis), true)
            .setAutoCancel(true)
        if (untilStart > 0) builder.setTimeoutAfter(untilStart)
        manager(context).notify(key.hashCode(), builder.build())
    }

    /** Removes the reminder of an outage that is no longer in the schedule. */
    fun cancelReminder(context: Context, key: String) {
        manager(context).cancel(key.hashCode())
    }

    private fun redText(text: String, color: Int, bold: Boolean): SpannableString =
        SpannableString(text).apply {
            setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    fun notifyFailure(context: Context, message: String) {
        ensureChannels(context)
        val notification = Notification.Builder(context, CHANNEL_PROBLEMS)
            .setSmallIcon(R.drawable.ic_stat_power)
            .setContentTitle("Power schedule checks are failing")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .build()
        manager(context).notify(ID_FAILURE, notification)
    }

    fun clearFailure(context: Context) {
        manager(context).cancel(ID_FAILURE)
    }

    /** "2026-12-10" -> 20261210, so each day keeps its own notification slot. */
    private fun notificationId(day: String): Int =
        day.replace("-", "").toIntOrNull() ?: day.hashCode()
}
