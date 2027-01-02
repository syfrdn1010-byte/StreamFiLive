package com.streamfi.live.streaming

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import android.view.Surface
import com.serenegiant.usb.UVCCamera
import com.streamfi.live.model.UvcResolutionOption
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Kotlin Android USB-Host UVC Bulk MJPEG engine for cameras that stream MJPEG over
 * USB Bulk transfers (such as DJI Osmo Pocket 3 / 4 Pro, Sony a6700 / ZV-E10, etc.).
 *
 * Why this is needed:
 * Android's usbdevfs kernel clamps each USB Bulk read to 16,384 bytes (16 KB).
 * Stock UVCAndroid (libuvc) misinterprets subsequent 16 KB continuation chunks as new UVC
 * payload headers and drops/corrupts every MJPEG frame (resulting in a 0 FPS black screen).
 *
 * This engine:
 * 1. Parses UVC 1.0/1.1/1.5 VS_FORMAT_MJPEG & VS_FRAME_MJPEG descriptors directly.
 * 2. Negotiates VS_PROBE_CONTROL & VS_COMMIT_CONTROL via USB control transfers.
 * 3. Reads 16 KB Bulk IN transfers and reassembles complete MJPEG frames by locking onto
 *    JPEG SOI (0xFF 0xD8) and publishing on JPEG EOI (0xFF 0xD9), handling split 16 KB reads.
 * 4. Decodes MJPEG frames and renders directly to RootEncoder's SurfaceTexture.
 */
