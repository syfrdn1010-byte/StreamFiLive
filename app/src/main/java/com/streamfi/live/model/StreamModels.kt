package com.streamfi.live.model

import android.graphics.Color
import com.serenegiant.usb.Size
import com.serenegiant.usb.UVCCamera
import java.util.UUID

enum class PlatformType(
    val displayName: String,
    val shortCode: String,
    val defaultServerUrl: String,
    val badgeColor: Int,
    val isSrt: Boolean = false,
    val helpHint: String
) {
    YOUTUBE(
        displayName = "YouTube Live",
        shortCode = "YT",
        defaultServerUrl = "rtmp://a.rtmp.youtube.com/live2/",
        badgeColor = 0xFFFF0000.toInt(),
        helpHint = "Buka YouTube Studio → Go Live → salin Stream Key"
    ),
    FACEBOOK(
        displayName = "Facebook Live",
        shortCode = "FB",
        defaultServerUrl = "rtmps://live-api-s.facebook.com:443/rtmp/",
        badgeColor = 0xFF1877F2.toInt(),
        helpHint = "Buka Facebook Live Producer → Streaming Software → salin Stream Key"
    ),
    TIKTOK(
        displayName = "TikTok Live",
        shortCode = "TT",
        defaultServerUrl = "rtmp://push.tiktokv.com/live/",
        badgeColor = 0xFFEE1D52.toInt(),
        helpHint = "Salin Server URL & Stream Key dari akses RTMP TikTok Live Studio / Agency"
    ),
    CUSTOM_RTMP(
        displayName = "Custom RTMP / RTMPS",
        shortCode = "RTMP",
        defaultServerUrl = "rtmp://",
        badgeColor = 0xFF8B5CF6.toInt(),
        helpHint = "Masukkan URL RTMP/RTMPS (Twitch, Restream, OBS/MediaMTX, dll.)"
    ),
    SRT(
        displayName = "SRT (Low Latency)",
        shortCode = "SRT",
        defaultServerUrl = "srt://",
        badgeColor = 0xFF06B6D4.toInt(),
        isSrt = true,
        helpHint = "Masukkan alamat SRT lengkap (contoh: srt://ip:9000?streamid=...)"
    )
}

enum class ConnectionState {
    IDLE,
    CONNECTING,
    LIVE,
    RECONNECTING,
    ERROR
}

data class StreamDestination(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val platform: PlatformType,
    val serverUrl: String,
    val streamKey: String,
    val enabled: Boolean = true,
    val state: ConnectionState = ConnectionState.IDLE,
    val bitrateBps: Long = 0L,
    val lastError: String? = null,
    val reconnectAttempt: Int = 0
) {
    fun buildEndpointUrl(): String {
        val cleanUrl = serverUrl.trim()
        val cleanKey = streamKey.trim()
        if (cleanKey.isEmpty()) return cleanUrl
        if (platform.isSrt) return cleanUrl
        return if (cleanUrl.endsWith("/")) "$cleanUrl$cleanKey" else "$cleanUrl/$cleanKey"
    }
}

enum class CameraSourceType(val label: String) {
    USB_UVC("USB Webcam (UVC)"),
    PHONE_BACK("Kamera Belakang HP"),
    PHONE_FRONT("Kamera Depan HP"),
    LOCAL_VIDEO("Video Lokal (MP4/MOV)"),
    LOCAL_PHOTO("Foto / Gambar"),
    SCREEN_CAPTURE("Screen Capture (Live Game)")
}

enum class SwitcherSourceKind(val shortTag: String) {
    UVC_CAMERA("UVC"),
    PHONE_BACK("CAM"),
    PHONE_FRONT("CAM"),
    LOCAL_VIDEO("VID"),
    LOCAL_PHOTO("IMG"),
    SCREEN_CAPTURE("SCR")
}

enum class TransitionType(val label: String, val shortLabel: String) {
    CUT("Cut (Instan)", "CUT"),
    FADE("Fade / Dissolve", "FADE"),
    DIP_TO_BLACK("Dip to Black", "DIP")
}

enum class MediaScaleMode(val label: String) {
    FIT("Fit (Utuh)"),
    FILL_CROP("Fill (Penuh)")
}

data class SwitcherInputItem(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val kind: SwitcherSourceKind,
    val mediaUri: String? = null,
    val usbDeviceId: Int? = null,
    val usbDeviceName: String? = null,
    val loopVideo: Boolean = true,
    val videoVolumePercent: Int = 100,
    val scaleMode: MediaScaleMode = MediaScaleMode.FIT,
    val durationMs: Long = 0L,
    val isRemovable: Boolean = true
)

