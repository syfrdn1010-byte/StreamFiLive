package com.streamfi.live.streaming

import android.graphics.SurfaceTexture
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.os.Handler
import android.os.Looper
import android.util.Log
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
 * - Reading all hardware-supported input resolutions, FPS & pixel formats (MJPEG / YUYV)
 * - Changing USB input resolution/format live at runtime with automatic fallback if a mode fails
 * - Direct SurfaceTexture attachment to UVCAndroid RendererHolder + UVC_QUIRK_FIX_BANDWIDTH
 * - Hardware UVC controls (brightness, contrast, saturation, sharpness, zoom, focus, WB)
 */
class CustomUvcVideoSource(
    private val preferredResolutionKeyProvider: () -> String? = { null },
    private val onResolutionApplied: (UvcResolutionOption) -> Unit = {}
) : VideoSource() {

    private var cameraHelper: ICameraHelper? = null
    private var running = false
    private var attachedSurfaceTexture: SurfaceTexture? = null
    private var pendingTargetResolution: UvcResolutionOption? = null
    private var requestedWidth = 1280
    private var requestedHeight = 720
    private var requestedFps = 30
    private val mainHandler = Handler(Looper.getMainLooper())
    private var openCheckRunnable: Runnable? = null

    private val _state = MutableStateFlow(UvcCameraState())
    val state: StateFlow<UvcCameraState> = _state.asStateFlow()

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
        val helper = CameraHelper()
        cameraHelper = helper
        helper.setStateCallback(stateCallback)
        running = true
        refreshDeviceList()
    }

    private fun reattachSurface(newTexture: SurfaceTexture) {
        val old = attachedSurfaceTexture
        attachedSurfaceTexture = newTexture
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
        cancelOpenCheck()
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

    fun refreshDeviceList() {
        val devices = runCatching { cameraHelper?.deviceList ?: emptyList() }
            .getOrDefault(emptyList())
            .sortedBy { it.deviceId }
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
            selectUsbDevice(devices.first())
        }
    }

    fun selectUsbDevice(device: UsbDevice) {
        val current = _state.value
        if (current.activeDevice?.deviceId == device.deviceId && current.isCameraOpen) {
            return
        }
        try {
            cancelOpenCheck()
            val helper = cameraHelper
            if (current.isCameraOpen && helper != null) {
                runCatching { attachedSurfaceTexture?.let { helper.removeSurface(it) } }
                runCatching { helper.stopPreview() }
                runCatching { helper.closeCamera() }
            }
            pendingTargetResolution = null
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

    /**
     * Switch the USB webcam hardware input resolution & pixel format (MJPEG / YUYV) on demand.
     */
    fun selectInputResolution(option: UvcResolutionOption, persistPreference: Boolean = true) {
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
            scheduleCameraAliveCheck(applied)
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
     * when the current resolution yields 0 FPS or causes UVCAndroid to close the camera.
     * Returns the newly selected fallback option, or null if no safer option exists.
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
            // Already at lowest mode: just re-attach surface & restart preview
            reattachCurrentSurface()
            runCatching { cameraHelper?.startPreview() }
            return null
        }

        val helper = cameraHelper
        val dev = current.activeDevice
        if (helper != null && !helper.isCameraOpened && dev != null) {
            // CameraInternal.setPreviewSize silently destroyed mUVCCamera; reopen cleanly at fallback size
            pendingTargetResolution = fallback
            _state.value = current.copy(
                activeResolution = fallback,
                statusMessage = "Auto-fallback ke ${fallback.label()}..."
            )
            helper.openCamera(UVCParam(fallback.rawSize, UVCCamera.UVC_QUIRK_FIX_BANDWIDTH))
            return fallback
        }

        selectInputResolution(fallback, persistPreference = false)
        return fallback
    }

    private fun cancelOpenCheck() {
        openCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        openCheckRunnable = null
    }

    private fun scheduleCameraAliveCheck(attempted: UvcResolutionOption) {
        cancelOpenCheck()
        val runnable = Runnable {
            val helper = cameraHelper ?: return@Runnable
            if (!running) return@Runnable
            if (!helper.isCameraOpened && _state.value.activeDevice != null) {
                Log.w(TAG, "UVC camera closed after setPreviewSize(${attempted.label()}); auto-falling back")
                fallbackToLowerResolution()
            }
        }
        openCheckRunnable = runnable
        mainHandler.postDelayed(runnable, 1400L)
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
            val devices = runCatching { cameraHelper?.deviceList ?: listOf(device) }
                .getOrDefault(listOf(device))
                .sortedBy { it.deviceId }
            val current = _state.value
            val alreadyStreamingAnother = current.isCameraOpen &&
                current.activeDevice != null &&
                current.activeDevice.deviceId != device.deviceId

            if (alreadyStreamingAnother) {
                // Keep current active UVC on main canvas; just add newly attached UVC to switcher list
                _state.value = current.copy(connectedDevices = devices)
            } else {
                _state.value = current.copy(
                    connectedDevices = devices,
                    activeDevice = device,
                    statusMessage = "Terdeteksi: ${device.productName ?: "USB Webcam"}"
                )
                cameraHelper?.selectDevice(device)
            }
        }

        override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
            Log.d(TAG, "USB device opened: ${device.productName}")
            _state.value = _state.value.copy(
                activeDevice = device,
                statusMessage = "Membuka sensor ${device.productName ?: "USB"}..."
            )
            // Enable UVC_QUIRK_FIX_BANDWIDTH so DJI Osmo / Sony / HDMI capture cards negotiate USB OTG cleanly
            cameraHelper?.openCamera(UVCParam(null, UVCCamera.UVC_QUIRK_FIX_BANDWIDTH))
        }

        override fun onCameraOpen(device: UsbDevice) {
            val helper = cameraHelper ?: return
            val options = extractSupportedOptions(helper)
            val chosen = pickBestInitialOption(options)

            try {
                val st = surfaceTexture ?: attachedSurfaceTexture
                if (chosen?.rawSize != null) {
                    helper.setPreviewSize(chosen.rawSize)
                    st?.setDefaultBufferSize(chosen.width, chosen.height)
                }
                st?.let {
                    attachedSurfaceTexture = it
                    helper.addSurface(it, false)
                }
                helper.startPreview()
            } catch (e: Exception) {
                Log.e(TAG, "Error starting UVC preview", e)
            }

            val currentSize = runCatching { helper.previewSize }.getOrNull()
            val activeOpt = chosen ?: currentSize?.let {
                UvcResolutionOption(it.width, it.height, if (it.fps > 0) it.fps else 30, it.type, it)
            }
            val devices = runCatching { helper.deviceList ?: _state.value.connectedDevices }
                .getOrDefault(_state.value.connectedDevices)
                .sortedBy { it.deviceId }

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
            if (activeOpt != null) {
                scheduleCameraAliveCheck(activeOpt)
            }
            refreshHardwareControlState()
        }

        override fun onCameraClose(device: UsbDevice) {
            Log.d(TAG, "USB camera closed: ${device.productName}")
            attachedSurfaceTexture?.let { runCatching { cameraHelper?.removeSurface(it) } }
            if (_state.value.activeDevice?.deviceId == device.deviceId) {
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
            val devices = runCatching { cameraHelper?.deviceList ?: emptyList() }
                .getOrDefault(emptyList())
                .filter { it.deviceId != device.deviceId }
                .sortedBy { it.deviceId }
            val current = _state.value
            val wasActive = current.activeDevice?.deviceId == device.deviceId

            if (!wasActive) {
                // Only a standby UVC camera was unplugged; keep the live active camera untouched
                _state.value = current.copy(connectedDevices = devices)
                return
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
            Log.w(TAG, "USB permission denied for: ${device.productName}")
            _state.value = _state.value.copy(
                isCameraOpen = false,
                statusMessage = "Izin USB ditolak — colok ulang atau klik Refresh USB"
            )
        }
    }

    companion object {
        private const val TAG = "CustomUvcVideoSource"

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
