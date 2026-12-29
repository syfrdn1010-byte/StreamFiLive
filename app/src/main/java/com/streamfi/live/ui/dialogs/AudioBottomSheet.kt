package com.streamfi.live.ui.dialogs

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.streamfi.live.R
import com.streamfi.live.model.AudioEncoderConfig
import com.streamfi.live.model.AudioInputMode
import com.streamfi.live.ui.dialogs.DialogUiHelper.cardBox
import com.streamfi.live.ui.dialogs.DialogUiHelper.createSheetContainer
import com.streamfi.live.ui.dialogs.DialogUiHelper.dp
import com.streamfi.live.ui.dialogs.DialogUiHelper.sectionHeader
import com.streamfi.live.ui.dialogs.DialogUiHelper.sliderRow
import com.streamfi.live.ui.dialogs.DialogUiHelper.switchRow

object AudioBottomSheet {

    interface Callbacks {
        fun onUpdateAudioConfig(config: AudioEncoderConfig, requiresRestart: Boolean)
        fun onSelectAudioDevice(device: AudioDeviceInfo?, label: String)
        fun onSelectAudioInputMode(mode: AudioInputMode)
        fun onGainChanged(gainPercent: Int)
    }

    fun show(
        context: Context,
        initialConfig: AudioEncoderConfig,
        isStreaming: Boolean,
        hasMediaProjection: Boolean,
        callbacks: Callbacks
    ): BottomSheetDialog {
        var cfg = initialConfig
        val dialog = BottomSheetDialog(context)
        val (scroll, root) = createSheetContainer(
            context,
            "Audio Mixer, Input Mic & Stereo L/R",
            "Pilih perangkat mikrofon (USB Webcam / Internal / Headset / BT), mode audio game, & gain"
        )

        // 1. Audio Capture Mode (Mic Only / Mic + Game Audio / Game Audio Only)
        root.addView(sectionHeader(context, "Mode Sumber Audio"))
        val modeCard = cardBox(context)
        val modeGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        AudioInputMode.entries.forEach { mode ->
            val supported = mode == AudioInputMode.MICROPHONE ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMediaProjection)
            modeGroup.addView(Chip(context).apply {
                text = mode.label
                isCheckable = true
                isChecked = cfg.inputMode == mode
                isEnabled = supported
                setOnClickListener {
                    cfg = cfg.copy(inputMode = mode)
                    callbacks.onSelectAudioInputMode(mode)
                    callbacks.onUpdateAudioConfig(cfg, false)
                }
            })
        }
        modeCard.addView(modeGroup)
        if (!hasMediaProjection) {
            modeCard.addView(TextView(context).apply {
                text = "Aktifkan Screen Capture (Live Game) pada menu USB/PiP untuk mengaktifkan Audio Internal Game & Mix."
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, context.dp(4), 0, 0)
            })
        }
        root.addView(modeCard)

        // 2. Physical Microphone Device Selector
        root.addView(sectionHeader(context, "Pilihan Perangkat Input Mic"))
        val devCard = cardBox(context)
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val inputDevices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter {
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
            text = "Otomatis (Default Sistem)"
            isCheckable = true
            isChecked = cfg.preferredDeviceId == -1
            setOnClickListener {
                cfg = cfg.copy(preferredDeviceId = -1, preferredDeviceName = "Auto (Sistem)")
                callbacks.onSelectAudioDevice(null, "Auto (Sistem)")
                callbacks.onUpdateAudioConfig(cfg, false)
            }
        })
        inputDevices.forEach { dev ->
            val channels = dev.channelCounts.maxOrNull()?.let { if (it >= 2) " Stereo" else " Mono" } ?: ""
            val label = when (dev.type) {
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET ->
                    "USB Mic: ${dev.productName}$channels"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth: ${dev.productName}"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headset Kabel$channels"
                else -> "Mic Internal HP (${dev.address.ifBlank { "Utama" }})$channels"
            }
            devGroup.addView(Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = cfg.preferredDeviceId == dev.id
                setOnClickListener {
                    cfg = cfg.copy(preferredDeviceId = dev.id, preferredDeviceName = label)
                    callbacks.onSelectAudioDevice(dev, label)
                    callbacks.onUpdateAudioConfig(cfg, false)
                }
            })
        }
        devCard.addView(devGroup)
        root.addView(devCard)

        // 3. Real-time Gain Boost
        root.addView(sectionHeader(context, "Volume & Gain Real-Time"))
        val gainCard = cardBox(context)
        gainCard.addView(sliderRow(
            context,
            "Mic Gain Boost",
            cfg.gainPercent.toFloat(),
            0f,
            200f,
            5f,
            { "${it.toInt()}%" }
        ) { v ->
            cfg = cfg.copy(gainPercent = v.toInt())
            callbacks.onGainChanged(v.toInt())
            callbacks.onUpdateAudioConfig(cfg, false)
        })
        root.addView(gainCard)

        // 4. Encoder Quality & Stereo / DSP
        root.addView(sectionHeader(context, "Kualitas Audio AAC & DSP"))
        val encCard = cardBox(context)
        if (isStreaming) {
            encCard.addView(TextView(context).apply {
                text = "Pengaturan bitrate/sample rate diterapkan pada siaran berikutnya."
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_warning))
                setPadding(0, 0, 0, context.dp(6))
            })
        }

        encCard.addView(TextView(context).apply {
            text = "Audio Bitrate (AAC)"
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        })
        val brGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        listOf(64, 96, 128, 192, 256).forEach { kbps ->
            brGroup.addView(Chip(context).apply {
                text = "$kbps kbps"
                isCheckable = true
                isChecked = cfg.bitrateKbps == kbps
                isEnabled = !isStreaming
                setOnClickListener {
                    cfg = cfg.copy(bitrateKbps = kbps)
                    callbacks.onUpdateAudioConfig(cfg, true)
                }
            })
        }
        encCard.addView(brGroup)

        encCard.addView(TextView(context).apply {
            text = "Sample Rate"
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, context.dp(6), 0, 0)
        })
        val srGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        listOf(44100, 48000).forEach { sr ->
            srGroup.addView(Chip(context).apply {
                text = "${sr / 1000.0} kHz"
                isCheckable = true
                isChecked = cfg.sampleRate == sr
                isEnabled = !isStreaming
                setOnClickListener {
                    cfg = cfg.copy(sampleRate = sr)
                    callbacks.onUpdateAudioConfig(cfg, true)
                }
            })
        }
        encCard.addView(srGroup)

        encCard.addView(switchRow(
            context,
            "Stereo L/R (2 Channel)",
            cfg.stereo,
            "Memisahkan kanal Kiri (L) & Kanan (R) pada indikator audio & stream"
        ) { checked ->
            cfg = cfg.copy(stereo = checked)
            callbacks.onUpdateAudioConfig(cfg, !isStreaming)
        })
        encCard.addView(switchRow(context, "Noise Suppressor (Peredam Bising)", cfg.noiseSuppressor) { checked ->
            cfg = cfg.copy(noiseSuppressor = checked)
            callbacks.onUpdateAudioConfig(cfg, !isStreaming)
        })
        encCard.addView(switchRow(context, "Echo Canceler (Anti Gema)", cfg.echoCanceler) { checked ->
            cfg = cfg.copy(echoCanceler = checked)
            callbacks.onUpdateAudioConfig(cfg, !isStreaming)
        })
        root.addView(encCard)

        dialog.setContentView(scroll)
        dialog.show()
        return dialog
    }
}
