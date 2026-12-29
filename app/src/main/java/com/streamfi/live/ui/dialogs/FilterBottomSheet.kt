package com.streamfi.live.ui.dialogs

import android.content.Context
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.streamfi.live.model.VideoFilterPreset
import com.streamfi.live.ui.dialogs.DialogUiHelper.cardBox
import com.streamfi.live.ui.dialogs.DialogUiHelper.createSheetContainer
import com.streamfi.live.ui.dialogs.DialogUiHelper.sectionHeader

object FilterBottomSheet {

    fun show(
        context: Context,
        currentPreset: VideoFilterPreset,
        onSelectPreset: (VideoFilterPreset) -> Unit
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val (scroll, root) = createSheetContainer(
            context,
            "Filter & Efek Real-Time (OpenGL)",
            "Berlaku langsung untuk preview, live streaming, dan rekaman MP4"
        )

        root.addView(sectionHeader(context, "Pilih Filter Warna / Beauty"))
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
                setOnClickListener {
                    onSelectPreset(preset)
                    dialog.dismiss()
                }
            })
        }
        card.addView(group)
        root.addView(card)

        dialog.setContentView(scroll)
        dialog.show()
        return dialog
    }
}
