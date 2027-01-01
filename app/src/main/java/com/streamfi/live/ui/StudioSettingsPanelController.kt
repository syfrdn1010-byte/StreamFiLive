package com.streamfi.live.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import com.streamfi.live.R
import com.streamfi.live.auth.LiveOAuthManager
import com.streamfi.live.model.*
import com.streamfi.live.streaming.CustomUvcVideoSource
import com.streamfi.live.streaming.UvcCameraState
import com.streamfi.live.ui.dialogs.DialogUiHelper.cardBox
import com.streamfi.live.ui.dialogs.DialogUiHelper.dp
import com.streamfi.live.ui.dialogs.DialogUiHelper.sectionHeader
import com.streamfi.live.ui.dialogs.DialogUiHelper.sliderRow
import com.streamfi.live.ui.dialogs.DialogUiHelper.switchRow

enum class StudioTab(val title: String, val headerTitle: String) {
    CAMERA("Kamera & USB", "Kamera, USB Webcam & PiP"),
    PLATFORMS("Platform", "Platform Live & Multistream"),
    ACCOUNTS("Login Akun", "Login YouTube & Facebook"),
    OVERLAY("Overlay & Skor", "Overlay, Logo & Scoreboard"),
    FILTER("Filter", "Filter & Efek Real-Time"),
    AUDIO("Audio & Mic", "Audio Mixer & Input Mic"),
    ENCODER("Encoder", "Video Encoder & Bitrate")
}

/**
 * Full-height, tabbed Studio Settings Drawer Panel (replaces cramped BottomSheet popups).
 * - In Landscape: docks cleanly to the right (~430dp) so the live camera preview remains visible on the left.
 * - In Portrait: expands comfortably full-width with full safe-area insets.
 * - Switch across all 7 categories in 1 tap from the top horizontal tab bar.
 */
