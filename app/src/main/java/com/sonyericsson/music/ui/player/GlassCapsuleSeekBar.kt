package com.sonyericsson.music.ui.player

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Apple Music / LiquidGlass style capsule seek bar without a thumb dot.
 * Expands smoothly in thickness while the user scrubs.
 */
class GlassCapsuleSeekBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    interface OnSeekListener {
        fun onProgressChanged(seekBar: GlassCapsuleSeekBar, progress: Int, fromUser: Boolean)
        fun onStartTrackingTouch(seekBar: GlassCapsuleSeekBar)
        fun onStopTrackingTouch(seekBar: GlassCapsuleSeekBar)
    }

    private val density = resources.displayMetrics.density
    private val idleTrackHeightPx = 5f * density
    private val activeTrackHeightPx = 10f * density
    private var currentTrackHeightPx = idleTrackHeightPx

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(64, 255, 255, 255)
        style = Paint.Style.FILL
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 255, 255)
        style = Paint.Style.FILL
    }

    private val trackRect = RectF()
    private val fillRect = RectF()
    private val clipPath = Path()

    private var expandAnimator: ValueAnimator? = null
    private var isDragging = false
    private var seekListener: OnSeekListener? = null

    var max: Int = 100
        set(value) {
            val safe = value.coerceAtLeast(1)
            if (field != safe) {
                field = safe
                if (progress > safe) progress = safe
                invalidate()
            }
        }

    var progress: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, max)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    fun setOnSeekListener(listener: OnSeekListener?) {
        seekListener = listener
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (28f * density).toInt()
        val width = resolveSize(suggestedMinimumWidth, widthMeasureSpec)
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val left = paddingLeft.toFloat()
        val right = (w - paddingRight).coerceAtLeast(left)
        val trackWidth = right - left
        if (trackWidth <= 0f) return

        val halfTrack = currentTrackHeightPx / 2f
        val centerY = h / 2f
        trackRect.set(left, centerY - halfTrack, right, centerY + halfTrack)

        clipPath.reset()
        clipPath.addRoundRect(trackRect, halfTrack, halfTrack, Path.Direction.CW)

        val ratio = (progress.toFloat() / max.toFloat()).coerceIn(0f, 1f)
        val fillRight = left + trackWidth * ratio

        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(trackRect, bgPaint)
        if (fillRight > left) {
            fillRect.set(left, trackRect.top, fillRight, trackRect.bottom)
            canvas.drawRect(fillRect, progressPaint)
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                animateExpanded(true)
                seekListener?.onStartTrackingTouch(this)
                updateProgressFromTouch(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    updateProgressFromTouch(event.x)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    updateProgressFromTouch(event.x)
                    isDragging = false
                    animateExpanded(false)
                    seekListener?.onStopTrackingTouch(this)
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateProgressFromTouch(touchX: Float) {
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat().coerceAtLeast(left + 1f)
        val ratio = ((touchX - left) / (right - left)).coerceIn(0f, 1f)
        val newProgress = (ratio * max).toInt().coerceIn(0, max)
        if (newProgress != progress) {
            progress = newProgress
            seekListener?.onProgressChanged(this, newProgress, true)
        }
    }

    private fun animateExpanded(expanded: Boolean) {
        expandAnimator?.cancel()
        val targetHeight = if (expanded) activeTrackHeightPx else idleTrackHeightPx
        bgPaint.color = if (expanded) Color.argb(84, 255, 255, 255) else Color.argb(64, 255, 255, 255)
        progressPaint.color = if (expanded) Color.WHITE else Color.argb(230, 255, 255, 255)
        expandAnimator = ValueAnimator.ofFloat(currentTrackHeightPx, targetHeight).apply {
            duration = 160L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                currentTrackHeightPx = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        expandAnimator?.cancel()
        super.onDetachedFromWindow()
    }
}
