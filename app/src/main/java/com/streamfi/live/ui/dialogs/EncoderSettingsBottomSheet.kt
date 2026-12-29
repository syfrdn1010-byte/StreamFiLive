package com.streamfi.live.ui.dialogs

import android.content.Context
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.streamfi.live.R
import com.streamfi.live.model.OutputResolutionPreset
import com.streamfi.live.model.StreamVideoCodec
import com.streamfi.live.model.VideoEncoderConfig
import com.streamfi.live.ui.dialogs.DialogUiHelper.cardBox
import com.streamfi.live.ui.dialogs.DialogUiHelper.createSheetContainer
import com.streamfi.live.ui.dialogs.DialogUiHelper.dp
import com.streamfi.live.ui.dialogs.DialogUiHelper.sectionHeader
import com.streamfi.live.ui.dialogs.DialogUiHelper.sliderRow
import com.streamfi.live.ui.dialogs.DialogUiHelper.switchRow

object EncoderSettingsBottomSheet {

    interface Callbacks {
        fun onUpdateVideoConfig(config: VideoEncoderConfig, requiresPrepare: Boolean)
        fun onBitrateChangedLive(bitrateKbps: Int)
    }

    fun show(
        context: Context,
        initialConfig: VideoEncoderConfig,
        isStreaming: Boolean,
        callbacks: Callbacks
    ): BottomSheetDialog {
        var cfg = initialConfig
        val dialog = BottomSheetDialog(context)
        val (scroll, root) = createSheetContainer(
            context,
            "Pengaturan Video Encoder",
            "Atur resolusi output siaran, FPS, bitrate (bisa diubah saat LIVE!), & codec"
        )

        // 1. Live Bitrate Slider (Works ON-THE-FLY even during live!)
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
                if (kbps >= 1000) String.format("%.2f Mbps (%d kbps)", kbps / 1000f, kbps)
                else "$kbps kbps"
            }
        ) { v ->
            val kbps = v.toInt()
            cfg = cfg.copy(bitrateKbps = kbps)
            callbacks.onBitrateChangedLive(kbps)
            callbacks.onUpdateVideoConfig(cfg, false)
        })
        root.addView(brCard)

        // 2. Output Resolution & FPS
        root.addView(sectionHeader(context, "Resolusi Output & Frame Rate"))
        val resCard = cardBox(context)
        if (isStreaming) {
            resCard.addView(TextView(context).apply {
                text = "Hentikan live terlebih dahulu untuk mengganti resolusi output, FPS, atau codec."
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_warning))
                setPadding(0, 0, 0, context.dp(6))
            })
        }

        val resGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        OutputResolutionPreset.entries.forEach { preset ->
            val w = preset.widthFor(cfg.orientation)
            val h = preset.heightFor(cfg.orientation)
            resGroup.addView(Chip(context).apply {
                text = "${preset.label} (${w}x${h})"
                isCheckable = true
                isChecked = cfg.resolutionPreset == preset
                isEnabled = !isStreaming
                setOnClickListener {
                    cfg = cfg.copy(
                        resolutionPreset = preset,
                        bitrateKbps = preset.defaultBitrateKbps
                    )
                    callbacks.onUpdateVideoConfig(cfg, true)
                    dialog.dismiss()
                }
            })
        }
        resCard.addView(resGroup)

        resCard.addView(TextView(context).apply {
            text = "Frame Rate (FPS)"
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, context.dp(8), 0, 0)
        })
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
                    callbacks.onUpdateVideoConfig(cfg, true)
                }
            })
        }
        resCard.addView(fpsGroup)
        root.addView(resCard)

        // 3. Video Codec & Keyframe & Auto-Reconnect
        root.addView(sectionHeader(context, "Codec & Stabilitas Jaringan"))
        val advCard = cardBox(context)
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
                    callbacks.onUpdateVideoConfig(cfg, true)
                }
            })
        }
        advCard.addView(codecGroup)

        advCard.addView(TextView(context).apply {
            text = "Keyframe Interval (GOP)"
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, context.dp(8), 0, 0)
        })
        val gopGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        listOf(1, 2, 3, 4).forEach { sec ->
            gopGroup.addView(Chip(context).apply {
                text = "${sec}s"
                isCheckable = true
                isChecked = cfg.iFrameInterval == sec
                isEnabled = !isStreaming
                setOnClickListener {
                    cfg = cfg.copy(iFrameInterval = sec)
                    callbacks.onUpdateVideoConfig(cfg, true)
                }
            })
        }
        advCard.addView(gopGroup)

        advCard.addView(switchRow(
            context,
            "Auto-Reconnect Otomatis",
            cfg.autoReconnect,
            "Menyambung ulang platform yang putus saat koneksi internet tidak stabil"
        ) { checked ->
            cfg = cfg.copy(autoReconnect = checked)
            callbacks.onUpdateVideoConfig(cfg, false)
        })
        root.addView(advCard)

        dialog.setContentView(scroll)
        dialog.show()
        return dialog
    }
}
