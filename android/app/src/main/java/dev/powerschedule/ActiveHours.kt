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

/** A span of the day, in minutes since midnight, from [from] (included) to [to] (excluded). */
data class FastZone(val from: Int, val to: Int, val intervalMinutes: Int) {
    fun contains(minuteOfDay: Int): Boolean = minuteOfDay >= from && minuteOfDay < to
}

private const val MINUTES_PER_DAY = 24 * 60

/**
 * The spans in which the schedule tends to change, for each outage of [schedule]: the
 * minutes before its start and the last minutes of it, each with its own interval, as set
 * in [config]. [offset] moves the spans to the following day (pass [MINUTES_PER_DAY]); only
 * the part that lies within the day (0 to 24:00) is kept.
 */
private fun fastZonesOf(schedule: Schedule, config: AppConfig, offset: Int): List<FastZone> {
    val zones = ArrayList<FastZone>()
    fun add(from: Int, to: Int, interval: Int) {
        val start = maxOf(0, from)
        val end = minOf(MINUTES_PER_DAY, to)
        if (start < end) zones.add(FastZone(start, end, interval))
    }
    for (block in buildBlocks(schedule)) {
        if (block.kind != Kind.OFF) continue
        val start = offset + block.start
        val end = offset + block.end
        if (config.fastBeforeMinutes > 0) {
            add(start - config.fastBeforeMinutes, start, config.fastBeforeInterval)
        }
        if (config.fastEndMinutes > 0) {
            add(maxOf(start, end - config.fastEndMinutes), end, config.fastEndInterval)
        }
    }
    return zones
}

/**
 * What makes the checks of a day denser: the [zones] with their own intervals and the
 * [checkpoints] (minutes since midnight) at which a check must run exactly, such as the
 * moment an outage reminder is due.
 */
data class FastPlan(
    val zones: List<FastZone> = emptyList(),
    val checkpoints: List<Int> = emptyList(),
)

/**
 * The fast plan of [day] from the saved state, covering the outages of [day] and the
 * early outages of the next day. A reminder checkpoint is the reminder time before the
 * start of such an outage, when that moment is on [day]. Empty when nothing is saved.
 */
fun fastPlanFor(state: AppState, day: LocalDate, config: AppConfig): FastPlan {
    val today = state.days[day.toString()]?.times
    val tomorrow = state.days[day.plusDays(1).toString()]?.times
    val zones = ArrayList<FastZone>()
    today?.let { zones.addAll(fastZonesOf(it, config, 0)) }
    tomorrow?.let { zones.addAll(fastZonesOf(it, config, MINUTES_PER_DAY)) }
    val checkpoints = ArrayList<Int>()
    val reminder = config.reminderMinutes
    if (reminder > 0) {
        for ((schedule, offset) in listOf(today to 0, tomorrow to MINUTES_PER_DAY)) {
            if (schedule == null) continue
            for (block in buildBlocks(schedule)) {
                val at = offset + block.start - reminder
                if (block.kind == Kind.OFF && at in 0 until MINUTES_PER_DAY) checkpoints.add(at)
            }
        }
    }
    return FastPlan(zones, checkpoints)
}

/**
 * When the next automatic check should run: [intervalMinutes] after [now], or, if that
 * falls outside [window], at the next start of the window. Inside a fast zone of [plan] the
 * interval is at most that of the zone, and a check never skips over the start of a zone
 * or a checkpoint later the same day.
 */
fun nextCheckAt(
    now: ZonedDateTime,
    intervalMinutes: Int,
    window: ActiveWindow?,
    plan: FastPlan = FastPlan(),
): ZonedDateTime {
    val nowMinute = minuteOfDay(now)
    val zoneInterval = plan.zones.filter { it.contains(nowMinute) }.minOfOrNull { it.intervalMinutes }
    val step = if (zoneInterval != null) minOf(intervalMinutes, zoneInterval) else intervalMinutes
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

/**
 * Keys of announced outages that have not started yet but are no longer in the saved
 * schedule of their day, because the schedule was updated and the outage moved or was
 * cancelled. A day without a saved schedule says nothing, so its keys stay.
 */
fun staleReminderKeys(state: AppState, now: ZonedDateTime): List<String> {
    val stale = ArrayList<String>()
    for (key in state.reminded) {
        val day = runCatching { LocalDate.parse(key.substringBefore(' ')) }.getOrNull() ?: continue
        val start = parseClock(key.substringAfter(' ', "")) ?: continue
        val startAt = day.atStartOfDay(now.zone).plusMinutes(start.toLong())
        if (!startAt.isAfter(now)) continue
        val schedule = state.days[day.toString()]?.times ?: continue
        if (buildBlocks(schedule).none { it.kind == Kind.OFF && it.start == start }) stale.add(key)
    }
    return stale
}

/** An outage that starts within the reminder time and has not been announced yet. */
data class Reminder(val key: String, val start: Int, val end: Int, val startAtMillis: Long)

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
            due.add(Reminder(key, block.start, block.end, startAt.toInstant().toEpochMilli()))
        }
    }
    return due
}
