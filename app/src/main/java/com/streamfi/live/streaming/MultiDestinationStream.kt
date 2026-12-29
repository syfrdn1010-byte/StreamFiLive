package com.streamfi.live.streaming

import android.content.Context
import android.media.MediaCodec
import android.util.Log
import com.pedro.common.AudioCodec
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.video.VideoSource
import com.pedro.library.base.StreamBase
import com.pedro.library.util.streamclient.RtmpStreamClient
import com.pedro.library.util.streamclient.SrtStreamClient
import com.pedro.library.util.streamclient.StreamBaseClient
import com.pedro.library.util.streamclient.StreamClientListener
import com.pedro.rtmp.rtmp.RtmpClient
import com.pedro.srt.srt.SrtClient
import com.streamfi.live.model.ConnectionState
import com.streamfi.live.model.StreamDestination
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Dynamic multi-destination streaming engine extending RootEncoder's StreamBase.
 * Allows simultaneous live streaming to YouTube, Facebook, TikTok, Custom RTMP/RTMPS, and SRT
 * with independent connection state, throughput tracking, and clean encoder start/stop lifecycle.
 */
class MultiDestinationStream(
    context: Context,
    videoSource: VideoSource,
    audioSource: AudioSource,
    private val listener: DestinationEventListener
) : StreamBase(context, videoSource, audioSource) {

    interface DestinationEventListener {
        fun onDestinationStateChanged(
            destinationId: String,
            state: ConnectionState,
            error: String? = null
        )

        fun onDestinationBitrate(destinationId: String, bitrateBps: Long)
    }

    private sealed class ClientWrapper {
        abstract val isStreaming: Boolean
        abstract fun setVideoCodec(codec: VideoCodec)
        abstract fun setAudioCodec(codec: AudioCodec)
        abstract fun setAudioInfo(sampleRate: Int, isStereo: Boolean)
        abstract fun setVideoInfo(sps: ByteBuffer, pps: ByteBuffer?, vps: ByteBuffer?)
        abstract fun sendAudio(audioBuffer: ByteBuffer, info: MediaCodec.BufferInfo)
        abstract fun sendVideo(videoBuffer: ByteBuffer, info: MediaCodec.BufferInfo)
        abstract fun connect(url: String)
        abstract fun disconnect()
        abstract val streamClient: StreamBaseClient

        class Rtmp(val client: RtmpClient, override val streamClient: RtmpStreamClient) : ClientWrapper() {
            override val isStreaming: Boolean get() = client.isStreaming
            override fun setVideoCodec(codec: VideoCodec) = client.setVideoCodec(codec)
            override fun setAudioCodec(codec: AudioCodec) = client.setAudioCodec(codec)
            override fun setAudioInfo(sampleRate: Int, isStereo: Boolean) =
                client.setAudioInfo(sampleRate, isStereo)

            override fun setVideoInfo(sps: ByteBuffer, pps: ByteBuffer?, vps: ByteBuffer?) =
                client.setVideoInfo(sps, pps, vps)

            override fun sendAudio(audioBuffer: ByteBuffer, info: MediaCodec.BufferInfo) =
                client.sendAudio(audioBuffer, info)

            override fun sendVideo(videoBuffer: ByteBuffer, info: MediaCodec.BufferInfo) =
                client.sendVideo(videoBuffer, info)

            override fun connect(url: String) = client.connect(url)
            override fun disconnect() = client.disconnect()
        }

        class Srt(val client: SrtClient, override val streamClient: SrtStreamClient) : ClientWrapper() {
            override val isStreaming: Boolean get() = client.isStreaming
            override fun setVideoCodec(codec: VideoCodec) = client.setVideoCodec(codec)
            override fun setAudioCodec(codec: AudioCodec) = client.setAudioCodec(codec)
            override fun setAudioInfo(sampleRate: Int, isStereo: Boolean) =
                client.setAudioInfo(sampleRate, isStereo)

            override fun setVideoInfo(sps: ByteBuffer, pps: ByteBuffer?, vps: ByteBuffer?) =
                client.setVideoInfo(sps, pps, vps)

            override fun sendAudio(audioBuffer: ByteBuffer, info: MediaCodec.BufferInfo) =
                client.sendAudio(audioBuffer, info)

            override fun sendVideo(videoBuffer: ByteBuffer, info: MediaCodec.BufferInfo) =
                client.sendVideo(videoBuffer, info)

            override fun connect(url: String) = client.connect(url)
            override fun disconnect() = client.disconnect()
        }
    }

    private val streamClientListener = object : StreamClientListener {
        override fun onRequestKeyframe() {
            requestKeyframe()
        }
    }

    private val clients = ConcurrentHashMap<String, ClientWrapper>()
    private var currentVideoCodec: VideoCodec = VideoCodec.H264
    private var currentAudioCodec: AudioCodec = AudioCodec.AAC
    private var cachedSampleRate: Int = 44100
    private var cachedIsStereo: Boolean = true
    private var cachedSps: ByteBuffer? = null
    private var cachedPps: ByteBuffer? = null
    private var cachedVps: ByteBuffer? = null

    fun hasActiveDestinations(): Boolean = clients.isNotEmpty()

    fun activeDestinationCount(): Int = clients.size

    fun startDestination(destination: StreamDestination) {
        val endpoint = destination.buildEndpointUrl()
        if (endpoint.isBlank()) {
            listener.onDestinationStateChanged(
                destination.id,
                ConnectionState.ERROR,
                "URL / Stream Key kosong"
            )
            return
        }

        // Disconnect existing client for this ID if reconnecting
        clients.remove(destination.id)?.let { old ->
            runCatching { old.disconnect() }
        }

        val checker = object : ConnectChecker {
            override fun onConnectionStarted(url: String) {
                listener.onDestinationStateChanged(destination.id, ConnectionState.CONNECTING)
            }

            override fun onConnectionSuccess() {
                listener.onDestinationStateChanged(destination.id, ConnectionState.LIVE)
            }

            override fun onConnectionFailed(reason: String) {
                listener.onDestinationStateChanged(destination.id, ConnectionState.ERROR, reason)
            }

            override fun onDisconnect() {
                listener.onDestinationStateChanged(destination.id, ConnectionState.IDLE)
            }

            override fun onAuthError() {
                listener.onDestinationStateChanged(
                    destination.id,
                    ConnectionState.ERROR,
                    "Auth error (periksa Stream Key)"
                )
            }

            override fun onAuthSuccess() {}

            override fun onNewBitrate(bitrate: Long) {
                listener.onDestinationBitrate(destination.id, bitrate)
            }
        }

        val isSrt = destination.platform.isSrt || endpoint.startsWith("srt://", ignoreCase = true)
        val wrapper: ClientWrapper = if (isSrt) {
            val srt = SrtClient(checker)
            ClientWrapper.Srt(srt, SrtStreamClient(srt, streamClientListener))
        } else {
            val rtmp = RtmpClient(checker)
            ClientWrapper.Rtmp(rtmp, RtmpStreamClient(rtmp, streamClientListener))
        }

        wrapper.setVideoCodec(currentVideoCodec)
        wrapper.setAudioCodec(currentAudioCodec)
        wrapper.setAudioInfo(cachedSampleRate, cachedIsStereo)

        val encoderAlreadyRunning = isStreaming
        clients[destination.id] = wrapper

        if (!encoderAlreadyRunning) {
            try {
                super.startStream("")
            } catch (e: Exception) {
                Log.e(TAG, "Failed starting StreamBase encoder", e)
                clients.remove(destination.id)
                listener.onDestinationStateChanged(
                    destination.id,
                    ConnectionState.ERROR,
                    "Encoder gagal mulai: ${e.message}"
                )
                return
            }
        } else {
            // Feed cached SPS/PPS/VPS to newly attached destination and request immediate keyframe
            cachedSps?.let { sps ->
                wrapper.setVideoInfo(sps.duplicate(), cachedPps?.duplicate(), cachedVps?.duplicate())
            }
            requestKeyframe()
        }

        if (wrapper is ClientWrapper.Rtmp) {
            val res = super.getVideoResolution()
            wrapper.client.setVideoResolution(res.width, res.height)
            wrapper.client.setFps(super.getVideoFps())
        }

        listener.onDestinationStateChanged(destination.id, ConnectionState.CONNECTING)
        try {
            wrapper.connect(endpoint)
        } catch (e: Exception) {
            Log.e(TAG, "Failed connecting destination ${destination.name}", e)
            clients.remove(destination.id)
            listener.onDestinationStateChanged(
                destination.id,
                ConnectionState.ERROR,
                e.message ?: "Koneksi gagal"
            )
            if (clients.isEmpty() && isStreaming) {
                super.stopStream()
            }
        }
    }

    fun stopDestination(destinationId: String) {
        val wrapper = clients.remove(destinationId)
        if (wrapper != null) {
            runCatching { wrapper.disconnect() }
        }
        listener.onDestinationStateChanged(destinationId, ConnectionState.IDLE)
        if (clients.isEmpty() && isStreaming) {
            runCatching { super.stopStream() }
        }
    }

    fun stopAllDestinations() {
        val ids = clients.keys.toList()
        ids.forEach { id ->
            clients.remove(id)?.let { runCatching { it.disconnect() } }
            listener.onDestinationStateChanged(id, ConnectionState.IDLE)
        }
        if (isStreaming) {
            runCatching { super.stopStream() }
        }
    }

    override fun getStreamClient(): StreamBaseClient {
        return clients.values.firstOrNull()?.streamClient
            ?: throw IllegalStateException("Tidak ada tujuan streaming yang aktif")
    }

    override fun setVideoCodecImp(codec: VideoCodec) {
        currentVideoCodec = codec
        clients.values.forEach { it.setVideoCodec(codec) }
    }

    override fun setAudioCodecImp(codec: AudioCodec) {
        currentAudioCodec = codec
        clients.values.forEach { it.setAudioCodec(codec) }
    }

    override fun startStreamImp(endPoint: String) {
        // Handled per-destination in startDestination()
    }

    override fun stopStreamImp() {
        clients.values.forEach { runCatching { it.disconnect() } }
        clients.clear()
    }

    override fun onAudioInfoImp(sampleRate: Int, isStereo: Boolean) {
        cachedSampleRate = sampleRate
        cachedIsStereo = isStereo
        clients.values.forEach { it.setAudioInfo(sampleRate, isStereo) }
    }

    override fun getAudioDataImp(audioBuffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        clients.values.forEach { client ->
            if (client.isStreaming) {
                client.sendAudio(audioBuffer.duplicate(), info)
            }
        }
    }

    override fun onVideoInfoImp(sps: ByteBuffer, pps: ByteBuffer?, vps: ByteBuffer?) {
        cachedSps = cloneBuffer(sps)
        cachedPps = pps?.let { cloneBuffer(it) }
        cachedVps = vps?.let { cloneBuffer(it) }
        clients.values.forEach {
            it.setVideoInfo(sps.duplicate(), pps?.duplicate(), vps?.duplicate())
        }
    }

    override fun getVideoDataImp(videoBuffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        clients.values.forEach { client ->
            if (client.isStreaming) {
                client.sendVideo(videoBuffer.duplicate(), info)
            }
        }
    }

    private fun cloneBuffer(original: ByteBuffer): ByteBuffer {
        val dup = original.duplicate()
        val copy = ByteBuffer.allocate(dup.remaining())
        copy.put(dup)
        copy.flip()
        return copy
    }

    companion object {
        private const val TAG = "MultiDestinationStream"
    }
}
