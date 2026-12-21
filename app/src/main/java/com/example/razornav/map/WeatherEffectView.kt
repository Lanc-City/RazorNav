package com.example.razornav.map

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.withSave
import androidx.core.view.isVisible
import kotlin.math.cos
import kotlin.math.sin

class WeatherEffectView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Condition { CLEAR, RAIN, SNOW, FOG, THUNDERSTORM, HAIL }

    private var condition: Condition = Condition.CLEAR
    private var darkMode: Boolean = false
    private var lastFrameMs: Long = 0L

    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val dropBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dropRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f }
    private val dropHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dripTrailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val mistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fogPaint = Paint()

    init {
        isClickable = false
        isFocusable = false
        isVisible = false
        applyPaletteForTheme()
    }

    fun setDarkMode(isDark: Boolean) {
        darkMode = isDark
        applyPaletteForTheme()
        if (isVisible && condition != Condition.CLEAR) {
            invalidate()
        }
    }

    private fun applyPaletteForTheme() {
        rainPaint.strokeWidth = if (darkMode) 1.8f else 2.0f
        fogPaint.color = if (darkMode) Color.argb(32, 148, 163, 184) else Color.argb(18, 148, 163, 184)
    }

    fun setCondition(newCondition: Condition) {
        condition = newCondition
        isVisible = condition != Condition.CLEAR
        lastFrameMs = 0L
        if (isVisible) {
            invalidate()
        }
    }

    @Suppress("unused")
    fun getCondition(): Condition = condition

    private fun hashFloat(seed: Int): Float {
        var n = seed
        n = (n shl 13) xor n
        val m = (n * (n * n * 15731 + 789221) + 1376312589) and 0x7fffffff
        return m.toFloat() / 0x7fffffff.toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isVisible || condition == Condition.CLEAR || width == 0 || height == 0) return

        val w = width.toFloat()
        val h = height.toFloat()
        val elapsedSec = (SystemClock.uptimeMillis() % 100_000L) / 1000f

        when (condition) {
            Condition.CLEAR -> Unit
            Condition.FOG -> drawFog(canvas, w, h, elapsedSec)
            Condition.RAIN -> drawRainAndSplashes(canvas, w, h, elapsedSec, isStorm = false)
            Condition.THUNDERSTORM -> {
                drawLightningFlash(canvas, w, h, elapsedSec)
                drawRainAndSplashes(canvas, w, h, elapsedSec, isStorm = true)
            }
            Condition.SNOW -> drawSnow(canvas, w, h, elapsedSec)
            Condition.HAIL -> drawHail(canvas, w, h, elapsedSec)
        }

        if (isAttachedToWindow && isVisible && condition != Condition.CLEAR) {
            val current = SystemClock.uptimeMillis()
            if (current - lastFrameMs >= 16L) {
                lastFrameMs = current
                postInvalidateOnAnimation()
            } else {
                postOnAnimationDelayed({
                    if (isAttachedToWindow && isVisible && condition != Condition.CLEAR) {
                        invalidate()
                    }
                }, 16L)
            }
        }
    }

    private fun drawRainAndSplashes(canvas: Canvas, w: Float, h: Float, elapsedSec: Float, isStorm: Boolean) {
        if (darkMode || isStorm) canvas.drawRect(0f, 0f, w, h, fogPaint)

        val streakCount = if (isStorm) 190 else 140
        val windDx = if (isStorm) -340f else -210f
        val slantFactor = if (isStorm) 0.34f else 0.22f

        for (i in 0 until streakCount) {
            val tier = i % 3
            val speedY = (1350f + tier * 300f) + (i % 7) * (95f + tier * 15f)
            val lengthY = (18f + tier * 6f) + (i % 4) * 3.5f
            val alpha = (if (darkMode) 55 else 65) + tier * 30

            rainPaint.color = if (darkMode) Color.argb(alpha, 224, 242, 254) else Color.argb(alpha, 51, 65, 85)
            rainPaint.strokeWidth = if (tier == 2) 2.0f else 1.45f

            val x = ((((i * 137) % width) + elapsedSec * windDx) % w + w) % w
            val y = ((((i * 89) % height) + elapsedSec * speedY) % (h + lengthY) + (h + lengthY)) % (h + lengthY) - lengthY
            canvas.drawLine(x, y, x - lengthY * slantFactor, y + lengthY, rainPaint)
        }

        val dropCount = if (isStorm) 46 else 34
        for (s in 0 until dropCount) {
            val cycleDuration = (if (isStorm) 1.1f else 1.4f) + (s % 5) * 0.35f
            val totalTime = elapsedSec + s * 0.41f
            val cycleIndex = (totalTime / cycleDuration).toInt()
            val progress = (totalTime % cycleDuration) / cycleDuration

            val seedBase = s * 997 + cycleIndex * 7919
            var cx = hashFloat(seedBase) * w
            val cyStart = hashFloat(seedBase + 13) * h

            val normX = (cx / w) - 0.5f
            if (normX in -0.18f..0.18f) cx += if (normX >= 0f) w * 0.14f else -w * 0.14f

            val alphaFactor = when {
                progress < 0.08f -> progress / 0.08f
                progress > 0.72f -> (1f - progress) / 0.28f
                else -> 1f
            }.coerceIn(0f, 1f)

            val slideDist = if (s % 3 == 0 && progress > 0.22f) {
                val sp = (progress - 0.22f) / 0.78f
                sp * sp * (45f + (s % 4) * 18f)
            } else 0f
            val cy = cyStart + slideDist

            val impactBurst = 1f - (progress / 0.15f).coerceIn(0f, 1f)
            val baseRadius = (3.4f + hashFloat(seedBase + 29) * 3.8f) * (1f + impactBurst * 0.25f)

            if (progress < 0.18f) {
                val splashP = progress / 0.18f
                val splashAlpha = ((1f - splashP) * (if (darkMode) 170f else 150f)).toInt().coerceIn(0, 255)
                dropHighlightPaint.color = if (darkMode) Color.argb(splashAlpha, 224, 242, 254) else Color.argb(splashAlpha, 71, 85, 105)
                for (m in 0 until 5) {
                    val angle = (m * 1.25f) + hashFloat(seedBase + m) * 0.6f
                    val dist = baseRadius + splashP * (9f + (m % 3) * 3f)
                    canvas.drawCircle(cx + cos(angle) * dist, cyStart + sin(angle) * dist, (1.5f * (1f - splashP)).coerceAtLeast(0.6f), dropHighlightPaint)
                }
            }

            if (slideDist > 2f) {
                val trailAlpha = (alphaFactor * (if (darkMode) 75f else 65f)).toInt().coerceIn(0, 255)
                dripTrailPaint.strokeWidth = baseRadius * 0.85f
                dripTrailPaint.color = if (darkMode) Color.argb(trailAlpha, 186, 230, 253) else Color.argb(trailAlpha, 100, 116, 139)
                canvas.drawLine(cx, cyStart, cx, cy, dripTrailPaint)
            }

            val bodyAlpha = (alphaFactor * (if (darkMode) 55f else 45f)).toInt().coerceIn(0, 255)
            val rimAlpha = (alphaFactor * (if (darkMode) 135f else 120f)).toInt().coerceIn(0, 255)
            val specAlpha = (alphaFactor * (if (darkMode) 215f else 200f)).toInt().coerceIn(0, 255)

            dropBodyPaint.color = if (darkMode) Color.argb(bodyAlpha, 186, 230, 253) else Color.argb(bodyAlpha, 255, 255, 255)
            dropRimPaint.color = if (darkMode) Color.argb(rimAlpha, 125, 211, 252) else Color.argb(rimAlpha, 71, 85, 105)
            dropHighlightPaint.color = Color.argb(specAlpha, 255, 255, 255)

            canvas.withSave {
                if (slideDist > 1f) scale(0.92f, 1.18f, cx, cy)
                drawCircle(cx, cy, baseRadius, dropBodyPaint)
                drawCircle(cx, cy, baseRadius, dropRimPaint)
            }

            val specOffset = baseRadius * 0.36f
            canvas.drawCircle(cx - specOffset, cy - specOffset, (baseRadius * 0.28f).coerceAtLeast(1.1f), dropHighlightPaint)
        }
    }

    private fun drawLightningFlash(canvas: Canvas, w: Float, h: Float, elapsedSec: Float) {
        val flashIntensity = when (val boltCycle = elapsedSec % 6.5f) {
            in 0.10f..0.18f -> 1f - ((boltCycle - 0.10f) / 0.08f)
            in 0.24f..0.38f -> (1f - ((boltCycle - 0.24f) / 0.14f)) * 0.75f
            else -> 0f
        }
        if (flashIntensity > 0f) {
            val alpha = (flashIntensity * (if (darkMode) 65f else 45f)).toInt().coerceIn(0, 255)
            mistPaint.shader = null
            mistPaint.color = Color.argb(alpha, 224, 242, 254)
            canvas.drawRect(0f, 0f, w, h, mistPaint)
        }
    }

    private fun drawSnow(canvas: Canvas, w: Float, h: Float, elapsedSec: Float) {
        canvas.drawRect(0f, 0f, w, h, fogPaint)

        val frostAlpha = if (darkMode) 36 else 48
        for (c in 0 until 14) {
            val isLeft = c % 2 == 0
            val fx = if (isLeft) hashFloat(c * 31) * (w * 0.26f) else w - hashFloat(c * 31) * (w * 0.26f)
            val fy = h - hashFloat(c * 47) * (h * 0.14f)
            val fr = 16f + hashFloat(c * 71) * 26f
            snowPaint.color = Color.argb(frostAlpha, 240, 249, 255)
            canvas.drawCircle(fx, fy, fr, snowPaint)
        }

        for (i in 0 until 85) {
            val tier = i % 3
            val baseX = ((i * 113) % width).toFloat()
            val fallSpeed = (95f + tier * 55f) + (i % 4) * 25f
            val swayAmp = 10f + tier * 8f
            val sway = sin((elapsedSec * (1.6f + tier * 0.4f) + i).toDouble()).toFloat() * swayAmp
            val x = (((baseX + sway) % width) + width) % width
            val y = ((i * 59f + elapsedSec * fallSpeed) % height)
            val radius = (2.2f + tier * 1.4f) + (i % 3) * 0.8f
            val alpha = (if (darkMode) 125 else 155) + tier * 30

            snowPaint.color = Color.argb(alpha.coerceAtMost(245), 255, 255, 255)
            canvas.drawCircle(x, y, radius, snowPaint)
        }
    }

    private fun drawFog(canvas: Canvas, w: Float, h: Float, elapsedSec: Float) {
        canvas.drawRect(0f, 0f, w, h, fogPaint)

        val baseAlpha = if (darkMode) 48 else 36
        val mistColor = if (darkMode) Color.argb(baseAlpha, 148, 163, 184) else Color.argb(baseAlpha, 226, 232, 240)

        for (b in 0 until 6) {
            val speed = 18f + (b % 3) * 11f
            val dir = if (b % 2 == 0) 1f else -1f
            val bankRadius = (w * 0.34f) + (b % 2) * (w * 0.12f)
            val bx = (((b * 271f + elapsedSec * speed * dir) % (w + bankRadius * 2f)) + (w + bankRadius * 2f)) % (w + bankRadius * 2f) - bankRadius
            val by = if (b < 3) h * 0.16f + b * 24f else h * 0.84f - (b - 3) * 24f

            mistPaint.shader = RadialGradient(
                bx, by, bankRadius,
                mistColor, Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(bx, by, bankRadius, mistPaint)
        }
        mistPaint.shader = null
    }

    private fun drawHail(canvas: Canvas, w: Float, h: Float, elapsedSec: Float) {
        if (darkMode) canvas.drawRect(0f, 0f, w, h, fogPaint)

        for (i in 0 until 95) {
            val speedY = 2100f + (i % 6) * 160f
            val len = 14f + (i % 3) * 5f
            rainPaint.color = if (darkMode) Color.argb(175, 240, 249, 255) else Color.argb(185, 255, 255, 255)
            rainPaint.strokeWidth = 2.6f

            val x = ((((i * 149) % width) + elapsedSec * -280f) % w + w) % w
            val y = ((((i * 97) % height) + elapsedSec * speedY) % (h + len) + (h + len)) % (h + len) - len
            canvas.drawLine(x, y, x - len * 0.18f, y + len, rainPaint)
        }

        for (s in 0 until 26) {
            val cycleDuration = 0.65f + (s % 4) * 0.15f
            val totalTime = elapsedSec + s * 0.27f
            val cycleIndex = (totalTime / cycleDuration).toInt()
            val progress = (totalTime % cycleDuration) / cycleDuration

            if (progress < 0.55f) {
                val p = progress / 0.55f
                val seedBase = s * 811 + cycleIndex * 6151
                val cx = hashFloat(seedBase) * w
                val cy = hashFloat(seedBase + 17) * h
                val alpha = ((1f - p) * 210f).toInt().coerceIn(0, 255)

                dropRimPaint.strokeWidth = 1.6f
                dropRimPaint.color = if (darkMode) Color.argb(alpha, 224, 242, 254) else Color.argb(alpha, 100, 116, 139)
                canvas.drawCircle(cx, cy, 3f + p * 14f, dropRimPaint)

                val bounceX = cx + (if (s % 2 == 0) 1f else -1f) * p * 18f
                val bounceY = cy - sin(p * Math.PI).toFloat() * 14f
                dropHighlightPaint.color = Color.argb(alpha, 255, 255, 255)
                canvas.drawCircle(bounceX, bounceY, 2.2f * (1f - p * 0.5f), dropHighlightPaint)
            }
        }
        dropRimPaint.strokeWidth = 1.2f
    }
}