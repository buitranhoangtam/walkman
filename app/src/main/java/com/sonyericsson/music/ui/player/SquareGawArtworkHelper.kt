package com.sonyericsson.music.ui.player

import android.content.Context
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
import androidx.core.content.res.ResourcesCompat
import com.sonyericsson.music.R
import com.sonyericsson.ui.XperiaAvatarArtworkHelper
import java.io.ByteArrayOutputStream
import kotlin.math.min

object SquareGawArtworkHelper {
    private val cache = LruCache<String, Bitmap>(64)
    private val jpegCache = LruCache<String, ByteArray>(64)
    private var cachedSfTypeface: Typeface? = null

    fun init(context: Context) {
        if (cachedSfTypeface == null) {
            cachedSfTypeface = runCatching {
                ResourcesCompat.getFont(context.applicationContext, R.font.sf)
            }.getOrNull()
        }
    }

    /**
     * Tạo ảnh bìa vuông chuẩn GAW 2.0 + GawUtils.smali (textSize = 1.8f):
     * - Dùng SF.ttf kết hợp weight 900 + fakeBoldText cho nét chữ dày đậm.
     * - 2-pass (ADD + Normal) sắc mịn, nghiêng -11 độ.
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
        drawLetter(canvas, firstLetter.uppercaseChar(), 34, -0.28f, 1.05f)
        drawLetter(canvas, secondLetter.uppercaseChar(), 18, 0.14f, 1.05f)
        canvas.restore()

        cache.put(key, bmp)
        return bmp
    }

    fun generateSquareArtworkJpeg(label: String, sizePx: Int = 384): ByteArray {
        val safeName = label.trim().ifBlank { "Sony Xperia" }
        val key = "${safeName}_$sizePx"
        jpegCache.get(key)?.let { return it }

        val bmp = generateSquareArtwork(safeName, sizePx)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        val bytes = out.toByteArray()
        jpegCache.put(key, bytes)
        return bytes
    }

    private fun drawLetter(canvas: Canvas, ch: Char, alpha: Int, x: Float, y: Float) {
        if (ch == ' ') return
        val baseFont = cachedSfTypeface ?: Typeface.SANS_SERIF
        val heavyTypeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(baseFont, 900, false)
        } else {
            Typeface.create(baseFont, Typeface.BOLD)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = heavyTypeface
            isFakeBoldText = true
            textSize = if (isDoubleByteCharacter(ch)) 1.38f else 1.8f
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = 0.065f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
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
