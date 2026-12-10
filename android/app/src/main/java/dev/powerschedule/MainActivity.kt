package dev.powerschedule

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var store: Store
    private val executor = Executors.newSingleThreadExecutor()
    private val stampFormat = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss").withZone(KYIV)

    private lateinit var fetchButton: Button
    private lateinit var statusView: TextView
    private lateinit var scheduleView: TextView
    private lateinit var groupInput: EditText
    private lateinit var debugKeyInput: EditText
    private lateinit var timeInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setContentView(buildUi())
        loadSettingsIntoInputs()
        render()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private fun buildUi(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        column.addWithMargin(TextView(this).apply {
            text = "Power schedule"
            textSize = 22f
        }, 0)

        fetchButton = Button(this).apply {
            text = FETCH_LABEL
            setOnClickListener { fetch() }
        }
        column.addWithMargin(fetchButton, 12)

        statusView = TextView(this).apply { textSize = 14f }
        column.addWithMargin(statusView, 8)

        scheduleView = TextView(this).apply { textSize = 16f }
        column.addWithMargin(scheduleView, 16)

        column.addWithMargin(TextView(this).apply {
            text = "Settings"
            textSize = 18f
        }, 32)
        groupInput = addInput(column, "Group (subqueue), e.g. 1.2")
        debugKeyInput = addInput(column, "x-debug-key header")
        timeInput = addInput(column, "time query parameter")

        column.addWithMargin(Button(this).apply {
            text = "Save settings"
            setOnClickListener { saveSettings() }
        }, 12)

        return ScrollView(this).apply { addView(column) }
    }

    private fun addInput(column: LinearLayout, label: String): EditText {
        column.addWithMargin(TextView(this).apply {
            text = label
            textSize = 13f
        }, 12)
        val input = EditText(this).apply { setSingleLine(true) }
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

    private fun loadSettingsIntoInputs() {
        val config = store.loadConfig()
        groupInput.setText(config.group)
        debugKeyInput.setText(config.debugKey)
        timeInput.setText(config.timeParam)
    }

    private fun saveSettings() {
        val group = groupInput.text.toString().trim()
        if (group.isEmpty()) {
            toast("Group must not be empty")
            return
        }
        val previous = store.loadConfig()
        val config = AppConfig(
            group = group,
            debugKey = debugKeyInput.text.toString().trim().ifEmpty { DEFAULT_DEBUG_KEY },
            timeParam = timeInput.text.toString().trim().ifEmpty { DEFAULT_TIME_PARAM },
        )
        store.saveConfig(config)
        // Another group has a different schedule, so the saved one no longer applies.
        if (group != previous.group) store.saveState(AppState())
        loadSettingsIntoInputs()
        render()
        toast("Settings saved")
    }

    private fun fetch() {
        fetchButton.isEnabled = false
        fetchButton.text = "Fetching..."
        val appContext = applicationContext
        executor.execute {
            val error = Fetcher.run(Store(appContext))
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                fetchButton.isEnabled = true
                fetchButton.text = FETCH_LABEL
                render()
                toast(if (error == null) "Schedule updated" else "Fetch failed")
            }
        }
    }

    private fun render() {
        val state = store.loadState()
        val today = LocalDate.now(KYIV).toString()
        val days = state.days.filterKeys { it >= today }.toSortedMap()

        scheduleView.text = if (days.isEmpty()) {
            "No schedule yet. Tap \"$FETCH_LABEL\"."
        } else {
            days.entries.joinToString("\n\n") { (day, entry) ->
                dayHeader(day, entry.published, KYIV) + "\n" + formatSchedule(entry.times)
            }
        }

        val lines = ArrayList<String>()
        lines.add(
            if (state.lastSuccessMillis == 0L) {
                "Last updated: never"
            } else {
                "Last updated: " + stampFormat.format(Instant.ofEpochMilli(state.lastSuccessMillis))
            },
        )
        if (state.note.isNotEmpty()) lines.add(state.note)
        state.lastError?.let { lines.add("Last error: $it") }
        statusView.text = lines.joinToString("\n")
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val FETCH_LABEL = "Fetch now"
    }
}
