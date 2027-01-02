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

    @Test
    fun testBulkUvcDescriptorParsingAndSplitFrameAssembly() {
        // 1. Build a synthetic USB descriptor containing VC_HEADER (UVC 1.1), VS_FORMAT_MJPEG (fmt=1),
        //    and VS_FRAME_MJPEG (frm=1, 3840x2160 @ 30fps & 25fps)
        val desc = byteArrayOf(
            // Interface 0: VideoControl (class 14, subclass 1)
            9, 0x04, 0, 0, 0, 14, 1, 0, 0,
            // CS_INTERFACE VC_HEADER (bcdUVC = 0x0110)
            12, 0x24, 0x01, 0x10, 0x01, 0, 0, 0, 0, 0, 0, 0,
            // Interface 1: VideoStreaming (class 14, subclass 2)
            9, 0x04, 1, 0, 1, 14, 2, 0, 0,
            // CS_INTERFACE VS_FORMAT_MJPEG (bFormatIndex = 1)
            11, 0x24, 0x06, 1, 1, 0, 1, 0, 0, 0, 0,
            // CS_INTERFACE VS_FRAME_MJPEG (len = 34: 26 base + 2 discrete intervals = 30fps & 25fps)
            34, 0x24, 0x07,
            1, // bFrameIndex = 1
            0, // bmCapabilities
            0x00, 0x0F, // wWidth = 3840 (0x0F00 LE)
            0x70, 0x08, // wHeight = 2160 (0x0870 LE)
            0, 0, 0, 0, // minBitRate
            0, 0, 0, 0, // maxBitRate
            0, 0, 0, 0, // maxVideoFrameBufferSize
            0x15, 0x16, 0x05, 0x00, // defaultFrameInterval = 333333 (30fps)
            2, // bFrameIntervalType = 2 discrete intervals
            0x15, 0x16, 0x05, 0x00, // 333333 -> 30 fps
            0x40, 0x1A, 0x06, 0x00  // 400000 -> 25 fps
        )
        val parsed = com.streamfi.live.streaming.UsbBulkUvcClient.parseDescriptors(desc)
        assertEquals(0x0110, parsed.bcdUvc)
        assertEquals(1, parsed.vsInterfaceNumber)
        assertEquals(2, parsed.modes.size)
        assertEquals(3840, parsed.modes[0].width)
        assertEquals(2160, parsed.modes[0].height)
        assertEquals(30, parsed.modes[0].fps)
        assertEquals(25, parsed.modes[1].fps)

        // 2. Test BulkMjpegFrameAssembler across Android's 16,384-byte bulk read clamp
        val assembler = com.streamfi.live.streaming.UsbBulkUvcClient.BulkMjpegFrameAssembler()
        val chunk1 = ByteArray(16384) { 0x42 }
        // UVC 2-byte header (02 83) + JPEG SOI (FF D8)
        chunk1[0] = 0x02
        chunk1[1] = 0x83.toByte()
        chunk1[2] = 0xFF.toByte()
        chunk1[3] = 0xD8.toByte()

        // First 16 KB chunk is NOT complete yet
        assertEquals(null, assembler.feedChunk(chunk1, chunk1.size))

        // Second chunk is a short continuation ending with JPEG EOI (FF D9)
        val chunk2 = ByteArray(512) { 0x55 }
        chunk2[510] = 0xFF.toByte()
        chunk2[511] = 0xD9.toByte()

        val jpeg = assembler.feedChunk(chunk2, chunk2.size)
        assertTrue("Reassembled JPEG should not be null", jpeg != null)
        assertEquals(16382 + 512, jpeg!!.size)
        assertEquals(0xFF.toByte(), jpeg[0])
        assertEquals(0xD8.toByte(), jpeg[1])
        assertEquals(0xFF.toByte(), jpeg[jpeg.size - 2])
        assertEquals(0xD9.toByte(), jpeg[jpeg.size - 1])
    }

    @Test
    fun testYoloMixerDbConversionAndFormatting() {
        assertEquals(0f, SwitcherMixerSettings.dbToLinearGain(-48f), 0.0001f)
        assertEquals(1f, SwitcherMixerSettings.dbToLinearGain(0f), 0.001f)
        assertEquals(3.162f, SwitcherMixerSettings.dbToLinearGain(10f), 0.01f)

        assertEquals("-inf", SwitcherMixerSettings.formatDb(-48f))
        assertEquals("0.0dB", SwitcherMixerSettings.formatDb(0f))
        assertEquals("+6.0dB", SwitcherMixerSettings.formatDb(6f))
        assertEquals("-12.0dB", SwitcherMixerSettings.formatDb(-12f))
    }

    @Test
    fun testAudioMonitorPcmRingBufferDelayAndMasterMute() {
        // Test 1: 10ms delay at 10,000 Hz stereo (4 bytes/frame -> 400 bytes delay buffer)
        val effect = AudioMonitorEffect().apply {
            setStereoMode(true)
            applyMixerSettings(
                SwitcherMixerSettings(
                    programEnabled = true,
                    programGainDb = 0f,
                    micEnabled = true,
                    micGainDb = 0f,
                    micDelayMs = 10
                ),
                sampleRate = 10000
            )
        }
        val impulse = ByteArray(400)
        for (i in 0 until impulse.size step 2) {
            val v = 12000
            impulse[i] = (v and 0xFF).toByte()
            impulse[i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        // First 400-byte chunk should emerge completely silent (delayed by 400 bytes)
        effect.process(impulse.copyOf())
        assertTrue("First delayed chunk should be silent", effect.getStereoLevels().left < 0.01f)

        // Second silent chunk pushes the delayed impulse out
        val silent = ByteArray(400)
        effect.process(silent)
        assertTrue("Delayed impulse should emerge in second chunk", effect.getStereoLevels().left > 0.6f)

        // Test 2: Program OFF mutes output completely
        effect.applyMixerSettings(SwitcherMixerSettings(programEnabled = false, micDelayMs = 0), sampleRate = 44100)
        val mutedOut = impulse.copyOf()
        effect.process(mutedOut)
        assertTrue("Program OFF must silence PCM buffer", mutedOut.all { it.toInt() == 0 })
    }

    @Test
    fun testLocalPhotoFitAndFillCropBounds() {
        // Portrait 1000x2000 photo on 1280x720 landscape canvas
        val fit = com.streamfi.live.streaming.LocalPhotoVideoSource.computeDrawBounds(
            srcWidth = 1000, srcHeight = 2000,
            dstWidth = 1280, dstHeight = 720,
            scaleMode = MediaScaleMode.FIT
        )
        assertEquals(720f, fit.height, 0.1f)
        assertEquals(360f, fit.width, 0.1f)
        assertEquals(460f, fit.left, 0.1f)
        assertEquals(0f, fit.top, 0.1f)

        val fill = com.streamfi.live.streaming.LocalPhotoVideoSource.computeDrawBounds(
            srcWidth = 1000, srcHeight = 2000,
            dstWidth = 1280, dstHeight = 720,
            scaleMode = MediaScaleMode.FILL_CROP
        )
        assertEquals(1280f, fill.width, 0.1f)
        assertEquals(2560f, fill.height, 0.1f)
        assertEquals(0f, fill.left, 0.1f)
        assertTrue("FILL_CROP should vertically center-crop beyond canvas bounds", fill.top < 0f && fill.bottom > 720f)
    }

    @Test
    fun testPhoneCameraAutoRotationMapping() {
        // Surface.ROTATION_0=0, ROTATION_90=1, ROTATION_180=2, ROTATION_270=3
        assertEquals(0, com.streamfi.live.ui.MainActivity.computePhoneCameraGlRotation(0, 0))
        assertEquals(270, com.streamfi.live.ui.MainActivity.computePhoneCameraGlRotation(1, 0))
        assertEquals(180, com.streamfi.live.ui.MainActivity.computePhoneCameraGlRotation(2, 0))
        assertEquals(90, com.streamfi.live.ui.MainActivity.computePhoneCameraGlRotation(3, 0))

        // Manual relative offset (+90° from Landscape-Left base 270° -> 0°)
        assertEquals(0, com.streamfi.live.ui.MainActivity.computePhoneCameraGlRotation(1, 90))
        assertEquals(90, com.streamfi.live.ui.MainActivity.computePhoneCameraGlRotation(1, 180))
    }
}
