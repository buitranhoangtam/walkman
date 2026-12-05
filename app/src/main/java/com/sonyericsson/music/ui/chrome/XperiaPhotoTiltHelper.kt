package com.sonyericsson.music.ui.chrome

import android.view.MotionEvent
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin

/**
 * Hiệu ứng vuốt trái/phải kiểu Sony Xperia Album (TouchAnimator$TouchAnim).
 */
class XperiaPhotoTiltHelper {
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var currentTouchAngleDeg = 0f

    fun onTouchEvent(ev: MotionEvent, centerX: Float, centerY: Float) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = ev.rawX
                touchStartY = ev.rawY
                currentTouchAngleDeg = 0f
            }

            MotionEvent.ACTION_MOVE -> {
                val v1x = touchStartX - centerX
                val v1y = touchStartY - centerY
                val v2x = ev.rawX - centerX
                val v2y = ev.rawY - centerY
                val cross = v1x * v2y - v1y * v2x
                val dot = v1x * v2x + v1y * v2y
                val angle = Math.toDegrees(atan2(cross.toDouble(), dot.toDouble())).toFloat()
                currentTouchAngleDeg = (angle * 0.22f).coerceIn(-3.5f, 3.5f)
            }
        }
    }

    fun attachTo(viewPager: ViewPager2) {
        viewPager.setPageTransformer { page, position ->
            val absPos = abs(position)
            if (position == 0f || absPos >= 1f) {
                page.rotation = 0f
                page.rotationY = 0f
                page.scaleX = 1f
                page.scaleY = 1f
                page.alpha = 1f
                page.translationX = 0f
                page.translationZ = 0f
            } else {
                page.pivotX = page.width * 0.5f
                page.pivotY = page.height * 0.5f

                if (position < 0f) {
                    page.translationZ = 1f
                    val smoothCurve = sin(absPos * PI).toFloat()
                    page.rotation = currentTouchAngleDeg * smoothCurve
                    page.scaleX = 1f
                    page.scaleY = 1f
                    page.alpha = 1f
                    page.translationX = 0f
                } else {
                    page.translationZ = -1f
                    page.rotation = 0f
                    val scale = 0.88f + 0.12f * (1f - position)
                    page.scaleX = scale
                    page.scaleY = scale
                    page.alpha = 0.35f + 0.65f * (1f - position)
                    page.translationX = -position * page.width * 0.82f
                }
            }
        }
    }
}
