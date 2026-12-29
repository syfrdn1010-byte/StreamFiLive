package com.streamfi.live.ui.dialogs

import android.content.Context
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.streamfi.live.R
import com.streamfi.live.model.*
import com.streamfi.live.ui.dialogs.DialogUiHelper.cardBox
import com.streamfi.live.ui.dialogs.DialogUiHelper.createSheetContainer
import com.streamfi.live.ui.dialogs.DialogUiHelper.dp
import com.streamfi.live.ui.dialogs.DialogUiHelper.sectionHeader
import com.streamfi.live.ui.dialogs.DialogUiHelper.sliderRow
import com.streamfi.live.ui.dialogs.DialogUiHelper.switchRow

object OverlayBottomSheet {

    interface Callbacks {
        fun onUpdateOverlayState(newState: OverlayState)
        fun onPickLogoFromGallery()
        fun onResetScoreboardTimer()
    }

    fun show(
        context: Context,
        initialState: OverlayState,
        callbacks: Callbacks
    ): BottomSheetDialog {
        var state = initialState
        val dialog = BottomSheetDialog(context)
        val (scroll, root) = createSheetContainer(
            context,
            "Overlay & Scoreboard Live",
            "Tambahkan Lower-Third Teks, Watermark Logo, Papan Skor Olahraga, & Jam secara real-time"
        )

        // 1. Lower-Third Text Banner
        root.addView(sectionHeader(context, "Lower-Third / Banner Teks"))
        val textCard = cardBox(context)
        val etTitle = EditText(context).apply {
            hint = "Judul Utama (mis. LIVE MINI SOCCER)"
            setText(state.textOverlay.title)
        }
        val etSub = EditText(context).apply {
            hint = "Subjudul / Info (mis. Final Cup 2026)"
            setText(state.textOverlay.subtitle)
        }
        textCard.addView(switchRow(context, "Aktifkan Banner Teks", state.textOverlay.enabled) { checked ->
            state = state.copy(
                textOverlay = state.textOverlay.copy(
                    enabled = checked,
                    title = etTitle.text.toString(),
                    subtitle = etSub.text.toString()
                )
            )
            callbacks.onUpdateOverlayState(state)
        })
        textCard.addView(etTitle)
        textCard.addView(etSub)
        textCard.addView(positionChips(context, state.textOverlay.position) { pos ->
            state = state.copy(
                textOverlay = state.textOverlay.copy(
                    position = pos,
                    title = etTitle.text.toString(),
                    subtitle = etSub.text.toString()
                )
            )
            callbacks.onUpdateOverlayState(state)
        })
        textCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Terapkan Teks Banner"
            setOnClickListener {
                state = state.copy(
                    textOverlay = state.textOverlay.copy(
                        enabled = true,
                        title = etTitle.text.toString(),
                        subtitle = etSub.text.toString()
                    )
                )
                callbacks.onUpdateOverlayState(state)
            }
        })
        root.addView(textCard)

        // 2. Live Broadcast Scoreboard (CameraFi Live iconic feature!)
        root.addView(sectionHeader(context, "Papan Skor Live (Scoreboard)"))
        val sbCard = cardBox(context)
        val etMatch = EditText(context).apply {
            hint = "Babak / Label (mis. BABAK 1)"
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
        sbCard.addView(switchRow(
            context,
            "Tampilkan Scoreboard di Live",
            state.scoreboard.enabled,
            "Menampilkan bar kontrol cepat +1/-1 & timer di layar utama"
        ) { checked ->
            state = state.copy(
                scoreboard = state.scoreboard.copy(
                    enabled = checked,
                    matchTitle = etMatch.text.toString(),
                    teamAName = etTeamA.text.toString(),
                    teamBName = etTeamB.text.toString()
                )
            )
            callbacks.onUpdateOverlayState(state)
        })
        sbCard.addView(etMatch)
        sbCard.addView(etTeamA)
        sbCard.addView(etTeamB)
        sbCard.addView(positionChips(context, state.scoreboard.position) { pos ->
            state = state.copy(scoreboard = state.scoreboard.copy(position = pos))
            callbacks.onUpdateOverlayState(state)
        })

        val sbActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(6), 0, 0)
        }
        sbActions.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Update Nama"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                state = state.copy(
                    scoreboard = state.scoreboard.copy(
                        enabled = true,
                        matchTitle = etMatch.text.toString(),
                        teamAName = etTeamA.text.toString(),
                        teamBName = etTeamB.text.toString()
                    )
                )
                callbacks.onUpdateOverlayState(state)
            }
        })
        sbActions.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "Reset Skor & Timer"
            setTextColor(ContextCompat.getColor(context, R.color.accent_warning))
            setOnClickListener {
                state = state.copy(
                    scoreboard = state.scoreboard.copy(
                        teamAScore = 0,
                        teamBScore = 0,
                        timerSeconds = 0,
                        timerRunning = false
                    )
                )
                callbacks.onResetScoreboardTimer()
                callbacks.onUpdateOverlayState(state)
            }
        })
        sbCard.addView(sbActions)
        root.addView(sbCard)

        // 3. Logo / Watermark Image Overlay
        root.addView(sectionHeader(context, "Logo / Watermark Gambar"))
        val logoCard = cardBox(context)
        logoCard.addView(switchRow(
            context,
            "Aktifkan Logo Watermark",
            state.logoOverlay.enabled,
            if (state.logoOverlay.imageUri != null) "Menggunakan logo galeri" else "Default badge StreamFi (pilih PNG dari galeri)"
        ) { checked ->
            state = state.copy(logoOverlay = state.logoOverlay.copy(enabled = checked))
            callbacks.onUpdateOverlayState(state)
        })
        logoCard.addView(sliderRow(
            context,
            "Ukuran Logo",
            state.logoOverlay.scalePercent.toFloat(),
            8f,
            36f,
            2f
        ) { v ->
            state = state.copy(logoOverlay = state.logoOverlay.copy(scalePercent = v.toInt()))
            callbacks.onUpdateOverlayState(state)
        })
        logoCard.addView(positionChips(context, state.logoOverlay.position) { pos ->
            state = state.copy(logoOverlay = state.logoOverlay.copy(position = pos))
            callbacks.onUpdateOverlayState(state)
        })
        logoCard.addView(MaterialButton(context).apply {
            text = "Pilih Gambar Logo / PNG dari Galeri"
            setOnClickListener {
                dialog.dismiss()
                callbacks.onPickLogoFromGallery()
            }
        })
        root.addView(logoCard)

        // 4. Live Clock Overlay
        root.addView(sectionHeader(context, "Jam Digital Live"))
        val clockCard = cardBox(context)
        clockCard.addView(switchRow(context, "Tampilkan Jam Real-Time (HH:mm:ss)", state.clockOverlay.enabled) { checked ->
            state = state.copy(clockOverlay = state.clockOverlay.copy(enabled = checked))
            callbacks.onUpdateOverlayState(state)
        })
        root.addView(clockCard)

        dialog.setContentView(scroll)
        dialog.show()
        return dialog
    }

    private fun positionChips(
        context: Context,
        selected: OverlayPosition,
        onSelect: (OverlayPosition) -> Unit
    ): LinearLayout {
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dp(6), 0, context.dp(4))
        }
        wrapper.addView(TextView(context).apply {
            text = "Posisi:"
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        })
        val group = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        OverlayPosition.entries.forEach { pos ->
            group.addView(Chip(context).apply {
                text = pos.label
                isCheckable = true
                isChecked = pos == selected
                setOnClickListener { onSelect(pos) }
            })
        }
        wrapper.addView(group)
        return wrapper
    }
}
