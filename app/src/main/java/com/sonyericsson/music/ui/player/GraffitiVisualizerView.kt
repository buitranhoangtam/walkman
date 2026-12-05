package com.sonyericsson.music.ui.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import com.sonyericsson.music.playback.WalkmanAudioTap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * OpenGL ES 2.0 Graffiti (Paint Splash) visualizer powered by Sony's original A001..A025 frame sequences.
 */
class GraffitiVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs) {

    private val renderer: GraffitiRenderer
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastTouchTimeMs = 0L

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        renderer = GraffitiRenderer(context.applicationContext)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun setPaletteColors(colors: IntArray) {
        if (colors.isNotEmpty()) {
            renderer.updatePalette(colors)
        }
    }

    fun clearSplats() {
        renderer.clearAll()
    }

    fun triggerManualSplash() {
        renderer.enqueueBurst(3)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        val nx = event.x / w
        val ny = 1f - (event.y / h)
        val now = SystemClock.elapsedRealtime()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                lastTouchTimeMs = now
                renderer.enqueueTouchSplat(nx, ny, isTap = true)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dist = hypot(event.x - lastTouchX, event.y - lastTouchY)
                if (dist > 36f && now - lastTouchTimeMs >= 42L) {
                    renderer.enqueueTouchSplat(nx, ny, isTap = false)
                    lastTouchX = event.x
                    lastTouchY = event.y
                    lastTouchTimeMs = now
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private data class PaintSplash(
        var active: Boolean = false,
        var sequenceIndex: Int = 0,
        var x: Float = 0.5f,
        var y: Float = 0.5f,
        var size: Float = 0.5f,
        var rotationRad: Float = 0f,
        var r: Float = 1f,
        var g: Float = 0.2f,
        var b: Float = 0.4f,
        var birthSec: Float = 0f,
        var animDurationSec: Float = 0.34f,
        var lifeSec: Float = 7.0f,
    )

    private data class PendingTouch(
        val x: Float,
        val y: Float,
        val isTap: Boolean,
    )

    private class GraffitiRenderer(private val appContext: Context) : Renderer {
        private val maxSplashes = 56
        private val splashes = Array(maxSplashes) { PaintSplash() }
        private var writeCursor = 0

        // Danh sách chuỗi texture ID; mỗi chuỗi là 1 hiệu ứng tạt sơn A001..A025
        private val sequences = mutableListOf<IntArray>()
        private val multiFrameIndices = mutableListOf<Int>()

        private val pendingTouches = ConcurrentLinkedQueue<PendingTouch>()
        @Volatile
        private var pendingBurstCount = 3
        @Volatile
        private var pendingClear = false

        @Volatile
        private var palette: IntArray = intArrayOf(
            Color.rgb(255, 59, 107),
            Color.rgb(0, 212, 255),
            Color.rgb(255, 196, 0),
            Color.rgb(165, 85, 255),
            Color.rgb(52, 232, 158),
        )

        private var paletteIndex = 0
        private var lastSeenBeatSeq = -1L
        private var startTimeMs = SystemClock.elapsedRealtime()
        private var smoothedBass = 0f
        private var aspectRatio = 1f

        private val bgQuadBuffer: FloatBuffer
        private val spriteQuadBuffer: FloatBuffer

        private var bgProgram = 0
        private var bgPosLoc = 0
        private var bgTimeLoc = 0
        private var bgBassLoc = 0
        private var bgColorLoc = 0

        private var spriteProgram = 0
        private var spPosLoc = 0
        private var spUvLoc = 0
        private var spCenterLoc = 0
        private var spTransformLoc = 0
        private var spAspectLoc = 0
        private var spColorLoc = 0
        private var spAlphaLoc = 0
        private var spTexLoc = 0

        init {
            val bgQuad = floatArrayOf(
                -1f, -1f,
                1f, -1f,
                -1f, 1f,
                1f, 1f,
            )
            bgQuadBuffer = ByteBuffer.allocateDirect(bgQuad.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(bgQuad)
            bgQuadBuffer.position(0)

            // Quad đơn vị tâm (0,0) kèm UV chuẩn (vFlip = 1-v để ảnh không lộn ngược)
            val spriteQuad = floatArrayOf(
                -0.5f, -0.5f, 0f, 1f,
                0.5f, -0.5f, 1f, 1f,
                -0.5f, 0.5f, 0f, 0f,
                0.5f, 0.5f, 1f, 0f,
            )
            spriteQuadBuffer = ByteBuffer.allocateDirect(spriteQuad.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(spriteQuad)
            spriteQuadBuffer.position(0)
        }

        fun updatePalette(colors: IntArray) {
            palette = colors
            paletteIndex = 0
        }

        fun clearAll() {
            pendingClear = true
        }

        fun enqueueBurst(count: Int) {
            pendingBurstCount += count
        }

        fun enqueueTouchSplat(x: Float, y: Float, isTap: Boolean) {
            pendingTouches.offer(PendingTouch(x, y, isTap))
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0.02f, 0.024f, 0.036f, 1f)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

            bgProgram = createProgram(BG_VERTEX_SHADER, BG_FRAGMENT_SHADER)
            bgPosLoc = GLES20.glGetAttribLocation(bgProgram, "aPosition")
            bgTimeLoc = GLES20.glGetUniformLocation(bgProgram, "uTime")
            bgBassLoc = GLES20.glGetUniformLocation(bgProgram, "uBass")
            bgColorLoc = GLES20.glGetUniformLocation(bgProgram, "uAccent")

            spriteProgram = createProgram(SPRITE_VERTEX_SHADER, SPRITE_FRAGMENT_SHADER)
            spPosLoc = GLES20.glGetAttribLocation(spriteProgram, "aPosition")
            spUvLoc = GLES20.glGetAttribLocation(spriteProgram, "aTexCoord")
            spCenterLoc = GLES20.glGetUniformLocation(spriteProgram, "uCenter")
            spTransformLoc = GLES20.glGetUniformLocation(spriteProgram, "uTransform")
            spAspectLoc = GLES20.glGetUniformLocation(spriteProgram, "uAspect")
            spColorLoc = GLES20.glGetUniformLocation(spriteProgram, "uColor")
            spAlphaLoc = GLES20.glGetUniformLocation(spriteProgram, "uAlpha")
            spTexLoc = GLES20.glGetUniformLocation(spriteProgram, "uTexture")

            loadSonyTextures()

            for (s in splashes) s.active = false
            startTimeMs = SystemClock.elapsedRealtime()
            lastSeenBeatSeq = WalkmanAudioTap.beatSequence
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            aspectRatio = width.toFloat() / height.coerceAtLeast(1).toFloat()
        }

        override fun onDrawFrame(gl: GL10?) {
            val nowSec = (SystemClock.elapsedRealtime() - startTimeMs) / 1000f

            if (pendingClear) {
                pendingClear = false
                for (s in splashes) s.active = false
            }

            val rawBass = WalkmanAudioTap.bassEnergy
            smoothedBass = smoothedBass * 0.78f + rawBass * 0.22f

            val beatSeq = WalkmanAudioTap.beatSequence
            if (beatSeq != lastSeenBeatSeq) {
                lastSeenBeatSeq = beatSeq
                val strength = WalkmanAudioTap.lastBeatStrength.coerceIn(0.25f, 1f)
                spawnSplash(
                    x = 0.14f + Random.nextFloat() * 0.72f,
                    y = 0.20f + Random.nextFloat() * 0.62f,
                    size = 0.44f + strength * 0.36f,
                    nowSec = nowSec,
                )
            }

            while (pendingBurstCount > 0) {
                pendingBurstCount--
                spawnSplash(
                    x = 0.18f + Random.nextFloat() * 0.64f,
                    y = 0.24f + Random.nextFloat() * 0.54f,
                    size = 0.56f + Random.nextFloat() * 0.28f,
                    nowSec = nowSec,
                )
            }

            while (true) {
                val touch = pendingTouches.poll() ?: break
                spawnSplash(
                    x = touch.x,
                    y = touch.y,
                    size = if (touch.isTap) 0.56f + Random.nextFloat() * 0.22f else 0.38f + Random.nextFloat() * 0.16f,
                    nowSec = nowSec,
                )
            }

            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            // 1. Nền tối + ambient glow đập theo bass
            val primaryColor = palette[0]
            GLES20.glUseProgram(bgProgram)
            GLES20.glUniform1f(bgTimeLoc, nowSec)
            GLES20.glUniform1f(bgBassLoc, smoothedBass)
            GLES20.glUniform3f(
                bgColorLoc,
                Color.red(primaryColor) / 255f,
                Color.green(primaryColor) / 255f,
                Color.blue(primaryColor) / 255f,
            )
            bgQuadBuffer.position(0)
            GLES20.glEnableVertexAttribArray(bgPosLoc)
            GLES20.glVertexAttribPointer(bgPosLoc, 2, GLES20.GL_FLOAT, false, 0, bgQuadBuffer)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(bgPosLoc)

            // 2. Vẽ các chuỗi frame tạt sơn Sony
            if (sequences.isEmpty()) return

            GLES20.glUseProgram(spriteProgram)
            GLES20.glUniform1f(spAspectLoc, aspectRatio)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glUniform1i(spTexLoc, 0)

            spriteQuadBuffer.position(0)
            GLES20.glEnableVertexAttribArray(spPosLoc)
            GLES20.glVertexAttribPointer(spPosLoc, 2, GLES20.GL_FLOAT, false, 16, spriteQuadBuffer)
            spriteQuadBuffer.position(2)
            GLES20.glEnableVertexAttribArray(spUvLoc)
            GLES20.glVertexAttribPointer(spUvLoc, 2, GLES20.GL_FLOAT, false, 16, spriteQuadBuffer)

            val oldestFirstStart = writeCursor
            for (offset in 0 until maxSplashes) {
                val idx = (oldestFirstStart + offset) % maxSplashes
                val s = splashes[idx]
                if (!s.active) continue

                val age = nowSec - s.birthSec
                if (age >= s.lifeSec || age < 0f) {
                    s.active = false
                    continue
                }

                val seq = sequences[s.sequenceIndex]
                val progress = (age / s.animDurationSec).coerceIn(0f, 1f)
                val frameIdx = ((seq.size - 1) * progress).toInt().coerceIn(0, seq.size - 1)
                val texId = seq[frameIdx]

                val fadeStart = s.lifeSec * 0.62f
                val alpha = if (age < fadeStart) {
                    0.96f
                } else {
                    0.96f * (1f - ((age - fadeStart) / (s.lifeSec - fadeStart)).coerceIn(0f, 1f))
                }

                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
                GLES20.glUniform2f(spCenterLoc, s.x * 2f - 1f, s.y * 2f - 1f)
                GLES20.glUniform3f(spTransformLoc, s.size, cos(s.rotationRad), sin(s.rotationRad))
                GLES20.glUniform3f(spColorLoc, s.r, s.g, s.b)
                GLES20.glUniform1f(spAlphaLoc, alpha)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }

            GLES20.glDisableVertexAttribArray(spPosLoc)
            GLES20.glDisableVertexAttribArray(spUvLoc)
        }

        private fun spawnSplash(x: Float, y: Float, size: Float, nowSec: Float) {
            if (sequences.isEmpty()) return
            val seqIndex = if (multiFrameIndices.isNotEmpty() && Random.nextFloat() < 0.85f) {
                multiFrameIndices[Random.nextInt(multiFrameIndices.size)]
            } else {
                Random.nextInt(sequences.size)
            }
            val color = nextColor()

            val s = splashes[writeCursor]
            writeCursor = (writeCursor + 1) % maxSplashes
            s.active = true
            s.sequenceIndex = seqIndex
            s.x = x
            s.y = y
            s.size = size
            // Giữ góc nghiêng nhẹ ±16 độ để giọt sơn vẫn chảy theo chiều trọng lực
            s.rotationRad = (Random.nextFloat() - 0.5f) * 0.56f
            s.r = Color.red(color) / 255f
            s.g = Color.green(color) / 255f
            s.b = Color.blue(color) / 255f
            s.birthSec = nowSec
            s.animDurationSec = 0.28f + Random.nextFloat() * 0.14f
            s.lifeSec = 6.2f + Random.nextFloat() * 2.8f
        }

        private fun loadSonyTextures() {
            sequences.clear()
            multiFrameIndices.clear()

            val assets = appContext.assets
            val baseFiles = (assets.list("sony") ?: emptyArray())
                .filter { it.startsWith("A") && it.endsWith(".png") }
                .sorted()
            val interpSet = (assets.list("sony_interpolated") ?: emptyArray()).toHashSet()

            val grouped = linkedMapOf<String, MutableList<String>>()
            for (name in baseFiles) {
                val prefix = name.substring(0, 4)
                grouped.getOrPut(prefix) { mutableListOf() }.add(name)
            }

            for ((_, frames) in grouped) {
                val texList = mutableListOf<Int>()
                for (i in frames.indices) {
                    val f1 = frames[i]
                    uploadAssetTexture("sony/$f1")?.let { texList.add(it) }
                    if (i + 1 < frames.size) {
                        val f2 = frames[i + 1]
                        val midName = "${f1.removeSuffix(".png")}__${f2.removeSuffix(".png")}_mid.png"
                        if (interpSet.contains(midName)) {
                            uploadAssetTexture("sony_interpolated/$midName")?.let { texList.add(it) }
                        }
                    }
                }
                if (texList.isNotEmpty()) {
                    val idx = sequences.size
                    sequences.add(texList.toIntArray())
                    if (texList.size >= 3) {
                        multiFrameIndices.add(idx)
                    }
                }
            }
        }

        private fun uploadAssetTexture(assetPath: String): Int? {
            return runCatching {
                appContext.assets.open(assetPath).use { stream ->
                    val bmp = BitmapFactory.decodeStream(stream) ?: return null
                    val texIds = IntArray(1)
                    GLES20.glGenTextures(1, texIds, 0)
                    val texId = texIds[0]
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                    bmp.recycle()
                    texId
                }
            }.getOrNull()
        }

        private fun nextColor(): Int {
            val colors = palette
            if (colors.isEmpty()) return Color.MAGENTA
            val c = colors[paletteIndex % colors.size]
            paletteIndex = (paletteIndex + 1) % colors.size
            val hsv = FloatArray(3)
            Color.colorToHSV(c, hsv)
            hsv[1] = (hsv[1] * 1.18f).coerceIn(0.50f, 1f)
            hsv[2] = hsv[2].coerceAtLeast(0.82f)
            return Color.HSVToColor(hsv)
        }

        private fun createProgram(vertexSrc: String, fragmentSrc: String): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
            return prog
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            return shader
        }

        companion object {
            private const val BG_VERTEX_SHADER = """
                attribute vec2 aPosition;
                varying vec2 vUv;
                void main() {
                    vUv = aPosition * 0.5 + 0.5;
                    gl_Position = vec4(aPosition, 0.0, 1.0);
                }
            """

            private const val BG_FRAGMENT_SHADER = """
                precision mediump float;
                varying vec2 vUv;
                uniform float uTime;
                uniform float uBass;
                uniform vec3 uAccent;

                void main() {
                    vec2 center = vec2(0.5, 0.52);
                    float d1 = length(vUv - center);
                    vec2 drift = vec2(0.5 + sin(uTime * 0.35) * 0.22, 0.5 + cos(uTime * 0.27) * 0.18);
                    float d2 = length(vUv - drift);

                    vec3 base = vec3(0.020, 0.022, 0.034);
                    float glow1 = exp(-d1 * 2.6) * (0.12 + uBass * 0.26);
                    float glow2 = exp(-d2 * 3.1) * (0.07 + uBass * 0.14);
                    vec3 col = base + uAccent * (glow1 + glow2);
                    gl_FragColor = vec4(col, 1.0);
                }
            """

            private const val SPRITE_VERTEX_SHADER = """
                attribute vec2 aPosition;
                attribute vec2 aTexCoord;
                varying vec2 vTexCoord;
                uniform vec2 uCenter;
                uniform vec3 uTransform; // x: size, y: cos(rot), z: sin(rot)
                uniform float uAspect;

                void main() {
                    vTexCoord = aTexCoord;
                    vec2 scaled = aPosition * uTransform.x;
                    vec2 rotated = vec2(
                        scaled.x * uTransform.y - scaled.y * uTransform.z,
                        scaled.x * uTransform.z + scaled.y * uTransform.y
                    );
                    rotated.x /= max(uAspect, 0.1);
                    gl_Position = vec4(uCenter + rotated, 0.0, 1.0);
                }
            """

            private const val SPRITE_FRAGMENT_SHADER = """
                precision mediump float;
                varying vec2 vTexCoord;
                uniform sampler2D uTexture;
                uniform vec3 uColor;
                uniform float uAlpha;

                void main() {
                    vec4 tex = texture2D(uTexture, vTexCoord);
                    float a = tex.a * uAlpha;
                    if (a <= 0.01) discard;
                    gl_FragColor = vec4(uColor * tex.rgb, a);
                }
            """
        }
    }
}
