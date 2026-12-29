package com.vector.messenger.feature.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import com.vector.core.media.PhotoQuality
import com.vector.core.media.UploadPhoto
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlinx.coroutines.*

/** Bound the longest edge, preserve orientation and avoid upscaling or square video-note crops. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun prepareGalleryVideo(context: Context, uri: Uri, quality: PhotoQuality): UploadPhoto {
    fun probe(input: Uri): Triple<Int, Int, Int> {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, input)
            fun number(key: Int) = reader.extractMetadata(key)?.toIntOrNull() ?: 0
            val rotation = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            val w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val millis = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
            require(w > 0 && h > 0 && millis > 0)
            val duration = (millis + 999) / 1000
            return if (rotation % 180 == 0) Triple(w, h, duration) else Triple(h, w, duration)
        } finally { reader.release() }
    }
    val (w, h) = probe(uri)
    val edge = if (quality == PhotoQuality.HD) 1920 else 1280
    val scale = minOf(1.0, edge.toDouble() / maxOf(w, h))
    fun even(value: Int) = ((value * scale).roundToInt() / 2).coerceAtLeast(1) * 2
    val folder = File(context.noBackupFilesDir, "telegram/files/outgoing_photos")
    check(folder.mkdirs() || folder.isDirectory)
    val target = File(folder, "${UUID.randomUUID()}.mp4")
    try {
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine<Unit> { wait ->
                val exporter = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) {
                            if (wait.isActive) wait.resume(Unit)
                        }
                        override fun onError(composition: Composition, result: ExportResult, error: ExportException) {
                            if (wait.isActive) wait.resumeWithException(error)
                        }
                    }).build()
                val fit = Presentation.createForWidthAndHeight(even(w), even(h), Presentation.LAYOUT_SCALE_TO_FIT)
                val item = EditedMediaItem.Builder(MediaItem.fromUri(uri))
                    .setEffects(Effects(emptyList(), listOf(fit))).build()
                wait.invokeOnCancellation {
                    android.os.Handler(android.os.Looper.getMainLooper()).post { exporter.cancel(); target.delete() }
                }
                exporter.start(item, target.path)
            }
        }
        check(target.length() in 1L..2_000_000_000L)
        val (width, height, seconds) = probe(Uri.fromFile(target))
        currentCoroutineContext().ensureActive()
        return UploadPhoto(target.path, width, height, videoSeconds = seconds)
    } catch (failure: Throwable) { target.delete(); throw failure }
}
