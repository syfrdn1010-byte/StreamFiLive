package com.streamfi.live.ui.dialogs

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.streamfi.live.R
import com.streamfi.live.auth.LiveOAuthManager
import com.streamfi.live.ui.dialogs.DialogUiHelper.dp

/**
 * Clean in-app WebView dialog used as fallback for Facebook Login when the native Facebook app
 * is not installed or when the user chooses Web login. Uses Meta's official
 * https://www.facebook.com/connect/login_success.html redirect URI so it never fails with
 * "Invalid redirect URI".
 */
object FacebookWebLoginDialog {

    @SuppressLint("SetJavaScriptEnabled")
    fun show(
        context: Context,
        authUrl: String,
        onRedirectSuccessUrl: (String) -> Unit
    ): Dialog {
        val dialog = Dialog(context, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.studio_bg))
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.studio_surface))
            setPadding(context.dp(14), context.dp(36), context.dp(14), context.dp(10))
        }
        header.addView(TextView(context).apply {
            text = "Login Facebook Live"
            textSize = 15f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "Tutup"
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(header)

        var handled = false
        val webView = WebView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                private fun checkUrl(url: String?): Boolean {
                    if (handled || url.isNullOrBlank()) return false
                    if (url.startsWith(LiveOAuthManager.REDIRECT_FACEBOOK_SUCCESS)) {
                        handled = true
                        dialog.dismiss()
                        onRedirectSuccessUrl(url)
                        return true
                    }
                    return false
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return checkUrl(request?.url?.toString())
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    checkUrl(url)
                }
            }
            loadUrl(authUrl)
        }
        root.addView(webView)

        dialog.setContentView(root)
        dialog.show()
        return dialog
    }
}
