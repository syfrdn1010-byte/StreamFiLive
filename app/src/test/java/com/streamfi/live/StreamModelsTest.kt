package com.streamfi.live

import com.serenegiant.usb.UVCCamera
import com.streamfi.live.model.*
import com.streamfi.live.streaming.AudioMonitorEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamModelsTest {

    @Test
    fun testBuildEndpointUrlForRtmpAndSrt() {
        val yt = StreamDestination(
            name = "YT",
            platform = PlatformType.YOUTUBE,
            serverUrl = "rtmp://a.rtmp.youtube.com/live2/",
            streamKey = "abcd-1234"
        )
        assertEquals("rtmp://a.rtmp.youtube.com/live2/abcd-1234", yt.buildEndpointUrl())

        val tiktokNoSlash = StreamDestination(
            name = "TT",
            platform = PlatformType.TIKTOK,
            serverUrl = "rtmp://push.tiktokv.com/live",
            streamKey = "stream-key-99"
        )
        assertEquals("rtmp://push.tiktokv.com/live/stream-key-99", tiktokNoSlash.buildEndpointUrl())

        val srt = StreamDestination(
            name = "SRT",
            platform = PlatformType.SRT,
            serverUrl = "srt://1.2.3.4:9000?streamid=live",
            streamKey = "ignored"
        )
        assertEquals("srt://1.2.3.4:9000?streamid=live", srt.buildEndpointUrl())
    }

    @Test
    fun testUvcResolutionFormatting() {
        val mjpeg = UvcResolutionOption(1920, 1080, 30, UVCCamera.UVC_VS_FRAME_MJPEG)
        assertEquals("MJPEG", mjpeg.formatLabel)
        assertEquals("FHD", mjpeg.qualityTag)
        assertEquals("1920x1080 @ 30fps (MJPEG)", mjpeg.label())

        val yuyv = UvcResolutionOption(1280, 720, 15, UVCCamera.UVC_VS_FRAME_UNCOMPRESSED)
        assertEquals("YUYV", yuyv.formatLabel)
        assertEquals("HD", yuyv.qualityTag)
    }

    @Test
    fun testOrientationDimensions() {
        assertEquals(1920, OutputResolutionPreset.FHD_1080P.widthFor(StreamOrientation.LANDSCAPE))
        assertEquals(1080, OutputResolutionPreset.FHD_1080P.heightFor(StreamOrientation.LANDSCAPE))
        assertEquals(1080, OutputResolutionPreset.FHD_1080P.widthFor(StreamOrientation.PORTRAIT))
        assertEquals(1920, OutputResolutionPreset.FHD_1080P.heightFor(StreamOrientation.PORTRAIT))
    }

    @Test
    fun testStereoAudioMonitorLeftRightSeparation() {
        val effect = AudioMonitorEffect().apply {
            setStereoMode(true)
            setGainPercent(100)
        }
        // Build interleaved 16-bit PCM: Left loud (~16384), Right silent (0)
        val pcm = ByteArray(400)
        var i = 0
        while (i + 3 < pcm.size) {
            val leftSample = 16384
            pcm[i] = (leftSample and 0xFF).toByte()
            pcm[i + 1] = ((leftSample shr 8) and 0xFF).toByte()
            pcm[i + 2] = 0
            pcm[i + 3] = 0
            i += 4
        }
        effect.process(pcm)
        val levels = effect.getStereoLevels()
        assertTrue("Left channel should be significantly louder than Right", levels.left > 0.7f)
        assertTrue("Right channel should remain near silence", levels.right < 0.05f)
    }

    @Test
    fun testLogoProportionalSizeNeverSquishes() {
        val cases = listOf(
            // (bmpW, bmpH, canvasW, canvasH, scalePct)
            Triple(300 to 90, 1280 to 720, 18f),   // Wide logo in Landscape
            Triple(300 to 90, 720 to 1280, 18f),   // Wide logo in Portrait
            Triple(200 to 200, 1920 to 1080, 20f), // Square logo in Landscape
            Triple(200 to 200, 1080 to 1920, 20f), // Square logo in Portrait
            Triple(100 to 250, 1280 to 720, 25f),  // Tall logo in Landscape (clamped proportionally)
            Triple(100 to 250, 720 to 1280, 25f)   // Tall logo in Portrait
        )
        for ((bmp, canvas, scale) in cases) {
            val (wPct, hPct) = com.streamfi.live.streaming.OverlayRendererManager
                .computeProportionalSizePercent(scale, bmp.first, bmp.second, canvas.first, canvas.second)
            val renderedW = (wPct / 100f) * canvas.first
            val renderedH = (hPct / 100f) * canvas.second
            val expectedAspect = bmp.first.toFloat() / bmp.second.toFloat()
            val actualAspect = renderedW / renderedH
            assertEquals("Aspect ratio must match for bmp=$bmp canvas=$canvas", expectedAspect, actualAspect, 0.01f)
        }
    }
}
