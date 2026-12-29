package com.streamfi.live.streaming

import com.pedro.encoder.input.audio.CustomAudioEffect
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

data class StereoAudioLevels(
    val left: Float = 0f,
    val right: Float = 0f,
    val leftPeak: Float = 0f,
    val rightPeak: Float = 0f,
    val leftDb: Float = -60f,
    val rightDb: Float = -60f,
    val isStereo: Boolean = true
)

/**
 * Real-time PCM 16-bit stereo audio processor that:
 * 1. Applies smooth microphone gain (0%..200%) with hard clamp protection.
 * 2. Measures independent Left (L) and Right (R) channel RMS dB levels + peak-hold
 *    for broadcast-camera style L/R audio indicators.
 */
class AudioMonitorEffect : CustomAudioEffect() {

    private val gainPercent = AtomicInteger(100)
    private val stereoMode = AtomicBoolean(true)
    private val levels = AtomicReference(StereoAudioLevels())

    private var peakLeft = 0f
    private var peakRight = 0f
    private var peakLeftHoldMs = 0L
    private var peakRightHoldMs = 0L

    fun setGainPercent(percent: Int) {
        gainPercent.set(percent.coerceIn(0, 200))
    }

    fun setStereoMode(isStereo: Boolean) {
        stereoMode.set(isStereo)
    }

    fun getStereoLevels(): StereoAudioLevels = levels.get()

    fun getCurrentLevel(): Float {
        val cur = levels.get()
        return maxOf(cur.left, cur.right)
    }

    fun resetLevels() {
        peakLeft = 0f
        peakRight = 0f
        levels.set(StereoAudioLevels(isStereo = stereoMode.get()))
    }

    override fun process(pcmBuffer: ByteArray): ByteArray {
        val gain = gainPercent.get() / 100f
        val isStereo = stereoMode.get()
        val totalSamples = pcmBuffer.size / 2
        if (totalSamples <= 0) return pcmBuffer

        var sumLeft = 0.0
        var sumRight = 0.0
        var countLeft = 0
        var countRight = 0

        var sampleIndex = 0
        var i = 0
        while (i + 1 < pcmBuffer.size) {
            val low = pcmBuffer[i].toInt() and 0xFF
            val high = pcmBuffer[i + 1].toInt()
            val sample = (high shl 8) or low

            val scaled = if (gain != 1.0f) {
                (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            } else {
                sample
            }

            if (gain != 1.0f) {
                pcmBuffer[i] = (scaled and 0xFF).toByte()
                pcmBuffer[i + 1] = ((scaled shr 8) and 0xFF).toByte()
            }

            val norm = scaled / 32768.0
            if (isStereo) {
                if ((sampleIndex and 1) == 0) {
                    sumLeft += norm * norm
                    countLeft++
                } else {
                    sumRight += norm * norm
                    countRight++
                }
            } else {
                sumLeft += norm * norm
                countLeft++
            }
            sampleIndex++
            i += 2
        }

        val rmsL = if (countLeft > 0) sqrt(sumLeft / countLeft) else 0.0
        val rmsR = if (isStereo && countRight > 0) sqrt(sumRight / countRight) else rmsL

        val dbL = (if (rmsL > 1e-6) 20.0 * log10(rmsL) else -60.0).toFloat().coerceIn(-60f, 0f)
        val dbR = (if (rmsR > 1e-6) 20.0 * log10(rmsR) else -60.0).toFloat().coerceIn(-60f, 0f)

        val vuL = ((dbL + 54f) / 54f).coerceIn(0f, 1f)
        val vuR = ((dbR + 54f) / 54f).coerceIn(0f, 1f)

        val prev = levels.get()
        val smoothL = smooth(prev.left, vuL)
        val smoothR = smooth(prev.right, vuR)

        val now = System.currentTimeMillis()
        if (smoothL >= peakLeft) {
            peakLeft = smoothL
            peakLeftHoldMs = now
        } else if (now - peakLeftHoldMs > 750L) {
            peakLeft = (peakLeft - 0.025f).coerceAtLeast(smoothL)
        }

        if (smoothR >= peakRight) {
            peakRight = smoothR
            peakRightHoldMs = now
        } else if (now - peakRightHoldMs > 750L) {
            peakRight = (peakRight - 0.025f).coerceAtLeast(smoothR)
        }

        levels.set(
            StereoAudioLevels(
                left = smoothL,
                right = smoothR,
                leftPeak = peakLeft,
                rightPeak = peakRight,
                leftDb = dbL,
                rightDb = dbR,
                isStereo = isStereo
            )
        )
        return pcmBuffer
    }

    private fun smooth(prev: Float, target: Float): Float {
        val next = if (target >= prev) target else prev * 0.78f + target * 0.22f
        return if (abs(next) < 0.004f) 0f else next
    }
}
