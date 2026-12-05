package com.sonyericsson.music.ui.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * OpenGL ES 3.0 Navier-Stokes Fluid Simulation visualizer ported from WebGL-Fluid-Simulation.
 * Reacts to live audio amplitude via WalkmanAudioTap, album cover Palette colors, and touch drag.
 */
class FluidVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs) {

    private val renderer: FluidRenderer
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        renderer = FluidRenderer()
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun setPaletteColors(colors: IntArray) {
        if (colors.isNotEmpty()) {
            renderer.updatePalette(colors)
        }
    }

    fun triggerManualSplash() {
        renderer.enqueueBurst(4)
    }

    fun clearFluid() {
        renderer.clearAll()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        val nx = (event.x / w).coerceIn(0f, 1f)
        val ny = (1f - event.y / h).coerceIn(0f, 1f)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = nx
                lastTouchY = ny
                renderer.enqueueTouchSplat(nx, ny, (Random.nextFloat() - 0.5f) * 300f, (Random.nextFloat() - 0.5f) * 300f)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (nx - lastTouchX) * 6000f
                val dy = (ny - lastTouchY) * 6000f
                if (hypot(dx, dy) > 2f) {
                    renderer.enqueueTouchSplat(nx, ny, dx, dy)
                    lastTouchX = nx
                    lastTouchY = ny
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private class FluidRenderer : Renderer {

        private data class SplatRequest(
            val x: Float,
            val y: Float,
            val dx: Float,
            val dy: Float,
            val r: Float,
            val g: Float,
            val b: Float,
            val radius: Float,
        )

        private data class Fbo(
            val fboId: Int,
            val texId: Int,
            val width: Int,
            val height: Int,
            val texelW: Float,
            val texelH: Float,
        )

        private class DoubleFbo(var read: Fbo, var write: Fbo) {
            fun swap() {
                val tmp = read
                read = write
                write = tmp
            }
        }

        private val quadBuffer: FloatBuffer = ByteBuffer
            .allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(floatArrayOf(-1f, -1f, -1f, 1f, 1f, 1f, 1f, -1f))
            .apply { position(0) }

        private val indexBuffer = ByteBuffer
            .allocateDirect(6 * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .put(shortArrayOf(0, 1, 2, 0, 2, 3))
            .apply { position(0) }

        private val pendingSplats = ConcurrentLinkedQueue<SplatRequest>()
        @Volatile
        private var clearRequested = false
        @Volatile
        private var paletteColors: IntArray = intArrayOf(
            Color.rgb(0, 184, 212),
            Color.rgb(124, 77, 255),
            Color.rgb(255, 64, 129),
            Color.rgb(255, 196, 0),
        )

        private var viewWidth = 1
        private var viewHeight = 1
        private var simWidth = 128
        private var simHeight = 128
        private var dyeWidth = 512
        private var dyeHeight = 512

        private var dye: DoubleFbo? = null
        private var velocity: DoubleFbo? = null
        private var divergence: Fbo? = null
        private var curl: Fbo? = null
        private var pressure: DoubleFbo? = null

        private var progSplat = 0
        private var progAdvection = 0
        private var progCurl = 0
        private var progVorticity = 0
        private var progDivergence = 0
        private var progClear = 0
        private var progPressure = 0
        private var progGradientSubtract = 0
        private var progDisplay = 0

        private var lastFrameMs = 0L
        private var lastAutoSplatMs = 0L
        private var lastSeenBeatSeq = -1L
        private var smoothedEnergy = 0f
        private var orbitPhase = 0f

        fun updatePalette(colors: IntArray) {
            if (colors.isNotEmpty()) {
                paletteColors = colors.copyOf()
            }
        }

        fun enqueueBurst(count: Int) {
            repeat(count) {
                val angle = Random.nextFloat() * 6.28318f
                val speed = 650f + Random.nextFloat() * 900f
                val c = pickPaletteColor()
                pendingSplats.add(
                    SplatRequest(
                        x = 0.2f + Random.nextFloat() * 0.6f,
                        y = 0.2f + Random.nextFloat() * 0.6f,
                        dx = cos(angle) * speed,
                        dy = sin(angle) * speed,
                        r = c[0],
                        g = c[1],
                        b = c[2],
                        radius = 0.0032f,
                    )
                )
            }
        }

        fun enqueueTouchSplat(x: Float, y: Float, dx: Float, dy: Float) {
            val c = pickPaletteColor()
            pendingSplats.add(
                SplatRequest(
                    x = x,
                    y = y,
                    dx = dx.coerceIn(-4000f, 4000f),
                    dy = dy.coerceIn(-4000f, 4000f),
                    r = c[0] * 0.7f,
                    g = c[1] * 0.7f,
                    b = c[2] * 0.7f,
                    radius = 0.0025f,
                )
            )
        }

        fun clearAll() {
            clearRequested = true
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES30.glClearColor(0.03f, 0.04f, 0.07f, 1f)

            progSplat = createProgram(BASE_VERTEX_SHADER, SPLAT_FRAGMENT_SHADER)
            progAdvection = createProgram(BASE_VERTEX_SHADER, ADVECTION_FRAGMENT_SHADER)
            progCurl = createProgram(BASE_VERTEX_SHADER, CURL_FRAGMENT_SHADER)
            progVorticity = createProgram(BASE_VERTEX_SHADER, VORTICITY_FRAGMENT_SHADER)
            progDivergence = createProgram(BASE_VERTEX_SHADER, DIVERGENCE_FRAGMENT_SHADER)
            progClear = createProgram(BASE_VERTEX_SHADER, CLEAR_FRAGMENT_SHADER)
            progPressure = createProgram(BASE_VERTEX_SHADER, PRESSURE_FRAGMENT_SHADER)
            progGradientSubtract = createProgram(BASE_VERTEX_SHADER, GRADIENT_SUBTRACT_FRAGMENT_SHADER)
            progDisplay = createProgram(BASE_VERTEX_SHADER, DISPLAY_FRAGMENT_SHADER)

            lastFrameMs = SystemClock.elapsedRealtime()
            enqueueBurst(5)
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewWidth = width.coerceAtLeast(1)
            viewHeight = height.coerceAtLeast(1)
            val aspect = viewWidth.toFloat() / viewHeight.toFloat()

            simWidth = if (aspect >= 1f) (128 * aspect).toInt().coerceAtLeast(128) else 128
            simHeight = if (aspect < 1f) (128 / aspect).toInt().coerceAtLeast(128) else 128

            dyeWidth = if (aspect >= 1f) (512 * aspect).toInt().coerceAtLeast(512) else 512
            dyeHeight = if (aspect < 1f) (512 / aspect).toInt().coerceAtLeast(512) else 512

            initFramebuffers()
            enqueueBurst(4)
        }

        override fun onDrawFrame(gl: GL10?) {
            val d = dye ?: return
            val v = velocity ?: return
            val div = divergence ?: return
            val crl = curl ?: return
            val prs = pressure ?: return

            val now = SystemClock.elapsedRealtime()
            val dt = ((now - lastFrameMs) / 1000f).coerceIn(0.001f, 0.0166f)
            lastFrameMs = now

            if (clearRequested) {
                clearRequested = false
                clearFbo(d.read)
                clearFbo(d.write)
                clearFbo(v.read)
                clearFbo(v.write)
            }

            driveAudioSplats(now)

            while (true) {
                val req = pendingSplats.poll() ?: break
                splat(req)
            }

            stepSimulation(dt, d, v, div, crl, prs)
            renderToScreen(d.read)
        }

        private fun driveAudioSplats(nowMs: Long) {
            val energy = WalkmanAudioTap.bassEnergy.coerceIn(0f, 1.5f)
            smoothedEnergy = smoothedEnergy * 0.80f + energy * 0.20f
            val beatSeq = WalkmanAudioTap.beatSequence
            val isBeat = if (beatSeq != lastSeenBeatSeq) {
                lastSeenBeatSeq = beatSeq
                true
            } else {
                false
            }
            val strength = if (isBeat) WalkmanAudioTap.lastBeatStrength.coerceIn(0.3f, 1.2f) else energy

            val intervalMs = when {
                isBeat -> 110L
                energy > 0.25f -> 350L
                else -> 950L
            }

            if (isBeat || nowMs - lastAutoSplatMs >= intervalMs) {
                lastAutoSplatMs = nowMs
                orbitPhase += 0.85f + Random.nextFloat() * 0.5f
                val x = (0.5f + cos(orbitPhase) * (0.22f + Random.nextFloat() * 0.15f)).coerceIn(0.12f, 0.88f)
                val y = (0.5f + sin(orbitPhase * 1.3f) * (0.24f + Random.nextFloat() * 0.15f)).coerceIn(0.12f, 0.88f)
                val force = 420f + strength * 1400f
                val dirAngle = orbitPhase + 1.57f
                val c = pickPaletteColor()
                val intensity = (0.35f + strength * 0.55f).coerceIn(0.25f, 1.0f)
                pendingSplats.add(
                    SplatRequest(
                        x = x,
                        y = y,
                        dx = cos(dirAngle) * force,
                        dy = sin(dirAngle) * force,
                        r = c[0] * intensity,
                        g = c[1] * intensity,
                        b = c[2] * intensity,
                        radius = 0.0022f + strength * 0.0014f,
                    )
                )
            }
        }

        private fun stepSimulation(
            dt: Float,
            dye: DoubleFbo,
            velocity: DoubleFbo,
            divergence: Fbo,
            curl: Fbo,
            pressure: DoubleFbo,
        ) {
            GLES30.glDisable(GLES30.GL_BLEND)

            // 1. Curl
            GLES30.glUseProgram(progCurl)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progCurl, "texelSize"), velocity.read.texelW, velocity.read.texelH)
            bindTex(progCurl, "uVelocity", velocity.read.texId, 0)
            blit(curl)

            // 2. Vorticity confinement
            GLES30.glUseProgram(progVorticity)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progVorticity, "texelSize"), velocity.read.texelW, velocity.read.texelH)
            bindTex(progVorticity, "uVelocity", velocity.read.texId, 0)
            bindTex(progVorticity, "uCurl", curl.texId, 1)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progVorticity, "curl"), 28f)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progVorticity, "dt"), dt)
            blit(velocity.write)
            velocity.swap()

            // 3. Divergence
            GLES30.glUseProgram(progDivergence)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progDivergence, "texelSize"), velocity.read.texelW, velocity.read.texelH)
            bindTex(progDivergence, "uVelocity", velocity.read.texId, 0)
            blit(divergence)

            // 4. Clear pressure
            GLES30.glUseProgram(progClear)
            bindTex(progClear, "uTexture", pressure.read.texId, 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progClear, "value"), 0.8f)
            blit(pressure.write)
            pressure.swap()

            // 5. Pressure Jacobi iterations
            GLES30.glUseProgram(progPressure)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progPressure, "texelSize"), velocity.read.texelW, velocity.read.texelH)
            bindTex(progPressure, "uDivergence", divergence.texId, 0)
            val locPressure = GLES30.glGetUniformLocation(progPressure, "uPressure")
            repeat(12) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pressure.read.texId)
                GLES30.glUniform1i(locPressure, 1)
                blit(pressure.write)
                pressure.swap()
            }

            // 6. Gradient subtract
            GLES30.glUseProgram(progGradientSubtract)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progGradientSubtract, "texelSize"), velocity.read.texelW, velocity.read.texelH)
            bindTex(progGradientSubtract, "uPressure", pressure.read.texId, 0)
            bindTex(progGradientSubtract, "uVelocity", velocity.read.texId, 1)
            blit(velocity.write)
            velocity.swap()

            // 7. Advect velocity
            GLES30.glUseProgram(progAdvection)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progAdvection, "texelSize"), velocity.read.texelW, velocity.read.texelH)
            bindTex(progAdvection, "uVelocity", velocity.read.texId, 0)
            bindTex(progAdvection, "uSource", velocity.read.texId, 1)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progAdvection, "dt"), dt)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progAdvection, "dissipation"), 0.985f)
            blit(velocity.write)
            velocity.swap()

            // 8. Advect dye
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progAdvection, "texelSize"), velocity.read.texelW, velocity.read.texelH)
            bindTex(progAdvection, "uVelocity", velocity.read.texId, 0)
            bindTex(progAdvection, "uSource", dye.read.texId, 1)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progAdvection, "dt"), dt)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progAdvection, "dissipation"), 0.978f)
            blit(dye.write)
            dye.swap()
        }

        private fun splat(req: SplatRequest) {
            val v = velocity ?: return
            val d = dye ?: return
            val aspect = viewWidth.toFloat() / viewHeight.toFloat()

            GLES30.glUseProgram(progSplat)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(progSplat, "uTarget"), 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progSplat, "aspectRatio"), aspect)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progSplat, "point"), req.x, req.y)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progSplat, "radius"), correctRadius(req.radius, aspect))

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, v.read.texId)
            GLES30.glUniform3f(GLES30.glGetUniformLocation(progSplat, "color"), req.dx, req.dy, 0f)
            blit(v.write)
            v.swap()

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, d.read.texId)
            GLES30.glUniform3f(GLES30.glGetUniformLocation(progSplat, "color"), req.r, req.g, req.b)
            blit(d.write)
            d.swap()
        }

        private fun renderToScreen(dyeFbo: Fbo) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, viewWidth, viewHeight)
            GLES30.glUseProgram(progDisplay)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progDisplay, "texelSize"), 1f / viewWidth, 1f / viewHeight)
            bindTex(progDisplay, "uTexture", dyeFbo.texId, 0)
            drawQuad(progDisplay)
        }

        private fun correctRadius(radius: Float, aspect: Float): Float =
            if (aspect > 1f) radius * aspect else radius

        private fun pickPaletteColor(): FloatArray {
            val colors = paletteColors
            val picked = colors[Random.nextInt(colors.size)]
            val hsv = FloatArray(3)
            Color.colorToHSV(picked, hsv)
            hsv[1] = max(hsv[1], 0.62f)
            hsv[2] = max(hsv[2], 0.72f)
            val vivid = Color.HSVToColor(hsv)
            return floatArrayOf(
                Color.red(vivid) / 255f,
                Color.green(vivid) / 255f,
                Color.blue(vivid) / 255f,
            )
        }

        private fun clearFbo(fbo: Fbo) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo.fboId)
            GLES30.glViewport(0, 0, fbo.width, fbo.height)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }

        private fun bindTex(program: Int, name: String, texId: Int, unit: Int) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, name), unit)
        }

        private fun blit(target: Fbo) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fboId)
            GLES30.glViewport(0, 0, target.width, target.height)
            drawQuad(currentProgram())
        }

        private fun currentProgram(): Int {
            val buf = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_CURRENT_PROGRAM, buf, 0)
            return buf[0]
        }

        private fun drawQuad(program: Int) {
            val loc = GLES30.glGetAttribLocation(program, "aPosition")
            GLES30.glEnableVertexAttribArray(loc)
            quadBuffer.position(0)
            GLES30.glVertexAttribPointer(loc, 2, GLES30.GL_FLOAT, false, 0, quadBuffer)
            indexBuffer.position(0)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, 6, GLES30.GL_UNSIGNED_SHORT, indexBuffer)
            GLES30.glDisableVertexAttribArray(loc)
        }

        private fun initFramebuffers() {
            dye = createDoubleFbo(dyeWidth, dyeHeight, GLES30.GL_LINEAR)
            velocity = createDoubleFbo(simWidth, simHeight, GLES30.GL_LINEAR)
            divergence = createFbo(simWidth, simHeight, GLES30.GL_NEAREST)
            curl = createFbo(simWidth, simHeight, GLES30.GL_NEAREST)
            pressure = createDoubleFbo(simWidth, simHeight, GLES30.GL_NEAREST)
        }

        private fun createDoubleFbo(w: Int, h: Int, filter: Int): DoubleFbo =
            DoubleFbo(createFbo(w, h, filter), createFbo(w, h, filter))

        private fun createFbo(w: Int, h: Int, filter: Int): Fbo {
            val fbo = createFboInternal(w, h, GLES30.GL_RGBA16F, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, filter)
            if (fbo != null) return fbo
            return createFboInternal(w, h, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, filter)
                ?: Fbo(0, 0, w, h, 1f / w, 1f / h)
        }

        private fun createFboInternal(
            w: Int,
            h: Int,
            internalFormat: Int,
            format: Int,
            type: Int,
            filter: Int,
        ): Fbo? {
            val texIds = IntArray(1)
            GLES30.glGenTextures(1, texIds, 0)
            val texId = texIds[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internalFormat, w, h, 0, format, type, null)

            val fboIds = IntArray(1)
            GLES30.glGenFramebuffers(1, fboIds, 0)
            val fboId = fboIds[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texId, 0)

            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                GLES30.glDeleteFramebuffers(1, fboIds, 0)
                GLES30.glDeleteTextures(1, texIds, 0)
                return null
            }

            clearFbo(Fbo(fboId, texId, w, h, 1f / w, 1f / h))
            return Fbo(fboId, texId, w, h, 1f / w, 1f / h)
        }

        private fun createProgram(vsSource: String, fsSource: String): Int {
            val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSource)
            val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSource)
            val program = GLES30.glCreateProgram()
            GLES30.glAttachShader(program, vs)
            GLES30.glAttachShader(program, fs)
            GLES30.glLinkProgram(program)
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
            return program
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            return shader
        }

        companion object {
            private const val BASE_VERTEX_SHADER = """#version 300 es
precision highp float;
in vec2 aPosition;
uniform vec2 texelSize;
out vec2 vUv;
out vec2 vL;
out vec2 vR;
out vec2 vT;
out vec2 vB;
void main() {
    vUv = aPosition * 0.5 + 0.5;
    vL = vUv - vec2(texelSize.x, 0.0);
    vR = vUv + vec2(texelSize.x, 0.0);
    vT = vUv + vec2(0.0, texelSize.y);
    vB = vUv - vec2(0.0, texelSize.y);
    gl_Position = vec4(aPosition, 0.0, 1.0);
}
"""

            private const val SPLAT_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uTarget;
uniform float aspectRatio;
uniform vec3 color;
uniform vec2 point;
uniform float radius;
out vec4 fragColor;
void main() {
    vec2 p = vUv - point;
    p.x *= aspectRatio;
    vec3 splat = exp(-dot(p, p) / radius) * color;
    vec3 base = texture(uTarget, vUv).xyz;
    fragColor = vec4(base + splat, 1.0);
}
"""

            private const val ADVECTION_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uVelocity;
uniform sampler2D uSource;
uniform vec2 texelSize;
uniform float dt;
uniform float dissipation;
out vec4 fragColor;
void main() {
    vec2 coord = vUv - dt * texture(uVelocity, vUv).xy * texelSize;
    vec4 result = texture(uSource, coord);
    float decay = 1.0 + (1.0 - dissipation) * 60.0 * dt;
    fragColor = result / decay;
}
"""

            private const val CURL_FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec2 vUv;
in vec2 vL;
in vec2 vR;
in vec2 vT;
in vec2 vB;
uniform sampler2D uVelocity;
out vec4 fragColor;
void main() {
    float L = texture(uVelocity, vL).y;
    float R = texture(uVelocity, vR).y;
    float T = texture(uVelocity, vT).x;
    float B = texture(uVelocity, vB).x;
    float vorticity = R - L - T + B;
    fragColor = vec4(0.5 * vorticity, 0.0, 0.0, 1.0);
}
"""

            private const val VORTICITY_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
in vec2 vL;
in vec2 vR;
in vec2 vT;
in vec2 vB;
uniform sampler2D uVelocity;
uniform sampler2D uCurl;
uniform float curl;
uniform float dt;
out vec4 fragColor;
void main() {
    float L = texture(uCurl, vL).x;
    float R = texture(uCurl, vR).x;
    float T = texture(uCurl, vT).x;
    float B = texture(uCurl, vB).x;
    float C = texture(uCurl, vUv).x;
    vec2 force = 0.5 * vec2(abs(T) - abs(B), abs(R) - abs(L));
    force /= length(force) + 0.0001;
    force *= curl * C;
    force.y *= -1.0;
    vec2 velocity = texture(uVelocity, vUv).xy;
    velocity += force * dt;
    velocity = clamp(velocity, -1000.0, 1000.0);
    fragColor = vec4(velocity, 0.0, 1.0);
}
"""

            private const val DIVERGENCE_FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec2 vUv;
in vec2 vL;
in vec2 vR;
in vec2 vT;
in vec2 vB;
uniform sampler2D uVelocity;
out vec4 fragColor;
void main() {
    float L = texture(uVelocity, vL).x;
    float R = texture(uVelocity, vR).x;
    float T = texture(uVelocity, vT).y;
    float B = texture(uVelocity, vB).y;
    vec2 C = texture(uVelocity, vUv).xy;
    if (vL.x < 0.0) L = -C.x;
    if (vR.x > 1.0) R = -C.x;
    if (vT.y > 1.0) T = -C.y;
    if (vB.y < 0.0) B = -C.y;
    float div = 0.5 * (R - L + T - B);
    fragColor = vec4(div, 0.0, 0.0, 1.0);
}
"""

            private const val CLEAR_FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTexture;
uniform float value;
out vec4 fragColor;
void main() {
    fragColor = value * texture(uTexture, vUv);
}
"""

            private const val PRESSURE_FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec2 vUv;
in vec2 vL;
in vec2 vR;
in vec2 vT;
in vec2 vB;
uniform sampler2D uPressure;
uniform sampler2D uDivergence;
out vec4 fragColor;
void main() {
    float L = texture(uPressure, vL).x;
    float R = texture(uPressure, vR).x;
    float T = texture(uPressure, vT).x;
    float B = texture(uPressure, vB).x;
    float div = texture(uDivergence, vUv).x;
    float pressure = (L + R + B + T - div) * 0.25;
    fragColor = vec4(pressure, 0.0, 0.0, 1.0);
}
"""

            private const val GRADIENT_SUBTRACT_FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec2 vUv;
in vec2 vL;
in vec2 vR;
in vec2 vT;
in vec2 vB;
uniform sampler2D uPressure;
uniform sampler2D uVelocity;
out vec4 fragColor;
void main() {
    float L = texture(uPressure, vL).x;
    float R = texture(uPressure, vR).x;
    float T = texture(uPressure, vT).x;
    float B = texture(uPressure, vB).x;
    vec2 velocity = texture(uVelocity, vUv).xy;
    velocity.xy -= vec2(R - L, T - B);
    fragColor = vec4(velocity, 0.0, 1.0);
}
"""

            private const val DISPLAY_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
in vec2 vL;
in vec2 vR;
in vec2 vT;
in vec2 vB;
uniform sampler2D uTexture;
out vec4 fragColor;
void main() {
    vec3 c = texture(uTexture, vUv).rgb;
    vec3 lc = texture(uTexture, vL).rgb;
    vec3 rc = texture(uTexture, vR).rgb;
    vec3 tc = texture(uTexture, vT).rgb;
    vec3 bc = texture(uTexture, vB).rgb;

    float dx = length(rc) - length(lc);
    float dy = length(tc) - length(bc);
    vec3 n = normalize(vec3(dx, dy, 0.08));
    float diffuse = clamp(dot(n, vec3(0.0, 0.0, 1.0)) + 0.65, 0.7, 1.05);
    c *= diffuse;

    vec3 bg = vec3(0.04, 0.05, 0.08);
    vec3 outColor = bg + c * 0.92;
    float a = max(outColor.r, max(outColor.g, outColor.b));
    fragColor = vec4(outColor, clamp(a, 0.0, 1.0));
}
"""
        }
    }
}
