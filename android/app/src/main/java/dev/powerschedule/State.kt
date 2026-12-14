package dev.powerschedule

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

const val DEFAULT_GROUP = "1.2"
const val DEFAULT_DEBUG_KEY = "MTAzMi80NzkwNC8z"
const val DEFAULT_TIME_PARAM = "1032479043"
const val DEFAULT_INTERVAL_MINUTES = 10
const val MIN_INTERVAL_MINUTES = 1
const val MAX_INTERVAL_MINUTES = 120
const val DEFAULT_ACTIVE_START = "09:30"
const val DEFAULT_ACTIVE_END = "00:20"
const val DEFAULT_REMINDER_MINUTES = 20
const val MIN_REMINDER_MINUTES = 0
const val MAX_REMINDER_MINUTES = 120
const val DEFAULT_FAST_MINUTES = 30
const val MIN_FAST_MINUTES = 0
const val MAX_FAST_MINUTES = 180
const val DEFAULT_FAST_INTERVAL = 5

/** How long checks must keep failing before the user is warned. */
const val FAILURE_ALERT_WINDOW_MINUTES = 30

data class AppConfig(
    val group: String = DEFAULT_GROUP,
    val debugKey: String = DEFAULT_DEBUG_KEY,
    val timeParam: String = DEFAULT_TIME_PARAM,
    val autoEnabled: Boolean = true,
    val intervalMinutes: Int = DEFAULT_INTERVAL_MINUTES,
    val activeStart: String = DEFAULT_ACTIVE_START,
    val activeEnd: String = DEFAULT_ACTIVE_END,
    /** Minutes before an outage to remind about it; 0 turns the reminder off. */
    val reminderMinutes: Int = DEFAULT_REMINDER_MINUTES,
    /** How long before an outage the faster checks run; 0 turns them off. */
    val fastBeforeMinutes: Int = DEFAULT_FAST_MINUTES,
    val fastBeforeInterval: Int = DEFAULT_FAST_INTERVAL,
    /** How long before the end of an outage the faster checks run; 0 turns them off. */
    val fastEndMinutes: Int = DEFAULT_FAST_MINUTES,
    val fastEndInterval: Int = DEFAULT_FAST_INTERVAL,
) {
    /** The daily window for automatic checks, or null to check around the clock. */
    fun activeWindow(): ActiveWindow? = activeWindowOf(activeStart, activeEnd)
}

/** Consecutive failed checks before a warning notification. */
fun failureThreshold(intervalMinutes: Int): Int =
    maxOf(2, FAILURE_ALERT_WINDOW_MINUTES / maxOf(1, intervalMinutes))

enum class ManualKind { CHANGED, SAME, ERROR }

/** What the last manual fetch told the user; shown as a banner until the next manual fetch. */
data class ManualResult(
    val kind: ManualKind,
    val text: String,
    val atMillis: Long,
    val marks: Map<String, String>,
)

/** What the app remembers between launches: the last fetched schedules and fetch status. */
data class AppState(
    val days: Map<String, DaySchedule> = emptyMap(),
    val lastSuccessMillis: Long = 0L,
    val lastError: String? = null,
    val note: String = "",
    val failures: Int = 0,
    val failureAlertSent: Boolean = false,
    /** The last automatic (background) check: when it ran and the error if it failed. */
    val lastAutoMillis: Long = 0L,
    val lastAutoError: String? = null,
    val manual: ManualResult? = null,
    /** Outages already announced by a reminder, as "yyyy-MM-dd HH:mm" of their start. */
    val reminded: Set<String> = emptySet(),
)

/** The result of applying a successful fetch to the saved state. */
data class Applied(
    val state: AppState,
    val changes: List<Change>,
    val initialLoad: Boolean,
    val noData: Boolean,
)

