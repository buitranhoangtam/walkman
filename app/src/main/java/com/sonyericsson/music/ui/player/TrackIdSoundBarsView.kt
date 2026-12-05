package com.sonyericsson.music.ui.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Native Canvas view replicating Sony TrackID's SoundBarsRenderer (80 rotating purple bars)
 * reacting to live decibel levels during inline identification.
 */
class TrackIdSoundBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val barTarget = FloatArray(NUM_BARS)
    private val barDecayTicks = IntArray(NUM_BARS)
    private val barCurrent = FloatArray(NUM_BARS)

    private var rotationDeg = 0f
    private var isAnimating = false
    private var isSearching = false
    private var searchPhase = 0

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!isAnimating) return
            stepFrame()
            invalidate()
            postOnAnimation(this)
        }
    }

    fun startAnimating() {
        isSearching = false
        if (!isAnimating) {
            isAnimating = true
            postOnAnimation(frameRunnable)
        }
    }

    fun setSearchingMode(searching: Boolean) {
        isSearching = searching
    }

    fun stopAnimating() {
        isAnimating = false
        removeCallbacks(frameRunnable)
    }

    fun reset() {
        barTarget.fill(0f)
        barDecayTicks.fill(0)
        barCurrent.fill(0f)
        rotationDeg = 0f
        isSearching = false
        invalidate()
    }

    fun updateVolume(dB: Float) {
        val norm = (dB / 90f).coerceIn(0.08f, 1f)
        val count = (2 + (norm * 7f).toInt()).coerceIn(2, 10)
        repeat(count) {
            val idx = Random.nextInt(NUM_BARS)
            val valLen = (norm * (0.45f + Random.nextFloat() * 0.55f)).coerceIn(0.08f, 1f)
            if (valLen > barTarget[idx]) {
                barTarget[idx] = valLen
                barDecayTicks[idx] = 0
            }
        }
    }

    private fun stepFrame() {
        if (isSearching) {
            searchPhase = (searchPhase + 2) % NUM_BARS
            for (k in 0 until 4) {
                val idx = (searchPhase + k) % NUM_BARS
                barTarget[idx] = 0.45f + (3 - k) * 0.12f
                barDecayTicks[idx] = 0
            }
        } else if (barTarget.all { it < 0.05f }) {
            // Subtle idle pulse before first dB arrives
            val idx = Random.nextInt(NUM_BARS)
            barTarget[idx] = 0.15f + Random.nextFloat() * 0.15f
            barDecayTicks[idx] = 0
        }

        for (i in 0 until NUM_BARS) {
            if (barTarget[i] <= barCurrent[i]) {
                barCurrent[i] = barTarget[i]
            } else {
                barCurrent[i] += (barTarget[i] - barCurrent[i]) / ATTACK_FACTOR
            }
            if (barDecayTicks[i] > DECREASE_THRESHOLD) {
                barTarget[i] -= barTarget[i] / DECREASE_FACTOR
            }
            barDecayTicks[i]++
        }

        rotationDeg = (rotationDeg + ROTATING_SPEED) % 360f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxRadius = min(width, height) / 2f
        if (maxRadius <= 0f) return

        val innerRadius = maxRadius * INNER_RADIUS_RATIO
        val maxBarLen = maxRadius * FULL_LENGTH_RATIO
        paint.strokeWidth = (maxRadius * 0.032f).coerceAtLeast(3f)

        val angleStep = (2.0 * Math.PI / NUM_BARS).toFloat()
        val rotRad = Math.toRadians(rotationDeg.toDouble()).toFloat()

        for (i in 0 until NUM_BARS) {
            val len = barCurrent[i] * maxBarLen
            val angle = i * angleStep + rotRad
            val cosA = cos(angle)
            val sinA = sin(angle)

            val sx = cx + cosA * innerRadius
            val sy = cy + sinA * innerRadius
            val ex = cx + cosA * (innerRadius + len + 4f)
            val ey = cy + sinA * (innerRadius + len + 4f)

            paint.shader = LinearGradient(
                sx, sy, ex, ey,
                COLOR_INNER, COLOR_OUTER,
                Shader.TileMode.CLAMP,
            )
            canvas.drawLine(sx, sy, ex, ey, paint)
        }
    }

    override fun onDetachedFromWindow() {
        stopAnimating()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val NUM_BARS = 80
        private const val ROTATING_SPEED = 0.5f
        private const val ATTACK_FACTOR = 10f
        private const val DECREASE_THRESHOLD = 10
        private const val DECREASE_FACTOR = 8f
        private const val INNER_RADIUS_RATIO = 0.66f
        private const val FULL_LENGTH_RATIO = 0.30f

        private val COLOR_INNER = Color.parseColor("#FF5E3DB6")
        private val COLOR_OUTER = Color.parseColor("#FFA58CFF")
    }
}
