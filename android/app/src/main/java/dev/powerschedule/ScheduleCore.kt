package dev.powerschedule

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

/**
 * Slot start ("HH:MM") -> raw API state: "0" power on, "1" power off,
 * "10" grey zone (switching time, power may go off or come back).
 */
typealias Schedule = Map<String, String>

const val SLOT_MINUTES = 30
private const val STATE_ON = "0"
private const val STATE_GREY = "10"

enum class Kind(val icon: String, val label: String) {
    ON("\uD83D\uDFE2", "Power on"),
    OFF("\uD83D\uDD34", "No power"),
    SWITCHING("\uD83D\uDFE1", "Possible switching"),
}

/** A day's schedule as returned by the API. [published] is the "dateCreate" timestamp (UTC). */
data class DaySchedule(val times: Schedule, val published: String)

/** A day whose schedule is new or visibly different from the saved one. */
data class Change(val kind: String, val day: String, val schedule: Schedule, val published: String)

data class Run(val kind: Kind, val start: Int, val end: Int)

/**
 * One line of a notification. For an outage, [before] is the minute when the grey
 * zone preceding it starts and [after] is the minute when the grey zone following it ends.
 */
data class Block(
    val kind: Kind,
    val start: Int,
    val end: Int,
    val before: Int? = null,
    val after: Int? = null,
)

fun toMinutes(slot: String): Int {
    val parts = slot.split(":")
    require(parts.size == 2) { "Invalid slot: $slot" }
    return parts[0].toInt() * 60 + parts[1].toInt()
}

private fun pad2(value: Int): String = if (value < 10) "0$value" else value.toString()

fun formatMinutes(total: Int): String = "${pad2(total / 60)}:${pad2(total % 60)}"

/** Maps an API slot state to a kind; unknown states are treated as no power. */
private fun classify(state: String): Kind = when (state) {
    STATE_ON -> Kind.ON
    STATE_GREY -> Kind.SWITCHING
    else -> Kind.OFF
}

/** Merges consecutive slots of the same kind into runs. */
fun buildRuns(schedule: Schedule): List<Run> {
    val runs = ArrayList<Run>()
    for (slot in schedule.keys.sortedBy { toMinutes(it) }) {
        val kind = classify(schedule.getValue(slot))
        val start = toMinutes(slot)
        val end = start + SLOT_MINUTES
        val last = runs.lastOrNull()
        if (last != null && last.kind == kind && last.end == start) {
            runs[runs.size - 1] = last.copy(end = end)
        } else {
            runs.add(Run(kind, start, end))
        }
    }
    return runs
}

/**
 * Attaches adjacent switching runs to their outage and keeps other runs as they are.
 * A switching run directly after an outage becomes that outage's `after`; otherwise one
 * directly before an outage becomes its `before`. A switching run next to no outage
 * stays a block of its own.
 */
fun buildBlocks(schedule: Schedule): List<Block> {
    val runs = buildRuns(schedule)
    val before = HashMap<Int, Int>()
    val after = HashMap<Int, Int>()
    val consumed = HashSet<Int>()
    for ((i, run) in runs.withIndex()) {
        if (run.kind != Kind.SWITCHING) continue
        val prev = runs.getOrNull(i - 1)
        val next = runs.getOrNull(i + 1)
        if (prev != null && prev.kind == Kind.OFF && prev.end == run.start) {
            after[i - 1] = run.end
        } else if (next != null && next.kind == Kind.OFF && next.start == run.end) {
            before[i + 1] = run.start
        } else {
            continue
        }
        consumed.add(i)
    }
    return runs.withIndex()
        .filter { it.index !in consumed }
        .map { Block(it.value.kind, it.value.start, it.value.end, before[it.index], after[it.index]) }
}

fun hasOutages(schedule: Schedule): Boolean = buildBlocks(schedule).any { it.kind != Kind.ON }

fun formatBlock(block: Block): String {
    val parts = ArrayList<String>()
    parts.add("${block.kind.icon} ${block.kind.label}:")
    block.before?.let { parts.add("(${formatMinutes(it)})") }
    parts.add("${formatMinutes(block.start)}-${formatMinutes(block.end)}")
    block.after?.let { parts.add("(${formatMinutes(it)})") }
    return parts.joinToString(" ")
}

fun formatSchedule(schedule: Schedule): String {
    val blocks = buildBlocks(schedule)
    if (blocks.isEmpty()) return "No schedule data"
    if (blocks.none { it.kind != Kind.ON }) {
        return "${Kind.ON.icon} Power on all day (no outages scheduled)"
    }
    return blocks.joinToString("\n") { formatBlock(it) }
}

private fun parseInstant(text: String): Instant? =
    try {
        Instant.parse(text)
    } catch (e: DateTimeParseException) {
        try {
            OffsetDateTime.parse(text).toInstant()
        } catch (e2: DateTimeParseException) {
            null
        }
    }

/**
 * Formats the publish timestamp in [zone] ("" if it cannot be parsed). The time alone is
 * shown when it falls on the schedule's own day; otherwise the date is added (dd.mm).
 */
fun formatPublished(published: String, day: String, zone: ZoneId): String {
    val instant = parseInstant(published) ?: return ""
    val local = instant.atZone(zone)
    val time = "${pad2(local.hour)}:${pad2(local.minute)}"
    if (local.toLocalDate().toString() == day) return time
    return "${pad2(local.dayOfMonth)}.${pad2(local.monthValue)} $time"
}

fun dayHeader(day: String, published: String, zone: ZoneId, kind: String? = null): String {
    val head = if (kind != null) "$kind: $day" else day
    val stamp = formatPublished(published, day, zone)
    return if (stamp.isEmpty()) head else "$head (published $stamp)"
}

fun changeTitle(change: Change, zone: ZoneId): String =
    dayHeader(change.day, change.published, zone, change.kind)

fun changeBody(change: Change): String = formatSchedule(change.schedule)

/**
 * Returns a [Change] for every day that is new or visibly different. Days are compared by
 * the blocks shown in the notification, so a change that would produce identical text
 * does not trigger a notification.
 */
fun detectChanges(previous: Map<String, Schedule>, current: Map<String, DaySchedule>): List<Change> {
    val changes = ArrayList<Change>()
    for (day in current.keys.sorted()) {
        val entry = current.getValue(day)
        val old = previous[day]
        if (old != null && buildBlocks(old) == buildBlocks(entry.times)) continue
        changes.add(Change(if (old == null) "New" else "Updated", day, entry.times, entry.published))
    }
    return changes
}
