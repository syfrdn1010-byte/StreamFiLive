package com.streamfi.live.ui.dialogs

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.streamfi.live.R
import com.streamfi.live.model.*
import com.streamfi.live.streaming.CustomUvcVideoSource
import com.streamfi.live.streaming.UvcCameraState
import com.streamfi.live.ui.dialogs.DialogUiHelper.cardBox
import com.streamfi.live.ui.dialogs.DialogUiHelper.createSheetContainer
import com.streamfi.live.ui.dialogs.DialogUiHelper.dp
import com.streamfi.live.ui.dialogs.DialogUiHelper.sectionHeader
import com.streamfi.live.ui.dialogs.DialogUiHelper.sliderRow
import com.streamfi.live.ui.dialogs.DialogUiHelper.switchRow

object CameraInputBottomSheet {

    interface Callbacks {
        fun onSelectCameraSource(source: CameraSourceType)
        fun onRefreshUsbDevices()
        fun onSelectUsbDevice(device: UsbDevice)
        fun onSelectUvcResolution(option: UvcResolutionOption)
        fun onUpdatePipConfig(config: DualCameraPipConfig)
        fun onChangeOrientation(orientation: StreamOrientation)
        fun onChangeManualRotation(degrees: Int)
        fun onChangeMirror(horizontal: Boolean, vertical: Boolean)
        fun onToggleFlashlight(enabled: Boolean)
    }

