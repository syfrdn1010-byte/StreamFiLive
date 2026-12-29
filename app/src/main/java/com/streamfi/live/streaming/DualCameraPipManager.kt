package com.streamfi.live.streaming

import android.content.Context
import android.graphics.SurfaceTexture
import android.util.Log
import com.pedro.encoder.input.gl.render.filters.`object`.SurfaceFilterRender
import com.pedro.encoder.input.video.Camera2ApiManager
import com.pedro.encoder.input.video.CameraHelper
import com.streamfi.live.model.DualCameraPipConfig
import com.streamfi.live.model.OverlayPosition
import com.streamfi.live.model.PipCameraLens

/**
 * Manages Dual-Camera Picture-in-Picture (PiP):
 * Renders the phone's Front or Back camera via Camera2ApiManager directly onto a
 * RootEncoder OpenGL SurfaceFilterRender layered over the main video source
 * (USB Webcam UVC or Screen Capture Live Game).
 */
class DualCameraPipManager(private val context: Context) {

    private var pipCamera: Camera2ApiManager? = null
    private var pipFilter: SurfaceFilterRender? = null
    private var activeConfig: DualCameraPipConfig = DualCameraPipConfig()

    fun isRunning(): Boolean = pipCamera?.isRunning == true

    fun createPipFilter(config: DualCameraPipConfig): SurfaceFilterRender {
        stopCamera()
        activeConfig = config
        val wPct = config.scalePercent.toFloat().coerceIn(16f, 46f)
        val hPct = (wPct * 0.72f).coerceIn(12f, 42f)
        val (xPct, yPct) = computePipPosition(config.position, wPct, hPct)

        val filter = SurfaceFilterRender { surfaceTexture ->
            startPipCamera(surfaceTexture, config.lens)
        }.apply {
            setScale(wPct, hPct)
            setPosition(xPct, yPct)
        }
        pipFilter = filter
        return filter
    }

    private fun startPipCamera(surfaceTexture: SurfaceTexture, lens: PipCameraLens) {
        try {
            stopCamera()
            val cam = Camera2ApiManager(context)
            val facing = if (lens == PipCameraLens.PHONE_FRONT) {
                CameraHelper.Facing.FRONT
            } else {
                CameraHelper.Facing.BACK
            }
            surfaceTexture.setDefaultBufferSize(640, 480)
            cam.prepareCamera(surfaceTexture, 640, 480, 30, facing)
            cam.openCameraFacing(facing)
            pipCamera = cam
        } catch (e: Exception) {
            Log.e(TAG, "Failed opening Dual-Camera PiP lens ($lens)", e)
        }
    }

    fun stopCamera() {
        try {
            pipCamera?.closeCamera()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing PiP camera", e)
        }
        pipCamera = null
    }

    fun release() {
        stopCamera()
        pipFilter = null
    }

    private fun computePipPosition(pos: OverlayPosition, wPct: Float, hPct: Float): Pair<Float, Float> {
        val margin = 3f
        val x = when (pos) {
            OverlayPosition.TOP_LEFT, OverlayPosition.BOTTOM_LEFT -> margin
            OverlayPosition.TOP_CENTER, OverlayPosition.BOTTOM_CENTER -> ((100f - wPct) / 2f).coerceAtLeast(margin)
            OverlayPosition.TOP_RIGHT, OverlayPosition.BOTTOM_RIGHT -> (100f - wPct - margin).coerceAtLeast(margin)
        }
        val y = when (pos) {
            OverlayPosition.TOP_LEFT, OverlayPosition.TOP_CENTER, OverlayPosition.TOP_RIGHT -> 6f
            OverlayPosition.BOTTOM_LEFT, OverlayPosition.BOTTOM_CENTER, OverlayPosition.BOTTOM_RIGHT ->
                (100f - hPct - 6f).coerceAtLeast(6f)
        }
        return x to y
    }

    companion object {
        private const val TAG = "DualCameraPipManager"
    }
}
