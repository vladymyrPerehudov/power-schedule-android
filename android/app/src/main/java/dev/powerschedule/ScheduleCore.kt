package dev.powerschedule

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import java.time.format.TextStyle
import java.util.Locale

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

fun formatSchedule(schedule: Schedule, nowMinute: Int? = null): String {
    val blocks = buildBlocks(schedule)
    if (blocks.isEmpty()) return "No schedule data"
    if (blocks.none { it.kind != Kind.ON }) {
        return "${Kind.ON.icon} Power on all day (no outages scheduled)"
    }
    return blocks.filterNot { isPast(it, nowMinute) }.joinToString("\n") { formatBlock(it) }
}

/**
 * True when [block] is over at [nowMinute] (minutes since midnight): its end has passed, and
 * so has the grey zone after it, if it has one. False when [nowMinute] is null.
 */
fun isPast(block: Block, nowMinute: Int?): Boolean =
    nowMinute != null && (block.after ?: block.end) <= nowMinute

/** The text of a schedule and the ranges of it that belong to blocks that are already over. */
data class RenderedDays(val text: String, val pastRanges: List<IntRange>)

}

/**
 * Parses a publish timestamp such as "2026-12-09T21:19:51Z" as local (Kyiv) wall-clock
 * time. The API marks these values with "Z", but they are already local time: read as
 * UTC they come out two hours late, even later than the moment they were fetched.
 */
private fun parsePublished(text: String): LocalDateTime? =
    try {
        OffsetDateTime.parse(text).toLocalDateTime()
    } catch (e: DateTimeParseException) {
        try {
            LocalDateTime.parse(text)
        } catch (e2: DateTimeParseException) {
            null
        }
    }

private fun formatLocal(time: LocalDateTime): String =
    "${time.toLocalDate()} ${pad2(time.hour)}:${pad2(time.minute)}"

/** A publish timestamp as "yyyy-MM-dd HH:mm", or "" if it cannot be parsed. */
fun formatTimestamp(published: String): String =
    parsePublished(published)?.let { formatLocal(it) } ?: ""

/** The most recent publish time among [entries] as "yyyy-MM-dd HH:mm", or "". */
fun latestUpdate(entries: Collection<DaySchedule>): String {
    val latest = entries.mapNotNull { parsePublished(it.published) }
        .maxByOrNull { it.toEpochSecond(ZoneOffset.UTC) } ?: return ""
    return formatLocal(latest)
}

/** A day with its weekday, e.g. "2026-12-10 (Thursday)". */
fun dayLabel(day: String): String {
    val date = try {
        LocalDate.parse(day)
    } catch (e: DateTimeParseException) {
        return day
    }
    val weekday = date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    return "$day ($weekday)"
}

/** Heading of a day's block, e.g. "\uD83D\uDCC5 2026-12-10 (Thursday)". */
fun dayTitle(day: String): String = "\uD83D\uDCC5 ${dayLabel(day)}"

/**
 * The text shown to the user: one "Last update" line (the newest publish time of any
 * day) followed by one block per day, in date order. [marks] maps a day to a short tag
 * ("NEW", "UPDATED") shown after its heading. With [now], the blocks of today that are
 * already over are reported in [RenderedDays.pastRanges] so that they can be struck through.
 */
fun renderDays(
    days: Map<String, DaySchedule>,
    marks: Map<String, String> = emptyMap(),
    now: ZonedDateTime? = null,
): RenderedDays {
    if (days.isEmpty()) return RenderedDays("", emptyList())
    val sorted = days.toSortedMap()
    val today = now?.toLocalDate()?.toString()
    val nowMinute = now?.let { minuteOfDay(it) }
    val text = StringBuilder()
    val past = ArrayList<IntRange>()
    val update = latestUpdate(sorted.values)
    if (update.isNotEmpty()) text.append("Last update: ").append(update).append("\n\n")
    var first = true
    for ((day, entry) in sorted) {
        if (!first) text.append("\n\n")
        first = false
        val tag = marks[day]?.let { "  \u00A0$it\u00A0" } ?: ""
        text.append(dayTitle(day)).append(tag).append("\n")
        val blocks = buildBlocks(entry.times)
        if (blocks.isEmpty() || blocks.none { it.kind != Kind.ON }) {
            text.append(formatSchedule(entry.times))
            continue
        }
        val dayNowMinute = if (day == today) nowMinute else null
        blocks.forEachIndexed { index, block ->
            if (index > 0) text.append("\n")
            val start = text.length
            text.append(formatBlock(block))
            if (isPast(block, dayNowMinute)) past.add(start until text.length)
        }
    }
    return RenderedDays(text.toString(), past)
}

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
