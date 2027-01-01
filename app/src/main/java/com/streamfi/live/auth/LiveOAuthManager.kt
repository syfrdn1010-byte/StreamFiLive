package com.streamfi.live.auth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Log
import com.streamfi.live.model.OAuthProviderConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

data class CreatedLiveStreamResult(
    val serverUrl: String,
    val streamKey: String,
    val broadcastTitle: String,
    val watchUrl: String? = null
)

/**
 * Handles OAuth 2.0 login and Live Broadcast creation for:
 * - YouTube Live: Google OAuth 2.0 PKCE for Android Client ID (redirect: com.streamfi.live:/oauth2redirect)
 * - Facebook Live: Native Facebook App SSO (com.facebook.katana.ProxyAuth) with in-app WebView fallback
 *   using Meta's official https://www.facebook.com/connect/login_success.html redirect URI
 */
class LiveOAuthManager(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_OAUTH, Context.MODE_PRIVATE)

    /**
     * Computes this APK's SHA-1 certificate fingerprint (for Google Cloud Console Android OAuth Client ID).
     */
    fun getAndroidSha1Fingerprint(): String {
        val certBytes = getSigningCertificateBytes() ?: return "Tidak tersedia"
        val digest = MessageDigest.getInstance("SHA-1").digest(certBytes)
        return digest.joinToString(":") { b -> String.format(Locale.US, "%02X", b) }
    }

    /**
     * Computes this APK's Base64 Key Hash (for Meta Developers → Settings → Basic → Android Platform).
     */
    fun getFacebookKeyHash(): String {
        val certBytes = getSigningCertificateBytes() ?: return "Tidak tersedia"
        val digest = MessageDigest.getInstance("SHA-1").digest(certBytes)
        return Base64.encodeToString(digest, Base64.NO_WRAP)
    }

    @Suppress("DEPRECATION")
    private fun getSigningCertificateBytes(): ByteArray? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
                val sig = info.signingInfo?.apkContentsSigners?.firstOrNull()
                    ?: info.signingInfo?.signingCertificateHistory?.firstOrNull()
                sig?.toByteArray()
            } else {
                val info = context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNATURES
                )
                info.signatures?.firstOrNull()?.toByteArray()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read APK signing certificate", e)
            null
        }
    }

    fun launchYouTubeOAuth(clientId: String): Boolean {
        val cleanId = clientId.trim()
        if (cleanId.isEmpty()) return false
        val verifier = generateCodeVerifier()
        val challenge = generateCodeChallenge(verifier)
        prefs.edit().putString(KEY_PKCE_VERIFIER, verifier).apply()

        val uri = Uri.parse("https://accounts.google.com/o/oauth2/v2/auth").buildUpon()
            .appendQueryParameter("client_id", cleanId)
            .appendQueryParameter("redirect_uri", REDIRECT_YOUTUBE_ANDROID)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter(
                "scope",
                "https://www.googleapis.com/auth/youtube https://www.googleapis.com/auth/youtube.force-ssl"
            )
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()

        openBrowser(uri)
        return true
    }

    /**
     * Checks whether the native Facebook Android app (Katana / Wakizashi) is installed and
     * builds its native ProxyAuth SSO Intent so login opens directly in the Facebook App!
     */
    fun buildFacebookNativeLoginIntent(appId: String): Intent? {
        val cleanId = appId.trim()
        if (cleanId.isEmpty()) return null

        val packages = listOf("com.facebook.katana", "com.facebook.wakizashi")
        for (pkg in packages) {
            val intent = Intent().apply {
                setClassName(pkg, "com.facebook.katana.ProxyAuth")
                putExtra("client_id", cleanId)
                putExtra("scope", FACEBOOK_SCOPES)
                putExtra("response_type", "token,signed_request,graph_domain")
                putExtra("return_scopes", "true")
                putExtra("legacy_override", "v21.0")
                putExtra("auth_type", "rerequest")
                putExtra("default_audience", "everyone")
                putExtra("e2e", "{\"init\":${System.currentTimeMillis()}}")
                putExtra("state", UUID.randomUUID().toString())
            }
            val resolved = context.packageManager.resolveActivity(intent, 0)
            if (resolved != null) {
                return intent
            }
        }
        return null
    }

    fun buildFacebookWebViewLoginUrl(appId: String): String {
        return Uri.parse("https://m.facebook.com/v21.0/dialog/oauth").buildUpon()
            .appendQueryParameter("client_id", appId.trim())
            .appendQueryParameter("redirect_uri", REDIRECT_FACEBOOK_SUCCESS)
            .appendQueryParameter("response_type", "token")
            .appendQueryParameter("display", "touch")
            .appendQueryParameter("scope", FACEBOOK_SCOPES)
            .build()
            .toString()
    }

    suspend fun handleFacebookNativeActivityResult(
        resultCode: Int,
        data: Intent?,
        appId: String
    ): Result<OAuthProviderConfig> = withContext(Dispatchers.IO) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            return@withContext Result.failure(IllegalStateException("Login dibatalkan di aplikasi Facebook"))
        }
        val extras = data.extras
        val error = extras?.getString("error") ?: extras?.getString("error_type")
        val errorMsg = extras?.getString("error_message") ?: extras?.getString("error_description")
        if (!error.isNullOrBlank() || !errorMsg.isNullOrBlank()) {
            return@withContext Result.failure(
                IllegalStateException(errorMsg ?: error ?: "Error dari aplikasi Facebook")
            )
        }
        val token = extras?.getString("access_token")
        if (token.isNullOrBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Access token tidak diterima dari aplikasi Facebook (pastikan Key Hash & Package Name sudah ditambahkan di Meta Developers)")
            )
        }
        val expiresIn = extras.getString("expires_in")?.toLongOrNull()
            ?: extras.getLong("expires_in", 3600L)
        fetchFacebookProfileAndBuildConfig(token, expiresIn, appId)
    }

    suspend fun handleFacebookTokenUrl(urlString: String, appId: String): Result<OAuthProviderConfig> =
        withContext(Dispatchers.IO) {
            try {
                val uri = Uri.parse(urlString)
                val fragmentParams = parseQueryParams(uri.fragment ?: "")
                val error = uri.getQueryParameter("error_description")
                    ?: uri.getQueryParameter("error")
                    ?: fragmentParams["error_description"]
                    ?: fragmentParams["error"]
                if (!error.isNullOrBlank()) {
                    return@withContext Result.failure(IllegalStateException(error))
                }
                val token = uri.getQueryParameter("access_token")
                    ?: fragmentParams["access_token"]
                    ?: return@withContext Result.failure(
                        IllegalStateException("Access token Facebook tidak ditemukan")
                    )
                val expiresIn = (uri.getQueryParameter("expires_in")
                    ?: fragmentParams["expires_in"])?.toLongOrNull() ?: 3600L
                fetchFacebookProfileAndBuildConfig(token, expiresIn, appId)
            } catch (e: Exception) {
                Log.e(TAG, "Facebook token URL parse failed", e)
                Result.failure(e)
            }
        }

    private fun fetchFacebookProfileAndBuildConfig(
        token: String,
        expiresIn: Long,
        appId: String
    ): Result<OAuthProviderConfig> {
        return try {
            val meJson = JSONObject(
                httpRequest(
                    url = "https://graph.facebook.com/v21.0/me?fields=id,name&access_token=${urlEnc(token)}",
                    method = "GET"
                )
            )
            val name = meJson.optString("name", "Akun Facebook")
            Result.success(
                OAuthProviderConfig(
                    clientId = appId.trim(),
                    accessToken = token,
                    accountName = name,
                    expiresAtMs = System.currentTimeMillis() + expiresIn * 1000L
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed fetching Facebook profile", e)
            Result.failure(e)
        }
    }

    private fun openBrowser(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    suspend fun completeYouTubeLoginWithToken(
        accessToken: String,
        clientId: String = ""
    ): Result<OAuthProviderConfig> = withContext(Dispatchers.IO) {
        try {
            val cleanToken = accessToken.trim()
            if (cleanToken.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Access token Google kosong"))
            }
            val channelName = fetchYouTubeChannelName(cleanToken)
            Result.success(
                OAuthProviderConfig(
                    clientId = clientId.trim(),
                    accessToken = cleanToken,
                    refreshToken = "",
                    accountName = channelName,
                    expiresAtMs = System.currentTimeMillis() + 3500_000L
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Native Google token verification failed", e)
            Result.failure(e)
        }
    }

    suspend fun handleYouTubeCallback(uri: Uri, clientId: String): Result<OAuthProviderConfig> =
        withContext(Dispatchers.IO) {
            try {
                val error = uri.getQueryParameter("error")
                if (!error.isNullOrBlank()) {
                    return@withContext Result.failure(IllegalStateException("Google OAuth error: $error"))
                }
                val code = uri.getQueryParameter("code")
                    ?: return@withContext Result.failure(IllegalStateException("Kode otorisasi Google tidak ditemukan"))
                val verifier = prefs.getString(KEY_PKCE_VERIFIER, "") ?: ""

                val form = buildFormBody(
                    mapOf(
                        "client_id" to clientId.trim(),
                        "code" to code,
                        "code_verifier" to verifier,
                        "grant_type" to "authorization_code",
                        "redirect_uri" to REDIRECT_YOUTUBE_ANDROID
                    )
                )
                val tokenResp = httpRequest(
                    url = "https://oauth2.googleapis.com/token",
                    method = "POST",
                    contentType = "application/x-www-form-urlencoded",
                    body = form
                )
                val json = JSONObject(tokenResp)
                val accessToken = json.getString("access_token")
                val refreshToken = json.optString("refresh_token", "")
                val expiresIn = json.optLong("expires_in", 3600L)

                val channelName = fetchYouTubeChannelName(accessToken)
                Result.success(
                    OAuthProviderConfig(
                        clientId = clientId.trim(),
                        accessToken = accessToken,
                        refreshToken = refreshToken,
                        accountName = channelName,
                        expiresAtMs = System.currentTimeMillis() + expiresIn * 1000L
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "YouTube OAuth callback failed", e)
                Result.failure(e)
            }
        }

    suspend fun createOrFetchYouTubeLiveStream(
        config: OAuthProviderConfig,
        title: String,
        privacyStatus: String = "unlisted"
    ): Result<CreatedLiveStreamResult> = withContext(Dispatchers.IO) {
        try {
            val token = ensureValidYouTubeToken(config)
            val headers = mapOf("Authorization" to "Bearer $token")

            var streamId: String? = null
            var ingestionAddress: String? = null
            var streamKey: String? = null

            val listResp = JSONObject(
                httpRequest(
                    url = "https://www.googleapis.com/youtube/v3/liveStreams?part=id,snippet,cdn&mine=true&maxResults=5",
                    method = "GET",
                    headers = headers
                )
            )
            val items = listResp.optJSONArray("items")
            if (items != null && items.length() > 0) {
                val first = items.getJSONObject(0)
                val cdn = first.optJSONObject("cdn")?.optJSONObject("ingestionInfo")
                val addr = cdn?.optString("ingestionAddress", "")
                val key = cdn?.optString("streamName", "")
                if (!addr.isNullOrBlank() && !key.isNullOrBlank()) {
                    streamId = first.getString("id")
                    ingestionAddress = addr
                    streamKey = key
                }
            }

            if (streamId == null) {
                val createStreamBody = JSONObject().apply {
                    put("snippet", JSONObject().apply {
                        put("title", "StreamFi Live USB Stream")
                    })
                    put("cdn", JSONObject().apply {
                        put("frameRate", "variable")
                        put("ingestionType", "rtmp")
                        put("resolution", "variable")
                    })
                }
                val created = JSONObject(
                    httpRequest(
                        url = "https://www.googleapis.com/youtube/v3/liveStreams?part=snippet,cdn",
                        method = "POST",
                        headers = headers,
                        contentType = "application/json",
                        body = createStreamBody.toString()
                    )
                )
                streamId = created.getString("id")
                val info = created.getJSONObject("cdn").getJSONObject("ingestionInfo")
                ingestionAddress = info.getString("ingestionAddress")
                streamKey = info.getString("streamName")
            }

            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val startIso = isoFormat.format(Date(System.currentTimeMillis() + 5_000L))
            val broadcastBody = JSONObject().apply {
                put("snippet", JSONObject().apply {
                    put("title", title.ifBlank { "StreamFi Live Broadcast" })
                    put("scheduledStartTime", startIso)
                })
                put("status", JSONObject().apply {
                    put("privacyStatus", privacyStatus)
                    put("selfDeclaredMadeForKids", false)
                })
                put("contentDetails", JSONObject().apply {
                    put("enableAutoStart", true)
                    put("enableAutoStop", true)
                })
            }
            val broadcast = JSONObject(
                httpRequest(
                    url = "https://www.googleapis.com/youtube/v3/liveBroadcasts?part=snippet,status,contentDetails",
                    method = "POST",
                    headers = headers,
                    contentType = "application/json",
                    body = broadcastBody.toString()
                )
            )
            val broadcastId = broadcast.getString("id")

            httpRequest(
                url = "https://www.googleapis.com/youtube/v3/liveBroadcasts/bind?id=${urlEnc(broadcastId)}&part=id,contentDetails&streamId=${urlEnc(streamId!!)}",
                method = "POST",
                headers = headers,
                contentType = "application/json",
                body = "{}"
            )

            Result.success(
                CreatedLiveStreamResult(
                    serverUrl = ingestionAddress!!.let { if (it.endsWith("/")) it else "$it/" },
                    streamKey = streamKey!!,
                    broadcastTitle = title.ifBlank { "StreamFi Live Broadcast" },
                    watchUrl = "https://youtu.be/$broadcastId"
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed creating YouTube Live broadcast", e)
            Result.failure(e)
        }
    }

    suspend fun createFacebookLiveVideo(
        config: OAuthProviderConfig,
        title: String,
        description: String = "Live via StreamFi Live USB HD",
        privacyValue: String = "EVERYONE"
    ): Result<CreatedLiveStreamResult> = withContext(Dispatchers.IO) {
        try {
            val privacyJson = JSONObject().put("value", privacyValue).toString()
            val form = buildFormBody(
                mapOf(
                    "access_token" to config.accessToken,
                    "status" to "LIVE_NOW",
                    "title" to title.ifBlank { "StreamFi Live" },
                    "description" to description.ifBlank { "Live via StreamFi Live USB HD" },
                    "privacy" to privacyJson
                )
            )
            val resp = JSONObject(
                httpRequest(
                    url = "https://graph.facebook.com/v21.0/me/live_videos",
                    method = "POST",
                    contentType = "application/x-www-form-urlencoded",
                    body = form
                )
            )
            val secureUrl = resp.optString("secure_stream_url")
                .ifBlank { resp.optString("stream_url", "") }
            if (secureUrl.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Facebook tidak mengembalikan stream URL"))
            }
            val splitIndex = secureUrl.lastIndexOf('/')
            val serverUrl = if (splitIndex > 0) secureUrl.substring(0, splitIndex + 1) else secureUrl
            val streamKey = if (splitIndex > 0) secureUrl.substring(splitIndex + 1) else ""
            val videoId = resp.optString("id", "")

            Result.success(
                CreatedLiveStreamResult(
                    serverUrl = serverUrl,
                    streamKey = streamKey,
                    broadcastTitle = title.ifBlank { "StreamFi Live" },
                    watchUrl = if (videoId.isNotBlank()) "https://facebook.com/$videoId" else null
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed creating Facebook Live video", e)
            Result.failure(e)
        }
    }

    private fun ensureValidYouTubeToken(config: OAuthProviderConfig): String {
        if (System.currentTimeMillis() < config.expiresAtMs - 60_000L || config.refreshToken.isBlank()) {
            return config.accessToken
        }
        val form = buildFormBody(
            mapOf(
                "client_id" to config.clientId,
                "refresh_token" to config.refreshToken,
                "grant_type" to "refresh_token"
            )
        )
        val json = JSONObject(
            httpRequest(
                url = "https://oauth2.googleapis.com/token",
                method = "POST",
                contentType = "application/x-www-form-urlencoded",
                body = form
            )
        )
        return json.getString("access_token")
    }

    private fun fetchYouTubeChannelName(accessToken: String): String {
        return runCatching {
            val resp = JSONObject(
                httpRequest(
                    url = "https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true",
                    method = "GET",
                    headers = mapOf("Authorization" to "Bearer $accessToken")
                )
            )
            val items = resp.optJSONArray("items")
            if (items != null && items.length() > 0) {
                items.getJSONObject(0).getJSONObject("snippet").getString("title")
            } else {
                "Channel YouTube"
            }
        }.getOrDefault("Channel YouTube")
    }

    private fun httpRequest(
        url: String,
        method: String,
        headers: Map<String, String> = emptyMap(),
        contentType: String? = null,
        body: String? = null
    ): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 15_000
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            if (body != null) {
                doOutput = true
                OutputStreamWriter(outputStream, Charsets.UTF_8).use { it.write(body) }
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
        conn.disconnect()
        if (code !in 200..299) {
            throw IllegalStateException("HTTP $code: $text")
        }
        return text
    }

    private fun generateCodeVerifier(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun generateCodeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-1".replace("SHA-1", "SHA-256"))
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun buildFormBody(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) -> "${urlEnc(k)}=${urlEnc(v)}" }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun parseQueryParams(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) pair.substring(0, idx) to Uri.decode(pair.substring(idx + 1)) else null
        }.toMap()
    }

    companion object {
        private const val TAG = "LiveOAuthManager"
        private const val PREFS_OAUTH = "streamfi_oauth_pkce"
        private const val KEY_PKCE_VERIFIER = "pkce_verifier"
        private const val FACEBOOK_SCOPES = "publish_video,pages_show_list,pages_read_engagement"
        const val REDIRECT_YOUTUBE_ANDROID = "com.streamfi.live:/oauth2redirect"
        const val REDIRECT_FACEBOOK_SUCCESS = "https://www.facebook.com/connect/login_success.html"
    }
}
