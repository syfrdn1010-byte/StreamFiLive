package com.streamfi.live.streaming

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.util.Log
import com.pedro.encoder.input.gl.render.filters.*
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender
import com.pedro.library.view.GlStreamInterface
import com.streamfi.live.model.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manages real-time OpenGL video filters & broadcast overlays (Lower-Third Banner,
 * Logo Watermark, Live Sports Scoreboard, and Broadcast Clock) on RootEncoder's GlStreamInterface.
 */
class OverlayRendererManager(private val context: Context) {

    private var colorFilter: BaseFilterRender? = null
    private var transitionFilter: ImageObjectFilterRender? = null
    private var textBannerFilter: ImageObjectFilterRender? = null
    private var logoFilter: ImageObjectFilterRender? = null
    private var scoreboardFilter: ImageObjectFilterRender? = null
    private var clockFilter: ImageObjectFilterRender? = null

    private val transparentPixel: Bitmap by lazy {
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.TRANSPARENT) }
    }
    private val blackTransitionBitmap: Bitmap by lazy {
        Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
    }
    private var activeTransitionBitmap: Bitmap? = null
    private var activeTransitionAlpha: Float = 0f

    private var cachedLogoUri: String? = null
    private var cachedLogoBitmap: Bitmap? = null

    private val clockFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var lastFilterCount = 0
    private var lastLogoX = 75f
    private var lastLogoY = 5f
    private var lastLogoW = 18f
    private var lastLogoH = 12f
    private var lastLogoBitmapWidth = 300
    private var lastLogoBitmapHeight = 90
    private var lastCanvasWidth = 1280
    private var lastCanvasHeight = 720

    fun getActiveFilterCount(): Int = lastFilterCount

    fun getLogoBoundsPercent(): FloatArray? {
        if (logoFilter == null) return null
        return floatArrayOf(lastLogoX, lastLogoY, lastLogoW, lastLogoH)
    }

    /**
     * Pins an outgoing frame bitmap full-screen over the incoming video source (below broadcast overlays)
     * to hide hardware camera switch latency and drive smooth crossfade / dissolve transitions.
     */
    fun showTransitionBitmap(bitmap: Bitmap, alpha: Float = 1f) {
        if (bitmap.isRecycled) return
        val clamped = alpha.coerceIn(0f, 1f)
        activeTransitionBitmap = bitmap
        activeTransitionAlpha = clamped
        val tf = transitionFilter ?: return
        runCatching {
            tf.setImage(bitmap)
            tf.setScale(100f, 100f)
            tf.setPosition(0f, 0f)
            tf.setAlpha(clamped)
        }
    }

    fun showBlackTransition(alpha: Float) {
        showTransitionBitmap(blackTransitionBitmap, alpha)
    }

    fun updateTransitionAlpha(alpha: Float) {
        val clamped = alpha.coerceIn(0f, 1f)
        activeTransitionAlpha = clamped
        val tf = transitionFilter ?: return
        runCatching {
            tf.setAlpha(clamped)
        }
    }

    fun clearTransitionOverlay() {
        activeTransitionBitmap = null
        activeTransitionAlpha = 0f
        val tf = transitionFilter ?: return
        runCatching {
            tf.setAlpha(0f)
            tf.setImage(transparentPixel)
        }
    }

    /**
     * Ultra-fast in-place update for logo drag, scale, and opacity without rebuilding OpenGL filters.
     * Preserves exact bitmap aspect ratio on both Portrait and Landscape stream canvases.
     */
    fun updateLogoTransform(logo: LogoOverlayConfig) {
        val f = logoFilter ?: return
        if (!logo.enabled) return
        runCatching {
            val (wPct, hPct) = computeProportionalSizePercent(
                scalePercent = logo.scalePercent.toFloat(),
                bitmapWidth = lastLogoBitmapWidth,
                bitmapHeight = lastLogoBitmapHeight,
                canvasWidth = lastCanvasWidth,
                canvasHeight = lastCanvasHeight
            )
            val pos = if (logo.useCustomPosition) {
                logo.xPercent.coerceIn(0f, (100f - wPct).coerceAtLeast(0f)) to
                    logo.yPercent.coerceIn(0f, (100f - hPct).coerceAtLeast(0f))
            } else {
                computeSafePosition(logo.position, wPct, hPct)
            }
            f.setScale(wPct, hPct)
            f.setPosition(pos.first, pos.second)
            f.setAlpha((logo.opacityPercent / 100f).coerceIn(0.05f, 1f))
            lastLogoX = pos.first
            lastLogoY = pos.second
            lastLogoW = wPct
            lastLogoH = hPct
        }
    }

    /**
     * Rebuilds the OpenGL filter chain cleanly in deterministic z-order:
     * 1. Color / Beauty Filter
     * 2. Seamless Transition Layer (full-screen crossfade/dip-to-black — stays below overlays)
     * 3. Dual-Camera Picture-in-Picture (Phone Cam over USB Webcam / Screen Capture)
     * 4. Logo Watermark
     * 5. Lower-Third Text Banner
     * 6. Live Scoreboard
     * 7. Live Clock Badge
     */
    fun applyFullState(
        glInterface: GlStreamInterface,
        state: OverlayState,
        pipConfig: DualCameraPipConfig = DualCameraPipConfig(),
        pipManager: DualCameraPipManager? = null,
        allowPip: Boolean = false,
        canvasWidth: Int = lastCanvasWidth,
        canvasHeight: Int = lastCanvasHeight
    ) {
        try {
            lastCanvasWidth = canvasWidth.coerceAtLeast(1)
            lastCanvasHeight = canvasHeight.coerceAtLeast(1)

            pipManager?.stopCamera()
            glInterface.clearFilters()
            colorFilter = null
            transitionFilter = null
            textBannerFilter = null
            logoFilter = null
            scoreboardFilter = null
            clockFilter = null
            var count = 0

            // 1. Color/Beauty filter
            createColorFilter(state.filterPreset)?.let { f ->
                colorFilter = f
                glInterface.addFilter(f)
                count++
            }

            // 2. Always-ready Seamless Transition Layer (preserves active fade if rebuilt mid-transition)
            val tf = ImageObjectFilterRender()
            glInterface.addFilter(tf)
            val activeBmp = activeTransitionBitmap?.takeIf { !it.isRecycled }
            if (activeBmp != null && activeTransitionAlpha > 0f) {
                tf.setImage(activeBmp)
                tf.setAlpha(activeTransitionAlpha)
            } else {
                tf.setImage(transparentPixel)
                tf.setAlpha(0f)
            }
            tf.setScale(100f, 100f)
            tf.setPosition(0f, 0f)
            transitionFilter = tf

            // 3. Dual-Camera Picture-in-Picture
            if (allowPip && pipConfig.enabled && pipManager != null) {
                val pipFilter = pipManager.createPipFilter(pipConfig)
                glInterface.addFilter(pipFilter)
                count++
            }

            // 4. Logo Watermark (aspect-ratio locked for both Portrait & Landscape)
            if (state.logoOverlay.enabled) {
                val bmp = loadLogoBitmap(state.logoOverlay.imageUri)
                if (bmp != null) {
                    val f = ImageObjectFilterRender()
                    glInterface.addFilter(f)
                    f.setImage(bmp)
                    lastLogoBitmapWidth = bmp.width.coerceAtLeast(1)
                    lastLogoBitmapHeight = bmp.height.coerceAtLeast(1)
                    val (wPct, hPct) = computeProportionalSizePercent(
                        scalePercent = state.logoOverlay.scalePercent.toFloat(),
                        bitmapWidth = lastLogoBitmapWidth,
                        bitmapHeight = lastLogoBitmapHeight,
                        canvasWidth = lastCanvasWidth,
                        canvasHeight = lastCanvasHeight
                    )
                    f.setScale(wPct, hPct)
                    val pos = if (state.logoOverlay.useCustomPosition) {
                        state.logoOverlay.xPercent.coerceIn(0f, (100f - wPct).coerceAtLeast(0f)) to
                            state.logoOverlay.yPercent.coerceIn(0f, (100f - hPct).coerceAtLeast(0f))
                    } else {
                        computeSafePosition(state.logoOverlay.position, wPct, hPct)
                    }
                    f.setPosition(pos.first, pos.second)
                    f.setAlpha((state.logoOverlay.opacityPercent / 100f).coerceIn(0.05f, 1f))
                    lastLogoX = pos.first
                    lastLogoY = pos.second
                    lastLogoW = wPct
                    lastLogoH = hPct
                    logoFilter = f
                    count++
                }
            }

            // 3. Lower-Third Text Banner
            if (state.textOverlay.enabled && state.textOverlay.title.isNotBlank()) {
                val bmp = renderLowerThirdBitmap(state.textOverlay)
                val f = ImageObjectFilterRender()
                glInterface.addFilter(f)
                f.setImage(bmp)
                val wPct = 44f
                val hPct = 13f
                f.setScale(wPct, hPct)
                val pos = computeSafePosition(state.textOverlay.position, wPct, hPct)
                f.setPosition(pos.first, pos.second)
                textBannerFilter = f
            }

            // 4. Live Broadcast Scoreboard
            if (state.scoreboard.enabled) {
                val bmp = renderScoreboardBitmap(state.scoreboard)
                val f = ImageObjectFilterRender()
                glInterface.addFilter(f)
                f.setImage(bmp)
                val wPct = 46f
                val hPct = 12.5f
                f.setScale(wPct, hPct)
                val pos = computeSafePosition(state.scoreboard.position, wPct, hPct)
                f.setPosition(pos.first, pos.second)
                scoreboardFilter = f
            }

            // 5. Live Clock Badge
            if (state.clockOverlay.enabled) {
                val bmp = renderClockBitmap()
                val f = ImageObjectFilterRender()
                glInterface.addFilter(f)
                f.setImage(bmp)
                val wPct = 17f
                val hPct = 7f
                f.setScale(wPct, hPct)
                val pos = computeSafePosition(state.clockOverlay.position, wPct, hPct)
                f.setPosition(pos.first, pos.second)
                clockFilter = f
                count++
            }
            lastFilterCount = count
        } catch (e: Exception) {
            Log.e(TAG, "Error applying OpenGL overlay state", e)
        }
    }

    /**
     * Fast in-place bitmap update for the scoreboard (e.g. score +1 or match timer tick)
     * without tearing down the entire filter chain!
     */
    fun refreshScoreboardOnly(scoreboard: ScoreboardConfig) {
        val filter = scoreboardFilter ?: return
        if (!scoreboard.enabled) return
        runCatching {
            filter.setImage(renderScoreboardBitmap(scoreboard))
        }
    }

    /**
     * Fast in-place bitmap update for the live clock every second.
     */
    fun refreshClockOnly(clock: ClockOverlayConfig) {
        val filter = clockFilter ?: return
        if (!clock.enabled) return
        runCatching {
            filter.setImage(renderClockBitmap())
        }
    }

    private fun computeSafePosition(pos: OverlayPosition, wPct: Float, hPct: Float): Pair<Float, Float> {
        val margin = 3f
        val x = when (pos) {
            OverlayPosition.TOP_LEFT, OverlayPosition.BOTTOM_LEFT -> margin
            OverlayPosition.TOP_CENTER, OverlayPosition.BOTTOM_CENTER -> ((100f - wPct) / 2f).coerceAtLeast(margin)
            OverlayPosition.TOP_RIGHT, OverlayPosition.BOTTOM_RIGHT -> (100f - wPct - margin).coerceAtLeast(margin)
        }
        val y = when (pos) {
            OverlayPosition.TOP_LEFT, OverlayPosition.TOP_CENTER, OverlayPosition.TOP_RIGHT -> 5f
            OverlayPosition.BOTTOM_LEFT, OverlayPosition.BOTTOM_CENTER, OverlayPosition.BOTTOM_RIGHT ->
                (100f - hPct - 5f).coerceAtLeast(5f)
        }
        return x to y
    }

    private fun createColorFilter(preset: VideoFilterPreset): BaseFilterRender? {
        return when (preset) {
            VideoFilterPreset.NONE -> null
            VideoFilterPreset.BEAUTY -> BeautyFilterRender()
            VideoFilterPreset.WARM -> TemperatureFilterRender().apply { setTemperature(0.45f) }
            VideoFilterPreset.COOL -> TemperatureFilterRender().apply { setTemperature(-0.45f) }
            VideoFilterPreset.SEPIA -> SepiaFilterRender()
            VideoFilterPreset.GREYSCALE -> GreyScaleFilterRender()
            VideoFilterPreset.CONTRAST -> ContrastFilterRender().apply { setContrast(1.35f) }
            VideoFilterPreset.VIVID -> SaturationFilterRender().apply { setSaturation(0.55f) }
            VideoFilterPreset.SHARPNESS -> SharpnessFilterRender().apply { setSharpness(0.6f) }
            VideoFilterPreset.BLUR -> BlurFilterRender()
            VideoFilterPreset.CARTOON -> CartoonFilterRender()
            VideoFilterPreset.GLITCH -> GlitchFilterRender()
        }
    }

    private fun loadLogoBitmap(uriString: String?): Bitmap? {
        if (uriString.isNullOrBlank()) return createDefaultWatermarkBitmap()
        if (uriString == cachedLogoUri && cachedLogoBitmap != null && !cachedLogoBitmap!!.isRecycled) {
            return cachedLogoBitmap
        }
        return try {
            val uri = Uri.parse(uriString)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val raw = BitmapFactory.decodeStream(stream) ?: return createDefaultWatermarkBitmap()
                val maxDim = 320
                val scale = minOf(maxDim.toFloat() / raw.width, maxDim.toFloat() / raw.height, 1f)
                val scaled = if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        raw,
                        (raw.width * scale).toInt().coerceAtLeast(1),
                        (raw.height * scale).toInt().coerceAtLeast(1),
                        true
                    )
                } else {
                    raw
                }
                cachedLogoUri = uriString
                cachedLogoBitmap = scaled
                scaled
            } ?: createDefaultWatermarkBitmap()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to decode logo URI, using fallback watermark", e)
            createDefaultWatermarkBitmap()
        }
    }

    private fun createDefaultWatermarkBitmap(): Bitmap {
        val w = 300
        val h = 90
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 15, 23, 42)
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 0, 212, 255)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        val rect = RectF(4f, 4f, w - 4f, h - 4f)
        c.drawRoundRect(rect, 20f, 20f, bgPaint)
        c.drawRoundRect(rect, 20f, 20f, strokePaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF2D55.toInt() }
        c.drawCircle(34f, h / 2f, 11f, dotPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        c.drawText("StreamFi LIVE", 58f, h / 2f + 11f, textPaint)
        return bmp
    }

    private fun renderLowerThirdBitmap(config: TextOverlayConfig): Bitmap {
        val w = 880
        val h = 156
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // Dark broadcast glass bar
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), 0f,
                Color.argb(232, 13, 18, 30),
                Color.argb(195, 22, 30, 48),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 22f, 22f, bgPaint)

        // Left crimson/custom accent bar
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = config.accentColor }
        canvas.drawRoundRect(RectF(0f, 0f, 22f, h.toFloat()), 22f, 22f, accentPaint)
        canvas.drawRect(12f, 0f, 22f, h.toFloat(), accentPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = config.textColor
            textSize = 48f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 203, 213, 225)
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }

        if (config.subtitle.isBlank()) {
            canvas.drawText(config.title.take(36), 46f, h / 2f + 16f, titlePaint)
        } else {
            canvas.drawText(config.title.take(34), 46f, 68f, titlePaint)
            canvas.drawText(config.subtitle.take(48), 46f, 118f, subPaint)
        }
        return bmp
    }

    private fun renderScoreboardBitmap(sb: ScoreboardConfig): Bitmap {
        val w = 920
        val h = 136
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(232, 11, 15, 25)
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawRoundRect(RectF(2f, 2f, w - 2f, h - 2f), 20f, 20f, bgPaint)
        canvas.drawRoundRect(RectF(2f, 2f, w - 2f, h - 2f), 20f, 20f, borderPaint)

        // Team A color pill
        val teamAPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = sb.teamAColor }
        canvas.drawRoundRect(RectF(12f, 14f, 34f, h - 14f), 10f, 10f, teamAPaint)

        // Team B color pill
        val teamBPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = sb.teamBColor }
        canvas.drawRoundRect(RectF(w - 34f, 14f, w - 12f, h - 14f), 10f, 10f, teamBPaint)

        // Center timer/period box
        val centerBox = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(240, 30, 41, 59)
        }
        canvas.drawRoundRect(RectF(370f, 12f, 550f, h - 12f), 14f, 14f, centerBox)

        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val scorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF00D4FF.toInt()
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFCBD5E1.toInt()
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val timerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFACC15.toInt()
            textSize = 38f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        // Team A Name & Score
        namePaint.textAlign = Paint.Align.LEFT
        canvas.drawText(sb.teamAName.take(11), 50f, h / 2f + 12f, namePaint)
        canvas.drawText(sb.teamAScore.toString(), 322f, h / 2f + 19f, scorePaint)

        // Center Period + Timer
        val mins = sb.timerSeconds / 60
        val secs = sb.timerSeconds % 60
        val timeStr = String.format(Locale.US, "%02d:%02d", mins, secs)
        canvas.drawText(sb.matchTitle.take(10), w / 2f, 48f, metaPaint)
        canvas.drawText(timeStr, w / 2f, 102f, timerPaint)

        // Team B Score & Name
        canvas.drawText(sb.teamBScore.toString(), 598f, h / 2f + 19f, scorePaint)
        namePaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(sb.teamBName.take(11), w - 50f, h / 2f + 12f, namePaint)

        return bmp
    }

    private fun renderClockBitmap(): Bitmap {
        val w = 290
        val h = 84
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 12, 17, 28)
        }
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 18f, 18f, bgPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF10B981.toInt() }
        canvas.drawCircle(30f, h / 2f, 9f, dotPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        canvas.drawText(clockFormat.format(Date()), 54f, h / 2f + 12f, textPaint)
        return bmp
    }

    companion object {
        private const val TAG = "OverlayRendererManager"

        /**
         * Computes RootEncoder (scaleX%, scaleY%) that preserves the exact bitmap aspect ratio
         * on any canvas orientation (Landscape 16:9 or Portrait 9:16) without squishing.
         *
         * Because RootEncoder interprets scaleX as % of canvasWidth and scaleY as % of canvasHeight:
         *   (scaleY * canvasHeight) / (scaleX * canvasWidth) == bitmapHeight / bitmapWidth
         *   => scaleY = scaleX * (bitmapHeight / bitmapWidth) * (canvasWidth / canvasHeight)
         */
        fun computeProportionalSizePercent(
            scalePercent: Float,
            bitmapWidth: Int,
            bitmapHeight: Int,
            canvasWidth: Int,
            canvasHeight: Int
        ): Pair<Float, Float> {
            val safeBmpW = bitmapWidth.coerceAtLeast(1).toFloat()
            val safeBmpH = bitmapHeight.coerceAtLeast(1).toFloat()
            val safeCanvasW = canvasWidth.coerceAtLeast(1).toFloat()
            val safeCanvasH = canvasHeight.coerceAtLeast(1).toFloat()

            val bmpHOverW = safeBmpH / safeBmpW
            val canvasWOverH = safeCanvasW / safeCanvasH

            var wPct = scalePercent.coerceIn(5f, 50f)
            var hPct = wPct * bmpHOverW * canvasWOverH

            val maxHeightPct = 55f
            if (hPct > maxHeightPct) {
                val ratio = maxHeightPct / hPct
                hPct = maxHeightPct
                wPct *= ratio
            }
            return wPct to hPct
        }
    }
}
