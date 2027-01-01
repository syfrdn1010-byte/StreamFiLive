package com.streamfi.live.streaming

import android.graphics.SurfaceTexture
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.util.Log
import android.view.Surface
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.pedro.encoder.input.sources.OrientationConfig
import com.pedro.encoder.input.sources.OrientationForced
import com.pedro.encoder.input.sources.video.VideoSource
import com.serenegiant.usb.Size
import com.serenegiant.usb.UVCCamera
import com.serenegiant.usb.UVCControl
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
 * - Changing USB input resolution/format live at runtime
 * - Hardware UVC controls (brightness, contrast, saturation, sharpness, zoom, focus, WB)
 */
class CustomUvcVideoSource(
    private val preferredResolutionKeyProvider: () -> String? = { null },
    private val onResolutionApplied: (UvcResolutionOption) -> Unit = {}
) : VideoSource() {

    private var cameraHelper: ICameraHelper? = null
    private var running = false
    private var surface: Surface? = null
    private var pendingTargetResolution: UvcResolutionOption? = null
    private var requestedWidth = 1280
    private var requestedHeight = 720
    private var requestedFps = 30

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
            // Re-attach new surface if texture changed
            reattachSurface(surfaceTexture)
            return
        }
        surface = Surface(surfaceTexture)
        val helper = CameraHelper()
        cameraHelper = helper
        helper.setStateCallback(stateCallback)
        running = true
        refreshDeviceList()
    }

    private fun reattachSurface(newTexture: SurfaceTexture) {
        val old = surface
        surface = Surface(newTexture)
        try {
            if (old != null) cameraHelper?.removeSurface(old)
            old?.release()
            surface?.let { cameraHelper?.addSurface(it, false) }
        } catch (e: Exception) {
            Log.w(TAG, "Error reattaching UVC surface", e)
        }
    }

    override fun stop() {
        try {
            surface?.let { cameraHelper?.removeSurface(it) }
        } catch (_: Exception) {
        }
        try {
            surface?.release()
        } catch (_: Exception) {
        }
        surface = null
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
            val helper = cameraHelper
            if (current.isCameraOpen && helper != null) {
                runCatching { surface?.let { helper.removeSurface(it) } }
                runCatching { helper.stopPreview() }
                runCatching { helper.closeCamera() }
            }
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
    fun selectInputResolution(option: UvcResolutionOption) {
        val helper = cameraHelper ?: return
        val raw = option.rawSize ?: findMatchingRawSize(helper.supportedSizeList, option)
        if (raw == null) {
            Log.w(TAG, "Requested UVC size not found in supportedSizeList: ${option.label()}")
            return
        }
        pendingTargetResolution = option
        try {
            surface?.let { helper.removeSurface(it) }
            helper.stopPreview()
            helper.setPreviewSize(raw)
            surfaceTexture?.setDefaultBufferSize(raw.width, raw.height)
            helper.startPreview()
            surface?.let { helper.addSurface(it, false) }

            val applied = option.copy(rawSize = raw)
            _state.value = _state.value.copy(
                activeResolution = applied,
                statusMessage = "Aktif: ${applied.label()}"
            )
            onResolutionApplied(applied)
        } catch (e: Exception) {
            Log.e(TAG, "Failed switching USB resolution to ${option.label()}", e)
            _state.value = _state.value.copy(
                statusMessage = "Resolusi ${option.label()} gagal dibuka, mencoba fallback..."
            )
            // Fallback restart preview
            runCatching {
                helper.startPreview()
                surface?.let { helper.addSurface(it, false) }
            }
        }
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
                .thenByDescending { it.formatType == UVCCamera.UVC_VS_FRAME_MJPEG }
                .thenByDescending { it.fps }
        )
    }

    private fun pickBestInitialOption(options: List<UvcResolutionOption>): UvcResolutionOption? {
        if (options.isEmpty()) return null
        val savedKey = pendingTargetResolution?.key() ?: preferredResolutionKeyProvider()
        if (!savedKey.isNullOrBlank()) {
            options.firstOrNull { it.key() == savedKey }?.let { return it }
        }
        // Try matching requested encoder resolution with MJPEG first
        options.firstOrNull {
            it.width == requestedWidth && it.height == requestedHeight &&
                it.formatType == UVCCamera.UVC_VS_FRAME_MJPEG
        }?.let { return it }

        // Next prefer 1280x720 MJPEG (most stable over USB 2.0 OTG)
        options.firstOrNull {
            it.width == 1280 && it.height == 720 && it.formatType == UVCCamera.UVC_VS_FRAME_MJPEG
        }?.let { return it }

        // Next prefer 1920x1080 MJPEG
        options.firstOrNull {
            it.width == 1920 && it.height == 1080 && it.formatType == UVCCamera.UVC_VS_FRAME_MJPEG
        }?.let { return it }

        return options.first()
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
            cameraHelper?.openCamera()
        }

        override fun onCameraOpen(device: UsbDevice) {
            val helper = cameraHelper ?: return
            val options = extractSupportedOptions(helper)
            val chosen = pickBestInitialOption(options)

            try {
                if (chosen?.rawSize != null) {
                    helper.setPreviewSize(chosen.rawSize)
                    surfaceTexture?.setDefaultBufferSize(chosen.width, chosen.height)
                }
                helper.startPreview()
                surface?.let { helper.addSurface(it, false) }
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
            refreshHardwareControlState()
        }

        override fun onCameraClose(device: UsbDevice) {
            Log.d(TAG, "USB camera closed: ${device.productName}")
            surface?.let { runCatching { cameraHelper?.removeSurface(it) } }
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
