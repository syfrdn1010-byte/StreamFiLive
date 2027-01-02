package com.streamfi.live.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import com.streamfi.live.BuildConfig
import com.streamfi.live.R
import com.streamfi.live.auth.LiveOAuthManager
import com.streamfi.live.data.StreamConfigRepository
import com.streamfi.live.model.*
import com.streamfi.live.streaming.CustomUvcVideoSource
import com.streamfi.live.streaming.LocalVideoPlaybackState
import com.streamfi.live.streaming.UvcCameraState
import com.streamfi.live.ui.dialogs.DialogUiHelper.dp
import com.streamfi.live.ui.dialogs.DialogUiHelper.sectionHeader
import com.streamfi.live.ui.dialogs.DialogUiHelper.sliderRow
import com.streamfi.live.ui.dialogs.DialogUiHelper.switchRow
import java.util.Locale

enum class YoloPanelTab(val headerTitle: String) {
    SWITCHER("Transition & Media"),
    OVERLAY("Overlay & Filter"),
    PLATFORMS("Multi-Stream & Akun"),
    SETTINGS("Kamera UVC & Encoder"),
    AUDIO("Audio Mixer")
}

/**
 * Permanent right-side YoloBox Ultra control panel controller.
 * Defaults to the signature YoloBox Audio Mixer tab (Program, Monitor, MIC + Delay 0..420ms,
 * Video Audio, UVC channels) and provides 1-tap switching across all 5 studio bottom tabs.
 */
