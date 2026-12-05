package com.sonyericsson.music.ui.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import com.sonyericsson.ui.XperiaAvatarArtworkHelper
import kotlin.math.abs

object SquareGawArtworkHelper {

    /**
     * Tạo ảnh bìa vuông chuẩn GAW với nền gradient chéo 6 màu Sony,
     * 2 chữ cái lớn tràn mép (1.42x), nét dày bo tròn và nghiêng -11 độ.
     */
    fun generateSquareArtwork(label: String, sizePx: Int): Bitmap {
        val safeSize = sizePx.coerceAtLeast(384)
        val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val colors = XperiaAvatarArtworkHelper.COLORS
        val hash = abs(label.ifBlank { "W" }.hashCode())
        val baseColor = colors[hash % colors.size]
        val darkColor = darken(baseColor, 0.78f)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                safeSize.toFloat(),
                safeSize.toFloat(),
                baseColor,
                darkColor,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, safeSize.toFloat(), safeSize.toFloat(), bgPaint)

        val letters = extractTwoLetters(label)
        val fontSize = safeSize * 1.38f
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = fontSize
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = fontSize * 0.04f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }

        // Xoay canvas -11 độ quanh tâm để chữ cái có độ nghiêng chuẩn 10-12 độ
        canvas.save()
        canvas.rotate(-11f, safeSize * 0.5f, safeSize * 0.5f)
        val yOffset = (textPaint.descent() + textPaint.ascent()) / 2f

        // Chữ thứ 2 (lớp nền lớn lệch phải dưới)
        textPaint.color = Color.argb(46, 255, 255, 255)
        canvas.drawText(letters[1].toString(), safeSize * 0.66f, safeSize * 0.60f - yOffset, textPaint)

        // Chữ thứ 1 (lớp trên sáng hơn nhẹ, lệch trái)
        textPaint.color = Color.argb(64, 255, 255, 255)
        canvas.drawText(letters[0].toString(), safeSize * 0.34f, safeSize * 0.48f - yOffset, textPaint)
        canvas.restore()

        return bmp
    }

    private fun extractTwoLetters(label: String): CharArray {
        val cleaned = label.trim()
            .replace(Regex("\\.[^.]{2,4}$"), "")
            .trim()
        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        return when {
            words.size >= 2 -> charArrayOf(
                words[0].first().uppercaseChar(),
                words[1].first().uppercaseChar(),
            )
            cleaned.length >= 2 -> charArrayOf(
                cleaned[0].uppercaseChar(),
                cleaned[1].uppercaseChar(),
            )
            cleaned.length == 1 -> charArrayOf(
                cleaned[0].uppercaseChar(),
                cleaned[0].uppercaseChar(),
            )
            else -> charArrayOf('W', 'M')
        }
    }

    private fun darken(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
