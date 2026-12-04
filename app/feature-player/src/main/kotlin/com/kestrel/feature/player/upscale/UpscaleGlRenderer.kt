// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.feature.player.upscale

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Multi-pass real-time OpenGL ES 2.0 GPU video upscaling & SDR picture grading renderer.
 *
 * Architecture guarantees:
 * 1. Binds directly to ExoPlayer via [Surface] -> [SurfaceTexture] (`MediaCodec.setOutputSurface`),
 *    so toggling upscale, changing presets, or dragging sliders NEVER touches ExoPlayer's
 *    MediaSource, HTTP connection, or active server.
 * 2. Upsamples incoming video (360p/480p/720p/1080p/etc.) into high-resolution ping-pong FBOs
 *    up to true 4K UHD (3840x2160) with Catmull-Rom bicubic filtering + multi-pass perceptual
 *    edge restoration, line darkening, and edge-preserving denoise.
 * 3. Automatically steps down FBO resolution on low-VRAM GPUs if 4K allocation fails, and falls
 *    back safely via [onGlError] without ever crashing playback or dropping the server.
 */
@UnstableApi
internal class UpscaleGlRenderer(
    private val requestRenderCallback: () -> Unit,
    private val onSurfaceReady: (Surface) -> Unit,
    private val onSurfaceDestroyed: (Surface) -> Unit,
    private val onOutputSizeChanged: (width: Int, height: Int) -> Unit,
    private val onGlError: (String) -> Unit
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val frameAvailable = AtomicBoolean(false)
    private val hasReceivedFrame = AtomicBoolean(false)
    private val released = AtomicBoolean(false)

    @Volatile
    private var settings: VideoUpscaleSettings = VideoUpscaleSettings.DEFAULT

    @Volatile
    private var videoWidth: Int = 1280

    @Volatile
    private var videoHeight: Int = 720

    @Volatile
    private var pixelWidthHeightRatio: Float = 1.0f

    @Volatile
    private var resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT

    private var surfaceWidth: Int = 1
    private var surfaceHeight: Int = 1
    private var glMaxTextureSize: Int = 4096

    // External OES input from MediaCodec
    private var oesTextureId: Int = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var decoderSurface: Surface? = null
    private val stMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    // Ping-pong high-resolution working FBOs (up to 3840x2160 4K UHD)
    private val fboIds = IntArray(2)
    private val fboTexIds = IntArray(2)
    private var fboWidth: Int = 0
    private var fboHeight: Int = 0
    private var fboFailedMaxDim: Int = Int.MAX_VALUE
    private var lastReportedOutW: Int = 0
    private var lastReportedOutH: Int = 0

    // Shader programs
    private var oesProgram: OesUpsampleProgram? = null
    private var restoreProgram: RestorePassProgram? = null
    private var displayProgram: FinalDisplayProgram? = null

    private var startElapsedMs: Long = SystemClock.elapsedRealtime()
    private var glBroken: Boolean = false

    // Fullscreen quad: (x, y, u, v) interleaved
    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTICES.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTICES)
            position(0)
        }

    fun updateSettings(newSettings: VideoUpscaleSettings) {
        settings = newSettings
        requestRenderCallback()
    }

    fun updateVideoGeometry(width: Int, height: Int, pixelAspect: Float) {
        if (width > 0 && height > 0) {
            videoWidth = width
            videoHeight = height
            pixelWidthHeightRatio = if (pixelAspect > 0f) pixelAspect else 1.0f
            requestRenderCallback()
        }
    }

    fun updateResizeMode(mode: Int) {
        if (resizeMode != mode) {
            resizeMode = mode
            requestRenderCallback()
        }
    }

    override fun onFrameAvailable(st: SurfaceTexture?) {
        frameAvailable.set(true)
        requestRenderCallback()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        released.set(false)
        glBroken = false
        startElapsedMs = SystemClock.elapsedRealtime()
        fboWidth = 0
        fboHeight = 0
        fboFailedMaxDim = Int.MAX_VALUE

        try {
            val maxTex = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            glMaxTextureSize = maxTex[0].coerceIn(1024, 16384)

            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_CULL_FACE)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glClearColor(0f, 0f, 0f, 1f)

            oesProgram = OesUpsampleProgram()
            restoreProgram = RestorePassProgram()
            displayProgram = FinalDisplayProgram()

            // Create OES texture & SurfaceTexture for MediaCodec output
            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            oesTextureId = tex[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

            val st = SurfaceTexture(oesTextureId).apply {
                setOnFrameAvailableListener(this@UpscaleGlRenderer)
            }
            val surface = Surface(st)
            surfaceTexture = st
            decoderSurface = surface
            hasReceivedFrame.set(false)

            mainHandler.post {
                if (!released.get()) {
                    onSurfaceReady(surface)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize OpenGL ES upscale pipeline", t)
            glBroken = true
            mainHandler.post { onGlError(t.message ?: "OpenGL initialization failed") }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
        requestRenderCallback()
    }

    override fun onDrawFrame(gl: GL10?) {
        if (glBroken || released.get()) return
        val st = surfaceTexture ?: return
        val oesProg = oesProgram ?: return
        val restProg = restoreProgram ?: return
        val dispProg = displayProgram ?: return

        try {
            if (frameAvailable.compareAndSet(true, false)) {
                st.updateTexImage()
                st.getTransformMatrix(stMatrix)
                hasReceivedFrame.set(true)
            }

            if (!hasReceivedFrame.get()) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                return
            }

            val cfg = settings
            val eff = cfg.effectiveParams()
            val srcW = videoWidth.coerceAtLeast(64)
            val srcH = videoHeight.coerceAtLeast(64)

            // Compute target working FBO resolution (up to full 3840x2160 4K UHD when upscale enabled)
            val (targetW, targetH) = computeWorkingResolution(srcW, srcH, eff)
            if (!ensurePingPongFbos(targetW, targetH)) {
                glBroken = true
                mainHandler.post { onGlError("Unable to allocate GPU framebuffer") }
                return
            }

            if (fboWidth != lastReportedOutW || fboHeight != lastReportedOutH) {
                lastReportedOutW = fboWidth
                lastReportedOutH = fboHeight
                val reportW = fboWidth
                val reportH = fboHeight
                mainHandler.post { onOutputSizeChanged(reportW, reportH) }
            }

            // ------------------------------------------------------------------
            // PASS 0: External OES -> FBO[0] with Catmull-Rom Bicubic up-to-4K upsample
            // ------------------------------------------------------------------
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[0])
            GLES20.glViewport(0, 0, fboWidth, fboHeight)
            oesProg.draw(
                quadBuffer = quadBuffer,
                oesTexId = oesTextureId,
                texMatrix = stMatrix,
                srcWidth = srcW.toFloat(),
                srcHeight = srcH.toFloat(),
                useBicubic = eff.upscaleEnabled && eff.bicubicUpsample
            )

            var activeFboIndex = 0

            // ------------------------------------------------------------------
            // PASS 1..N: Iterative Super-Resolution Restore / Line Darkening / Denoise
            // ------------------------------------------------------------------
            if (eff.upscaleEnabled && eff.runRestorePass && eff.iterations > 0) {
                val texelX = 1.0f / fboWidth.toFloat()
                val texelY = 1.0f / fboHeight.toFloat()
                val reachScale = (if (eff.wideReach) 1.65f else 1.0f) * (0.65f + eff.detailRange * 0.95f)
                val passDamping = when (eff.iterations) {
                    1 -> 1.0f
                    2 -> 0.72f
                    3 -> 0.56f
                    else -> 0.46f
                }

                for (i in 0 until eff.iterations) {
                    val srcIndex = activeFboIndex
                    val dstIndex = 1 - activeFboIndex
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[dstIndex])
                    GLES20.glViewport(0, 0, fboWidth, fboHeight)
                    restProg.draw(
                        quadBuffer = quadBuffer,
                        inputTexId = fboTexIds[srcIndex],
                        texelX = texelX,
                        texelY = texelY,
                        reachScale = reachScale,
                        restoreStrength = eff.restoreStrength * passDamping,
                        lineDarkening = eff.lineDarkening * passDamping,
                        denoiseStrength = eff.denoiseStrength,
                        edgeThreshold = eff.edgeThreshold,
                        diagonalSamples = eff.diagonalSamples,
                        styleMode = eff.styleShaderIndex
                    )
                    activeFboIndex = dstIndex
                }
            }

            // ------------------------------------------------------------------
            // FINAL PASS: Visual Look + Picture Grading + Video Filter + Grain -> Screen
            // ------------------------------------------------------------------
            val (scaleX, scaleY) = computeDisplayScale(
                viewW = surfaceWidth,
                viewH = surfaceHeight,
                vidW = srcW,
                vidH = srcH,
                pixelAspect = pixelWidthHeightRatio,
                mode = resizeMode
            )

            val elapsedSec = ((SystemClock.elapsedRealtime() - startElapsedMs) % 3_600_000L) / 1000.0f
            val activeLook = if (cfg.upscaleEnabled) cfg.stylizeLook.shaderIndex else 0

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            dispProg.draw(
                quadBuffer = quadBuffer,
                inputTexId = fboTexIds[activeFboIndex],
                fboWidth = fboWidth.toFloat(),
                fboHeight = fboHeight.toFloat(),
                surfaceWidth = surfaceWidth.toFloat(),
                surfaceHeight = surfaceHeight.toFloat(),
                scaleX = scaleX,
                scaleY = scaleY,
                settings = cfg,
                visualLookIndex = activeLook,
                timeSec = elapsedSec
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Error rendering frame in UpscaleGlRenderer", t)
            glBroken = true
            mainHandler.post { onGlError(t.message ?: "OpenGL draw error") }
        }
    }

    /**
     * Releases all GL resources on the GL thread.
     */
    fun releaseOnGlThread() {
        if (!released.compareAndSet(false, true)) return
        val oldSurface = decoderSurface
        decoderSurface = null
        if (oldSurface != null) {
            mainHandler.post { onSurfaceDestroyed(oldSurface) }
        }
        runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null
        runCatching { oldSurface?.release() }

        deleteFbos()
        if (oesTextureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
        runCatching { oesProgram?.release() }
        runCatching { restoreProgram?.release() }
        runCatching { displayProgram?.release() }
        oesProgram = null
        restoreProgram = null
        displayProgram = null
    }

    private fun computeWorkingResolution(
        srcW: Int,
        srcH: Int,
        eff: EffectiveUpscaleParams
    ): Pair<Int, Int> {
        val aspect = (srcW.toFloat() * pixelWidthHeightRatio) / srcH.toFloat().coerceAtLeast(1f)
        val hardCap = min(glMaxTextureSize, fboFailedMaxDim)

        if (!eff.upscaleEnabled) {
            // Picture-only grading (no upscaling): match native source clamped to hardware limit
            val w = min(srcW, hardCap).coerceAtLeast(64)
            val h = min(srcH, hardCap).coerceAtLeast(64)
            return alignEven(w) to alignEven(h)
        }

        // Upscale target up to 4K UHD (3840x2160) preserving aspect ratio
        val maxW = min(eff.targetMaxWidth.coerceAtLeast(srcW), hardCap)
        val maxH = min(eff.targetMaxHeight.coerceAtLeast(srcH), hardCap)

        val targetW: Int
        val targetH: Int
        if (aspect >= 1.0f) {
            val candidateW = maxW
            val candidateH = (candidateW / aspect).roundToInt()
            if (candidateH <= maxH) {
                targetW = candidateW
                targetH = candidateH
            } else {
                targetH = maxH
                targetW = (targetH * aspect).roundToInt()
            }
        } else {
            val candidateH = maxH
            val candidateW = (candidateH * aspect).roundToInt()
            if (candidateW <= maxW) {
                targetW = candidateW
                targetH = candidateH
            } else {
                targetW = maxW
                targetH = (targetW / aspect).roundToInt()
            }
        }

        val finalW = max(srcW, targetW).coerceIn(64, hardCap)
        val finalH = max(srcH, targetH).coerceIn(64, hardCap)
        return alignEven(finalW) to alignEven(finalH)
    }

    private fun ensurePingPongFbos(requestedW: Int, requestedH: Int): Boolean {
        if (fboIds[0] != 0 && fboIds[1] != 0 && fboWidth == requestedW && fboHeight == requestedH) {
            return true
        }

        // Try requested size (up to 4K), gracefully stepping down if GPU VRAM cannot allocate
        val fallbackSteps = listOf(
            requestedW to requestedH,
            min(requestedW, 2560) to min(requestedH, 1440),
            min(requestedW, 1920) to min(requestedH, 1080),
            min(requestedW, 1280) to min(requestedH, 720)
        ).distinct()

        for ((tryW, tryH) in fallbackSteps) {
            val w = alignEven(tryW.coerceAtLeast(64))
            val h = alignEven(tryH.coerceAtLeast(64))
            if (allocateFboPair(w, h)) {
                fboWidth = w
                fboHeight = h
                return true
            }
            // Remember failed upper bound so we don't thrash VRAM on every frame
            fboFailedMaxDim = min(fboFailedMaxDim, max(w, h) - 1)
        }
        return false
    }

    private fun allocateFboPair(width: Int, height: Int): Boolean {
        deleteFbos()
        GLES20.glGenFramebuffers(2, fboIds, 0)
        GLES20.glGenTextures(2, fboTexIds, 0)

        for (i in 0 until 2) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexIds[i])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGBA,
                width,
                height,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                null
            )
            val texErr = GLES20.glGetError()
            if (texErr != GLES20.GL_NO_ERROR) {
                Log.w(TAG, "FBO texture alloc failed for ${width}x${height}: glError=$texErr")
                deleteFbos()
                return false
            }

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[i])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                fboTexIds[i],
                0
            )
            val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                Log.w(TAG, "FBO incomplete for ${width}x${height}: status=$status")
                deleteFbos()
                return false
            }
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return true
    }

    private fun deleteFbos() {
        if (fboIds[0] != 0 || fboIds[1] != 0) {
            GLES20.glDeleteFramebuffers(2, fboIds, 0)
            fboIds[0] = 0
            fboIds[1] = 0
        }
        if (fboTexIds[0] != 0 || fboTexIds[1] != 0) {
            GLES20.glDeleteTextures(2, fboTexIds, 0)
            fboTexIds[0] = 0
            fboTexIds[1] = 0
        }
        fboWidth = 0
        fboHeight = 0
    }

    private fun computeDisplayScale(
        viewW: Int,
        viewH: Int,
        vidW: Int,
        vidH: Int,
        pixelAspect: Float,
        mode: Int
    ): Pair<Float, Float> {
        if (mode == AspectRatioFrameLayout.RESIZE_MODE_FILL) {
            return 1f to 1f
        }
        val viewAspect = viewW.toFloat() / viewH.toFloat().coerceAtLeast(1f)
        val videoAspect = (vidW.toFloat() * pixelAspect) / vidH.toFloat().coerceAtLeast(1f)
        if (viewAspect <= 0f || videoAspect <= 0f) return 1f to 1f

        return when (mode) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> {
                if (videoAspect > viewAspect) {
                    (videoAspect / viewAspect) to 1f
                } else {
                    1f to (viewAspect / videoAspect)
                }
            }
            else -> { // RESIZE_MODE_FIT
                if (videoAspect > viewAspect) {
                    1f to (viewAspect / videoAspect)
                } else {
                    (videoAspect / viewAspect) to 1f
                }
            }
        }
    }

    private fun alignEven(v: Int): Int = (v and 1.inv()).coerceAtLeast(2)

    companion object {
        private const val TAG = "KestrelUpscaleGL"

        private val QUAD_VERTICES = floatArrayOf(
            // x,    y,    u,   v
            -1.0f, -1.0f, 0.0f, 0.0f,
             1.0f, -1.0f, 1.0f, 0.0f,
            -1.0f,  1.0f, 0.0f, 1.0f,
             1.0f,  1.0f, 1.0f, 1.0f
        )

        internal fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
            val program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            val status = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            if (status[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(program)
                GLES20.glDeleteProgram(program)
                throw IllegalStateException("GL program link failed: $log")
            }
            return program
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("GL shader compile failed: $log")
            }
            return shader
        }

        internal fun bindQuadAttributes(buffer: FloatBuffer, posLoc: Int, texLoc: Int) {
            buffer.position(0)
            GLES20.glEnableVertexAttribArray(posLoc)
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, buffer)

            buffer.position(2)
            GLES20.glEnableVertexAttribArray(texLoc)
            GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, buffer)
        }

        internal fun unbindQuadAttributes(posLoc: Int, texLoc: Int) {
            GLES20.glDisableVertexAttribArray(posLoc)
            GLES20.glDisableVertexAttribArray(texLoc)
        }
    }
}

