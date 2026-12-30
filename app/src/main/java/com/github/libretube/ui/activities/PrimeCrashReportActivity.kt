package com.github.libretube.ui.activities

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * PrimeTube: shows the last crash on screen - designed to run in a dedicated
 * `:crash` process so it survives even when the main process died during
 * startup. Launched straight from [com.github.libretube.util.ExceptionHandler]
 * when an uncaught exception happens, so users WITHOUT adb (or with no PC)
 * can simply screenshot the screen and share the real stack trace.
 */
class PrimeCrashReportActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val freshTrace = intent?.getStringExtra(EXTRA_TRACE).orEmpty()
        val savedTrace = runCatching {
            com.github.libretube.helpers.PreferenceHelper.getErrorLog()
        }.getOrDefault("")
        val trace = when {
            freshTrace.isNotBlank() -> freshTrace
            savedTrace.isNotBlank() -> savedTrace
            else -> "No crash trace was recorded (the app may have been killed by the system)."
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0E14"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        val title = TextView(this).apply {
            text = "PrimeTube - crash report"
            setTextColor(Color.parseColor("#FF5E7E"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(title)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val body = TextView(this).apply {
            text = trace
            setTextColor(Color.parseColor("#D7DBE3"))
            textSize = 8f
            typeface = Typeface.MONOSPACE
            setPadding(dp(4), dp(4), dp(4), dp(8))
            setTextIsSelectable(true)
        }
        scroll.addView(body)
        root.addView(scroll)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(4))
        }
        val restart = Button(this).apply {
            text = "Restart app"
            setOnClickListener {
                val launch = packageManager.getLaunchIntentForPackage(packageName)
                launch?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                runCatching { startActivity(launch) }
                finish()
            }
        }
        val close = Button(this).apply {
            text = "Close"
            setOnClickListener { finishAffinity() }
        }
        buttons.addView(restart)
        buttons.addView(close)
        root.addView(buttons)

        setContentView(root)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_TRACE = "prime_crash_trace"
    }
}
