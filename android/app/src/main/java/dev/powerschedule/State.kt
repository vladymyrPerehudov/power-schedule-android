package dev.powerschedule

import org.json.JSONObject
import java.time.LocalDate

const val DEFAULT_GROUP = "1.2"
const val DEFAULT_DEBUG_KEY = "MTAzMi80NzkwNC8z"
const val DEFAULT_TIME_PARAM = "1032479043"

data class AppConfig(
    val group: String = DEFAULT_GROUP,
    val debugKey: String = DEFAULT_DEBUG_KEY,
    val timeParam: String = DEFAULT_TIME_PARAM,
)

/** What the app remembers between launches: the last fetched schedules and fetch status. */
data class AppState(
    val days: Map<String, DaySchedule> = emptyMap(),
    val lastSuccessMillis: Long = 0L,
    val lastError: String? = null,
    val note: String = "",
)

/** Pure state transitions for a fetch, kept free of Android types so they are easy to test. */
object Refresh {
    fun success(
        state: AppState,
        current: Map<String, DaySchedule>,
        group: String,
        today: LocalDate,
        nowMillis: Long,
    ): AppState {
        val previous = state.days.mapValues { it.value.times }
        val changes = detectChanges(previous, current)
        val note = when {
            current.isEmpty() -> "The API returned no schedule data for group $group"
            previous.isEmpty() -> ""
            changes.isEmpty() -> "No changes since the previous fetch"
            else -> "New or changed since the previous fetch: " + changes.joinToString(", ") { it.day }
        }
        // Keep today and later days so a day that is briefly missing from the API stays visible.
        val todayIso = today.toString()
        val merged = LinkedHashMap<String, DaySchedule>()
        for ((day, entry) in state.days) {
            if (day >= todayIso) merged[day] = entry
        }
        merged.putAll(current)
        return state.copy(days = merged, lastSuccessMillis = nowMillis, lastError = null, note = note)
    }

    fun failure(state: AppState, message: String): AppState =
        state.copy(lastError = message.take(200))
}

fun AppState.toJson(): String {
    val daysJson = JSONObject()
    for ((day, entry) in days) {
        val times = JSONObject()
        for ((slot, slotState) in entry.times) times.put(slot, slotState)
        daysJson.put(day, JSONObject().put("times", times).put("published", entry.published))
    }
    return JSONObject()
        .put("days", daysJson)
        .put("lastSuccessMillis", lastSuccessMillis)
        .put("lastError", lastError ?: JSONObject.NULL)
        .put("note", note)
        .toString()
}

/** Parses a saved state; anything unreadable yields a fresh state. */
fun appStateFromJson(text: String?): AppState {
    if (text.isNullOrBlank()) return AppState()
    return try {
        val root = JSONObject(text)
        val days = LinkedHashMap<String, DaySchedule>()
        val daysJson = root.optJSONObject("days")
        if (daysJson != null) {
            val keys = daysJson.keys()
            while (keys.hasNext()) {
                val day = keys.next()
                val entry = daysJson.optJSONObject(day) ?: continue
                val times = entry.optJSONObject("times") ?: continue
                days[day] = DaySchedule(readTimes(times), entry.optString("published", ""))
            }
        }
        AppState(
            days = days,
            lastSuccessMillis = root.optLong("lastSuccessMillis", 0L),
            lastError = if (root.isNull("lastError")) null else root.optString("lastError"),
            note = root.optString("note", ""),
        )
    } catch (e: Exception) {
        AppState()
    }
}