class UsbBulkUvcClient(
    private val usbManager: UsbManager
) {
    data class BulkMjpegMode(
        val formatIndex: Int,
        val frameIndex: Int,
        val width: Int,
        val height: Int,
        val fps: Int,
        val frameInterval100ns: Int
    ) {
        fun toResolutionOption(): UvcResolutionOption = UvcResolutionOption(
            width = width,
            height = height,
            fps = fps,
            formatType = UVCCamera.UVC_VS_FRAME_MJPEG,
            rawSize = null
        )
    }

    data class ParsedDescriptors(
        val bcdUvc: Int,
        val vcInterfaceNumber: Int,
        val vsInterfaceNumber: Int,
        val modes: List<BulkMjpegMode>
    )

    interface Listener {
        fun onBulkOpened(
            device: UsbDevice,
            modes: List<UvcResolutionOption>,
            active: UvcResolutionOption
        )
        fun onBulkError(device: UsbDevice, message: String)
        fun onBulkClosed(device: UsbDevice)
    }

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var connection: UsbDeviceConnection? = null
    private var claimedVsInterface: UsbInterface? = null
    private var claimedVcInterface: UsbInterface? = null
    private var renderSurface: Surface? = null
    private var currentDevice: UsbDevice? = null
    private var parsedModes: List<BulkMjpegMode> = emptyList()
    private var activeMode: BulkMjpegMode? = null
    private var currentSurfaceTexture: SurfaceTexture? = null
    private var listener: Listener? = null

    fun isRunning(): Boolean = running.get()

    fun start(
        device: UsbDevice,
        surfaceTexture: SurfaceTexture,
        preferredKey: String?,
        listener: Listener
    ) {
        stop()
        this.currentDevice = device
        this.currentSurfaceTexture = surfaceTexture
        this.listener = listener

        val conn = try {
            usbManager.openDevice(device)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open USB device for Bulk UVC", e)
            listener.onBulkError(device, "Gagal membuka USB: ${e.message}")
            return
        }
        if (conn == null) {
            listener.onBulkError(device, "Izin USB belum diberikan untuk ${device.productName ?: "USB"}")
            return
        }
        connection = conn

        val rawDesc = conn.rawDescriptors
        if (rawDesc == null || rawDesc.isEmpty()) {
            stop()
            listener.onBulkError(device, "Descriptor USB kosong")
            return
        }

        val parsed = parseDescriptors(rawDesc)
        val vsInterface = findBulkVideoStreamingInterface(device, parsed.vsInterfaceNumber)
        val bulkEndpoint = vsInterface?.let { findBulkInEndpoint(it) }
        if (vsInterface == null || bulkEndpoint == null) {
            stop()
            listener.onBulkError(device, "Endpoint Bulk UVC tidak ditemukan")
            return
        }

        if (parsed.modes.isEmpty()) {
            stop()
            listener.onBulkError(device, "Mode MJPEG tidak ditemukan pada perangkat USB")
            return
        }

        parsedModes = parsed.modes.sortedWith(
            compareByDescending<BulkMjpegMode> { it.width * it.height }
                .thenByDescending { it.fps }
        )

        val chosen = pickBestBulkMode(parsedModes, preferredKey)
        activeMode = chosen

        // Claim VS (and optionally VC) interface
        if (!conn.claimInterface(vsInterface, true)) {
            stop()
            listener.onBulkError(device, "Gagal klaim interface video USB (sedang dipakai app lain?)")
            return
        }
        claimedVsInterface = vsInterface

        findVideoControlInterface(device, parsed.vcInterfaceNumber)?.let { vcIntf ->
            if (conn.claimInterface(vcIntf, true)) {
                claimedVcInterface = vcIntf
            }
        }

        val negotiated = negotiateProbeCommit(conn, vsInterface.id, parsed.bcdUvc, chosen)
        if (!negotiated) {
            stop()
            listener.onBulkError(device, "Negosiasi UVC Probe/Commit gagal untuk ${chosen.width}x${chosen.height}")
            return
        }

        startStreamingThread(device, conn, bulkEndpoint, chosen, surfaceTexture, listener)
    }

    fun switchResolution(option: UvcResolutionOption): Boolean {
        val dev = currentDevice ?: return false
        val st = currentSurfaceTexture ?: return false
        val l = listener ?: return false
        val match = parsedModes.firstOrNull {
            it.width == option.width && it.height == option.height && it.fps == option.fps
        } ?: parsedModes.firstOrNull {
            it.width == option.width && it.height == option.height
        } ?: return false

        start(dev, st, match.toResolutionOption().key(), l)
        return true
    }

    fun updateSurfaceTexture(newTexture: SurfaceTexture) {
        currentSurfaceTexture = newTexture
        val mode = activeMode
        if (mode != null) {
            runCatching { newTexture.setDefaultBufferSize(mode.width, mode.height) }
        }
        val old = renderSurface
        renderSurface = Surface(newTexture)
        runCatching { old?.release() }
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        val t = workerThread
        workerThread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(800L) }
        }

        runCatching { renderSurface?.release() }
        renderSurface = null

        val conn = connection
        connection = null
        claimedVsInterface?.let { runCatching { conn?.releaseInterface(it) } }
        claimedVcInterface?.let { runCatching { conn?.releaseInterface(it) } }
        claimedVsInterface = null
        claimedVcInterface = null
        runCatching { conn?.close() }

        val dev = currentDevice
        if (wasRunning && dev != null) {
            listener?.onBulkClosed(dev)
        }
    }

    private fun startStreamingThread(
        device: UsbDevice,
        conn: UsbDeviceConnection,
        endpoint: UsbEndpoint,
        mode: BulkMjpegMode,
        surfaceTexture: SurfaceTexture,
        listener: Listener
    ) {
        runCatching { surfaceTexture.setDefaultBufferSize(mode.width, mode.height) }
        renderSurface = Surface(surfaceTexture)
        running.set(true)

        val optionsList = parsedModes.map { it.toResolutionOption() }
        listener.onBulkOpened(device, optionsList, mode.toResolutionOption())

        val thread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            val readBuf = ByteArray(MAX_BULK_TRANSFER_BYTES)
            val assembler = BulkMjpegFrameAssembler()
            val decodeOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = true
            }
            var reusableBitmap: Bitmap? = null
            val dstRect = Rect(0, 0, mode.width, mode.height)
            var consecutiveErrors = 0

            while (running.get()) {
                val n = try {
                    conn.bulkTransfer(endpoint, readBuf, readBuf.size, 500)
                } catch (e: Exception) {
                    Log.w(TAG, "Bulk transfer exception", e)
                    -1
                }

                if (n < 0) {
                    consecutiveErrors++
                    if (consecutiveErrors > 25 && running.get()) {
                        Log.w(TAG, "Bulk UVC read timeout/error threshold reached")
                        // Keep waiting briefly instead of killing immediately in case camera is still switching mode
                        consecutiveErrors = 0
                    }
                    continue
                }
                consecutiveErrors = 0
                if (n == 0) continue

                val completedJpeg = assembler.feedChunk(readBuf, n)
                if (completedJpeg != null && completedJpeg.size > 128) {
                    try {
                        decodeOpts.inBitmap = reusableBitmap
                        val bmp = try {
                            BitmapFactory.decodeByteArray(completedJpeg, 0, completedJpeg.size, decodeOpts)
                        } catch (_: IllegalArgumentException) {
                            decodeOpts.inBitmap = null
                            reusableBitmap = null
                            BitmapFactory.decodeByteArray(completedJpeg, 0, completedJpeg.size, decodeOpts)
                        }
                        if (bmp != null) {
                            reusableBitmap = bmp
                            val surf = renderSurface
                            if (surf != null && surf.isValid) {
                                val canvas: Canvas? = runCatching { surf.lockCanvas(null) }.getOrNull()
                                if (canvas != null) {
                                    try {
                                        dstRect.set(0, 0, canvas.width, canvas.height)
                                        canvas.drawBitmap(bmp, null, dstRect, null)
                                    } finally {
                                        runCatching { surf.unlockCanvasAndPost(canvas) }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Error decoding/drawing Bulk MJPEG frame", e)
                    }
                }
            }
            runCatching { reusableBitmap?.recycle() }
        }, "StreamFi-BulkUVC")
        workerThread = thread
        thread.start()
    }

    private fun negotiateProbeCommit(
        conn: UsbDeviceConnection,
        vsInterfaceId: Int,
        bcdUvc: Int,
        mode: BulkMjpegMode
    ): Boolean {
        val candidateLengths = when {
            bcdUvc >= 0x0150 -> listOf(48, 34, 26)
            bcdUvc >= 0x0110 -> listOf(34, 48, 26)
            else -> listOf(26, 34, 48)
        }

        var probeLen = candidateLengths.first()
        var probeBuf = ByteArray(probeLen)
        var gotCur = false

        for (len in candidateLengths) {
            val buf = ByteArray(len)
            val r = conn.controlTransfer(
                REQ_TYPE_GET,
                UVC_GET_CUR,
                VS_PROBE_CONTROL,
                vsInterfaceId,
                buf,
                len,
                1000
            )
            if (r >= 26) {
                probeLen = r
                probeBuf = buf.copyOf(probeLen)
                gotCur = true
                break
            }
        }

        if (!gotCur) {
            probeLen = if (bcdUvc >= 0x0110) 34 else 26
            probeBuf = ByteArray(probeLen)
        }

        // Set bmHint = 1 (dwFrameInterval), bFormatIndex, bFrameIndex, dwFrameInterval
        probeBuf[0] = 0x01
        probeBuf[1] = 0x00
        probeBuf[2] = (mode.formatIndex and 0xFF).toByte()
        probeBuf[3] = (mode.frameIndex and 0xFF).toByte()
        writeU32Le(probeBuf, 4, mode.frameInterval100ns)

        val setProbe = conn.controlTransfer(
            REQ_TYPE_SET,
            UVC_SET_CUR,
            VS_PROBE_CONTROL,
            vsInterfaceId,
            probeBuf,
            probeLen,
            1000
        )
        if (setProbe < 0) {
            Log.e(TAG, "VS_PROBE SET_CUR failed: $setProbe (len=$probeLen)")
            return false
        }

        // Read back camera-negotiated probe parameters
        val getProbe = conn.controlTransfer(
            REQ_TYPE_GET,
            UVC_GET_CUR,
            VS_PROBE_CONTROL,
            vsInterfaceId,
            probeBuf,
            probeLen,
            1000
        )
        if (getProbe < 0) {
            Log.w(TAG, "VS_PROBE GET_CUR returned $getProbe, continuing with SET_CUR values")
        }

        val setCommit = conn.controlTransfer(
            REQ_TYPE_SET,
            UVC_SET_CUR,
            VS_COMMIT_CONTROL,
            vsInterfaceId,
            probeBuf,
            probeLen,
            1000
        )
        if (setCommit < 0) {
            Log.e(TAG, "VS_COMMIT SET_CUR failed: $setCommit")
            return false
        }
        Log.i(TAG, "Bulk UVC negotiated ${mode.width}x${mode.height}@${mode.fps}fps (fmt=${mode.formatIndex}, frm=${mode.frameIndex}, len=$probeLen)")
        return true
    }

    private fun pickBestBulkMode(
        modes: List<BulkMjpegMode>,
        preferredKey: String?
    ): BulkMjpegMode {
        if (!preferredKey.isNullOrBlank()) {
            modes.firstOrNull { it.toResolutionOption().key() == preferredKey }?.let { return it }
        }
        // Prefer 1920x1080 @ 30fps (great balance of quality & decode speed on Android)
        modes.firstOrNull { it.width == 1920 && it.height == 1080 && it.fps == 30 }?.let { return it }
        modes.firstOrNull { it.width == 1920 && it.height == 1080 }?.let { return it }
        // Next prefer 1280x720 @ 30fps
        modes.firstOrNull { it.width == 1280 && it.height == 720 && it.fps == 30 }?.let { return it }
        modes.firstOrNull { it.width == 1280 && it.height == 720 }?.let { return it }
        // Otherwise pick highest available (e.g. 3840x2160 @ 30fps)
        return modes.first()
    }

    /**
     * Stateful Bulk MJPEG frame reassembler that handles Android's 16,384-byte bulk read clamp.
     * Locks onto JPEG SOI (FF D8), accumulates split 16 KB continuation reads, and emits on EOI (FF D9).
     */
    class BulkMjpegFrameAssembler {
        private val frameOut = ByteArrayOutputStream(256 * 1024)
        private var inFrame = false
        private var prevChunkWasFullBulk = false

        fun feedChunk(buf: ByteArray, len: Int): ByteArray? {
            if (len <= 0) return null

            var completed: ByteArray? = null
            var payloadOffset = 0
            var isUvcEof = false

            val headerLen = buf[0].toInt() and 0xFF
            val bfh = if (len >= 2) (buf[1].toInt() and 0xFF) else 0
            val looksLikeUvcHeader = headerLen in 2..12 && headerLen < len && (bfh and 0x80) != 0
            val hasSoiAfterHeader = looksLikeUvcHeader &&
                (headerLen + 1 < len) &&
                buf[headerLen] == 0xFF.toByte() &&
                buf[headerLen + 1] == 0xD8.toByte()

            if (hasSoiAfterHeader) {
                // Brand-new MJPEG frame starting cleanly after UVC payload header
                if (inFrame && frameOut.size() > 128) {
                    val existing = frameOut.toByteArray()
                    val eoi = findJpegEoi(existing, existing.size)
                    if (eoi > 0) completed = existing.copyOf(eoi)
                }
                frameOut.reset()
                inFrame = true
                payloadOffset = headerLen
                isUvcEof = (bfh and 0x02) != 0
            } else if (!inFrame) {
                // Not in a frame yet: scan for raw JPEG SOI (FF D8)
                val soi = findJpegSoi(buf, len)
                if (soi < 0) {
                    prevChunkWasFullBulk = (len >= MAX_BULK_TRANSFER_BYTES)
                    return null
                }
                frameOut.reset()
                inFrame = true
                payloadOffset = soi
            } else {
                // Already inside an active MJPEG frame:
                // If previous read was a short packet (< 16 KB), this chunk is a new UVC payload
                // with its own UVC header; if previous read hit 16 KB, this is raw continuation data!
                if (!prevChunkWasFullBulk && looksLikeUvcHeader) {
                    payloadOffset = headerLen
                    isUvcEof = (bfh and 0x02) != 0
                } else {
                    payloadOffset = 0
                }
            }

            val payloadLen = len - payloadOffset
            if (payloadLen > 0) {
                // Guard against runaway corrupt buffer (> 8 MB)
                if (frameOut.size() + payloadLen > MAX_FRAME_BYTES) {
                    frameOut.reset()
                    inFrame = false
                    prevChunkWasFullBulk = (len >= MAX_BULK_TRANSFER_BYTES)
                    return completed
                }
                frameOut.write(buf, payloadOffset, payloadLen)
            }

            val isShortPacket = len < MAX_BULK_TRANSFER_BYTES
            prevChunkWasFullBulk = !isShortPacket

            if (inFrame && (isShortPacket || isUvcEof)) {
                val bytes = frameOut.toByteArray()
                val eoiEnd = findJpegEoi(bytes, bytes.size)
                if (eoiEnd > 0) {
                    completed = if (eoiEnd == bytes.size) bytes else bytes.copyOf(eoiEnd)
                    frameOut.reset()
                    inFrame = false
                }
            }

            return completed
        }

        private fun findJpegSoi(buf: ByteArray, len: Int): Int {
            for (i in 0 until len - 1) {
                if (buf[i] == 0xFF.toByte() && buf[i + 1] == 0xD8.toByte()) {
                    return i
                }
            }
            return -1
        }

        private fun findJpegEoi(buf: ByteArray, len: Int): Int {
            // Search backwards from the end since EOI is at the tail of the JPEG frame
            for (i in len - 2 downTo 0) {
                if (buf[i] == 0xFF.toByte() && buf[i + 1] == 0xD9.toByte()) {
                    return i + 2
                }
            }
            return -1
        }
    }

    companion object {
        private const val TAG = "UsbBulkUvcClient"
        const val MAX_BULK_TRANSFER_BYTES = 16384
        private const val MAX_FRAME_BYTES = 8 * 1024 * 1024

        private const val USB_SUBCLASS_VIDEOCONTROL = 1
        private const val USB_SUBCLASS_VIDEOSTREAMING = 2
        private const val USB_DT_INTERFACE = 0x04
        private const val USB_DT_CS_INTERFACE = 0x24
        private const val VC_HEADER = 0x01
        private const val VS_FORMAT_MJPEG = 0x06
        private const val VS_FRAME_MJPEG = 0x07

        private const val REQ_TYPE_SET = 0x21
        private const val REQ_TYPE_GET = 0xA1
        private const val UVC_SET_CUR = 0x01
        private const val UVC_GET_CUR = 0x81
        private const val VS_PROBE_CONTROL = 0x0100
        private const val VS_COMMIT_CONTROL = 0x0200

        /**
         * Returns true if the USB device streams video via a USB Bulk IN endpoint (rather than
         * Isochronous), such as DJI Osmo Pocket 3 / 4 Pro and Sony USB Streaming cameras.
         */
        fun isBulkUvcDevice(device: UsbDevice): Boolean {
            var hasBulkVideoIn = false
            var hasIsocVideoIn = false
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == UsbConstants.USB_CLASS_VIDEO &&
                    intf.interfaceSubclass == USB_SUBCLASS_VIDEOSTREAMING
                ) {
                    for (e in 0 until intf.endpointCount) {
                        val ep = intf.getEndpoint(e)
                        if (ep.direction == UsbConstants.USB_DIR_IN) {
                            when (ep.type) {
                                UsbConstants.USB_ENDPOINT_XFER_BULK -> hasBulkVideoIn = true
                                UsbConstants.USB_ENDPOINT_XFER_ISOC -> hasIsocVideoIn = true
                            }
                        }
                    }
                }
            }
            return hasBulkVideoIn && !hasIsocVideoIn
        }

        private fun findBulkVideoStreamingInterface(device: UsbDevice, preferredId: Int): UsbInterface? {
            var fallback: UsbInterface? = null
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == UsbConstants.USB_CLASS_VIDEO &&
                    intf.interfaceSubclass == USB_SUBCLASS_VIDEOSTREAMING &&
                    findBulkInEndpoint(intf) != null
                ) {
                    if (preferredId < 0 || intf.id == preferredId) return intf
                    if (fallback == null) fallback = intf
                }
            }
            return fallback
        }

        private fun findVideoControlInterface(device: UsbDevice, preferredId: Int): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == UsbConstants.USB_CLASS_VIDEO &&
                    intf.interfaceSubclass == USB_SUBCLASS_VIDEOCONTROL
                ) {
                    if (preferredId < 0 || intf.id == preferredId) return intf
                }
            }
            return null
        }

        private fun findBulkInEndpoint(intf: UsbInterface): UsbEndpoint? {
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.direction == UsbConstants.USB_DIR_IN &&
                    ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK
                ) {
                    return ep
                }
            }
            return null
        }

        /**
         * Parses raw USB configuration descriptors for UVC version, VC/VS interface numbers,
         * and all MJPEG frame modes (width, height, discrete FPS intervals).
         */
        fun parseDescriptors(raw: ByteArray): ParsedDescriptors {
            var pos = 0
            var curIntfNum = -1
            var curClass = -1
            var curSubClass = -1
            var bcdUvc = 0x0110
            var vcIntf = -1
            var vsIntf = -1
            var activeMjpegFormatIndex = -1
            val modes = mutableListOf<BulkMjpegMode>()
            val seen = HashSet<String>()

            while (pos + 2 <= raw.size) {
                val len = raw[pos].toInt() and 0xFF
                if (len < 2 || pos + len > raw.size) break
                val type = raw[pos + 1].toInt() and 0xFF

                if (type == USB_DT_INTERFACE && len >= 9) {
                    curIntfNum = raw[pos + 2].toInt() and 0xFF
                    curClass = raw[pos + 5].toInt() and 0xFF
                    curSubClass = raw[pos + 6].toInt() and 0xFF
                    if (curClass == UsbConstants.USB_CLASS_VIDEO && curSubClass == USB_SUBCLASS_VIDEOCONTROL) {
                        vcIntf = curIntfNum
                    } else if (curClass == UsbConstants.USB_CLASS_VIDEO && curSubClass == USB_SUBCLASS_VIDEOSTREAMING) {
                        if (vsIntf < 0) vsIntf = curIntfNum
                    }
                    activeMjpegFormatIndex = -1
                } else if (type == USB_DT_CS_INTERFACE && curClass == UsbConstants.USB_CLASS_VIDEO && len >= 3) {
                    val subType = raw[pos + 2].toInt() and 0xFF
                    if (curSubClass == USB_SUBCLASS_VIDEOCONTROL && subType == VC_HEADER && len >= 5) {
                        bcdUvc = readU16Le(raw, pos + 3)
                    } else if (curSubClass == USB_SUBCLASS_VIDEOSTREAMING) {
                        when (subType) {
                            VS_FORMAT_MJPEG -> {
                                if (len >= 4) {
                                    activeMjpegFormatIndex = raw[pos + 3].toInt() and 0xFF
                                    vsIntf = curIntfNum
                                }
                            }
                            VS_FRAME_MJPEG -> {
                                if (activeMjpegFormatIndex > 0 && len >= 26) {
                                    val frameIdx = raw[pos + 3].toInt() and 0xFF
                                    val w = readU16Le(raw, pos + 5)
                                    val h = readU16Le(raw, pos + 7)
                                    val defaultInterval = readU32Le(raw, pos + 21).coerceAtLeast(1)
                                    val intervalType = raw[pos + 25].toInt() and 0xFF

                                    val intervals = mutableListOf<Int>()
                                    if (intervalType > 0) {
                                        for (k in 0 until intervalType) {
                                            val off = pos + 26 + k * 4
                                            if (off + 4 <= pos + len) {
                                                val iv = readU32Le(raw, off)
                                                if (iv > 0) intervals.add(iv)
                                            }
                                        }
                                    }
                                    if (intervals.isEmpty()) intervals.add(defaultInterval)

                                    for (iv in intervals) {
                                        val fps = (10_000_000L / iv.toLong()).toInt().coerceIn(1, 120)
                                        val key = "${w}x${h}_${fps}"
                                        if (w > 0 && h > 0 && seen.add(key)) {
                                            modes.add(
                                                BulkMjpegMode(
                                                    formatIndex = activeMjpegFormatIndex,
                                                    frameIndex = frameIdx,
                                                    width = w,
                                                    height = h,
                                                    fps = fps,
                                                    frameInterval100ns = iv
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                            else -> {
                                // Reset active MJPEG format if a different format descriptor starts
                                if (subType == 0x04 || subType == 0x10 || subType == 0x13) {
                                    activeMjpegFormatIndex = -1
                                }
                            }
                        }
                    }
                }
                pos += len
            }

            return ParsedDescriptors(
                bcdUvc = bcdUvc,
                vcInterfaceNumber = vcIntf,
                vsInterfaceNumber = vsIntf,
                modes = modes
            )
        }

        private fun readU16Le(buf: ByteArray, offset: Int): Int {
            return (buf[offset].toInt() and 0xFF) or
                ((buf[offset + 1].toInt() and 0xFF) shl 8)
        }

        private fun readU32Le(buf: ByteArray, offset: Int): Int {
            return (buf[offset].toInt() and 0xFF) or
                ((buf[offset + 1].toInt() and 0xFF) shl 8) or
                ((buf[offset + 2].toInt() and 0xFF) shl 16) or
                ((buf[offset + 3].toInt() and 0xFF) shl 24)
        }

        private fun writeU32Le(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }
    }
}
