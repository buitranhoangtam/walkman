package com.sonyericsson.music.ui.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.util.LruCache
import com.sonyericsson.ui.XperiaAvatarArtworkHelper
import kotlin.math.min

object SquareGawArtworkHelper {
    private val cache = LruCache<String, Bitmap>(64)

    /**
     * Tạo ảnh bìa vuông chuẩn GAW 2.0:
     * - Cùng seed màu & gradient 45 độ như XperiaAvatarArtworkHelper (khớp màu 100% với Mini-player).
     * - Font Heavy/Black (weight 900), 2-pass (ADD + Normal) sắc mịn, nghiêng -11 độ.
     */
    fun generateSquareArtwork(label: String, sizePx: Int): Bitmap {
        val size = sizePx.coerceAtLeast(384)
        val safeName = label.trim().ifBlank { "Sony Xperia" }
        val key = "${safeName}_$size"
        cache.get(key)?.let { if (!it.isRecycled) return it }

        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(size.toFloat(), size.toFloat())

        val baseColor = XperiaAvatarArtworkHelper.resolveColor(safeName)
        val tintColor = XperiaAvatarArtworkHelper.tint(baseColor)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 1.0f, 1.0f,
                baseColor, tintColor,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, 1f, 1f, bgPaint)

        val (firstLetter, secondLetter) = extractTwoLetters(safeName)

        canvas.save()
        canvas.rotate(-11f, 0.5f, 0.5f)
        drawLetter(canvas, firstLetter.uppercaseChar(), 32, -0.26f, 1.02f)
        drawLetter(canvas, secondLetter.uppercaseChar(), 18, 0.14f, 1.02f)
        canvas.restore()

        cache.put(key, bmp)
        return bmp
    }

    private fun drawLetter(canvas: Canvas, ch: Char, alpha: Int, x: Float, y: Float) {
        if (ch == ' ') return
        val heavyTypeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.SANS_SERIF, 900, false)
        } else {
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = heavyTypeface
            textSize = if (isDoubleByteCharacter(ch)) 1.28f else 1.62f
            style = Paint.Style.FILL
        }

        val c = Color.argb(min(255, (alpha * 0.55f).toInt()), 255, 255, 255)
        textPaint.color = c
        textPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
        canvas.drawText(ch.toString(), x, y, textPaint)

        textPaint.color = c
        textPaint.xfermode = null
        canvas.drawText(ch.toString(), x, y, textPaint)
    }

    private fun isDoubleByteCharacter(chr: Char): Boolean {
        if (chr.code > 126 && chr.code != 165 && chr.code != 0x203E) {
            if (chr.code in 0xFF61..0xFF9F) return false
            return true
        }
        return false
    }

    private fun extractTwoLetters(label: String): Pair<Char, Char> {
        val cleaned = label.replace(Regex("\\.[^.]{2,4}$"), "").trim()
        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        return when {
            words.size >= 2 -> words[0].first() to words[1].first()
            cleaned.length >= 2 -> cleaned[0] to cleaned[1]
            cleaned.length == 1 -> cleaned[0] to ' '
            else -> 'W' to 'M'
        }
    }
}
