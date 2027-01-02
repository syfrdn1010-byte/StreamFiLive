package com.streamfi.live.streaming

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.SurfaceTexture
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.pedro.encoder.input.sources.OrientationConfig
import com.pedro.encoder.input.sources.OrientationForced
import com.pedro.encoder.input.sources.video.VideoSource
import com.serenegiant.usb.Size
import com.serenegiant.usb.UVCCamera
import com.serenegiant.usb.UVCControl
import com.serenegiant.usb.UVCParam
import com.streamfi.live.model.UvcHardwareControls
import com.streamfi.live.model.UvcResolutionOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UvcCameraState(
    val connectedDevices: List<UsbDevice> = emptyList(),
    val activeDevice: UsbDevice? = null,
    val isCameraOpen: Boolean = false,
    val supportedResolutions: List<UvcResolutionOption> = emptyList(),
    val activeResolution: UvcResolutionOption? = null,
    val hardwareControls: UvcHardwareControls = UvcHardwareControls(),
    val statusMessage: String = "Colokkan USB Webcam / Capture Card via OTG"
)

/**
 * Enhanced UVC VideoSource for RootEncoder supporting:
 * - Multiple USB webcam/capture card enumeration & switching
 * - Automatic dual-engine routing:
 *   - Pure-Kotlin UsbBulkUvcClient for USB Bulk MJPEG cameras (DJI Osmo Pocket 3/4P, Sony a6700/ZV-E10)
 *   - UVCAndroid (CameraHelper) for standard USB Isochronous webcams & HDMI capture cards
 * - Reading all hardware-supported input resolutions, FPS & pixel formats (MJPEG / YUYV)
 * - Hardware UVC controls (brightness, contrast, saturation, sharpness, zoom, focus, WB)
 */