data class SwitcherMixerSettings(
    val transitionType: TransitionType = TransitionType.FADE,
    val transitionDurationMs: Int = 350,
    val programEnabled: Boolean = true,
    val programGainDb: Float = 0f,
    val afvEnabled: Boolean = true,
    val monitorGainDb: Float = 0f,
    val micEnabled: Boolean = true,
    val micGainDb: Float = 0f,
    val micDelayMs: Int = 0,
    val videoAudioEnabled: Boolean = true,
    val videoAudioGainDb: Float = 0f
) {
    companion object {
        /**
         * Converts YoloBox-style fader dB (-48f..+10f, <= -48f treated as -inf silence)
         * into a linear amplitude multiplier.
         */
        fun dbToLinearGain(db: Float): Float {
            if (db <= -48f) return 0f
            return Math.pow(10.0, db.coerceIn(-48f, 10f) / 20.0).toFloat()
        }

        fun formatDb(db: Float): String {
            if (db <= -48f) return "-inf"
            val rounded = kotlin.math.round(db * 10f) / 10f
            val sign = if (rounded > 0f) "+" else ""
            return String.format(java.util.Locale.US, "%s%.1fdB", sign, rounded)
        }
    }
}

enum class AudioInputMode(val label: String) {
    MICROPHONE("Mikrofon (USB / HP / BT)"),
    MIX_MIC_AND_GAME("Mic + Audio Game (Android 10+)"),
    INTERNAL_GAME_ONLY("Audio Internal Game Saja")
}

enum class PipCameraLens(val label: String) {
    PHONE_FRONT("Kamera Depan HP"),
    PHONE_BACK("Kamera Belakang HP")
}

data class DualCameraPipConfig(
    val enabled: Boolean = false,
    val lens: PipCameraLens = PipCameraLens.PHONE_FRONT,
    val position: OverlayPosition = OverlayPosition.BOTTOM_RIGHT,
    val scalePercent: Int = 26
)

data class OAuthProviderConfig(
    val clientId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val accountName: String = "",
    val expiresAtMs: Long = 0L
) {
    val isConnected: Boolean get() = accessToken.isNotBlank()
}

data class UvcResolutionOption(
    val width: Int,
    val height: Int,
    val fps: Int,
    val formatType: Int,
    val rawSize: Size? = null
) {
    val formatLabel: String
        get() = when (formatType) {
            UVCCamera.UVC_VS_FRAME_MJPEG, UVCCamera.UVC_VS_FORMAT_MJPEG -> "MJPEG"
            UVCCamera.UVC_VS_FRAME_UNCOMPRESSED, UVCCamera.UVC_VS_FORMAT_UNCOMPRESSED -> "YUYV"
            else -> "RAW($formatType)"
        }

    val qualityTag: String
        get() = when {
            width >= 3840 || height >= 2160 -> "4K"
            width >= 2560 || height >= 1440 -> "2K"
            width >= 1920 || height >= 1080 -> "FHD"
            width >= 1280 || height >= 720 -> "HD"
            else -> "SD"
        }

    fun label(): String = "${width}x${height} @ ${fps}fps ($formatLabel)"

    fun key(): String = "${width}x${height}_${fps}_${formatType}"
}

data class UvcHardwareControls(
    val brightnessSupported: Boolean = false,
    val brightness: Int = 50,
    val contrastSupported: Boolean = false,
    val contrast: Int = 50,
    val saturationSupported: Boolean = false,
    val saturation: Int = 50,
    val sharpnessSupported: Boolean = false,
    val sharpness: Int = 50,
    val zoomSupported: Boolean = false,
    val zoom: Int = 0,
    val autoFocusSupported: Boolean = false,
    val autoFocus: Boolean = true,
    val focusSupported: Boolean = false,
    val focus: Int = 50,
    val autoWhiteBalanceSupported: Boolean = false,
    val autoWhiteBalance: Boolean = true,
    val whiteBalanceSupported: Boolean = false,
    val whiteBalance: Int = 50
)

enum class StreamOrientation(val label: String) {
    LANDSCAPE("Landscape 16:9 (YouTube / FB)"),
    PORTRAIT("Portrait 9:16 (TikTok / Reels)")
}

enum class OutputResolutionPreset(val label: String, val longEdge: Int, val shortEdge: Int, val defaultBitrateKbps: Int) {
    SD_480P("480p SD", 854, 480, 1500),
    HD_720P("720p HD", 1280, 720, 3500),
    FHD_1080P("1080p Full HD", 1920, 1080, 6000),
    QHD_1440P("1440p 2K", 2560, 1440, 9000);