class YoloRightPanelController(
    private val context: Context,
    private val tvHeaderTitle: TextView,
    private val btnHeaderAction: ImageButton,
    private val contentScroll: ScrollView,
    private val contentContainer: LinearLayout,
    private val tabButtons: Map<YoloPanelTab, Triple<View, ImageView, View>>,
    private val host: Host
) {

    interface Host {
        fun getActiveSwitcherItem(): SwitcherInputItem?
        fun getSwitcherItems(): List<SwitcherInputItem>
        fun getCurrentCameraSource(): CameraSourceType
        fun getUvcState(): UvcCameraState?
        fun getUvcSource(): CustomUvcVideoSource?
        fun getVideoPlaybackState(): LocalVideoPlaybackState
        fun getMixerSettings(): SwitcherMixerSettings
        fun getPipConfig(): DualCameraPipConfig
        fun getVideoConfig(): VideoEncoderConfig
        fun getAudioConfig(): AudioEncoderConfig
        fun getOverlayState(): OverlayState
        fun getDestinations(): List<StreamDestination>
        fun getYouTubeAuth(): OAuthProviderConfig
        fun getFacebookAuth(): OAuthProviderConfig
        fun getOAuthManager(): LiveOAuthManager
        fun isStreamingNow(): Boolean
        fun isFlashlightOn(): Boolean
        fun hasMediaProjection(): Boolean

        fun onUpdateMixerSettings(settings: SwitcherMixerSettings)
        fun onToggleMuteAllAudio()
        fun onAddVideoSource()
        fun onAddPhotoSource()
        fun onVideoPlayPause()
        fun onVideoRestart()
        fun onVideoSeek(positionMs: Long)
        fun onVideoLoopToggle(loop: Boolean)
        fun onUpdateActiveMediaScaleMode(mode: MediaScaleMode)

        fun onRefreshUsbDevices()
        fun onSelectUsbDevice(device: UsbDevice)
        fun onSelectUvcResolution(option: UvcResolutionOption)
        fun onUpdatePipConfig(config: DualCameraPipConfig)
        fun onChangeOrientation(orientation: StreamOrientation)
        fun onChangeManualRotation(degrees: Int)
        fun onChangeMirror(horizontal: Boolean, vertical: Boolean)
        fun onToggleFlashlight(enabled: Boolean)

        fun onToggleDestination(id: String, enabled: Boolean)
        fun onSaveDestination(destination: StreamDestination)
        fun onDeleteDestination(id: String)

        fun onStartYouTubeNativeLogin()
        fun onCreateYouTubeLive(title: String, privacy: String)
        fun onLogoutYouTube()
        fun onStartFacebookNativeLogin(appId: String)
        fun onStartFacebookWebLogin(appId: String)
        fun onCreateFacebookLive(title: String, description: String, privacyValue: String)
        fun onLogoutFacebook()

        fun onUpdateOverlayState(newState: OverlayState)
        fun onUpdateLogoTransformLive(logo: LogoOverlayConfig)
        fun onPickLogoFromGallery()
        fun onAdjustScore(teamA: Int, teamB: Int)
        fun onToggleScoreTimer()
        fun onResetScoreboardTimer()
        fun onSelectFilterPreset(preset: VideoFilterPreset)

        fun onUpdateAudioConfig(config: AudioEncoderConfig, requiresRestart: Boolean)
        fun onSelectAudioDevice(device: AudioDeviceInfo?, label: String)
        fun onSelectAudioInputMode(mode: AudioInputMode)

        fun onUpdateVideoConfig(config: VideoEncoderConfig, requiresPrepare: Boolean)
        fun onBitrateChangedLive(bitrateKbps: Int)
    }

    var activeTab: YoloPanelTab = YoloPanelTab.AUDIO
        private set

    init {
        tabButtons.forEach { (tab, triple) ->
            triple.first.setOnClickListener { selectTab(tab) }
        }
        btnHeaderAction.setOnClickListener { handleHeaderQuickAction() }
        selectTab(YoloPanelTab.AUDIO)
    }

    fun selectTab(tab: YoloPanelTab) {
        activeTab = tab
        updateTabIndicators()
        renderActiveTab()
        contentScroll.scrollTo(0, 0)
    }

    fun refresh() {
        renderActiveTab()
    }

    private fun updateTabIndicators() {
        val pink = ContextCompat.getColor(context, R.color.yolo_pink)
        val muted = ContextCompat.getColor(context, R.color.text_secondary)
        tabButtons.forEach { (tab, triple) ->
            val selected = tab == activeTab
            triple.second.imageTintList = ColorStateList.valueOf(if (selected) pink else muted)
            triple.third.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        }
        tvHeaderTitle.text = activeTab.headerTitle
        when (activeTab) {
            YoloPanelTab.AUDIO -> {
                btnHeaderAction.setImageResource(R.drawable.ic_volume_off)
                btnHeaderAction.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        context,
                        if (host.getMixerSettings().programEnabled) R.color.text_primary else R.color.yolo_pink_bright
                    )
                )
            }
            YoloPanelTab.PLATFORMS -> {
                btnHeaderAction.setImageResource(R.drawable.ic_add_plus)
                btnHeaderAction.imageTintList = ColorStateList.valueOf(pink)
            }
            YoloPanelTab.SWITCHER -> {
                btnHeaderAction.setImageResource(R.drawable.ic_add_plus)
                btnHeaderAction.imageTintList = ColorStateList.valueOf(pink)
            }
            YoloPanelTab.SETTINGS -> {
                btnHeaderAction.setImageResource(R.drawable.ic_usb_cam)
                btnHeaderAction.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.accent_usb)
                )
            }
            YoloPanelTab.OVERLAY -> {
                btnHeaderAction.setImageResource(R.drawable.ic_filter)
                btnHeaderAction.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.text_primary)
                )
            }
        }
    }

    private fun handleHeaderQuickAction() {
        when (activeTab) {
            YoloPanelTab.AUDIO -> {
                host.onToggleMuteAllAudio()
                updateTabIndicators()
                renderActiveTab()
            }
            YoloPanelTab.PLATFORMS -> showEditDestinationDialog(null)
            YoloPanelTab.SWITCHER -> host.onAddVideoSource()
            YoloPanelTab.SETTINGS -> {
                host.onRefreshUsbDevices()
                renderActiveTab()
            }
            YoloPanelTab.OVERLAY -> contentScroll.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun renderActiveTab() {
        contentContainer.removeAllViews()
        try {
            when (activeTab) {
                YoloPanelTab.AUDIO -> buildYoloAudioMixerTab(contentContainer)
                YoloPanelTab.SWITCHER -> buildSwitcherTransitionTab(contentContainer)
                YoloPanelTab.OVERLAY -> buildOverlayAndFilterTab(contentContainer)
                YoloPanelTab.PLATFORMS -> buildPlatformsAndAccountsTab(contentContainer)
                YoloPanelTab.SETTINGS -> buildCameraAndEncoderTab(contentContainer)
            }
        } catch (e: Exception) {
            android.util.Log.e("YoloRightPanel", "Error rendering tab $activeTab", e)
            contentContainer.addView(TextView(context).apply {
                text = "Gagal memuat ${activeTab.headerTitle}: ${e.message}"
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                textSize = 12f
            })
        }
    }

    // =========================================================================
    // TAB 5 (DEFAULT): YOLOBOX ULTRA AUDIO MIXER
    // =========================================================================
    private fun buildYoloAudioMixerTab(root: LinearLayout) {
        var mixer = host.getMixerSettings()
        var audioCfg = host.getAudioConfig()
        val uvcDevices = host.getUvcState()?.connectedDevices ?: emptyList()

        // 1. PROGRAM (Master Output) — [ON] [AFV] + Fader (-inf .. 0 .. +10 dB)
        root.addView(
            createYoloMixerChannelRow(
                channelTitle = "Program",
                isOn = mixer.programEnabled,
                showOnToggle = true,
                showAfv = true,
                isAfvOn = mixer.afvEnabled,
                gainDb = mixer.programGainDb,
                onToggle = { enabled ->
                    mixer = mixer.copy(programEnabled = enabled)
                    host.onUpdateMixerSettings(mixer)
                    updateTabIndicators()
                },
                onAfvToggle = { afv ->
                    mixer = mixer.copy(afvEnabled = afv)
                    host.onUpdateMixerSettings(mixer)
                },
                onGainChanged = { db ->
                    mixer = mixer.copy(programGainDb = db)
                    host.onUpdateMixerSettings(mixer)
                }
            )
        )
        root.addView(yoloDivider())

        // 2. MONITOR (Local Playback Monitor) — Fader (-inf .. 0 .. +10 dB)
        root.addView(
            createYoloMixerChannelRow(
                channelTitle = "Monitor",
                isOn = true,
                showOnToggle = false,
                showAfv = false,
                isAfvOn = false,
                gainDb = mixer.monitorGainDb,
                onToggle = {},
                onAfvToggle = {},
                onGainChanged = { db ->
                    mixer = mixer.copy(monitorGainDb = db)
                    host.onUpdateMixerSettings(mixer)
                }
            )
        )
        root.addView(yoloDivider())

        // 3. MIC — [ON] + Fader (-inf .. 0 .. +10 dB) + Delay Slider (0 .. 420ms)
        val micRow = createYoloMixerChannelRow(
            channelTitle = "MIC",
            isOn = mixer.micEnabled,
            showOnToggle = true,
            showAfv = false,
            isAfvOn = false,
            gainDb = mixer.micGainDb,
            onToggle = { enabled ->
                mixer = mixer.copy(micEnabled = enabled)
                host.onUpdateMixerSettings(mixer)
            },
            onAfvToggle = {},
            onGainChanged = { db ->
                mixer = mixer.copy(micGainDb = db)
                host.onUpdateMixerSettings(mixer)
            }
        )
        // Add YoloBox-style Delay slider (0 .. 420ms) right inside the MIC block!
        val delayBlock = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(50), context.dp(4), 0, context.dp(2))
        }
        val delayHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        delayHeader.addView(TextView(context).apply {
            text = "Delay"
            textSize = 10.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val tvDelayVal = TextView(context).apply {
            text = "${mixer.micDelayMs}ms"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.yolo_pink))
        }
        delayHeader.addView(tvDelayVal)
        delayBlock.addView(delayHeader)

        val delaySeek = SeekBar(context).apply {
            max = 42 // 0..420ms in 10ms steps
            progress = (mixer.micDelayMs / 10).coerceIn(0, 42)
            progressTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.text_secondary))
            progressBackgroundTintList = ColorStateList.valueOf(0xFF394966.toInt())
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setPadding(context.dp(6), context.dp(4), context.dp(6), context.dp(2))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val ms = progress * 10
                    tvDelayVal.text = "${ms}ms"
                    if (fromUser) {
                        mixer = mixer.copy(micDelayMs = ms)
                        host.onUpdateMixerSettings(mixer)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        delayBlock.addView(delaySeek)
        val delayScaleRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        delayScaleRow.addView(TextView(context).apply {
            text = "0"
            textSize = 9f
            setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        delayScaleRow.addView(TextView(context).apply {
            text = "420ms"
            textSize = 9f
            setTextColor(ContextCompat.getColor(context, R.color.text_muted))
        })
        delayBlock.addView(delayScaleRow)
        micRow.addView(delayBlock)
        root.addView(micRow)
        root.addView(yoloDivider())

        // 4. VIDEO MEDIA AUDIO — [ON/OFF] + Fader (-inf .. 0 .. +10 dB)
        root.addView(
            createYoloMixerChannelRow(
                channelTitle = "VIDEO",
                isOn = mixer.videoAudioEnabled,
                showOnToggle = true,
                showAfv = false,
                isAfvOn = false,
                gainDb = mixer.videoAudioGainDb,
                onToggle = { enabled ->
                    mixer = mixer.copy(videoAudioEnabled = enabled)
                    host.onUpdateMixerSettings(mixer)
                },
                onAfvToggle = {},
                onGainChanged = { db ->
                    mixer = mixer.copy(videoAudioGainDb = db)
                    host.onUpdateMixerSettings(mixer)
                }
            )
        )
        root.addView(yoloDivider())

        // 5. Connected USB / UVC Camera Channels (mirrors HDMI-1 / USB-1 rows in YoloBox Ultra)
        if (uvcDevices.isNotEmpty()) {
            uvcDevices.forEachIndexed { idx, dev ->
                val isSelectedActive = host.getUvcState()?.activeDevice?.deviceId == dev.deviceId &&
                    host.getCurrentCameraSource() == CameraSourceType.USB_UVC
                val label = "USB-${idx + 1} (${(dev.productName ?: "UVC").take(12)})"
                root.addView(
                    createYoloMixerChannelRow(
                        channelTitle = label,
                        isOn = isSelectedActive && mixer.programEnabled,
                        showOnToggle = true,
                        showAfv = false,
                        isAfvOn = false,
                        gainDb = 0f,
                        onToggle = {
                            host.onSelectUsbDevice(dev)
                            renderActiveTab()
                        },
                        onAfvToggle = {},
                        onGainChanged = {}
                    )
                )
                root.addView(yoloDivider())
            }
        }

        // 6. Compact Input Mic Device & DSP Selector
        root.addView(sectionHeader(context, "Input Mikrofon & DSP"))
        val micCard = yoloCard()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val inputDevices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter {
            it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        val devGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        devGroup.addView(Chip(context).apply {
            text = "Auto"
            isCheckable = true
            isChecked = audioCfg.preferredDeviceId == -1
            setOnClickListener {
                audioCfg = audioCfg.copy(preferredDeviceId = -1, preferredDeviceName = "Auto (Sistem)")
                host.onSelectAudioDevice(null, "Auto (Sistem)")
                host.onUpdateAudioConfig(audioCfg, false)
            }
        })
        inputDevices.forEach { dev ->
            val label = when (dev.type) {
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET ->
                    "USB: ${(dev.productName ?: "Mic").toString().take(12)}"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT: ${(dev.productName ?: "Mic").toString().take(10)}"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headset"
                else -> "Mic HP"
            }
            devGroup.addView(Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = audioCfg.preferredDeviceId == dev.id
                setOnClickListener {
                    audioCfg = audioCfg.copy(preferredDeviceId = dev.id, preferredDeviceName = label)
                    host.onSelectAudioDevice(dev, label)
                    host.onUpdateAudioConfig(audioCfg, false)
                }
            })
        }
        micCard.addView(devGroup)

        val isStreaming = host.isStreamingNow()
        micCard.addView(switchRow(context, "Stereo L/R", audioCfg.stereo) { checked ->
            audioCfg = audioCfg.copy(stereo = checked)
            host.onUpdateAudioConfig(audioCfg, !isStreaming)
        })
        micCard.addView(switchRow(context, "Noise Suppressor", audioCfg.noiseSuppressor) { checked ->
            audioCfg = audioCfg.copy(noiseSuppressor = checked)
            host.onUpdateAudioConfig(audioCfg, !isStreaming)
        })
        micCard.addView(switchRow(context, "Echo Canceler", audioCfg.echoCanceler) { checked ->
            audioCfg = audioCfg.copy(echoCanceler = checked)
            host.onUpdateAudioConfig(audioCfg, !isStreaming)
        })

        // Screen capture internal audio modes if MediaProjection is active
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && host.hasMediaProjection()) {
            val modeGroup = ChipGroup(context).apply {
                isSingleSelection = true
                isSelectionRequired = true
            }
            AudioInputMode.entries.forEach { mode ->
                modeGroup.addView(Chip(context).apply {
                    text = mode.label
                    isCheckable = true
                    isChecked = audioCfg.inputMode == mode
                    setOnClickListener {
                        audioCfg = audioCfg.copy(inputMode = mode)
                        host.onSelectAudioInputMode(mode)
                        host.onUpdateAudioConfig(audioCfg, false)
                    }
                })
            }
            micCard.addView(modeGroup)
        }
        root.addView(micCard)
    }

    private fun createYoloMixerChannelRow(
        channelTitle: String,
        isOn: Boolean,
        showOnToggle: Boolean,
        showAfv: Boolean,
        isAfvOn: Boolean,
        gainDb: Float,
        onToggle: (Boolean) -> Unit,
        onAfvToggle: (Boolean) -> Unit,
        onGainChanged: (Float) -> Unit
    ): LinearLayout {
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dp(6), 0, context.dp(6))
        }
        val mainRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // Left pill column: [ON/OFF] + optional [AFV] (exact YoloBox Ultra silhouette!)
        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(context.dp(46), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = context.dp(6)
            }
        }
        if (showOnToggle) {
            var currentOn = isOn
            val pill = TextView(context).apply {
                text = if (currentOn) "ON" else "OFF"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(context.dp(42), context.dp(24))
                isClickable = true
                isFocusable = true
            }
            fun styleOnPill() {
                pill.text = if (currentOn) "ON" else "OFF"
                pill.setTextColor(
                    if (currentOn) Color.parseColor("#1A1020") else Color.parseColor("#CBD5E1")
                )
                pill.background = GradientDrawable().apply {
                    cornerRadius = context.dp(12).toFloat()
                    setColor(
                        if (currentOn) ContextCompat.getColor(context, R.color.yolo_pink_soft)
                        else ContextCompat.getColor(context, R.color.yolo_pill_off)
                    )
                }
            }
            styleOnPill()
            pill.setOnClickListener {
                currentOn = !currentOn
                styleOnPill()
                onToggle(currentOn)
            }
            leftCol.addView(pill)
        }
        if (showAfv) {
            var currentAfv = isAfvOn
            val afvPill = TextView(context).apply {
                text = "AFV"
                textSize = 9.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(context.dp(42), context.dp(22)).apply {
                    topMargin = context.dp(5)
                }
                isClickable = true
                isFocusable = true
            }
            fun styleAfvPill() {
                afvPill.setTextColor(
                    if (currentAfv) ContextCompat.getColor(context, R.color.yolo_pink_soft)
                    else Color.parseColor("#94A3B8")
                )
                afvPill.background = GradientDrawable().apply {
                    cornerRadius = context.dp(11).toFloat()
                    setColor(if (currentAfv) 0x33F06292 else Color.TRANSPARENT)
                    setStroke(
                        context.dp(1),
                        if (currentAfv) ContextCompat.getColor(context, R.color.yolo_pink)
                        else 0xFF475569.toInt()
                    )
                }
            }
            styleAfvPill()
            afvPill.setOnClickListener {
                currentAfv = !currentAfv
                styleAfvPill()
                onAfvToggle(currentAfv)
            }
            leftCol.addView(afvPill)
        }
        mainRow.addView(leftCol)

        // Right fader column: Title + dB readout + YoloBox rose-pink slider
        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(context).apply {
            text = channelTitle
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val tvDb = TextView(context).apply {
            text = SwitcherMixerSettings.formatDb(gainDb)
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.yolo_pink))
        }
        titleRow.addView(tvDb)
        rightCol.addView(titleRow)

        val scaleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(1), 0, 0)
        }
        scaleRow.addView(TextView(context).apply {
            text = "-inf"
            textSize = 8.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        scaleRow.addView(TextView(context).apply {
            text = "0"
            textSize = 8.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.5f)
        })
        scaleRow.addView(TextView(context).apply {
            text = "+10"
            textSize = 8.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.4f)
        })
        rightCol.addView(scaleRow)

        // Range: -48dB (-inf) to +10dB in 1dB steps (total 58 steps; 0dB at progress 48)
        val pink = ContextCompat.getColor(context, R.color.yolo_pink)
        val seekBar = SeekBar(context).apply {
            max = 58
            progress = (gainDb.toInt() + 48).coerceIn(0, 58)
            progressTintList = ColorStateList.valueOf(pink)
            progressBackgroundTintList = ColorStateList.valueOf(0xFF3A4A68.toInt())
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setPadding(context.dp(6), context.dp(3), context.dp(6), context.dp(3))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val db = (progress - 48).toFloat()
                    tvDb.text = SwitcherMixerSettings.formatDb(db)
                    if (fromUser) onGainChanged(db)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        rightCol.addView(seekBar)
        mainRow.addView(rightCol)

        wrapper.addView(mainRow)
        return wrapper
    }

    // =========================================================================
    // TAB 1: SEAMLESS TRANSITION, MEDIA PLAYBACK & DUAL-CAM PIP
    // =========================================================================
    private fun buildSwitcherTransitionTab(root: LinearLayout) {
        var mixer = host.getMixerSettings()
        val activeItem = host.getActiveSwitcherItem()
        val playback = host.getVideoPlaybackState()
        val videoConfig = host.getVideoConfig()
        var curPip = host.getPipConfig()
        val isStreaming = host.isStreamingNow()

        // Quick Add Input Buttons
        val addRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(6) }
        }
        addRow.addView(MaterialButton(context).apply {
            text = "+ Video"
            textSize = 11.5f
            setBackgroundColor(ContextCompat.getColor(context, R.color.yolo_pink))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(6)
            }
            setOnClickListener { host.onAddVideoSource() }
        })
        addRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "+ Foto"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { host.onAddPhotoSource() }
        })
        root.addView(addRow)

        // Seamless Transition Controls
        root.addView(sectionHeader(context, "Efek Transisi Seamless"))
        val transCard = yoloCard()
        val transGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        TransitionType.entries.forEach { t ->
            transGroup.addView(Chip(context).apply {
                text = t.label
                isCheckable = true
                isChecked = mixer.transitionType == t
                setOnClickListener {
                    mixer = mixer.copy(transitionType = t)
                    host.onUpdateMixerSettings(mixer)
                }
            })
        }
        transCard.addView(transGroup)
        transCard.addView(
            sliderRow(
                context = context,
                label = "Durasi Transisi",
                value = mixer.transitionDurationMs.toFloat(),
                min = 150f,
                max = 1000f,
                step = 50f,
                valueFormatter = { "${it.toInt()} ms" }
            ) { v ->
                mixer = mixer.copy(transitionDurationMs = v.toInt())
                host.onUpdateMixerSettings(mixer)
            }
        )
        root.addView(transCard)

        // Media Playback Deck (when Video or Photo input is active)
        if (activeItem?.kind == SwitcherSourceKind.LOCAL_VIDEO) {
            root.addView(sectionHeader(context, "Kontrol Video: ${activeItem.label}"))
            val vidCard = yoloCard()
            val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            btnRow.addView(MaterialButton(context).apply {
                text = if (playback.isPlaying) "⏸ Pause" else "▶ Play"
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(6)
                }
                setOnClickListener {
                    host.onVideoPlayPause()
                    renderActiveTab()
                }
            })
            btnRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "⏮ Ulang"
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { host.onVideoRestart() }
            })
            vidCard.addView(btnRow)

            if (playback.durationMs > 0L) {
                val seekPosSec = (playback.positionMs / 1000f)
                val durSec = (playback.durationMs / 1000f).coerceAtLeast(1f)
                vidCard.addView(
                    sliderRow(
                        context = context,
                        label = "Posisi Video",
                        value = seekPosSec.coerceIn(0f, durSec),
                        min = 0f,
                        max = durSec,
                        step = 1f,
                        valueFormatter = { sec ->
                            val s = sec.toLong()
                            val d = playback.durationMs / 1000L
                            String.format(Locale.US, "%02d:%02d / %02d:%02d", s / 60, s % 60, d / 60, d % 60)
                        }
                    ) { sec ->
                        host.onVideoSeek((sec * 1000f).toLong())
                    }
                )
            }
            vidCard.addView(switchRow(context, "Loop Otomatis (Putar Berulang)", playback.isLooping) { loop ->
                host.onVideoLoopToggle(loop)
            })
            root.addView(vidCard)
        } else if (activeItem?.kind == SwitcherSourceKind.LOCAL_PHOTO) {
            root.addView(sectionHeader(context, "Tampilan Foto: ${activeItem.label}"))
            val photoCard = yoloCard()
            val modeGroup = ChipGroup(context).apply {
                isSingleSelection = true
                isSelectionRequired = true
            }
            MediaScaleMode.entries.forEach { mode ->
                modeGroup.addView(Chip(context).apply {
                    text = mode.label
                    isCheckable = true
                    isChecked = activeItem.scaleMode == mode
                    setOnClickListener { host.onUpdateActiveMediaScaleMode(mode) }
                })
            }
            photoCard.addView(modeGroup)
            root.addView(photoCard)
        }

        // Dual-Camera Picture-in-Picture (PiP)
        val curSrc = host.getCurrentCameraSource()
        val pipAllowed = curSrc == CameraSourceType.USB_UVC ||
            curSrc == CameraSourceType.SCREEN_CAPTURE ||
            curSrc == CameraSourceType.LOCAL_VIDEO ||
            curSrc == CameraSourceType.LOCAL_PHOTO
        root.addView(sectionHeader(context, "Dual Camera PiP (Facecam)"))
        val pipCard = yoloCard()
        pipCard.addView(
            switchRow(
                context,
                "Aktifkan PiP Kamera HP",
                curPip.enabled && pipAllowed,
                if (pipAllowed) "Tampilkan Facecam di atas ${curSrc.label}"
                else "Pilih USB UVC / Video / Foto / Screen untuk PiP"
            ) { checked ->
                if (pipAllowed) {
                    curPip = curPip.copy(enabled = checked)
                    host.onUpdatePipConfig(curPip)
                }
            }
        )
        if (pipAllowed) {
            val lensGroup = ChipGroup(context).apply {
                isSingleSelection = true
                isSelectionRequired = true
            }
            PipCameraLens.entries.forEach { lens ->
                lensGroup.addView(Chip(context).apply {
                    text = lens.label
                    isCheckable = true
                    isChecked = curPip.lens == lens
                    setOnClickListener {
                        curPip = curPip.copy(lens = lens, enabled = true)
                        host.onUpdatePipConfig(curPip)
                    }
                })
            }
            pipCard.addView(lensGroup)
            pipCard.addView(
                sliderRow(context, "Ukuran PiP", curPip.scalePercent.toFloat(), 18f, 44f, 2f) {
                    curPip = curPip.copy(scalePercent = it.toInt(), enabled = true)
                    host.onUpdatePipConfig(curPip)
                }
            )
        }
        root.addView(pipCard)

        // Orientation, Rotation & Mirror
        root.addView(sectionHeader(context, "Orientasi, Rotasi & Mirror"))
        val orientCard = yoloCard()
        val orientGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        StreamOrientation.entries.forEach { orient ->
            orientGroup.addView(Chip(context).apply {
                text = if (orient == StreamOrientation.LANDSCAPE) "Landscape 16:9" else "Portrait 9:16"
                isCheckable = true
                isChecked = videoConfig.orientation == orient
                isEnabled = !isStreaming
                setOnClickListener { host.onChangeOrientation(orient) }
            })
        }
        orientCard.addView(orientGroup)

        val rotGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        listOf(0, 90, 180, 270).forEach { deg ->
            rotGroup.addView(Chip(context).apply {
                text = if (deg == 0) "Auto 0°" else "${deg}°"
                isCheckable = true
                isChecked = videoConfig.manualRotationOffset == deg
                setOnClickListener { host.onChangeManualRotation(deg) }
            })
        }
        orientCard.addView(rotGroup)

        var mirrorH = videoConfig.mirrorHorizontal
        var mirrorV = videoConfig.mirrorVertical
        orientCard.addView(switchRow(context, "Flip Horizontal", mirrorH) {
            mirrorH = it
            host.onChangeMirror(mirrorH, mirrorV)
        })
        orientCard.addView(switchRow(context, "Flip Vertikal", mirrorV) {
            mirrorV = it
            host.onChangeMirror(mirrorH, mirrorV)
        })
        if (curSrc == CameraSourceType.PHONE_BACK) {
            orientCard.addView(switchRow(context, "Flash / Senter HP", host.isFlashlightOn()) {
                host.onToggleFlashlight(it)
            })
        }
        root.addView(orientCard)
    }

    // =========================================================================
    // TAB 2: OVERLAYS, SCOREBOARD, LOGO & OPENGL COLOR FILTERS
    // =========================================================================
    private fun buildOverlayAndFilterTab(root: LinearLayout) {
        var state = host.getOverlayState()

        // Lower-Third Banner
        root.addView(sectionHeader(context, "Lower-Third / Banner Teks"))
        val textCard = yoloCard()
        val etTitle = EditText(context).apply {
            hint = "Judul Banner"
            setText(state.textOverlay.title)
        }
        val etSub = EditText(context).apply {
            hint = "Subjudul"
            setText(state.textOverlay.subtitle)
        }
        textCard.addView(switchRow(context, "Tampilkan Banner", state.textOverlay.enabled) { checked ->
            state = state.copy(textOverlay = state.textOverlay.copy(enabled = checked, title = etTitle.text.toString(), subtitle = etSub.text.toString()))
            host.onUpdateOverlayState(state)
        })
        textCard.addView(etTitle)
        textCard.addView(etSub)
        textCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Terapkan Banner"
            textSize = 11.5f
            setOnClickListener {
                state = state.copy(textOverlay = state.textOverlay.copy(enabled = true, title = etTitle.text.toString(), subtitle = etSub.text.toString()))
                host.onUpdateOverlayState(state)
            }
        })
        root.addView(textCard)

        // Live Scoreboard with inline score controls
        root.addView(sectionHeader(context, "Scoreboard Olahraga"))
        val sbCard = yoloCard()
        val etMatch = EditText(context).apply {
            hint = "Babak (BABAK 1)"
            setText(state.scoreboard.matchTitle)
        }
        val etTeamA = EditText(context).apply {
            hint = "Tim A"
            setText(state.scoreboard.teamAName)
        }
        val etTeamB = EditText(context).apply {
            hint = "Tim B"
            setText(state.scoreboard.teamBName)
        }
        sbCard.addView(switchRow(context, "Tampilkan Scoreboard", state.scoreboard.enabled) { checked ->
            state = state.copy(scoreboard = state.scoreboard.copy(enabled = checked, matchTitle = etMatch.text.toString(), teamAName = etTeamA.text.toString(), teamBName = etTeamB.text.toString()))
            host.onUpdateOverlayState(state)
            renderActiveTab()
        })
        if (state.scoreboard.enabled) {
            val scoreQuick = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, context.dp(4), 0, context.dp(6))
            }
            scoreQuick.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "A +1"
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(4) }
                setOnClickListener { host.onAdjustScore(1, 0); renderActiveTab() }
            })
            scoreQuick.addView(TextView(context).apply {
                text = "${state.scoreboard.teamAScore} - ${state.scoreboard.teamBScore}"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
                setPadding(context.dp(8), 0, context.dp(8), 0)
            })
            scoreQuick.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "B +1"
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = context.dp(4) }
                setOnClickListener { host.onAdjustScore(0, 1); renderActiveTab() }
            })
            sbCard.addView(scoreQuick)
        }
        sbCard.addView(etMatch)
        sbCard.addView(etTeamA)
        sbCard.addView(etTeamB)
        val sbRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        sbRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Update"
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                state = state.copy(scoreboard = state.scoreboard.copy(enabled = true, matchTitle = etMatch.text.toString(), teamAName = etTeamA.text.toString(), teamBName = etTeamB.text.toString()))
                host.onUpdateOverlayState(state)
            }
        })
        sbRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = if (state.scoreboard.timerRunning) "⏸ Timer" else "▶ Timer"
            textSize = 11f
            setOnClickListener { host.onToggleScoreTimer(); renderActiveTab() }
        })
        sbRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "Reset"
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.accent_warning))
            setOnClickListener {
                state = state.copy(scoreboard = state.scoreboard.copy(teamAScore = 0, teamBScore = 0, timerSeconds = 0, timerRunning = false))
                host.onResetScoreboardTimer()
                host.onUpdateOverlayState(state)
                renderActiveTab()
            }
        })
        sbCard.addView(sbRow)
        root.addView(sbCard)

        // Logo Watermark & Clock
        root.addView(sectionHeader(context, "Logo Watermark & Jam"))
        val logoCard = yoloCard()
        logoCard.addView(switchRow(context, "Tampilkan Logo", state.logoOverlay.enabled, "Bisa geser langsung di monitor") { checked ->
            state = state.copy(logoOverlay = state.logoOverlay.copy(enabled = checked))
            host.onUpdateOverlayState(state)
        })
        logoCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Pilih Logo PNG/JPG"
            textSize = 11.5f
            setOnClickListener { host.onPickLogoFromGallery() }
        })
        logoCard.addView(sliderRow(context, "Opacity Logo", state.logoOverlay.opacityPercent.toFloat(), 10f, 100f, 5f) { v ->
            val updated = state.logoOverlay.copy(opacityPercent = v.toInt())
            state = state.copy(logoOverlay = updated)
            host.onUpdateLogoTransformLive(updated)
        })
        logoCard.addView(sliderRow(context, "Ukuran Logo", state.logoOverlay.scalePercent.toFloat(), 8f, 45f, 1f) { v ->
            val updated = state.logoOverlay.copy(scalePercent = v.toInt())
            state = state.copy(logoOverlay = updated)
            host.onUpdateLogoTransformLive(updated)
        })
        logoCard.addView(switchRow(context, "Jam Digital Live", state.clockOverlay.enabled) { checked ->
            state = state.copy(clockOverlay = state.clockOverlay.copy(enabled = checked))
            host.onUpdateOverlayState(state)
        })
        root.addView(logoCard)

        // OpenGL Color Filters
        root.addView(sectionHeader(context, "Filter Warna OpenGL"))
        val filterCard = yoloCard()
        val filterGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        VideoFilterPreset.entries.forEach { preset ->
            filterGroup.addView(Chip(context).apply {
                text = preset.label
                isCheckable = true
                isChecked = preset == state.filterPreset
                setOnClickListener { host.onSelectFilterPreset(preset) }
            })
        }
        filterCard.addView(filterGroup)
        root.addView(filterCard)
    }

    // =========================================================================
    // TAB 3: MULTISTREAM PLATFORMS & YOUTUBE / FACEBOOK OAUTH
    // =========================================================================
    private fun buildPlatformsAndAccountsTab(root: LinearLayout) {
        val destinations = host.getDestinations()

        root.addView(MaterialButton(context).apply {
            text = "+ Tambah Platform (YT / FB / TikTok / RTMP / SRT)"
            textSize = 11.5f
            setBackgroundColor(ContextCompat.getColor(context, R.color.yolo_pink))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(8) }
            setOnClickListener { showEditDestinationDialog(null) }
        })

        root.addView(sectionHeader(context, "Tujuan Siaran (${destinations.size})"))
        destinations.forEach { dest ->
            val card = yoloCard()
            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(TextView(context).apply {
                text = dest.platform.shortCode
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = context.dp(5).toFloat()
                    setColor(dest.platform.badgeColor)
                }
                setPadding(context.dp(7), context.dp(2), context.dp(7), context.dp(2))
            })
            val infoCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = context.dp(8)
                }
            }
            infoCol.addView(TextView(context).apply {
                text = dest.name
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            })
            val statusStr = when {
                dest.state == ConnectionState.LIVE -> "● LIVE (${dest.bitrateBps / 1000} kbps)"
                dest.state == ConnectionState.CONNECTING -> "Menghubungkan..."
                dest.state == ConnectionState.RECONNECTING -> "Reconnect (#${dest.reconnectAttempt})..."
                dest.state == ConnectionState.ERROR -> "Error: ${dest.lastError ?: "Gagal"}"
                dest.streamKey.isBlank() && !dest.platform.isSrt -> "Belum diisi Stream Key"
                else -> dest.serverUrl
            }
            infoCol.addView(TextView(context).apply {
                text = statusStr
                textSize = 10.5f
                setTextColor(
                    when (dest.state) {
                        ConnectionState.LIVE -> ContextCompat.getColor(context, R.color.accent_success)
                        ConnectionState.ERROR -> ContextCompat.getColor(context, R.color.accent_live)
                        else -> ContextCompat.getColor(context, R.color.text_secondary)
                    }
                )
            })
            topRow.addView(infoCol)
            topRow.addView(SwitchMaterial(context).apply {
                isChecked = dest.enabled
                setOnCheckedChangeListener { _, checked -> host.onToggleDestination(dest.id, checked) }
            })
            card.addView(topRow)

            val actionRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, context.dp(4), 0, 0)
            }
            actionRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Edit Key"
                textSize = 10.5f
                setOnClickListener { showEditDestinationDialog(dest) }
            })
            actionRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Hapus"
                textSize = 10.5f
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                setOnClickListener {
                    host.onDeleteDestination(dest.id)
                    renderActiveTab()
                }
            })
            card.addView(actionRow)
            root.addView(card)
        }

        // OAuth Quick Login (YouTube & Facebook)
        val oauthManager = host.getOAuthManager()
        val ytAuth = host.getYouTubeAuth()
        val fbAuth = host.getFacebookAuth()
        val hasFbApp = oauthManager.buildFacebookNativeLoginIntent(fbAuth.clientId.ifBlank { "0" }) != null

        root.addView(sectionHeader(context, "Login Otomatis YouTube & Facebook"))
        val ytCard = yoloCard()
        if (!ytAuth.isConnected) {
            ytCard.addView(MaterialButton(context).apply {
                text = "Login Google / YouTube"
                textSize = 11.5f
                setBackgroundColor(ContextCompat.getColor(context, R.color.platform_youtube))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setOnClickListener { host.onStartYouTubeNativeLogin() }
            })
        } else {
            ytCard.addView(TextView(context).apply {
                text = "● YouTube: ${ytAuth.accountName}"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.accent_success))
            })
            val etYtTitle = EditText(context).apply {
                hint = "Judul Live YouTube"
                setText("StreamFi Live Switcher")
            }
            ytCard.addView(etYtTitle)
            var ytPriv = "unlisted"
            val ytPrivGroup = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
            listOf("public" to "Publik", "unlisted" to "Unlisted", "private" to "Pribadi").forEach { (k, lbl) ->
                ytPrivGroup.addView(Chip(context).apply {
                    text = lbl; isCheckable = true; isChecked = k == ytPriv
                    setOnClickListener { ytPriv = k }
                })
            }
            ytCard.addView(ytPrivGroup)
            val ytRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            ytRow.addView(MaterialButton(context).apply {
                text = "Buat Live YT"
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { host.onCreateYouTubeLive(etYtTitle.text.toString().trim(), ytPriv) }
            })
            ytRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Logout"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                setOnClickListener { host.onLogoutYouTube(); renderActiveTab() }
            })
            ytCard.addView(ytRow)
        }
        root.addView(ytCard)

        val fbCard = yoloCard()
        if (!fbAuth.isConnected) {
            val builtInAppId = fbAuth.clientId.ifBlank { StreamConfigRepository.DEFAULT_FACEBOOK_APP_ID }
            fbCard.addView(MaterialButton(context).apply {
                text = "Login Facebook Live"
                textSize = 11.5f
                setBackgroundColor(ContextCompat.getColor(context, R.color.platform_facebook))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setOnClickListener {
                    if (hasFbApp) host.onStartFacebookNativeLogin(builtInAppId)
                    else host.onStartFacebookWebLogin(builtInAppId)
                }
            })
        } else {
            fbCard.addView(TextView(context).apply {
                text = "● Facebook: ${fbAuth.accountName}"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.accent_success))
            })
            val etFbTitle = EditText(context).apply { hint = "Judul Live FB"; setText("StreamFi Live Switcher") }
            val etFbDesc = EditText(context).apply { hint = "Deskripsi"; setText("Live via StreamFi Live") }
            fbCard.addView(etFbTitle)
            fbCard.addView(etFbDesc)
            var fbPriv = "EVERYONE"
            val fbPrivGroup = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
            listOf("EVERYONE" to "Publik", "ALL_FRIENDS" to "Teman", "SELF" to "Pribadi").forEach { (k, lbl) ->
                fbPrivGroup.addView(Chip(context).apply {
                    text = lbl; isCheckable = true; isChecked = k == fbPriv
                    setOnClickListener { fbPriv = k }
                })
            }
            fbCard.addView(fbPrivGroup)
            val fbRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            fbRow.addView(MaterialButton(context).apply {
                text = "Buat Live FB"
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { host.onCreateFacebookLive(etFbTitle.text.toString().trim(), etFbDesc.text.toString().trim(), fbPriv) }
            })
            fbRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Logout"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                setOnClickListener { host.onLogoutFacebook(); renderActiveTab() }
            })
            fbCard.addView(fbRow)
        }
        root.addView(fbCard)
    }

    private fun showEditDestinationDialog(existing: StreamDestination?) {
        var selectedPlatform = existing?.platform ?: PlatformType.YOUTUBE
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(12), context.dp(20), context.dp(8))
        }
        val etName = EditText(context).apply {
            hint = "Nama Profil"
            setText(existing?.name ?: selectedPlatform.displayName)
        }
        val etUrl = EditText(context).apply {
            hint = "RTMP / RTMPS / SRT URL"
            setText(existing?.serverUrl ?: selectedPlatform.defaultServerUrl)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val etKey = EditText(context).apply {
            hint = "Stream Key"
            setText(existing?.streamKey ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        val chips = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        PlatformType.entries.forEach { p ->
            chips.addView(Chip(context).apply {
                text = p.shortCode
                isCheckable = true
                isChecked = p == selectedPlatform
                setOnClickListener {
                    selectedPlatform = p
                    if (existing == null) etName.setText(p.displayName)
                    etUrl.setText(p.defaultServerUrl)
                }
            })
        }
        container.addView(chips)
        container.addView(etName)
        container.addView(etUrl)
        container.addView(etKey)

        MaterialAlertDialogBuilder(context)
            .setTitle(if (existing == null) "Tambah Platform" else "Edit ${existing.name}")
            .setView(container)
            .setPositiveButton("Simpan") { _, _ ->
                val updated = existing?.copy(
                    name = etName.text.toString().trim().ifEmpty { selectedPlatform.displayName },
                    platform = selectedPlatform,
                    serverUrl = etUrl.text.toString().trim(),
                    streamKey = etKey.text.toString().trim(),
                    enabled = true
                ) ?: StreamDestination(
                    name = etName.text.toString().trim().ifEmpty { selectedPlatform.displayName },
                    platform = selectedPlatform,
                    serverUrl = etUrl.text.toString().trim(),
                    streamKey = etKey.text.toString().trim(),
                    enabled = true
                )
                host.onSaveDestination(updated)
                renderActiveTab()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // =========================================================================
    // TAB 4: MULTI-UVC CAMERA CONTROLS & VIDEO ENCODER
    // =========================================================================
    private fun buildCameraAndEncoderTab(root: LinearLayout) {
        val uvcState = host.getUvcState()
        val uvcSource = host.getUvcSource()
        var cfg = host.getVideoConfig()
        val isStreaming = host.isStreamingNow()

        // UVC Cameras & Hardware Input Resolution
        if (uvcState != null && uvcSource != null) {
            root.addView(sectionHeader(context, "Kamera USB / Capture Card (UVC)"))
            val usbCard = yoloCard()
            val statusRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            statusRow.addView(TextView(context).apply {
                text = uvcState.statusMessage
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (uvcState.isCameraOpen) R.color.accent_success else R.color.accent_warning
                    )
                )
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            statusRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Refresh"
                textSize = 10.5f
                setOnClickListener { host.onRefreshUsbDevices(); renderActiveTab() }
            })
            usbCard.addView(statusRow)

            if (uvcState.connectedDevices.isNotEmpty()) {
                val devGroup = ChipGroup(context).apply { isSingleSelection = true }
                uvcState.connectedDevices.forEachIndexed { idx, dev ->
                    devGroup.addView(Chip(context).apply {
                        text = "USB-${idx + 1} • ${(dev.productName ?: "UVC").take(14)}"
                        isCheckable = true
                        isChecked = uvcState.activeDevice?.deviceId == dev.deviceId
                        setOnClickListener { host.onSelectUsbDevice(dev); renderActiveTab() }
                    })
                }
                usbCard.addView(devGroup)
            }

            if (uvcState.supportedResolutions.isNotEmpty()) {
                usbCard.addView(TextView(context).apply {
                    text = "Resolusi Input Sensor (${uvcState.supportedResolutions.size}):"
                    textSize = 11f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    setPadding(0, context.dp(6), 0, context.dp(4))
                })
                uvcState.supportedResolutions.take(10).forEach { opt ->
                    val isSelected = uvcState.activeResolution?.key() == opt.key()
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(context.dp(8), context.dp(7), context.dp(8), context.dp(7))
                        background = GradientDrawable().apply {
                            cornerRadius = context.dp(7).toFloat()
                            setColor(if (isSelected) 0x33F06292 else 0xFF131C2E.toInt())
                            setStroke(
                                context.dp(1),
                                if (isSelected) ContextCompat.getColor(context, R.color.yolo_pink)
                                else ContextCompat.getColor(context, R.color.yolo_divider)
                            )
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = context.dp(4) }
                        isClickable = true
                        setOnClickListener { host.onSelectUvcResolution(opt); renderActiveTab() }
                    }
                    row.addView(TextView(context).apply {
                        text = "${opt.qualityTag}  ${opt.width}×${opt.height} @ ${opt.fps}fps"
                        textSize = 11.5f
                        setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    row.addView(TextView(context).apply {
                        text = opt.formatLabel
                        textSize = 10f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(
                            ContextCompat.getColor(
                                context,
                                if (opt.formatLabel == "MJPEG") R.color.accent_success else R.color.accent_warning
                            )
                        )
                    })
                    usbCard.addView(row)
                }
            }
            root.addView(usbCard)

            // UVC Hardware Sensor Controls
            val ctrl = uvcState.hardwareControls
            val hasCtrl = uvcState.isCameraOpen && (
                ctrl.brightnessSupported || ctrl.contrastSupported || ctrl.saturationSupported ||
                    ctrl.sharpnessSupported || ctrl.zoomSupported || ctrl.autoFocusSupported ||
                    ctrl.autoWhiteBalanceSupported
                )
            if (hasCtrl) {
                root.addView(sectionHeader(context, "Kontrol Sensor Hardware UVC"))
                val ctrlCard = yoloCard()
                if (ctrl.brightnessSupported) ctrlCard.addView(sliderRow(context, "Brightness", ctrl.brightness.toFloat(), 0f, 100f) { uvcSource.updateBrightness(it.toInt()) })
                if (ctrl.contrastSupported) ctrlCard.addView(sliderRow(context, "Contrast", ctrl.contrast.toFloat(), 0f, 100f) { uvcSource.updateContrast(it.toInt()) })
                if (ctrl.saturationSupported) ctrlCard.addView(sliderRow(context, "Saturation", ctrl.saturation.toFloat(), 0f, 100f) { uvcSource.updateSaturation(it.toInt()) })
                if (ctrl.sharpnessSupported) ctrlCard.addView(sliderRow(context, "Sharpness", ctrl.sharpness.toFloat(), 0f, 100f) { uvcSource.updateSharpness(it.toInt()) })
                if (ctrl.zoomSupported) ctrlCard.addView(sliderRow(context, "Zoom", ctrl.zoom.toFloat(), 0f, 100f) { uvcSource.updateZoom(it.toInt()) })
                if (ctrl.autoFocusSupported) ctrlCard.addView(switchRow(context, "Auto Focus", ctrl.autoFocus) { uvcSource.updateAutoFocus(it) })
                if (ctrl.autoWhiteBalanceSupported) ctrlCard.addView(switchRow(context, "Auto WB", ctrl.autoWhiteBalance) { uvcSource.updateAutoWhiteBalance(it) })
                ctrlCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "Reset Sensor Default"
                    textSize = 11f
                    setOnClickListener { uvcSource.resetHardwareControls(); renderActiveTab() }
                })
                root.addView(ctrlCard)
            }
        }

        // Video Encoder & Live Bitrate
        root.addView(sectionHeader(context, "Encoder & Bitrate (v${BuildConfig.VERSION_NAME})"))
        val encCard = yoloCard()
        encCard.addView(
            sliderRow(
                context,
                "Target Bitrate (Live)",
                cfg.bitrateKbps.toFloat(),
                500f,
                12000f,
                250f,
                { v ->
                    val kbps = v.toInt()
                    if (kbps >= 1000) String.format(Locale.US, "%.2f Mbps", kbps / 1000f) else "$kbps kbps"
                }
            ) { v ->
                cfg = cfg.copy(bitrateKbps = v.toInt())
                host.onBitrateChangedLive(v.toInt())
                host.onUpdateVideoConfig(cfg, false)
            }
        )

        val resGroup = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        OutputResolutionPreset.entries.forEach { preset ->
            resGroup.addView(Chip(context).apply {
                text = preset.label
                isCheckable = true
                isChecked = cfg.resolutionPreset == preset
                isEnabled = !isStreaming
                setOnClickListener {
                    cfg = cfg.copy(resolutionPreset = preset, bitrateKbps = preset.defaultBitrateKbps)
                    host.onUpdateVideoConfig(cfg, true)
                    renderActiveTab()
                }
            })
        }
        encCard.addView(resGroup)

        val fpsGroup = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        listOf(24, 30, 60).forEach { fps ->
            fpsGroup.addView(Chip(context).apply {
                text = "$fps FPS"
                isCheckable = true
                isChecked = cfg.fps == fps
                isEnabled = !isStreaming
                setOnClickListener {
                    cfg = cfg.copy(fps = fps)
                    host.onUpdateVideoConfig(cfg, true)
                }
            })
        }
        encCard.addView(fpsGroup)

        val codecGroup = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        StreamVideoCodec.entries.forEach { codec ->
            codecGroup.addView(Chip(context).apply {
                text = if (codec == StreamVideoCodec.H264) "H.264" else "H.265 / HEVC"
                isCheckable = true
                isChecked = cfg.codec == codec
                isEnabled = !isStreaming
                setOnClickListener {
                    cfg = cfg.copy(codec = codec)
                    host.onUpdateVideoConfig(cfg, true)
                }
            })
        }
        encCard.addView(codecGroup)
        encCard.addView(switchRow(context, "Auto-Reconnect Otomatis", cfg.autoReconnect) { checked ->
            cfg = cfg.copy(autoReconnect = checked)
            host.onUpdateVideoConfig(cfg, false)
        })
        root.addView(encCard)
    }

    private fun yoloCard(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = context.dp(8).toFloat()
            setColor(ContextCompat.getColor(context, R.color.yolo_tile_bg))
            setStroke(context.dp(1), ContextCompat.getColor(context, R.color.yolo_divider))
        }
        val p = context.dp(10)
        setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(8) }
    }

    private fun yoloDivider(): View = View(context).apply {
        setBackgroundColor(ContextCompat.getColor(context, R.color.yolo_divider))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            context.dp(1).coerceAtLeast(1)
        )
    }
}
