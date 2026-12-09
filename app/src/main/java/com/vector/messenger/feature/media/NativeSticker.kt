package com.vector.messenger.feature.media

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.roundToInt

/** Isolated raster renderer: Telegram's rlottie and independent libvpx color/alpha decoders. */
@androidx.annotation.Keep
internal object NativeSticker {
    private val loaded = try { System.loadLibrary("default_stickers"); true } catch (_: LinkageError) { false }
    private external fun nativeOpen(path: String, key: String, tgs: Boolean): Long
    external fun nativeInfo(handle: Long): DoubleArray?
    external fun nativeRender(handle: Long, bitmap: Bitmap, elapsed: Long): Long
    external fun nativeClose(handle: Long)
    fun open(path: String, key: String, tgs: Boolean): Long = if (loaded) nativeOpen(path, key, tgs) else 0
}

private val rasterWork = Semaphore(2)
private val animatedVectors = Semaphore(4)
private val animatedVideoStickers = Semaphore(2)
private data class StickerFrame(val image: ImageBitmap, val revision: Long)
/** Optional frame probe for focused instrumentation; absent in normal UI. */
internal val LocalStickerFrameObserver = staticCompositionLocalOf<((String, Long) -> Unit)?> { null }

@Composable
internal fun NativeStickerContent(path: String, cacheKey: String, tgs: Boolean, visible: Boolean, playing: Boolean,
    edge: Int, tint: androidx.compose.ui.graphics.Color?, onReady: () -> Unit, onFailure: () -> Unit) {
    var frame by remember(cacheKey, edge) { mutableStateOf<StickerFrame?>(null) }
    var playhead by remember(cacheKey, edge) { mutableLongStateOf(0) }
    val ready by rememberUpdatedState(onReady)
    val failed by rememberUpdatedState(onFailure)
    val observer by rememberUpdatedState(LocalStickerFrameObserver.current)
    val lightweight = com.vector.messenger.design.useLightweightEffects()
    LaunchedEffect(path, cacheKey, tgs, edge, visible, playing, lightweight) {
        if (!visible) return@LaunchedEffect
        var handle = 0L
        suspend fun open(): Pair<Int, Int> = withContext(Dispatchers.Default) { rasterWork.withPermit {
            handle = NativeSticker.open(path, cacheKey, tgs)
            check(handle != 0L)
            val info = NativeSticker.nativeInfo(handle) ?: error("Sticker metadata unavailable")
            val scale = minOf(1.0, edge.coerceIn(32, 512).toDouble() / maxOf(info[0], info[1]))
            Pair((info[0] * scale).roundToInt().coerceIn(1, 512), (info[1] * scale).roundToInt().coerceIn(1, 512))
        } }
        suspend fun close() { if (handle != 0L) withContext(NonCancellable + Dispatchers.Default) { NativeSticker.nativeClose(handle); handle = 0 } }
        try {
            if (frame == null) {
                val cached = MediaImages.generated("$cacheKey:$edge")
                if (cached != null) { frame = StickerFrame(cached.bitmap.asImageBitmap(), 0); ready() }
                else {
                    val size = open()
                    val poster = withContext(Dispatchers.Default) { rasterWork.withPermit {
                        val bitmap = Bitmap.createBitmap(size.first, size.second, Bitmap.Config.ARGB_8888)
                        check(NativeSticker.nativeRender(handle, bitmap, playhead) >= 0)
                        bitmap
                    } }
                    ensureActive()
                    MediaImages.cacheGenerated("$cacheKey:$edge", poster)
                    frame = StickerFrame(poster.asImageBitmap(), 0); ready(); close()
                }
            }
            if (!playing) return@LaunchedEffect
            // A poster is available while waiting for a playback slot. Do not retain a queued decoder.
            (if (tgs) animatedVectors else animatedVideoStickers).withPermit {
                withAnimationBudget(lightweight) {
                delay((cacheKey.hashCode().toLong() and 7) * 10)
                val size = open()
                val buffers = withContext(Dispatchers.Default) { List(3) {
                    Bitmap.createBitmap(size.first, size.second, Bitmap.Config.ARGB_8888).let { it to it.asImageBitmap() }
                } }
                var counter = 0L
                var signalled = false
                val origin = SystemClock.uptimeMillis() - playhead
                while (isActive) {
                    val elapsed = SystemClock.uptimeMillis() - origin
                    val bitmap = buffers[(counter % buffers.size).toInt()]
                    val started = SystemClock.uptimeMillis()
                    val untilNext = withContext(Dispatchers.Default) { rasterWork.withPermit { NativeSticker.nativeRender(handle, bitmap.first, elapsed) } }
                    check(untilNext >= 0)
                    playhead = elapsed
                    frame = StickerFrame(bitmap.second, ++counter)
                    observer?.invoke(cacheKey, counter)
                    if (!signalled) { ready(); signalled = true }
                    delay((untilNext - (SystemClock.uptimeMillis() - started) - 4).coerceAtLeast(0))
                    withFrameNanos { } // Match presentation to display frames; source time decides the sticker frame.
                }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed() }
        catch (_: OutOfMemoryError) { failed() }
        finally { close() }
    }
    val filter = remember(tint) { tint?.let { androidx.compose.ui.graphics.ColorFilter.tint(it) } }
    // Observe frame changes during drawing, not composition/layout, and reuse buffer wrappers.
    Canvas(Modifier.fillMaxSize()) {
        frame?.let { current ->
            val image = current.image
            val scale = minOf(size.width / image.width, size.height / image.height)
            val width = (image.width * scale).roundToInt().coerceAtLeast(1)
            val height = (image.height * scale).roundToInt().coerceAtLeast(1)
            drawImage(image, dstOffset = IntOffset(((size.width - width) / 2).roundToInt(), ((size.height - height) / 2).roundToInt()),
                dstSize = IntSize(width, height), colorFilter = filter)
        }
    }
}
