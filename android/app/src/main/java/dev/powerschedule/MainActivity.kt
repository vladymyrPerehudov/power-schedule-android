package dev.powerschedule

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var store: Store
    private val executor = Executors.newSingleThreadExecutor()
    private val stampFormat = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss").withZone(KYIV)
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(KYIV)
    private val clockFormat = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(KYIV)

    // Re-draws the screen while it is open, so the fetch times stay current.
    private val handler = Handler(Looper.getMainLooper())
    private val refreshTask = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, REFRESH_MS)
        }
    }
    private var updatingUi = false

    private lateinit var fetchButton: Button
    private lateinit var statusView: TextView
    private lateinit var autoSummaryView: TextView
    private lateinit var nextAutoView: TextView
    private lateinit var scheduleView: TextView
    private lateinit var bannerView: TextView
    private lateinit var autoSwitch: Switch
    private lateinit var intervalInput: EditText
    private lateinit var reminderInput: EditText
    private lateinit var fastBeforeMinutesInput: EditText
    private lateinit var fastBeforeIntervalInput: EditText
    private lateinit var fastEndMinutesInput: EditText
    private lateinit var fastEndIntervalInput: EditText
    private lateinit var startInput: EditText
    private lateinit var endInput: EditText
    private lateinit var groupInput: EditText
    private lateinit var permissionsView: TextView
    private lateinit var notificationsButton: Button
    private lateinit var batteryButton: Button
    private lateinit var alarmsButton: Button
    private lateinit var fullScreenButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        Notifier.ensureChannels(this)
        setContentView(buildUi())
        loadSettingsIntoInputs()
        if (Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(this)) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
        // Make sure the alarm chain exists (first launch, or after a force stop).
        if (store.loadConfig().autoEnabled && !Scheduler.isScheduled(this)) Scheduler.scheduleNext(this)
        render()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refreshTask)
        handler.post(refreshTask)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshTask)
        super.onPause()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    // ---------------------------------------------------------------- UI building

    private fun buildUi(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        column.addWithMargin(TextView(this).apply {
            text = "Power schedule"
            textSize = 22f
        }, 0)

        scheduleView = TextView(this).apply { textSize = 16f }
        column.addWithMargin(scheduleView, 16)

        fetchButton = Button(this).apply {
            text = FETCH_LABEL
            setOnClickListener { fetch() }
        }
        column.addWithMargin(fetchButton, 20)

        bannerView = TextView(this).apply {
            textSize = 14f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        column.addWithMargin(bannerView, 10)

        statusView = TextView(this).apply { textSize = 14f }
        column.addWithMargin(statusView, 12)
        autoSummaryView = TextView(this).apply { textSize = 14f }
        column.addWithMargin(autoSummaryView, 2)
        nextAutoView = TextView(this).apply { textSize = 14f }
        column.addWithMargin(nextAutoView, 2)

        column.addWithMargin(heading("Settings"), 32)
        autoSwitch = Switch(this).apply {
            text = "Auto check"
            val checked = intArrayOf(android.R.attr.state_checked)
            val states = arrayOf(checked, intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(Color.parseColor(GREEN), Color.parseColor(GREY)))
            trackTintList = ColorStateList(states, intArrayOf(Color.parseColor(GREEN_TRACK), Color.parseColor(GREY_TRACK)))
            setTextColor(ColorStateList(states, intArrayOf(Color.parseColor(GREEN), Color.parseColor(GREY))))
            setOnCheckedChangeListener { _, isOn -> if (!updatingUi) applyAutoToggle(isOn) }
        }
        column.addWithMargin(autoSwitch, 8)
        intervalInput = addInput(column, "Check interval, minutes (1-120)", numeric = true)
        reminderInput = addInput(column, "Outage reminder, minutes before (0 = off, max 120)", numeric = true)
        val before = addPairBlock(
            column,
            "Faster checks before an outage",
            "Start, min before outage",
            "Check every, min",
            FAST_BLOCK_HINT,
        )
        fastBeforeMinutesInput = before.first
        fastBeforeIntervalInput = before.second
        val end = addPairBlock(
            column,
            "Faster checks at the end of an outage",
            "Last minutes of outage",
            "Check every, min",
            FAST_BLOCK_HINT,
        )
        fastEndMinutesInput = end.first
        fastEndIntervalInput = end.second
        val hours = addPairBlock(
            column,
            "Active hours (Kyiv time)",
            "From, HH:MM",
            "Until, HH:MM",
            "Outside this window no checks run. Leave both empty to check around the clock.",
            numeric = false,
        )
        startInput = hours.first
        endInput = hours.second
        groupInput = addInput(column, "Group (subqueue), e.g. 1.2")
        column.addWithMargin(Button(this).apply {
            text = "Save settings"
            setOnClickListener { saveSettings() }
        }, 12)
        column.addWithMargin(Button(this).apply {
            text = "Clear saved schedule"
            setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_menu_delete, 0, 0, 0)
            setOnClickListener { confirmClearSchedule() }
        }, 4)
        column.addWithMargin(TextView(this).apply {
            text = "For testing: the next fetch reports the schedule as updated and sends notifications."
            textSize = 11f
        }, 4)

        column.addWithMargin(heading("Background checks"), 32)
        permissionsView = TextView(this).apply { textSize = 14f }
        column.addWithMargin(permissionsView, 8)
        notificationsButton = Button(this).apply {
            text = "Notification settings"
            setOnClickListener { openNotificationSettings() }
        }
        column.addWithMargin(notificationsButton, 8)
        batteryButton = Button(this).apply {
            text = "Allow background work"
            setOnClickListener { requestBatteryExemption() }
        }
        column.addWithMargin(batteryButton, 4)
        alarmsButton = Button(this).apply {
            text = "Allow exact alarms"
            setOnClickListener { requestExactAlarms() }
        }
        column.addWithMargin(alarmsButton, 4)
        fullScreenButton = Button(this).apply {
            text = "Allow full-screen alerts"
            setOnClickListener { requestFullScreenAlerts() }
        }
        column.addWithMargin(fullScreenButton, 4)

        return ScrollView(this).apply { addView(column) }
    }

    private fun heading(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 18f
    }

    private fun subheading(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 15f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    /**
     * A bordered block with a title and two fields side by side, with a hint underneath.
     * Returns the left and the right input.
     */
    private fun addPairBlock(
        column: LinearLayout,
        title: String,
        leftLabel: String,
        rightLabel: String,
        hint: String,
        numeric: Boolean = true,
    ): Pair<EditText, EditText> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor(BLOCK_BORDER))
            }
        }
        card.addView(subheading(title))
        val (leftColumn, leftInput) = labeledInput(leftLabel, numeric)
        val (rightColumn, rightInput) = labeledInput(rightLabel, numeric)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(
            leftColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) },
        )
        row.addView(rightColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addWithMargin(row, 8)
        card.addWithMargin(TextView(this).apply {
            text = hint
            textSize = 11f
        }, 6)
        column.addWithMargin(card, 20)
        return leftInput to rightInput
    }

    private fun labeledInput(label: String, numeric: Boolean): Pair<LinearLayout, EditText> {
        val input = EditText(this).apply {
            setSingleLine(true)
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = label
                textSize = 12f
            })
            addView(input)
        }
        return box to input
    }

    private fun addInput(column: LinearLayout, label: String, numeric: Boolean = false): EditText {
        column.addWithMargin(TextView(this).apply {
            text = label
            textSize = 13f
        }, 12)
        val input = EditText(this).apply {
            setSingleLine(true)
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
        }
        column.addWithMargin(input, 0)
        return input
    }

    private fun LinearLayout.addWithMargin(view: View, topDp: Int) {
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        params.topMargin = dp(topDp)
        addView(view, params)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- actions

    private fun loadSettingsIntoInputs() {
        val config = store.loadConfig()
        updatingUi = true
        autoSwitch.isChecked = config.autoEnabled
        updatingUi = false
        intervalInput.setText(config.intervalMinutes.toString())
        reminderInput.setText(config.reminderMinutes.toString())
        fastBeforeMinutesInput.setText(config.fastBeforeMinutes.toString())
        fastBeforeIntervalInput.setText(config.fastBeforeInterval.toString())
        fastEndMinutesInput.setText(config.fastEndMinutes.toString())
        fastEndIntervalInput.setText(config.fastEndInterval.toString())
        startInput.setText(config.activeStart)
        endInput.setText(config.activeEnd)
        groupInput.setText(config.group)
    }

    /** The Auto check switch takes effect at once; the other settings need "Save settings". */
    private fun applyAutoToggle(enabled: Boolean) {
        store.saveConfig(store.loadConfig().copy(autoEnabled = enabled))
        Scheduler.scheduleNext(this)
        render()
    }

    private fun saveSettings() {
        val group = groupInput.text.toString().trim()
        val interval = intervalInput.text.toString().trim().toIntOrNull()
        val reminder = reminderInput.text.toString().trim().toIntOrNull()
        val start = startInput.text.toString().trim()
        val end = endInput.text.toString().trim()

        if (group.isEmpty()) {
            toast("Group must not be empty")
            return
        }
        if (interval == null || interval !in MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES) {
            toast("Interval must be between $MIN_INTERVAL_MINUTES and $MAX_INTERVAL_MINUTES minutes")
            return
        }
        if (reminder == null || reminder !in MIN_REMINDER_MINUTES..MAX_REMINDER_MINUTES) {
            toast("Reminder must be between $MIN_REMINDER_MINUTES and $MAX_REMINDER_MINUTES minutes")
            return
        }
        val fastBeforeMinutes = checkedNumber(fastBeforeMinutesInput, "Minutes before the outage", MIN_FAST_MINUTES..MAX_FAST_MINUTES) ?: return
        val fastBeforeInterval = checkedNumber(fastBeforeIntervalInput, "Interval before the outage", MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES) ?: return
        val fastEndMinutes = checkedNumber(fastEndMinutesInput, "Last minutes of the outage", MIN_FAST_MINUTES..MAX_FAST_MINUTES) ?: return
        val fastEndInterval = checkedNumber(fastEndIntervalInput, "Interval at the end of the outage", MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES) ?: return
        val startMinute = if (start.isEmpty()) null else parseClock(start)
        val endMinute = if (end.isEmpty()) null else parseClock(end)
        val validHours = (start.isEmpty() && end.isEmpty()) || (startMinute != null && endMinute != null)
        if (!validHours) {
            toast("Set both active hours as HH:MM, or leave both empty")
            return
        }

        val previous = store.loadConfig()
        store.saveConfig(
            AppConfig(
                group = group,
                autoEnabled = autoSwitch.isChecked,
                intervalMinutes = interval,
                activeStart = startMinute?.let { formatMinutes(it) } ?: "",
                activeEnd = endMinute?.let { formatMinutes(it) } ?: "",
                reminderMinutes = reminder,
                fastBeforeMinutes = fastBeforeMinutes,
                fastBeforeInterval = fastBeforeInterval,
                fastEndMinutes = fastEndMinutes,
                fastEndInterval = fastEndInterval,
            ),
        )
        // Another group has a different schedule, so the saved one no longer applies.
        if (group != previous.group) store.saveState(AppState())
        Scheduler.scheduleNext(this)
        loadSettingsIntoInputs()
        render()
        toast("Settings saved")
    }

    private fun confirmClearSchedule() {
        AlertDialog.Builder(this)
            .setMessage("Clear the saved schedule? The next fetch will report it as updated.")
            .setPositiveButton("Clear") { _, _ -> clearSavedSchedule() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Erases the saved outage times but keeps the saved days, so the next fetch compares with
     * an empty schedule and reports every day as updated. (Dropping the days as well would make
     * the next fetch an initial load, which stays silent.) The reminders already sent are
     * forgotten too, so they can be tested again.
     */
    private fun clearSavedSchedule() {
        val state = store.loadState()
        if (state.days.isEmpty()) {
            toast("No saved schedule yet")
            return
        }
        store.saveState(
            state.copy(
                days = state.days.mapValues { it.value.copy(times = emptyMap()) },
                reminded = emptySet(),
                manual = null,
                note = "",
            ),
        )
        render()
        toast("Saved schedule cleared")
    }

    /** The number in [input] if it is within [range]; otherwise shows a message and returns null. */
    private fun checkedNumber(input: EditText, label: String, range: IntRange): Int? {
        val value = input.text.toString().trim().toIntOrNull()
        if (value == null || value !in range) {
            toast("$label must be between ${range.first} and ${range.last}")
            return null
        }
        return value
    }

    private fun fetch() {
        fetchButton.isEnabled = false
        fetchButton.text = "Fetching..."
        val appContext = applicationContext
        executor.execute {
            Fetcher.run(appContext, manual = true)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                fetchButton.isEnabled = true
                fetchButton.text = FETCH_LABEL
                render()
            }
        }
    }

    private fun openSettingsScreen(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            toast("This screen is not available on your phone")
        }
    }

    private fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        openSettingsScreen(intent)
    }

    private fun requestBatteryExemption() {
        openSettingsScreen(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
        )
    }

    private fun requestExactAlarms() {
        if (Build.VERSION.SDK_INT >= 31) {
            openSettingsScreen(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")),
            )
        }
    }

    private fun requestFullScreenAlerts() {
        if (Build.VERSION.SDK_INT >= 34) {
            openSettingsScreen(
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")),
            )
        }
    }

    // ---------------------------------------------------------------- rendering

    private fun render() {
        val state = store.loadState()
        val config = store.loadConfig()
        val today = LocalDate.now(KYIV).toString()
        val days = state.days.filterKeys { it >= today }
        val marks = state.manual?.marks ?: emptyMap()

        scheduleView.text = if (days.isEmpty()) {
            "No schedule yet. Tap \"$FETCH_LABEL\"."
        } else {
            val rendered = renderDays(days, marks, ZonedDateTime.now(KYIV))
            withMarkStyles(rendered.text, rendered.pastRanges)
        }

        statusView.text = listOf(manualFetchLine(state), autoFetchLine(state)).joinToString("\n")
        autoSummaryView.text = autoCheckSummary(config)
        autoSummaryView.setTextColor(Color.parseColor(if (config.autoEnabled) GREEN else GREY))
        val nextAuto = nextAutoCheckLine(state, config)
        nextAutoView.text = nextAuto.orEmpty()
        nextAutoView.setTextColor(Color.parseColor(GREEN))
        nextAutoView.visibility = if (nextAuto == null) View.GONE else View.VISIBLE

        renderBanner(state.manual)
        renderPermissions()
    }

    private fun manualFetchLine(state: AppState): String {
        val manual = state.manual ?: return "Last manual fetch: never"
        val failed = if (manual.kind == ManualKind.ERROR) " (failed)" else ""
        return "Last manual fetch: " + stampFormat.format(Instant.ofEpochMilli(manual.atMillis)) + failed
    }

    private fun autoFetchLine(state: AppState): String {
        if (state.lastAutoMillis == 0L) return "Last auto fetch: never"
        val failed = state.lastAutoError?.let { " (failed: $it)" } ?: ""
        return "Last auto fetch: " + stampFormat.format(Instant.ofEpochMilli(state.lastAutoMillis)) + failed
    }

    private fun autoCheckSummary(config: AppConfig): String {
        if (!config.autoEnabled) return "Auto check: off"
        val window = config.activeWindow()
        val hours = if (window == null) {
            "around the clock"
        } else {
            "${formatMinutes(window.startMinute)}-${formatMinutes(window.endMinute)} (Kyiv time)"
        }
        return "Auto check: every ${config.intervalMinutes} min, $hours"
    }

    /**
     * Estimated time of the next automatic check: the last one plus the interval, moved to the
     * start of the active window if it falls outside it. Null when automatic checks are off.
     */
    private fun nextAutoCheckLine(state: AppState, config: AppConfig): String? {
        if (!config.autoEnabled) return null
        val now = ZonedDateTime.now(KYIV)
        val window = config.activeWindow()
        val base = if (state.lastAutoMillis == 0L) now else Instant.ofEpochMilli(state.lastAutoMillis).atZone(KYIV)
        var next = nextCheckAt(base, config.intervalMinutes, window, fastPlanFor(state, base.toLocalDate(), config))
        // The estimate is already in the past (late alarm or changed settings): count from now.
        if (next.isBefore(now)) {
            next = nextCheckAt(now, config.intervalMinutes, window, fastPlanFor(state, now.toLocalDate(), config))
        }
        val format = if (next.toLocalDate() == now.toLocalDate()) clockFormat else stampFormat
        return "Next auto check: " + format.format(next) + " (Kyiv time)"
    }

    private fun renderBanner(manual: ManualResult?) {
        if (manual == null) {
            bannerView.visibility = View.GONE
            return
        }
        val time = timeFormat.format(Instant.ofEpochMilli(manual.atMillis))
        val colors = when (manual.kind) {
            ManualKind.CHANGED -> Pair("#1F3A24", "#9BD8A6")
            ManualKind.SAME -> Pair("#2D2D2D", "#C8C8C8")
            ManualKind.ERROR -> Pair("#3D2220", "#F2A9A3")
        }
        bannerView.text = "${manual.text} ($time)"
        bannerView.setBackgroundColor(Color.parseColor(colors.first))
        bannerView.setTextColor(Color.parseColor(colors.second))
        bannerView.visibility = View.VISIBLE
    }

    private fun renderPermissions() {
        val notificationsOk = Notifier.canNotify(this)
        val batteryOk = getSystemService(PowerManager::class.java)!!.isIgnoringBatteryOptimizations(packageName)
        val alarmsOk = Scheduler.canScheduleExact(this)
        val fullScreenOk = Notifier.canUseFullScreen(this)
        permissionsView.text = listOf(
            "Notifications: " + (if (notificationsOk) "allowed" else "blocked, no alerts will be shown"),
            "Battery: " + (if (batteryOk) "unrestricted" else "optimized, checks may be delayed"),
            "Exact alarms: " + (if (alarmsOk) "allowed" else "not allowed, checks may be late"),
            "Full-screen alerts: " + (if (fullScreenOk) "allowed" else "not allowed, reminders show only as a notification"),
        ).joinToString("\n")
        notificationsButton.visibility = if (notificationsOk) View.GONE else View.VISIBLE
        batteryButton.visibility = if (batteryOk) View.GONE else View.VISIBLE
        alarmsButton.visibility = if (alarmsOk) View.GONE else View.VISIBLE
        fullScreenButton.visibility = if (fullScreenOk) View.GONE else View.VISIBLE
    }

    /**
     * Turns the NEW / UPDATED tags in [text] into small coloured labels and strikes through
     * the [pastRanges] of blocks that are already over.
     */
    private fun withMarkStyles(text: String, pastRanges: List<IntRange>): CharSequence {
        val spannable = SpannableString(text)
        for (range in pastRanges) {
            spannable.setSpan(StrikethroughSpan(), range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            spannable.setSpan(
                ForegroundColorSpan(Color.parseColor(GREY)),
                range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        for ((tag, colors) in MARK_STYLES) {
            var from = text.indexOf(tag)
            while (from >= 0) {
                val to = from + tag.length
                spannable.setSpan(
                    BackgroundColorSpan(Color.parseColor(colors.first)),
                    from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                spannable.setSpan(
                    ForegroundColorSpan(Color.parseColor(colors.second)),
                    from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                from = text.indexOf(tag, to)
            }
        }
        return spannable
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val FETCH_LABEL = "Fetch now"
        const val REQUEST_NOTIFICATIONS = 1
        const val REFRESH_MS = 5_000L
        const val GREEN = "#3FAE4A"
        const val GREY = "#9E9E9E"
        const val GREEN_TRACK = "#2E6B36"
        const val GREY_TRACK = "#4A4A4A"
        const val BLOCK_BORDER = "#6B6B6B"
        const val FAST_BLOCK_HINT = "0 minutes = off. Minutes 1-180, interval 1-120."

        // Tags as produced by renderDays: the label wrapped in non-breaking spaces.
        val MARK_STYLES = listOf(
            "\u00A0NEW\u00A0" to Pair("#1F3A24", "#9BD8A6"),
            "\u00A0UPDATED\u00A0" to Pair("#3A331A", "#E6C86E"),
        )
    }
}
