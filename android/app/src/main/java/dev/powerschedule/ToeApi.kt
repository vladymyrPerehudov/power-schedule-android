package dev.powerschedule

import org.json.JSONException
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Client for the API behind https://poweron.toe.com.ua. */
object ToeApi {
    private const val API_URL = "https://api-poweron.toe.com.ua/api/a_gpv_g"
    private const val SITE_ORIGIN = "https://poweron.toe.com.ua"
    private const val USER_AGENT = "toe-power-schedule-app/1.0 (personal use)"
    private const val TIMEOUT_MS = 10_000

    // Fixed values the site itself sends with its requests.
    private const val DEBUG_KEY = "MTAzMi80NzkwNC8z"
    private const val TIME_PARAM = "1032479043"

    private val STAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'+00:00'")

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** Builds a request covering today and tomorrow (graph dates are UTC midnights). */
    fun buildUrl(config: AppConfig, today: LocalDate): String {
        val midnight = today.atStartOfDay()
        val after = midnight.minusHours(12).format(STAMP_FORMAT)
        val before = midnight.plusDays(2).format(STAMP_FORMAT)
        return "$API_URL?after=${enc(after)}&before=${enc(before)}" +
            "&group%5B%5D=${enc(config.group)}&time=${enc(TIME_PARAM)}"
    }

    /** Fetches the raw API payload. Throws [ApiException] or an IOException on failure. */
    fun fetch(config: AppConfig, today: LocalDate): JSONObject {
        val connection = URL(buildUrl(config, today)).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/json, text/plain, */*")
            connection.setRequestProperty("Origin", SITE_ORIGIN)
            connection.setRequestProperty("Referer", "$SITE_ORIGIN/")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("X-Debug-Key", DEBUG_KEY)

            val code = connection.responseCode
            if (code !in 200..299) throw ApiException("HTTP $code")
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            try {
                return JSONObject(body)
            } catch (e: JSONException) {
                throw ApiException("Response is not a valid JSON object")
            }
        } finally {
            connection.disconnect()
        }
    }
}
