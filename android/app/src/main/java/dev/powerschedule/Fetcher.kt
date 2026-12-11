package dev.powerschedule

import android.content.Context
import android.util.Log
import java.time.LocalDate
import java.time.ZoneId

/** The zone the schedules are published in. "Europe/Kiev" works on every Android version. */
val KYIV: ZoneId = ZoneId.of("Europe/Kiev")

private const val TAG = "Fetcher"

object Fetcher {
    private val lock = Any()

    /**
     * Fetches the schedules and saves the result. A background run (manual = false)
     * also posts notifications; a manual run returns what to tell the user instead.
     */
    fun run(context: Context, manual: Boolean): ManualResult? = synchronized(lock) {
        val appContext = context.applicationContext
        val store = Store(appContext)
        val config = store.loadConfig()
        val state = store.loadState()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(KYIV)

        val attempt = runCatching {
            val current = parseSchedules(ToeApi.fetch(config, today), config.group)
            Refresh.success(state, current, config.group, today, now)
        }
        val applied = attempt.getOrNull()

        var next: AppState
        var manualResult: ManualResult? = null
        var failureMessage: String? = null
        if (applied != null) {
            next = applied.state
            if (manual) manualResult = manualResultForSuccess(applied, config.group, now)
        } else {
            val message = describe(attempt.exceptionOrNull())
            failureMessage = message
            next = Refresh.failure(state, message)
            if (manual) manualResult = manualResultForFailure(message, state.lastSuccessMillis, now, KYIV)
        }
        if (manualResult != null) next = next.copy(manual = manualResult)
        if (!manual) next = next.copy(lastAutoMillis = now, lastAutoError = failureMessage)
        if (!manual) next = notifyIfNeeded(appContext, config, state, applied, next)

        store.saveState(next)
        manualResult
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

    private fun describe(error: Throwable?): String = when (error) {
        null -> "Unknown error"
        is ApiException -> error.message ?: "API error"
        else -> "${error.javaClass.simpleName}: ${error.message}"
    }
}
