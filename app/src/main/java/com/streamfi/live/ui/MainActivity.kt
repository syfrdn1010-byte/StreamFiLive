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
import android.graphics.Color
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
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
import com.streamfi.live.ui.dialogs.FacebookWebLoginDialog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    private lateinit var rightPanel: YoloRightPanelController

    private lateinit var uvcSource: CustomUvcVideoSource
    private lateinit var camera2Source: Camera2Source
    private lateinit var localVideoSource: LocalMediaVideoSource
    private lateinit var localPhotoSource: LocalPhotoVideoSource
    private lateinit var microphoneSource: MicrophoneSource
    private lateinit var audioMonitor: AudioMonitorEffect

    private var screenSource: ScreenSource? = null
    private var mediaProjection: MediaProjection? = null
    private var stream: MultiDestinationStream? = null

    private var currentCameraSource: CameraSourceType = CameraSourceType.USB_UVC
    private var activeSwitcherItemId: String = ID_PHONE_BACK
    private var activeUvcDeviceId: Int? = null
    private var isFullscreenProgram = false
    private var showScreenCaptureTile = false

    private var videoConfig: VideoEncoderConfig = VideoEncoderConfig()
    private var audioConfig: AudioEncoderConfig = AudioEncoderConfig()
    private var overlayState: OverlayState = OverlayState()
    private var pipConfig: DualCameraPipConfig = DualCameraPipConfig()
    private var mixerSettings: SwitcherMixerSettings = SwitcherMixerSettings()
    private var youtubeOAuth: OAuthProviderConfig = OAuthProviderConfig()
    private var facebookOAuth: OAuthProviderConfig = OAuthProviderConfig()
    private var destinations: MutableList<StreamDestination> = mutableListOf()
    private var customMediaInputs: MutableList<SwitcherInputItem> = mutableListOf()

    private val sourceThumbnails = ConcurrentHashMap<String, Bitmap>()
    private val videoResumePositions = ConcurrentHashMap<String, Int>()

    private var isSurfaceReady = false
    private var isStreamPrepared = false
    private var isVideoMuted = false
    private var isFlashlightOn = false
    private var preparedCanvasWidth: Int = 1280
    private var preparedCanvasHeight: Int = 720

    private var liveStartTimestampMs: Long = 0L
    private var recordStartTimestampMs: Long = 0L
    private var currentFps: Int = 0
    private var batteryPct: Int = 100
    private var batteryTempC: Float = 0f

    private val reconnectJobs = ConcurrentHashMap<String, Job>()
    private var telemetryJob: Job? = null
    private var vuMeterJob: Job? = null
    private var transitionJob: Job? = null
    private var pendingFirstFrameSignal: CompletableDeferred<Unit>? = null
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    // =========================================================================
    // ACTIVITY RESULT LAUNCHERS
    // =========================================================================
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
                "Izin Kamera & Mikrofon diperlukan agar video switcher & live berjalan.",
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

    private val videoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            persistReadPermission(uri)
            addLocalVideoInput(uri)
        }
    }

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            persistReadPermission(uri)
            addLocalPhotoInput(uri)
        }
    }

    private val logoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            persistReadPermission(uri)
            overlayState = overlayState.copy(
                logoOverlay = overlayState.logoOverlay.copy(
                    enabled = true,
                    imageUri = uri.toString()
                )
            )
            repository.saveOverlayState(overlayState)
            applyOverlaysToGl()
            Toast.makeText(this, "Logo watermark diterapkan", Toast.LENGTH_SHORT).show()
            if (::rightPanel.isInitialized && rightPanel.activeTab == YoloPanelTab.OVERLAY) {
                rightPanel.refresh()
            }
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
                Toast.makeText(this@MainActivity, "Facebook terhubung: ${updated.accountName}", Toast.LENGTH_LONG).show()
                rightPanel.selectTab(YoloPanelTab.PLATFORMS)
            }.onFailure { err ->
                Log.w(TAG, "Facebook native app login failed, auto-fallback to in-app WebView", err)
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
                Toast.makeText(this, "Login Google gagal (kode ${e.statusCode})", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
        }
        if (activityResult.resultCode != Activity.RESULT_OK) {
            Toast.makeText(this, "Login Google tidak selesai", Toast.LENGTH_SHORT).show()
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            syncCameraOrientationToDisplay()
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
                        renderSwitcherGrid()
                        updateCameraInputBadge()
                        updateUsbCountBadge()
                        if (::rightPanel.isInitialized &&
                            (rightPanel.activeTab == YoloPanelTab.AUDIO || rightPanel.activeTab == YoloPanelTab.SETTINGS)
                        ) {
                            rightPanel.refresh()
                        }
                    }, 350L)
                }
            }
        }
    }

    // =========================================================================
    // LIFECYCLE
    // =========================================================================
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
        mixerSettings = repository.loadSwitcherSettings()
        customMediaInputs = repository.loadMediaInputs().toMutableList()
        youtubeOAuth = repository.loadOAuthConfig(OAUTH_YOUTUBE)
        facebookOAuth = repository.loadOAuthConfig(OAUTH_FACEBOOK)

        applyActivityOrientation()
        applyResponsiveSplitOrientation(resources.configuration.orientation)
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))

        initYoloRightPanel()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreenProgram) {
                    toggleFullscreenProgram()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        binding.previewSurface.holder.addCallback(this)

        setupClickListeners()
        renderPlatformBadges()
        updateResolutionAndTransitionPills()
        updateQuickScoreboardVisibility()
        updateUsbCountBadge()
        preloadSavedMediaThumbnails()
        renderSwitcherGrid()

        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbDeviceReceiver, usbFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        checkAndRequestPermissions()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun persistReadPermission(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                if (::uvcSource.isInitialized) {
                    uvcSource.refreshDeviceList()
                    renderSwitcherGrid()
                    updateUsbCountBadge()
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

    private fun applyEdgeToEdgeSafeInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        // Immersive lean-back for clean YoloBox console feel
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, windowInsets ->
            val sysBars = windowInsets.getInsets(
                WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.navigationBars()
            )
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun applyActivityOrientation() {
        if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun applyResponsiveSplitOrientation(orientation: Int) {
        val isPortrait = orientation == Configuration.ORIENTATION_PORTRAIT
        binding.mainSplitContainer.orientation = if (isPortrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL

        val leftLp = binding.leftSwitcherColumn.layoutParams as LinearLayout.LayoutParams
        val rightLp = binding.rightControlColumn.layoutParams as LinearLayout.LayoutParams
        val divLp = binding.rightColumnDivider.layoutParams as LinearLayout.LayoutParams
        val density = resources.displayMetrics.density

        if (isPortrait) {
            leftLp.width = ViewGroup.LayoutParams.MATCH_PARENT
            leftLp.height = 0
            leftLp.weight = 56f

            rightLp.width = ViewGroup.LayoutParams.MATCH_PARENT
            rightLp.height = 0
            rightLp.weight = 44f

            divLp.width = ViewGroup.LayoutParams.MATCH_PARENT
            divLp.height = (1 * density).toInt().coerceAtLeast(1)
        } else {
            leftLp.width = 0
            leftLp.height = ViewGroup.LayoutParams.MATCH_PARENT
            leftLp.weight = if (isFullscreenProgram) 100f else 54f

            rightLp.width = 0
            rightLp.height = ViewGroup.LayoutParams.MATCH_PARENT
            rightLp.weight = 46f

            divLp.width = (1 * density).toInt().coerceAtLeast(1)
            divLp.height = ViewGroup.LayoutParams.MATCH_PARENT
        }
        binding.leftSwitcherColumn.layoutParams = leftLp
        binding.rightControlColumn.layoutParams = rightLp
        binding.rightColumnDivider.layoutParams = divLp
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveSplitOrientation(newConfig.orientation)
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
            binding.previewSurface.post { prepareEncodersAndStartPreview() }
        } else {
            syncCameraOrientationToDisplay()
        }
    }

    // =========================================================================
    // STREAMING ENGINE INITIALIZATION
    // =========================================================================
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
                    Toast.makeText(this, "Resolusi USB: ${opt.label()}", Toast.LENGTH_SHORT).show()
                }
            }
        )
        camera2Source = Camera2Source(this)
        localVideoSource = LocalMediaVideoSource(this) {
            pendingFirstFrameSignal?.complete(Unit)
        }
        localPhotoSource = LocalPhotoVideoSource(this) {
            pendingFirstFrameSignal?.complete(Unit)
        }

        audioMonitor = AudioMonitorEffect().apply {
            setStereoMode(audioConfig.stereo)
            applyMixerSettings(mixerSettings, audioConfig.sampleRate)
        }
        microphoneSource = MicrophoneSource().apply {
            setAudioEffect(audioMonitor)
        }

        val uvcDevices = getConnectedUvcDevices()
        if (uvcDevices.isNotEmpty()) {
            currentCameraSource = CameraSourceType.USB_UVC
            activeUvcDeviceId = uvcDevices.first().deviceId
            activeSwitcherItemId = uvcItemId(uvcDevices.first().deviceId)
        } else {
            currentCameraSource = CameraSourceType.PHONE_BACK
            activeSwitcherItemId = ID_PHONE_BACK
        }

        val initialVideoSource = if (currentCameraSource == CameraSourceType.USB_UVC) uvcSource else camera2Source
        stream = MultiDestinationStream(this, initialVideoSource, microphoneSource, this).apply {
            getGlInterface().autoHandleOrientation = false
            getGlInterface().setAspectRatioMode(AspectRatioMode.Adjust)
            setFpsListener { fps -> currentFps = fps }
        }

        applyPreferredAudioDeviceFromConfig()
        applyAudioMixerDsp()
        observeUvcState()
        observeLocalVideoState()
        prepareEncodersAndStartPreview()
        startTelemetryLoops()
        renderSwitcherGrid()
    }

    private fun observeUvcState() {
        lifecycleScope.launch {
            uvcSource.state.collect { state ->
                if (currentCameraSource == CameraSourceType.USB_UVC && state.activeDevice != null) {
                    activeUvcDeviceId = state.activeDevice.deviceId
                    activeSwitcherItemId = uvcItemId(state.activeDevice.deviceId)
                }
                if (state.isCameraOpen && currentCameraSource == CameraSourceType.USB_UVC) {
                    pendingFirstFrameSignal?.complete(Unit)
                }
                updateCameraInputBadge(state)
                updateUsbCountBadge(state)
                renderSwitcherGrid(state)

                val activeId = state.activeDevice?.deviceId
                if (state.isCameraOpen && activeId != null && currentCameraSource == CameraSourceType.USB_UVC) {
                    binding.root.postDelayed({
                        if (uvcSource.state.value.activeDevice?.deviceId == activeId &&
                            uvcSource.state.value.isCameraOpen
                        ) {
                            captureTileThumbnailIfPossible(uvcItemId(activeId))
                        }
                    }, 750L)
                }
            }
        }
    }

    private fun observeLocalVideoState() {
        lifecycleScope.launch {
            localVideoSource.playbackState.collect { pb ->
                val isVideoLive = currentCameraSource == CameraSourceType.LOCAL_VIDEO
                binding.videoTransportOverlay.visibility = if (isVideoLive) View.VISIBLE else View.GONE
                if (isVideoLive) {
                    binding.btnVideoPlayPause.text = if (pb.isPlaying) "⏸" else "▶"
                    val posSec = pb.positionMs / 1000L
                    val durSec = pb.durationMs / 1000L
                    binding.tvVideoTime.text = "${formatMs(posSec)} / ${formatMs(durSec)}"
                }
                if (!pb.errorMessage.isNullOrBlank() && isVideoLive) {
                    Toast.makeText(this@MainActivity, pb.errorMessage, Toast.LENGTH_SHORT).show()
                }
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
            audioMonitor.applyMixerSettings(mixerSettings, audioConfig.sampleRate)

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
                syncCameraOrientationToDisplay()
                applyOverlaysToGl()
            }
            updateResolutionAndTransitionPills()
            updateCameraInputBadge()
        } catch (e: Exception) {
            Log.e(TAG, "Error preparing video/audio encoders", e)
            Toast.makeText(this, "Gagal menyiapkan encoder: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun getCurrentDisplayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay?.rotation
        } ?: if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            Surface.ROTATION_0
        } else {
            Surface.ROTATION_90
        }
    }

    private fun syncCameraOrientationToDisplay() {
        val s = stream ?: return
        if (!isStreamPrepared) return
        val gl = s.getGlInterface()
        gl.setAspectRatioMode(AspectRatioMode.Adjust)
        gl.autoHandleOrientation = false

        val displayRot = getCurrentDisplayRotation()
        val isDisplayPortrait = displayRot == Surface.ROTATION_0 || displayRot == Surface.ROTATION_180
        val extra = videoConfig.manualRotationOffset

        when (currentCameraSource) {
            CameraSourceType.PHONE_BACK, CameraSourceType.PHONE_FRONT -> {
                val targetRot = computePhoneCameraGlRotation(displayRot, extra)
                gl.setIsPortrait(isDisplayPortrait)
                gl.setCameraOrientation(targetRot)
            }
            CameraSourceType.USB_UVC,
            CameraSourceType.LOCAL_VIDEO,
            CameraSourceType.LOCAL_PHOTO,
            CameraSourceType.SCREEN_CAPTURE -> {
                gl.setIsPortrait(isDisplayPortrait)
                gl.setCameraOrientation(((extra % 360) + 360) % 360)
            }
        }
    }

    private fun isPipAllowedForCurrentSource(): Boolean {
        return currentCameraSource == CameraSourceType.USB_UVC ||
            currentCameraSource == CameraSourceType.SCREEN_CAPTURE ||
            currentCameraSource == CameraSourceType.LOCAL_VIDEO ||
            currentCameraSource == CameraSourceType.LOCAL_PHOTO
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

    // =========================================================================
    // MULTI-SOURCE SWITCHER REGISTRY & 3-COLUMN YOLOBOX GRID
    // =========================================================================
    private fun buildAllSwitcherItems(
        uvcState: UvcCameraState? = if (::uvcSource.isInitialized) uvcSource.state.value else null
    ): List<SwitcherInputItem> {
        val list = mutableListOf<SwitcherInputItem>()
        val uvcDevices = getConnectedUvcDevices(uvcState)

        // 1. All connected USB UVC cameras / HDMI capture cards (USB-1, USB-2, USB-3...)
        uvcDevices.forEachIndexed { idx, dev ->
            val shortProd = dev.productName?.trim()?.takeIf { it.isNotBlank() }?.take(12)
            val label = if (shortProd != null) "USB${idx + 1} $shortProd" else "USB-${idx + 1}"
            list.add(
                SwitcherInputItem(
                    id = uvcItemId(dev.deviceId),
                    label = label,
                    kind = SwitcherSourceKind.UVC_CAMERA,
                    usbDeviceId = dev.deviceId,
                    usbDeviceName = dev.productName ?: "USB Camera #${idx + 1}",
                    isRemovable = false
                )
            )
        }

        // 2. Built-in Phone Cameras
        list.add(
            SwitcherInputItem(
                id = ID_PHONE_BACK,
                label = "CAM-BACK",
                kind = SwitcherSourceKind.PHONE_BACK,
                isRemovable = false
            )
        )
        list.add(
            SwitcherInputItem(
                id = ID_PHONE_FRONT,
                label = "CAM-FRONT",
                kind = SwitcherSourceKind.PHONE_FRONT,
                isRemovable = false
            )
        )

        // 3. Screen Capture (shown if user enabled or added it)
        if (showScreenCaptureTile || currentCameraSource == CameraSourceType.SCREEN_CAPTURE) {
            list.add(
                SwitcherInputItem(
                    id = ID_SCREEN_CAPTURE,
                    label = "SCREEN",
                    kind = SwitcherSourceKind.SCREEN_CAPTURE,
                    isRemovable = true
                )
            )
        }

        // 4. User-added Local Videos & Photos
        list.addAll(customMediaInputs)
        return list
    }

    private fun getActiveSwitcherItem(): SwitcherInputItem? {
        return buildAllSwitcherItems().firstOrNull { it.id == activeSwitcherItemId }
    }

    private fun renderSwitcherGrid(
        uvcState: UvcCameraState? = if (::uvcSource.isInitialized) uvcSource.state.value else null
    ) {
        val grid = binding.switcherGridContainer
        grid.removeAllViews()

        val items = buildAllSwitcherItems(uvcState)
        val density = resources.displayMetrics.density
        val gapPx = (5 * density).toInt()
        val tileHeightPx = (68 * density).toInt()

        // Total slots = all sources + 1 final dashed '+' Add Source tile
        val totalSlots = items.size + 1
        val cols = 3
        val rowCount = (totalSlots + cols - 1) / cols

        for (r in 0 until rowCount) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (r < rowCount - 1) bottomMargin = gapPx
                }
            }
            for (c in 0 until cols) {
                val idx = r * cols + c
                val lp = LinearLayout.LayoutParams(0, tileHeightPx, 1f).apply {
                    if (c < cols - 1) marginEnd = gapPx
                }
                when {
                    idx < items.size -> rowLayout.addView(createSwitcherTileView(items[idx], lp))
                    idx == items.size -> rowLayout.addView(createAddSourceTileView(lp))
                    else -> rowLayout.addView(View(this).apply { layoutParams = lp })
                }
            }
            grid.addView(rowLayout)
        }
    }

    private fun createSwitcherTileView(
        item: SwitcherInputItem,
        lp: LinearLayout.LayoutParams
    ): FrameLayout {
        val density = resources.displayMetrics.density
        val isActive = item.id == activeSwitcherItemId

        val card = FrameLayout(this).apply {
            layoutParams = lp
            background = GradientDrawable().apply {
                cornerRadius = 6 * density
                setColor(ContextCompat.getColor(this@MainActivity, R.color.yolo_tile_bg))
                setStroke(
                    ((if (isActive) 2.5f else 1f) * density).toInt().coerceAtLeast(1),
                    if (isActive) ContextCompat.getColor(this@MainActivity, R.color.yolo_pink_bright)
                    else ContextCompat.getColor(this@MainActivity, R.color.yolo_divider)
                )
            }
            clipToOutline = true
            isClickable = true
            isFocusable = true
            setOnClickListener { switchToInputItem(item) }
        }

        // Thumbnail preview or clean vector icon fallback
        val thumb = sourceThumbnails[item.id]
        val ivThumb = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            if (thumb != null && !thumb.isRecycled) {
                setImageBitmap(thumb)
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = if (isActive) 0.95f else 0.78f
            } else {
                val iconRes = when (item.kind) {
                    SwitcherSourceKind.UVC_CAMERA -> R.drawable.ic_usb_cam
                    SwitcherSourceKind.PHONE_BACK, SwitcherSourceKind.PHONE_FRONT -> R.drawable.ic_videocam
                    SwitcherSourceKind.LOCAL_VIDEO -> R.drawable.ic_video_file
                    SwitcherSourceKind.LOCAL_PHOTO -> R.drawable.ic_photo_image
                    SwitcherSourceKind.SCREEN_CAPTURE -> R.drawable.ic_broadcast
                }
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.CENTER
                setPadding(0, (4 * density).toInt(), 0, (14 * density).toInt())
                setColorFilter(
                    ContextCompat.getColor(
                        this@MainActivity,
                        when {
                            isActive -> R.color.yolo_pink_soft
                            item.kind == SwitcherSourceKind.UVC_CAMERA -> R.color.accent_usb
                            item.kind == SwitcherSourceKind.LOCAL_VIDEO -> R.color.yolo_pink
                            item.kind == SwitcherSourceKind.LOCAL_PHOTO -> R.color.accent_success
                            else -> R.color.text_secondary
                        }
                    )
                )
            }
        }
        card.addView(ivThumb)

        // Bottom dark translucent scrim for crisp centered label (just like YoloBox Ultra!)
        val bottomScrim = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                (19 * density).toInt(),
                Gravity.BOTTOM
            )
            setBackgroundColor(0xB8090F1C.toInt())
        }
        card.addView(bottomScrim)

        // Top-left Tally / Source Type Badge
        val badgeText = when {
            isActive -> "PGM"
            item.kind == SwitcherSourceKind.LOCAL_VIDEO && item.durationMs > 0L -> formatMs(item.durationMs / 1000L)
            else -> item.kind.shortTag
        }
        val topLeftBadge = TextView(this).apply {
            text = badgeText
            textSize = 8f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 4 * density
                setColor(
                    if (isActive) ContextCompat.getColor(this@MainActivity, R.color.yolo_pink_bright)
                    else 0xA8111827.toInt()
                )
            }
            setPadding((4 * density).toInt(), (1 * density).toInt(), (4 * density).toInt(), (1 * density).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                setMargins((3 * density).toInt(), (3 * density).toInt(), 0, 0)
            }
        }
        card.addView(topLeftBadge)

        // Top-right Settings Gear Icon (matching YoloBox Ultra's gear icon on each input tile!)
        val gearBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_settings)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x990B1222.toInt())
            }
            val p = (3 * density).toInt()
            setPadding(p, p, p, p)
            layoutParams = FrameLayout.LayoutParams(
                (19 * density).toInt(),
                (19 * density).toInt(),
                Gravity.TOP or Gravity.END
            ).apply {
                setMargins(0, (3 * density).toInt(), (3 * density).toInt(), 0)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { showTileConfigDialog(item) }
        }
        card.addView(gearBtn)

        // Centered Bottom Input Label
        val labelView = TextView(this).apply {
            text = item.label
            textSize = 9.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            setPadding((4 * density).toInt(), 0, (4 * density).toInt(), (2 * density).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                (19 * density).toInt(),
                Gravity.BOTTOM
            )
        }
        card.addView(labelView)

        return card
    }

    private fun createAddSourceTileView(lp: LinearLayout.LayoutParams): FrameLayout {
        val density = resources.displayMetrics.density
        return FrameLayout(this).apply {
            layoutParams = lp
            setBackgroundResource(R.drawable.bg_yolo_add_tile)
            isClickable = true
            isFocusable = true
            setOnClickListener { showAddSourcePickerDialog() }

            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_add_plus)
                setColorFilter(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                layoutParams = FrameLayout.LayoutParams(
                    (26 * density).toInt(),
                    (26 * density).toInt(),
                    Gravity.CENTER
                ).apply {
                    bottomMargin = (5 * density).toInt()
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = "Tambah Input"
                textSize = 8.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                ).apply {
                    bottomMargin = (4 * density).toInt()
                }
            })
        }
    }

    // =========================================================================
    // SEAMLESS MULTI-SOURCE SWITCHER ENGINE (ZERO BLACK FLASH + CROSSFADE!)
    // =========================================================================
    private fun switchToInputItem(target: SwitcherInputItem) {
        val s = stream ?: return
        if (target.id == activeSwitcherItemId) {
            // Re-tapping an active Local Video toggles play/pause convenience
            if (target.kind == SwitcherSourceKind.LOCAL_VIDEO) {
                localVideoSource.togglePlayPause()
            }
            return
        }

        if (target.kind == SwitcherSourceKind.SCREEN_CAPTURE) {
            requestScreenCapture()
            return
        }

        val outgoingId = activeSwitcherItemId
        val outgoingWasVideo = currentCameraSource == CameraSourceType.LOCAL_VIDEO
        if (outgoingWasVideo) {
            videoResumePositions[outgoingId] = localVideoSource.getCurrentPositionMs()
        }

        // Snapshot outgoing frame for both tile thumbnail AND seamless crossfade dissolve!
        transitionJob?.cancel()
        transitionJob = lifecycleScope.launch {
            val capturedFrame = captureCurrentGlFrameSafe(timeoutMs = 110L)
            if (capturedFrame != null && !capturedFrame.isRecycled) {
                val thumb = Bitmap.createScaledBitmap(capturedFrame, 240, 135, true)
                sourceThumbnails[outgoingId] = thumb
            }

            val transType = mixerSettings.transitionType
            val durationMs = mixerSettings.transitionDurationMs.coerceIn(150, 1000)

            when (transType) {
                TransitionType.FADE -> {
                    if (capturedFrame != null && !capturedFrame.isRecycled) {
                        overlayManager.showTransitionBitmap(capturedFrame, 1.0f)
                    }
                    performUnderlyingSourceSwitch(s, target)
                    awaitIncomingFrameReady(target)
                    animateTransitionAlpha(from = 1.0f, to = 0.0f, durationMs = durationMs)
                    overlayManager.clearTransitionOverlay()
                }
                TransitionType.DIP_TO_BLACK -> {
                    val half = (durationMs / 2).coerceAtLeast(80)
                    overlayManager.showBlackTransition(0.0f)
                    animateTransitionAlpha(from = 0.0f, to = 1.0f, durationMs = half)
                    performUnderlyingSourceSwitch(s, target)
                    awaitIncomingFrameReady(target)
                    animateTransitionAlpha(from = 1.0f, to = 0.0f, durationMs = half)
                    overlayManager.clearTransitionOverlay()
                }
                TransitionType.CUT -> {
                    // Hold outgoing frame briefly during hardware switch to prevent black flicker!
                    if (capturedFrame != null && !capturedFrame.isRecycled) {
                        overlayManager.showTransitionBitmap(capturedFrame, 1.0f)
                    }
                    performUnderlyingSourceSwitch(s, target)
                    awaitIncomingFrameReady(target)
                    overlayManager.clearTransitionOverlay()
                }
            }

            // Refresh incoming tile thumbnail once live
            delay(250L)
            if (target.id == activeSwitcherItemId &&
                (target.kind == SwitcherSourceKind.UVC_CAMERA ||
                    target.kind == SwitcherSourceKind.PHONE_BACK ||
                    target.kind == SwitcherSourceKind.PHONE_FRONT)
            ) {
                captureTileThumbnailIfPossible(target.id)
            }
        }
    }

    private suspend fun captureCurrentGlFrameSafe(timeoutMs: Long): Bitmap? {
        val s = stream ?: return null
        if (!s.isOnPreview && !s.isStreaming) return null
        val deferred = CompletableDeferred<Bitmap?>()
        runCatching {
            s.getGlInterface().takePhoto { bmp ->
                deferred.complete(bmp)
            }
        }.onFailure {
            deferred.complete(null)
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    private suspend fun awaitIncomingFrameReady(target: SwitcherInputItem) {
        val waitBudgetMs = when (target.kind) {
            SwitcherSourceKind.LOCAL_PHOTO -> 140L
            SwitcherSourceKind.LOCAL_VIDEO -> 260L
            SwitcherSourceKind.PHONE_BACK, SwitcherSourceKind.PHONE_FRONT -> 220L
            SwitcherSourceKind.UVC_CAMERA -> 360L
            SwitcherSourceKind.SCREEN_CAPTURE -> 180L
        }
        val signal = pendingFirstFrameSignal
        if (signal != null) {
            withTimeoutOrNull(waitBudgetMs) { signal.await() }
        } else {
            delay(waitBudgetMs.coerceAtMost(180L))
        }
    }

    private suspend fun animateTransitionAlpha(from: Float, to: Float, durationMs: Int) {
        val steps = (durationMs / 16).coerceIn(6, 60)
        val stepDelay = (durationMs / steps).toLong().coerceAtLeast(12L)
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            // Smooth ease-in-out cubic curve
            val eased = if (t < 0.5f) 4f * t * t * t else 1f - Math.pow((-2.0 * t + 2.0), 3.0).toFloat() / 2f
            val alpha = from + (to - from) * eased
            overlayManager.updateTransitionAlpha(alpha)
            delay(stepDelay)
        }
        overlayManager.updateTransitionAlpha(to)
    }

    private fun performUnderlyingSourceSwitch(s: MultiDestinationStream, target: SwitcherInputItem) {
        try {
            pendingFirstFrameSignal = CompletableDeferred()
            val prevPipAllowed = isPipAllowedForCurrentSource()

            // Stop PiP camera before switching to Phone Camera to prevent Camera2 conflict
            if (target.kind == SwitcherSourceKind.PHONE_BACK || target.kind == SwitcherSourceKind.PHONE_FRONT) {
                pipManager.stopCamera()
            }

            // Restore microphone audio if leaving Screen Capture
            if (currentCameraSource == CameraSourceType.SCREEN_CAPTURE &&
                target.kind != SwitcherSourceKind.SCREEN_CAPTURE &&
                audioConfig.inputMode != AudioInputMode.MICROPHONE
            ) {
                audioConfig = audioConfig.copy(inputMode = AudioInputMode.MICROPHONE)
                repository.saveAudioConfig(audioConfig)
                s.changeAudioSource(microphoneSource)
            }

            when (target.kind) {
                SwitcherSourceKind.UVC_CAMERA -> {
                    val dev = getConnectedUvcDevices().firstOrNull { it.deviceId == target.usbDeviceId }
                    if (currentCameraSource != CameraSourceType.USB_UVC) {
                        isFlashlightOn = false
                        s.changeVideoSource(uvcSource)
                    }
                    if (dev != null) {
                        activeUvcDeviceId = dev.deviceId
                        uvcSource.selectUsbDevice(dev)
                    } else {
                        uvcSource.refreshDeviceList()
                    }
                    currentCameraSource = CameraSourceType.USB_UVC
                    s.getGlInterface().setForceRender(false)
                }

                SwitcherSourceKind.PHONE_BACK -> {
                    if (currentCameraSource != CameraSourceType.PHONE_BACK &&
                        currentCameraSource != CameraSourceType.PHONE_FRONT
                    ) {
                        s.changeVideoSource(camera2Source)
                    }
                    if (camera2Source.getCameraFacing() != CameraHelper.Facing.BACK) {
                        camera2Source.switchCamera()
                    }
                    currentCameraSource = CameraSourceType.PHONE_BACK
                    s.getGlInterface().setForceRender(false)
                }

                SwitcherSourceKind.PHONE_FRONT -> {
                    isFlashlightOn = false
                    if (currentCameraSource != CameraSourceType.PHONE_BACK &&
                        currentCameraSource != CameraSourceType.PHONE_FRONT
                    ) {
                        s.changeVideoSource(camera2Source)
                    }
                    if (camera2Source.getCameraFacing() != CameraHelper.Facing.FRONT) {
                        camera2Source.switchCamera()
                    }
                    currentCameraSource = CameraSourceType.PHONE_FRONT
                    s.getGlInterface().setForceRender(false)
                }

                SwitcherSourceKind.LOCAL_VIDEO -> {
                    isFlashlightOn = false
                    val uri = target.mediaUri?.let { Uri.parse(it) }
                    if (uri != null) {
                        val vol = computeEffectiveVideoVolume(target)
                        val resumePos = videoResumePositions[target.id] ?: 0
                        localVideoSource.configureMedia(
                            uri = uri,
                            loop = target.loopVideo,
                            volumeLevel = vol,
                            resumePositionMs = resumePos
                        )
                        if (currentCameraSource != CameraSourceType.LOCAL_VIDEO) {
                            s.changeVideoSource(localVideoSource)
                        }
                        currentCameraSource = CameraSourceType.LOCAL_VIDEO
                        // Keep encoder supplied with frames even if user pauses the video!
                        s.getGlInterface().setForceRender(true, videoConfig.fps)
                    }
                }

                SwitcherSourceKind.LOCAL_PHOTO -> {
                    isFlashlightOn = false
                    val uri = target.mediaUri?.let { Uri.parse(it) }
                    if (uri != null) {
                        localPhotoSource.setPhoto(uri, target.scaleMode)
                        if (currentCameraSource != CameraSourceType.LOCAL_PHOTO) {
                            s.changeVideoSource(localPhotoSource)
                        } else {
                            // Instant hot-swap between two photos
                            pendingFirstFrameSignal?.complete(Unit)
                        }
                        currentCameraSource = CameraSourceType.LOCAL_PHOTO
                        s.getGlInterface().setForceRender(true, videoConfig.fps)
                    }
                }

                SwitcherSourceKind.SCREEN_CAPTURE -> Unit
            }

            activeSwitcherItemId = target.id
            syncCameraOrientationToDisplay()
            applyAudioMixerDsp()

            val newPipAllowed = isPipAllowedForCurrentSource()
            if (pipConfig.enabled && prevPipAllowed != newPipAllowed) {
                applyOverlaysToGl()
            }

            updateCameraInputBadge()
            renderSwitcherGrid()
            if (::rightPanel.isInitialized &&
                (rightPanel.activeTab == YoloPanelTab.SWITCHER || rightPanel.activeTab == YoloPanelTab.AUDIO)
            ) {
                rightPanel.refresh()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed switching to ${target.label}", e)
            Toast.makeText(this, "Gagal beralih ke ${target.label}: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // =========================================================================
    // ADD / CONFIGURE LOCAL VIDEO, PHOTO & SWITCHER SOURCES
    // =========================================================================
    private fun showAddSourcePickerDialog() {
        val options = arrayOf(
            "🎬  Tambah Video Lokal (MP4 / MOV / MKV)",
            "🖼️  Tambah Foto / Gambar (JPG / PNG / WebP)",
            "🔌  Scan / Refresh Kamera USB (UVC / HDMI Capture)",
            "📱  Screen Capture (Live Game / Layar HP)"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Tambah Sumber Input Switcher")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> videoPickerLauncher.launch(arrayOf("video/*"))
                    1 -> photoPickerLauncher.launch(arrayOf("image/*"))
                    2 -> {
                        if (::uvcSource.isInitialized) {
                            uvcSource.refreshDeviceList()
                            if (uvcSource.state.value.activeDevice != null && currentCameraSource == CameraSourceType.USB_UVC) {
                                uvcSource.reconnectActiveDevice()
                            }
                        }
                        renderSwitcherGrid()
                        updateUsbCountBadge()
                        val cnt = getConnectedUvcDevices().size
                        Toast.makeText(
                            this,
                            if (cnt > 0) "$cnt kamera USB UVC terdeteksi di switcher"
                            else "Tidak ada kamera USB UVC terdeteksi — cek kabel OTG",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    3 -> {
                        showScreenCaptureTile = true
                        renderSwitcherGrid()
                        requestScreenCapture()
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun addLocalVideoInput(uri: Uri) {
        val index = customMediaInputs.count { it.kind == SwitcherSourceKind.LOCAL_VIDEO } + 1
        val fallbackLabel = "VIDEO-$index"
        lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                MediaThumbnailHelper.extractVideoInfo(this@MainActivity, uri, fallbackLabel)
            }
            val item = SwitcherInputItem(
                label = info.displayName,
                kind = SwitcherSourceKind.LOCAL_VIDEO,
                mediaUri = uri.toString(),
                loopVideo = true,
                videoVolumePercent = 100,
                scaleMode = MediaScaleMode.FIT,
                durationMs = info.durationMs,
                isRemovable = true
            )
            info.thumbnail?.let { sourceThumbnails[item.id] = it }
            customMediaInputs.add(item)
            repository.saveMediaInputs(customMediaInputs)
            renderSwitcherGrid()
            Toast.makeText(this@MainActivity, "Video ditambahkan: ${item.label} (tap untuk switch)", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addLocalPhotoInput(uri: Uri) {
        val index = customMediaInputs.count { it.kind == SwitcherSourceKind.LOCAL_PHOTO } + 1
        val fallbackLabel = "FOTO-$index"
        lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                MediaThumbnailHelper.extractPhotoInfo(this@MainActivity, uri, fallbackLabel)
            }
            val item = SwitcherInputItem(
                label = info.displayName,
                kind = SwitcherSourceKind.LOCAL_PHOTO,
                mediaUri = uri.toString(),
                scaleMode = MediaScaleMode.FIT,
                isRemovable = true
            )
            info.thumbnail?.let { sourceThumbnails[item.id] = it }
            customMediaInputs.add(item)
            repository.saveMediaInputs(customMediaInputs)
            renderSwitcherGrid()
            Toast.makeText(this@MainActivity, "Foto ditambahkan: ${item.label} (tap untuk switch)", Toast.LENGTH_SHORT).show()
        }
    }

    private fun preloadSavedMediaThumbnails() {
        if (customMediaInputs.isEmpty()) return
        lifecycleScope.launch(Dispatchers.IO) {
            customMediaInputs.forEach { item ->
                val uriStr = item.mediaUri ?: return@forEach
                val uri = Uri.parse(uriStr)
                val info = when (item.kind) {
                    SwitcherSourceKind.LOCAL_VIDEO -> MediaThumbnailHelper.extractVideoInfo(this@MainActivity, uri, item.label)
                    SwitcherSourceKind.LOCAL_PHOTO -> MediaThumbnailHelper.extractPhotoInfo(this@MainActivity, uri, item.label)
                    else -> null
                }
                info?.thumbnail?.let { sourceThumbnails[item.id] = it }
            }
            withContext(Dispatchers.Main) {
                if (!isDestroyed) renderSwitcherGrid()
            }
        }
    }

    private fun showTileConfigDialog(item: SwitcherInputItem) {
        when (item.kind) {
            SwitcherSourceKind.UVC_CAMERA -> {
                rightPanel.selectTab(YoloPanelTab.SETTINGS)
                Toast.makeText(this, "Atur resolusi & sensor ${item.label} di panel kanan", Toast.LENGTH_SHORT).show()
            }
            SwitcherSourceKind.PHONE_BACK, SwitcherSourceKind.PHONE_FRONT -> {
                rightPanel.selectTab(YoloPanelTab.SWITCHER)
            }
            SwitcherSourceKind.LOCAL_VIDEO -> {
                val actions = mutableListOf(
                    "Ganti Nama Input",
                    if (item.loopVideo) "Matikan Loop Video" else "Aktifkan Loop Video",
                    "Kontrol Play / Seek di Panel Kanan",
                    "Hapus dari Switcher"
                )
                MaterialAlertDialogBuilder(this)
                    .setTitle("Video: ${item.label}")
                    .setItems(actions.toTypedArray()) { _, which ->
                        when (which) {
                            0 -> promptRenameInput(item)
                            1 -> {
                                val updated = item.copy(loopVideo = !item.loopVideo)
                                updateCustomMediaItem(updated)
                                if (activeSwitcherItemId == item.id) {
                                    localVideoSource.setLooping(updated.loopVideo)
                                }
                            }
                            2 -> rightPanel.selectTab(YoloPanelTab.SWITCHER)
                            3 -> removeCustomMediaItem(item)
                        }
                    }
                    .show()
            }
            SwitcherSourceKind.LOCAL_PHOTO -> {
                val nextMode = if (item.scaleMode == MediaScaleMode.FIT) MediaScaleMode.FILL_CROP else MediaScaleMode.FIT
                val actions = arrayOf(
                    "Ganti Nama Input",
                    "Ubah Skala ke: ${nextMode.label}",
                    "Hapus dari Switcher"
                )
                MaterialAlertDialogBuilder(this)
                    .setTitle("Foto: ${item.label}")
                    .setItems(actions) { _, which ->
                        when (which) {
                            0 -> promptRenameInput(item)
                            1 -> {
                                val updated = item.copy(scaleMode = nextMode)
                                updateCustomMediaItem(updated)
                                if (activeSwitcherItemId == item.id) {
                                    localPhotoSource.setScaleMode(nextMode)
                                }
                            }
                            2 -> removeCustomMediaItem(item)
                        }
                    }
                    .show()
            }
            SwitcherSourceKind.SCREEN_CAPTURE -> {
                val actions = arrayOf("Hapus Tile Screen Capture")
                MaterialAlertDialogBuilder(this)
                    .setTitle("Screen Capture")
                    .setItems(actions) { _, _ ->
                        showScreenCaptureTile = false
                        if (activeSwitcherItemId == ID_SCREEN_CAPTURE) {
                            buildAllSwitcherItems().firstOrNull()?.let { switchToInputItem(it) }
                        } else {
                            renderSwitcherGrid()
                        }
                    }
                    .show()
            }
        }
    }

    private fun promptRenameInput(item: SwitcherInputItem) {
        val et = EditText(this).apply { setText(item.label) }
        MaterialAlertDialogBuilder(this)
            .setTitle("Ganti Nama Sumber")
            .setView(et)
            .setPositiveButton("Simpan") { _, _ ->
                val newName = et.text.toString().trim().take(18)
                if (newName.isNotEmpty()) {
                    updateCustomMediaItem(item.copy(label = newName))
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun updateCustomMediaItem(updated: SwitcherInputItem) {
        val idx = customMediaInputs.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            customMediaInputs[idx] = updated
            repository.saveMediaInputs(customMediaInputs)
            renderSwitcherGrid()
            updateCameraInputBadge()
        }
    }

    private fun removeCustomMediaItem(item: SwitcherInputItem) {
        customMediaInputs.removeAll { it.id == item.id }
        sourceThumbnails.remove(item.id)
        videoResumePositions.remove(item.id)
        repository.saveMediaInputs(customMediaInputs)
        if (activeSwitcherItemId == item.id) {
            buildAllSwitcherItems().firstOrNull()?.let { switchToInputItem(it) }
        } else {
            renderSwitcherGrid()
        }
    }

    // =========================================================================
    // AUDIO MIXER DSP & AFV (AUDIO FOLLOW VIDEO)
    // =========================================================================
    private fun computeEffectiveVideoVolume(item: SwitcherInputItem? = getActiveSwitcherItem()): Float {
        if (!mixerSettings.programEnabled || !mixerSettings.videoAudioEnabled) return 0f
        if (mixerSettings.afvEnabled && currentCameraSource != CameraSourceType.LOCAL_VIDEO) return 0f
        val pgmGain = SwitcherMixerSettings.dbToLinearGain(mixerSettings.programGainDb)
        val vidGain = SwitcherMixerSettings.dbToLinearGain(mixerSettings.videoAudioGainDb)
        val monGain = SwitcherMixerSettings.dbToLinearGain(mixerSettings.monitorGainDb)
        val itemVol = (item?.videoVolumePercent ?: 100) / 100f
        return (pgmGain * vidGain * monGain * itemVol).coerceIn(0f, 1f)
    }

    private fun applyAudioMixerDsp() {
        if (::audioMonitor.isInitialized) {
            audioMonitor.applyMixerSettings(mixerSettings, audioConfig.sampleRate)
        }
        if (::microphoneSource.isInitialized) {
            val shouldMuteMic = !mixerSettings.programEnabled || !mixerSettings.micEnabled
            if (shouldMuteMic && !microphoneSource.isMuted()) {
                microphoneSource.mute()
            } else if (!shouldMuteMic && microphoneSource.isMuted()) {
                microphoneSource.unMute()
            }
        }
        if (::localVideoSource.isInitialized) {
            localVideoSource.setVolume(computeEffectiveVideoVolume())
        }
    }

    // =========================================================================
    // RIGHT YOLOBOX PANEL INITIALIZATION
    // =========================================================================
    private fun initYoloRightPanel() {
        val tabMap = mapOf(
            YoloPanelTab.SWITCHER to Triple(binding.tabBtnSwitcher, binding.ivTabSwitcher, binding.indTabSwitcher),
            YoloPanelTab.OVERLAY to Triple(binding.tabBtnOverlay, binding.ivTabOverlay, binding.indTabOverlay),
            YoloPanelTab.PLATFORMS to Triple(binding.tabBtnPlatforms, binding.ivTabPlatforms, binding.indTabPlatforms),
            YoloPanelTab.SETTINGS to Triple(binding.tabBtnSettings, binding.ivTabSettings, binding.indTabSettings),
            YoloPanelTab.AUDIO to Triple(binding.tabBtnAudio, binding.ivTabAudio, binding.indTabAudio)
        )
        rightPanel = YoloRightPanelController(
            context = this,
            tvHeaderTitle = binding.tvRightPanelTitle,
            btnHeaderAction = binding.btnRightPanelAction,
            contentScroll = binding.rightPanelScroll,
            contentContainer = binding.rightPanelContent,
            tabButtons = tabMap,
            host = object : YoloRightPanelController.Host {
                override fun getActiveSwitcherItem() = this@MainActivity.getActiveSwitcherItem()
                override fun getSwitcherItems() = buildAllSwitcherItems()
                override fun getCurrentCameraSource() = currentCameraSource
                override fun getUvcState() = if (::uvcSource.isInitialized) uvcSource.state.value else null
                override fun getUvcSource() = if (::uvcSource.isInitialized) uvcSource else null
                override fun getVideoPlaybackState() =
                    if (::localVideoSource.isInitialized) localVideoSource.playbackState.value else LocalVideoPlaybackState()
                override fun getMixerSettings() = mixerSettings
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

                override fun onUpdateMixerSettings(settings: SwitcherMixerSettings) {
                    mixerSettings = settings
                    repository.saveSwitcherSettings(settings)
                    applyAudioMixerDsp()
                    updateResolutionAndTransitionPills()
                }

                override fun onToggleMuteAllAudio() {
                    mixerSettings = mixerSettings.copy(programEnabled = !mixerSettings.programEnabled)
                    repository.saveSwitcherSettings(mixerSettings)
                    applyAudioMixerDsp()
                    Toast.makeText(
                        this@MainActivity,
                        if (mixerSettings.programEnabled) "Audio Program Aktif" else "Audio Program Dimute",
                        Toast.LENGTH_SHORT
                    ).show()
                }

                override fun onAddVideoSource() = videoPickerLauncher.launch(arrayOf("video/*"))
                override fun onAddPhotoSource() = photoPickerLauncher.launch(arrayOf("image/*"))
                override fun onVideoPlayPause() {
                    if (::localVideoSource.isInitialized) localVideoSource.togglePlayPause()
                }
                override fun onVideoRestart() {
                    if (::localVideoSource.isInitialized) localVideoSource.restart()
                }
                override fun onVideoSeek(positionMs: Long) {
                    if (::localVideoSource.isInitialized) localVideoSource.seekTo(positionMs)
                }
                override fun onVideoLoopToggle(loop: Boolean) {
                    if (::localVideoSource.isInitialized) localVideoSource.setLooping(loop)
                    getActiveSwitcherItem()?.takeIf { it.kind == SwitcherSourceKind.LOCAL_VIDEO }?.let {
                        updateCustomMediaItem(it.copy(loopVideo = loop))
                    }
                }
                override fun onUpdateActiveMediaScaleMode(mode: MediaScaleMode) {
                    if (::localPhotoSource.isInitialized) localPhotoSource.setScaleMode(mode)
                    getActiveSwitcherItem()?.takeIf { it.kind == SwitcherSourceKind.LOCAL_PHOTO }?.let {
                        updateCustomMediaItem(it.copy(scaleMode = mode))
                    }
                }

                override fun onRefreshUsbDevices() {
                    if (::uvcSource.isInitialized) {
                        if (currentCameraSource == CameraSourceType.USB_UVC && uvcSource.state.value.activeDevice != null) {
                            uvcSource.reconnectActiveDevice()
                        } else {
                            uvcSource.refreshDeviceList()
                        }
                    }
                    renderSwitcherGrid()
                    updateUsbCountBadge()
                }

                override fun onSelectUsbDevice(device: UsbDevice) {
                    val uvcItem = buildAllSwitcherItems().firstOrNull {
                        it.kind == SwitcherSourceKind.UVC_CAMERA && it.usbDeviceId == device.deviceId
                    }
                    if (uvcItem != null) {
                        switchToInputItem(uvcItem)
                    } else if (::uvcSource.isInitialized) {
                        uvcSource.selectUsbDevice(device)
                    }
                }

                override fun onSelectUvcResolution(option: UvcResolutionOption) {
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
                    videoConfig = videoConfig.copy(mirrorHorizontal = horizontal, mirrorVertical = vertical)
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
                            Toast.makeText(this@MainActivity, "YouTube Live siap! Stream Key terisi.", Toast.LENGTH_LONG).show()
                            rightPanel.refresh()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, "Gagal YouTube Live: ${err.message}", Toast.LENGTH_LONG).show()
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
                        runCatching { facebookNativeLoginLauncher.launch(nativeIntent) }
                            .onFailure { onStartFacebookWebLogin(appId) }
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

                override fun onCreateFacebookLive(title: String, description: String, privacyValue: String) {
                    Toast.makeText(this@MainActivity, "Membuat siaran Facebook Live...", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val res = oauthManager.createFacebookLiveVideo(facebookOAuth, title, description, privacyValue)
                        res.onSuccess { created ->
                            upsertPlatformDestination(
                                platform = PlatformType.FACEBOOK,
                                name = "Facebook: ${created.broadcastTitle.take(22)}",
                                serverUrl = created.serverUrl,
                                streamKey = created.streamKey
                            )
                            Toast.makeText(this@MainActivity, "Facebook Live siap! Stream Key terisi.", Toast.LENGTH_LONG).show()
                            rightPanel.refresh()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, "Gagal Facebook Live: ${err.message}", Toast.LENGTH_LONG).show()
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

                override fun onPickLogoFromGallery() = logoPickerLauncher.launch(arrayOf("image/*"))
                override fun onAdjustScore(teamA: Int, teamB: Int) = adjustScore(teamA, teamB)
                override fun onToggleScoreTimer() = toggleScoreTimer()
                override fun onResetScoreboardTimer() = updateQuickScoreboardTexts()

                override fun onSelectFilterPreset(preset: VideoFilterPreset) {
                    overlayState = overlayState.copy(filterPreset = preset)
                    applyOverlaysToGl()
                }

                override fun onUpdateAudioConfig(config: AudioEncoderConfig, requiresRestart: Boolean) {
                    audioConfig = config
                    repository.saveAudioConfig(config)
                    audioMonitor.setStereoMode(config.stereo)
                    if (requiresRestart && stream?.isStreaming != true) {
                        prepareEncodersAndStartPreview()
                    }
                }

                override fun onSelectAudioDevice(device: AudioDeviceInfo?, label: String) {
                    if (::microphoneSource.isInitialized) microphoneSource.setPreferredDevice(device)
                    audioConfig = audioConfig.copy(preferredDeviceId = device?.id ?: -1, preferredDeviceName = label)
                    repository.saveAudioConfig(audioConfig)
                }

                override fun onSelectAudioInputMode(mode: AudioInputMode) {
                    audioConfig = audioConfig.copy(inputMode = mode)
                    repository.saveAudioConfig(audioConfig)
                    applyAudioInputMode(mode)
                }

                override fun onUpdateVideoConfig(config: VideoEncoderConfig, requiresPrepare: Boolean) {
                    videoConfig = config
                    repository.saveVideoConfig(config)
                    updateResolutionAndTransitionPills()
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

    // =========================================================================
    // CLICK LISTENERS, MONITOR CONTROLS & LOGO DRAG
    // =========================================================================
    private fun setupClickListeners() {
        binding.stereoVuMeter.setOnClickListener { rightPanel.selectTab(YoloPanelTab.AUDIO) }
        binding.tvResolutionPill.setOnClickListener { rightPanel.selectTab(YoloPanelTab.SETTINGS) }
        binding.tvUsbCountBadge.setOnClickListener { rightPanel.selectTab(YoloPanelTab.SETTINGS) }
        binding.tvCameraInputBadge.setOnClickListener { rightPanel.selectTab(YoloPanelTab.SWITCHER) }

        binding.tvTransitionPill.setOnClickListener {
            val all = TransitionType.entries
            val next = all[(all.indexOf(mixerSettings.transitionType) + 1) % all.size]
            mixerSettings = mixerSettings.copy(transitionType = next)
            repository.saveSwitcherSettings(mixerSettings)
            updateResolutionAndTransitionPills()
            Toast.makeText(this, "Transisi: ${next.label}", Toast.LENGTH_SHORT).show()
            if (rightPanel.activeTab == YoloPanelTab.SWITCHER) rightPanel.refresh()
        }

        binding.btnGoLive.setOnClickListener { toggleGoLive() }
        binding.btnRecordToggle.setOnClickListener { toggleLocalRecording() }
        binding.btnSnapshot.setOnClickListener { captureSnapshot() }
        binding.btnQuickVideoMute.setOnClickListener { toggleVideoMute() }
        binding.btnFullscreenToggle.setOnClickListener { toggleFullscreenProgram() }

        binding.btnVideoPlayPause.setOnClickListener {
            if (::localVideoSource.isInitialized) localVideoSource.togglePlayPause()
        }
        binding.btnVideoRestart.setOnClickListener {
            if (::localVideoSource.isInitialized) localVideoSource.restart()
        }

        binding.btnQuickTeamAPlus.setOnClickListener { adjustScore(teamA = +1, teamB = 0) }
        binding.btnQuickTeamAMinus.setOnClickListener { adjustScore(teamA = -1, teamB = 0) }
        binding.btnQuickTeamBPlus.setOnClickListener { adjustScore(teamA = 0, teamB = +1) }
        binding.btnQuickTeamBMinus.setOnClickListener { adjustScore(teamA = 0, teamB = -1) }
        binding.btnQuickTimerToggle.setOnClickListener { toggleScoreTimer() }

        setupPreviewLogoDrag()
    }

    private fun toggleFullscreenProgram() {
        isFullscreenProgram = !isFullscreenProgram
        val vis = if (isFullscreenProgram) View.GONE else View.VISIBLE
        binding.switcherGridScroll.visibility = vis
        binding.leftGridDivider.visibility = vis
        binding.rightColumnDivider.visibility = vis
        binding.rightControlColumn.visibility = vis

        val pmLp = binding.programMonitorContainer.layoutParams as LinearLayout.LayoutParams
        pmLp.weight = if (isFullscreenProgram) 100f else 56f
        binding.programMonitorContainer.layoutParams = pmLp
        applyResponsiveSplitOrientation(resources.configuration.orientation)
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
                    val bx = bounds[0]; val by = bounds[1]; val bw = bounds[2]; val bh = bounds[3]
                    val pad = 8f
                    if (touchXPct in (bx - pad)..(bx + bw + pad) && touchYPct in (by - pad)..(by + bh + pad)) {
                        isDraggingLogo = true
                        logoDragOffsetX = touchXPct - bx
                        logoDragOffsetY = touchYPct - by
                        true
                    } else false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isDraggingLogo) return@setOnTouchListener false
                    val bounds = overlayManager.getLogoBoundsPercent()
                    val bw = bounds?.get(2) ?: overlayState.logoOverlay.scalePercent.toFloat()
                    val bh = bounds?.get(3) ?: 12f
                    val newX = (touchXPct - logoDragOffsetX).coerceIn(0f, (100f - bw).coerceAtLeast(0f))
                    val newY = (touchYPct - logoDragOffsetY).coerceIn(0f, (100f - bh).coerceAtLeast(0f))
                    val updatedLogo = overlayState.logoOverlay.copy(useCustomPosition = true, xPercent = newX, yPercent = newY)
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

    // =========================================================================
    // SCREEN CAPTURE, STREAMING, RECORDING, SNAPSHOT, OAUTH
    // =========================================================================
    private fun requestScreenCapture() {
        val projectionMgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(projectionMgr.createScreenCaptureIntent())
    }

    private fun activateScreenCapture(resultCode: Int, data: Intent) {
        val s = stream ?: return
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
                activeSwitcherItemId = ID_SCREEN_CAPTURE
                showScreenCaptureTile = true
                s.getGlInterface().setForceRender(false)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    audioConfig.inputMode != AudioInputMode.MICROPHONE
                ) {
                    applyAudioInputMode(audioConfig.inputMode)
                }

                applyOverlaysToGl()
                updateCameraInputBadge()
                renderSwitcherGrid()
                Toast.makeText(this@MainActivity, "Screen Capture aktif di Program!", Toast.LENGTH_LONG).show()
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
                AudioInputMode.MICROPHONE -> s.changeAudioSource(microphoneSource)
                AudioInputMode.MIX_MIC_AND_GAME -> {
                    val proj = mediaProjection
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && proj != null) {
                        s.changeAudioSource(MixAudioSource(proj))
                    } else {
                        Toast.makeText(this, "Aktifkan Screen Capture terlebih dahulu", Toast.LENGTH_SHORT).show()
                    }
                }
                AudioInputMode.INTERNAL_GAME_ONLY -> {
                    val proj = mediaProjection
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && proj != null) {
                        s.changeAudioSource(InternalAudioSource(proj))
                    } else {
                        Toast.makeText(this, "Aktifkan Screen Capture terlebih dahulu", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed switching audio source mode $mode", e)
        }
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
            rightPanel.selectTab(YoloPanelTab.PLATFORMS)
            return
        }

        if (!isStreamPrepared) prepareEncodersAndStartPreview()

        liveStartTimestampMs = System.currentTimeMillis()
        enabledList.forEach { dest -> s.startDestination(dest) }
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
            binding.btnRecordToggle.text = "● REC"
            binding.btnRecordToggle.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            if (!s.isStreaming && currentCameraSource != CameraSourceType.SCREEN_CAPTURE) {
                LiveStreamService.stop(this)
            }
            Toast.makeText(this, "Rekaman MP4 disimpan ke Movies/StreamFiLive", Toast.LENGTH_LONG).show()
            return
        }

        if (!isStreamPrepared) prepareEncodersAndStartPreview()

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
                            binding.btnRecordToggle.setTextColor(ContextCompat.getColor(this, R.color.accent_live))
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
                            binding.btnRecordToggle.text = "● REC"
                            binding.btnRecordToggle.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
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
            if (bitmap != null) saveBitmapToGallery(bitmap)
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
                runOnUiThread { Toast.makeText(this, "Snapshot tersimpan: $name", Toast.LENGTH_SHORT).show() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Snapshot save error", e)
        }
    }

    private fun toggleVideoMute() {
        val s = stream ?: return
        isVideoMuted = !isVideoMuted
        if (isVideoMuted) s.getGlInterface().muteVideo() else s.getGlInterface().unMuteVideo()
        binding.btnQuickVideoMute.setImageResource(
            if (isVideoMuted) R.drawable.ic_videocam_off else R.drawable.ic_videocam
        )
        Toast.makeText(this, if (isVideoMuted) "Video Program Disembunyikan" else "Video Program Aktif", Toast.LENGTH_SHORT).show()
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

    private fun toggleScoreTimer() {
        val sb = overlayState.scoreboard
        overlayState = overlayState.copy(scoreboard = sb.copy(timerRunning = !sb.timerRunning))
        updateQuickScoreboardTexts()
    }

    private fun updateQuickScoreboardVisibility() {
        binding.quickScoreboardBar.visibility = if (overlayState.scoreboard.enabled) View.VISIBLE else View.GONE
        updateQuickScoreboardTexts()
    }

    private fun updateQuickScoreboardTexts() {
        val sb = overlayState.scoreboard
        binding.btnQuickTeamAPlus.text = "${sb.teamAName.take(4)}+1"
        binding.btnQuickTeamBPlus.text = "${sb.teamBName.take(4)}+1"
        binding.tvQuickScore.text = "${sb.teamAScore}-${sb.teamBScore}"
        val icon = if (sb.timerRunning) "⏸" else "▶"
        binding.btnQuickTimerToggle.text = "$icon ${formatMs(sb.timerSeconds.toLong())}"
    }

    private fun applyPreferredAudioDeviceFromConfig() {
        if (audioConfig.preferredDeviceId == -1) return
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val match = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.id == audioConfig.preferredDeviceId }
        microphoneSource.setPreferredDevice(match)
    }

    // =========================================================================
    // OAUTH HANDLERS
    // =========================================================================
    private fun handleOAuthCallbackUri(uri: Uri) {
        val path = uri.path ?: ""
        when {
            uri.scheme == "com.streamfi.live" || path.startsWith("/youtube") -> {
                lifecycleScope.launch {
                    val res = oauthManager.handleYouTubeCallback(uri, youtubeOAuth.clientId)
                    res.onSuccess { updated ->
                        youtubeOAuth = updated
                        repository.saveOAuthConfig(OAUTH_YOUTUBE, updated)
                        Toast.makeText(this@MainActivity, "YouTube terhubung: ${updated.accountName}", Toast.LENGTH_LONG).show()
                        rightPanel.selectTab(YoloPanelTab.PLATFORMS)
                    }.onFailure { err ->
                        Toast.makeText(this@MainActivity, "Login YouTube gagal: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            path.startsWith("/facebook") -> handleFacebookTokenCallbackUrl(uri.toString())
        }
    }

    private fun handleFacebookTokenCallbackUrl(url: String) {
        lifecycleScope.launch {
            val res = oauthManager.handleFacebookTokenUrl(url, facebookOAuth.clientId)
            res.onSuccess { updated ->
                facebookOAuth = updated
                repository.saveOAuthConfig(OAUTH_FACEBOOK, updated)
                Toast.makeText(this@MainActivity, "Facebook terhubung: ${updated.accountName}", Toast.LENGTH_LONG).show()
                rightPanel.selectTab(YoloPanelTab.PLATFORMS)
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "Login Facebook gagal: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startNativeGoogleYouTubeLogin() {
        val requestedScopes = listOf(
            Scope("https://www.googleapis.com/auth/youtube"),
            Scope("https://www.googleapis.com/auth/youtube.force-ssl")
        )
        val request = AuthorizationRequest.builder().setRequestedScopes(requestedScopes).build()
        Identity.getAuthorizationClient(this)
            .authorize(request)
            .addOnSuccessListener { authResult ->
                if (authResult.hasResolution()) {
                    authResult.pendingIntent?.let { pi ->
                        googleNativeAuthLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                    }
                } else {
                    handleNativeGoogleAccessToken(authResult.accessToken)
                }
            }
            .addOnFailureListener { err ->
                Toast.makeText(this, "Google Account Picker gagal: ${err.message}", Toast.LENGTH_LONG).show()
            }
    }

    private fun handleNativeGoogleAccessToken(accessToken: String?) {
        if (accessToken.isNullOrBlank()) return
        lifecycleScope.launch {
            val res = oauthManager.completeYouTubeLoginWithToken(accessToken, youtubeOAuth.clientId)
            res.onSuccess { updated ->
                youtubeOAuth = updated
                repository.saveOAuthConfig(OAUTH_YOUTUBE, updated)
                Toast.makeText(this@MainActivity, "YouTube terhubung: ${updated.accountName}", Toast.LENGTH_LONG).show()
                rightPanel.selectTab(YoloPanelTab.PLATFORMS)
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "Gagal YouTube: ${err.message}", Toast.LENGTH_LONG).show()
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
                name = name, serverUrl = serverUrl, streamKey = streamKey, enabled = true
            )
        } else {
            destinations.add(
                StreamDestination(name = name, platform = platform, serverUrl = serverUrl, streamKey = streamKey, enabled = true)
            )
        }
        repository.saveDestinations(destinations)
        renderPlatformBadges()
    }

    // =========================================================================
    // STREAM EVENTS, TELEMETRY & UI BADGES
    // =========================================================================
    override fun onDestinationStateChanged(destinationId: String, state: ConnectionState, error: String?) {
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
            if (::rightPanel.isInitialized && rightPanel.activeTab == YoloPanelTab.PLATFORMS) {
                rightPanel.refresh()
            }

            if (state == ConnectionState.ERROR) {
                val dest = destinations.firstOrNull { it.id == destinationId }
                if (dest != null && dest.enabled && videoConfig.autoReconnect &&
                    dest.reconnectAttempt < 5 && liveStartTimestampMs > 0L
                ) {
                    scheduleReconnect(dest)
                } else if (dest != null) {
                    Toast.makeText(this, "${dest.name} gagal: ${error ?: "Putus"}", Toast.LENGTH_SHORT).show()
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
            destinations[idx] = dest.copy(state = ConnectionState.RECONNECTING, reconnectAttempt = attempt)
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

    private fun getConnectedUvcDevices(
        uvcState: UvcCameraState? = if (::uvcSource.isInitialized) uvcSource.state.value else null
    ): List<UsbDevice> {
        val byId = LinkedHashMap<Int, UsbDevice>()
        uvcState?.connectedDevices?.forEach { byId[it.deviceId] = it }
        val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager
        usbManager?.deviceList?.values?.forEach { dev ->
            if (CustomUvcVideoSource.isUvcVideoDevice(dev)) {
                byId.putIfAbsent(dev.deviceId, dev)
            }
        }
        return byId.values.sortedBy { it.deviceId }
    }

    private fun captureTileThumbnailIfPossible(itemId: String) {
        val s = stream ?: return
        if (!s.isOnPreview && !s.isStreaming) return
        runCatching {
            s.getGlInterface().takePhoto { bmp ->
                if (bmp != null && !bmp.isRecycled) {
                    val thumb = Bitmap.createScaledBitmap(bmp, 240, 135, true)
                    sourceThumbnails[itemId] = thumb
                    runOnUiThread {
                        if (!isDestroyed) renderSwitcherGrid()
                    }
                }
            }
        }
    }

    private fun updateResolutionAndTransitionPills() {
        val shortRes = when (videoConfig.resolutionPreset) {
            OutputResolutionPreset.SD_480P -> "480p"
            OutputResolutionPreset.HD_720P -> "720p"
            OutputResolutionPreset.FHD_1080P -> "1080p"
            OutputResolutionPreset.QHD_1440P -> "1440p"
        }
        binding.tvResolutionPill.text = "$shortRes ▾"
        binding.tvTransitionPill.text = mixerSettings.transitionType.shortLabel
    }

    private fun updateUsbCountBadge(
        uvcState: UvcCameraState? = if (::uvcSource.isInitialized) uvcSource.state.value else null
    ) {
        val count = getConnectedUvcDevices(uvcState).size
        binding.tvUsbCountBadge.text = "USB $count"
        binding.tvUsbCountBadge.setTextColor(
            ContextCompat.getColor(
                this,
                if (count > 0) R.color.accent_usb else R.color.text_muted
            )
        )
    }

    private fun updateCameraInputBadge(
        uvcState: UvcCameraState? = if (::uvcSource.isInitialized) uvcSource.state.value else null
    ) {
        val item = getActiveSwitcherItem()
        val pipSuffix = if (pipConfig.enabled && isPipAllowedForCurrentSource()) " +PiP" else ""
        val label = when (currentCameraSource) {
            CameraSourceType.USB_UVC -> {
                val res = uvcState?.activeResolution
                val name = item?.label ?: "USB"
                if (res != null) "PGM • $name (${res.width}x${res.height}@${res.fps})$pipSuffix"
                else "PGM • $name$pipSuffix"
            }
            CameraSourceType.PHONE_BACK -> "PGM • CAM-BACK$pipSuffix"
            CameraSourceType.PHONE_FRONT -> "PGM • CAM-FRONT$pipSuffix"
            CameraSourceType.LOCAL_VIDEO -> "PGM • VID: ${item?.label ?: "Video"}$pipSuffix"
            CameraSourceType.LOCAL_PHOTO -> "PGM • IMG: ${item?.label ?: "Foto"}$pipSuffix"
            CameraSourceType.SCREEN_CAPTURE -> "PGM • SCREEN$pipSuffix"
        }
        binding.tvCameraInputBadge.text = label
    }

    private fun renderPlatformBadges() {
        val container = binding.platformBadgesContainer
        container.removeAllViews()
        val enabled = destinations.filter { it.enabled }
        val density = resources.displayMetrics.density
        if (enabled.isEmpty()) {
            container.addView(TextView(this).apply {
                text = "+ Platform"
                textSize = 9.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_yolo_monitor_pill)
                setPadding((8 * density).toInt(), (2 * density).toInt(), (8 * density).toInt(), (2 * density).toInt())
                setOnClickListener { rightPanel.selectTab(YoloPanelTab.PLATFORMS) }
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
                textSize = 9.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = 10 * density
                    setColor(
                        when (d.state) {
                            ConnectionState.LIVE -> d.platform.badgeColor
                            ConnectionState.ERROR -> 0x99EF4444.toInt()
                            else -> 0xAA1E2B44.toInt()
                        }
                    )
                    setStroke((1 * density).toInt().coerceAtLeast(1), d.platform.badgeColor)
                }
                setPadding((7 * density).toInt(), (1.5f * density).toInt(), (7 * density).toInt(), (1.5f * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (5 * density).toInt() }
                setOnClickListener { rightPanel.selectTab(YoloPanelTab.PLATFORMS) }
            }
            container.addView(tv)
        }
    }

    private fun updateLiveUiState() {
        val liveCount = destinations.count { it.state == ConnectionState.LIVE }
        val active = stream?.isStreaming == true || stream?.hasActiveDestinations() == true

        if (active) {
            binding.btnGoLive.text = "STOP"
            binding.btnGoLive.setBackgroundResource(R.drawable.bg_yolo_stop_live)
            val elapsedSec = if (liveStartTimestampMs > 0L) (System.currentTimeMillis() - liveStartTimestampMs) / 1000L else 0L
            binding.tvLiveStatus.text = if (liveCount > 0) "LIVE ${formatHms(elapsedSec)}" else "CONNECTING..."
            binding.liveDot.visibility = View.VISIBLE
        } else {
            binding.btnGoLive.text = "GO\nLIVE"
            binding.btnGoLive.setBackgroundResource(R.drawable.bg_yolo_go_live)
            binding.tvLiveStatus.text = "STANDBY"
            binding.liveDot.visibility = View.INVISIBLE
        }
    }

    private fun startTelemetryLoops() {
        telemetryJob?.cancel()
        telemetryJob = lifecycleScope.launch {
            while (isActive) {
                updateLiveUiState()
                binding.tvSystemClock.text = clockFormat.format(Date())

                if (stream?.isRecording == true && recordStartTimestampMs > 0L) {
                    val recSec = (System.currentTimeMillis() - recordStartTimestampMs) / 1000L
                    binding.btnRecordToggle.text = "● ${formatMs(recSec)}"
                }

                val totalBps = destinations.filter { it.state == ConnectionState.LIVE }.sumOf { it.bitrateBps }
                val mbps = totalBps / 1_000_000.0
                binding.tvTelemetry.text = String.format(Locale.US, "%.2f Mbps", mbps)

                val displayFps = if (currentFps > 0) currentFps else videoConfig.fps
                binding.tvFpsStat.text = "${displayFps}fps"

                val stats = telemetryMonitor.sample(
                    batteryPct = batteryPct,
                    batteryTempC = batteryTempC,
                    activeFps = displayFps,
                    outputPixels = videoConfig.width * videoConfig.height,
                    activeFilterCount = overlayManager.getActiveFilterCount(),
                    isPipActive = pipConfig.enabled && isPipAllowedForCurrentSource()
                )
                binding.tvCpuStat.text = "CPU ${stats.cpuPercent}%"
                binding.tvCpuStat.setTextColor(loadColor(stats.cpuPercent))

                val gpuPrefix = if (stats.gpuEstimated) "GPU~" else "GPU "
                binding.tvGpuStat.text = "$gpuPrefix${stats.gpuPercent}%"
                binding.tvGpuStat.setTextColor(loadColor(stats.gpuPercent))

                val displayTemp = stats.cpuTempC ?: stats.batteryTempC
                binding.tvTempStat.text = String.format(Locale.US, "%.0f°C", displayTemp)
                val tempColor = when {
                    displayTemp >= 44f -> R.color.accent_live
                    displayTemp >= 39f -> R.color.accent_warning
                    else -> R.color.accent_success
                }
                binding.tvTempStat.setTextColor(ContextCompat.getColor(this@MainActivity, tempColor))
                binding.tvBattStat.text = "${stats.batteryPercent}%"

                if (overlayState.scoreboard.enabled && overlayState.scoreboard.timerRunning) {
                    val nextSb = overlayState.scoreboard.copy(timerSeconds = overlayState.scoreboard.timerSeconds + 1)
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

        // Fast 20Hz Stereo L/R Audio Meter Loop
        vuMeterJob?.cancel()
        vuMeterJob = lifecycleScope.launch {
            while (isActive) {
                val muted = !mixerSettings.programEnabled || !mixerSettings.micEnabled ||
                    (::microphoneSource.isInitialized && microphoneSource.isMuted())
                val levels = if (::audioMonitor.isInitialized) audioMonitor.getStereoLevels() else StereoAudioLevels()
                binding.stereoVuMeter.updateLevels(levels, muted)
                delay(50L)
            }
        }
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

    // =========================================================================
    // SURFACE CALLBACKS & CLEANUP
    // =========================================================================
    override fun surfaceCreated(holder: SurfaceHolder) {
        isSurfaceReady = true
        val s = stream ?: return
        if (!isStreamPrepared) {
            prepareEncodersAndStartPreview()
        } else if (!s.isOnPreview) {
            s.startPreview(binding.previewSurface)
            syncCameraOrientationToDisplay()
            applyOverlaysToGl()
        } else {
            syncCameraOrientationToDisplay()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val gl = stream?.getGlInterface() ?: return
        gl.setAspectRatioMode(AspectRatioMode.Adjust)
        gl.setPreviewResolution(width, height)
        syncCameraOrientationToDisplay()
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
        transitionJob?.cancel()
        telemetryJob?.cancel()
        vuMeterJob?.cancel()
        reconnectJobs.values.forEach { it.cancel() }
        runCatching { unregisterReceiver(batteryReceiver) }
        runCatching { unregisterReceiver(usbDeviceReceiver) }
        runCatching {
            (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
                .unregisterDisplayListener(displayListener)
        }
        if (::localVideoSource.isInitialized) runCatching { localVideoSource.release() }
        if (::localPhotoSource.isInitialized) runCatching { localPhotoSource.release() }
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
        private const val ID_PHONE_BACK = "builtin_phone_back"
        private const val ID_PHONE_FRONT = "builtin_phone_front"
        private const val ID_SCREEN_CAPTURE = "builtin_screen_capture"

        private fun uvcItemId(deviceId: Int): String = "uvc_$deviceId"

        /**
         * Computes the exact RootEncoder OpenGL cameraOrientation (0 / 90 / 180 / 270)
         * for built-in Android phone cameras (Camera2Source) from Display.getRotation()
         * plus any user manual offset, matching RootEncoder's CameraHelper convention:
         * - ROTATION_0   (Portrait)          -> base 0°
         * - ROTATION_90  (Landscape-Left)    -> base 270°
         * - ROTATION_180 (Portrait-Reverse)  -> base 180°
         * - ROTATION_270 (Landscape-Right)   -> base 90°
         */
        fun computePhoneCameraGlRotation(displayRotation: Int, manualOffsetDegrees: Int = 0): Int {
            val base = when (displayRotation) {
                Surface.ROTATION_0 -> 0
                Surface.ROTATION_90 -> 270
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 90
                else -> 270
            }
            return (((base + manualOffsetDegrees) % 360) + 360) % 360
        }
    }
}
