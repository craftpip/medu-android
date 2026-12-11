// Orbits: based on AudiOrbits by Hexxon (GPLv3), ported from the MĒDU desktop app (src/orbits/).
package pe.boniface.medu.orbits

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import pe.boniface.medu.player.AudioTap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Draws the Orbits [Scene] with the GPU on a thread of its own, at the display's pace
 * ([Choreographer]) or the frame rate Settings asks for. Each subset is drawn as soft point
 * sprites added together, the glow is the picture at a quarter of its size, blurred, and the
 * result goes through the desktop's soft clip over the backdrop. Nothing here waits on, or holds
 * up, the player or the UI: the UI only sets the inputs below.
 */
class OrbitsRenderer(private val surface: SurfaceTexture, viewW: Int, viewH: Int) {
    /** Inputs, set from the UI thread. */
    @Volatile var playing = false
    @Volatile var accent = Rgb(0.95f, 0.75f, 0.25f)
    @Volatile var bg = Rgb(0.25f, 0.23f, 0.22f)
    @Volatile var deep = Rgb(0.09f, 0.08f, 0.08f)
    @Volatile var settings = SceneSettings()
    @Volatile var frameNanos = Orbits.frameNanos(1)

    private val thread = HandlerThread("orbits").apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile private var running = false
    private var listening = false
    private var size = Orbits.renderSize(viewW, viewH)

    fun start() = handler.post {
        running = true
        try {
            setUp()
            AudioTap.listen(true)
            listening = true
            Choreographer.getInstance().postFrameCallback(tick)
        } catch (e: Exception) {
            android.util.Log.w("MEDU", "Orbits: no GPU picture", e)
            running = false
            tearDown()
        }
    }

    fun resize(w: Int, h: Int) = handler.post {
        size = Orbits.renderSize(w, h)
        surface.setDefaultBufferSize(size.first, size.second)
        targetsFor = null
    }

    /** Stops drawing and lets the GPU's things go; the thread ends. [done] runs once that has happened. */
    fun stop(done: () -> Unit = {}) {
        handler.post {
            running = false
            if (listening) AudioTap.listen(false)
            listening = false
            Choreographer.getInstance().removeFrameCallback(tick)
            tearDown()
            done()
            thread.quitSafely()
        }
    }

    // ------------------------------------------------------------ the frame loop (its own thread)