/**
 * Pass 0: OES external video texture -> standard RGBA FBO with Catmull-Rom 16-tap Bicubic upsampling
 * (handles SurfaceTexture transform matrix & hardware crop bounds cleanly).
 */
private class OesUpsampleProgram {
    private val programId = UpscaleGlRenderer.buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
    private val aPosition = GLES20.glGetAttribLocation(programId, "aPosition")
    private val aTexCoord = GLES20.glGetAttribLocation(programId, "aTexCoord")
    private val uTexMatrix = GLES20.glGetUniformLocation(programId, "uTexMatrix")
    private val uSrcSize = GLES20.glGetUniformLocation(programId, "uSrcSize")
    private val uUseBicubic = GLES20.glGetUniformLocation(programId, "uUseBicubic")
    private val uTexture = GLES20.glGetUniformLocation(programId, "uTexture")

    fun draw(
        quadBuffer: FloatBuffer,
        oesTexId: Int,
        texMatrix: FloatArray,
        srcWidth: Float,
        srcHeight: Float,
        useBicubic: Boolean
    ) {
        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glUniform1i(uTexture, 0)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform2f(uSrcSize, srcWidth, srcHeight)
        GLES20.glUniform1i(uUseBicubic, if (useBicubic) 1 else 0)

        UpscaleGlRenderer.bindQuadAttributes(quadBuffer, aPosition, aTexCoord)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        UpscaleGlRenderer.unbindQuadAttributes(aPosition, aTexCoord)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    fun release() {
        GLES20.glDeleteProgram(programId)
    }

    companion object {
        private const val VERTEX_SHADER = """
            precision highp float;
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            varying highp vec2 vUv;
            void main() {
                vUv = aTexCoord;
                gl_Position = vec4(aPosition, 0.0, 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying highp vec2 vUv;
            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            uniform vec2 uSrcSize;
            uniform int uUseBicubic;

            vec2 mapUv(vec2 uv) {
                vec2 clamped = clamp(uv, vec2(0.0005), vec2(0.9995));
                return (uTexMatrix * vec4(clamped, 0.0, 1.0)).xy;
            }

            vec4 catmullWeights(float f) {
                float f2 = f * f;
                float f3 = f2 * f;
                return vec4(
                    -0.5 * f3 + f2 - 0.5 * f,
                     1.5 * f3 - 2.5 * f2 + 1.0,
                    -1.5 * f3 + 2.0 * f2 + 0.5 * f,
                     0.5 * f3 - 0.5 * f2
                );
            }

            void main() {
                if (uUseBicubic == 0) {
                    gl_FragColor = texture2D(uTexture, mapUv(vUv));
                    return;
                }

                // 4-tap bilinear-accelerated Catmull-Rom Bicubic upsampling
                vec2 texPos = vUv * uSrcSize - 0.5;
                vec2 f = fract(texPos);
                vec2 base = (floor(texPos) + 0.5) / uSrcSize;
                vec2 invSize = 1.0 / uSrcSize;

                vec4 wx = catmullWeights(f.x);
                vec4 wy = catmullWeights(f.y);

                vec3 sum = vec3(0.0);
                // Unrolled 4x4 Catmull-Rom kernel clamped against ringing overshoot
                vec3 cMin = vec3(1.0);
                vec3 cMax = vec3(0.0);

                for (int j = -1; j <= 2; j++) {
                    float wj = (j == -1) ? wy.x : ((j == 0) ? wy.y : ((j == 1) ? wy.z : wy.w));
                    vec3 row = vec3(0.0);
                    for (int i = -1; i <= 2; i++) {
                        float wi = (i == -1) ? wx.x : ((i == 0) ? wx.y : ((i == 1) ? wx.z : wx.w));
                        vec3 s = texture2D(uTexture, mapUv(base + vec2(float(i), float(j)) * invSize)).rgb;
                        if (i >= 0 && i <= 1 && j >= 0 && j <= 1) {
                            cMin = min(cMin, s);
                            cMax = max(cMax, s);
                        }
                        row += s * wi;
                    }
                    sum += row * wj;
                }

                // Soft anti-ringing clamp preserves crisp bicubic edges without haloing
                vec3 center = texture2D(uTexture, mapUv(vUv)).rgb;
                vec3 clamped = clamp(sum, cMin - 0.04, cMax + 0.04);
                gl_FragColor = vec4(mix(center, clamped, 0.92), 1.0);
            }
        """
    }
}

/**
 * Pass 1..N: Perceptual Super-Resolution Restore Kernel.
 * Supports 5-tap cross and 9-tap diagonal sampling, wide reach, edge threshold protection,
 * morphological line darkening, and 3 styles (Crisp Edge / De-blur / Clean Denoise).
 */
private class RestorePassProgram {
    private val programId = UpscaleGlRenderer.buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
    private val aPosition = GLES20.glGetAttribLocation(programId, "aPosition")
    private val aTexCoord = GLES20.glGetAttribLocation(programId, "aTexCoord")
    private val uTexture = GLES20.glGetUniformLocation(programId, "uTexture")
    private val uTexelSize = GLES20.glGetUniformLocation(programId, "uTexelSize")
    private val uReachScale = GLES20.glGetUniformLocation(programId, "uReachScale")
    private val uRestoreStrength = GLES20.glGetUniformLocation(programId, "uRestoreStrength")
    private val uLineDarkening = GLES20.glGetUniformLocation(programId, "uLineDarkening")
    private val uDenoiseStrength = GLES20.glGetUniformLocation(programId, "uDenoiseStrength")
    private val uEdgeThreshold = GLES20.glGetUniformLocation(programId, "uEdgeThreshold")
    private val uDiagonalSamples = GLES20.glGetUniformLocation(programId, "uDiagonalSamples")
    private val uStyleMode = GLES20.glGetUniformLocation(programId, "uStyleMode")

