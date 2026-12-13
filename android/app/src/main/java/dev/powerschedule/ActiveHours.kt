package dev.powerschedule

import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime

/** Daily window, in minutes since midnight, during which automatic checks run. */
data class ActiveWindow(val startMinute: Int, val endMinute: Int) {
    /**
     * True when [minuteOfDay] is inside the window; the end minute is included. A window
     * that ends before it starts wraps over midnight, and equal bounds mean all day.
     */
    fun contains(minuteOfDay: Int): Boolean = when {
        startMinute == endMinute -> true
        startMinute < endMinute -> minuteOfDay in startMinute..endMinute
        else -> minuteOfDay >= startMinute || minuteOfDay <= endMinute
    }
}

private val CLOCK_PATTERN = Regex("""(\d{1,2}):(\d{2})""")

/** Parses "H:MM" or "HH:MM" into minutes since midnight, or null if it is not a time. */
fun parseClock(text: String): Int? {
    val match = CLOCK_PATTERN.matchEntire(text.trim()) ?: return null
    val hours = match.groupValues[1].toInt()
    val minutes = match.groupValues[2].toInt()
    if (hours > 23 || minutes > 59) return null
    return hours * 60 + minutes
}

/** The window for two clock strings, or null (check around the clock) if either is not a time. */
fun activeWindowOf(start: String, end: String): ActiveWindow? {
    val from = parseClock(start) ?: return null
    val to = parseClock(end) ?: return null
    return ActiveWindow(from, to)
}

fun minuteOfDay(time: ZonedDateTime): Int = time.hour * 60 + time.minute

/** Interval used instead of the configured one while a change is most likely. */
const val FAST_INTERVAL_MINUTES = 5

/** How long before the end of an outage the fast interval starts. */
const val FAST_TAIL_MINUTES = 30

/** A span of the day, in minutes since midnight, from [from] (included) to [to] (excluded). */
data class FastZone(val from: Int, val to: Int) {
    fun contains(minuteOfDay: Int): Boolean = minuteOfDay >= from && minuteOfDay < to
}

/**
 * The spans of a day in which the schedule tends to change: for each outage, the grey zone
 * before it and its last [FAST_TAIL_MINUTES]. The grey zone after an outage is not included.
 */
fun fastZonesOf(schedule: Schedule): List<FastZone> {
    val zones = ArrayList<FastZone>()
    for (block in buildBlocks(schedule)) {
        if (block.kind != Kind.OFF) continue
        block.before?.let { zones.add(FastZone(it, block.start)) }
        zones.add(FastZone(maxOf(block.start, block.end - FAST_TAIL_MINUTES), block.end))
    }
    return zones
}

/**
 * What makes the checks of a day denser: the [zones] with the fast interval and the
 * [checkpoints] (minutes since midnight) at which a check must run exactly, such as the
 * moment an outage reminder is due.
 */
data class FastPlan(
    val zones: List<FastZone> = emptyList(),
    val checkpoints: List<Int> = emptyList(),
)

/**
 * The fast plan of [day] from the saved state. A reminder checkpoint is [reminderMinutes]
 * before the start of an outage of [day], or of the next day when that moment is still
 * on [day]. Empty when there is no saved schedule.
 */
fun fastPlanFor(state: AppState, day: LocalDate, reminderMinutes: Int): FastPlan {
    val today = state.days[day.toString()]?.times
    val zones = today?.let { fastZonesOf(it) } ?: emptyList()
    if (reminderMinutes <= 0) return FastPlan(zones)
    val checkpoints = ArrayList<Int>()
    if (today != null) {
        for (block in buildBlocks(today)) {
            if (block.kind == Kind.OFF && block.start >= reminderMinutes) checkpoints.add(block.start - reminderMinutes)
        }
    }
    val tomorrow = state.days[day.plusDays(1).toString()]?.times
    if (tomorrow != null) {
        for (block in buildBlocks(tomorrow)) {
            val at = MINUTES_PER_DAY + block.start - reminderMinutes
            if (block.kind == Kind.OFF && at < MINUTES_PER_DAY) checkpoints.add(at)
        }
    }
    return FastPlan(zones, checkpoints)
}

private const val MINUTES_PER_DAY = 24 * 60

/**
 * When the next automatic check should run: [intervalMinutes] after [now], or, if that
 * falls outside [window], at the next start of the window. Inside a fast zone of [plan] the
 * interval is at most [FAST_INTERVAL_MINUTES], and a check never skips over the start of a
 * zone or a checkpoint later the same day.
 */
fun nextCheckAt(
    now: ZonedDateTime,
    intervalMinutes: Int,
    window: ActiveWindow?,
    plan: FastPlan = FastPlan(),
): ZonedDateTime {
    val nowMinute = minuteOfDay(now)
    val inFastZone = plan.zones.any { it.contains(nowMinute) }
    val step = if (inFastZone) minOf(intervalMinutes, FAST_INTERVAL_MINUTES) else intervalMinutes
    var candidate = now.plusMinutes(step.toLong())
    for (minute in plan.zones.map { it.from } + plan.checkpoints) {
        val point = now.toLocalDate().atTime(minute / 60, minute % 60).atZone(now.zone)
        if (point.isAfter(now) && point.isBefore(candidate)) candidate = point
    }
    if (window == null) return candidate
    val minute = minuteOfDay(candidate)
    if (window.contains(minute)) return candidate
    val date = if (minute < window.startMinute) candidate.toLocalDate() else candidate.toLocalDate().plusDays(1)
    return date.atTime(window.startMinute / 60, window.startMinute % 60).atZone(candidate.zone)
}

/** An outage that starts within the reminder time and has not been announced yet. */
data class Reminder(val key: String, val start: Int, val end: Int, val minutesLeft: Int)

/**
 * The outages of today and tomorrow that start in at most [reminderMinutes] from [now] and are
 * not in [state].reminded. A reminder whose due moment (start minus [reminderMinutes]) is
 * outside [window] is skipped.
 */
fun dueReminders(
    state: AppState,
    now: ZonedDateTime,
    reminderMinutes: Int,
    window: ActiveWindow?,
): List<Reminder> {
    if (reminderMinutes <= 0) return emptyList()
    val due = ArrayList<Reminder>()
    for (offset in 0L..1L) {
        val day = now.toLocalDate().plusDays(offset)
        val schedule = state.days[day.toString()]?.times ?: continue
        for (block in buildBlocks(schedule)) {
            if (block.kind != Kind.OFF) continue
            val startAt = day.atStartOfDay(now.zone).plusMinutes(block.start.toLong())
            val secondsLeft = Duration.between(now, startAt).seconds
            if (secondsLeft <= 0) continue
            val minutesLeft = ((secondsLeft + 59) / 60).toInt()
            if (minutesLeft > reminderMinutes) continue
            val key = "$day ${formatMinutes(block.start)}"
            if (key in state.reminded) continue
            if (window != null && !window.contains(minuteOfDay(startAt.minusMinutes(reminderMinutes.toLong())))) continue
            due.add(Reminder(key, block.start, block.end, minutesLeft))
        }
    }
    return due
}
