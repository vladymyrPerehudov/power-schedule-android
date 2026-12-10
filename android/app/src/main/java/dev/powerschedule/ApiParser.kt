package dev.powerschedule

import org.json.JSONObject

class ApiException(message: String) : Exception(message)

private val SLOT_PATTERN = Regex("""\d{1,2}:\d{2}""")

/** Reads a {"HH:MM": "state"} object, rejecting unexpected slot names. */
internal fun readTimes(obj: JSONObject): Schedule {
    val out = LinkedHashMap<String, String>()
    val keys = obj.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        if (!SLOT_PATTERN.matches(key)) throw ApiException("Unexpected slot name: $key")
        out[key] = obj.get(key).toString()
    }
    return out
}

/** Extracts {date: DaySchedule} for one group, keeping the newest version of each day. */
fun parseSchedules(payload: JSONObject, group: String): Map<String, DaySchedule> {
    val members = payload.optJSONArray("hydra:member")
        ?: throw ApiException("Unexpected response format: 'hydra:member' is missing")
    val latest = LinkedHashMap<String, DaySchedule>()
    for (i in 0 until members.length()) {
        val member = members.optJSONObject(i) ?: continue
        val dateGraph = member.optString("dateGraph", "")
        // "dataJson" can be an empty array instead of an object when there is no data.
        val times = member.optJSONObject("dataJson")?.optJSONObject(group)?.optJSONObject("times")
        if (dateGraph.length < 10 || times == null) continue
        val day = dateGraph.substring(0, 10)
        val created = member.optString("dateCreate", "")
        val existing = latest[day]
        if (existing == null || created > existing.published) {
            latest[day] = DaySchedule(readTimes(times), created)
        }
    }
    return latest
}