    fun draw(
        quadBuffer: FloatBuffer,
        inputTexId: Int,
        texelX: Float,
        texelY: Float,
        reachScale: Float,
        restoreStrength: Float,
        lineDarkening: Float,
        denoiseStrength: Float,
        edgeThreshold: Float,
        diagonalSamples: Boolean,
        styleMode: Int
    ) {
        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexId)
        GLES20.glUniform1i(uTexture, 0)
        GLES20.glUniform2f(uTexelSize, texelX, texelY)
        GLES20.glUniform1f(uReachScale, reachScale)
        GLES20.glUniform1f(uRestoreStrength, restoreStrength)
        GLES20.glUniform1f(uLineDarkening, lineDarkening)
        GLES20.glUniform1f(uDenoiseStrength, denoiseStrength)
        GLES20.glUniform1f(uEdgeThreshold, edgeThreshold)
        GLES20.glUniform1i(uDiagonalSamples, if (diagonalSamples) 1 else 0)
        GLES20.glUniform1i(uStyleMode, styleMode)

        UpscaleGlRenderer.bindQuadAttributes(quadBuffer, aPosition, aTexCoord)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        UpscaleGlRenderer.unbindQuadAttributes(aPosition, aTexCoord)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    fun release() {
        GLES20.glDeleteProgram(programId)
    }

