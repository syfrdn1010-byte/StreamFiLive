package com.streamfi.live.ui.dialogs

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import com.streamfi.live.R
import com.streamfi.live.model.ConnectionState
import com.streamfi.live.model.PlatformType
import com.streamfi.live.model.StreamDestination
import com.streamfi.live.ui.dialogs.DialogUiHelper.cardBox
import com.streamfi.live.ui.dialogs.DialogUiHelper.createSheetContainer
import com.streamfi.live.ui.dialogs.DialogUiHelper.dp
import com.streamfi.live.ui.dialogs.DialogUiHelper.sectionHeader

object DestinationsBottomSheet {

    interface Callbacks {
        fun onToggleDestination(id: String, enabled: Boolean)
        fun onSaveDestination(destination: StreamDestination)
        fun onDeleteDestination(id: String)
        fun onOpenOAuthLogin()
    }

    fun show(
        context: Context,
        destinations: List<StreamDestination>,
        youtubeAccountName: String = "",
        facebookAccountName: String = "",
        callbacks: Callbacks
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val (scroll, root) = createSheetContainer(
            context,
            "Platform Live Streaming (Multistream)",
            "Aktifkan 1 atau lebih tujuan sekaligus: YouTube, Facebook, TikTok, Custom RTMP & SRT"
        )

        // OAuth Quick Connect Banner (YouTube & Facebook)
        val oauthCard = cardBox(context)
        val connectedSummary = buildList {
            if (youtubeAccountName.isNotBlank()) add("YT: $youtubeAccountName")
            if (facebookAccountName.isNotBlank()) add("FB: $facebookAccountName")
        }.joinToString(" • ").ifBlank { "Belum login OAuth (opsional — atau isi Stream Key manual di bawah)" }

        oauthCard.addView(TextView(context).apply {
            text = "Login OAuth YouTube / Facebook"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        oauthCard.addView(TextView(context).apply {
            text = connectedSummary
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
            setPadding(0, context.dp(2), 0, context.dp(8))
        })
        oauthCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Hubungkan Akun YouTube / Facebook (OAuth)"
            setOnClickListener {
                dialog.dismiss()
                callbacks.onOpenOAuthLogin()
            }
        })
        root.addView(oauthCard)

        root.addView(sectionHeader(context, "Daftar Tujuan Siaran (${destinations.size})"))

        destinations.forEach { dest ->
            val card = cardBox(context)

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            // Platform Badge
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

            val keyStatus = when {
                dest.state == ConnectionState.LIVE -> "● LIVE (${dest.bitrateBps / 1000} kbps)"
                dest.state == ConnectionState.CONNECTING -> "Menghubungkan..."
                dest.state == ConnectionState.RECONNECTING -> "Menyambung ulang (#${dest.reconnectAttempt})..."
                dest.state == ConnectionState.ERROR -> "Error: ${dest.lastError ?: "Gagal"}"
                dest.streamKey.isBlank() && !dest.platform.isSrt -> "Belum diisi Stream Key — tap Edit"
                else -> dest.serverUrl
            }
            infoCol.addView(TextView(context).apply {
                text = keyStatus
                textSize = 11f
                maxLines = 2
                setTextColor(
                    when (dest.state) {
                        ConnectionState.LIVE -> ContextCompat.getColor(context, R.color.accent_success)
                        ConnectionState.ERROR -> ContextCompat.getColor(context, R.color.accent_live)
                        ConnectionState.CONNECTING, ConnectionState.RECONNECTING ->
                            ContextCompat.getColor(context, R.color.accent_warning)
                        else -> ContextCompat.getColor(context, R.color.text_secondary)
                    }
                )
            })
            topRow.addView(infoCol)

            val sw = SwitchMaterial(context).apply {
                isChecked = dest.enabled
                setOnCheckedChangeListener { _, checked ->
                    callbacks.onToggleDestination(dest.id, checked)
                }
            }
            topRow.addView(sw)
            card.addView(topRow)

            // Action row (Edit / Hapus)
            val actionRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, context.dp(8), 0, 0)
            }
            actionRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Edit URL / Key"
                textSize = 11f
                setOnClickListener {
                    dialog.dismiss()
                    showEditDialog(context, dest, callbacks)
                }
            })
            actionRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Hapus"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                setOnClickListener {
                    callbacks.onDeleteDestination(dest.id)
                    dialog.dismiss()
                }
            })
            card.addView(actionRow)
            root.addView(card)
        }

        // Add New Destination Button
        root.addView(MaterialButton(context).apply {
            text = "+ Tambah Tujuan (YouTube / Facebook / TikTok / RTMP / SRT)"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(6) }
            setOnClickListener {
                dialog.dismiss()
                showEditDialog(context, null, callbacks)
            }
        })

        // Tip box for TikTok & Multistream
        val tipCard = cardBox(context).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = context.dp(10)
        }
        tipCard.addView(TextView(context).apply {
            text = "Tips Multistream:\n" +
                "• YouTube & Facebook biasanya menggunakan orientasi Landscape 16:9.\n" +
                "• TikTok menggunakan Server URL + Stream Key RTMP dari akun Live Studio (Portrait 9:16 direkomendasikan).\n" +
                "• Mengaktifkan 2–3 platform sekaligus membutuhkan bandwidth upload lebih besar (misal 3.5 Mbps × jumlah platform)."
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        })
        root.addView(tipCard)

        dialog.setContentView(scroll)
        dialog.show()
        return dialog
    }

    private fun showEditDialog(
        context: Context,
        existing: StreamDestination?,
        callbacks: Callbacks
    ) {
        var selectedPlatform = existing?.platform ?: PlatformType.YOUTUBE

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(20)
            setPadding(pad, context.dp(12), pad, context.dp(8))
        }

        val etName = EditText(context).apply {
            hint = "Nama Profil (mis. YouTube Utama)"
            setText(existing?.name ?: selectedPlatform.displayName)
        }
        val etUrl = EditText(context).apply {
            hint = "RTMP / RTMPS / SRT Server URL"
            setText(existing?.serverUrl ?: selectedPlatform.defaultServerUrl)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val etKey = EditText(context).apply {
            hint = "Stream Key (kosongkan jika sudah masuk di URL)"
            setText(existing?.streamKey ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        val tvHelp = TextView(context).apply {
            text = selectedPlatform.helpHint
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
            setPadding(0, context.dp(6), 0, context.dp(8))
        }

        val platformChips = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        PlatformType.entries.forEach { p ->
            platformChips.addView(Chip(context).apply {
                text = p.shortCode
                isCheckable = true
                isChecked = p == selectedPlatform
                setOnClickListener {
                    selectedPlatform = p
                    if (existing == null) {
                        etName.setText(p.displayName)
                    }
                    etUrl.setText(p.defaultServerUrl)
                    tvHelp.text = p.helpHint
                }
            })
        }

        container.addView(platformChips)
        container.addView(tvHelp)
        container.addView(etName)
        container.addView(etUrl)
        container.addView(etKey)

        MaterialAlertDialogBuilder(context)
            .setTitle(if (existing == null) "Tambah Platform Live" else "Edit ${existing.name}")
            .setView(container)
            .setPositiveButton("Simpan") { _, _ ->
                val name = etName.text.toString().trim().ifEmpty { selectedPlatform.displayName }
                val url = etUrl.text.toString().trim()
                val key = etKey.text.toString().trim()
                val updated = existing?.copy(
                    name = name,
                    platform = selectedPlatform,
                    serverUrl = url,
                    streamKey = key,
                    enabled = if (key.isNotEmpty() || selectedPlatform.isSrt) true else existing.enabled
                ) ?: StreamDestination(
                    name = name,
                    platform = selectedPlatform,
                    serverUrl = url,
                    streamKey = key,
                    enabled = true
                )
                callbacks.onSaveDestination(updated)
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
