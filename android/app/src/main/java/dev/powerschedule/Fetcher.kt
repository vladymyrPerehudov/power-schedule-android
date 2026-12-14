package dev.powerschedule

import android.content.Context
import android.util.Log
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** The zone the schedules are published in. "Europe/Kiev" works on every Android version. */
val KYIV: ZoneId = ZoneId.of("Europe/Kiev")

private const val TAG = "Fetcher"

/** Pauses before the 2nd and 3rd try of a background request that failed on the network. */
private val RETRY_DELAYS_MS = listOf(5_000L, 15_000L)

/** No retry starts later than this after the first try, so a check always ends within about a minute. */
private const val RETRY_BUDGET_MS = 45_000L

object Fetcher {
    private val lock = Any()

    /**
     * Fetches the schedules and saves the result. A background run (manual = false)
     * also posts notifications and retries a failed network request; a manual run returns
     * what to tell the user instead.
     */
    fun run(context: Context, manual: Boolean): ManualResult? {
        val appContext = context.applicationContext
        val store = Store(appContext)
        val config = store.loadConfig()
        val today = LocalDate.now(KYIV)

        // The network part runs outside the lock, so a retry pause never blocks a manual fetch.
        val fetched = withRetry(
            delaysMs = if (manual) emptyList() else RETRY_DELAYS_MS,
            budgetMs = RETRY_BUDGET_MS,
            onRetry = { delay, error ->
                Log.w(TAG, "Network error, retrying in ${delay / 1000} s: $error")
            },
        ) {
            parseSchedules(ToeApi.fetch(config, today), config.group)
        }
        return synchronized(lock) { save(appContext, store, config, today, fetched, manual) }
    }

    private fun save(
        appContext: Context,
        store: Store,
        config: AppConfig,
        today: LocalDate,
        fetched: Result<Map<String, DaySchedule>>,
        manual: Boolean,
    ): ManualResult? {
        val state = store.loadState()
        val now = System.currentTimeMillis()
        val applied = fetched.getOrNull()?.let { Refresh.success(state, it, config.group, today, now) }

        var next: AppState
        var manualResult: ManualResult? = null
        var failureMessage: String? = null
        if (applied != null) {
            next = applied.state
            if (manual) manualResult = manualResultForSuccess(applied, config.group, now)
        } else {
            val message = describe(fetched.exceptionOrNull())
            failureMessage = message
            next = Refresh.failure(state, message)
            if (manual) manualResult = manualResultForFailure(message, state.lastSuccessMillis, now, KYIV)
        }
        if (manualResult != null) next = next.copy(manual = manualResult)
        if (!manual) next = next.copy(lastAutoMillis = now, lastAutoError = failureMessage)
        next = dropStaleReminders(appContext, next)
        if (!manual) next = notifyIfNeeded(appContext, config, state, applied, next)
        if (!manual) next = remindIfNeeded(appContext, config, next)

        store.saveState(next)
        return manualResult
    }

    private fun notifyIfNeeded(
        context: Context,
        config: AppConfig,
        previous: AppState,
        applied: Applied?,
        next: AppState,
    ): AppState {
        if (!Notifier.canNotify(context)) return next
        try {
            if (applied != null) {
                // The first load has nothing to compare with, so it stays silent.
                if (applied.changes.isNotEmpty() && !applied.initialLoad) {
                    Notifier.notifyChanges(context, applied.changes)
                }
                if (previous.failureAlertSent) Notifier.clearFailure(context)
            } else if (next.failures >= failureThreshold(config.intervalMinutes) && !next.failureAlertSent) {
                Notifier.notifyFailure(
                    context,
                    "${next.failures} failed checks in a row. Last error: ${next.lastError}",
                )
                return next.copy(failureAlertSent = true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not post a notification", e)
        }
        return next
    }

    /**
     * Removes the reminders of outages that the updated schedule no longer has at that time
     * (moved or cancelled). A moved outage gets a new reminder when its new time comes.
     */
    private fun dropStaleReminders(context: Context, state: AppState): AppState {
        val stale = staleReminderKeys(state, ZonedDateTime.now(KYIV))
        if (stale.isEmpty()) return state
        for (key in stale) {
            try {
                Notifier.cancelReminder(context, key)
            } catch (e: Exception) {
                Log.e(TAG, "Could not remove a reminder", e)
            }
        }
        return state.copy(reminded = state.reminded - stale.toSet())
    }

    /**
     * Announces outages that start within the reminder time. It runs after every background
     * check, also a failed one, because the last saved schedule is still the best knowledge.
     */
    private fun remindIfNeeded(context: Context, config: AppConfig, state: AppState): AppState {
        val now = ZonedDateTime.now(KYIV)
        val todayIso = now.toLocalDate().toString()
        // Keys of past days are no longer needed.
        var reminded = state.reminded.filter { it.substringBefore(' ') >= todayIso }.toSet()
        if (config.reminderMinutes > 0 && Notifier.canNotify(context)) {
            val due = dueReminders(state.copy(reminded = reminded), now, config.reminderMinutes, config.activeWindow())
            for (reminder in due) {
                try {
                    Notifier.notifyOutageSoon(context, reminder.key, reminder.start, reminder.end, reminder.startAtMillis)
                    reminded = reminded + reminder.key
                } catch (e: Exception) {
                    Log.e(TAG, "Could not post a reminder", e)
                }
            }
        }
        return if (reminded == state.reminded) state else state.copy(reminded = reminded)
    }

    private fun describe(error: Throwable?): String = when (error) {
        null -> "Unknown error"
        is ApiException -> error.message ?: "API error"
        else -> "${error.javaClass.simpleName}: ${error.message}"
    }
}
