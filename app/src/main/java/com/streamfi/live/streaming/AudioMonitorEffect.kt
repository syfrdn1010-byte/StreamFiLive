package com.streamfi.live.streaming

import com.pedro.encoder.input.audio.CustomAudioEffect
import com.streamfi.live.model.SwitcherMixerSettings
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
 * Real-time PCM 16-bit stereo audio processor & broadcast mixer DSP:
 * 1. Applies Program Master ON/OFF + dB fader AND MIC ON/OFF + dB fader with hard-clip protection.
 * 2. Applies frame-aligned PCM ring-buffer audio delay (0..420ms) for exact lip-sync with HDMI/UVC cameras.
 * 3. Measures independent Left (L) and Right (R) channel RMS dB levels + peak-hold
 *    for broadcast-camera & YoloBox-style L/R audio indicators.
 */
class AudioMonitorEffect : CustomAudioEffect() {

    private val gainPercent = AtomicInteger(100)
    private val programGainBits = AtomicInteger(java.lang.Float.floatToRawIntBits(1.0f))
    private val micGainBits = AtomicInteger(java.lang.Float.floatToRawIntBits(1.0f))
    private val programEnabled = AtomicBoolean(true)
    private val micEnabled = AtomicBoolean(true)
    private val stereoMode = AtomicBoolean(true)
    private val sampleRateHz = AtomicInteger(44100)
    private val delayMs = AtomicInteger(0)
    private val levels = AtomicReference(StereoAudioLevels())

    private var delayBuffer = ByteArray(0)
    private var delayWritePos = 0
    private var lastDelayBufferBytes = 0

    private var peakLeft = 0f
    private var peakRight = 0f
    private var peakLeftHoldMs = 0L
    private var peakRightHoldMs = 0L

    fun setGainPercent(percent: Int) {
        val clamped = percent.coerceIn(0, 200)
        gainPercent.set(clamped)
        micGainBits.set(java.lang.Float.floatToRawIntBits(clamped / 100f))
    }

    fun applyMixerSettings(settings: SwitcherMixerSettings, sampleRate: Int = sampleRateHz.get()) {
        programEnabled.set(settings.programEnabled)
        programGainBits.set(
            java.lang.Float.floatToRawIntBits(SwitcherMixerSettings.dbToLinearGain(settings.programGainDb))
        )
        micEnabled.set(settings.micEnabled)
        val micLinear = SwitcherMixerSettings.dbToLinearGain(settings.micGainDb)
        micGainBits.set(java.lang.Float.floatToRawIntBits(micLinear))
        gainPercent.set((micLinear * 100f).toInt().coerceIn(0, 320))
        sampleRateHz.set(sampleRate.coerceIn(8000, 96000))
        delayMs.set(settings.micDelayMs.coerceIn(0, 420))
    }

    fun setDelayMs(ms: Int, sampleRate: Int = sampleRateHz.get()) {
        sampleRateHz.set(sampleRate.coerceIn(8000, 96000))
        delayMs.set(ms.coerceIn(0, 420))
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
        val isStereo = stereoMode.get()
        val totalSamples = pcmBuffer.size / 2
        if (totalSamples <= 0) return pcmBuffer

        // 1. Apply frame-aligned PCM audio sync delay (0..420ms) if active
        val targetDelayMs = delayMs.get()
        if (targetDelayMs > 0) {
            applyRingBufferDelay(pcmBuffer, targetDelayMs, isStereo)
        } else if (lastDelayBufferBytes != 0) {
            delayBuffer = ByteArray(0)
            delayWritePos = 0
            lastDelayBufferBytes = 0
        }

        // 2. Compute effective linear gain from Program Master * Mic channel
        val pgmLinear = if (programEnabled.get()) java.lang.Float.intBitsToFloat(programGainBits.get()) else 0f
        val micLinear = if (micEnabled.get()) java.lang.Float.intBitsToFloat(micGainBits.get()) else 0f
        val gain = (pgmLinear * micLinear).coerceIn(0f, 4.0f)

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

    private fun applyRingBufferDelay(pcmBuffer: ByteArray, delayMillis: Int, isStereo: Boolean) {
        val channels = if (isStereo) 2 else 1
        val frameBytes = channels * 2
        val rawDelayBytes = ((sampleRateHz.get().toLong() * delayMillis * frameBytes) / 1000L).toInt()
        val alignedDelayBytes = ((rawDelayBytes / frameBytes) * frameBytes).coerceAtLeast(frameBytes)

        if (alignedDelayBytes != lastDelayBufferBytes || delayBuffer.size != alignedDelayBytes) {
            delayBuffer = ByteArray(alignedDelayBytes)
            delayWritePos = 0
            lastDelayBufferBytes = alignedDelayBytes
        }

        val bufLen = delayBuffer.size
        var pos = delayWritePos
        for (i in pcmBuffer.indices) {
            val delayedByte = delayBuffer[pos]
            delayBuffer[pos] = pcmBuffer[i]
            pcmBuffer[i] = delayedByte
            pos++
            if (pos >= bufLen) pos = 0
        }
        delayWritePos = pos
    }

    private fun smooth(prev: Float, target: Float): Float {
        val next = if (target >= prev) target else prev * 0.78f + target * 0.22f
        return if (abs(next) < 0.004f) 0f else next
    }
}
