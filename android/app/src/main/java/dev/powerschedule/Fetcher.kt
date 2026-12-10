package dev.powerschedule

import java.time.LocalDate
import java.time.ZoneId

/** The zone the schedules are published in. "Europe/Kiev" works on every Android version. */
val KYIV: ZoneId = ZoneId.of("Europe/Kiev")

object Fetcher {
    /** Fetches the schedules, saves the result and returns an error message or null. */
    fun run(store: Store): String? {
        val config = store.loadConfig()
        val state = store.loadState()
        val today = LocalDate.now(KYIV)
        val next = try {
            val current = parseSchedules(ToeApi.fetch(config, today), config.group)
            Refresh.success(state, current, config.group, today, System.currentTimeMillis())
        } catch (e: Exception) {
            Refresh.failure(state, "${e.javaClass.simpleName}: ${e.message}")
        }
        store.saveState(next)
        return next.lastError
    }
}
