package dev.powerschedule

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.Chronometer
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Full-screen outage reminder, shown over the lock screen. It stays until the person
 * dismisses it and closes itself when the outage starts. If the schedule changes and the
 * outage is no longer at this time, it says so instead of counting down.
 */
class ReminderActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var key: String
    private var startAtMillis = 0L
    private var outdated = false

    private lateinit var titleView: TextView
    private lateinit var countdownView: Chronometer
    private lateinit var captionView: TextView

    private val check = object : Runnable {
        override fun run() {
            checkStillValid()
            if (!isFinishing) handler.postDelayed(this, CHECK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        val key = intent.getStringExtra(EXTRA_KEY)
        startAtMillis = intent.getLongExtra(EXTRA_START_AT, 0L)
        if (key == null || System.currentTimeMillis() >= startAtMillis) {
            finish()
            return
        }
        this.key = key
        val start = intent.getIntExtra(EXTRA_START, 0)
        val end = intent.getIntExtra(EXTRA_END, 0)
        setContentView(buildView(start, end))
        countdownView.base = SystemClock.elapsedRealtime() + (startAtMillis - System.currentTimeMillis())
        countdownView.isCountDown = true
        countdownView.start()
        // The first check waits: the state with this reminder is saved just after it is posted.
        handler.postDelayed(check, FIRST_CHECK_MS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun checkStillValid() {
        if (System.currentTimeMillis() >= startAtMillis) {
            Notifier.cancelReminder(this, key)
            finish()
            return
        }
        if (!outdated && key !in Store(applicationContext).loadState().reminded) markOutdated()
    }

    private fun markOutdated() {
        outdated = true
        countdownView.stop()
        countdownView.visibility = View.GONE
        titleView.text = "Outdated alert"
        titleView.setTextColor(Color.parseColor(GREY))
        captionView.text = "The schedule was updated: there is no outage at this time any more."
    }

    private fun dismiss() {
        Notifier.cancelReminder(this, key)
        finish()
    }

    private fun openApp() {
        Notifier.cancelReminder(this, key)
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun buildView(start: Int, end: Int): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor(BACKGROUND))
            setPadding(dp(24), dp(64), dp(24), dp(32))
        }
        root.addView(
            TextView(this).apply {
                text = "\u26A1"
                textSize = 56f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(RED))
                }
            },
            LinearLayout.LayoutParams(dp(120), dp(120)),
        )
        titleView = TextView(this).apply {
            text = "Power outage at ${formatMinutes(start)}"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(RED_TEXT))
        }
        root.addView(titleView, wrapContent(top = 32))
        countdownView = Chronometer(this).apply {
            textSize = 72f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        root.addView(countdownView, wrapContent(top = 24))
        captionView = TextView(this).apply {
            text = "until the outage starts"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(GREY))
        }
        root.addView(captionView, wrapContent(top = 4))
        root.addView(
            TextView(this).apply {
                text = "${formatMinutes(start)}-${formatMinutes(end)}"
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(LIGHT))
            },
            wrapContent(top = 24),
        )
        root.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        root.addView(
            Button(this).apply {
                text = "Open app"
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(Color.parseColor(RED))
                }
                setOnClickListener { openApp() }
            },
            wrapContent(top = 0),
        )
        root.addView(
            Button(this).apply {
                text = "Dismiss"
                setTextColor(Color.parseColor(LIGHT))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), Color.parseColor(GREY))
                }
                setOnClickListener { dismiss() }
            },
            wrapContent(top = 12),
        )
        return root
    }

    private fun wrapContent(top: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(top) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_KEY = "key"
        const val EXTRA_START_AT = "start_at"
        const val EXTRA_START = "start"
        const val EXTRA_END = "end"

        private const val FIRST_CHECK_MS = 5_000L
        private const val CHECK_MS = 2_000L
        private const val BACKGROUND = "#121212"
        private const val RED = "#D32F2F"
        private const val RED_TEXT = "#FF6B6B"
        private const val GREY = "#9E9E9E"
        private const val LIGHT = "#E0E0E0"
    }
}