class StudioSettingsPanelController(
    private val context: Context,
    private val backdrop: FrameLayout,
    private val drawerPanel: LinearLayout,
    private val tvTitle: TextView,
    private val btnClose: MaterialButton,
    private val tabRow: LinearLayout,
    private val contentScroll: ScrollView,
    private val contentContainer: LinearLayout,
    private val host: Host
) {

    interface Host {
        fun getCurrentCameraSource(): CameraSourceType
        fun getUvcState(): UvcCameraState?
        fun getUvcSource(): CustomUvcVideoSource?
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

        fun onSelectCameraSource(source: CameraSourceType)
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
        fun onStartYouTubeBrowserLogin(clientId: String)
        fun onCreateYouTubeLive(title: String, privacy: String)
        fun onLogoutYouTube()
        fun onStartFacebookNativeLogin(appId: String)
        fun onStartFacebookWebLogin(appId: String)
        fun onOpenFacebookLiveProducer()
        fun onCreateFacebookLive(title: String, description: String, privacyValue: String)
        fun onLogoutFacebook()

        fun onUpdateOverlayState(newState: OverlayState)
        fun onUpdateLogoTransformLive(logo: LogoOverlayConfig)
        fun onPickLogoFromGallery()
        fun onResetScoreboardTimer()
        fun onSelectFilterPreset(preset: VideoFilterPreset)

        fun onUpdateAudioConfig(config: AudioEncoderConfig, requiresRestart: Boolean)
        fun onSelectAudioDevice(device: AudioDeviceInfo?, label: String)
        fun onSelectAudioInputMode(mode: AudioInputMode)
        fun onGainChanged(gainPercent: Int)

        fun onUpdateVideoConfig(config: VideoEncoderConfig, requiresPrepare: Boolean)
        fun onBitrateChangedLive(bitrateKbps: Int)
    }

    private var activeTab: StudioTab = StudioTab.CAMERA

    init {
        backdrop.setOnClickListener { close() }
        btnClose.setOnClickListener { close() }
    }

    fun isOpen(): Boolean = backdrop.visibility == View.VISIBLE

    fun open(tab: StudioTab) {
        activeTab = tab
        updatePanelWidthForOrientation()
        backdrop.visibility = View.VISIBLE
        renderTabs()
        renderActiveTabContent()
        contentScroll.scrollTo(0, 0)
    }

    fun close() {
        backdrop.visibility = View.GONE
    }

    fun refreshIfOpen() {
        if (isOpen()) {
            updatePanelWidthForOrientation()
            renderTabs()
            renderActiveTabContent()
        }
    }

    fun applySafeInsets(top: Int, bottom: Int, right: Int) {
        drawerPanel.setPadding(0, top, right, bottom)
        updatePanelWidthForOrientation()
    }

    fun updatePanelWidthForOrientation() {
        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val screenW = context.resources.displayMetrics.widthPixels
        val lp = drawerPanel.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.width = if (isLandscape) {
            minOf(context.dp(440), (screenW * 0.58f).toInt())
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT
        }
        lp.gravity = Gravity.END
        drawerPanel.layoutParams = lp
    }

    private fun renderTabs() {
        tabRow.removeAllViews()
        StudioTab.entries.forEach { tab ->
            val selected = tab == activeTab
            val pill = TextView(context).apply {
                text = tab.title
                textSize = 12.5f
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (selected) R.color.black else R.color.text_primary
                    )
                )
                background = GradientDrawable().apply {
                    cornerRadius = context.dp(18).toFloat()
                    setColor(
                        if (selected) ContextCompat.getColor(context, R.color.accent_usb)
                        else ContextCompat.getColor(context, R.color.studio_surface_elevated)
                    )
                }
                setPadding(context.dp(14), context.dp(8), context.dp(14), context.dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = context.dp(8) }
                isClickable = true
                setOnClickListener {
                    if (activeTab != tab) {
                        activeTab = tab
                        renderTabs()
                        renderActiveTabContent()
                        contentScroll.scrollTo(0, 0)
                    }
                }
            }
            tabRow.addView(pill)
        }
    }

    private fun renderActiveTabContent() {
        tvTitle.text = "${activeTab.headerTitle}  •  v${com.streamfi.live.BuildConfig.VERSION_NAME}"
        contentContainer.removeAllViews()
        try {
            when (activeTab) {
                StudioTab.CAMERA -> buildCameraTab(contentContainer)
                StudioTab.PLATFORMS -> buildPlatformsTab(contentContainer)
                StudioTab.ACCOUNTS -> buildAccountsTab(contentContainer)
                StudioTab.OVERLAY -> buildOverlayTab(contentContainer)
                StudioTab.FILTER -> buildFilterTab(contentContainer)
                StudioTab.AUDIO -> buildAudioTab(contentContainer)
                StudioTab.ENCODER -> buildEncoderTab(contentContainer)
            }
        } catch (e: Exception) {
            android.util.Log.e("StudioSettingsPanel", "Error rendering tab $activeTab", e)
            contentContainer.addView(TextView(context).apply {
                text = "Gagal memuat tab ${activeTab.title}: ${e.message}"
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                textSize = 13f
            })
        }
    }

    // =========================================================================
    // TAB 1: CAMERA, USB WEBCAM, ROTATION & DUAL-CAMERA PIP
    // =========================================================================
    private fun buildCameraTab(root: LinearLayout) {
        val currentSource = host.getCurrentCameraSource()
        val videoConfig = host.getVideoConfig()
        val uvcState = host.getUvcState()
        val uvcSource = host.getUvcSource()
        var curPip = host.getPipConfig()
        val isStreaming = host.isStreamingNow()

        root.addView(sectionHeader(context, "Sumber Video Utama"))
        val srcCard = cardBox(context)
        val sourceChips = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        CameraSourceType.entries.forEach { src ->
            sourceChips.addView(Chip(context).apply {
                text = src.label
                isCheckable = true
                isChecked = src == currentSource
                setOnClickListener {
                    host.onSelectCameraSource(src)
                    if (src == CameraSourceType.SCREEN_CAPTURE) close()
                    else renderActiveTabContent()
                }
            })
        }
        srcCard.addView(sourceChips)
        root.addView(srcCard)

        // Orientation, Rotation & Mirror
        root.addView(sectionHeader(context, "Orientasi & Rotasi Video"))
        val orientCard = cardBox(context)
        val orientGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        StreamOrientation.entries.forEach { orient ->
            orientGroup.addView(Chip(context).apply {
                text = orient.label
                isCheckable = true
                isChecked = videoConfig.orientation == orient
                isEnabled = !isStreaming
                setOnClickListener {
                    host.onChangeOrientation(orient)
                    close()
                }
            })
        }
        orientCard.addView(orientGroup)

        orientCard.addView(TextView(context).apply {
            text = "Koreksi Rotasi Kamera:"
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, context.dp(8), 0, context.dp(2))
        })
        val rotGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        listOf(0, 90, 180, 270).forEach { deg ->
            rotGroup.addView(Chip(context).apply {
                text = if (deg == 0) "Auto (0°)" else "${deg}°"
                isCheckable = true
                isChecked = videoConfig.manualRotationOffset == deg
                setOnClickListener { host.onChangeManualRotation(deg) }
            })
        }
        orientCard.addView(rotGroup)

        var mirrorH = videoConfig.mirrorHorizontal
        var mirrorV = videoConfig.mirrorVertical
        orientCard.addView(switchRow(context, "Flip Horizontal (Mirror)", mirrorH) {
            mirrorH = it
            host.onChangeMirror(mirrorH, mirrorV)
        })
        orientCard.addView(switchRow(context, "Flip Vertikal (Terbalik)", mirrorV) {
            mirrorV = it
            host.onChangeMirror(mirrorH, mirrorV)
        })
        if (currentSource == CameraSourceType.PHONE_BACK) {
            orientCard.addView(switchRow(context, "Lampu Flash / Senter HP", host.isFlashlightOn()) {
                host.onToggleFlashlight(it)
            })
        }
        root.addView(orientCard)

        // USB Webcam & Input Resolution Picker
        if (uvcState != null && uvcSource != null) {
            root.addView(sectionHeader(context, "USB Webcam (UVC) & Resolusi Input"))
            val usbCard = cardBox(context)
            val statusRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            statusRow.addView(TextView(context).apply {
                text = uvcState.statusMessage
                textSize = 13f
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
                text = "Refresh USB"
                textSize = 11f
                setOnClickListener {
                    host.onRefreshUsbDevices()
                    renderActiveTabContent()
                }
            })
            usbCard.addView(statusRow)

            if (uvcState.connectedDevices.isNotEmpty()) {
                val devGroup = ChipGroup(context).apply { isSingleSelection = true }
                uvcState.connectedDevices.forEachIndexed { idx, dev ->
                    devGroup.addView(Chip(context).apply {
                        val baseName = dev.productName?.takeIf { it.isNotBlank() }
                            ?: "USB Cam (${dev.vendorId}:${dev.productId})"
                        text = "UVC ${idx + 1} • $baseName"
                        isCheckable = true
                        isChecked = uvcState.activeDevice?.deviceId == dev.deviceId
                        setOnClickListener {
                            host.onSelectUsbDevice(dev)
                            renderActiveTabContent()
                        }
                    })
                }
                usbCard.addView(devGroup)
            }

            if (uvcState.supportedResolutions.isNotEmpty()) {
                usbCard.addView(TextView(context).apply {
                    text = "Pilih Resolusi Input Hardware (${uvcState.supportedResolutions.size} mode):"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    setPadding(0, context.dp(8), 0, context.dp(6))
                })
                uvcState.supportedResolutions.forEach { opt ->
                    val isSelected = uvcState.activeResolution?.key() == opt.key()
                    val item = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                        background = GradientDrawable().apply {
                            cornerRadius = context.dp(10).toFloat()
                            setColor(if (isSelected) 0x3300D4FF else 0xFF141923.toInt())
                            setStroke(
                                context.dp(1),
                                if (isSelected) ContextCompat.getColor(context, R.color.accent_usb)
                                else ContextCompat.getColor(context, R.color.studio_card_stroke)
                            )
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = context.dp(6) }
                        isClickable = true
                        setOnClickListener {
                            host.onSelectUvcResolution(opt)
                            renderActiveTabContent()
                        }
                    }
                    item.addView(TextView(context).apply {
                        text = opt.qualityTag
                        textSize = 10f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(ContextCompat.getColor(context, R.color.black))
                        background = GradientDrawable().apply {
                            cornerRadius = context.dp(6).toFloat()
                            setColor(ContextCompat.getColor(context, R.color.accent_usb))
                        }
                        setPadding(context.dp(6), context.dp(2), context.dp(6), context.dp(2))
                    })
                    item.addView(TextView(context).apply {
                        text = "  ${opt.width} × ${opt.height}  •  ${opt.fps} FPS"
                        textSize = 13f
                        setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    item.addView(TextView(context).apply {
                        text = opt.formatLabel
                        textSize = 11f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(
                            ContextCompat.getColor(
                                context,
                                if (opt.formatLabel == "MJPEG") R.color.accent_success else R.color.accent_warning
                            )
                        )
                    })
                    usbCard.addView(item)
                }
            }
            root.addView(usbCard)

            // UVC Hardware Controls if available
            val ctrl = uvcState.hardwareControls
            val hasCtrl = uvcState.isCameraOpen && (
                ctrl.brightnessSupported || ctrl.contrastSupported || ctrl.saturationSupported ||
                    ctrl.sharpnessSupported || ctrl.zoomSupported || ctrl.autoFocusSupported ||
                    ctrl.autoWhiteBalanceSupported
                )
            if (hasCtrl) {
                root.addView(sectionHeader(context, "Kontrol Hardware Sensor USB"))
                val ctrlCard = cardBox(context)
                if (ctrl.brightnessSupported) ctrlCard.addView(sliderRow(context, "Brightness", ctrl.brightness.toFloat(), 0f, 100f) { uvcSource.updateBrightness(it.toInt()) })
                if (ctrl.contrastSupported) ctrlCard.addView(sliderRow(context, "Contrast", ctrl.contrast.toFloat(), 0f, 100f) { uvcSource.updateContrast(it.toInt()) })
                if (ctrl.saturationSupported) ctrlCard.addView(sliderRow(context, "Saturation", ctrl.saturation.toFloat(), 0f, 100f) { uvcSource.updateSaturation(it.toInt()) })
                if (ctrl.sharpnessSupported) ctrlCard.addView(sliderRow(context, "Sharpness", ctrl.sharpness.toFloat(), 0f, 100f) { uvcSource.updateSharpness(it.toInt()) })
                if (ctrl.zoomSupported) ctrlCard.addView(sliderRow(context, "Zoom", ctrl.zoom.toFloat(), 0f, 100f) { uvcSource.updateZoom(it.toInt()) })
                if (ctrl.autoFocusSupported) ctrlCard.addView(switchRow(context, "Auto Focus", ctrl.autoFocus) { uvcSource.updateAutoFocus(it) })
                if (ctrl.autoWhiteBalanceSupported) ctrlCard.addView(switchRow(context, "Auto White Balance", ctrl.autoWhiteBalance) { uvcSource.updateAutoWhiteBalance(it) })
                ctrlCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "Reset Default Webcam"
                    setOnClickListener {
                        uvcSource.resetHardwareControls()
                        renderActiveTabContent()
                    }
                })
                root.addView(ctrlCard)
            }
        }

        // Dual Camera PiP
        root.addView(sectionHeader(context, "Dual Camera Picture-in-Picture (PiP)"))
        val pipCard = cardBox(context)
        val pipAllowed = currentSource == CameraSourceType.USB_UVC || currentSource == CameraSourceType.SCREEN_CAPTURE
        pipCard.addView(switchRow(
            context,
            "Aktifkan Kamera HP PiP (Facecam)",
            curPip.enabled && pipAllowed,
            if (pipAllowed) "Kamera HP tampil di pojok atas ${currentSource.label}"
            else "Pilih USB Webcam atau Screen Capture untuk mengaktifkan PiP"
        ) { checked ->
            if (pipAllowed) {
                curPip = curPip.copy(enabled = checked)
                host.onUpdatePipConfig(curPip)
            }
        })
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
            pipCard.addView(sliderRow(context, "Ukuran Kotak PiP", curPip.scalePercent.toFloat(), 18f, 44f, 2f) {
                curPip = curPip.copy(scalePercent = it.toInt(), enabled = true)
                host.onUpdatePipConfig(curPip)
            })
        }
        root.addView(pipCard)
    }

    // =========================================================================
    // TAB 2: PLATFORMS (MULTISTREAM)
    // =========================================================================
    private fun buildPlatformsTab(root: LinearLayout) {
        val destinations = host.getDestinations()

        root.addView(MaterialButton(context).apply {
            text = "+ Tambah Tujuan (YouTube / Facebook / TikTok / RTMP / SRT)"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(10) }
            setOnClickListener { showEditDestinationDialog(null) }
        })

        root.addView(sectionHeader(context, "Tujuan Siaran (${destinations.size})"))
        destinations.forEach { dest ->
            val card = cardBox(context)
            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(TextView(context).apply {
                text = dest.platform.shortCode
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.white))
                background = GradientDrawable().apply {
                    cornerRadius = context.dp(6).toFloat()
                    setColor(dest.platform.badgeColor)
                }
                setPadding(context.dp(8), context.dp(3), context.dp(8), context.dp(3))
            })
            val infoCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = context.dp(10)
                }
            }
            infoCol.addView(TextView(context).apply {
                text = dest.name
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            })
            val statusStr = when {
                dest.state == ConnectionState.LIVE -> "● LIVE (${dest.bitrateBps / 1000} kbps)"
                dest.state == ConnectionState.CONNECTING -> "Menghubungkan..."
                dest.state == ConnectionState.RECONNECTING -> "Menyambung ulang (#${dest.reconnectAttempt})..."
                dest.state == ConnectionState.ERROR -> "Error: ${dest.lastError ?: "Gagal"}"
                dest.streamKey.isBlank() && !dest.platform.isSrt -> "Belum diisi Stream Key — tap Edit"
                else -> dest.serverUrl
            }
            infoCol.addView(TextView(context).apply {
                text = statusStr
                textSize = 11f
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
                setPadding(0, context.dp(8), 0, 0)
            }
            actionRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Edit URL / Key"
                textSize = 11f
                setOnClickListener { showEditDestinationDialog(dest) }
            })
            actionRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Hapus"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                setOnClickListener {
                    host.onDeleteDestination(dest.id)
                    renderActiveTabContent()
                }
            })
            card.addView(actionRow)
            root.addView(card)
        }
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
                renderActiveTabContent()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // =========================================================================
    // TAB 3: LOGIN AKUN (YOUTUBE & FACEBOOK OAUTH)
    // =========================================================================
    private fun buildAccountsTab(root: LinearLayout) {
        val oauthManager = host.getOAuthManager()
        val ytAuth = host.getYouTubeAuth()
        val fbAuth = host.getFacebookAuth()
        val hasFbApp = oauthManager.buildFacebookNativeLoginIntent(fbAuth.clientId.ifBlank { "0" }) != null

        // YouTube (Clean 1-tap Login button only — no SHA-1 clutter)
        root.addView(sectionHeader(context, "YouTube Live"))
        val ytCard = cardBox(context)
        if (!ytAuth.isConnected) {
            ytCard.addView(MaterialButton(context).apply {
                text = "Login dengan Google / YouTube"
                setBackgroundColor(ContextCompat.getColor(context, R.color.platform_youtube))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener { host.onStartYouTubeNativeLogin() }
            })
        } else {
            ytCard.addView(TextView(context).apply {
                text = "● Terhubung: ${ytAuth.accountName}"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.accent_success))
                setPadding(0, 0, 0, context.dp(6))
            })
            val etTitle = EditText(context).apply {
                hint = "Judul Live YouTube"
                setText("StreamFi Live USB HD")
            }
            ytCard.addView(etTitle)
            var privacy = "unlisted"
            val privGroup = ChipGroup(context).apply {
                isSingleSelection = true
                isSelectionRequired = true
            }
            listOf("public" to "Publik", "unlisted" to "Tidak Publik", "private" to "Pribadi").forEach { (k, label) ->
                privGroup.addView(Chip(context).apply {
                    text = label
                    isCheckable = true
                    isChecked = k == privacy
                    setOnClickListener { privacy = k }
                })
            }
            ytCard.addView(privGroup)
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, context.dp(8), 0, 0)
            }
            row.addView(MaterialButton(context).apply {
                text = "Buat Live & Isi Key"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { host.onCreateYouTubeLive(etTitle.text.toString().trim(), privacy) }
            })
            row.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Logout"
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                setOnClickListener {
                    host.onLogoutYouTube()
                    renderActiveTabContent()
                }
            })
            ytCard.addView(row)
        }
        root.addView(ytCard)

        // Facebook (Clean 1-tap Login button only — App ID pre-configured internally)
        root.addView(sectionHeader(context, "Facebook Live"))
        val fbCard = cardBox(context)
        if (!fbAuth.isConnected) {
            val builtInAppId = fbAuth.clientId.ifBlank { com.streamfi.live.data.StreamConfigRepository.DEFAULT_FACEBOOK_APP_ID }
            fbCard.addView(MaterialButton(context).apply {
                text = "Login dengan Facebook"
                setBackgroundColor(ContextCompat.getColor(context, R.color.platform_facebook))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    if (hasFbApp) {
                        host.onStartFacebookNativeLogin(builtInAppId)
                    } else {
                        host.onStartFacebookWebLogin(builtInAppId)
                    }
                }
            })
        } else {
            fbCard.addView(TextView(context).apply {
                text = "● Terhubung: ${fbAuth.accountName}"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.accent_success))
                setPadding(0, 0, 0, context.dp(6))
            })
            val etFbTitle = EditText(context).apply {
                hint = "Judul Live Facebook"
                setText("StreamFi Live USB HD")
            }
            val etFbDesc = EditText(context).apply {
                hint = "Deskripsi Live (opsional)"
                setText("Live Streaming via StreamFi Live")
            }
            fbCard.addView(etFbTitle)
            fbCard.addView(etFbDesc)

            fbCard.addView(TextView(context).apply {
                text = "Privasi Siaran:"
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, context.dp(6), 0, context.dp(2))
            })
            var fbPrivacy = "EVERYONE"
            val fbPrivGroup = ChipGroup(context).apply {
                isSingleSelection = true
                isSelectionRequired = true
            }
            listOf(
                "EVERYONE" to "Publik",
                "ALL_FRIENDS" to "Teman",
                "SELF" to "Pribadi (Hanya Saya)"
            ).forEach { (apiVal, label) ->
                fbPrivGroup.addView(Chip(context).apply {
                    text = label
                    isCheckable = true
                    isChecked = apiVal == fbPrivacy
                    setOnClickListener { fbPrivacy = apiVal }
                })
            }
            fbCard.addView(fbPrivGroup)

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, context.dp(8), 0, 0)
            }
            row.addView(MaterialButton(context).apply {
                text = "Buat Live & Isi Key"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    host.onCreateFacebookLive(
                        etFbTitle.text.toString().trim(),
                        etFbDesc.text.toString().trim(),
                        fbPrivacy
                    )
                }
            })
            row.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Logout"
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                setOnClickListener {
                    host.onLogoutFacebook()
                    renderActiveTabContent()
                }
            })
            fbCard.addView(row)
        }
        root.addView(fbCard)
    }

    // =========================================================================
    // TAB 4: OVERLAY, LOGO & SCOREBOARD
    // =========================================================================
    private fun buildOverlayTab(root: LinearLayout) {
        var state = host.getOverlayState()

        root.addView(sectionHeader(context, "Lower-Third / Banner Teks"))
        val textCard = cardBox(context)
        val etTitle = EditText(context).apply {
            hint = "Judul Banner"
            setText(state.textOverlay.title)
        }
        val etSub = EditText(context).apply {
            hint = "Subjudul"
            setText(state.textOverlay.subtitle)
        }
        textCard.addView(switchRow(context, "Tampilkan Banner Teks", state.textOverlay.enabled) { checked ->
            state = state.copy(textOverlay = state.textOverlay.copy(enabled = checked, title = etTitle.text.toString(), subtitle = etSub.text.toString()))
            host.onUpdateOverlayState(state)
        })
        textCard.addView(etTitle)
        textCard.addView(etSub)
        textCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Terapkan Teks"
            setOnClickListener {
                state = state.copy(textOverlay = state.textOverlay.copy(enabled = true, title = etTitle.text.toString(), subtitle = etSub.text.toString()))
                host.onUpdateOverlayState(state)
            }
        })
        root.addView(textCard)

        root.addView(sectionHeader(context, "Papan Skor Live (Scoreboard)"))
        val sbCard = cardBox(context)
        val etMatch = EditText(context).apply {
            hint = "Babak (mis. BABAK 1)"
            setText(state.scoreboard.matchTitle)
        }
        val etTeamA = EditText(context).apply {
            hint = "Nama Tim A"
            setText(state.scoreboard.teamAName)
        }
        val etTeamB = EditText(context).apply {
            hint = "Nama Tim B"
            setText(state.scoreboard.teamBName)
        }
        sbCard.addView(switchRow(context, "Tampilkan Scoreboard", state.scoreboard.enabled) { checked ->
            state = state.copy(scoreboard = state.scoreboard.copy(enabled = checked, matchTitle = etMatch.text.toString(), teamAName = etTeamA.text.toString(), teamBName = etTeamB.text.toString()))
            host.onUpdateOverlayState(state)
        })
        sbCard.addView(etMatch)
        sbCard.addView(etTeamA)
        sbCard.addView(etTeamB)
        val sbRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        sbRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Update Nama"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                state = state.copy(scoreboard = state.scoreboard.copy(enabled = true, matchTitle = etMatch.text.toString(), teamAName = etTeamA.text.toString(), teamBName = etTeamB.text.toString()))
                host.onUpdateOverlayState(state)
            }
        })
        sbRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "Reset"
            setTextColor(ContextCompat.getColor(context, R.color.accent_warning))
            setOnClickListener {
                state = state.copy(scoreboard = state.scoreboard.copy(teamAScore = 0, teamBScore = 0, timerSeconds = 0, timerRunning = false))
                host.onResetScoreboardTimer()
                host.onUpdateOverlayState(state)
            }
        })
        sbCard.addView(sbRow)
        root.addView(sbCard)

        root.addView(sectionHeader(context, "Logo / Watermark (Bisa Digeser & Opacity)"))
        val extraCard = cardBox(context)
        extraCard.addView(switchRow(
            context,
            "Tampilkan Logo Watermark",
            state.logoOverlay.enabled,
            "Tips: Sentuh & geser logo langsung dengan jari di layar preview!"
        ) { checked ->
            state = state.copy(logoOverlay = state.logoOverlay.copy(enabled = checked))
            host.onUpdateOverlayState(state)
        })
        extraCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Pilih Logo PNG/JPG dari Galeri"
            setOnClickListener { host.onPickLogoFromGallery() }
        })

        extraCard.addView(sliderRow(
            context,
            "Opacity / Transparansi Logo",
            state.logoOverlay.opacityPercent.toFloat(),
            10f,
            100f,
            5f
        ) { v ->
            val updatedLogo = state.logoOverlay.copy(opacityPercent = v.toInt())
            state = state.copy(logoOverlay = updatedLogo)
            host.onUpdateLogoTransformLive(updatedLogo)
        })

        extraCard.addView(sliderRow(
            context,
            "Ukuran Logo",
            state.logoOverlay.scalePercent.toFloat(),
            8f,
            45f,
            1f
        ) { v ->
            val updatedLogo = state.logoOverlay.copy(scalePercent = v.toInt())
            state = state.copy(logoOverlay = updatedLogo)
            host.onUpdateLogoTransformLive(updatedLogo)
        })

        extraCard.addView(TextView(context).apply {
            text = "Posisi Cepat:"
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, context.dp(6), 0, context.dp(2))
        })
        val posGroup = ChipGroup(context).apply {
            isSingleSelection = true
        }
        OverlayPosition.entries.forEach { pos ->
            posGroup.addView(Chip(context).apply {
                text = pos.label
                isCheckable = true
                isChecked = !state.logoOverlay.useCustomPosition && state.logoOverlay.position == pos
                setOnClickListener {
                    val updatedLogo = state.logoOverlay.copy(
                        useCustomPosition = false,
                        position = pos,
                        xPercent = pos.xPercent,
                        yPercent = pos.yPercent
                    )
                    state = state.copy(logoOverlay = updatedLogo)
                    host.onUpdateLogoTransformLive(updatedLogo)
                }
            })
        }
        extraCard.addView(posGroup)

        extraCard.addView(sliderRow(
            context,
            "Geser Horizontal (Kiri ↔ Kanan)",
            state.logoOverlay.xPercent.coerceIn(0f, 90f),
            0f,
            90f,
            1f
        ) { x ->
            val updatedLogo = state.logoOverlay.copy(useCustomPosition = true, xPercent = x)
            state = state.copy(logoOverlay = updatedLogo)
            host.onUpdateLogoTransformLive(updatedLogo)
        })

        extraCard.addView(sliderRow(
            context,
            "Geser Vertikal (Atas ↔ Bawah)",
            state.logoOverlay.yPercent.coerceIn(0f, 90f),
            0f,
            90f,
            1f
        ) { y ->
            val updatedLogo = state.logoOverlay.copy(useCustomPosition = true, yPercent = y)
            state = state.copy(logoOverlay = updatedLogo)
            host.onUpdateLogoTransformLive(updatedLogo)
        })

        extraCard.addView(switchRow(context, "Jam Digital Live (HH:mm:ss)", state.clockOverlay.enabled) { checked ->
            state = state.copy(clockOverlay = state.clockOverlay.copy(enabled = checked))
            host.onUpdateOverlayState(state)
        })
        root.addView(extraCard)
    }

    // =========================================================================
    // TAB 5: FILTER REAL-TIME
    // =========================================================================
    private fun buildFilterTab(root: LinearLayout) {
        val currentPreset = host.getOverlayState().filterPreset
        root.addView(sectionHeader(context, "Filter Warna & Beauty (OpenGL Real-Time)"))
        val card = cardBox(context)
        val group = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        VideoFilterPreset.entries.forEach { preset ->
            group.addView(Chip(context).apply {
                text = preset.label
                isCheckable = true
                isChecked = preset == currentPreset
                setOnClickListener { host.onSelectFilterPreset(preset) }
            })
        }
        card.addView(group)
        root.addView(card)
    }

    // =========================================================================
    // TAB 6: AUDIO MIXER & MIC INPUT
    // =========================================================================
    private fun buildAudioTab(root: LinearLayout) {
        var cfg = host.getAudioConfig()
        val isStreaming = host.isStreamingNow()
        val hasProjection = host.hasMediaProjection()

        root.addView(sectionHeader(context, "Mode Sumber Audio"))
        val modeCard = cardBox(context)
        val modeGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        AudioInputMode.entries.forEach { mode ->
            val supported = mode == AudioInputMode.MICROPHONE ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasProjection)
            modeGroup.addView(Chip(context).apply {
                text = mode.label
                isCheckable = true
                isChecked = cfg.inputMode == mode
                isEnabled = supported
                setOnClickListener {
                    cfg = cfg.copy(inputMode = mode)
                    host.onSelectAudioInputMode(mode)
                    host.onUpdateAudioConfig(cfg, false)
                }
            })
        }
        modeCard.addView(modeGroup)
        root.addView(modeCard)

        root.addView(sectionHeader(context, "Pilihan Perangkat Input Mic"))
        val devCard = cardBox(context)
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
            text = "Otomatis (Sistem)"
            isCheckable = true
            isChecked = cfg.preferredDeviceId == -1
            setOnClickListener {
                cfg = cfg.copy(preferredDeviceId = -1, preferredDeviceName = "Auto (Sistem)")
                host.onSelectAudioDevice(null, "Auto (Sistem)")
                host.onUpdateAudioConfig(cfg, false)
            }
        })
        inputDevices.forEach { dev ->
            val label = when (dev.type) {
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Mic: ${dev.productName}"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth: ${dev.productName}"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headset Kabel"
                else -> "Mic Internal HP"
            }
            devGroup.addView(Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = cfg.preferredDeviceId == dev.id
                setOnClickListener {
                    cfg = cfg.copy(preferredDeviceId = dev.id, preferredDeviceName = label)
                    host.onSelectAudioDevice(dev, label)
                    host.onUpdateAudioConfig(cfg, false)
                }
            })
        }
        devCard.addView(devGroup)
        devCard.addView(sliderRow(context, "Mic Gain Boost", cfg.gainPercent.toFloat(), 0f, 200f, 5f) {
            cfg = cfg.copy(gainPercent = it.toInt())
            host.onGainChanged(it.toInt())
            host.onUpdateAudioConfig(cfg, false)
        })
        root.addView(devCard)

        root.addView(sectionHeader(context, "Stereo L/R & DSP"))
        val dspCard = cardBox(context)
        dspCard.addView(switchRow(context, "Stereo L/R (2 Channel)", cfg.stereo) { checked ->
            cfg = cfg.copy(stereo = checked)
            host.onUpdateAudioConfig(cfg, !isStreaming)
        })
        dspCard.addView(switchRow(context, "Noise Suppressor", cfg.noiseSuppressor) { checked ->
            cfg = cfg.copy(noiseSuppressor = checked)
            host.onUpdateAudioConfig(cfg, !isStreaming)
        })
        dspCard.addView(switchRow(context, "Echo Canceler", cfg.echoCanceler) { checked ->
            cfg = cfg.copy(echoCanceler = checked)
            host.onUpdateAudioConfig(cfg, !isStreaming)
        })
        root.addView(dspCard)
    }

    // =========================================================================
    // TAB 7: VIDEO ENCODER
    // =========================================================================
    private fun buildEncoderTab(root: LinearLayout) {
        var cfg = host.getVideoConfig()
        val isStreaming = host.isStreamingNow()

        root.addView(sectionHeader(context, "Video Bitrate (Bisa Diubah Saat Live)"))
        val brCard = cardBox(context)
        brCard.addView(sliderRow(
            context,
            "Target Bitrate Upload",
            cfg.bitrateKbps.toFloat(),
            500f,
            12000f,
            250f,
            { v ->
                val kbps = v.toInt()
                if (kbps >= 1000) String.format("%.2f Mbps", kbps / 1000f) else "$kbps kbps"
            }
        ) { v ->
            cfg = cfg.copy(bitrateKbps = v.toInt())
            host.onBitrateChangedLive(v.toInt())
            host.onUpdateVideoConfig(cfg, false)
        })
        root.addView(brCard)

        root.addView(sectionHeader(context, "Resolusi Output & FPS"))
        val resCard = cardBox(context)
        val resGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        OutputResolutionPreset.entries.forEach { preset ->
            resGroup.addView(Chip(context).apply {
                text = preset.label
                isCheckable = true
                isChecked = cfg.resolutionPreset == preset
                isEnabled = !isStreaming
                setOnClickListener {
                    cfg = cfg.copy(resolutionPreset = preset, bitrateKbps = preset.defaultBitrateKbps)
                    host.onUpdateVideoConfig(cfg, true)
                    renderActiveTabContent()
                }
            })
        }
        resCard.addView(resGroup)

        val fpsGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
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
        resCard.addView(fpsGroup)

        val codecGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        StreamVideoCodec.entries.forEach { codec ->
            codecGroup.addView(Chip(context).apply {
                text = codec.label
                isCheckable = true
                isChecked = cfg.codec == codec
                isEnabled = !isStreaming
                setOnClickListener {
                    cfg = cfg.copy(codec = codec)
                    host.onUpdateVideoConfig(cfg, true)
                }
            })
        }
        resCard.addView(codecGroup)
        resCard.addView(switchRow(context, "Auto-Reconnect Otomatis", cfg.autoReconnect) { checked ->
            cfg = cfg.copy(autoReconnect = checked)
            host.onUpdateVideoConfig(cfg, false)
        })
        root.addView(resCard)
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "$label disalin: $text", Toast.LENGTH_LONG).show()
    }
}