    private var scene: Scene = Scene.with(System.nanoTime())
    private var last = 0L
    private var lastDrawn = 0L
    private var seen = -1L
    private val samples = FloatArray(Spectrum.N)

    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!running) return
            Choreographer.getInstance().postFrameCallback(this)
            val every = frameNanos
            // At a set rate, a frame is skipped until its time has come (a little early is on time).
            if (every > 0 && lastDrawn != 0L && now - lastDrawn < every - 2_000_000L) return
            lastDrawn = now
            val dt = if (last == 0L) 1f / 60f else (now - last) / 1e9f
            last = now
            scene = scene.setSettings(settings)
            val written = AudioTap.read(samples)
            val fresh = written != seen
            seen = written
            scene.step(dt, SceneInput(playing, if (fresh) samples else null, AudioTap.rate, accent, bg, deep))
            try {
                draw()
            } catch (e: Exception) {
                android.util.Log.w("MEDU", "Orbits: drawing failed", e)
                running = false
            }
        }
    }

    // ------------------------------------------------------------ GL

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var pointsProgram = 0
    private var downProgram = 0
    private var blurProgram = 0
    private var composeProgram = 0
    private var pointsBuffer = 0
    private var quadBuffer = 0
    /** Which scene and which shape of each subset the points buffer holds. */
    private var uploadedScene: Scene? = null
    private var uploaded = IntArray(0)
    private var float16 = false
    /** The picture (full size) and the glow (a quarter, two for the blur). */
    private val tex = IntArray(3)
    private val fbo = IntArray(3)
    private var targetsFor: Pair<Int, Int>? = null

    private fun setUp() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT */, EGL14.EGL_NONE,
        )
        var es = 3
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            attribs[9] = EGL14.EGL_OPENGL_ES2_BIT
            es = 2
            check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0) { "no EGL config" }
        }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, es, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        surface.setDefaultBufferSize(size.first, size.second)
        window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(window != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface" }
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "eglMakeCurrent" }
        // Each frame as it comes, so the picture never waits a frame on the display.
        EGL14.eglSwapInterval(display, 0)
        val ext = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
        float16 = es == 3 && ("GL_EXT_color_buffer_half_float" in ext || "GL_EXT_color_buffer_float" in ext)

        pointsProgram = program(POINTS_VS, POINTS_FS)
        downProgram = program(QUAD_VS, DOWN_FS)
        blurProgram = program(QUAD_VS, BLUR_FS)
        composeProgram = program(QUAD_VS, COMPOSE_FS)
        val b = IntArray(2)
        GLES20.glGenBuffers(2, b, 0)
        pointsBuffer = b[0]
        quadBuffer = b[1]
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadBuffer)
        val quad = floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, 8 * 4, quad, GLES20.GL_STATIC_DRAW)
        GLES20.glGenTextures(3, tex, 0)
        GLES20.glGenFramebuffers(3, fbo, 0)
    }

    private fun tearDown() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        if (context != EGL14.EGL_NO_CONTEXT && window != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, window, window, context)
            GLES20.glDeleteTextures(3, tex, 0)
            GLES20.glDeleteFramebuffers(3, fbo, 0)
            GLES20.glDeleteBuffers(2, intArrayOf(pointsBuffer, quadBuffer), 0)
            for (p in intArrayOf(pointsProgram, downProgram, blurProgram, composeProgram)) if (p != 0) GLES20.glDeleteProgram(p)
        }
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
        window = EGL14.EGL_NO_SURFACE
        uploadedScene = null
        targetsFor = null
    }

    /** The picture's and the glow's textures for a [w] × [h] picture. */
    private fun targets(w: Int, h: Int) {
        if (targetsFor == w to h) return
        targetsFor = w to h
        val sizes = listOf(w to h, max(w / 4, 1) to max(h / 4, 1), max(w / 4, 1) to max(h / 4, 1))
        for (i in 0 until 3) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[i])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val (tw, th) = sizes[i]
            if (float16) GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, tw, th, 0, GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
            else GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tw, th, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[i])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[i], 0)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /** The subsets' points into the GPU's buffer: all of them for a new scene, else those with a new shape. */
    private fun upload() {
        val s = scene
        val n = s.settings.points * 2
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, pointsBuffer)
        if (uploadedScene !== s) {
            uploadedScene = s
            val all = FloatArray(s.children.size * n)
            s.children.forEachIndexed { i, c -> c.points.copyInto(all, i * n) }
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, all.size * 4, floats(all), GLES20.GL_DYNAMIC_DRAW)
            uploaded = IntArray(s.children.size) { s.children[it].shape }
            return
        }
        s.children.forEachIndexed { i, c ->
            if (uploaded[i] != c.shape) {
                uploaded[i] = c.shape
                GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, i * n * 4, n * 4, floats(c.points))
            }
        }
    }

    private fun draw() {
        val (w, h) = size
        targets(w, h)
        upload()
        // Values above 1 are kept in a float picture; in a plain one, at half strength.
        val headroom = if (float16) 1f else 0.5f

        // The points, added together.
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
        GLES20.glUseProgram(pointsProgram)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, pointsBuffer)
        val aPos = GLES20.glGetAttribLocation(pointsProgram, "aPos")
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 8, 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(pointsProgram, "uView"), w.toFloat(), h.toFloat())
        val uTurn = GLES20.glGetUniformLocation(pointsProgram, "uTurn")
        val uSize = GLES20.glGetUniformLocation(pointsProgram, "uSize")
        val uRadius = GLES20.glGetUniformLocation(pointsProgram, "uRadius")
        val uColor = GLES20.glGetUniformLocation(pointsProgram, "uColor")
        val sn = sin(scene.turn)
        val cs = cos(scene.turn)
        val points = scene.settings.points
        scene.children.forEachIndexed { i, c ->
            val p = scene.drawParams(c, h) ?: return@forEachIndexed
            GLES20.glUniform2f(uTurn, p.k * cs, p.k * sn)
            if (p.radius <= 1f) {
                // A dot of about a pixel, shared by the four it falls between.
                GLES20.glUniform1f(uSize, 2f)
                GLES20.glUniform1f(uRadius, 0f)
            } else {
                GLES20.glUniform1f(uSize, 2f * p.radius + 1f)
                GLES20.glUniform1f(uRadius, p.radius)
            }
            GLES20.glUniform3f(uColor, p.r * headroom, p.g * headroom, p.b * headroom)
            GLES20.glDrawArrays(GLES20.GL_POINTS, i * points, points)
        }
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisable(GLES20.GL_BLEND)

        val glow = scene.settings.glow
        if (glow) {
            val gw = max(w / 4, 1)
            val gh = max(h / 4, 1)
            // A quarter of the size (each texel the mean of 4 × 4), then blurred across and down, twice.
            pass(downProgram, fbo[1], gw, gh, tex[0]) { GLES20.glUniform2f(it("uStep"), 1f / w, 1f / h) }
            repeat(2) {
                pass(blurProgram, fbo[2], gw, gh, tex[1]) { GLES20.glUniform2f(it("uStep"), 1f / gw, 0f) }
                pass(blurProgram, fbo[1], gw, gh, tex[2]) { GLES20.glUniform2f(it("uStep"), 0f, 1f / gh) }
            }
        }

        // The backdrop, and the light (with its glow) through the soft clip, over the whole window:
        // its real size, which Android may have changed (back from the lock screen it is the
        // view's full size again), so the picture is stretched to fill it, never drawn in a corner.
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        val (sw, sh) = surfaceSize(w, h)
        GLES20.glViewport(0, 0, sw, sh)
        GLES20.glUseProgram(composeProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
        GLES20.glUniform1i(GLES20.glGetUniformLocation(composeProgram, "uScene"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[1])
        GLES20.glUniform1i(GLES20.glGetUniformLocation(composeProgram, "uGlow"), 1)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(composeProgram, "uGlowOn"), if (glow) BLOOM else 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(composeProgram, "uScale"), 1f / headroom)
        val t = scene.top
        val b = scene.bottom
        GLES20.glUniform3f(GLES20.glGetUniformLocation(composeProgram, "uTop"), t.r, t.g, t.b)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(composeProgram, "uBottom"), b.r, b.g, b.b)
        quad(composeProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        EGL14.eglSwapBuffers(display, window)
    }

    private val query = IntArray(1)

    /** The window surface's size in pixels, or [w] × [h] if it can't be read. */
    private fun surfaceSize(w: Int, h: Int): Pair<Int, Int> {
        val sw = if (EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, query, 0)) query[0] else w
        val sh = if (EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, query, 0)) query[0] else h
        return (if (sw > 0) sw else w) to (if (sh > 0) sh else h)
    }

    private inline fun pass(program: Int, target: Int, w: Int, h: Int, source: Int, uniforms: ((String) -> Int) -> Unit) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, source)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0)
        uniforms { GLES20.glGetUniformLocation(program, it) }
        quad(program)
    }

    private fun quad(program: Int) {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadBuffer)
        val a = GLES20.glGetAttribLocation(program, "aPos")
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 8, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(a)
    }

    private fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(p) }
        return p
    }

    private fun floats(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

    private companion object {
        /** The glow's strength (the desktop's BLOOM). */
        const val BLOOM = 2.5f

        // A point: turned and projected as the desktop does (k = focal / distance).
        const val POINTS_VS = """
            attribute vec2 aPos;
            uniform vec2 uView;
            uniform vec2 uTurn;
            uniform float uSize;
            void main() {
                vec2 c = uView * 0.5;
                vec2 s = vec2(c.x + aPos.x * uTurn.x - aPos.y * uTurn.y, c.y - (aPos.x * uTurn.y + aPos.y * uTurn.x));
                gl_Position = vec4(s.x / uView.x * 2.0 - 1.0, 1.0 - s.y / uView.y * 2.0, 0.0, 1.0);
                gl_PointSize = uSize;
            }
        """
        // A soft round dot, brightest in the middle ((1 - q)² as the desktop), or a pixel-sized one shared four ways.
        const val POINTS_FS = """
            precision mediump float;
            uniform vec3 uColor;
            uniform float uRadius;
            uniform float uSize;
            void main() {
                if (uRadius <= 0.0) { gl_FragColor = vec4(uColor * 0.25, 1.0); return; }
                vec2 d = (gl_PointCoord - 0.5) * uSize;
                float q = dot(d, d) / (uRadius * uRadius);
                if (q >= 1.0) discard;
                float w = (1.0 - q) * (1.0 - q);
                gl_FragColor = vec4(uColor * w, 1.0);
            }
        """
        const val QUAD_VS = """
            attribute vec2 aPos;
            varying vec2 vUv;
            void main() { vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }
        """
        // Four bilinear taps: the mean of the 4 × 4 texels a glow texel covers.
        const val DOWN_FS = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform vec2 uStep;
            void main() {
                vec4 s = texture2D(uTex, vUv + uStep * vec2(-1.0, -1.0)) + texture2D(uTex, vUv + uStep * vec2(1.0, -1.0))
                       + texture2D(uTex, vUv + uStep * vec2(-1.0, 1.0)) + texture2D(uTex, vUv + uStep * vec2(1.0, 1.0));
                gl_FragColor = s * 0.25;
            }
        """
        // 1 4 6 4 1, along uStep.
        const val BLUR_FS = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform vec2 uStep;
            void main() {
                gl_FragColor = (texture2D(uTex, vUv - 2.0 * uStep) + 4.0 * texture2D(uTex, vUv - uStep) + 6.0 * texture2D(uTex, vUv)
                    + 4.0 * texture2D(uTex, vUv + uStep) + texture2D(uTex, vUv + 2.0 * uStep)) / 16.0;
            }
        """
        // The backdrop top to bottom, plus the light and its glow through the desktop's soft clip (1 − e^(−1.1 v)).
        const val COMPOSE_FS = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uScene;
            uniform sampler2D uGlow;
            uniform float uGlowOn;
            uniform float uScale;
            uniform vec3 uTop;
            uniform vec3 uBottom;
            void main() {
                vec3 v = texture2D(uScene, vUv).rgb * uScale + texture2D(uGlow, vUv).rgb * uScale * uGlowOn;
                vec3 light = 1.0 - exp(-1.1 * v);
                vec3 bg = mix(uBottom, uTop, vUv.y);
                gl_FragColor = vec4(min(bg + light, 1.0), 1.0);
            }
        """
    }
}
