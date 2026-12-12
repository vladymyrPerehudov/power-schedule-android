package dev.powerschedule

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

/** The fast zones of [day] in the saved state; empty when that day has no saved schedule. */
fun fastZonesFor(state: AppState, day: LocalDate): List<FastZone> =
    state.days[day.toString()]?.times?.let { fastZonesOf(it) } ?: emptyList()

/**
 * When the next automatic check should run: [intervalMinutes] after [now], or, if that
 * falls outside [window], at the next start of the window. Inside one of [fastZones] the
 * interval is at most [FAST_INTERVAL_MINUTES], and a check never skips over the start of
 * the next zone of the same day.
 */
fun nextCheckAt(
    now: ZonedDateTime,
    intervalMinutes: Int,
    window: ActiveWindow?,
    fastZones: List<FastZone> = emptyList(),
): ZonedDateTime {
    val nowMinute = minuteOfDay(now)
    val inFastZone = fastZones.any { it.contains(nowMinute) }
    val step = if (inFastZone) minOf(intervalMinutes, FAST_INTERVAL_MINUTES) else intervalMinutes
    var candidate = now.plusMinutes(step.toLong())
    for (zone in fastZones) {
        val zoneStart = now.toLocalDate().atTime(zone.from / 60, zone.from % 60).atZone(now.zone)
        if (zoneStart.isAfter(now) && zoneStart.isBefore(candidate)) candidate = zoneStart
    }
    if (window == null) return candidate
    val minute = minuteOfDay(candidate)
    if (window.contains(minute)) return candidate
    val date = if (minute < window.startMinute) candidate.toLocalDate() else candidate.toLocalDate().plusDays(1)
    return date.atTime(window.startMinute / 60, window.startMinute % 60).atZone(candidate.zone)
}
