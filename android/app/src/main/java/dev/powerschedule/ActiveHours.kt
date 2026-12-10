package dev.powerschedule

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

/**
 * When the next automatic check should run: [intervalMinutes] after [now], or, if that
 * falls outside [window], at the next start of the window.
 */
fun nextCheckAt(now: ZonedDateTime, intervalMinutes: Int, window: ActiveWindow?): ZonedDateTime {
    val candidate = now.plusMinutes(intervalMinutes.toLong())
    if (window == null) return candidate
    val minute = minuteOfDay(candidate)
    if (window.contains(minute)) return candidate
    val date = if (minute < window.startMinute) candidate.toLocalDate() else candidate.toLocalDate().plusDays(1)
    return date.atTime(window.startMinute / 60, window.startMinute % 60).atZone(candidate.zone)
}