    fun show(
        context: Context,
        currentSource: CameraSourceType,
        uvcState: UvcCameraState,
        uvcSource: CustomUvcVideoSource,
        pipConfig: DualCameraPipConfig,
        videoConfig: VideoEncoderConfig,
        isStreaming: Boolean,
        isFlashlightOn: Boolean,
        callbacks: Callbacks
    ): BottomSheetDialog {
        var curPip = pipConfig
        val dialog = BottomSheetDialog(context)
        val (scroll, root) = createSheetContainer(
            context,
            "Kamera, Screen Capture & Dual-Cam PiP",
            "USB Webcam (UVC) + Resolusi Input, Screen Capture Live Game, & Picture-in-Picture"
        )

        // 1. Primary Video Source Picker (USB Webcam / Phone Back / Phone Front / Screen Capture Live Game)
        root.addView(sectionHeader(context, "Sumber Video Utama"))
        val sourceChips = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        CameraSourceType.entries.forEach { src ->
            val chip = Chip(context).apply {
                text = src.label
                isCheckable = true
                isChecked = src == currentSource
                setOnClickListener {
                    callbacks.onSelectCameraSource(src)
                    dialog.dismiss()
                }
            }
            sourceChips.addView(chip)
        }
        root.addView(sourceChips)

        // 2. Dual-Camera Picture-in-Picture (USB Webcam + Phone Cam OR Screen Capture + Facecam!)
        root.addView(sectionHeader(context, "Dual Camera Picture-in-Picture (PiP)"))
        val pipCard = cardBox(context)
        val pipAllowed = currentSource == CameraSourceType.USB_UVC || currentSource == CameraSourceType.SCREEN_CAPTURE
        pipCard.addView(switchRow(
            context,
            "Aktifkan Kamera HP PiP (Facecam)",
            curPip.enabled && pipAllowed,
            if (pipAllowed) {
                "Tampilkan Kamera HP di pojok layar di atas ${currentSource.label}"
            } else {
                "Pilih USB Webcam atau Screen Capture sebagai sumber utama untuk memakai Dual-Cam PiP"
            }
        ) { checked ->
            if (pipAllowed) {
                curPip = curPip.copy(enabled = checked)
                callbacks.onUpdatePipConfig(curPip)
            }
        })

        if (pipAllowed) {
            pipCard.addView(TextView(context).apply {
                text = "Lensa Kamera PiP:"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, context.dp(6), 0, context.dp(2))
            })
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
                        callbacks.onUpdatePipConfig(curPip)
                    }
                })
            }
            pipCard.addView(lensGroup)

            pipCard.addView(TextView(context).apply {
                text = "Posisi PiP:"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, context.dp(6), 0, context.dp(2))
            })
            val posGroup = ChipGroup(context).apply {
                isSingleSelection = true
                isSelectionRequired = true
            }
            listOf(
                OverlayPosition.TOP_LEFT,
                OverlayPosition.TOP_RIGHT,
                OverlayPosition.BOTTOM_LEFT,
                OverlayPosition.BOTTOM_RIGHT
            ).forEach { pos ->
                posGroup.addView(Chip(context).apply {
                    text = pos.label
                    isCheckable = true
                    isChecked = curPip.position == pos
                    setOnClickListener {
                        curPip = curPip.copy(position = pos, enabled = true)
                        callbacks.onUpdatePipConfig(curPip)
                    }
                })
            }
            pipCard.addView(posGroup)

            pipCard.addView(sliderRow(
                context,
                "Ukuran Kotak PiP",
                curPip.scalePercent.toFloat(),
                18f,
                44f,
                2f
            ) { v ->
                curPip = curPip.copy(scalePercent = v.toInt(), enabled = true)
                callbacks.onUpdatePipConfig(curPip)
            })
        }
        root.addView(pipCard)

        // 3. USB Webcam Device & Hardware Input Resolution Picker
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
                callbacks.onRefreshUsbDevices()
                dialog.dismiss()
            }
        })
        usbCard.addView(statusRow)

        if (uvcState.connectedDevices.isNotEmpty()) {
            usbCard.addView(TextView(context).apply {
                text = "Perangkat USB Terdeteksi (${uvcState.connectedDevices.size}):"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, context.dp(8), 0, context.dp(4))
            })
            val devGroup = ChipGroup(context).apply { isSingleSelection = true }
            uvcState.connectedDevices.forEach { dev ->
                val name = dev.productName ?: "USB Cam (${dev.vendorId}:${dev.productId})"
                devGroup.addView(Chip(context).apply {
                    text = name
                    isCheckable = true
                    isChecked = uvcState.activeDevice?.deviceId == dev.deviceId
                    setOnClickListener {
                        callbacks.onSelectUsbDevice(dev)
                        dialog.dismiss()
                    }
                })
            }
            usbCard.addView(devGroup)
        }

        usbCard.addView(TextView(context).apply {
            text = if (uvcState.supportedResolutions.isNotEmpty()) {
                "Pilih Resolusi Input Hardware Webcam (${uvcState.supportedResolutions.size} mode):"
            } else {
                "Hubungkan USB Webcam via kabel OTG untuk menampilkan semua resolusi input (MJPEG / YUYV) dari sensor webcam."
            }
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, context.dp(10), 0, context.dp(6))
        })

        if (uvcState.supportedResolutions.isNotEmpty()) {
            uvcState.supportedResolutions.forEach { opt ->
                val isSelected = uvcState.activeResolution?.key() == opt.key()
                val item = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val padH = context.dp(12)
                    val padV = context.dp(10)
                    setPadding(padH, padV, padH, padV)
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
                        callbacks.onSelectUvcResolution(opt)
                        dialog.dismiss()
                    }
                }

                item.addView(TextView(context).apply {
                    text = opt.qualityTag
                    textSize = 10f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, R.color.black))
                    background = GradientDrawable().apply {
                        cornerRadius = context.dp(6).toFloat()
                        setColor(
                            if (opt.qualityTag == "FHD" || opt.qualityTag == "4K")
                                ContextCompat.getColor(context, R.color.accent_usb)
                            else ContextCompat.getColor(context, R.color.text_secondary)
                        )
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

        // 4. UVC Hardware Image Controls
        val ctrl = uvcState.hardwareControls
        val hasAnyUvcControl = uvcState.isCameraOpen && (
            ctrl.brightnessSupported || ctrl.contrastSupported || ctrl.saturationSupported ||
                ctrl.sharpnessSupported || ctrl.zoomSupported || ctrl.autoFocusSupported ||
                ctrl.focusSupported || ctrl.autoWhiteBalanceSupported || ctrl.whiteBalanceSupported
            )
        if (hasAnyUvcControl) {
            root.addView(sectionHeader(context, "Kontrol Hardware Sensor USB Webcam"))
            val ctrlCard = cardBox(context)
            if (ctrl.brightnessSupported) {
                ctrlCard.addView(sliderRow(context, "Brightness", ctrl.brightness.toFloat(), 0f, 100f) {
                    uvcSource.updateBrightness(it.toInt())
                })
            }
            if (ctrl.contrastSupported) {
                ctrlCard.addView(sliderRow(context, "Contrast", ctrl.contrast.toFloat(), 0f, 100f) {
                    uvcSource.updateContrast(it.toInt())
                })
            }
            if (ctrl.saturationSupported) {
                ctrlCard.addView(sliderRow(context, "Saturation", ctrl.saturation.toFloat(), 0f, 100f) {
                    uvcSource.updateSaturation(it.toInt())
                })
            }
            if (ctrl.sharpnessSupported) {
                ctrlCard.addView(sliderRow(context, "Sharpness", ctrl.sharpness.toFloat(), 0f, 100f) {
                    uvcSource.updateSharpness(it.toInt())
                })
            }
            if (ctrl.zoomSupported) {
                ctrlCard.addView(sliderRow(context, "Optical / Digital Zoom", ctrl.zoom.toFloat(), 0f, 100f) {
                    uvcSource.updateZoom(it.toInt())
                })
            }
            if (ctrl.autoFocusSupported) {
                ctrlCard.addView(switchRow(context, "Auto Focus", ctrl.autoFocus) {
                    uvcSource.updateAutoFocus(it)
                })
            }
            if (ctrl.focusSupported) {
                ctrlCard.addView(sliderRow(context, "Manual Focus", ctrl.focus.toFloat(), 0f, 100f) {
                    uvcSource.updateFocus(it.toInt())
                })
            }
            if (ctrl.autoWhiteBalanceSupported) {
                ctrlCard.addView(switchRow(context, "Auto White Balance", ctrl.autoWhiteBalance) {
                    uvcSource.updateAutoWhiteBalance(it)
                })
            }
            if (ctrl.whiteBalanceSupported) {
                ctrlCard.addView(sliderRow(context, "White Balance", ctrl.whiteBalance.toFloat(), 0f, 100f) {
                    uvcSource.updateWhiteBalance(it.toInt())
                })
            }
            ctrlCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Reset Default Webcam"
                setOnClickListener {
                    uvcSource.resetHardwareControls()
                    dialog.dismiss()
                }
            })
            root.addView(ctrlCard)
        }

        // 5. Orientation, Mirror/Flip & Flashlight
        root.addView(sectionHeader(context, "Orientasi & Transformasi Video"))
        val transformCard = cardBox(context)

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
                    callbacks.onChangeOrientation(orient)
                    dialog.dismiss()
                }
            })
        }
        transformCard.addView(orientGroup)

        transformCard.addView(TextView(context).apply {
            text = "Koreksi Rotasi Kamera (jika gambar miring / terbalik):"
            textSize = 11f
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
                setOnClickListener {
                    callbacks.onChangeManualRotation(deg)
                }
            })
        }
        transformCard.addView(rotGroup)

        var mirrorH = videoConfig.mirrorHorizontal
        var mirrorV = videoConfig.mirrorVertical
        transformCard.addView(switchRow(context, "Flip Horizontal (Mirror)", mirrorH) {
            mirrorH = it
            callbacks.onChangeMirror(mirrorH, mirrorV)
        })
        transformCard.addView(switchRow(context, "Flip Vertikal (Terbalik)", mirrorV) {
            mirrorV = it
            callbacks.onChangeMirror(mirrorH, mirrorV)
        })
        if (currentSource == CameraSourceType.PHONE_BACK) {
            transformCard.addView(switchRow(context, "Lampu Flash / Senter HP", isFlashlightOn) {
                callbacks.onToggleFlashlight(it)
            })
        }
        root.addView(transformCard)

        dialog.setContentView(scroll)
        dialog.show()
        return dialog
    }
}
