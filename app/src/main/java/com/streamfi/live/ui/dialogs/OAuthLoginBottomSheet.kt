package com.streamfi.live.ui.dialogs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.streamfi.live.R
import com.streamfi.live.auth.LiveOAuthManager
import com.streamfi.live.model.OAuthProviderConfig
import com.streamfi.live.ui.dialogs.DialogUiHelper.cardBox
import com.streamfi.live.ui.dialogs.DialogUiHelper.createSheetContainer
import com.streamfi.live.ui.dialogs.DialogUiHelper.dp
import com.streamfi.live.ui.dialogs.DialogUiHelper.sectionHeader

object OAuthLoginBottomSheet {

    interface Callbacks {
        fun onStartYouTubeLogin(clientId: String)
        fun onCreateYouTubeLive(title: String, privacy: String)
        fun onLogoutYouTube()

        fun onStartFacebookLogin(appId: String)
        fun onCreateFacebookLive(title: String)
        fun onLogoutFacebook()
    }

    fun show(
        context: Context,
        youtubeAuth: OAuthProviderConfig,
        facebookAuth: OAuthProviderConfig,
        callbacks: Callbacks
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val (scroll, root) = createSheetContainer(
            context,
            "Login OAuth YouTube & Facebook",
            "Hubungkan akun untuk membuat judul siaran & mengambil Stream Key otomatis tanpa salin manual"
        )

        // 1. YouTube Live OAuth Card
        root.addView(sectionHeader(context, "YouTube Live (Google OAuth 2.0 + PKCE)"))
        val ytCard = cardBox(context)
        ytCard.addView(TextView(context).apply {
            text = if (youtubeAuth.isConnected) {
                "● Terhubung: ${youtubeAuth.accountName.ifBlank { "Akun YouTube" }}"
            } else {
                "Belum login. Masukkan Google OAuth Client ID (Android/Web) lalu klik Login."
            }
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (youtubeAuth.isConnected) R.color.accent_success else R.color.text_secondary
                )
            )
        })

        if (!youtubeAuth.isConnected) {
            val etYtClientId = EditText(context).apply {
                hint = "Google OAuth Client ID (*.apps.googleusercontent.com)"
                setText(youtubeAuth.clientId)
            }
            ytCard.addView(etYtClientId)
            ytCard.addView(TextView(context).apply {
                text = "Redirect URI: ${LiveOAuthManager.REDIRECT_YOUTUBE} (tap untuk salin)"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
                setPadding(0, context.dp(4), 0, context.dp(8))
                setOnClickListener {
                    copyToClipboard(context, LiveOAuthManager.REDIRECT_YOUTUBE)
                }
            })
            ytCard.addView(MaterialButton(context).apply {
                text = "Login dengan Google / YouTube"
                setBackgroundColor(ContextCompat.getColor(context, R.color.platform_youtube))
                setOnClickListener {
                    val cid = etYtClientId.text.toString().trim()
                    if (cid.isEmpty()) {
                        Toast.makeText(context, "Isi Google OAuth Client ID terlebih dahulu", Toast.LENGTH_SHORT).show()
                    } else {
                        dialog.dismiss()
                        callbacks.onStartYouTubeLogin(cid)
                    }
                }
            })
        } else {
            val etYtTitle = EditText(context).apply {
                hint = "Judul Live YouTube"
                setText("StreamFi Live USB HD")
            }
            ytCard.addView(etYtTitle)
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

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, context.dp(8), 0, 0)
            }
            btnRow.addView(MaterialButton(context).apply {
                text = "Buat Live & Ambil Stream Key"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    dialog.dismiss()
                    callbacks.onCreateYouTubeLive(etYtTitle.text.toString().trim(), privacy)
                }
            })
            btnRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Logout"
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                setOnClickListener {
                    dialog.dismiss()
                    callbacks.onLogoutYouTube()
                }
            })
            ytCard.addView(btnRow)
        }
        root.addView(ytCard)

        // 2. Facebook Live OAuth Card
        root.addView(sectionHeader(context, "Facebook Live (Meta Graph API v21.0)"))
        val fbCard = cardBox(context)
        fbCard.addView(TextView(context).apply {
            text = if (facebookAuth.isConnected) {
                "● Terhubung: ${facebookAuth.accountName.ifBlank { "Akun Facebook" }}"
            } else {
                "Belum login. Masukkan Meta / Facebook App ID lalu klik Login."
            }
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (facebookAuth.isConnected) R.color.accent_success else R.color.text_secondary
                )
            )
        })

        if (!facebookAuth.isConnected) {
            val etFbAppId = EditText(context).apply {
                hint = "Facebook App ID (dari developers.facebook.com)"
                setText(facebookAuth.clientId)
            }
            fbCard.addView(etFbAppId)
            fbCard.addView(TextView(context).apply {
                text = "Redirect URI: ${LiveOAuthManager.REDIRECT_FACEBOOK} (tap untuk salin)"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
                setPadding(0, context.dp(4), 0, context.dp(8))
                setOnClickListener {
                    copyToClipboard(context, LiveOAuthManager.REDIRECT_FACEBOOK)
                }
            })
            fbCard.addView(MaterialButton(context).apply {
                text = "Login dengan Facebook"
                setBackgroundColor(ContextCompat.getColor(context, R.color.platform_facebook))
                setOnClickListener {
                    val aid = etFbAppId.text.toString().trim()
                    if (aid.isEmpty()) {
                        Toast.makeText(context, "Isi Facebook App ID terlebih dahulu", Toast.LENGTH_SHORT).show()
                    } else {
                        dialog.dismiss()
                        callbacks.onStartFacebookLogin(aid)
                    }
                }
            })
        } else {
            val etFbTitle = EditText(context).apply {
                hint = "Judul Live Facebook"
                setText("StreamFi Live USB HD")
            }
            fbCard.addView(etFbTitle)

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, context.dp(8), 0, 0)
            }
            btnRow.addView(MaterialButton(context).apply {
                text = "Buat Live & Ambil RTMPS Key"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    dialog.dismiss()
                    callbacks.onCreateFacebookLive(etFbTitle.text.toString().trim())
                }
            })
            btnRow.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Logout"
                setTextColor(ContextCompat.getColor(context, R.color.accent_live))
                setOnClickListener {
                    dialog.dismiss()
                    callbacks.onLogoutFacebook()
                }
            })
            fbCard.addView(btnRow)
        }
        root.addView(fbCard)

        dialog.setContentView(scroll)
        dialog.show()
        return dialog
    }

    private fun copyToClipboard(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Redirect URI", text))
        Toast.makeText(context, "Disalin: $text", Toast.LENGTH_SHORT).show()
    }
}