    companion object {
        private const val VERTEX_SHADER = """
            precision highp float;
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            varying highp vec2 vUv;
            void main() {
                vUv = aTexCoord;
                gl_Position = vec4(aPosition, 0.0, 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision highp float;
            varying highp vec2 vUv;
            uniform sampler2D uTexture;
            uniform vec2 uTexelSize;
            uniform float uReachScale;
            uniform float uRestoreStrength;
            uniform float uLineDarkening;
            uniform float uDenoiseStrength;
            uniform float uEdgeThreshold;
            uniform int uDiagonalSamples;
            uniform int uStyleMode; // 0 = Crisp Edge, 1 = De-blur, 2 = Clean Denoise

            float luma(vec3 c) {
                return dot(c, vec3(0.2126, 0.7152, 0.0722));
            }

            void main() {
                vec2 step = uTexelSize * uReachScale;

                vec3 c  = texture2D(uTexture, vUv).rgb;
                vec3 n  = texture2D(uTexture, vUv + vec2(0.0, -step.y)).rgb;
                vec3 s  = texture2D(uTexture, vUv + vec2(0.0,  step.y)).rgb;
                vec3 e  = texture2D(uTexture, vUv + vec2( step.x, 0.0)).rgb;
                vec3 w  = texture2D(uTexture, vUv + vec2(-step.x, 0.0)).rgb;

                vec3 minC = min(c, min(min(n, s), min(e, w)));
                vec3 maxC = max(c, max(max(n, s), max(e, w)));
                vec3 avgCross = (n + s + e + w) * 0.25;

                vec3 avgAll = avgCross;
                float gradMag = 0.0;

                if (uDiagonalSamples == 1) {
                    vec3 nw = texture2D(uTexture, vUv + vec2(-step.x, -step.y)).rgb;
                    vec3 ne = texture2D(uTexture, vUv + vec2( step.x, -step.y)).rgb;
                    vec3 sw = texture2D(uTexture, vUv + vec2(-step.x,  step.y)).rgb;
                    vec3 se = texture2D(uTexture, vUv + vec2( step.x,  step.y)).rgb;

                    minC = min(minC, min(min(nw, ne), min(sw, se)));
                    maxC = max(maxC, max(max(nw, ne), max(sw, se)));
                    avgAll = (avgCross * 2.0 + (nw + ne + sw + se) * 0.25) / 3.0;

                    // Full 3x3 Sobel luminance gradient
                    float gx = -luma(nw) - 2.0 * luma(w) - luma(sw) + luma(ne) + 2.0 * luma(e) + luma(se);
                    float gy = -luma(nw) - 2.0 * luma(n) - luma(ne) + luma(sw) + 2.0 * luma(s) + luma(se);
                    gradMag = sqrt(gx * gx + gy * gy) * 0.25;
                } else {
                    float gx = luma(e) - luma(w);
                    float gy = luma(s) - luma(n);
                    gradMag = sqrt(gx * gx + gy * gy);
                }

                // Edge threshold gate protects smooth skies/gradients from amplification
                float thresh = uEdgeThreshold * 0.35;
                float edgeMask = smoothstep(thresh * 0.5, thresh + 0.08, gradMag);

                vec3 result = c;

                // Optional edge-preserving bilateral denoise (stronger in Clean Denoise mode)
                float effDenoise = (uStyleMode == 2) ? max(uDenoiseStrength, 0.55) : (uDenoiseStrength * 0.55);
                if (effDenoise > 0.01) {
                    float sigma = max(0.03, 0.04 + (1.0 - uEdgeThreshold) * 0.14);
                    float inv2Sig = 1.0 / (2.0 * sigma * sigma);
                    vec3 bSum = c;
                    float wSum = 1.0;

                    float wn = exp(-dot(n - c, n - c) * inv2Sig); bSum += n * wn; wSum += wn;
                    float ws = exp(-dot(s - c, s - c) * inv2Sig); bSum += s * ws; wSum += ws;
                    float we = exp(-dot(e - c, e - c) * inv2Sig); bSum += e * we; wSum += we;
                    float ww = exp(-dot(w - c, w - c) * inv2Sig); bSum += w * ww; wSum += ww;

                    vec3 denoised = bSum / wSum;
                    // Apply stronger smoothing on flat areas, keep edges crisp
                    result = mix(result, denoised, effDenoise * (1.0 - edgeMask * 0.65));
                }

                // Style-specific Super-Resolution detail restoration
                if (uStyleMode == 0) {
                    // CRISP EDGE: Contrast-Adaptive Sharpening (CAS) clamped to local envelope
                    vec3 detail = result - avgAll;
                    float amp = uRestoreStrength * (0.65 + 1.15 * edgeMask);
                    vec3 sharpened = result + detail * amp;
                    // Anti-halo soft clamp
                    vec3 softMin = minC - vec3(0.03 * uRestoreStrength);
                    vec3 softMax = maxC + vec3(0.03 * uRestoreStrength);
                    result = clamp(sharpened, softMin, softMax);
                } else if (uStyleMode == 1) {
                    // DE-BLUR: Wider radius unsharp deconvolution + slope tightening
                    vec2 wideStep = step * 2.0;
                    vec3 wn2 = texture2D(uTexture, vUv + vec2(0.0, -wideStep.y)).rgb;
                    vec3 ws2 = texture2D(uTexture, vUv + vec2(0.0,  wideStep.y)).rgb;
                    vec3 we2 = texture2D(uTexture, vUv + vec2( wideStep.x, 0.0)).rgb;
                    vec3 ww2 = texture2D(uTexture, vUv + vec2(-wideStep.x, 0.0)).rgb;
                    vec3 wideBlur = (wn2 + ws2 + we2 + ww2) * 0.25;
                    vec3 deblurDetail = (result - avgAll) * 0.65 + (result - wideBlur) * 0.60;
                    float amp = uRestoreStrength * (0.85 + 1.25 * edgeMask);
                    result = clamp(result + deblurDetail * amp, minC - 0.05, maxC + 0.05);
                } else {
                    // CLEAN DENOISE: Preserve crisp line edges after block smoothing
                    vec3 detail = result - avgAll;
                    float amp = uRestoreStrength * 0.70 * edgeMask;
                    result = clamp(result + detail * amp, minC - 0.02, maxC + 0.02);
                }

                // Morphological dark-line darkening (valley Laplacian)
                if (uLineDarkening > 0.01) {
                    float cL = luma(result);
                    float avgL = luma(avgAll);
                    float valley = max(0.0, avgL - cL);
                    float darkFactor = clamp(valley * uLineDarkening * 2.4 * (0.4 + 0.6 * edgeMask), 0.0, 0.35);
                    result *= (1.0 - darkFactor);
                }

                gl_FragColor = vec4(clamp(result, 0.0, 1.0), 1.0);
            }
        """
    }
}

/**
 * Final Display Pass: Visual Looks + Picture Tone Preset + Depth/Contrast/Brightness/Saturation/Gamma/Hue
 * + Color Filter + Organic Film Grain + Aspect-Ratio Correct Screen Blit.
 */
private class FinalDisplayProgram {
    private val programId = UpscaleGlRenderer.buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
    private val aPosition = GLES20.glGetAttribLocation(programId, "aPosition")
    private val aTexCoord = GLES20.glGetAttribLocation(programId, "aTexCoord")
    private val uDisplayScale = GLES20.glGetUniformLocation(programId, "uDisplayScale")
    private val uTexture = GLES20.glGetUniformLocation(programId, "uTexture")
    private val uFboSize = GLES20.glGetUniformLocation(programId, "uFboSize")
    private val uSurfaceSize = GLES20.glGetUniformLocation(programId, "uSurfaceSize")

