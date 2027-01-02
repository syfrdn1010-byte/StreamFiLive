package com.streamfi.live.streaming

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import android.view.Surface
import com.pedro.encoder.input.sources.OrientationConfig
import com.pedro.encoder.input.sources.OrientationForced
import com.pedro.encoder.input.sources.video.VideoSource
import com.streamfi.live.model.MediaScaleMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Custom VideoSource that streams any local Photo/Graphic (JPG, PNG, WebP) smoothly at steady FPS
 * into RootEncoder's OpenGL SurfaceTexture.
 * Supports instant hot-swapping between multiple photos, EXIF rotation correction,
 * and FIT (letterbox) vs FILL_CROP (edge-to-edge) framing.
 */
class LocalPhotoVideoSource(
    private val context: Context,
    private val onFirstFrameRendered: () -> Unit = {}
) : VideoSource() {

    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val activeBitmapRef = AtomicReference<Bitmap?>(null)
    private val activeScaleMode = AtomicReference(MediaScaleMode.FIT)

    private var renderThread: Thread? = null
    private var renderSurface: Surface? = null
    private var canvasWidth = 1280
    private var canvasHeight = 720
    private var targetFps = 30
    private var currentUriString: String? = null

    fun setPhoto(uri: Uri, scaleMode: MediaScaleMode = MediaScaleMode.FIT): Boolean {
        activeScaleMode.set(scaleMode)
        val decoded = decodeOrientedBitmap(uri, maxEdge = 1920)
        if (decoded == null) {
            Log.w(TAG, "Unable to decode photo URI: $uri")
            return false
        }
        currentUriString = uri.toString()
        val prev = activeBitmapRef.getAndSet(decoded)
        if (prev != null && prev !== decoded && !prev.isRecycled) {
            // Safe to let GC collect old bitmap after current render cycle finishes
        }
        return true
    }

    fun setScaleMode(mode: MediaScaleMode) {
        activeScaleMode.set(mode)
    }

    override fun create(width: Int, height: Int, fps: Int, rotation: Int): Boolean {
        canvasWidth = width.coerceAtLeast(320)
        canvasHeight = height.coerceAtLeast(180)
        targetFps = fps.coerceIn(15, 60)
        return true
    }

    override fun start(surfaceTexture: SurfaceTexture) {
        this.surfaceTexture = surfaceTexture
        stop()
        running.set(true)

        val w = canvasWidth
        val h = canvasHeight
        runCatching { surfaceTexture.setDefaultBufferSize(w, h) }
        val surface = Surface(surfaceTexture)
        renderSurface = surface

        val thread = Thread({
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val frameIntervalMs = (1000L / targetFps.coerceIn(15, 60)).coerceAtLeast(16L)
            var notifiedFirst = false

            while (running.get() && surface.isValid) {
                val frameStart = System.currentTimeMillis()
                try {
                    val canvas = surface.lockCanvas(null)
                    try {
                        drawPhotoFrame(canvas, activeBitmapRef.get(), activeScaleMode.get(), paint)
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                    if (!notifiedFirst) {
                        notifiedFirst = true
                        onFirstFrameRendered()
                    }
                } catch (e: Exception) {
                    if (running.get()) {
                        Log.w(TAG, "Photo render frame error: ${e.message}")
                    }
                    break
                }
                val elapsed = System.currentTimeMillis() - frameStart
                val sleepMs = (frameIntervalMs - elapsed).coerceAtLeast(4L)
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "StreamFi-PhotoSource")
        renderThread = thread
        thread.start()
    }

    private fun drawPhotoFrame(
        canvas: Canvas,
        bmp: Bitmap?,
        scaleMode: MediaScaleMode,
        paint: Paint
    ) {
        canvas.drawColor(Color.parseColor("#0B0F1A"))
        if (bmp == null || bmp.isRecycled) return

        val bounds = computeDrawBounds(
            srcWidth = bmp.width,
            srcHeight = bmp.height,
            dstWidth = canvas.width,
            dstHeight = canvas.height,
            scaleMode = scaleMode
        )
        val dstRect = RectF(bounds.left, bounds.top, bounds.right, bounds.bottom)
        val srcRect = Rect(0, 0, bmp.width, bmp.height)
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)
    }

    override fun stop() {
        running.set(false)
        val t = renderThread
        renderThread = null
        if (t != null) {
            t.interrupt()
            runCatching { t.join(350L) }
        }
        val surf = renderSurface
        renderSurface = null
        if (surf != null) {
            runCatching { surf.release() }
        }
    }

    override fun release() {
        stop()
    }

    override fun isRunning(): Boolean = running.get()

    override fun getOrientationConfig(): OrientationConfig =
        OrientationConfig(forced = OrientationForced.LANDSCAPE)

    private fun decodeOrientedBitmap(uri: Uri, maxEdge: Int): Bitmap? {
        return try {
            // 1. Probe bounds
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null

            var sampleSize = 1
            while (opts.outWidth / sampleSize > maxEdge * 2 || opts.outHeight / sampleSize > maxEdge * 2) {
                sampleSize *= 2
            }

            // 2. Decode downsampled bitmap
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

            // 3. Apply EXIF rotation if present
            val orientation = runCatching {
                appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                }
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val degrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }

            val oriented = if (degrees != 0f) {
                val matrix = Matrix().apply { postRotate(degrees) }
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also {
                    if (it !== raw) raw.recycle()
                }
            } else {
                raw
            }

            // 4. Cap longest edge to maxEdge to preserve memory & smooth 30fps drawing
            val scale = minOf(maxEdge.toFloat() / oriented.width, maxEdge.toFloat() / oriented.height, 1f)
            if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    oriented,
                    (oriented.width * scale).toInt().coerceAtLeast(1),
                    (oriented.height * scale).toInt().coerceAtLeast(1),
                    true
                ).also {
                    if (it !== oriented) oriented.recycle()
                }
            } else {
                oriented
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error decoding photo $uri", e)
            null
        }
    }

    data class MediaDrawBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    companion object {
        private const val TAG = "LocalPhotoVideoSource"

        /**
         * Computes the target destination bounds for FIT (aspect-preserved letterbox)
         * or FILL_CROP (aspect-preserved center-crop covering the entire canvas).
         */
        fun computeDrawBounds(
            srcWidth: Int,
            srcHeight: Int,
            dstWidth: Int,
            dstHeight: Int,
            scaleMode: MediaScaleMode
        ): MediaDrawBounds {
            val sw = srcWidth.coerceAtLeast(1).toFloat()
            val sh = srcHeight.coerceAtLeast(1).toFloat()
            val dw = dstWidth.coerceAtLeast(1).toFloat()
            val dh = dstHeight.coerceAtLeast(1).toFloat()

            val scale = when (scaleMode) {
                MediaScaleMode.FIT -> minOf(dw / sw, dh / sh)
                MediaScaleMode.FILL_CROP -> maxOf(dw / sw, dh / sh)
            }
            val outW = sw * scale
            val outH = sh * scale
            val left = (dw - outW) / 2f
            val top = (dh - outH) / 2f
            return MediaDrawBounds(left, top, left + outW, top + outH)
        }
    }
}