    fun widthFor(orientation: StreamOrientation): Int =
        if (orientation == StreamOrientation.LANDSCAPE) longEdge else shortEdge

    fun heightFor(orientation: StreamOrientation): Int =
        if (orientation == StreamOrientation.LANDSCAPE) shortEdge else longEdge
}

enum class StreamVideoCodec(val label: String) {
    H264("H.264 (Kompatibel Semua Platform)"),
    H265("H.265 / HEVC (Enhanced RTMP)")
}

data class VideoEncoderConfig(
    val resolutionPreset: OutputResolutionPreset = OutputResolutionPreset.HD_720P,
    val fps: Int = 30,
    val bitrateKbps: Int = 3500,
    val iFrameInterval: Int = 2,
    val codec: StreamVideoCodec = StreamVideoCodec.H264,
    val orientation: StreamOrientation = StreamOrientation.LANDSCAPE,
    val manualRotationOffset: Int = 0,
    val mirrorHorizontal: Boolean = false,
    val mirrorVertical: Boolean = false,
    val autoReconnect: Boolean = true
) {
    val width: Int get() = resolutionPreset.widthFor(orientation)
    val height: Int get() = resolutionPreset.heightFor(orientation)
}

data class AudioEncoderConfig(
    val inputMode: AudioInputMode = AudioInputMode.MICROPHONE,
    val sampleRate: Int = 44100,
    val bitrateKbps: Int = 128,
    val stereo: Boolean = true,
    val echoCanceler: Boolean = true,
    val noiseSuppressor: Boolean = true,
    val preferredDeviceId: Int = -1,
    val preferredDeviceName: String = "Auto (Sistem)",
    val gainPercent: Int = 100,
    val muted: Boolean = false
)

enum class OverlayPosition(val label: String, val xPercent: Float, val yPercent: Float) {
    TOP_LEFT("Kiri Atas", 3f, 4f),
    TOP_CENTER("Tengah Atas", 26f, 4f),
    TOP_RIGHT("Kanan Atas", 64f, 4f),
    BOTTOM_LEFT("Kiri Bawah", 3f, 80f),
    BOTTOM_CENTER("Tengah Bawah", 18f, 80f),
    BOTTOM_RIGHT("Kanan Bawah", 64f, 80f)
}

data class TextOverlayConfig(
    val enabled: Boolean = false,
    val title: String = "LIVE STREAMING",
    val subtitle: String = "StreamFi Live • USB HD",
    val textColor: Int = Color.WHITE,
    val accentColor: Int = 0xFFFF2D55.toInt(),
    val position: OverlayPosition = OverlayPosition.BOTTOM_LEFT
)

data class LogoOverlayConfig(
    val enabled: Boolean = false,
    val imageUri: String? = null,
    val scalePercent: Int = 18,
    val opacityPercent: Int = 100,
    val useCustomPosition: Boolean = false,
    val xPercent: Float = 75f,
    val yPercent: Float = 5f,
    val position: OverlayPosition = OverlayPosition.TOP_RIGHT
)

data class ScoreboardConfig(
    val enabled: Boolean = false,
    val matchTitle: String = "BABAK 1",
    val teamAName: String = "TIM A",
    val teamBName: String = "TIM B",
    val teamAScore: Int = 0,
    val teamBScore: Int = 0,
    val teamAColor: Int = 0xFFEF4444.toInt(),
    val teamBColor: Int = 0xFF3B82F6.toInt(),
    val timerSeconds: Int = 0,
    val timerRunning: Boolean = false,
    val position: OverlayPosition = OverlayPosition.TOP_LEFT
)

data class ClockOverlayConfig(
    val enabled: Boolean = false,
    val showSeconds: Boolean = true,
    val position: OverlayPosition = OverlayPosition.TOP_RIGHT
)

enum class VideoFilterPreset(val label: String) {
    NONE("Normal"),
    BEAUTY("Beauty"),
    WARM("Warm"),
    COOL("Cool"),
    SEPIA("Vintage"),
    GREYSCALE("B&W"),
    CONTRAST("Contrast"),
    VIVID("Vivid"),
    SHARPNESS("Tajam"),
    BLUR("Blur"),
    CARTOON("Cartoon"),
    GLITCH("Glitch")
}

data class OverlayState(
    val textOverlay: TextOverlayConfig = TextOverlayConfig(),
    val logoOverlay: LogoOverlayConfig = LogoOverlayConfig(),
    val scoreboard: ScoreboardConfig = ScoreboardConfig(),
    val clockOverlay: ClockOverlayConfig = ClockOverlayConfig(),
    val filterPreset: VideoFilterPreset = VideoFilterPreset.NONE
)