    private val uVisualLook = GLES20.glGetUniformLocation(programId, "uVisualLook")
    private val uPixelBlockPx = GLES20.glGetUniformLocation(programId, "uPixelBlockPx")
    private val uDepth = GLES20.glGetUniformLocation(programId, "uDepth")
    private val uContrast = GLES20.glGetUniformLocation(programId, "uContrast")
    private val uBrightness = GLES20.glGetUniformLocation(programId, "uBrightness")
    private val uSaturation = GLES20.glGetUniformLocation(programId, "uSaturation")
    private val uGamma = GLES20.glGetUniformLocation(programId, "uGamma")
    private val uHueRad = GLES20.glGetUniformLocation(programId, "uHueRad")
    private val uRgbGain = GLES20.glGetUniformLocation(programId, "uRgbGain")
    private val uShadowLift = GLES20.glGetUniformLocation(programId, "uShadowLift")
    private val uBlackCrush = GLES20.glGetUniformLocation(programId, "uBlackCrush")
    private val uColorFilter = GLES20.glGetUniformLocation(programId, "uColorFilter")
    private val uFilmGrain = GLES20.glGetUniformLocation(programId, "uFilmGrain")
    private val uTime = GLES20.glGetUniformLocation(programId, "uTime")

    fun draw(
        quadBuffer: FloatBuffer,
        inputTexId: Int,
        fboWidth: Float,
        fboHeight: Float,
        surfaceWidth: Float,
        surfaceHeight: Float,
        scaleX: Float,
        scaleY: Float,
        settings: VideoUpscaleSettings,
        visualLookIndex: Int,
        timeSec: Float
    ) {
        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexId)
        GLES20.glUniform1i(uTexture, 0)
        GLES20.glUniform2f(uDisplayScale, scaleX, scaleY)
        GLES20.glUniform2f(uFboSize, fboWidth, fboHeight)
        GLES20.glUniform2f(uSurfaceSize, surfaceWidth, surfaceHeight)

