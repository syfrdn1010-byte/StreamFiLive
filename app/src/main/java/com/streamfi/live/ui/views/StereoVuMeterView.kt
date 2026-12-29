package com.streamfi.live.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.streamfi.live.streaming.StereoAudioLevels

/**
 * Cinema / DSLR camera-style Dual-Channel (L / R) segmented LED audio level meter
 * with green (-54..-12dB), amber (-12..-3dB), crimson clipping (-3..0dB) zones,
 * peak-hold markers, and dB tick scale.
 */
class StereoVuMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var leftLevel = 0f
    private var rightLevel = 0f
    private var leftPeak = 0f
    private var rightPeak = 0f
    private var isMuted = false

    private val segmentCount = 24
    private val rect = RectF()

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        textSize = sp(9.5f)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val scalePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textSize = sp(7.5f)
        typeface = Typeface.MONOSPACE
    }
    private val segOffPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A3346")
    }
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
    }
    private val yellowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
    }
    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF2D55")
    }
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF2D55")
        textSize = sp(9f)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    fun updateLevels(levels: StereoAudioLevels, muted: Boolean) {
        isMuted = muted
        if (muted) {
            leftLevel = 0f
            rightLevel = 0f
            leftPeak = 0f
            rightPeak = 0f
        } else {
            leftLevel = levels.left.coerceIn(0f, 1f)
            rightLevel = levels.right.coerceIn(0f, 1f)
            leftPeak = levels.leftPeak.coerceIn(0f, 1f)
            rightPeak = levels.rightPeak.coerceIn(0f, 1f)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val labelWidth = dp(14f)
        val barStart = labelWidth
        val barEnd = w - dp(2f)
        val barWidth = (barEnd - barStart).coerceAtLeast(10f)

        val rowHeight = dp(6.5f)
        val rowGap = dp(3.5f)
        val topL = dp(2f)
        val topR = topL + rowHeight + rowGap

        // Draw L and R labels
        canvas.drawText("L", dp(2f), topL + rowHeight - dp(0.5f), labelPaint)
        canvas.drawText("R", dp(2f), topR + rowHeight - dp(0.5f), labelPaint)

        // Draw L and R segmented bars
        drawChannelBar(canvas, barStart, topL, barWidth, rowHeight, leftLevel, leftPeak)
        drawChannelBar(canvas, barStart, topR, barWidth, rowHeight, rightLevel, rightPeak)

        // Draw dB scale below R bar
        val scaleY = topR + rowHeight + dp(8.5f)
        if (isMuted) {
            canvas.drawText("MUTED", barStart, scaleY, mutedPaint)
        } else {
            val marks = listOf(
                0.0f to "-54",
                0.45f to "-24",
                0.72f to "-12",
                0.86f to "-6",
                0.96f to "0dB"
            )
            for ((frac, text) in marks) {
                val x = (barStart + barWidth * frac).coerceAtMost(barEnd - scalePaint.measureText(text))
                canvas.drawText(text, x, scaleY, scalePaint)
            }
        }
    }

    private fun drawChannelBar(
        canvas: Canvas,
        startX: Float,
        topY: Float,
        totalW: Float,
        barH: Float,
        level: Float,
        peak: Float
    ) {
        val gap = dp(1.5f)
        val segW = ((totalW - gap * (segmentCount - 1)) / segmentCount).coerceAtLeast(2f)
        val radius = dp(1.2f)
        val activeSegs = (level * segmentCount).toInt()
        val peakSeg = ((peak * segmentCount).toInt() - 1).coerceIn(-1, segmentCount - 1)

        for (i in 0 until segmentCount) {
            val sx = startX + i * (segW + gap)
            rect.set(sx, topY, sx + segW, topY + barH)
            val frac = (i + 1).toFloat() / segmentCount
            val paint = when {
                i == peakSeg && peak > 0.03f -> if (frac > 0.88f) redPaint else peakPaint
                i < activeSegs -> when {
                    frac > 0.88f -> redPaint
                    frac > 0.68f -> yellowPaint
                    else -> greenPaint
                }
                else -> segOffPaint
            }
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity
}
