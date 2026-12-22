package com.example.razornav.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.graphics.toColorInt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.razornav.data.SettingsManager
import com.example.razornav.phone.PhoneNavigationActivity
import com.example.razornav.phone.PhoneUi

/**
 * One-time first-launch welcome screen. It matches kite-maps's calm,
 * zero-account style and explains what stays on the phone and what leaves it.
 * No Google Sign-In or Play Services call is made here.
 */
class WelcomeActivity : ComponentActivity() {

    private lateinit var settingsManager: SettingsManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsManager = SettingsManager(applicationContext)

        var openDataOnly = settingsManager.isOpenDataOnlyEnabled
        var liveWazeReports = settingsManager.isLiveWazeReportsEnabled

        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(PhoneUi.COLOR_BG.toColorInt())
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(30), dp(22), dp(24))
        }
        scroll.addView(content)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }

        content.addView(TextView(this).apply {
            text = "Welcome to RazorNav"
            setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        content.addView(TextView(this).apply {
            text = "Maps, cameras and turn-by-turn directions with no account and no tracking."
            setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, dp(8), 0, dp(18))
        })

        content.addView(infoCard(
            title = "Stays on this phone",
            body = "Saved places, settings and the road camera cache stay on this phone. RazorNav never asks for an account."
        ))
        content.addView(infoCard(
            title = "Leaves this phone",
            body = "Map tiles come from OpenFreeMap. Roads, speed cameras and DeFlock plate readers come from Overpass. If Live Waze reports is on, anonymous Waze requests fetch alerts, traffic and cameras."
        ))

        val wazeSwitch = createSwitch()
        val openSwitch = createSwitch().apply {
            isChecked = openDataOnly
        }
        val openRow = toggleRow(
            title = "Use without Google",
            subtitle = "Skip Google-backed services. Use OpenFreeMap, Overpass and DeFlock only.",
            toggle = openSwitch
        )
        content.addView(openRow)

        val wazeSubtitle = TextView(this).apply {
            setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(3), 0, 0)
        }
        val wazeRow = toggleRow(
            title = "Live Waze reports",
            subtitleView = wazeSubtitle,
            toggle = wazeSwitch
        )
        content.addView(wazeRow)

        fun refreshWazeRow() {
            wazeSwitch.isChecked = liveWazeReports && !openDataOnly
            wazeSwitch.isEnabled = !openDataOnly
            wazeRow.alpha = if (openDataOnly) 0.5f else 1f
            wazeSubtitle.text = if (openDataOnly) {
                "Off while Use without Google is on. No Waze requests are sent."
            } else {
                "Anonymous Waze alerts and cameras. Off sends no Waze requests."
            }
        }
        refreshWazeRow()

        openSwitch.setOnCheckedChangeListener { _, value ->
            openDataOnly = value
            refreshWazeRow()
        }
        wazeSwitch.setOnCheckedChangeListener { _, value ->
            liveWazeReports = value
            refreshWazeRow()
        }

        val startButton = TextView(this).apply {
            text = "Get started"
            gravity = Gravity.CENTER
            setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = PhoneUi.roundedBackground(this@WelcomeActivity, PhoneUi.COLOR_BLUE, 28)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            setOnClickListener {
                settingsManager.completeWelcome(
                    openDataOnly = openDataOnly,
                    liveWazeReports = liveWazeReports
                )
                startActivity(Intent(this@WelcomeActivity, PhoneNavigationActivity::class.java))
                finish()
            }
        }
        content.addView(startButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(54)
        ).apply { topMargin = dp(22) })

        content.addView(TextView(this).apply {
            text = "You can change both switches any time in Settings."
            setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        })

        setContentView(scroll)
    }

    private fun infoCard(title: String, body: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = PhoneUi.roundedBackground(this@WelcomeActivity, PhoneUi.COLOR_CARD, 18)
            val dp = { value: Int -> PhoneUi.dp(this@WelcomeActivity, value) }
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            addView(TextView(this@WelcomeActivity).apply {
                text = title
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@WelcomeActivity).apply {
                text = body
                setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(6), 0, 0)
            })
        }

    private fun toggleRow(
        title: String,
        subtitle: String? = null,
        subtitleView: TextView? = null,
        toggle: Switch
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = PhoneUi.roundedBackground(this@WelcomeActivity, PhoneUi.COLOR_CARD, 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            val column = LinearLayout(this@WelcomeActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            column.addView(TextView(this@WelcomeActivity).apply {
                text = title
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            if (subtitleView != null) {
                column.addView(subtitleView)
            } else if (subtitle != null) {
                column.addView(TextView(this@WelcomeActivity).apply {
                    text = subtitle
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(0, dp(3), 0, 0)
                })
            }
            addView(column)
            addView(toggle, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(10) })
        }
    }

    private fun createSwitch(): Switch = Switch(this).apply {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked))
        thumbTintList = ColorStateList(
            states,
            intArrayOf("#FFFFFF".toColorInt(), "#94A3B8".toColorInt())
        )
        trackTintList = ColorStateList(
            states,
            intArrayOf(PhoneUi.COLOR_BLUE_BRIGHT.toColorInt(), "#2A2A2A".toColorInt())
        )
    }
}
