package com.sonyericsson.music.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View

/**
 * Draws a vertically fading blurred version of the track artwork so the bottom edge
 * of full-bleed artwork dissolves seamlessly into the blurred background without any hard line.
 */
class FadingBlurOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var sourceBitmap: Bitmap? = null
    private var bitmapShader: BitmapShader? = null
    private val shaderMatrix = Matrix()
    private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastHeight = -1
    private var lastWidth = -1

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRenderEffect(RenderEffect.createBlurEffect(90f, 90f, Shader.TileMode.CLAMP))
        }
    }

    fun setBlurBitmap(bitmap: Bitmap?) {
        sourceBitmap = bitmap
        bitmapShader = bitmap?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        lastHeight = -1
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val bmp = sourceBitmap
        val bShader = bitmapShader
        if (w <= 0f || h <= 0f || bmp == null || bShader == null || bmp.isRecycled) return

        if (lastWidth != width || lastHeight != height) {
            lastWidth = width
            lastHeight = height

            // Match centerCrop across full root height so bottom aligns pixel-for-pixel with nowPlayingBlurBg
            val stage = parent as? View
            val rootH = (stage?.parent?.parent as? View)?.height?.toFloat() ?: (h * 2.5f)
            val stageTop = stage?.top?.toFloat() ?: 0f
            val fadeTopInRoot = stageTop + top.toFloat()
            val scale = maxOf(w / bmp.width.toFloat(), rootH / bmp.height.toFloat())
            val dx = (w - bmp.width * scale) * 0.5f
            val dy = (rootH - bmp.height * scale) * 0.5f - fadeTopInRoot
            shaderMatrix.reset()
            shaderMatrix.setScale(scale, scale)
            shaderMatrix.postTranslate(dx, dy)
            bShader.setLocalMatrix(shaderMatrix)

            val alphaMask = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    Color.argb(170, 0, 0, 0),
                    Color.BLACK,
                ),
                floatArrayOf(0f, 0.25f, 0.65f, 1f),
                Shader.TileMode.CLAMP,
            )
            blurPaint.shader = ComposeShader(bShader, alphaMask, PorterDuff.Mode.DST_IN)

            // Match #660C0E12 scrim at bottom so transition to lower half has zero seam
            scrimPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    Color.argb(102, 12, 14, 18),
                ),
                floatArrayOf(0f, 0.35f, 1f),
                Shader.TileMode.CLAMP,
            )
        }

        canvas.drawRect(0f, 0f, w, h, blurPaint)
        canvas.drawRect(0f, 0f, w, h, scrimPaint)
    }
}
