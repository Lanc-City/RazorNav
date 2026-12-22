package com.example.razornav.alerts

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import com.example.razornav.data.SettingsManager
import kotlin.math.roundToInt

class SpeedAlertEngine(
    private val carContext: CarContext,
    private val settingsManager: SettingsManager = SettingsManager(carContext),
    private val cooldownMs: Long = 10_000L
) : AlertEngine {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isReleased: Boolean = false
    private var toneGenerator: ToneGenerator? = createToneGenerator()

    private var lastSpeedAlertMs: Long = 0L
    private val lastTypeAlertMs = mutableMapOf<AlertType, Long>()

    private fun createToneGenerator(): ToneGenerator? {
        if (isReleased) return null
        val streams = intArrayOf(
            AudioManager.STREAM_NOTIFICATION,
            AudioManager.STREAM_ALARM,
            AudioManager.STREAM_MUSIC
        )
        for (stream in streams) {
            val tg = runCatching { ToneGenerator(stream, 90) }.getOrNull()
            if (tg != null) return tg
        }
        return null
    }

    override fun evaluateSpeed(currentSpeedMph: Double, speedLimitMph: Double?) {
        val limit = speedLimitMph ?: return
        if (limit <= 0.0 || !settingsManager.isSpeedAlertEnabled) return

        val thresholdMph = settingsManager.speedAlertThresholdMph.toDouble()
        if (currentSpeedMph <= limit + thresholdMph) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastSpeedAlertMs < cooldownMs) return
        lastSpeedAlertMs = now

        triggerAlert(
            type = AlertType.SPEED_LIMIT,
            message = "Speed ${currentSpeedMph.roundToInt()} mph (Limit ${limit.roundToInt()} mph)",
            playChime = true
        )
    }

    override fun triggerAlert(type: AlertType, message: String, playChime: Boolean) {
        if (isReleased) return
        val now = SystemClock.elapsedRealtime()
        val minIntervalMs = when (type) {
            AlertType.SPEED_LIMIT -> cooldownMs
            AlertType.SCHOOL_ZONE, AlertType.RAILROAD_CROSSING -> 20_000L
            AlertType.TRAFFIC_FLOW -> 45_000L
            AlertType.LIGHT_TRAFFIC -> 60_000L
            AlertType.HAZARD, AlertType.ROAD_ALERT -> 25_000L
        }

        if (type != AlertType.SPEED_LIMIT) {
            val prev = lastTypeAlertMs[type] ?: 0L
            if (now - prev < minIntervalMs) return
            lastTypeAlertMs[type] = now
        }

        mainHandler.post {
            if (isReleased) return@post
            try {
                CarToast.makeText(carContext, message, CarToast.LENGTH_SHORT).show()
            } catch (_: Exception) {
            }
            if (playChime) {
                playAlertChime(type)
            }
        }
    }

    override fun resetCooldowns() {
        lastSpeedAlertMs = 0L
        lastTypeAlertMs.clear()
    }

    private fun playAlertChime(type: AlertType) {
        if (isReleased) return
        val tg = toneGenerator ?: createToneGenerator()?.also { toneGenerator = it } ?: return

        val tone = when (type) {
            AlertType.SPEED_LIMIT -> ToneGenerator.TONE_PROP_BEEP2
            AlertType.RAILROAD_CROSSING -> ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD
            AlertType.SCHOOL_ZONE -> ToneGenerator.TONE_PROP_BEEP
            AlertType.TRAFFIC_FLOW, AlertType.LIGHT_TRAFFIC, AlertType.HAZARD, AlertType.ROAD_ALERT -> ToneGenerator.TONE_PROP_PROMPT
        }

        runCatching { tg.startTone(tone, 220) }
        if (type == AlertType.SPEED_LIMIT || type == AlertType.RAILROAD_CROSSING) {
            mainHandler.postDelayed({
                if (!isReleased) {
                    runCatching { toneGenerator?.startTone(tone, 220) }
                }
            }, 260L)
        }
    }

    override fun release() {
        isReleased = true
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { toneGenerator?.release() }
        toneGenerator = null
    }
}