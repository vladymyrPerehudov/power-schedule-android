package dev.powerschedule

import java.time.LocalDate
import java.time.ZoneId

/** The zone the schedules are published in. "Europe/Kiev" works on every Android version. */
val KYIV: ZoneId = ZoneId.of("Europe/Kiev")

object Fetcher {
    /** Fetches the schedules, saves the result and returns what to tell the user. */
    fun run(store: Store): ManualResult {
        val config = store.loadConfig()
        val state = store.loadState()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(KYIV)

        val attempt = runCatching {
            val current = parseSchedules(ToeApi.fetch(config, today), config.group)
            Refresh.success(state, current, today, now)
        }
        val applied = attempt.getOrNull()

        val result: ManualResult
        val next: AppState
        if (applied != null) {
            result = manualResultForSuccess(applied, config.group, now)
            next = applied.state.copy(manual = result)
        } else {
            val message = describe(attempt.exceptionOrNull())
            result = manualResultForFailure(message, state.lastSuccessMillis, now, KYIV)
            next = Refresh.failure(state, message).copy(manual = result)
        }
        store.saveState(next)
        return result
    }

    private fun describe(error: Throwable?): String = when (error) {
        null -> "Unknown error"
        is ApiException -> error.message ?: "API error"
        else -> "${error.javaClass.simpleName}: ${error.message}"
    }
}