class CustomUvcVideoSource(
    private val context: Context,
    private val preferredResolutionKeyProvider: () -> String? = { null },
    private val onResolutionApplied: (UvcResolutionOption) -> Unit = {}
) : VideoSource() {

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val bulkClient = UsbBulkUvcClient(usbManager)
    private var isUsingBulkEngine = false
    private var permissionReceiverRegistered = false

    private var cameraHelper: ICameraHelper? = null
    private var running = false
    private var attachedSurfaceTexture: SurfaceTexture? = null
    private var pendingTargetResolution: UvcResolutionOption? = null
    private var requestedWidth = 1280
    private var requestedHeight = 720
    private var requestedFps = 30
    private val mainHandler = Handler(Looper.getMainLooper())
    private var openCheckRunnable: Runnable? = null
    private var delayedConnectRunnable: Runnable? = null
    private var delayedStartPreviewRunnable: Runnable? = null

    private val _state = MutableStateFlow(UvcCameraState())
    val state: StateFlow<UvcCameraState> = _state.asStateFlow()

    private val bulkPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != ACTION_USB_PERMISSION_BULK) return
            val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (device != null && granted && running) {
                openBulkUvcDevice(device)
            } else if (device != null && !granted) {
                _state.value = _state.value.copy(
                    isCameraOpen = false,
                    statusMessage = "Izin USB ditolak untuk ${device.productName ?: "USB Camera"}"
                )
            }
        }
    }

    private val bulkListener = object : UsbBulkUvcClient.Listener {
        override fun onBulkOpened(
            device: UsbDevice,
            modes: List<UvcResolutionOption>,
            active: UvcResolutionOption
        ) {
            isUsingBulkEngine = true
            val devices = getMergedUvcDeviceList()
            _state.value = _state.value.copy(
                connectedDevices = devices,
                activeDevice = device,
                isCameraOpen = true,
                supportedResolutions = modes,
                activeResolution = active,
                hardwareControls = UvcHardwareControls(),
                statusMessage = "${device.productName ?: "USB Bulk"} • ${active.label()}"
            )
        }

        override fun onBulkError(device: UsbDevice, message: String) {
            Log.e(TAG, "Bulk UVC error on ${device.productName}: $message")
            _state.value = _state.value.copy(
                isCameraOpen = false,
                statusMessage = message
            )
        }

        override fun onBulkClosed(device: UsbDevice) {
            if (_state.value.activeDevice?.deviceId == device.deviceId) {
                _state.value = _state.value.copy(
                    isCameraOpen = false,
                    statusMessage = "USB Bulk ditutup"
                )
            }
        }
    }

    override fun create(width: Int, height: Int, fps: Int, rotation: Int): Boolean {
        requestedWidth = width
        requestedHeight = height
        requestedFps = fps
        return true
    }

    override fun start(surfaceTexture: SurfaceTexture) {
        this.surfaceTexture = surfaceTexture
        if (isRunning()) {
            reattachSurface(surfaceTexture)
            return
        }
        attachedSurfaceTexture = surfaceTexture
        registerBulkPermissionReceiver()
        val helper = CameraHelper()
        cameraHelper = helper
        helper.setStateCallback(stateCallback)
        running = true
        refreshDeviceList()
    }

    private fun registerBulkPermissionReceiver() {
        if (permissionReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                bulkPermissionReceiver,
                IntentFilter(ACTION_USB_PERMISSION_BULK),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            permissionReceiverRegistered = true
        }
    }

    private fun unregisterBulkPermissionReceiver() {
        if (!permissionReceiverRegistered) return
        runCatching { appContext.unregisterReceiver(bulkPermissionReceiver) }
        permissionReceiverRegistered = false
    }

    private fun reattachSurface(newTexture: SurfaceTexture) {
        val old = attachedSurfaceTexture
        attachedSurfaceTexture = newTexture
        if (isUsingBulkEngine && bulkClient.isRunning()) {
            bulkClient.updateSurfaceTexture(newTexture)
            return
        }
        try {
            val activeRes = _state.value.activeResolution
            if (activeRes != null) {
                newTexture.setDefaultBufferSize(activeRes.width, activeRes.height)
            }
            if (old != null && old !== newTexture) {
                cameraHelper?.removeSurface(old)
            }
            cameraHelper?.addSurface(newTexture, false)
        } catch (e: Exception) {
            Log.w(TAG, "Error reattaching UVC SurfaceTexture", e)
        }
    }

    fun reattachCurrentSurface() {
        val st = surfaceTexture ?: attachedSurfaceTexture ?: return
        if (isUsingBulkEngine && bulkClient.isRunning()) {
            bulkClient.updateSurfaceTexture(st)
            return
        }
        val helper = cameraHelper ?: return
        runCatching {
            val activeRes = _state.value.activeResolution
            if (activeRes != null) {
                st.setDefaultBufferSize(activeRes.width, activeRes.height)
            }
            helper.removeSurface(st)
            helper.addSurface(st, false)
        }
    }

    override fun stop() {
        cancelPendingTimers()
        unregisterBulkPermissionReceiver()
        runCatching { bulkClient.stop() }
        isUsingBulkEngine = false
        try {
            attachedSurfaceTexture?.let { cameraHelper?.removeSurface(it) }
        } catch (_: Exception) {
        }
        attachedSurfaceTexture = null
        try {
            cameraHelper?.release()
        } catch (_: Exception) {
        }
        cameraHelper = null
        running = false
        _state.value = _state.value.copy(
            isCameraOpen = false,
            statusMessage = "USB Webcam dihentikan"
        )
    }

    override fun release() {
        stop()
    }

    override fun isRunning(): Boolean = running

    override fun getOrientationConfig() = OrientationConfig(forced = OrientationForced.LANDSCAPE)

    private fun getMergedUvcDeviceList(): List<UsbDevice> {
        val byId = LinkedHashMap<Int, UsbDevice>()
        runCatching { cameraHelper?.deviceList ?: emptyList() }
            .getOrDefault(emptyList())
            .forEach { byId[it.deviceId] = it }
        usbManager.deviceList.values.forEach { dev ->
            if (isUvcVideoDevice(dev)) {
                byId.putIfAbsent(dev.deviceId, dev)
            }
        }
        return byId.values.sortedBy { it.deviceId }
    }

    fun refreshDeviceList() {
        val devices = getMergedUvcDeviceList()
        val current = _state.value
        _state.value = current.copy(
            connectedDevices = devices,
            statusMessage = if (devices.isEmpty()) {
                "Tidak ada USB Webcam terdeteksi (cek OTG)"
            } else if (current.isCameraOpen) {
                current.statusMessage
            } else {
                "${devices.size} perangkat USB terdeteksi, memilih..."
            }
        )
        if (devices.isNotEmpty() && current.activeDevice == null) {
            selectUsbDevice(devices.first(), applyDjiDelay = true)
        }
    }

    /**
     * Performs a full close + re-open handshake for the currently active USB camera
     * (useful after switching a DJI Osmo to Webcam mode without unplugging the cable).
     */
    fun reconnectActiveDevice() {
        val dev = _state.value.activeDevice ?: run {
            refreshDeviceList()
            return
        }
        cancelPendingTimers()
        if (isUsingBulkEngine || UsbBulkUvcClient.isBulkUvcDevice(dev)) {
            runCatching { bulkClient.stop() }
            _state.value = _state.value.copy(
                isCameraOpen = false,
                statusMessage = "Menyambung ulang ${dev.productName ?: "USB Bulk"}..."
            )
            val runnable = Runnable {
                if (!running) return@Runnable
                openBulkUvcDevice(dev)
            }
            delayedConnectRunnable = runnable
            mainHandler.postDelayed(runnable, 500L)
            return
        }

        val helper = cameraHelper ?: return
        runCatching { attachedSurfaceTexture?.let { helper.removeSurface(it) } }
        runCatching { helper.stopPreview() }
        runCatching { helper.closeCamera() }
        _state.value = _state.value.copy(
            isCameraOpen = false,
            statusMessage = "Menyambung ulang ${dev.productName ?: "USB Camera"}..."
        )
        val runnable = Runnable {
            if (!running) return@Runnable
            runCatching { cameraHelper?.selectDevice(dev) }
        }
        delayedConnectRunnable = runnable
        mainHandler.postDelayed(runnable, 600L)
    }

    fun selectUsbDevice(device: UsbDevice, applyDjiDelay: Boolean = false) {
        val current = _state.value
        if (current.activeDevice?.deviceId == device.deviceId && current.isCameraOpen) {
            return
        }
        try {
            cancelPendingTimers()
            // Cleanly stop whichever engine was previously active
            if (bulkClient.isRunning()) {
                runCatching { bulkClient.stop() }
            }
            val helper = cameraHelper
            if (!isUsingBulkEngine && current.isCameraOpen && helper != null) {
                runCatching { attachedSurfaceTexture?.let { helper.removeSurface(it) } }
                runCatching { helper.stopPreview() }
                runCatching { helper.closeCamera() }
            }
            pendingTargetResolution = null

            if (applyDjiDelay && isDjiOsmoDevice(device)) {
                scheduleDelayedDjiConnect(device, DJI_CONNECT_DELAY_SECONDS)
                return
            }

            if (UsbBulkUvcClient.isBulkUvcDevice(device)) {
                openBulkUvcDevice(device)
                return
            }

            isUsingBulkEngine = false
            _state.value = _state.value.copy(
                activeDevice = device,
                isCameraOpen = false,
                statusMessage = "Beralih ke ${device.productName ?: "USB Camera"}..."
            )
            helper?.selectDevice(device)
        } catch (e: Exception) {
            Log.e(TAG, "Failed selecting USB device", e)
            _state.value = _state.value.copy(
                statusMessage = "Gagal memilih USB: ${e.message}"
            )
        }
    }

    private fun openBulkUvcDevice(device: UsbDevice) {
        val st = surfaceTexture ?: attachedSurfaceTexture
        if (st == null) {
            _state.value = _state.value.copy(
                activeDevice = device,
                statusMessage = "Menunggu permukaan video siap..."
            )
            return
        }
        isUsingBulkEngine = true
        _state.value = _state.value.copy(
            connectedDevices = getMergedUvcDeviceList(),
            activeDevice = device,
            isCameraOpen = false,
            statusMessage = "Menghubungkan Bulk UVC: ${device.productName ?: "USB Camera"}..."
        )
        if (!usbManager.hasPermission(device)) {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val intent = Intent(ACTION_USB_PERMISSION_BULK).setPackage(appContext.packageName)
            val pi = PendingIntent.getBroadcast(appContext, device.deviceId, intent, flags)
            _state.value = _state.value.copy(
                statusMessage = "Meminta izin USB untuk ${device.productName ?: "DJI Osmo"}..."
            )
            usbManager.requestPermission(device, pi)
            return
        }

        val prefKey = pendingTargetResolution?.key() ?: preferredResolutionKeyProvider()
        bulkClient.start(device, st, prefKey, bulkListener)
    }

    private fun scheduleDelayedDjiConnect(device: UsbDevice, secondsRemaining: Int) {
        if (!running) return
        if (secondsRemaining <= 0) {
            _state.value = _state.value.copy(
                activeDevice = device,
                isCameraOpen = false,
                statusMessage = "Menghubungkan ${device.productName ?: "DJI Osmo"}..."
            )
            if (UsbBulkUvcClient.isBulkUvcDevice(device)) {
                openBulkUvcDevice(device)
            } else {
                runCatching { cameraHelper?.selectDevice(device) }
            }
            return
        }
        _state.value = _state.value.copy(
            activeDevice = device,
            isCameraOpen = false,
            statusMessage = "DJI Osmo terdeteksi — pilih mode Webcam (${secondsRemaining} dtk)..."
        )
        val runnable = Runnable {
            scheduleDelayedDjiConnect(device, secondsRemaining - 1)
        }
        delayedConnectRunnable = runnable
        mainHandler.postDelayed(runnable, 1000L)
    }

    private fun cancelPendingTimers() {
        openCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        openCheckRunnable = null
        delayedConnectRunnable?.let { mainHandler.removeCallbacks(it) }
        delayedConnectRunnable = null
        delayedStartPreviewRunnable?.let { mainHandler.removeCallbacks(it) }
        delayedStartPreviewRunnable = null
    }

    /**
     * Switch the USB webcam hardware input resolution & pixel format (MJPEG / YUYV) on demand.
     */
    fun selectInputResolution(option: UvcResolutionOption, persistPreference: Boolean = true) {
        if (isUsingBulkEngine && bulkClient.isRunning()) {
            pendingTargetResolution = option
            val ok = bulkClient.switchResolution(option)
            if (ok && persistPreference) {
                onResolutionApplied(option)
            }
            return
        }

        val helper = cameraHelper ?: return
        val raw = option.rawSize ?: findMatchingRawSize(helper.supportedSizeList, option)
        if (raw == null) {
            Log.w(TAG, "Requested UVC size not found in supportedSizeList: ${option.label()}")
            return
        }
        pendingTargetResolution = option
        try {
            val st = surfaceTexture ?: attachedSurfaceTexture
            st?.let { helper.removeSurface(it) }
            helper.stopPreview()
            helper.setPreviewSize(raw)
            st?.setDefaultBufferSize(raw.width, raw.height)
            st?.let {
                attachedSurfaceTexture = it
                helper.addSurface(it, false)
            }
            helper.startPreview()

            val applied = option.copy(rawSize = raw)
            _state.value = _state.value.copy(
                activeResolution = applied,
                statusMessage = "Aktif: ${applied.label()}"
            )
            if (persistPreference) {
                onResolutionApplied(applied)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed switching USB resolution to ${option.label()}", e)
            _state.value = _state.value.copy(
                statusMessage = "Resolusi ${option.label()} gagal dibuka, mencoba fallback..."
            )
            fallbackToLowerResolution()
        }
    }

    /**
     * Steps down to a lower-bandwidth UVC resolution (e.g. 4K -> 1080p -> 720p -> 480p)
     * using safe stopPreview -> setPreviewSize -> startPreview without forcing a raw reopen.
     */
    fun fallbackToLowerResolution(): UvcResolutionOption? {
        val current = _state.value
        val options = current.supportedResolutions
        if (options.isEmpty()) return null
        val activePixels = current.activeResolution?.let { it.width * it.height } ?: Int.MAX_VALUE

        val lowerCandidates = options.filter { it.width * it.height < activePixels }
        val fallback = lowerCandidates.firstOrNull {
            it.width == 1280 && it.height == 720 && isMjpeg(it.formatType) && it.fps <= 30
        } ?: lowerCandidates.firstOrNull {
            it.width == 1280 && it.height == 720 && isMjpeg(it.formatType)
        } ?: lowerCandidates.firstOrNull {
            it.width == 1920 && it.height == 1080 && isMjpeg(it.formatType) && it.fps <= 30
        } ?: lowerCandidates.firstOrNull {
            it.width <= 1280 && isMjpeg(it.formatType)
        } ?: lowerCandidates.firstOrNull()

        if (fallback == null) {
            reattachCurrentSurface()
            runCatching { cameraHelper?.startPreview() }
            return null
        }

        val helper = cameraHelper
        val dev = current.activeDevice
        if (helper != null && !helper.isCameraOpened && dev != null) {
            pendingTargetResolution = fallback
            _state.value = current.copy(
                activeResolution = fallback,
                statusMessage = "Membuka ulang di ${fallback.label()}..."
            )
            helper.selectDevice(dev)
            return fallback
        }

        selectInputResolution(fallback, persistPreference = false)
        return fallback
    }

    fun getUvcControl(): UVCControl? = runCatching { cameraHelper?.uvcControl }.getOrNull()

    fun updateBrightness(percent: Int) {
        runCatching {
            getUvcControl()?.takeIf { it.isBrightnessEnable }?.setBrightnessPercent(percent)
            _state.value = _state.value.copy(
                hardwareControls = _state.value.hardwareControls.copy(brightness = percent)
            )
        }
    }

    fun updateContrast(percent: Int) {
        runCatching {
            getUvcControl()?.takeIf { it.isContrastEnable }?.setContrastPercent(percent)
            _state.value = _state.value.copy(
                hardwareControls = _state.value.hardwareControls.copy(contrast = percent)
            )
        }
    }

    fun updateSaturation(percent: Int) {
        runCatching {
            getUvcControl()?.takeIf { it.isSaturationEnable }?.setSaturationPercent(percent)
            _state.value = _state.value.copy(
                hardwareControls = _state.value.hardwareControls.copy(saturation = percent)
            )
        }
    }

    fun updateSharpness(percent: Int) {
        runCatching {
            getUvcControl()?.takeIf { it.isSharpnessEnable }?.setSharpnessPercent(percent)
            _state.value = _state.value.copy(
                hardwareControls = _state.value.hardwareControls.copy(sharpness = percent)
            )
        }
    }

    fun updateZoom(percent: Int) {
        runCatching {
            getUvcControl()?.takeIf { it.isZoomAbsoluteEnable }?.setZoomAbsolutePercent(percent)
            _state.value = _state.value.copy(
                hardwareControls = _state.value.hardwareControls.copy(zoom = percent)
            )
        }
    }

    fun updateAutoFocus(enabled: Boolean) {
        runCatching {
            getUvcControl()?.takeIf { it.isFocusAutoEnable }?.setFocusAuto(enabled)
            _state.value = _state.value.copy(
                hardwareControls = _state.value.hardwareControls.copy(autoFocus = enabled)
            )
        }
    }

    fun updateFocus(percent: Int) {
        runCatching {
            val ctrl = getUvcControl() ?: return
            if (ctrl.isFocusAutoEnable) ctrl.setFocusAuto(false)
            if (ctrl.isFocusAbsoluteEnable) ctrl.setFocusAbsolutePercent(percent)
            _state.value = _state.value.copy(
                hardwareControls = _state.value.hardwareControls.copy(
                    autoFocus = false,
                    focus = percent
                )
            )
        }
    }

    fun updateAutoWhiteBalance(enabled: Boolean) {
        runCatching {
            getUvcControl()?.takeIf { it.isWhiteBalanceAutoEnable }?.setWhiteBalanceAuto(enabled)
            _state.value = _state.value.copy(
                hardwareControls = _state.value.hardwareControls.copy(autoWhiteBalance = enabled)
            )
        }
    }

    fun updateWhiteBalance(percent: Int) {
        runCatching {
            val ctrl = getUvcControl() ?: return
            if (ctrl.isWhiteBalanceAutoEnable) ctrl.setWhiteBalanceAuto(false)
            if (ctrl.isWhiteBalanceEnable) ctrl.setWhiteBalancePercent(percent)
            _state.value = _state.value.copy(
                hardwareControls = _state.value.hardwareControls.copy(
                    autoWhiteBalance = false,
                    whiteBalance = percent
                )
            )
        }
    }

    fun resetHardwareControls() {
        runCatching {
            val ctrl = getUvcControl() ?: return
            if (ctrl.isBrightnessEnable) ctrl.resetBrightness()
            if (ctrl.isContrastEnable) ctrl.resetContrast()
            if (ctrl.isSaturationEnable) ctrl.resetSaturation()
            if (ctrl.isSharpnessEnable) ctrl.resetSharpness()
            if (ctrl.isZoomAbsoluteEnable) ctrl.resetZoomAbsolute()
            if (ctrl.isFocusAutoEnable) ctrl.resetFocusAuto()
            if (ctrl.isWhiteBalanceAutoEnable) ctrl.resetWhiteBalanceAuto()
            refreshHardwareControlState()
        }
    }

    private fun refreshHardwareControlState() {
        val ctrl = getUvcControl()
        if (ctrl == null) {
            _state.value = _state.value.copy(hardwareControls = UvcHardwareControls())
            return
        }
        val controls = runCatching {
            UvcHardwareControls(
                brightnessSupported = ctrl.isBrightnessEnable,
                brightness = if (ctrl.isBrightnessEnable) ctrl.brightnessPercent else 50,
                contrastSupported = ctrl.isContrastEnable,
                contrast = if (ctrl.isContrastEnable) ctrl.contrastPercent else 50,
                saturationSupported = ctrl.isSaturationEnable,
                saturation = if (ctrl.isSaturationEnable) ctrl.saturationPercent else 50,
                sharpnessSupported = ctrl.isSharpnessEnable,
                sharpness = if (ctrl.isSharpnessEnable) ctrl.sharpnessPercent else 50,
                zoomSupported = ctrl.isZoomAbsoluteEnable,
                zoom = if (ctrl.isZoomAbsoluteEnable) ctrl.zoomAbsolutePercent else 0,
                autoFocusSupported = ctrl.isFocusAutoEnable,
                autoFocus = if (ctrl.isFocusAutoEnable) ctrl.focusAuto else true,
                focusSupported = ctrl.isFocusAbsoluteEnable,
                focus = if (ctrl.isFocusAbsoluteEnable) ctrl.focusAbsolutePercent else 50,
                autoWhiteBalanceSupported = ctrl.isWhiteBalanceAutoEnable,
                autoWhiteBalance = if (ctrl.isWhiteBalanceAutoEnable) ctrl.whiteBalanceAuto else true,
                whiteBalanceSupported = ctrl.isWhiteBalanceEnable,
                whiteBalance = if (ctrl.isWhiteBalanceEnable) ctrl.whiteBalancePercent else 50
            )
        }.getOrDefault(UvcHardwareControls())

        _state.value = _state.value.copy(hardwareControls = controls)
    }

    private fun extractSupportedOptions(helper: ICameraHelper): List<UvcResolutionOption> {
        val rawSizes = runCatching { helper.supportedSizeList ?: emptyList() }.getOrDefault(emptyList())
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<UvcResolutionOption>()

        for (size in rawSizes) {
            val fpsCandidates = if (!size.fpsList.isNullOrEmpty()) {
                size.fpsList.distinct().sortedDescending()
            } else {
                listOf(if (size.fps > 0) size.fps else 30)
            }
            for (fps in fpsCandidates) {
                val cloned = size.clone().apply { this.fps = fps }
                val opt = UvcResolutionOption(
                    width = cloned.width,
                    height = cloned.height,
                    fps = fps,
                    formatType = cloned.type,
                    rawSize = cloned
                )
                if (seen.add(opt.key())) {
                    result.add(opt)
                }
            }
        }

        // Sort: highest resolution first, then MJPEG before YUYV (better USB 2.0 bandwidth), then highest FPS
        return result.sortedWith(
            compareByDescending<UvcResolutionOption> { it.width * it.height }
                .thenByDescending { isMjpeg(it.formatType) }
                .thenByDescending { it.fps }
        )
    }

    private fun isMjpeg(formatType: Int): Boolean {
        return formatType == UVCCamera.UVC_VS_FRAME_MJPEG ||
            formatType == UVCCamera.UVC_VS_FORMAT_MJPEG
    }

    private fun pickBestInitialOption(options: List<UvcResolutionOption>): UvcResolutionOption? {
        if (options.isEmpty()) return null

        // Explicit pending target (e.g. from user tap or fallback)
        pendingTargetResolution?.key()?.let { targetKey ->
            options.firstOrNull { it.key() == targetKey }?.let { return it }
        }

        // Saved preference — ignore 4K (> 1920px wide) on cold open so we don't get stuck on 0 FPS black screen
        val savedKey = preferredResolutionKeyProvider()
        if (!savedKey.isNullOrBlank()) {
            options.firstOrNull { it.key() == savedKey && it.width <= 1920 }?.let { return it }
        }

        // 1. Prefer 1280x720 @ 30fps MJPEG (universally reliable on Android USB 2.0/3.0 OTG & DJI Osmo)
        options.firstOrNull {
            it.width == 1280 && it.height == 720 && isMjpeg(it.formatType) && it.fps == 30
        }?.let { return it }
        options.firstOrNull {
            it.width == 1280 && it.height == 720 && isMjpeg(it.formatType)
        }?.let { return it }

        // 2. Next prefer 1920x1080 @ 30fps MJPEG
        options.firstOrNull {
            it.width == 1920 && it.height == 1080 && isMjpeg(it.formatType) && it.fps == 30
        }?.let { return it }
        options.firstOrNull {
            it.width == 1920 && it.height == 1080 && isMjpeg(it.formatType)
        }?.let { return it }

        // 3. Match requested encoder resolution (<= 1920px)
        options.firstOrNull {
            it.width == requestedWidth && it.height == requestedHeight && it.width <= 1920
        }?.let { return it }

        // 4. Any 720p or 1080p mode
        options.firstOrNull { it.width == 1280 && it.height == 720 }?.let { return it }
        options.firstOrNull { it.width == 1920 && it.height == 1080 }?.let { return it }

        // 5. Any safe <= 1280px MJPEG mode, otherwise lowest bandwidth mode (never auto-pick 4K!)
        options.firstOrNull { it.width <= 1280 && isMjpeg(it.formatType) }?.let { return it }
        return options.last()
    }

    private fun findMatchingRawSize(sizes: List<Size>?, option: UvcResolutionOption): Size? {
        return sizes?.firstOrNull {
            it.width == option.width && it.height == option.height && it.type == option.formatType
        }?.clone()?.apply { fps = option.fps }
    }

    private val stateCallback = object : ICameraHelper.StateCallback {
        override fun onAttach(device: UsbDevice) {
            Log.d(TAG, "USB camera attached: ${device.productName}")
            val devices = getMergedUvcDeviceList()
            val current = _state.value
            val alreadyStreamingAnother = current.isCameraOpen &&
                current.activeDevice != null &&
                current.activeDevice.deviceId != device.deviceId

            if (alreadyStreamingAnother) {
                // Keep current active UVC on main canvas; just add newly attached UVC to switcher list
                _state.value = current.copy(connectedDevices = devices)
            } else if (isDjiOsmoDevice(device)) {
                // DJI Osmo needs ~2-4 seconds for user to choose Webcam mode & finish firmware init
                _state.value = current.copy(connectedDevices = devices)
                cancelPendingTimers()
                scheduleDelayedDjiConnect(device, DJI_CONNECT_DELAY_SECONDS)
            } else if (UsbBulkUvcClient.isBulkUvcDevice(device)) {
                _state.value = current.copy(connectedDevices = devices)
                openBulkUvcDevice(device)
            } else {
                isUsingBulkEngine = false
                _state.value = current.copy(
                    connectedDevices = devices,
                    activeDevice = device,
                    statusMessage = "Terdeteksi: ${device.productName ?: "USB Webcam"}"
                )
                cameraHelper?.selectDevice(device)
            }
        }

        override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
            if (UsbBulkUvcClient.isBulkUvcDevice(device)) {
                // Handled by UsbBulkUvcClient instead of UVCAndroid
                return
            }
            Log.d(TAG, "USB device opened: ${device.productName}")
            _state.value = _state.value.copy(
                activeDevice = device,
                statusMessage = "Membuka sensor ${device.productName ?: "USB"}..."
            )
            // Use standard UVC openCamera() (quirks = 0)
            val targetSize = pendingTargetResolution?.rawSize
            if (targetSize != null) {
                cameraHelper?.openCamera(targetSize)
            } else {
                cameraHelper?.openCamera()
            }
        }

        override fun onCameraOpen(device: UsbDevice) {
            val helper = cameraHelper ?: return
            val options = extractSupportedOptions(helper)
            val chosen = pickBestInitialOption(options)
            val defaultSize = runCatching { helper.previewSize }.getOrNull()

            val startPreviewAction = Runnable {
                if (!running) return@Runnable
                try {
                    val st = surfaceTexture ?: attachedSurfaceTexture
                    val needsResize = chosen?.rawSize != null && (
                        defaultSize == null ||
                            defaultSize.width != chosen.width ||
                            defaultSize.height != chosen.height ||
                            defaultSize.type != chosen.formatType
                        )
                    if (needsResize && chosen?.rawSize != null) {
                        helper.setPreviewSize(chosen.rawSize)
                    }
                    val effW = chosen?.width ?: defaultSize?.width ?: requestedWidth
                    val effH = chosen?.height ?: defaultSize?.height ?: requestedHeight
                    st?.setDefaultBufferSize(effW, effH)
                    st?.let {
                        attachedSurfaceTexture = it
                        helper.addSurface(it, false)
                    }
                    helper.startPreview()
                } catch (e: Exception) {
                    Log.e(TAG, "Error starting UVC preview", e)
                }
            }

            if (isDjiOsmoDevice(device)) {
                delayedStartPreviewRunnable?.let { mainHandler.removeCallbacks(it) }
                delayedStartPreviewRunnable = startPreviewAction
                mainHandler.postDelayed(startPreviewAction, 600L)
            } else {
                startPreviewAction.run()
            }

            val currentSize = runCatching { helper.previewSize }.getOrNull() ?: defaultSize
            val activeOpt = chosen ?: currentSize?.let {
                UvcResolutionOption(it.width, it.height, if (it.fps > 0) it.fps else 30, it.type, it)
            }
            val devices = getMergedUvcDeviceList()

            _state.value = _state.value.copy(
                connectedDevices = devices,
                activeDevice = device,
                isCameraOpen = true,
                supportedResolutions = options,
                activeResolution = activeOpt,
                statusMessage = activeOpt?.let {
                    "${device.productName ?: "USB"} • ${it.label()}"
                } ?: "${device.productName ?: "USB Webcam"} Aktif"
            )
            refreshHardwareControlState()
        }

        override fun onCameraClose(device: UsbDevice) {
            Log.d(TAG, "USB camera closed: ${device.productName}")
            attachedSurfaceTexture?.let { runCatching { cameraHelper?.removeSurface(it) } }
            if (!isUsingBulkEngine && _state.value.activeDevice?.deviceId == device.deviceId) {
                _state.value = _state.value.copy(
                    isCameraOpen = false,
                    statusMessage = "USB Webcam ditutup"
                )
            }
        }

        override fun onDeviceClose(device: UsbDevice) {
            Log.d(TAG, "USB device closed: ${device.productName}")
        }

        override fun onDetach(device: UsbDevice) {
            Log.d(TAG, "USB camera detached: ${device.productName}")
            val devices = getMergedUvcDeviceList().filter { it.deviceId != device.deviceId }
            val current = _state.value
            val wasActive = current.activeDevice?.deviceId == device.deviceId

            if (!wasActive) {
                // Only a standby UVC camera was unplugged; keep the live active camera untouched
                _state.value = current.copy(connectedDevices = devices)
                return
            }

            cancelPendingTimers()
            if (isUsingBulkEngine) {
                runCatching { bulkClient.stop() }
                isUsingBulkEngine = false
            }
            _state.value = current.copy(
                connectedDevices = devices,
                activeDevice = null,
                isCameraOpen = false,
                supportedResolutions = if (devices.isEmpty()) emptyList() else current.supportedResolutions,
                activeResolution = null,
                statusMessage = if (devices.isEmpty()) {
                    "USB Webcam dilepas"
                } else {
                    "USB aktif dilepas — beralih ke ${devices.first().productName ?: "USB lain"}..."
                }
            )
            if (devices.isNotEmpty()) {
                selectUsbDevice(devices.first())
            }
        }

        override fun onCancel(device: UsbDevice) {
            if (isUsingBulkEngine) return
            Log.w(TAG, "USB permission denied for: ${device.productName}")
            _state.value = _state.value.copy(
                isCameraOpen = false,
                statusMessage = "Izin USB ditolak — colok ulang atau klik Refresh USB"
            )
        }
    }

    companion object {
        private const val TAG = "CustomUvcVideoSource"
        private const val ACTION_USB_PERMISSION_BULK = "com.streamfi.live.ACTION_USB_PERMISSION_BULK"
        private const val DJI_VENDOR_ID = 0x2CA3
        private const val DJI_CONNECT_DELAY_SECONDS = 4

        /**
         * Returns true if the USB device is a DJI Osmo (Pocket / Action) camera that needs
         * a short startup delay while the user selects Webcam mode on the camera screen.
         */
        fun isDjiOsmoDevice(device: UsbDevice): Boolean {
            if (device.vendorId == DJI_VENDOR_ID) return true
            val prod = device.productName.orEmpty().lowercase()
            val mfg = device.manufacturerName.orEmpty().lowercase()
            return prod.contains("osmo") || prod.contains("dji") || prod.contains("pocket") ||
                mfg.contains("dji")
        }

        /**
         * Returns true if the USB device exposes a standard USB Video Class (UVC) interface
         * (webcams, HDMI-to-USB capture cards, etc.), excluding hubs, mice, and USB mics.
         */
        fun isUvcVideoDevice(device: UsbDevice): Boolean {
            if (device.deviceClass == UsbConstants.USB_CLASS_VIDEO) return true
            for (i in 0 until device.interfaceCount) {
                if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_VIDEO) {
                    return true
                }
            }
            return false
        }
    }
}
