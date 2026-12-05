package com.sonyericsson.music.ui.player

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Container cho phép ViewPager2 bên trong xử lý vuốt ngang 1:1 theo ngón tay,
 * đồng thời chặn cử chỉ vuốt dọc xuống để thu nhỏ về Miniplayer.
 */
class VerticalSwipeDismissLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var interceptingDown = false

    var canInterceptVerticalDown: (() -> Boolean)? = null
    var onVerticalDragDown: ((dy: Float) -> Unit)? = null
    var onVerticalDragRelease: ((dy: Float) -> Unit)? = null

    var fullBleedMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var squareSelfMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (!fullBleedMode) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val side = if (squareSelfMode) {
                if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) w else minOf(w, h)
            } else {
                minOf(measuredWidth, measuredHeight)
            }
            if (side > 0) {
                val squareSpec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
                for (i in 0 until childCount) {
                    getChildAt(i).measure(squareSpec, squareSpec)
                }
                if (squareSelfMode) {
                    setMeasuredDimension(measuredWidth, side)
                }
            }
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                interceptingDown = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (canInterceptVerticalDown?.invoke() == false) return false
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (dy > touchSlop && dy > abs(dx) * 1.25f) {
                    interceptingDown = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                interceptingDown = false
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.rawY - downY
                if (interceptingDown || dy > touchSlop) {
                    interceptingDown = true
                    onVerticalDragDown?.invoke(dy.coerceAtLeast(0f))
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (interceptingDown) {
                    val dy = (event.rawY - downY).coerceAtLeast(0f)
                    interceptingDown = false
                    onVerticalDragRelease?.invoke(dy)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
