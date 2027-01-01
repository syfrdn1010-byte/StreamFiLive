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
        fun onStartYouTubeNativeLogin()
        fun onStartYouTubeBrowserLogin(clientId: String)
        fun onCreateYouTubeLive(title: String, privacy: String)
        fun onLogoutYouTube()

        fun onStartFacebookNativeLogin(appId: String)
        fun onStartFacebookWebLogin(appId: String)
        fun onOpenFacebookLiveProducer()
        fun onCreateFacebookLive(title: String)
        fun onLogoutFacebook()
    }

    fun show(
        context: Context,
        oauthManager: LiveOAuthManager,
        youtubeAuth: OAuthProviderConfig,
        facebookAuth: OAuthProviderConfig,
        callbacks: Callbacks
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val (scroll, root) = createSheetContainer(
            context,
            "Login OAuth YouTube & Facebook",
            "Hubungkan akun untuk membuat judul siaran & mengambil Stream Key otomatis"
        )

        val sha1 = oauthManager.getAndroidSha1Fingerprint()
        val fbKeyHash = oauthManager.getFacebookKeyHash()
        val hasFacebookApp = oauthManager.buildFacebookNativeLoginIntent(
            facebookAuth.clientId.ifBlank { "0" }
        ) != null

        // 1. YouTube Live OAuth Card (Native Android Google Account Picker — NO browser!)
        root.addView(sectionHeader(context, "YouTube Live (Google Account Picker Android)"))
        val ytCard = cardBox(context)
        ytCard.addView(TextView(context).apply {
            text = if (youtubeAuth.isConnected) {
                "● Terhubung: ${youtubeAuth.accountName.ifBlank { "Akun YouTube" }}"
            } else {
                "Langsung pilih akun Gmail di HP tanpa buka browser! Cukup pastikan Package Name & SHA-1 terdaftar di Google Cloud Console (Android OAuth Client)."
            }
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (youtubeAuth.isConnected) R.color.accent_success else R.color.text_secondary
                )
            )
        })

        if (!youtubeAuth.isConnected) {
            ytCard.addView(TextView(context).apply {
                text = "Package: com.streamfi.live\nSHA-1 (tap untuk salin): $sha1"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
                setPadding(0, context.dp(6), 0, context.dp(8))
                setOnClickListener {
                    copyToClipboard(context, "SHA-1", sha1)
                }
            })

            ytCard.addView(MaterialButton(context).apply {
                text = "Pilih Akun Google / YouTube (Pop-up HP)"
                setBackgroundColor(ContextCompat.getColor(context, R.color.platform_youtube))
                setOnClickListener {
                    dialog.dismiss()
                    callbacks.onStartYouTubeNativeLogin()
                }
            })

            val etYtClientId = EditText(context).apply {
                hint = "Opsional: Client ID jika pakai Browser OAuth"
                setText(youtubeAuth.clientId)
                textSize = 12f
            }
            ytCard.addView(etYtClientId)
            ytCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Alternatif: Login via Browser (PKCE)"
                textSize = 11f
                setOnClickListener {
                    val cid = etYtClientId.text.toString().trim()
                    if (cid.isEmpty()) {
                        Toast.makeText(context, "Isi Client ID dulu untuk mode Browser", Toast.LENGTH_SHORT).show()
                    } else {
                        dialog.dismiss()
                        callbacks.onStartYouTubeBrowserLogin(cid)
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

        // 2. Facebook Live OAuth Card (Native Facebook App SSO + In-App WebView + Direct Live Producer)
        root.addView(sectionHeader(context, "Facebook Live (Aplikasi Facebook / Cepat)"))
        val fbCard = cardBox(context)
        fbCard.addView(TextView(context).apply {
            text = if (facebookAuth.isConnected) {
                "● Terhubung: ${facebookAuth.accountName.ifBlank { "Akun Facebook" }}"
            } else if (hasFacebookApp) {
                "Aplikasi Facebook terdeteksi! Login langsung via Aplikasi Facebook (jika gagal, otomatis alihkan ke Web Facebook di dalam app)."
            } else {
                "Login menggunakan jendela aman Facebook di dalam aplikasi."
            }
            textSize = 12.5f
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
                hint = "Facebook App ID (contoh: 969943182751957)"
                setText(facebookAuth.clientId)
            }
            fbCard.addView(etFbAppId)

            fbCard.addView(TextView(context).apply {
                text = "Key Hash Permanen (tap salin): $fbKeyHash\n" +
                    "Package: com.streamfi.live • Class: com.streamfi.live.ui.MainActivity"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
                setPadding(0, context.dp(6), 0, context.dp(8))
                setOnClickListener {
                    copyToClipboard(context, "Facebook Key Hash", fbKeyHash)
                }
            })

            fbCard.addView(MaterialButton(context).apply {
                text = if (hasFacebookApp) "Login Cepat via Aplikasi Facebook" else "Login dengan Facebook"
                setBackgroundColor(ContextCompat.getColor(context, R.color.platform_facebook))
                setOnClickListener {
                    val aid = etFbAppId.text.toString().trim()
                    if (aid.isEmpty()) {
                        Toast.makeText(context, "Isi Facebook App ID terlebih dahulu", Toast.LENGTH_SHORT).show()
                    } else {
                        dialog.dismiss()
                        if (hasFacebookApp) {
                            callbacks.onStartFacebookNativeLogin(aid)
                        } else {
                            callbacks.onStartFacebookWebLogin(aid)
                        }
                    }
                }
            })

            if (hasFacebookApp) {
                fbCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "Login via Web Facebook (Tanpa Key Hash)"
                    textSize = 11f
                    setOnClickListener {
                        val aid = etFbAppId.text.toString().trim()
                        if (aid.isEmpty()) {
                            Toast.makeText(context, "Isi Facebook App ID terlebih dahulu", Toast.LENGTH_SHORT).show()
                        } else {
                            dialog.dismiss()
                            callbacks.onStartFacebookWebLogin(aid)
                        }
                    }
                })
            }

            fbCard.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Atau Buka Facebook Live Producer (Salin Stream Key)"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_usb))
                setOnClickListener {
                    dialog.dismiss()
                    callbacks.onOpenFacebookLiveProducer()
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

    private fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "$label disalin: $text", Toast.LENGTH_LONG).show()
    }
}
