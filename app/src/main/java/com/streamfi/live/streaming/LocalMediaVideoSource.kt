package com.streamfi.live.streaming

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.pedro.encoder.input.sources.OrientationConfig
import com.pedro.encoder.input.sources.OrientationForced
import com.pedro.encoder.input.sources.video.VideoSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LocalVideoPlaybackState(
    val activeUri: String? = null,
    val isPrepared: Boolean = false,
    val isPlaying: Boolean = false,
    val isLooping: Boolean = true,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val volume: Float = 1f,
    val errorMessage: String? = null
)

/**
 * Hardware-accelerated local video playback VideoSource for RootEncoder.
 * Renders MP4/MOV/MKV/WebM videos via Android MediaPlayer directly onto RootEncoder's
 * OpenGL SurfaceTexture so switching between UVC cameras, phone cameras, local videos,
 * and photos works seamlessly without dropping RTMP/SRT connections or stopping MP4 recording.
 */
class LocalMediaVideoSource(
    private val context: Context,
    private val onFirstFrameRendered: () -> Unit = {}
) : VideoSource() {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mediaPlayer: MediaPlayer? = null
    private var renderSurface: Surface? = null
    private var running = false
    private var currentUri: Uri? = null
    private var looping = true
    private var volume = 1f
    private var startPositionMs = 0
    private var firstFrameNotified = false

    private val _playbackState = MutableStateFlow(LocalVideoPlaybackState())
    val playbackState: StateFlow<LocalVideoPlaybackState> = _playbackState.asStateFlow()

    private val progressPoller = object : Runnable {
        override fun run() {
            if (!running) return
            val mp = mediaPlayer
            if (mp != null) {
                runCatching {
                    val pos = mp.currentPosition.toLong().coerceAtLeast(0L)
                    val dur = mp.duration.toLong().coerceAtLeast(0L)
                    val playing = mp.isPlaying
                    val cur = _playbackState.value
                    if (cur.positionMs != pos || cur.durationMs != dur || cur.isPlaying != playing) {
                        _playbackState.value = cur.copy(
                            positionMs = pos,
                            durationMs = dur,
                            isPlaying = playing
                        )
                    }
                }
            }
            mainHandler.postDelayed(this, 250L)
        }
    }

    fun configureMedia(
        uri: Uri,
        loop: Boolean = true,
        volumeLevel: Float = 1f,
        resumePositionMs: Int = 0
    ) {
        currentUri = uri
        looping = loop
        volume = volumeLevel.coerceIn(0f, 1f)
        startPositionMs = resumePositionMs.coerceAtLeast(0)
        _playbackState.value = _playbackState.value.copy(
            activeUri = uri.toString(),
            isLooping = looping,
            volume = volume,
            errorMessage = null
        )
        if (running) {
            val st = surfaceTexture
            if (st != null) {
                openPlayerOnSurface(st)
            }
        }
    }

    override fun create(width: Int, height: Int, fps: Int, rotation: Int): Boolean = true

    override fun start(surfaceTexture: SurfaceTexture) {
        this.surfaceTexture = surfaceTexture
        running = true
        firstFrameNotified = false
        openPlayerOnSurface(surfaceTexture)
        mainHandler.removeCallbacks(progressPoller)
        mainHandler.postDelayed(progressPoller, 250L)
    }

    private fun openPlayerOnSurface(st: SurfaceTexture) {
        releasePlayerOnly()
        val uri = currentUri
        if (uri == null) {
            _playbackState.value = _playbackState.value.copy(
                isPrepared = false,
                isPlaying = false,
                errorMessage = "Belum ada file video dipilih"
            )
            return
        }

        try {
            val surface = renderSurface?.takeIf { it.isValid } ?: Surface(st).also {
                renderSurface = it
            }
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                setDataSource(appContext, uri)
                setSurface(surface)
                isLooping = looping
                setVolume(volume, volume)
                setOnVideoSizeChangedListener { _, vw, vh ->
                    if (vw > 0 && vh > 0) {
                        runCatching { st.setDefaultBufferSize(vw, vh) }
                        _playbackState.value = _playbackState.value.copy(
                            videoWidth = vw,
                            videoHeight = vh
                        )
                    }
                }
                setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && !firstFrameNotified) {
                        firstFrameNotified = true
                        onFirstFrameRendered()
                    }
                    false
                }
                setOnPreparedListener { player ->
                    if (!running) {
                        runCatching { player.release() }
                        return@setOnPreparedListener
                    }
                    val vw = player.videoWidth
                    val vh = player.videoHeight
                    if (vw > 0 && vh > 0) {
                        runCatching { st.setDefaultBufferSize(vw, vh) }
                    }
                    if (startPositionMs > 0 && startPositionMs < player.duration) {
                        runCatching { player.seekTo(startPositionMs) }
                    }
                    player.start()
                    _playbackState.value = _playbackState.value.copy(
                        isPrepared = true,
                        isPlaying = true,
                        durationMs = player.duration.toLong().coerceAtLeast(0L),
                        positionMs = startPositionMs.toLong(),
                        videoWidth = vw,
                        videoHeight = vh,
                        errorMessage = null
                    )
                    // Fallback first-frame notification in case device omits MEDIA_INFO_VIDEO_RENDERING_START
                    mainHandler.postDelayed({
                        if (running && !firstFrameNotified) {
                            firstFrameNotified = true
                            onFirstFrameRendered()
                        }
                    }, 120L)
                }
                setOnCompletionListener { player ->
                    if (!looping) {
                        _playbackState.value = _playbackState.value.copy(
                            isPlaying = false,
                            positionMs = player.duration.toLong().coerceAtLeast(0L)
                        )
                    }
                }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "MediaPlayer error what=$what extra=$extra uri=$uri")
                    _playbackState.value = _playbackState.value.copy(
                        isPrepared = false,
                        isPlaying = false,
                        errorMessage = "Video gagal diputar (kode $what/$extra)"
                    )
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp
        } catch (e: Exception) {
            Log.e(TAG, "Failed opening local video $uri", e)
            _playbackState.value = _playbackState.value.copy(
                isPrepared = false,
                isPlaying = false,
                errorMessage = "Gagal memuat video: ${e.message}"
            )
        }
    }

    fun play() {
        runCatching {
            val mp = mediaPlayer ?: return
            if (!mp.isPlaying) {
                mp.start()
                _playbackState.value = _playbackState.value.copy(isPlaying = true)
            }
        }
    }

    fun pause() {
        runCatching {
            val mp = mediaPlayer ?: return
            if (mp.isPlaying) {
                mp.pause()
                _playbackState.value = _playbackState.value.copy(isPlaying = false)
            }
        }
    }

    fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (runCatching { mp.isPlaying }.getOrDefault(false)) pause() else play()
    }

    fun restart() {
        runCatching {
            val mp = mediaPlayer ?: return
            mp.seekTo(0)
            if (!mp.isPlaying) mp.start()
            _playbackState.value = _playbackState.value.copy(isPlaying = true, positionMs = 0L)
        }
    }

    fun seekTo(positionMs: Long) {
        runCatching {
            val mp = mediaPlayer ?: return
            val clamped = positionMs.toInt().coerceIn(0, mp.duration.coerceAtLeast(0))
            mp.seekTo(clamped)
            _playbackState.value = _playbackState.value.copy(positionMs = clamped.toLong())
        }
    }

    fun setLooping(enabled: Boolean) {
        looping = enabled
        runCatching { mediaPlayer?.isLooping = enabled }
        _playbackState.value = _playbackState.value.copy(isLooping = enabled)
    }

    fun setVolume(level: Float) {
        volume = level.coerceIn(0f, 1f)
        runCatching { mediaPlayer?.setVolume(volume, volume) }
        _playbackState.value = _playbackState.value.copy(volume = volume)
    }

    fun getCurrentPositionMs(): Int {
        return runCatching { mediaPlayer?.currentPosition ?: 0 }.getOrDefault(0)
    }

    private fun releasePlayerOnly() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.setSurface(null) }
            runCatching { mp.release() }
        }
    }

    override fun stop() {
        running = false
        mainHandler.removeCallbacks(progressPoller)
        releasePlayerOnly()
        // CRITICAL: Always release Surface so RootEncoder's SurfaceTexture is completely detached
        // before Camera2 / UVC / Photo connects to the BufferQueue!
        val surf = renderSurface
        renderSurface = null
        if (surf != null) {
            runCatching { surf.release() }
        }
        _playbackState.value = _playbackState.value.copy(isPlaying = false)
    }

    override fun release() {
        stop()
    }

    override fun isRunning(): Boolean = running

    override fun getOrientationConfig(): OrientationConfig =
        OrientationConfig(forced = OrientationForced.LANDSCAPE)

    companion object {
        private const val TAG = "LocalMediaVideoSource"
    }
}
