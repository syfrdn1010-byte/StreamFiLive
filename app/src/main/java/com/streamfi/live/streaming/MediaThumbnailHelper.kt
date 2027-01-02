package com.streamfi.live.streaming

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log

data class MediaMetadataInfo(
    val displayName: String,
    val durationMs: Long = 0L,
    val thumbnail: Bitmap? = null
)

/**
 * Loads display names, durations, and compact 16:9 thumbnails for user-selected
 * local video and photo switcher inputs.
 */
object MediaThumbnailHelper {

    private const val TAG = "MediaThumbnailHelper"
    private const val THUMB_W = 240
    private const val THUMB_H = 135

    fun extractVideoInfo(context: Context, uri: Uri, fallbackLabel: String): MediaMetadataInfo {
        val name = queryDisplayName(context, uri) ?: fallbackLabel
        var duration = 0L
        var thumb: Bitmap? = null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val frameTimeUs = if (duration > 1500L) 1_000_000L else 0L
            val raw = retriever.getFrameAtTime(frameTimeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
            if (raw != null) {
                thumb = scaleThumb(raw)
                if (thumb !== raw) raw.recycle()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed extracting video metadata for $uri", e)
        } finally {
            runCatching { retriever.release() }
        }
        return MediaMetadataInfo(displayName = cleanLabel(name, fallbackLabel), durationMs = duration, thumbnail = thumb)
    }

    fun extractPhotoInfo(context: Context, uri: Uri, fallbackLabel: String): MediaMetadataInfo {
        val name = queryDisplayName(context, uri) ?: fallbackLabel
        var thumb: Bitmap? = null
        try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
            if (opts.outWidth > 0 && opts.outHeight > 0) {
                var sample = 1
                while (opts.outWidth / sample > THUMB_W * 2 && opts.outHeight / sample > THUMB_H * 2) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                }
                if (raw != null) {
                    thumb = scaleThumb(raw)
                    if (thumb !== raw) raw.recycle()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed extracting photo thumbnail for $uri", e)
        }
        return MediaMetadataInfo(displayName = cleanLabel(name, fallbackLabel), durationMs = 0L, thumbnail = thumb)
    }

    fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    private fun cleanLabel(raw: String, fallback: String): String {
        val noExt = raw.substringBeforeLast('.').trim()
        return if (noExt.isNotBlank()) noExt.take(18) else fallback
    }

    private fun scaleThumb(raw: Bitmap): Bitmap {
        val scale = minOf(THUMB_W.toFloat() / raw.width, THUMB_H.toFloat() / raw.height, 1f)
        if (scale >= 1f) return raw
        return Bitmap.createScaledBitmap(
            raw,
            (raw.width * scale).toInt().coerceAtLeast(1),
            (raw.height * scale).toInt().coerceAtLeast(1),
            true
        )
    }
}
