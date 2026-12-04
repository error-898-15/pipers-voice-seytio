// SPDX-License-Identifier: GPL-3.0-or-later
package com.kestrel.feature.player.upscale

import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.Surface
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware-accelerated OpenGL ES 2.0 video surface for real-time up-to-4K upscaling and SDR grading.
 * Driven strictly on-demand via [SurfaceTexture.OnFrameAvailableListener] to save battery/GPU,
 * with smooth continuous ticking only when animated looks (Analog Tape / Film Grain) are active.
 */
@UnstableApi
class KestrelUpscaleVideoView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    private var rendererRef: UpscaleGlRenderer? = null
    private val isInitialized = AtomicBoolean(false)
    private var continuousAnimEnabled = false

    fun initialize(
        onSurfaceReady: (Surface) -> Unit,
        onSurfaceDestroyed: (Surface) -> Unit,
        onOutputSizeChanged: (width: Int, height: Int) -> Unit,
        onGlError: (String) -> Unit
    ) {
        if (!isInitialized.compareAndSet(false, true)) return
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(PixelFormat.RGBA_8888)
        preserveEGLContextOnPause = true
        keepScreenOn = true

        val glRenderer = UpscaleGlRenderer(
            requestRenderCallback = { requestRender() },
            onSurfaceReady = onSurfaceReady,
            onSurfaceDestroyed = onSurfaceDestroyed,
            onOutputSizeChanged = onOutputSizeChanged,
            onGlError = onGlError
        )
        rendererRef = glRenderer
        setRenderer(glRenderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun updateSettings(settings: VideoUpscaleSettings, isPlaying: Boolean) {
        rendererRef?.updateSettings(settings)
        val wantContinuous = settings.needsContinuousAnimation && isPlaying
        if (continuousAnimEnabled != wantContinuous) {
            continuousAnimEnabled = wantContinuous
            renderMode = if (wantContinuous) RENDERMODE_CONTINUOUSLY else RENDERMODE_WHEN_DIRTY
        }
        requestRender()
    }

    fun updateVideoGeometry(width: Int, height: Int, pixelWidthHeightRatio: Float) {
        rendererRef?.updateVideoGeometry(width, height, pixelWidthHeightRatio)
    }

    fun updateResizeMode(resizeMode: Int) {
        rendererRef?.updateResizeMode(resizeMode)
    }

    fun releaseResources() {
        val renderer = rendererRef ?: return
        queueEvent {
            renderer.releaseOnGlThread()
        }
    }
}