        val preset = settings.picturePreset
        GLES20.glUniform1i(uVisualLook, visualLookIndex)
        GLES20.glUniform1f(uPixelBlockPx, settings.pixelBlockSizePx.toFloat())
        GLES20.glUniform1f(uDepth, settings.depthPercent / 100f)
        GLES20.glUniform1f(uContrast, settings.contrast)
        GLES20.glUniform1f(uBrightness, settings.brightness / 100f)
        GLES20.glUniform1f(uSaturation, settings.saturation)
        GLES20.glUniform1f(uGamma, settings.gamma)
        GLES20.glUniform1f(uHueRad, (settings.hueDegrees * Math.PI / 180.0).toFloat())
        GLES20.glUniform3f(uRgbGain, preset.redGain, preset.greenGain, preset.blueGain)
        GLES20.glUniform1f(uShadowLift, preset.shadowLift)
        GLES20.glUniform1f(uBlackCrush, preset.blackCrush)
        GLES20.glUniform1i(uColorFilter, settings.colorFilter.shaderIndex)
        GLES20.glUniform1f(uFilmGrain, settings.filmGrainPercent / 100f)
        GLES20.glUniform1f(uTime, timeSec)

        UpscaleGlRenderer.bindQuadAttributes(quadBuffer, aPosition, aTexCoord)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        UpscaleGlRenderer.unbindQuadAttributes(aPosition, aTexCoord)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    fun release() {
        GLES20.glDeleteProgram(programId)
    }

