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
    )

    fun saveConfig(config: AppConfig) {
        prefs.edit()
            .putString(KEY_GROUP, config.group)
            .putString(KEY_DEBUG_KEY, config.debugKey)
            .putString(KEY_TIME_PARAM, config.timeParam)
            .apply()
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
        const val KEY_STATE = "state"
    }
}