/** Pure state transitions for a fetch, kept free of Android types so they are easy to test. */
object Refresh {
    fun success(
        state: AppState,
        current: Map<String, DaySchedule>,
        group: String,
        today: LocalDate,
        nowMillis: Long,
    ): Applied {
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
        val next = state.copy(
            days = merged,
            lastSuccessMillis = nowMillis,
            lastError = null,
            note = note,
            failures = 0,
            failureAlertSent = false,
        )
        return Applied(next, changes, initialLoad = previous.isEmpty(), noData = current.isEmpty())
    }

    fun failure(state: AppState, message: String): AppState =
        state.copy(lastError = message.take(200), failures = state.failures + 1)
}

fun manualResultForSuccess(applied: Applied, group: String, atMillis: Long): ManualResult {
    val changes = applied.changes
    return when {
        applied.noData -> {
            val text = "The API returned no schedule data for group $group"
            ManualResult(ManualKind.SAME, text, atMillis, emptyMap())
        }
        changes.isEmpty() -> {
            ManualResult(ManualKind.SAME, "No changes since the previous fetch", atMillis, emptyMap())
        }
        applied.initialLoad -> ManualResult(
            ManualKind.CHANGED,
            "Schedule loaded: " + changes.joinToString(", ") { it.day },
            atMillis,
            emptyMap(),
        )
        else -> ManualResult(
            ManualKind.CHANGED,
            "Updated: " + changes.joinToString("; ") {
                if (it.kind == "New") "${it.day} is new" else "${it.day} changed"
            },
            atMillis,
            changes.associate { it.day to if (it.kind == "New") "NEW" else "UPDATED" },
        )
    }
}

fun manualResultForFailure(
    message: String,
    lastSuccessMillis: Long,
    atMillis: Long,
    zone: ZoneId,
): ManualResult {
    val short = message.take(120)
    var text = "Fetch failed: $short"
    if (lastSuccessMillis > 0L) {
        val local = Instant.ofEpochMilli(lastSuccessMillis).atZone(zone)
        text += ". Showing data from ${formatMinutes(local.hour * 60 + local.minute)}"
    }
    return ManualResult(ManualKind.ERROR, text, atMillis, emptyMap())
}

private fun ManualResult.toJson(): JSONObject {
    val marksJson = JSONObject()
    for ((day, mark) in marks) marksJson.put(day, mark)
    return JSONObject()
        .put("kind", kind.name)
        .put("text", text)
        .put("atMillis", atMillis)
        .put("marks", marksJson)
}

private fun manualFromJson(obj: JSONObject): ManualResult? {
    val kind = try {
        ManualKind.valueOf(obj.optString("kind"))
    } catch (e: IllegalArgumentException) {
        return null
    }
    val marks = LinkedHashMap<String, String>()
    val marksJson = obj.optJSONObject("marks")
    if (marksJson != null) {
        val keys = marksJson.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            marks[key] = marksJson.optString(key)
        }
    }
    return ManualResult(kind, obj.optString("text"), obj.optLong("atMillis", 0L), marks)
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
        .put("failures", failures)
        .put("failureAlertSent", failureAlertSent)
        .put("lastAutoMillis", lastAutoMillis)
        .put("lastAutoError", lastAutoError ?: JSONObject.NULL)
        .put("manual", manual?.toJson() ?: JSONObject.NULL)
        .put("reminded", JSONArray(reminded.toList()))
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
            failures = root.optInt("failures", 0),
            failureAlertSent = root.optBoolean("failureAlertSent", false),
            lastAutoMillis = root.optLong("lastAutoMillis", 0L),
            lastAutoError = if (root.isNull("lastAutoError")) null else root.optString("lastAutoError"),
            manual = root.optJSONObject("manual")?.let { manualFromJson(it) },
            reminded = root.optJSONArray("reminded")?.let { array ->
                (0 until array.length()).map { array.optString(it) }.filter { it.isNotEmpty() }.toSet()
            } ?: emptySet(),
        )
    } catch (e: Exception) {
        AppState()
    }
}