    companion object {
        private const val VERTEX_SHADER = """
            precision highp float;
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            uniform vec2 uDisplayScale;
            varying highp vec2 vUv;
            void main() {
                vUv = aTexCoord;
                gl_Position = vec4(aPosition * uDisplayScale, 0.0, 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision highp float;
            varying highp vec2 vUv;
            uniform sampler2D uTexture;
            uniform vec2 uFboSize;
            uniform vec2 uSurfaceSize;

            uniform int uVisualLook;      // 0=Clean,1=EdgeClarity,2=ShadowNoir,3=CyberGlow,4=AnalogTape,5=ScanlineTube,6=RetroPixel
            uniform float uPixelBlockPx;
            uniform float uDepth;         // 0..1
            uniform float uContrast;      // 0.5..2.0
            uniform float uBrightness;    // -0.5..0.5
            uniform float uSaturation;    // 0..2.0
            uniform float uGamma;         // 0.5..2.0
            uniform float uHueRad;        // -PI..PI
            uniform vec3 uRgbGain;
            uniform float uShadowLift;
            uniform float uBlackCrush;
            uniform int uColorFilter;     // 0=Off,1=Monochrome,2=AmberSepia,3=RetroFilm
            uniform float uFilmGrain;     // 0..1
            uniform float uTime;

            float luma(vec3 c) {
                return dot(c, vec3(0.2126, 0.7152, 0.0722));
            }

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            vec3 rotateHue(vec3 color, float angle) {
                if (abs(angle) < 0.001) return color;
                const vec3 k = vec3(0.57735027);
                float cosA = cos(angle);
                float sinA = sin(angle);
                return color * cosA + cross(k, color) * sinA + k * dot(k, color) * (1.0 - cosA);
            }

            void main() {
                vec2 texel = 1.0 / max(uFboSize, vec2(1.0));
                vec2 uv = vUv;
                vec3 color;

                // --------------------------------------------------------------
                // 1. Visual Looks (V2)
                // --------------------------------------------------------------
                if (uVisualLook == 6) {
                    // RETRO PIXEL: Screen-space blocky sampling + 8-bit color quantization
                    vec2 blocks = max(uSurfaceSize / max(uPixelBlockPx, 2.0), vec2(8.0));
                    vec2 pUv = (floor(uv * blocks) + 0.5) / blocks;
                    color = texture2D(uTexture, pUv).rgb;
                    color = floor(color * 10.0 + 0.5) / 10.0;
                } else if (uVisualLook == 4) {
                    // ANALOG TAPE (VHS): Chroma bleed, slight jitter, drifting tracking bar, tape noise
                    float trackY = fract(uTime * 0.14);
                    float distTrack = abs(uv.y - trackY);
                    float trackBand = smoothstep(0.032, 0.0, distTrack);
                    float jitter = (hash12(vec2(floor(uv.y * 240.0), floor(uTime * 24.0))) - 0.5) * 0.012 * trackBand;
                    vec2 jUv = vec2(clamp(uv.x + jitter, 0.0, 1.0), uv.y);

                    float bleed = 0.0042;
                    float r = texture2D(uTexture, vec2(clamp(jUv.x + bleed, 0.0, 1.0), jUv.y)).r;
                    float g = texture2D(uTexture, jUv).g;
                    float b = texture2D(uTexture, vec2(clamp(jUv.x - bleed, 0.0, 1.0), jUv.y)).b;
                    color = vec3(r, g, b);

                    float tapeNoise = (hash12(uv * uSurfaceSize * 0.5 + uTime * 37.0) - 0.5) * (0.06 + 0.16 * trackBand);
                    color += vec3(tapeNoise);
                    color = mix(color, color * vec3(1.03, 0.99, 0.94), 0.45);
                } else if (uVisualLook == 1) {
                    // EDGE CLARITY: Halo-free Contrast-Adaptive Sharpening directly on display pass
                    vec3 c = texture2D(uTexture, uv).rgb;
                    vec3 n = texture2D(uTexture, uv + vec2(0.0, -texel.y)).rgb;
                    vec3 s = texture2D(uTexture, uv + vec2(0.0,  texel.y)).rgb;
                    vec3 e = texture2D(uTexture, uv + vec2( texel.x, 0.0)).rgb;
                    vec3 w = texture2D(uTexture, uv + vec2(-texel.x, 0.0)).rgb;
                    vec3 mn = min(c, min(min(n, s), min(e, w)));
                    vec3 mx = max(c, max(max(n, s), max(e, w)));
                    vec3 avg = (n + s + e + w) * 0.25;
                    vec3 sharp = c + (c - avg) * 1.15;
                    color = clamp(sharp, mn - 0.015, mx + 0.015);
                } else {
                    color = texture2D(uTexture, uv).rgb;
                }

                if (uVisualLook == 2) {
                    // SHADOW NOIR: Deep high-contrast B&W + soft cinematic vignette
                    float y = luma(color);
                    y = clamp((y - 0.5) * 1.38 + 0.5, 0.0, 1.0);
                    float d = distance(uv, vec2(0.5));
                    float vig = smoothstep(0.86, 0.28, d);
                    color = vec3(y * (0.68 + 0.32 * vig));
                } else if (uVisualLook == 3) {
                    // CYBER GLOW: Electric chroma highlight bloom + vivid neon balance
                    vec3 b1 = texture2D(uTexture, uv + vec2( texel.x * 2.5,  texel.y * 2.5)).rgb;
                    vec3 b2 = texture2D(uTexture, uv + vec2(-texel.x * 2.5,  texel.y * 2.5)).rgb;
                    vec3 b3 = texture2D(uTexture, uv + vec2( texel.x * 2.5, -texel.y * 2.5)).rgb;
                    vec3 b4 = texture2D(uTexture, uv + vec2(-texel.x * 2.5, -texel.y * 2.5)).rgb;
                    vec3 bloom = max((b1 + b2 + b3 + b4) * 0.25 - vec3(0.42), vec3(0.0)) * 0.72;
                    float y = luma(color);
                    color = mix(vec3(y), color, 1.38) + bloom * vec3(1.12, 0.96, 1.18);
                } else if (uVisualLook == 5) {
                    // SCANLINE TUBE (CRT): Scanlines, RGB phosphor mask, soft glow & subtle edge vignette
                    float scan = 0.84 + 0.16 * sin(uv.y * uSurfaceSize.y * 1.65);
                    float sub = mod(floor(uv.x * uSurfaceSize.x), 3.0);
                    vec3 mask = (sub < 0.5) ? vec3(1.06, 0.94, 0.94)
                               : ((sub < 1.5) ? vec3(0.94, 1.06, 0.94)
                                              : vec3(0.94, 0.94, 1.06));
                    vec3 glow = (
                        texture2D(uTexture, uv + vec2(texel.x * 2.0, 0.0)).rgb +
                        texture2D(uTexture, uv - vec2(texel.x * 2.0, 0.0)).rgb
                    ) * 0.5;
                    color = mix(color, glow, 0.18) * scan * mask;
                    float d = distance(uv, vec2(0.5));
                    color *= smoothstep(0.96, 0.42, d) * 0.25 + 0.75;
                }

                // --------------------------------------------------------------
                // 2. Picture Tone Controls (Depth, Contrast, Brightness, Sat, Gamma, Hue)
                // --------------------------------------------------------------
                // Depth: local micro-contrast pop + smooth S-curve separation
                if (uDepth > 0.005) {
                    vec3 localAvg = (
                        texture2D(uTexture, uv + vec2( texel.x * 3.0, 0.0)).rgb +
                        texture2D(uTexture, uv + vec2(-texel.x * 3.0, 0.0)).rgb +
                        texture2D(uTexture, uv + vec2(0.0,  texel.y * 3.0)).rgb +
                        texture2D(uTexture, uv + vec2(0.0, -texel.y * 3.0)).rgb
                    ) * 0.25;
                    vec3 micro = color - localAvg;
                    color = clamp(color + micro * (uDepth * 0.58), 0.0, 1.0);
                    vec3 sCurve = color * color * (3.0 - 2.0 * color);
                    color = mix(color, sCurve, uDepth * 0.24);
                }

                // Preset RGB balance + shadow lift / OLED black crush
                color *= uRgbGain;
                if (uBlackCrush > 0.0001) {
                    color = max(color - vec3(uBlackCrush), vec3(0.0)) / (1.0 - uBlackCrush);
                }
                if (uShadowLift > 0.0001) {
                    color = color * (1.0 - uShadowLift) + vec3(uShadowLift);
                }

                // Brightness & Contrast
                color = (color - 0.5) * uContrast + 0.5 + vec3(uBrightness);
                color = clamp(color, 0.0, 1.0);

                // Gamma
                if (abs(uGamma - 1.0) > 0.005) {
                    color = pow(max(color, vec3(0.0001)), vec3(1.0 / max(uGamma, 0.1)));
                }

                // Saturation
                if (abs(uSaturation - 1.0) > 0.005) {
                    float y = luma(color);
                    color = mix(vec3(y), color, uSaturation);
                }

                // Hue rotation
                color = rotateHue(color, uHueRad);
                color = clamp(color, 0.0, 1.0);

                // --------------------------------------------------------------
                // 3. Video Filter (Off / Monochrome / Amber Sepia / Retro Film)
                // --------------------------------------------------------------
                if (uColorFilter == 1) {
                    float y = luma(color);
                    color = vec3(y);
                } else if (uColorFilter == 2) {
                    vec3 sep = vec3(
                        dot(color, vec3(0.393, 0.769, 0.189)),
                        dot(color, vec3(0.349, 0.686, 0.168)),
                        dot(color, vec3(0.272, 0.534, 0.131))
                    );
                    color = clamp(sep, 0.0, 1.0);
                } else if (uColorFilter == 3) {
                    vec3 faded = color * 0.90 + vec3(0.05, 0.04, 0.03);
                    vec3 warm = vec3(faded.r * 1.06, faded.g * 1.00, faded.b * 0.87);
                    float d = distance(uv, vec2(0.5));
                    float vig = smoothstep(0.92, 0.35, d);
                    color = clamp(warm * (0.80 + 0.20 * vig), 0.0, 1.0);
                }

                // --------------------------------------------------------------
                // 4. Organic Film Grain
                // --------------------------------------------------------------
                if (uFilmGrain > 0.005) {
                    float seed = fract(uTime * 19.37);
                    float n = hash12(uv * uSurfaceSize + seed * 997.0) - 0.5;
                    float y = luma(color);
                    float midtoneWeight = 1.0 - abs(y * 2.0 - 1.0) * 0.45;
                    color += vec3(n * uFilmGrain * 0.22 * midtoneWeight);
                }

                gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
            }
        """
    }
}
