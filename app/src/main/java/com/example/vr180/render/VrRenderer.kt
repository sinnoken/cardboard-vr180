package com.example.vr180.render

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.SystemClock
import android.view.Surface
import com.example.vr180.model.LensProfile
import com.example.vr180.model.SceneCalib
import com.example.vr180.model.VerticalAlignment
import com.example.vr180.model.VideoLayout
import com.example.vr180.player.theaterScreenHalf
import com.example.vr180.tracking.HeadTracker
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * Hardware decoder → SurfaceTexture (OES external texture, zero-copy) → shaders here → screen.
 * All parameters are exchanged as @Volatile immutable objects; menu logic runs in [frameHook] on the GL thread.
 */
class VrRenderer(
    private val tracker: HeadTracker,
    private val onVideoSurface: (Surface) -> Unit,
) : GLSurfaceView.Renderer {

    enum class Mode(val id: Int) { VIDEO(0), GRID(1), NONIUS(2), CENTER(3) }

    @Volatile var lens: LensProfile = LensProfile.cardboardDefault()
    @Volatile var scene: SceneCalib = SceneCalib()
    @Volatile var pxPerMm: Float = 16f
    @Volatile var mode: Mode = Mode.VIDEO
    @Volatile var guide: Boolean = false
    @Volatile var hasVideo: Boolean = false
    @Volatile var videoZoom: Float = 1f
        private set

    /** Decision result used when the video type is set to "auto" (the player updates it from the file name and header). */
    @Volatile var autoLayout: VideoLayout = VideoLayout.VR180

    /** Video aspect ratio (including pixel aspect); theater-mode screens follow this ratio so the picture is not distorted. */
    @Volatile var videoAspect: Float = 16f / 9f

    fun adjustVideoZoom(delta: Float) {
        videoZoom = (videoZoom + delta).coerceIn(VIDEO_ZOOM_MIN, VIDEO_ZOOM_MAX)
    }

    /**
     * When switching videos, stop taking new frames and keep the texture on the last frame of the previous video. Between the old decoder shutting down and the new video's first frame,
     * some decoders output blank or black frames; not taking them avoids a black flash. The player releases this when the new video's first frame arrives.
     */
    @Volatile var holdVideoFrame: Boolean = false

    /**
     * When switching videos, fade the picture dim (true), then smoothly restore it when the new video arrives (false). When the two videos differ a lot in brightness,
     * this avoids a sudden brightness change that hurts the eyes.
     */
    @Volatile var dimVideo: Boolean = false
    private var videoGain = 1f
    private var lastFrameNanos = 0L

    /** Called every frame on the GL thread with the head matrix; the menu does gaze detection and redraw here. */
    var frameHook: ((head: FloatArray) -> Unit)? = null

    // Menu panel (GL thread access only)
    var uiOn = false
    var uiF = floatArrayOf(0f, 0f, -1f)
    var uiR = floatArrayOf(1f, 0f, 0f)
    var uiU = floatArrayOf(0f, 1f, 0f)
    var uiHalf = floatArrayOf(0.5f, 0.42f)

    private var program = 0
    private var videoTex = 0
    private var uiTex = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    @Volatile private var frameAvailable = false
    private val texMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private var width = 1
    private var height = 1

    /** Screen height (the short side in landscape), in millimeters. 0 until the GL surface is created. */
    val screenHeightMm: Float get() = if (height > 1 && pxPerMm > 0f) height / pxPerMm else 0f
    private val loc = HashMap<String, Int>()

    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        releaseSurface()
        program = buildProgram(Shaders.VERTEX, Shaders.FRAGMENT)
        listOf(
            "uVideo", "uUi", "uTexMatrix", "uWorldFromEye", "uContentFromEye", "uLensCenter",
            "uPxPerTan", "uK", "uMaxTan", "uVideoOffset", "uEye", "uMode", "uHasVideo", "uGuide",
            "uUiOn", "uUiF", "uUiR", "uUiU", "uUiHalf", "uVideoGain", "uVideoZoom", "uLayout", "uScreenHalf",
        ).forEach { loc[it] = GLES30.glGetUniformLocation(program, it) }

        val ids = IntArray(2)
        GLES30.glGenTextures(2, ids, 0)
        videoTex = ids[0]; uiTex = ids[1]

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, uiTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        // Start with a 1x1 transparent texture
        uiTexW = 0; uiTexH = 0
        uploadUi(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))

        val st = SurfaceTexture(videoTex).apply { setOnFrameAvailableListener { frameAvailable = true } }
        surfaceTexture = st
        surface = Surface(st).also(onVideoSurface)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
    }

    private var uiTexW = 0
    private var uiTexH = 0

    /** Call on the GL thread only. When the size is unchanged, only update the content (texSubImage2D) and do not reallocate the 4.8 MB texture. */
    fun uploadUi(bmp: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, uiTex)
        if (bmp.width == uiTexW && bmp.height == uiTexH) {
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
        } else {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            uiTexW = bmp.width; uiTexH = bmp.height
        }
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (frameAvailable && !holdVideoFrame) {
            frameAvailable = false
            surfaceTexture?.updateTexImage()
            surfaceTexture?.getTransformMatrix(texMatrix)
        }
        // The sensor timestamp uses the same time base as elapsedRealtimeNanos (including deep sleep); with nanoTime the sample age would always be 0
        frameHook?.invoke(tracker.headMatrix(SystemClock.elapsedRealtimeNanos()))
        // Menu redraw and texture upload can take several ms: the head direction used for the picture is re-read after that, not taken from before
        val now = SystemClock.elapsedRealtimeNanos()
        val head = tracker.headMatrix(now)
        updateVideoGain(now)

        val l = lens; val s = scene; val m = mode
        val pxmm = pxPerMm
        val halfSep = l.interLensMm / 2f * pxmm
        val cy = when (l.alignment) {
            VerticalAlignment.BOTTOM -> l.lensHeightMm * pxmm
            VerticalAlignment.TOP -> height - l.lensHeightMm * pxmm
            VerticalAlignment.CENTER -> height / 2f + l.lensHeightMm * pxmm
        }
        val offX = l.offsetXMm * pxmm
        // When the phone is tilted, only the lens center positions change: the two centers separate along the tilted line.
        // The picture itself is not rotated: the gyro measures the phone's orientation, and the picture is already kept level with the world.
        val tilt = rad(l.tiltDeg)
        val sepX = halfSep * cos(tilt)
        val sepY = halfSep * sin(tilt)

        // Scene calibration: content ← world = Rs⁻¹; per-eye correction (vertical offset, convergence) is split equally between the eyes
        val rs = M3.mul(M3.rotY(rad(s.yawDeg)), M3.rotX(rad(s.pitchDeg)), M3.rotZ(rad(s.rollDeg)))
        val contentFromWorld = M3.transpose(rs)

        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)   // The clear honours it, and it is still on from the last frame
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex)
        GLES30.glUniform1i(loc["uVideo"]!!, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, uiTex)
        GLES30.glUniform1i(loc["uUi"]!!, 1)

        GLES30.glUniformMatrix4fv(loc["uTexMatrix"]!!, 1, false, texMatrix, 0)
        GLES30.glUniformMatrix3fv(loc["uWorldFromEye"]!!, 1, true, head, 0)
        val pxPerTan = l.screenToLensMm * pxmm
        val maxTan = tan(rad(l.halfFovDeg))
        GLES30.glUniform1f(loc["uPxPerTan"]!!, pxPerTan)
        GLES30.glUniform2f(loc["uK"]!!, l.k1, l.k2)
        GLES30.glUniform1f(loc["uMaxTan"]!!, maxTan)
        GLES30.glUniform1i(loc["uMode"]!!, m.id)
        GLES30.glUniform1i(loc["uHasVideo"]!!, if (hasVideo) 1 else 0)
        GLES30.glUniform1f(loc["uVideoGain"]!!, videoGain)
        GLES30.glUniform1f(loc["uVideoZoom"]!!, videoZoom)
        val layout = s.layout.effective(autoLayout)
        GLES30.glUniform1i(loc["uLayout"]!!, when (layout) {
            VideoLayout.FLAT -> 1
            VideoLayout.FLAT_SBS -> 2
            else -> 0
        })
        val screen = theaterScreenHalf(videoAspect, layout == VideoLayout.FLAT_SBS, videoZoom)
        GLES30.glUniform2f(loc["uScreenHalf"]!!, screen.first, screen.second)
        GLES30.glUniform1i(loc["uGuide"]!!, if (guide) 1 else 0)
        GLES30.glUniform1i(loc["uUiOn"]!!, if (uiOn) 1 else 0)
        GLES30.glUniform3fv(loc["uUiF"]!!, 1, uiF, 0)
        GLES30.glUniform3fv(loc["uUiR"]!!, 1, uiR, 0)
        GLES30.glUniform3fv(loc["uUiU"]!!, 1, uiU, 0)
        GLES30.glUniform2fv(loc["uUiHalf"]!!, 1, uiHalf, 0)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quad)

        // Pixels outside the visible square are black anyway; skipping them saves the full shader and the 8K texture read
        val visibleHalfPx = visibleHalfTan(l.k1, l.k2, maxTan)?.times(pxPerTan)
        if (visibleHalfPx != null) GLES30.glEnable(GLES30.GL_SCISSOR_TEST)

        for (eye in 0..1) {
            val sign = if (eye == 0) 1f else -1f
            val adj = M3.mul(
                M3.rotY(rad(sign * s.convergenceDeg / 2f)),
                M3.rotX(rad(sign * s.eyeVerticalDeg / 2f)),
            )
            val contentFromEye = M3.mul(adj, contentFromWorld, head)
            val side = if (eye == 0) -1f else 1f
            val cx = width / 2f + offX + side * sepX
            val cyEye = cy + side * sepY
            val useRightHalf = (eye == 1) != s.swapEyes

            val left = eye * width / 2
            GLES30.glViewport(left, 0, width / 2, height)
            if (visibleHalfPx != null) {
                val (x, w) = pixelSpan(cx, visibleHalfPx, left, left + width / 2)
                val (y, h) = pixelSpan(cyEye, visibleHalfPx, 0, height)
                GLES30.glScissor(x, y, w, h)
            }
            GLES30.glUniform1i(loc["uEye"]!!, eye)
            GLES30.glUniform2f(loc["uLensCenter"]!!, cx, cyEye)
            GLES30.glUniform1f(loc["uVideoOffset"]!!, if (useRightHalf) 0.5f else 0f)
            GLES30.glUniformMatrix3fv(loc["uContentFromEye"]!!, 1, true, contentFromEye, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    /** Dim to 35% over about 0.25 s and restore over about 0.4 s; computed from the actual elapsed time, independent of the frame rate. */
    private fun updateVideoGain(now: Long) {
        val dt = if (lastFrameNanos == 0L) 0f else ((now - lastFrameNanos) * 1e-9f).coerceIn(0f, 0.1f)
        lastFrameNanos = now
        videoGain = if (dimVideo) (videoGain - dt * (1f - DIM_GAIN) / 0.25f).coerceAtLeast(DIM_GAIN)
            else (videoGain + dt * (1f - DIM_GAIN) / 0.4f).coerceAtMost(1f)
    }

    fun release() = releaseSurface()

    private fun releaseSurface() {
        surface?.release(); surface = null
        surfaceTexture?.release(); surfaceTexture = null
    }

    private fun rad(deg: Float) = Math.toRadians(deg.toDouble()).toFloat()

    private fun buildProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val sh = GLES30.glCreateShader(type)
            GLES30.glShaderSource(sh, src)
            GLES30.glCompileShader(sh)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader compile failed: " + GLES30.glGetShaderInfoLog(sh) }
            return sh
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader link failed: " + GLES30.glGetProgramInfoLog(p) }
        return p
    }

    companion object {
        private const val DIM_GAIN = 0.35f   // brightness dimmed to when switching videos
        const val VIDEO_ZOOM_MIN = 0.5f
        const val VIDEO_ZOOM_MAX = 1.5f
        const val VIDEO_ZOOM_STEP = 0.1f
    }
}
