package dev.powerschedule

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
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
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(KYIV)

    private lateinit var fetchButton: Button
    private lateinit var statusView: TextView
    private lateinit var scheduleView: TextView
    private lateinit var bannerView: TextView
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

        statusView = TextView(this).apply { textSize = 14f }
        column.addWithMargin(statusView, 8)

        scheduleView = TextView(this).apply { textSize = 16f }
        column.addWithMargin(scheduleView, 16)

        fetchButton = Button(this).apply {
            text = FETCH_LABEL
            setOnClickListener { fetch() }
        }
        column.addWithMargin(fetchButton, 20)

        // Result of the last fetch: green = changed, grey = no changes, red = failed.
        bannerView = TextView(this).apply {
            textSize = 14f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        column.addWithMargin(bannerView, 10)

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
            Fetcher.run(Store(appContext))
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                fetchButton.isEnabled = true
                fetchButton.text = FETCH_LABEL
                render()
            }
        }
    }

    private fun render() {
        val state = store.loadState()
        val today = LocalDate.now(KYIV).toString()
        val days = state.days.filterKeys { it >= today }
        val marks = state.manual?.marks ?: emptyMap()

        scheduleView.text = if (days.isEmpty()) {
            "No schedule yet. Tap \"$FETCH_LABEL\"."
        } else {
            withMarkStyles(renderDays(days, KYIV, marks))
        }

        statusView.text = if (state.lastSuccessMillis == 0L) {
            "Last fetch: never"
        } else {
            "Last fetch: " + stampFormat.format(Instant.ofEpochMilli(state.lastSuccessMillis))
        }

        renderBanner(state.manual)
    }

    private fun renderBanner(manual: ManualResult?) {
        if (manual == null) {
            bannerView.visibility = View.GONE
            return
        }
        val colors = when (manual.kind) {
            ManualKind.CHANGED -> Pair("#1F3A24", "#9BD8A6")
            ManualKind.SAME -> Pair("#2D2D2D", "#C8C8C8")
            ManualKind.ERROR -> Pair("#3D2220", "#F2A9A3")
        }
        val time = timeFormat.format(Instant.ofEpochMilli(manual.atMillis))
        bannerView.text = "${manual.text} ($time)"
        bannerView.setBackgroundColor(Color.parseColor(colors.first))
        bannerView.setTextColor(Color.parseColor(colors.second))
        bannerView.visibility = View.VISIBLE
    }

    /** Turns the NEW / UPDATED tags in [text] into small coloured labels. */
    private fun withMarkStyles(text: String): CharSequence {
        val spannable = SpannableString(text)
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

        // Tags as produced by renderDays: the label wrapped in non-breaking spaces.
        val MARK_STYLES = listOf(
            "\u00A0NEW\u00A0" to Pair("#1F3A24", "#9BD8A6"),
            "\u00A0UPDATED\u00A0" to Pair("#3A331A", "#E6C86E"),
        )
    }
}
