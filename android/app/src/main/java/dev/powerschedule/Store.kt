package dev.powerschedule

import android.content.Context

/** Persists the settings and the last fetched schedules in SharedPreferences. */
class Store(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadConfig(): AppConfig = AppConfig(
        group = prefs.getString(KEY_GROUP, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_GROUP,
        debugKey = prefs.getString(KEY_DEBUG_KEY, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_DEBUG_KEY,
        timeParam = prefs.getString(KEY_TIME_PARAM, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_TIME_PARAM,
        autoEnabled = prefs.getBoolean(KEY_AUTO_ENABLED, true),
        intervalMinutes = prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL_MINUTES)
            .coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES),
        // An empty value is a valid choice here (check around the clock), so only a
        // missing key falls back to the default.
        activeStart = prefs.getString(KEY_ACTIVE_START, DEFAULT_ACTIVE_START) ?: DEFAULT_ACTIVE_START,
        activeEnd = prefs.getString(KEY_ACTIVE_END, DEFAULT_ACTIVE_END) ?: DEFAULT_ACTIVE_END,
        reminderMinutes = prefs.getInt(KEY_REMINDER, DEFAULT_REMINDER_MINUTES)
            .coerceIn(MIN_REMINDER_MINUTES, MAX_REMINDER_MINUTES),
        fastBeforeMinutes = prefs.getInt(KEY_FAST_BEFORE_MINUTES, DEFAULT_FAST_MINUTES)
            .coerceIn(MIN_FAST_MINUTES, MAX_FAST_MINUTES),
        fastBeforeInterval = prefs.getInt(KEY_FAST_BEFORE_INTERVAL, DEFAULT_FAST_INTERVAL)
            .coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES),
        fastEndMinutes = prefs.getInt(KEY_FAST_END_MINUTES, DEFAULT_FAST_MINUTES)
            .coerceIn(MIN_FAST_MINUTES, MAX_FAST_MINUTES),
        fastEndInterval = prefs.getInt(KEY_FAST_END_INTERVAL, DEFAULT_FAST_INTERVAL)
            .coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES),
    )

    fun saveConfig(config: AppConfig) {
        prefs.edit()
            .putString(KEY_GROUP, config.group)
            .putString(KEY_DEBUG_KEY, config.debugKey)
            .putString(KEY_TIME_PARAM, config.timeParam)
            .putBoolean(KEY_AUTO_ENABLED, config.autoEnabled)
            .putInt(KEY_INTERVAL, config.intervalMinutes)
            .putString(KEY_ACTIVE_START, config.activeStart)
            .putString(KEY_ACTIVE_END, config.activeEnd)
            .putInt(KEY_REMINDER, config.reminderMinutes)
            .putInt(KEY_FAST_BEFORE_MINUTES, config.fastBeforeMinutes)
            .putInt(KEY_FAST_BEFORE_INTERVAL, config.fastBeforeInterval)
            .putInt(KEY_FAST_END_MINUTES, config.fastEndMinutes)
            .putInt(KEY_FAST_END_INTERVAL, config.fastEndInterval)
            .commit()
    }

    fun loadState(): AppState = appStateFromJson(prefs.getString(KEY_STATE, null))

    fun saveState(state: AppState) {
        prefs.edit().putString(KEY_STATE, state.toJson()).commit()
    }

    private companion object {
        const val PREFS_NAME = "power_schedule"
        const val KEY_GROUP = "group"
        const val KEY_DEBUG_KEY = "debug_key"
        const val KEY_TIME_PARAM = "time_param"
        const val KEY_AUTO_ENABLED = "auto_enabled"
        const val KEY_INTERVAL = "interval_minutes"
        const val KEY_ACTIVE_START = "active_start"
        const val KEY_ACTIVE_END = "active_end"
        const val KEY_REMINDER = "reminder_minutes"
        const val KEY_FAST_BEFORE_MINUTES = "fast_before_minutes"
        const val KEY_FAST_BEFORE_INTERVAL = "fast_before_interval"
        const val KEY_FAST_END_MINUTES = "fast_end_minutes"
        const val KEY_FAST_END_INTERVAL = "fast_end_interval"
        const val KEY_STATE = "state"
    }
}
