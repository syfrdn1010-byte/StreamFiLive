package com.streamfi.live.data

import android.content.Context
import android.content.SharedPreferences
import com.streamfi.live.model.*
import org.json.JSONArray
import org.json.JSONObject

class StreamConfigRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadDestinations(): List<StreamDestination> {
        val raw = prefs.getString(KEY_DESTINATIONS, null)
        if (raw.isNullOrBlank()) {
            val defaults = defaultDestinations()
            saveDestinations(defaults)
            return defaults
        }
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val platform = runCatching {
                        PlatformType.valueOf(obj.getString("platform"))
                    }.getOrDefault(PlatformType.CUSTOM_RTMP)
                    add(
                        StreamDestination(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            platform = platform,
                            serverUrl = obj.getString("serverUrl"),
                            streamKey = obj.optString("streamKey", ""),
                            enabled = obj.optBoolean("enabled", false)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            defaultDestinations()
        }
    }

    fun saveDestinations(list: List<StreamDestination>) {
        val arr = JSONArray()
        list.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("id", d.id)
                    put("name", d.name)
                    put("platform", d.platform.name)
                    put("serverUrl", d.serverUrl)
                    put("streamKey", d.streamKey)
                    put("enabled", d.enabled)
                }
            )
        }
        prefs.edit().putString(KEY_DESTINATIONS, arr.toString()).apply()
    }

    fun loadVideoConfig(): VideoEncoderConfig {
        val preset = runCatching {
            OutputResolutionPreset.valueOf(
                prefs.getString(KEY_VIDEO_PRESET, OutputResolutionPreset.HD_720P.name)!!
            )
        }.getOrDefault(OutputResolutionPreset.HD_720P)

        val codec = runCatching {
            StreamVideoCodec.valueOf(
                prefs.getString(KEY_VIDEO_CODEC, StreamVideoCodec.H264.name)!!
            )
        }.getOrDefault(StreamVideoCodec.H264)

        val orientation = runCatching {
            StreamOrientation.valueOf(
                prefs.getString(KEY_VIDEO_ORIENTATION, StreamOrientation.LANDSCAPE.name)!!
            )
        }.getOrDefault(StreamOrientation.LANDSCAPE)

        val manualRotation = if (!prefs.getBoolean(KEY_ROTATION_AUTO_MIGRATED_V2, false)) {
            prefs.edit()
                .putInt(KEY_MANUAL_ROTATION, 0)
                .putBoolean(KEY_ROTATION_AUTO_MIGRATED_V2, true)
                .apply()
            0
        } else {
            prefs.getInt(KEY_MANUAL_ROTATION, 0)
        }

        return VideoEncoderConfig(
            resolutionPreset = preset,
            fps = prefs.getInt(KEY_VIDEO_FPS, 30),
            bitrateKbps = prefs.getInt(KEY_VIDEO_BITRATE, preset.defaultBitrateKbps),
            iFrameInterval = prefs.getInt(KEY_VIDEO_IFRAME, 2),
            codec = codec,
            orientation = orientation,
            manualRotationOffset = manualRotation,
            mirrorHorizontal = prefs.getBoolean(KEY_MIRROR_H, false),
            mirrorVertical = prefs.getBoolean(KEY_MIRROR_V, false),
            autoReconnect = prefs.getBoolean(KEY_AUTO_RECONNECT, true)
        )
    }

    fun saveVideoConfig(config: VideoEncoderConfig) {
        prefs.edit()
            .putString(KEY_VIDEO_PRESET, config.resolutionPreset.name)
            .putInt(KEY_VIDEO_FPS, config.fps)
            .putInt(KEY_VIDEO_BITRATE, config.bitrateKbps)
            .putInt(KEY_VIDEO_IFRAME, config.iFrameInterval)
            .putString(KEY_VIDEO_CODEC, config.codec.name)
            .putString(KEY_VIDEO_ORIENTATION, config.orientation.name)
            .putInt(KEY_MANUAL_ROTATION, config.manualRotationOffset)
            .putBoolean(KEY_MIRROR_H, config.mirrorHorizontal)
            .putBoolean(KEY_MIRROR_V, config.mirrorVertical)
            .putBoolean(KEY_AUTO_RECONNECT, config.autoReconnect)
            .apply()
    }

    fun loadAudioConfig(): AudioEncoderConfig {
        val mode = runCatching {
            AudioInputMode.valueOf(
                prefs.getString(KEY_AUDIO_MODE, AudioInputMode.MICROPHONE.name)!!
            )
        }.getOrDefault(AudioInputMode.MICROPHONE)
        return AudioEncoderConfig(
            inputMode = mode,
            sampleRate = prefs.getInt(KEY_AUDIO_SAMPLE_RATE, 44100),
            bitrateKbps = prefs.getInt(KEY_AUDIO_BITRATE, 128),
            stereo = prefs.getBoolean(KEY_AUDIO_STEREO, true),
            echoCanceler = prefs.getBoolean(KEY_AUDIO_EC, true),
            noiseSuppressor = prefs.getBoolean(KEY_AUDIO_NS, true),
            preferredDeviceId = prefs.getInt(KEY_AUDIO_DEVICE_ID, -1),
            preferredDeviceName = prefs.getString(KEY_AUDIO_DEVICE_NAME, "Auto (Sistem)") ?: "Auto (Sistem)",
            gainPercent = prefs.getInt(KEY_AUDIO_GAIN, 100),
            muted = false
        )
    }

    fun saveAudioConfig(config: AudioEncoderConfig) {
        prefs.edit()
            .putString(KEY_AUDIO_MODE, config.inputMode.name)
            .putInt(KEY_AUDIO_SAMPLE_RATE, config.sampleRate)
            .putInt(KEY_AUDIO_BITRATE, config.bitrateKbps)
            .putBoolean(KEY_AUDIO_STEREO, config.stereo)
            .putBoolean(KEY_AUDIO_EC, config.echoCanceler)
            .putBoolean(KEY_AUDIO_NS, config.noiseSuppressor)
            .putInt(KEY_AUDIO_DEVICE_ID, config.preferredDeviceId)
            .putString(KEY_AUDIO_DEVICE_NAME, config.preferredDeviceName)
            .putInt(KEY_AUDIO_GAIN, config.gainPercent)
            .apply()
    }

    fun loadPipConfig(): DualCameraPipConfig {
        val lens = runCatching {
            PipCameraLens.valueOf(prefs.getString(KEY_PIP_LENS, PipCameraLens.PHONE_FRONT.name)!!)
        }.getOrDefault(PipCameraLens.PHONE_FRONT)
        val pos = runCatching {
            OverlayPosition.valueOf(prefs.getString(KEY_PIP_POS, OverlayPosition.BOTTOM_RIGHT.name)!!)
        }.getOrDefault(OverlayPosition.BOTTOM_RIGHT)
        return DualCameraPipConfig(
            enabled = prefs.getBoolean(KEY_PIP_ENABLED, false),
            lens = lens,
            position = pos,
            scalePercent = prefs.getInt(KEY_PIP_SCALE, 26)
        )
    }

    fun savePipConfig(config: DualCameraPipConfig) {
        prefs.edit()
            .putBoolean(KEY_PIP_ENABLED, config.enabled)
            .putString(KEY_PIP_LENS, config.lens.name)
            .putString(KEY_PIP_POS, config.position.name)
            .putInt(KEY_PIP_SCALE, config.scalePercent)
            .apply()
    }

    fun loadOAuthConfig(provider: String): OAuthProviderConfig {
        val defaultClientId = if (provider == "facebook") DEFAULT_FACEBOOK_APP_ID else ""
        val savedClientId = prefs.getString("oauth_${provider}_cid", null)
            ?.takeIf { it.isNotBlank() } ?: defaultClientId
        return OAuthProviderConfig(
            clientId = savedClientId,
            accessToken = prefs.getString("oauth_${provider}_tok", "") ?: "",
            refreshToken = prefs.getString("oauth_${provider}_ref", "") ?: "",
            accountName = prefs.getString("oauth_${provider}_name", "") ?: "",
            expiresAtMs = prefs.getLong("oauth_${provider}_exp", 0L)
        )
    }

    fun saveOAuthConfig(provider: String, config: OAuthProviderConfig) {
        prefs.edit()
            .putString("oauth_${provider}_cid", config.clientId)
            .putString("oauth_${provider}_tok", config.accessToken)
            .putString("oauth_${provider}_ref", config.refreshToken)
            .putString("oauth_${provider}_name", config.accountName)
            .putLong("oauth_${provider}_exp", config.expiresAtMs)
            .apply()
    }

    fun loadPreferredUvcResolutionKey(): String? =
        prefs.getString(KEY_PREFERRED_UVC_RES, null)

    fun savePreferredUvcResolutionKey(key: String) {
        prefs.edit().putString(KEY_PREFERRED_UVC_RES, key).apply()
    }

    fun loadOverlayState(): OverlayState {
        return OverlayState(
            textOverlay = TextOverlayConfig(
                enabled = prefs.getBoolean(KEY_OV_TEXT_ON, false),
                title = prefs.getString(KEY_OV_TEXT_TITLE, "LIVE STREAMING") ?: "LIVE STREAMING",
                subtitle = prefs.getString(KEY_OV_TEXT_SUB, "StreamFi Live • USB HD") ?: "",
                position = runCatching {
                    OverlayPosition.valueOf(
                        prefs.getString(KEY_OV_TEXT_POS, OverlayPosition.BOTTOM_LEFT.name)!!
                    )
                }.getOrDefault(OverlayPosition.BOTTOM_LEFT)
            ),
            logoOverlay = LogoOverlayConfig(
                enabled = prefs.getBoolean(KEY_OV_LOGO_ON, false),
                imageUri = prefs.getString(KEY_OV_LOGO_URI, null),
                scalePercent = prefs.getInt(KEY_OV_LOGO_SCALE, 18),
                opacityPercent = prefs.getInt(KEY_OV_LOGO_OPACITY, 100),
                useCustomPosition = prefs.getBoolean(KEY_OV_LOGO_CUSTOM_POS, false),
                xPercent = prefs.getFloat(KEY_OV_LOGO_X, 75f),
                yPercent = prefs.getFloat(KEY_OV_LOGO_Y, 5f),
                position = runCatching {
                    OverlayPosition.valueOf(
                        prefs.getString(KEY_OV_LOGO_POS, OverlayPosition.TOP_RIGHT.name)!!
                    )
                }.getOrDefault(OverlayPosition.TOP_RIGHT)
            ),
            scoreboard = ScoreboardConfig(
                enabled = prefs.getBoolean(KEY_OV_SCORE_ON, false),
                matchTitle = prefs.getString(KEY_OV_SCORE_TITLE, "BABAK 1") ?: "BABAK 1",
                teamAName = prefs.getString(KEY_OV_SCORE_TA, "TIM A") ?: "TIM A",
                teamBName = prefs.getString(KEY_OV_SCORE_TB, "TIM B") ?: "TIM B",
                teamAScore = prefs.getInt(KEY_OV_SCORE_SA, 0),
                teamBScore = prefs.getInt(KEY_OV_SCORE_SB, 0),
                position = runCatching {
                    OverlayPosition.valueOf(
                        prefs.getString(KEY_OV_SCORE_POS, OverlayPosition.TOP_LEFT.name)!!
                    )
                }.getOrDefault(OverlayPosition.TOP_LEFT)
            ),
            clockOverlay = ClockOverlayConfig(
                enabled = prefs.getBoolean(KEY_OV_CLOCK_ON, false),
                showSeconds = true,
                position = OverlayPosition.TOP_RIGHT
            )
        )
    }

    fun saveOverlayState(state: OverlayState) {
        prefs.edit()
            .putBoolean(KEY_OV_TEXT_ON, state.textOverlay.enabled)
            .putString(KEY_OV_TEXT_TITLE, state.textOverlay.title)
            .putString(KEY_OV_TEXT_SUB, state.textOverlay.subtitle)
            .putString(KEY_OV_TEXT_POS, state.textOverlay.position.name)
            .putBoolean(KEY_OV_LOGO_ON, state.logoOverlay.enabled)
            .putString(KEY_OV_LOGO_URI, state.logoOverlay.imageUri)
            .putInt(KEY_OV_LOGO_SCALE, state.logoOverlay.scalePercent)
            .putInt(KEY_OV_LOGO_OPACITY, state.logoOverlay.opacityPercent)
            .putBoolean(KEY_OV_LOGO_CUSTOM_POS, state.logoOverlay.useCustomPosition)
            .putFloat(KEY_OV_LOGO_X, state.logoOverlay.xPercent)
            .putFloat(KEY_OV_LOGO_Y, state.logoOverlay.yPercent)
            .putString(KEY_OV_LOGO_POS, state.logoOverlay.position.name)
            .putBoolean(KEY_OV_SCORE_ON, state.scoreboard.enabled)
            .putString(KEY_OV_SCORE_TITLE, state.scoreboard.matchTitle)
            .putString(KEY_OV_SCORE_TA, state.scoreboard.teamAName)
            .putString(KEY_OV_SCORE_TB, state.scoreboard.teamBName)
            .putInt(KEY_OV_SCORE_SA, state.scoreboard.teamAScore)
            .putInt(KEY_OV_SCORE_SB, state.scoreboard.teamBScore)
            .putString(KEY_OV_SCORE_POS, state.scoreboard.position.name)
            .putBoolean(KEY_OV_CLOCK_ON, state.clockOverlay.enabled)
            .apply()
    }

    fun loadMediaInputs(): List<SwitcherInputItem> {
        val raw = prefs.getString(KEY_MEDIA_INPUTS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val kind = runCatching {
                        SwitcherSourceKind.valueOf(obj.getString("kind"))
                    }.getOrNull() ?: continue
                    val scaleMode = runCatching {
                        MediaScaleMode.valueOf(obj.optString("scaleMode", MediaScaleMode.FIT.name))
                    }.getOrDefault(MediaScaleMode.FIT)
                    add(
                        SwitcherInputItem(
                            id = obj.getString("id"),
                            label = obj.getString("label"),
                            kind = kind,
                            mediaUri = obj.optString("mediaUri", "").ifBlank { null },
                            loopVideo = obj.optBoolean("loopVideo", true),
                            videoVolumePercent = obj.optInt("videoVolumePercent", 100),
                            scaleMode = scaleMode,
                            durationMs = obj.optLong("durationMs", 0L),
                            isRemovable = true
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveMediaInputs(items: List<SwitcherInputItem>) {
        val arr = JSONArray()
        items.filter { it.kind == SwitcherSourceKind.LOCAL_VIDEO || it.kind == SwitcherSourceKind.LOCAL_PHOTO }
            .forEach { item ->
                arr.put(
                    JSONObject().apply {
                        put("id", item.id)
                        put("label", item.label)
                        put("kind", item.kind.name)
                        put("mediaUri", item.mediaUri ?: "")
                        put("loopVideo", item.loopVideo)
                        put("videoVolumePercent", item.videoVolumePercent)
                        put("scaleMode", item.scaleMode.name)
                        put("durationMs", item.durationMs)
                    }
                )
            }
        prefs.edit().putString(KEY_MEDIA_INPUTS, arr.toString()).apply()
    }

    fun loadSwitcherSettings(): SwitcherMixerSettings {
        val transition = runCatching {
            TransitionType.valueOf(prefs.getString(KEY_SW_TRANSITION, TransitionType.FADE.name)!!)
        }.getOrDefault(TransitionType.FADE)
        return SwitcherMixerSettings(
            transitionType = transition,
            transitionDurationMs = prefs.getInt(KEY_SW_DURATION_MS, 350).coerceIn(150, 1200),
            programEnabled = prefs.getBoolean(KEY_SW_PGM_ON, true),
            programGainDb = prefs.getFloat(KEY_SW_PGM_DB, 0f).coerceIn(-48f, 10f),
            afvEnabled = prefs.getBoolean(KEY_SW_AFV_ON, true),
            monitorGainDb = prefs.getFloat(KEY_SW_MON_DB, 0f).coerceIn(-48f, 10f),
            micEnabled = prefs.getBoolean(KEY_SW_MIC_ON, true),
            micGainDb = prefs.getFloat(KEY_SW_MIC_DB, 0f).coerceIn(-48f, 10f),
            micDelayMs = prefs.getInt(KEY_SW_MIC_DELAY, 0).coerceIn(0, 420),
            videoAudioEnabled = prefs.getBoolean(KEY_SW_VID_ON, true),
            videoAudioGainDb = prefs.getFloat(KEY_SW_VID_DB, 0f).coerceIn(-48f, 10f)
        )
    }

    fun saveSwitcherSettings(s: SwitcherMixerSettings) {
        prefs.edit()
            .putString(KEY_SW_TRANSITION, s.transitionType.name)
            .putInt(KEY_SW_DURATION_MS, s.transitionDurationMs)
            .putBoolean(KEY_SW_PGM_ON, s.programEnabled)
            .putFloat(KEY_SW_PGM_DB, s.programGainDb)
            .putBoolean(KEY_SW_AFV_ON, s.afvEnabled)
            .putFloat(KEY_SW_MON_DB, s.monitorGainDb)
            .putBoolean(KEY_SW_MIC_ON, s.micEnabled)
            .putFloat(KEY_SW_MIC_DB, s.micGainDb)
            .putInt(KEY_SW_MIC_DELAY, s.micDelayMs)
            .putBoolean(KEY_SW_VID_ON, s.videoAudioEnabled)
            .putFloat(KEY_SW_VID_DB, s.videoAudioGainDb)
            .apply()
    }

    private fun defaultDestinations(): List<StreamDestination> = listOf(
        StreamDestination(
            id = "preset-youtube",
            name = "YouTube Live",
            platform = PlatformType.YOUTUBE,
            serverUrl = PlatformType.YOUTUBE.defaultServerUrl,
            streamKey = "",
            enabled = false
        ),
        StreamDestination(
            id = "preset-facebook",
            name = "Facebook Live",
            platform = PlatformType.FACEBOOK,
            serverUrl = PlatformType.FACEBOOK.defaultServerUrl,
            streamKey = "",
            enabled = false
        ),
        StreamDestination(
            id = "preset-tiktok",
            name = "TikTok Live",
            platform = PlatformType.TIKTOK,
            serverUrl = PlatformType.TIKTOK.defaultServerUrl,
            streamKey = "",
            enabled = false
        )
    )

    companion object {
        private const val PREFS_NAME = "streamfi_live_prefs"
        const val DEFAULT_FACEBOOK_APP_ID = "969943182751957"
        private const val KEY_DESTINATIONS = "destinations_json"
        private const val KEY_MEDIA_INPUTS = "switcher_media_inputs_json"
        private const val KEY_SW_TRANSITION = "sw_transition"
        private const val KEY_SW_DURATION_MS = "sw_duration_ms"
        private const val KEY_SW_PGM_ON = "sw_pgm_on"
        private const val KEY_SW_PGM_DB = "sw_pgm_db"
        private const val KEY_SW_AFV_ON = "sw_afv_on"
        private const val KEY_SW_MON_DB = "sw_mon_db"
        private const val KEY_SW_MIC_ON = "sw_mic_on"
        private const val KEY_SW_MIC_DB = "sw_mic_db"
        private const val KEY_SW_MIC_DELAY = "sw_mic_delay"
        private const val KEY_SW_VID_ON = "sw_vid_on"
        private const val KEY_SW_VID_DB = "sw_vid_db"
        private const val KEY_VIDEO_PRESET = "video_preset"
        private const val KEY_VIDEO_FPS = "video_fps"
        private const val KEY_VIDEO_BITRATE = "video_bitrate"
        private const val KEY_VIDEO_IFRAME = "video_iframe"
        private const val KEY_VIDEO_CODEC = "video_codec"
        private const val KEY_VIDEO_ORIENTATION = "video_orientation"
        private const val KEY_MANUAL_ROTATION = "manual_rotation"
        private const val KEY_ROTATION_AUTO_MIGRATED_V2 = "rotation_auto_migrated_v2"
        private const val KEY_MIRROR_H = "mirror_h"
        private const val KEY_MIRROR_V = "mirror_v"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_AUDIO_MODE = "audio_mode"
        private const val KEY_AUDIO_SAMPLE_RATE = "audio_sr"
        private const val KEY_AUDIO_BITRATE = "audio_br"
        private const val KEY_AUDIO_STEREO = "audio_stereo"
        private const val KEY_AUDIO_EC = "audio_ec"
        private const val KEY_AUDIO_NS = "audio_ns"
        private const val KEY_AUDIO_DEVICE_ID = "audio_dev_id"
        private const val KEY_AUDIO_DEVICE_NAME = "audio_dev_name"
        private const val KEY_AUDIO_GAIN = "audio_gain"
        private const val KEY_PIP_ENABLED = "pip_enabled"
        private const val KEY_PIP_LENS = "pip_lens"
        private const val KEY_PIP_POS = "pip_pos"
        private const val KEY_PIP_SCALE = "pip_scale"
        private const val KEY_PREFERRED_UVC_RES = "preferred_uvc_res"
        private const val KEY_OV_TEXT_ON = "ov_text_on"
        private const val KEY_OV_TEXT_TITLE = "ov_text_title"
        private const val KEY_OV_TEXT_SUB = "ov_text_sub"
        private const val KEY_OV_TEXT_POS = "ov_text_pos"
        private const val KEY_OV_LOGO_ON = "ov_logo_on"
        private const val KEY_OV_LOGO_URI = "ov_logo_uri"
        private const val KEY_OV_LOGO_SCALE = "ov_logo_scale"
        private const val KEY_OV_LOGO_OPACITY = "ov_logo_opacity"
        private const val KEY_OV_LOGO_CUSTOM_POS = "ov_logo_custom_pos"
        private const val KEY_OV_LOGO_X = "ov_logo_x"
        private const val KEY_OV_LOGO_Y = "ov_logo_y"
        private const val KEY_OV_LOGO_POS = "ov_logo_pos"
        private const val KEY_OV_SCORE_ON = "ov_score_on"
        private const val KEY_OV_SCORE_TITLE = "ov_score_title"
        private const val KEY_OV_SCORE_TA = "ov_score_ta"
        private const val KEY_OV_SCORE_TB = "ov_score_tb"
        private const val KEY_OV_SCORE_SA = "ov_score_sa"
        private const val KEY_OV_SCORE_SB = "ov_score_sb"
        private const val KEY_OV_SCORE_POS = "ov_score_pos"
        private const val KEY_OV_CLOCK_ON = "ov_clock_on"
    }
}
