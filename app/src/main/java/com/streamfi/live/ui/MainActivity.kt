package com.streamfi.live.ui

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.pedro.common.AudioCodec
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.sources.audio.InternalAudioSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.audio.MixAudioSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.sources.video.ScreenSource
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.encoder.utils.gl.AspectRatioMode
import com.pedro.library.base.recording.RecordController
import com.streamfi.live.R
import com.streamfi.live.auth.LiveOAuthManager
import com.streamfi.live.data.StreamConfigRepository
import com.streamfi.live.databinding.ActivityMainBinding
import com.streamfi.live.model.*
import com.streamfi.live.streaming.*
import com.streamfi.live.ui.dialogs.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback,
    MultiDestinationStream.DestinationEventListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: StreamConfigRepository
    private lateinit var overlayManager: OverlayRendererManager
    private lateinit var telemetryMonitor: SystemTelemetryMonitor
    private lateinit var pipManager: DualCameraPipManager
    private lateinit var oauthManager: LiveOAuthManager
    private lateinit var settingsPanel: StudioSettingsPanelController

    private lateinit var uvcSource: CustomUvcVideoSource
    private lateinit var camera2Source: Camera2Source
    private lateinit var microphoneSource: MicrophoneSource
    private lateinit var audioMonitor: AudioMonitorEffect

    private var screenSource: ScreenSource? = null
    private var mediaProjection: MediaProjection? = null
    private var stream: MultiDestinationStream? = null

    private var currentCameraSource: CameraSourceType = CameraSourceType.USB_UVC
    private var videoConfig: VideoEncoderConfig = VideoEncoderConfig()
    private var audioConfig: AudioEncoderConfig = AudioEncoderConfig()
    private var overlayState: OverlayState = OverlayState()
    private var pipConfig: DualCameraPipConfig = DualCameraPipConfig()
    private var youtubeOAuth: OAuthProviderConfig = OAuthProviderConfig()
    private var facebookOAuth: OAuthProviderConfig = OAuthProviderConfig()
    private var destinations: MutableList<StreamDestination> = mutableListOf()

    private var isSurfaceReady = false
    private var isStreamPrepared = false
    private var isVideoMuted = false
    private var isFlashlightOn = false
    private var preparedCanvasWidth: Int = 1280
    private var preparedCanvasHeight: Int = 720
    private var isUvcSwitcherCollapsed: Boolean = false
    private val uvcThumbnails = ConcurrentHashMap<Int, Bitmap>()

    private var liveStartTimestampMs: Long = 0L
    private var recordStartTimestampMs: Long = 0L
    private var currentFps: Int = 0
    private var batteryPct: Int = 100
    private var batteryTempC: Float = 0f

    private val reconnectJobs = ConcurrentHashMap<String, Job>()
    private var telemetryJob: Job? = null
    private var vuMeterJob: Job? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val camOk = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val micOk = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (camOk && micOk) {
            initializeStreamingEngine()
        } else {
            Toast.makeText(
                this,
                "Izin Kamera & Mikrofon diperlukan agar live streaming berjalan.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            activateScreenCapture(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "Izin Screen Capture dibatalkan", Toast.LENGTH_SHORT).show()
        }
    }

    private val facebookNativeLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_CANCELED && result.data == null) {
            Toast.makeText(this, "Login Facebook dibatalkan", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        Toast.makeText(this, "Memproses login aplikasi Facebook...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = oauthManager.handleFacebookNativeActivityResult(
                result.resultCode,
                result.data,
                facebookOAuth.clientId
            )
            res.onSuccess { updated ->
                facebookOAuth = updated
                repository.saveOAuthConfig(OAUTH_FACEBOOK, updated)
                Toast.makeText(
                    this@MainActivity,
                    "Facebook terhubung: ${updated.accountName}",
                    Toast.LENGTH_LONG
                ).show()
                openOAuthLoginSheet()
            }.onFailure { err ->
                Log.w(TAG, "Facebook native app login failed, auto-fallback to in-app WebView", err)
                Toast.makeText(
                    this@MainActivity,
                    "App Facebook gagal (${err.message}). Membuka login Web Facebook di dalam app...",
                    Toast.LENGTH_LONG
                ).show()
                val appId = facebookOAuth.clientId
                if (appId.isNotBlank()) {
                    val url = oauthManager.buildFacebookWebViewLoginUrl(appId)
                    FacebookWebLoginDialog.show(this@MainActivity, url) { redirectUrl ->
                        handleFacebookTokenCallbackUrl(redirectUrl)
                    }
                }
            }
        }
    }

    private val googleNativeAuthLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        val data = activityResult.data
        if (data != null) {
            try {
                val authResult = Identity.getAuthorizationClient(this)
                    .getAuthorizationResultFromIntent(data)
                if (!authResult.accessToken.isNullOrBlank()) {
                    handleNativeGoogleAccessToken(authResult.accessToken)
                    return@registerForActivityResult
                }
            } catch (e: ApiException) {
                Log.e(TAG, "Google native authorization failed (code=${e.statusCode})", e)
                val msg = e.message ?: ""
                val detail = when {
                    e.statusCode == 8 || msg.contains("UNREGISTERED", ignoreCase = true) || e.statusCode == 10 ->
                        "SHA-1 permanen APK ini belum disimpan di Google Cloud Console (Android OAuth Client com.streamfi.live), atau tunggu 2–5 menit setelah Save."
                    e.statusCode == 16 -> "Login dibatalkan oleh pengguna."
                    e.statusCode == 7 -> "Koneksi internet bermasalah (kode 7)."
                    else -> "Kode ${e.statusCode}: $msg"
                }
                Toast.makeText(this, "Login Google gagal — $detail", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
        }
        if (activityResult.resultCode != Activity.RESULT_OK) {
            Toast.makeText(
                this,
                "Login Google tidak selesai (pastikan SHA-1 permanen APK ini & email Test User sudah didaftarkan di Google Cloud Console).",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            syncCameraOrientationToDisplay()
        }
    }

    private val logoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            overlayState = overlayState.copy(
                logoOverlay = overlayState.logoOverlay.copy(
                    enabled = true,
                    imageUri = uri.toString()
                )
            )
            repository.saveOverlayState(overlayState)
            applyOverlaysToGl()
            Toast.makeText(this, "Logo watermark diterapkan", Toast.LENGTH_SHORT).show()
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) {
                batteryPct = (level * 100) / scale
            }
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
            batteryTempC = tempTenths / 10f
        }
    }

    private val usbDeviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (::uvcSource.isInitialized && currentCameraSource == CameraSourceType.USB_UVC) {
                        uvcSource.refreshDeviceList()
                    }
                    binding.root.postDelayed({
                        renderUvcMultiSwitcherOverlay()
                        updateCameraInputBadge()
                    }, 350L)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdgeSafeInsets()

        repository = StreamConfigRepository(this)
        overlayManager = OverlayRendererManager(this)
        telemetryMonitor = SystemTelemetryMonitor(this)
        pipManager = DualCameraPipManager(this)
        oauthManager = LiveOAuthManager(this)

        destinations = repository.loadDestinations().toMutableList()
        videoConfig = repository.loadVideoConfig()
        audioConfig = repository.loadAudioConfig()
        overlayState = repository.loadOverlayState()
        pipConfig = repository.loadPipConfig()
        youtubeOAuth = repository.loadOAuthConfig(OAUTH_YOUTUBE)
        facebookOAuth = repository.loadOAuthConfig(OAUTH_FACEBOOK)

        applyActivityOrientation()
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))

        initStudioSettingsPanel()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::settingsPanel.isInitialized && settingsPanel.isOpen()) {
                    settingsPanel.close()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        binding.previewSurface.holder.addCallback(this)

        setupClickListeners()
        renderPlatformBadges()
        updateActiveMicLabel()
        updateQuickScoreboardVisibility()

        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbDeviceReceiver, usbFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        checkAndRequestPermissions()
        handleIncomingIntent(intent)
        renderUvcMultiSwitcherOverlay()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                if (::uvcSource.isInitialized) {
                    if (currentCameraSource != CameraSourceType.USB_UVC) {
                        switchCameraSource(CameraSourceType.USB_UVC)
                    } else {
                        uvcSource.refreshDeviceList()
                    }
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                val isGoogleAndroidCallback = uri.scheme == "com.streamfi.live" &&
                    (uri.path?.startsWith("/oauth2redirect") == true)
                val isLegacyCallback = uri.scheme == "streamfilive" && uri.host == "oauth"
                if (isGoogleAndroidCallback || isLegacyCallback) {
                    handleOAuthCallbackUri(uri)
                }
            }
        }
    }

    private fun handleOAuthCallbackUri(uri: Uri) {
        val path = uri.path ?: ""
        when {
            uri.scheme == "com.streamfi.live" || path.startsWith("/youtube") -> {
                Toast.makeText(this, "Menyelesaikan login YouTube...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    val res = oauthManager.handleYouTubeCallback(uri, youtubeOAuth.clientId)
                    res.onSuccess { updated ->
                        youtubeOAuth = updated
                        repository.saveOAuthConfig(OAUTH_YOUTUBE, updated)
                        Toast.makeText(
                            this@MainActivity,
                            "YouTube terhubung: ${updated.accountName}",
                            Toast.LENGTH_LONG
                        ).show()
                        openOAuthLoginSheet()
                    }.onFailure { err ->
                        Toast.makeText(
                            this@MainActivity,
                            "Login YouTube gagal: ${err.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            path.startsWith("/facebook") -> {
                handleFacebookTokenCallbackUrl(uri.toString())
            }
        }
    }

    private fun handleFacebookTokenCallbackUrl(url: String) {
        Toast.makeText(this, "Menyelesaikan login Facebook...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = oauthManager.handleFacebookTokenUrl(url, facebookOAuth.clientId)
            res.onSuccess { updated ->
                facebookOAuth = updated
                repository.saveOAuthConfig(OAUTH_FACEBOOK, updated)
                Toast.makeText(
                    this@MainActivity,
                    "Facebook terhubung: ${updated.accountName}",
                    Toast.LENGTH_LONG
                ).show()
                openOAuthLoginSheet()
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Login Facebook gagal: ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun applyEdgeToEdgeSafeInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        val density = resources.displayMetrics.density
        val baseTop = (8 * density).toInt()
        val baseSide = (12 * density).toInt()
        val baseBottom = (14 * density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val sysBars = windowInsets.getInsets(
                WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.navigationBars()
            )
            (binding.topHud.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.topMargin = sysBars.top + baseTop
                lp.marginStart = sysBars.left + baseSide
                lp.marginEnd = sysBars.right + baseSide
                binding.topHud.layoutParams = lp
            }
            (binding.rightDockScroll.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginEnd = sysBars.right + baseSide
                binding.rightDockScroll.layoutParams = lp
            }
            (binding.uvcMultiSwitcherContainer.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginStart = sysBars.left + baseSide
                binding.uvcMultiSwitcherContainer.layoutParams = lp
            }
            (binding.quickScoreboardBar.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginStart = sysBars.left + baseSide
                binding.quickScoreboardBar.layoutParams = lp
            }
            (binding.bottomControlBar.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.bottomMargin = sysBars.bottom + baseBottom
                binding.bottomControlBar.layoutParams = lp
            }
            if (::settingsPanel.isInitialized) {
                settingsPanel.applySafeInsets(sysBars.top, sysBars.bottom, sysBars.right)
            }
            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun checkAndRequestPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            initializeStreamingEngine()
        }
    }

    private fun initializeStreamingEngine() {
        if (stream != null) return

        uvcSource = CustomUvcVideoSource(
            context = this,
            preferredResolutionKeyProvider = { repository.loadPreferredUvcResolutionKey() },
            onResolutionApplied = { opt ->
                repository.savePreferredUvcResolutionKey(opt.key())
                runOnUiThread {
                    updateCameraInputBadge()
                    Toast.makeText(this, "Resolusi input USB: ${opt.label()}", Toast.LENGTH_SHORT).show()
                }
            }
        )
        camera2Source = Camera2Source(this)
        audioMonitor = AudioMonitorEffect().apply {
            setGainPercent(audioConfig.gainPercent)
            setStereoMode(audioConfig.stereo)
        }
        microphoneSource = MicrophoneSource().apply {
            setAudioEffect(audioMonitor)
        }

        val usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        val hasUsbDevice = usbManager.deviceList.values.any { CustomUvcVideoSource.isUvcVideoDevice(it) }
        currentCameraSource = if (hasUsbDevice) CameraSourceType.USB_UVC else CameraSourceType.PHONE_BACK

        val initialVideoSource = if (currentCameraSource == CameraSourceType.USB_UVC) uvcSource else camera2Source
        stream = MultiDestinationStream(this, initialVideoSource, microphoneSource, this).apply {
            getGlInterface().autoHandleOrientation = (videoConfig.manualRotationOffset == 0)
            getGlInterface().setAspectRatioMode(AspectRatioMode.Adjust)
            setFpsListener { fps -> currentFps = fps }
        }

        applyPreferredAudioDeviceFromConfig()
        observeUvcState()
        prepareEncodersAndStartPreview()
        startTelemetryLoops()
    }

    private fun observeUvcState() {
        lifecycleScope.launch {
            uvcSource.state.collect { state ->
                updateCameraInputBadge(state)
                renderUvcMultiSwitcherOverlay(state)
                val activeId = state.activeDevice?.deviceId
                if (state.isCameraOpen && activeId != null && currentCameraSource == CameraSourceType.USB_UVC) {
                    binding.root.postDelayed({
                        if (uvcSource.state.value.activeDevice?.deviceId == activeId &&
                            uvcSource.state.value.isCameraOpen
                        ) {
                            captureUvcThumbnailIfPossible(activeId)
                        }
                    }, 700L)
                }
            }
        }
    }

    private fun applyActivityOrientation() {
        // Default directly to Landscape on app launch (user can still switch to Portrait in Settings -> Kamera & USB)
        if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::settingsPanel.isInitialized) {
            settingsPanel.updatePanelWidthForOrientation()
        }
        val newOrientation = if (newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) {
            StreamOrientation.PORTRAIT
        } else {
            StreamOrientation.LANDSCAPE
        }
        if (videoConfig.orientation != newOrientation) {
            videoConfig = videoConfig.copy(orientation = newOrientation)
            repository.saveVideoConfig(videoConfig)
        }
        val s = stream ?: return
        if (!s.isStreaming && !s.isRecording) {
            // Re-prepare encoder dimensions to match the new Portrait / Landscape screen cleanly
            binding.previewSurface.post {
                prepareEncodersAndStartPreview()
            }
        } else {
            syncCameraOrientationToDisplay()
        }
    }

    private fun syncCameraOrientationToDisplay() {
        val s = stream ?: return
        if (!isStreamPrepared) return
        val gl = s.getGlInterface()
        gl.setAspectRatioMode(AspectRatioMode.Adjust)

        val extra = videoConfig.manualRotationOffset
        when (currentCameraSource) {
            CameraSourceType.PHONE_BACK, CameraSourceType.PHONE_FRONT -> {
                if (extra == 0) {
                    // Let RootEncoder's built-in SensorRotationManager keep camera & preview 100% upright & proportional
                    gl.autoHandleOrientation = true
                    gl.setRotation(0)
                } else {
                    gl.autoHandleOrientation = false
                    gl.setRotation(extra % 360)
                }
            }
            CameraSourceType.USB_UVC, CameraSourceType.SCREEN_CAPTURE -> {
                gl.autoHandleOrientation = false
                gl.setRotation(extra % 360)
            }
        }
    }

    private fun prepareEncodersAndStartPreview() {
        val s = stream ?: return
        if (s.isStreaming || s.isRecording) return

        try {
            if (s.isOnPreview) s.stopPreview()

            val videoCodec = if (videoConfig.codec == StreamVideoCodec.H265) VideoCodec.H265 else VideoCodec.H264
            s.setVideoCodec(videoCodec)
            s.setAudioCodec(AudioCodec.AAC)

            // Always match encoder rotation to actual current display orientation (90 = Portrait, 0 = Landscape)
            val isDisplayPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            val rotation = if (isDisplayPortrait) 90 else 0
            val syncedOrientation = if (isDisplayPortrait) StreamOrientation.PORTRAIT else StreamOrientation.LANDSCAPE
            if (videoConfig.orientation != syncedOrientation) {
                videoConfig = videoConfig.copy(orientation = syncedOrientation)
            }

            val w = videoConfig.resolutionPreset.longEdge
            val h = videoConfig.resolutionPreset.shortEdge
            preparedCanvasWidth = if (isDisplayPortrait) h else w
            preparedCanvasHeight = if (isDisplayPortrait) w else h

            audioMonitor.setStereoMode(audioConfig.stereo)

            val videoOk = s.prepareVideo(
                width = w,
                height = h,
                bitrate = videoConfig.bitrateKbps * 1000,
                fps = videoConfig.fps,
                iFrameInterval = videoConfig.iFrameInterval,
                rotation = rotation
            )
            val audioOk = s.prepareAudio(
                sampleRate = audioConfig.sampleRate,
                isStereo = audioConfig.stereo,
                bitrate = audioConfig.bitrateKbps * 1000,
                echoCanceler = audioConfig.echoCanceler,
                noiseSuppressor = audioConfig.noiseSuppressor
            )

            isStreamPrepared = videoOk && audioOk

            s.getGlInterface().apply {
                setAspectRatioMode(AspectRatioMode.Adjust)
                setIsStreamHorizontalFlip(videoConfig.mirrorHorizontal)
                setIsPreviewHorizontalFlip(videoConfig.mirrorHorizontal)
                setIsStreamVerticalFlip(videoConfig.mirrorVertical)
                setIsPreviewVerticalFlip(videoConfig.mirrorVertical)
            }
            syncCameraOrientationToDisplay()

            if (isSurfaceReady && isStreamPrepared) {
                s.startPreview(binding.previewSurface)
                val sw = binding.previewSurface.width
                val sh = binding.previewSurface.height
                if (sw > 0 && sh > 0) {
                    s.getGlInterface().setPreviewResolution(sw, sh)
                }
                applyOverlaysToGl()
            }
            updateCameraInputBadge()
        } catch (e: Exception) {
            Log.e(TAG, "Error preparing video/audio encoders", e)
            Toast.makeText(this, "Gagal menyiapkan encoder: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun isPipAllowedForCurrentSource(): Boolean {
        return currentCameraSource == CameraSourceType.USB_UVC ||
            currentCameraSource == CameraSourceType.SCREEN_CAPTURE
    }

    private fun applyOverlaysToGl() {
        val s = stream ?: return
        if (!s.isOnPreview && !s.isStreaming) return
        overlayManager.applyFullState(
            glInterface = s.getGlInterface(),
            state = overlayState,
            pipConfig = pipConfig,
            pipManager = pipManager,
            allowPip = isPipAllowedForCurrentSource(),
            canvasWidth = preparedCanvasWidth,
            canvasHeight = preparedCanvasHeight
        )
    }

    private fun requestScreenCapture() {
        val projectionMgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(projectionMgr.createScreenCaptureIntent())
    }

    private fun activateScreenCapture(resultCode: Int, data: Intent) {
        val s = stream ?: return
        // Android 14+ requires starting MediaProjection foreground service BEFORE calling getMediaProjection
        LiveStreamService.startOrUpdate(
            context = this,
            title = "Screen Capture (Live Game)",
            text = "Menangkap layar untuk live streaming",
            mediaProjection = true
        )
        lifecycleScope.launch {
            delay(250L)
            try {
                val projectionMgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection?.stop()
                val proj = projectionMgr.getMediaProjection(resultCode, data)
                mediaProjection = proj

                val sc = ScreenSource(this@MainActivity, proj)
                screenSource = sc
                isFlashlightOn = false
                s.changeVideoSource(sc)
                currentCameraSource = CameraSourceType.SCREEN_CAPTURE

                // Auto-enable Mix Mic + Game Audio on Android 10+ if user previously chose it
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    audioConfig.inputMode != AudioInputMode.MICROPHONE
                ) {
                    applyAudioInputMode(audioConfig.inputMode)
                }

                applyOverlaysToGl()
                updateCameraInputBadge()
                Toast.makeText(
                    this@MainActivity,
                    "Screen Capture aktif! Anda dapat membuka game sekarang.",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Log.e(TAG, "Failed activating screen capture", e)
                Toast.makeText(this@MainActivity, "Gagal Screen Capture: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun applyAudioInputMode(mode: AudioInputMode) {
        val s = stream ?: return
        try {
            when (mode) {
                AudioInputMode.MICROPHONE -> {
                    s.changeAudioSource(microphoneSource)
                }
                AudioInputMode.MIX_MIC_AND_GAME -> {
                    val proj = mediaProjection
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && proj != null) {
                        val mix = MixAudioSource(proj)
                        s.changeAudioSource(mix)
                    } else {
                        Toast.makeText(this, "Aktifkan Screen Capture terlebih dahulu", Toast.LENGTH_SHORT).show()
                    }
                }
                AudioInputMode.INTERNAL_GAME_ONLY -> {
                    val proj = mediaProjection
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && proj != null) {
                        val internal = InternalAudioSource(proj)
                        s.changeAudioSource(internal)
                    } else {
                        Toast.makeText(this, "Aktifkan Screen Capture terlebih dahulu", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            updateActiveMicLabel()
        } catch (e: Exception) {
            Log.e(TAG, "Failed switching audio source mode $mode", e)
            Toast.makeText(this, "Gagal mengganti mode audio: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun switchCameraSource(target: CameraSourceType) {
        val s = stream ?: return
        if (target == CameraSourceType.SCREEN_CAPTURE) {
            requestScreenCapture()
            return
        }
        try {
            // Stop PiP camera before switching to Phone Camera to prevent Camera2 conflict
            if (target == CameraSourceType.PHONE_BACK || target == CameraSourceType.PHONE_FRONT) {
                pipManager.stopCamera()
            }

            if (currentCameraSource == CameraSourceType.SCREEN_CAPTURE) {
                // Restore microphone audio if leaving screen capture
                if (audioConfig.inputMode != AudioInputMode.MICROPHONE) {
                    audioConfig = audioConfig.copy(inputMode = AudioInputMode.MICROPHONE)
                    repository.saveAudioConfig(audioConfig)
                    s.changeAudioSource(microphoneSource)
                }
            }

            when (target) {
                CameraSourceType.USB_UVC -> {
                    if (currentCameraSource != CameraSourceType.USB_UVC) {
                        isFlashlightOn = false
                        s.changeVideoSource(uvcSource)
                    }
                    uvcSource.refreshDeviceList()
                }
                CameraSourceType.PHONE_BACK -> {
                    if (currentCameraSource != CameraSourceType.PHONE_BACK &&
                        currentCameraSource != CameraSourceType.PHONE_FRONT
                    ) {
                        s.changeVideoSource(camera2Source)
                    }
                    if (camera2Source.getCameraFacing() != CameraHelper.Facing.BACK) {
                        camera2Source.switchCamera()
                    }
                }
                CameraSourceType.PHONE_FRONT -> {
                    isFlashlightOn = false
                    if (currentCameraSource != CameraSourceType.PHONE_BACK &&
                        currentCameraSource != CameraSourceType.PHONE_FRONT
                    ) {
                        s.changeVideoSource(camera2Source)
                    }
                    if (camera2Source.getCameraFacing() != CameraHelper.Facing.FRONT) {
                        camera2Source.switchCamera()
                    }
                }
                CameraSourceType.SCREEN_CAPTURE -> Unit
            }
            currentCameraSource = target
            syncCameraOrientationToDisplay()
            applyOverlaysToGl()
            updateCameraInputBadge()
            updateActiveMicLabel()
            renderUvcMultiSwitcherOverlay()
        } catch (e: Exception) {
            Log.e(TAG, "Failed switching camera source to $target", e)
            Toast.makeText(this, "Gagal pindah kamera: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupClickListeners() {
        binding.tvCameraInputBadge.setOnClickListener { openCameraInputSheet() }
        binding.audioMeterContainer.setOnClickListener { openAudioSheet() }
        binding.btnDockCamera.setOnClickListener { openCameraInputSheet() }
        binding.btnDockPlatforms.setOnClickListener { openDestinationsSheet() }
        binding.btnDockOverlay.setOnClickListener { openOverlaySheet() }
        binding.btnDockFilter.setOnClickListener { openFilterSheet() }
        binding.btnDockAudio.setOnClickListener { openAudioSheet() }
        binding.btnDockSettings.setOnClickListener { openEncoderSettingsSheet() }

        binding.uvcMultiSwitcherHeader.setOnClickListener {
            isUvcSwitcherCollapsed = !isUvcSwitcherCollapsed
            renderUvcMultiSwitcherOverlay()
        }

        binding.btnGoLive.setOnClickListener { toggleGoLive() }
        binding.btnRecordToggle.setOnClickListener { toggleLocalRecording() }
        binding.btnSnapshot.setOnClickListener { captureSnapshot() }
        binding.btnQuickMicMute.setOnClickListener { toggleMicMute() }
        binding.btnQuickVideoMute.setOnClickListener { toggleVideoMute() }

        binding.btnQuickTeamAPlus.setOnClickListener { adjustScore(teamA = +1, teamB = 0) }
        binding.btnQuickTeamAMinus.setOnClickListener { adjustScore(teamA = -1, teamB = 0) }
        binding.btnQuickTeamBPlus.setOnClickListener { adjustScore(teamA = 0, teamB = +1) }
        binding.btnQuickTeamBMinus.setOnClickListener { adjustScore(teamA = 0, teamB = -1) }
        binding.btnQuickTimerToggle.setOnClickListener {
            val sb = overlayState.scoreboard
            overlayState = overlayState.copy(
                scoreboard = sb.copy(timerRunning = !sb.timerRunning)
            )
            updateQuickScoreboardTexts()
        }

        setupPreviewLogoDrag()
    }

    private var isDraggingLogo = false
    private var logoDragOffsetX = 0f
    private var logoDragOffsetY = 0f

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupPreviewLogoDrag() {
        binding.previewSurface.setOnTouchListener { v, event ->
            if (!overlayState.logoOverlay.enabled) return@setOnTouchListener false
            val w = v.width.toFloat()
            val h = v.height.toFloat()
            if (w <= 0f || h <= 0f) return@setOnTouchListener false

            val touchXPct = (event.x / w) * 100f
            val touchYPct = (event.y / h) * 100f

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val bounds = overlayManager.getLogoBoundsPercent() ?: return@setOnTouchListener false
                    val bx = bounds[0]
                    val by = bounds[1]
                    val bw = bounds[2]
                    val bh = bounds[3]
                    val pad = 8f // Generous hit area so logo is easy to grab with finger
                    if (touchXPct in (bx - pad)..(bx + bw + pad) &&
                        touchYPct in (by - pad)..(by + bh + pad)
                    ) {
                        isDraggingLogo = true
                        logoDragOffsetX = touchXPct - bx
                        logoDragOffsetY = touchYPct - by
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isDraggingLogo) return@setOnTouchListener false
                    val bounds = overlayManager.getLogoBoundsPercent()
                    val bw = bounds?.get(2) ?: overlayState.logoOverlay.scalePercent.toFloat()
                    val bh = bounds?.get(3) ?: 12f
                    val newX = (touchXPct - logoDragOffsetX).coerceIn(0f, (100f - bw).coerceAtLeast(0f))
                    val newY = (touchYPct - logoDragOffsetY).coerceIn(0f, (100f - bh).coerceAtLeast(0f))
                    val updatedLogo = overlayState.logoOverlay.copy(
                        useCustomPosition = true,
                        xPercent = newX,
                        yPercent = newY
                    )
                    overlayState = overlayState.copy(logoOverlay = updatedLogo)
                    overlayManager.updateLogoTransform(updatedLogo)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!isDraggingLogo) return@setOnTouchListener false
                    isDraggingLogo = false
                    repository.saveOverlayState(overlayState)
                    true
                }
                else -> false
            }
        }
    }

    private fun initStudioSettingsPanel() {
        settingsPanel = StudioSettingsPanelController(
            context = this,
            backdrop = binding.settingsOverlayBackdrop,
            drawerPanel = binding.settingsDrawerPanel,
            tvTitle = binding.tvSettingsPanelTitle,
            btnClose = binding.btnCloseSettingsPanel,
            tabRow = binding.settingsTabRow,
            contentScroll = binding.settingsContentScroll,
            contentContainer = binding.settingsContentContainer,
            host = object : StudioSettingsPanelController.Host {
                override fun getCurrentCameraSource() = currentCameraSource
                override fun getUvcState() = if (::uvcSource.isInitialized) uvcSource.state.value else null
                override fun getUvcSource() = if (::uvcSource.isInitialized) uvcSource else null
                override fun getPipConfig() = pipConfig
                override fun getVideoConfig() = videoConfig
                override fun getAudioConfig() = audioConfig
                override fun getOverlayState() = overlayState
                override fun getDestinations() = destinations
                override fun getYouTubeAuth() = youtubeOAuth
                override fun getFacebookAuth() = facebookOAuth
                override fun getOAuthManager() = oauthManager
                override fun isStreamingNow() = stream?.isStreaming == true
                override fun isFlashlightOn() = isFlashlightOn
                override fun hasMediaProjection() = mediaProjection != null

                override fun onSelectCameraSource(source: CameraSourceType) = switchCameraSource(source)

                override fun onRefreshUsbDevices() {
                    if (currentCameraSource != CameraSourceType.USB_UVC) {
                        switchCameraSource(CameraSourceType.USB_UVC)
                    } else if (::uvcSource.isInitialized) {
                        if (uvcSource.state.value.activeDevice != null) {
                            uvcSource.reconnectActiveDevice()
                        } else {
                            uvcSource.refreshDeviceList()
                        }
                    }
                }

                override fun onSelectUsbDevice(device: UsbDevice) {
                    if (currentCameraSource != CameraSourceType.USB_UVC) {
                        switchCameraSource(CameraSourceType.USB_UVC)
                    }
                    if (::uvcSource.isInitialized) uvcSource.selectUsbDevice(device)
                }

                override fun onSelectUvcResolution(option: UvcResolutionOption) {
                    if (currentCameraSource != CameraSourceType.USB_UVC) {
                        switchCameraSource(CameraSourceType.USB_UVC)
                    }
                    if (::uvcSource.isInitialized) uvcSource.selectInputResolution(option)
                }

                override fun onUpdatePipConfig(config: DualCameraPipConfig) {
                    pipConfig = config
                    repository.savePipConfig(config)
                    applyOverlaysToGl()
                    updateCameraInputBadge()
                }

                override fun onChangeOrientation(orientation: StreamOrientation) {
                    videoConfig = videoConfig.copy(orientation = orientation)
                    repository.saveVideoConfig(videoConfig)
                    requestedOrientation = if (orientation == StreamOrientation.PORTRAIT) {
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                    lifecycleScope.launch {
                        delay(260L)
                        prepareEncodersAndStartPreview()
                    }
                }

                override fun onChangeManualRotation(degrees: Int) {
                    videoConfig = videoConfig.copy(manualRotationOffset = degrees)
                    repository.saveVideoConfig(videoConfig)
                    syncCameraOrientationToDisplay()
                }

                override fun onChangeMirror(horizontal: Boolean, vertical: Boolean) {
                    videoConfig = videoConfig.copy(
                        mirrorHorizontal = horizontal,
                        mirrorVertical = vertical
                    )
                    repository.saveVideoConfig(videoConfig)
                    stream?.getGlInterface()?.apply {
                        setIsStreamHorizontalFlip(horizontal)
                        setIsPreviewHorizontalFlip(horizontal)
                        setIsStreamVerticalFlip(vertical)
                        setIsPreviewVerticalFlip(vertical)
                    }
                }

                override fun onToggleFlashlight(enabled: Boolean) {
                    runCatching {
                        if (enabled) camera2Source.enableLantern() else camera2Source.disableLantern()
                        isFlashlightOn = enabled
                    }
                }

                override fun onToggleDestination(id: String, enabled: Boolean) {
                    val idx = destinations.indexOfFirst { it.id == id }
                    if (idx < 0) return
                    val updated = destinations[idx].copy(enabled = enabled)
                    destinations[idx] = updated
                    repository.saveDestinations(destinations)
                    renderPlatformBadges()

                    val s = stream
                    if (s != null && s.isStreaming) {
                        if (enabled) {
                            s.startDestination(updated)
                        } else {
                            reconnectJobs.remove(id)?.cancel()
                            s.stopDestination(id)
                            updateLiveUiState()
                        }
                    }
                }

                override fun onSaveDestination(destination: StreamDestination) {
                    val idx = destinations.indexOfFirst { it.id == destination.id }
                    if (idx >= 0) destinations[idx] = destination else destinations.add(destination)
                    repository.saveDestinations(destinations)
                    renderPlatformBadges()
                    Toast.makeText(this@MainActivity, "${destination.name} disimpan", Toast.LENGTH_SHORT).show()
                }

                override fun onDeleteDestination(id: String) {
                    reconnectJobs.remove(id)?.cancel()
                    stream?.stopDestination(id)
                    destinations.removeAll { it.id == id }
                    repository.saveDestinations(destinations)
                    renderPlatformBadges()
                    updateLiveUiState()
                }

                override fun onStartYouTubeNativeLogin() = startNativeGoogleYouTubeLogin()

                override fun onStartYouTubeBrowserLogin(clientId: String) {
                    youtubeOAuth = youtubeOAuth.copy(clientId = clientId)
                    repository.saveOAuthConfig(OAUTH_YOUTUBE, youtubeOAuth)
                    oauthManager.launchYouTubeOAuth(clientId)
                }

                override fun onCreateYouTubeLive(title: String, privacy: String) {
                    Toast.makeText(this@MainActivity, "Membuat broadcast YouTube Live...", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val res = oauthManager.createOrFetchYouTubeLiveStream(youtubeOAuth, title, privacy)
                        res.onSuccess { created ->
                            upsertPlatformDestination(
                                platform = PlatformType.YOUTUBE,
                                name = "YouTube: ${created.broadcastTitle.take(22)}",
                                serverUrl = created.serverUrl,
                                streamKey = created.streamKey
                            )
                            Toast.makeText(this@MainActivity, "YouTube Live siap! Stream Key otomatis terisi.", Toast.LENGTH_LONG).show()
                            settingsPanel.refreshIfOpen()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, "Gagal membuat YouTube Live: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }

                override fun onLogoutYouTube() {
                    youtubeOAuth = OAuthProviderConfig(clientId = youtubeOAuth.clientId)
                    repository.saveOAuthConfig(OAUTH_YOUTUBE, youtubeOAuth)
                    Toast.makeText(this@MainActivity, "Logout YouTube selesai", Toast.LENGTH_SHORT).show()
                }

                override fun onStartFacebookNativeLogin(appId: String) {
                    facebookOAuth = facebookOAuth.copy(clientId = appId)
                    repository.saveOAuthConfig(OAUTH_FACEBOOK, facebookOAuth)
                    val nativeIntent = oauthManager.buildFacebookNativeLoginIntent(appId)
                    if (nativeIntent != null) {
                        try {
                            facebookNativeLoginLauncher.launch(nativeIntent)
                        } catch (e: Exception) {
                            Log.w(TAG, "Native Facebook App launch failed, falling back to WebView", e)
                            onStartFacebookWebLogin(appId)
                        }
                    } else {
                        onStartFacebookWebLogin(appId)
                    }
                }

                override fun onStartFacebookWebLogin(appId: String) {
                    facebookOAuth = facebookOAuth.copy(clientId = appId)
                    repository.saveOAuthConfig(OAUTH_FACEBOOK, facebookOAuth)
                    val url = oauthManager.buildFacebookWebViewLoginUrl(appId)
                    FacebookWebLoginDialog.show(this@MainActivity, url) { redirectUrl ->
                        handleFacebookTokenCallbackUrl(redirectUrl)
                    }
                }

                override fun onOpenFacebookLiveProducer() {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.facebook.com/live/producer")))
                    }
                    Toast.makeText(
                        this@MainActivity,
                        "Salin Stream Key dari Facebook Live Producer lalu tempel di tab Platform → Edit Facebook.",
                        Toast.LENGTH_LONG
                    ).show()
                }

                override fun onCreateFacebookLive(title: String, description: String, privacyValue: String) {
                    Toast.makeText(this@MainActivity, "Membuat siaran Facebook Live...", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val res = oauthManager.createFacebookLiveVideo(
                            config = facebookOAuth,
                            title = title,
                            description = description,
                            privacyValue = privacyValue
                        )
                        res.onSuccess { created ->
                            upsertPlatformDestination(
                                platform = PlatformType.FACEBOOK,
                                name = "Facebook: ${created.broadcastTitle.take(22)}",
                                serverUrl = created.serverUrl,
                                streamKey = created.streamKey
                            )
                            Toast.makeText(this@MainActivity, "Facebook Live siap! RTMPS Stream Key otomatis terisi.", Toast.LENGTH_LONG).show()
                            settingsPanel.refreshIfOpen()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, "Gagal membuat Facebook Live: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }

                override fun onLogoutFacebook() {
                    facebookOAuth = OAuthProviderConfig(clientId = facebookOAuth.clientId)
                    repository.saveOAuthConfig(OAUTH_FACEBOOK, facebookOAuth)
                    Toast.makeText(this@MainActivity, "Logout Facebook selesai", Toast.LENGTH_SHORT).show()
                }

                override fun onUpdateOverlayState(newState: OverlayState) {
                    overlayState = newState
                    repository.saveOverlayState(newState)
                    applyOverlaysToGl()
                    updateQuickScoreboardVisibility()
                    updateQuickScoreboardTexts()
                }

                override fun onUpdateLogoTransformLive(logo: LogoOverlayConfig) {
                    val wasEnabled = overlayState.logoOverlay.enabled
                    overlayState = overlayState.copy(logoOverlay = logo)
                    repository.saveOverlayState(overlayState)
                    if (wasEnabled && logo.enabled) {
                        overlayManager.updateLogoTransform(logo)
                    } else {
                        applyOverlaysToGl()
                    }
                }

                override fun onPickLogoFromGallery() {
                    logoPickerLauncher.launch(arrayOf("image/*"))
                }

                override fun onResetScoreboardTimer() = updateQuickScoreboardTexts()

                override fun onSelectFilterPreset(preset: VideoFilterPreset) {
                    overlayState = overlayState.copy(filterPreset = preset)
                    applyOverlaysToGl()
                }

                override fun onUpdateAudioConfig(config: AudioEncoderConfig, requiresRestart: Boolean) {
                    audioConfig = config
                    repository.saveAudioConfig(config)
                    audioMonitor.setStereoMode(config.stereo)
                    updateActiveMicLabel()
                    if (requiresRestart && stream?.isStreaming != true) {
                        prepareEncodersAndStartPreview()
                    }
                }

                override fun onSelectAudioDevice(device: AudioDeviceInfo?, label: String) {
                    if (::microphoneSource.isInitialized) {
                        microphoneSource.setPreferredDevice(device)
                    }
                    audioConfig = audioConfig.copy(
                        preferredDeviceId = device?.id ?: -1,
                        preferredDeviceName = label
                    )
                    repository.saveAudioConfig(audioConfig)
                    updateActiveMicLabel()
                }

                override fun onSelectAudioInputMode(mode: AudioInputMode) {
                    audioConfig = audioConfig.copy(inputMode = mode)
                    repository.saveAudioConfig(audioConfig)
                    applyAudioInputMode(mode)
                }

                override fun onGainChanged(gainPercent: Int) {
                    if (::audioMonitor.isInitialized) audioMonitor.setGainPercent(gainPercent)
                }

                override fun onUpdateVideoConfig(config: VideoEncoderConfig, requiresPrepare: Boolean) {
                    videoConfig = config
                    repository.saveVideoConfig(config)
                    if (requiresPrepare && stream?.isStreaming != true) {
                        prepareEncodersAndStartPreview()
                    }
                }

                override fun onBitrateChangedLive(bitrateKbps: Int) {
                    val s = stream ?: return
                    if (s.isStreaming) {
                        runCatching { s.setVideoBitrateOnFly(bitrateKbps * 1000) }
                    }
                }
            }
        )
    }

    private fun openCameraInputSheet() = settingsPanel.open(StudioTab.CAMERA)
    private fun openDestinationsSheet() = settingsPanel.open(StudioTab.PLATFORMS)
    private fun openOAuthLoginSheet() = settingsPanel.open(StudioTab.ACCOUNTS)
    private fun openOverlaySheet() = settingsPanel.open(StudioTab.OVERLAY)
    private fun openFilterSheet() = settingsPanel.open(StudioTab.FILTER)
    private fun openAudioSheet() = settingsPanel.open(StudioTab.AUDIO)
    private fun openEncoderSettingsSheet() = settingsPanel.open(StudioTab.ENCODER)

    private fun startNativeGoogleYouTubeLogin() {
        val requestedScopes = listOf(
            Scope("https://www.googleapis.com/auth/youtube"),
            Scope("https://www.googleapis.com/auth/youtube.force-ssl")
        )
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(requestedScopes)
            .build()

        Toast.makeText(this, "Membuka pemilih akun Google...", Toast.LENGTH_SHORT).show()
        Identity.getAuthorizationClient(this)
            .authorize(request)
            .addOnSuccessListener { authResult ->
                if (authResult.hasResolution()) {
                    val pendingIntent = authResult.pendingIntent
                    if (pendingIntent != null) {
                        val intentSenderReq = IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                        googleNativeAuthLauncher.launch(intentSenderReq)
                    } else {
                        Toast.makeText(this, "Gagal membuka dialog akun Google", Toast.LENGTH_LONG).show()
                    }
                } else {
                    handleNativeGoogleAccessToken(authResult.accessToken)
                }
            }
            .addOnFailureListener { err ->
                Log.e(TAG, "Identity.getAuthorizationClient failed", err)
                Toast.makeText(
                    this,
                    "Google Account Picker gagal: ${err.message}. Pastikan Android OAuth Client (com.streamfi.live + SHA-1) sudah terdaftar di Google Cloud Console.",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    private fun handleNativeGoogleAccessToken(accessToken: String?) {
        if (accessToken.isNullOrBlank()) {
            Toast.makeText(this, "Token akses Google kosong", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Memverifikasi channel YouTube...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = oauthManager.completeYouTubeLoginWithToken(accessToken, youtubeOAuth.clientId)
            res.onSuccess { updated ->
                youtubeOAuth = updated
                repository.saveOAuthConfig(OAUTH_YOUTUBE, updated)
                Toast.makeText(
                    this@MainActivity,
                    "YouTube terhubung: ${updated.accountName}",
                    Toast.LENGTH_LONG
                ).show()
                openOAuthLoginSheet()
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Gagal mengambil data YouTube: ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun upsertPlatformDestination(
        platform: PlatformType,
        name: String,
        serverUrl: String,
        streamKey: String
    ) {
        val idx = destinations.indexOfFirst { it.platform == platform }
        if (idx >= 0) {
            destinations[idx] = destinations[idx].copy(
                name = name,
                serverUrl = serverUrl,
                streamKey = streamKey,
                enabled = true
            )
        } else {
            destinations.add(
                StreamDestination(
                    name = name,
                    platform = platform,
                    serverUrl = serverUrl,
                    streamKey = streamKey,
                    enabled = true
                )
            )
        }
        repository.saveDestinations(destinations)
        renderPlatformBadges()
    }

    private fun toggleGoLive() {
        val s = stream ?: return
        if (s.isStreaming || s.hasActiveDestinations()) {
            stopAllLiveStreams()
            return
        }

        val enabledList = destinations.filter { it.enabled && it.buildEndpointUrl().isNotBlank() }
        if (enabledList.isEmpty()) {
            Toast.makeText(this, getString(R.string.no_destination_enabled), Toast.LENGTH_LONG).show()
            openDestinationsSheet()
            return
        }

        if (!isStreamPrepared) {
            prepareEncodersAndStartPreview()
        }

        liveStartTimestampMs = System.currentTimeMillis()
        enabledList.forEach { dest ->
            s.startDestination(dest)
        }
        val names = enabledList.joinToString(" + ") { it.platform.shortCode }
        LiveStreamService.startOrUpdate(
            context = this,
            title = "LIVE: $names",
            text = "Streaming ${videoConfig.resolutionPreset.label} @ ${videoConfig.fps}fps",
            mediaProjection = currentCameraSource == CameraSourceType.SCREEN_CAPTURE
        )
        updateLiveUiState()
    }

    private fun stopAllLiveStreams() {
        reconnectJobs.values.forEach { it.cancel() }
        reconnectJobs.clear()
        stream?.stopAllDestinations()
        liveStartTimestampMs = 0L
        destinations.indices.forEach { i ->
            destinations[i] = destinations[i].copy(
                state = ConnectionState.IDLE,
                bitrateBps = 0L,
                reconnectAttempt = 0
            )
        }
        if (stream?.isRecording != true && currentCameraSource != CameraSourceType.SCREEN_CAPTURE) {
            LiveStreamService.stop(this)
        }
        renderPlatformBadges()
        updateLiveUiState()
        Toast.makeText(this, "Siaran langsung dihentikan", Toast.LENGTH_SHORT).show()
    }

    private fun toggleLocalRecording() {
        val s = stream ?: return
        if (s.isRecording) {
            s.stopRecord()
            recordStartTimestampMs = 0L
            binding.tvRecBadge.visibility = View.GONE
            binding.btnRecordToggle.setColorFilter(ContextCompat.getColor(this, R.color.white))
            if (!s.isStreaming && currentCameraSource != CameraSourceType.SCREEN_CAPTURE) {
                LiveStreamService.stop(this)
            }
            Toast.makeText(this, "Rekaman MP4 disimpan ke Movies/StreamFiLive", Toast.LENGTH_LONG).show()
            return
        }

        if (!isStreamPrepared) {
            prepareEncodersAndStartPreview()
        }

        try {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "StreamFiLive"
            ).apply { if (!exists()) mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "StreamFi_$stamp.mp4")

            s.startRecord(outFile.absolutePath) { status ->
                runOnUiThread {
                    when (status) {
                        RecordController.Status.STARTED, RecordController.Status.RECORDING -> {
                            recordStartTimestampMs = System.currentTimeMillis()
                            binding.tvRecBadge.visibility = View.VISIBLE
                            binding.btnRecordToggle.setColorFilter(
                                ContextCompat.getColor(this, R.color.accent_live)
                            )
                            if (!s.isStreaming) {
                                LiveStreamService.startOrUpdate(
                                    context = this,
                                    title = "Merekam MP4",
                                    text = outFile.name,
                                    mediaProjection = currentCameraSource == CameraSourceType.SCREEN_CAPTURE
                                )
                            }
                        }
                        RecordController.Status.STOPPED -> {
                            binding.tvRecBadge.visibility = View.GONE
                            binding.btnRecordToggle.setColorFilter(
                                ContextCompat.getColor(this, R.color.white)
                            )
                        }
                        else -> Unit
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed starting local MP4 recording", e)
            Toast.makeText(this, "Gagal merekam: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun captureSnapshot() {
        val s = stream ?: return
        if (!s.isOnPreview && !s.isStreaming) return
        s.getGlInterface().takePhoto { bitmap ->
            if (bitmap != null) {
                saveBitmapToGallery(bitmap)
            }
        }
    }

    private fun saveBitmapToGallery(bitmap: Bitmap) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "StreamFi_Snap_$stamp.jpg"
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/StreamFiLive")
                }
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
                runOnUiThread {
                    Toast.makeText(this, "Snapshot tersimpan: $name", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Snapshot save error", e)
        }
    }

    private fun toggleMicMute() {
        if (!::microphoneSource.isInitialized) return
        val muted = !microphoneSource.isMuted()
        if (muted) microphoneSource.mute() else microphoneSource.unMute()
        audioConfig = audioConfig.copy(muted = muted)
        binding.btnQuickMicMute.setImageResource(if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic)
        Toast.makeText(this, if (muted) "Mikrofon Dimute" else "Mikrofon Aktif", Toast.LENGTH_SHORT).show()
    }

    private fun toggleVideoMute() {
        val s = stream ?: return
        isVideoMuted = !isVideoMuted
        if (isVideoMuted) s.getGlInterface().muteVideo() else s.getGlInterface().unMuteVideo()
        binding.btnQuickVideoMute.setImageResource(
            if (isVideoMuted) R.drawable.ic_videocam_off else R.drawable.ic_videocam
        )
        Toast.makeText(
            this,
            if (isVideoMuted) "Mode Privasi: Video Disembunyikan" else "Video Kembali Aktif",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun adjustScore(teamA: Int, teamB: Int) {
        val sb = overlayState.scoreboard
        val updated = sb.copy(
            teamAScore = (sb.teamAScore + teamA).coerceAtLeast(0),
            teamBScore = (sb.teamBScore + teamB).coerceAtLeast(0)
        )
        overlayState = overlayState.copy(scoreboard = updated)
        repository.saveOverlayState(overlayState)
        overlayManager.refreshScoreboardOnly(updated)
        updateQuickScoreboardTexts()
    }

    private fun updateQuickScoreboardVisibility() {
        binding.quickScoreboardBar.visibility =
            if (overlayState.scoreboard.enabled) View.VISIBLE else View.GONE
        updateQuickScoreboardTexts()
    }

    private fun updateQuickScoreboardTexts() {
        val sb = overlayState.scoreboard
        binding.btnQuickTeamAPlus.text = "${sb.teamAName.take(6)} +1"
        binding.btnQuickTeamBPlus.text = "${sb.teamBName.take(6)} +1"
        binding.tvQuickScore.text = "${sb.teamAScore} - ${sb.teamBScore}"
        val mins = sb.timerSeconds / 60
        val secs = sb.timerSeconds % 60
        val icon = if (sb.timerRunning) "⏸" else "▶"
        binding.btnQuickTimerToggle.text = String.format(Locale.US, "%s %02d:%02d", icon, mins, secs)
    }

    private fun updateActiveMicLabel() {
        val modeTag = when (audioConfig.inputMode) {
            AudioInputMode.MICROPHONE -> audioConfig.preferredDeviceName.take(20)
            AudioInputMode.MIX_MIC_AND_GAME -> "Mix Mic + Game"
            AudioInputMode.INTERNAL_GAME_ONLY -> "Game Audio"
        }
        val ch = if (audioConfig.stereo) "L/R" else "MONO"
        binding.tvActiveMicLabel.text = "MIC [$ch]: $modeTag ▾"
    }

    private fun applyPreferredAudioDeviceFromConfig() {
        if (audioConfig.preferredDeviceId == -1) return
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val match = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.id == audioConfig.preferredDeviceId }
        microphoneSource.setPreferredDevice(match)
    }

    override fun onDestinationStateChanged(
        destinationId: String,
        state: ConnectionState,
        error: String?
    ) {
        runOnUiThread {
            val idx = destinations.indexOfFirst { it.id == destinationId }
            if (idx >= 0) {
                val prev = destinations[idx]
                destinations[idx] = prev.copy(
                    state = state,
                    lastError = error,
                    reconnectAttempt = if (state == ConnectionState.LIVE) 0 else prev.reconnectAttempt
                )
            }
            renderPlatformBadges()
            updateLiveUiState()

            if (state == ConnectionState.ERROR) {
                val dest = destinations.firstOrNull { it.id == destinationId }
                if (dest != null && dest.enabled && videoConfig.autoReconnect &&
                    dest.reconnectAttempt < 5 && liveStartTimestampMs > 0L
                ) {
                    scheduleReconnect(dest)
                } else if (dest != null) {
                    Toast.makeText(
                        this,
                        "${dest.name} gagal: ${error ?: "Koneksi putus"}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    override fun onDestinationBitrate(destinationId: String, bitrateBps: Long) {
        val idx = destinations.indexOfFirst { it.id == destinationId }
        if (idx >= 0) {
            destinations[idx] = destinations[idx].copy(bitrateBps = bitrateBps)
        }
    }

    private fun scheduleReconnect(dest: StreamDestination) {
        reconnectJobs.remove(dest.id)?.cancel()
        val attempt = dest.reconnectAttempt + 1
        val idx = destinations.indexOfFirst { it.id == dest.id }
        if (idx >= 0) {
            destinations[idx] = dest.copy(
                state = ConnectionState.RECONNECTING,
                reconnectAttempt = attempt
            )
            renderPlatformBadges()
        }
        reconnectJobs[dest.id] = lifecycleScope.launch {
            delay(4000L)
            val latest = destinations.firstOrNull { it.id == dest.id } ?: return@launch
            if (latest.enabled && liveStartTimestampMs > 0L) {
                stream?.startDestination(latest)
            }
        }
    }

    private fun updateCameraInputBadge(
        uvcState: UvcCameraState? = if (::uvcSource.isInitialized) uvcSource.state.value else null
    ) {
        val pipSuffix = if (pipConfig.enabled && isPipAllowedForCurrentSource()) " + PiP" else ""
        val label = when (currentCameraSource) {
            CameraSourceType.USB_UVC -> {
                val res = uvcState?.activeResolution
                when {
                    res != null -> "USB • ${res.width}x${res.height}@${res.fps} ${res.formatLabel}$pipSuffix ▾"
                    uvcState?.isCameraOpen == true -> "USB Webcam Aktif$pipSuffix ▾"
                    else -> "USB: Colok OTG (Tap)$pipSuffix ▾"
                }
            }
            CameraSourceType.PHONE_BACK -> "HP Belakang • ${videoConfig.resolutionPreset.label} ▾"
            CameraSourceType.PHONE_FRONT -> "HP Depan • ${videoConfig.resolutionPreset.label} ▾"
            CameraSourceType.SCREEN_CAPTURE -> "Screen Game • ${videoConfig.resolutionPreset.label}$pipSuffix ▾"
        }
        binding.tvCameraInputBadge.text = label
    }

    /**
     * Returns all connected USB Video Class (UVC) webcams & HDMI capture cards,
     * merged from UVCAndroid and Android UsbManager, deduplicated and stably sorted by deviceId.
     */
    private fun getConnectedUvcDevices(
        uvcState: UvcCameraState? = if (::uvcSource.isInitialized) uvcSource.state.value else null
    ): List<UsbDevice> {
        val byId = LinkedHashMap<Int, UsbDevice>()
        uvcState?.connectedDevices?.forEach { dev ->
            byId[dev.deviceId] = dev
        }
        val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager
        usbManager?.deviceList?.values?.forEach { dev ->
            if (CustomUvcVideoSource.isUvcVideoDevice(dev)) {
                byId.putIfAbsent(dev.deviceId, dev)
            }
        }
        return byId.values.sortedBy { it.deviceId }
    }

    private fun captureUvcThumbnailIfPossible(deviceId: Int) {
        val s = stream ?: return
        if (!s.isOnPreview && !s.isStreaming) return
        runCatching {
            s.getGlInterface().takePhoto { bmp ->
                if (bmp != null && !bmp.isRecycled) {
                    val thumb = Bitmap.createScaledBitmap(bmp, 160, 90, true)
                    uvcThumbnails[deviceId] = thumb
                    runOnUiThread {
                        if (!isDestroyed) renderUvcMultiSwitcherOverlay()
                    }
                }
            }
        }
    }

    private fun switchToUvcDevice(device: UsbDevice, index: Int) {
        val currentActiveId = if (::uvcSource.isInitialized) uvcSource.state.value.activeDevice?.deviceId else null
        if (currentCameraSource == CameraSourceType.USB_UVC && currentActiveId == device.deviceId) {
            return
        }
        // Snapshot outgoing active UVC feed before switching so its mini tile shows its preview
        if (currentCameraSource == CameraSourceType.USB_UVC && currentActiveId != null) {
            captureUvcThumbnailIfPossible(currentActiveId)
        }
        if (currentCameraSource != CameraSourceType.USB_UVC) {
            switchCameraSource(CameraSourceType.USB_UVC)
        }
        if (::uvcSource.isInitialized) {
            uvcSource.selectUsbDevice(device)
        }
        val label = device.productName?.takeIf { it.isNotBlank() } ?: "USB Capture"
        Toast.makeText(this, "Canvas Live → UVC ${index + 1}: $label", Toast.LENGTH_SHORT).show()
        renderUvcMultiSwitcherOverlay()
    }

    /**
     * Renders the preview-only on-screen Multi-UVC mini switcher overlay whenever
     * more than 1 UVC camera / HDMI capture card is detected.
     * Note: This is pure Android UI layered over previewSurface — NEVER sent to Live output.
     */
    private fun renderUvcMultiSwitcherOverlay(
        uvcState: UvcCameraState? = if (::uvcSource.isInitialized) uvcSource.state.value else null
    ) {
        val devices = getConnectedUvcDevices(uvcState)
        if (devices.size <= 1) {
            binding.uvcMultiSwitcherContainer.visibility = View.GONE
            return
        }

        binding.uvcMultiSwitcherContainer.visibility = View.VISIBLE
        binding.tvUvcSwitcherTitle.text = "MULTI-UVC (${devices.size}) • SWITCH"
        binding.tvUvcSwitcherToggle.text = if (isUvcSwitcherCollapsed) "▸" else "▾"
        binding.uvcSwitcherScroll.visibility = if (isUvcSwitcherCollapsed) View.GONE else View.VISIBLE
        if (isUvcSwitcherCollapsed) return

        val row = binding.uvcSwitcherCardsRow
        row.removeAllViews()
        val density = resources.displayMetrics.density
        val cardW = (116 * density).toInt()
        val cardH = (66 * density).toInt()
        val pad = (4 * density).toInt()
        val activeDeviceId = uvcState?.activeDevice?.deviceId
        val isUvcMainActive = currentCameraSource == CameraSourceType.USB_UVC

        devices.forEachIndexed { idx, dev ->
            val isActive = isUvcMainActive && activeDeviceId == dev.deviceId
            val card = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(cardW, cardH).apply {
                    if (idx < devices.lastIndex) marginEnd = (8 * density).toInt()
                }
                background = GradientDrawable().apply {
                    cornerRadius = 10 * density
                    setColor(0xE60B1120.toInt())
                    setStroke(
                        (if (isActive) 2.2f else 1f).let { (it * density).toInt().coerceAtLeast(1) },
                        if (isActive) ContextCompat.getColor(this@MainActivity, R.color.accent_live)
                        else ContextCompat.getColor(this@MainActivity, R.color.studio_card_stroke)
                    )
                }
                clipToOutline = true
                isClickable = true
                isFocusable = true
                setOnClickListener { switchToUvcDevice(dev, idx) }
            }

            // Mini preview thumbnail (captured when that UVC was last active) or camera icon
            val thumbBitmap = uvcThumbnails[dev.deviceId]
            val thumbView = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                if (thumbBitmap != null && !thumbBitmap.isRecycled) {
                    setImageBitmap(thumbBitmap)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    alpha = if (isActive) 0.92f else 0.72f
                } else {
                    setImageResource(R.drawable.ic_usb_cam)
                    scaleType = ImageView.ScaleType.CENTER
                    setPadding(0, (6 * density).toInt(), 0, (14 * density).toInt())
                    setColorFilter(
                        ContextCompat.getColor(
                            this@MainActivity,
                            if (isActive) R.color.accent_usb else R.color.text_secondary
                        )
                    )
                    alpha = 0.75f
                }
            }
            card.addView(thumbView)

            // Subtle dark scrim at bottom for readable label
            val bottomScrim = View(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    (22 * density).toInt(),
                    Gravity.BOTTOM
                )
                setBackgroundColor(0xB8000000.toInt())
            }
            card.addView(bottomScrim)

            // Top-left index badge: UVC 1, UVC 2...
            val idxBadge = TextView(this).apply {
                text = "UVC ${idx + 1}"
                textSize = 9.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.white))
                background = GradientDrawable().apply {
                    cornerRadius = 6 * density
                    setColor(0xB30F172A.toInt())
                }
                setPadding((5 * density).toInt(), (1 * density).toInt(), (5 * density).toInt(), (1 * density).toInt())
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ).apply { setMargins(pad, pad, pad, pad) }
            }
            card.addView(idxBadge)

            // Top-right Tally badge: ● LIVE (active on main canvas) vs STANDBY
            val tallyBadge = TextView(this).apply {
                text = if (isActive) "● AKTIF" else "PILIH"
                textSize = 8.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.white))
                background = GradientDrawable().apply {
                    cornerRadius = 6 * density
                    setColor(
                        if (isActive) ContextCompat.getColor(this@MainActivity, R.color.accent_live)
                        else 0x99334155.toInt()
                    )
                }
                setPadding((5 * density).toInt(), (1 * density).toInt(), (5 * density).toInt(), (1 * density).toInt())
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply { setMargins(pad, pad, pad, pad) }
            }
            card.addView(tallyBadge)

            // Bottom device name
            val nameLabel = TextView(this).apply {
                text = dev.productName?.takeIf { it.isNotBlank() } ?: "USB Capture #${idx + 1}"
                textSize = 9.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.white))
                setPadding((6 * density).toInt(), 0, (6 * density).toInt(), (3 * density).toInt())
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
            }
            card.addView(nameLabel)

            row.addView(card)
        }
    }

    private fun renderPlatformBadges() {
        val container = binding.platformBadgesContainer
        container.removeAllViews()
        val enabled = destinations.filter { it.enabled }
        if (enabled.isEmpty()) {
            container.addView(TextView(this).apply {
                text = "+ Pilih Platform"
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_hud_pill)
                setPadding(20, 8, 20, 8)
                setOnClickListener { openDestinationsSheet() }
            })
            return
        }
        enabled.forEach { d ->
            val dotPrefix = when (d.state) {
                ConnectionState.LIVE -> "● "
                ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> "◌ "
                ConnectionState.ERROR -> "✕ "
                ConnectionState.IDLE -> ""
            }
            val tv = TextView(this).apply {
                text = "$dotPrefix${d.platform.shortCode}"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.white))
                background = GradientDrawable().apply {
                    cornerRadius = 18f
                    setColor(
                        when (d.state) {
                            ConnectionState.LIVE -> d.platform.badgeColor
                            ConnectionState.ERROR -> 0x99EF4444.toInt()
                            else -> 0xAA1E293B.toInt()
                        }
                    )
                    setStroke(2, d.platform.badgeColor)
                }
                setPadding(18, 8, 18, 8)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 8 }
                setOnClickListener { openDestinationsSheet() }
            }
            container.addView(tv)
        }
    }

    private fun updateLiveUiState() {
        val liveCount = destinations.count { it.state == ConnectionState.LIVE }
        val active = stream?.isStreaming == true || stream?.hasActiveDestinations() == true

        if (active) {
            binding.btnGoLive.text = getString(R.string.stop_live)
            binding.btnGoLive.setBackgroundResource(R.drawable.bg_stop_live_btn)
            val elapsedSec = if (liveStartTimestampMs > 0L) {
                (System.currentTimeMillis() - liveStartTimestampMs) / 1000L
            } else 0L
            binding.tvLiveStatus.text = if (liveCount > 0) {
                "LIVE ${formatHms(elapsedSec)}"
            } else {
                "CONNECTING..."
            }
            binding.liveDot.visibility = View.VISIBLE
        } else {
            binding.btnGoLive.text = getString(R.string.go_live)
            binding.btnGoLive.setBackgroundResource(R.drawable.bg_go_live_btn)
            binding.tvLiveStatus.text = "STANDBY"
            binding.liveDot.visibility = View.INVISIBLE
        }
    }

    private fun startTelemetryLoops() {
        telemetryJob?.cancel()
        telemetryJob = lifecycleScope.launch {
            while (isActive) {
                updateLiveUiState()
                if (stream?.isRecording == true && recordStartTimestampMs > 0L) {
                    val recSec = (System.currentTimeMillis() - recordStartTimestampMs) / 1000L
                    binding.tvRecBadge.text = "● REC ${formatMs(recSec)}"
                }

                // Stream FPS & Upload Bitrate
                val totalBps = destinations.filter { it.state == ConnectionState.LIVE }
                    .sumOf { it.bitrateBps }
                val bitrateStr = when {
                    totalBps >= 1_000_000L -> String.format(Locale.US, "%.1f Mbps", totalBps / 1_000_000.0)
                    else -> "${totalBps / 1000L} kbps"
                }
                binding.tvTelemetry.text = String.format(Locale.US, "%d FPS • %s", currentFps, bitrateStr)

                // Hardware Telemetry: CPU%, RAM%, GPU%, Device Temp °C, Battery%
                val stats = telemetryMonitor.sample(
                    batteryPct = batteryPct,
                    batteryTempC = batteryTempC,
                    activeFps = if (currentFps > 0) currentFps else videoConfig.fps,
                    outputPixels = videoConfig.width * videoConfig.height,
                    activeFilterCount = overlayManager.getActiveFilterCount(),
                    isPipActive = pipConfig.enabled && isPipAllowedForCurrentSource()
                )
                renderHardwareStats(stats)

                // Scoreboard match timer & Live clock overlay tick
                if (overlayState.scoreboard.enabled && overlayState.scoreboard.timerRunning) {
                    val nextSb = overlayState.scoreboard.copy(
                        timerSeconds = overlayState.scoreboard.timerSeconds + 1
                    )
                    overlayState = overlayState.copy(scoreboard = nextSb)
                    overlayManager.refreshScoreboardOnly(nextSb)
                    updateQuickScoreboardTexts()
                }
                if (overlayState.clockOverlay.enabled) {
                    overlayManager.refreshClockOnly(overlayState.clockOverlay)
                }

                delay(1000L)
            }
        }

        // Fast 20Hz Stereo L/R Camera Audio Level Meter Loop
        vuMeterJob?.cancel()
        vuMeterJob = lifecycleScope.launch {
            while (isActive) {
                val muted = ::microphoneSource.isInitialized && microphoneSource.isMuted()
                val levels = if (::audioMonitor.isInitialized) {
                    audioMonitor.getStereoLevels()
                } else {
                    StereoAudioLevels()
                }
                binding.stereoVuMeter.updateLevels(levels, muted)
                delay(50L)
            }
        }
    }

    private fun renderHardwareStats(stats: SystemTelemetry) {
        binding.tvCpuStat.text = "CPU ${stats.cpuPercent}%"
        binding.tvCpuStat.setTextColor(loadColor(stats.cpuPercent))

        binding.tvRamStat.text = String.format(Locale.US, "RAM %d%%", stats.ramPercent)
        binding.tvRamStat.setTextColor(loadColor(stats.ramPercent))

        val gpuPrefix = if (stats.gpuEstimated) "GPU ~" else "GPU "
        binding.tvGpuStat.text = "$gpuPrefix${stats.gpuPercent}%"
        binding.tvGpuStat.setTextColor(loadColor(stats.gpuPercent))

        val displayTemp = stats.cpuTempC ?: stats.batteryTempC
        binding.tvTempStat.text = String.format(Locale.US, "SUHU %.1f°C", displayTemp)
        val tempColor = when {
            displayTemp >= 44f -> R.color.accent_live
            displayTemp >= 39f -> R.color.accent_warning
            else -> R.color.accent_success
        }
        binding.tvTempStat.setTextColor(ContextCompat.getColor(this, tempColor))

        binding.tvBattStat.text = "BAT ${stats.batteryPercent}%"
    }

    private fun loadColor(percent: Int): Int {
        val res = when {
            percent >= 85 -> R.color.accent_live
            percent >= 65 -> R.color.accent_warning
            else -> R.color.text_primary
        }
        return ContextCompat.getColor(this, res)
    }

    private fun formatHms(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    private fun formatMs(seconds: Long): String {
        val m = seconds / 60
        val s = seconds % 60
        return String.format(Locale.US, "%02d:%02d", m, s)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        isSurfaceReady = true
        val s = stream ?: return
        if (!isStreamPrepared) {
            prepareEncodersAndStartPreview()
        } else if (!s.isOnPreview) {
            s.startPreview(binding.previewSurface)
            applyOverlaysToGl()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val gl = stream?.getGlInterface() ?: return
        gl.setAspectRatioMode(AspectRatioMode.Adjust)
        gl.setPreviewResolution(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        isSurfaceReady = false
        val s = stream ?: return
        if (s.isOnPreview && !s.isStreaming && !s.isRecording &&
            currentCameraSource != CameraSourceType.SCREEN_CAPTURE
        ) {
            s.stopPreview()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        telemetryJob?.cancel()
        vuMeterJob?.cancel()
        reconnectJobs.values.forEach { it.cancel() }
        runCatching { unregisterReceiver(batteryReceiver) }
        runCatching { unregisterReceiver(usbDeviceReceiver) }
        runCatching {
            (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
                .unregisterDisplayListener(displayListener)
        }
        pipManager.release()
        runCatching { mediaProjection?.stop() }
        stream?.let { s ->
            if (s.isRecording) runCatching { s.stopRecord() }
            if (s.isStreaming) runCatching { s.stopAllDestinations() }
            if (s.isOnPreview) runCatching { s.stopPreview() }
            runCatching { s.release() }
        }
        LiveStreamService.stop(this)
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val OAUTH_YOUTUBE = "youtube"
        private const val OAUTH_FACEBOOK = "facebook"
    }
}
