package com.vector.messenger.feature

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.useLightweightEffects
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val LocalPersonalization = staticCompositionLocalOf<PreferencesViewModel?> { null }

/** Only this dedicated private directory is read/deleted. No media cache or Telegram files. */
@Singleton
class WallpaperFiles @Inject constructor(@ApplicationContext private val context: Context) {
    private val lock = Mutex()
    private val directory get() = File(context.filesDir, "appearance_wallpapers").apply { mkdirs() }
    private fun stableName(key: String) = "wall_" + java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + ".jpg"
    suspend fun importImage(uri: Uri, stableKey: String? = null): String = lock.withLock { withContext(Dispatchers.IO) {
        val name = stableKey?.let(::stableName) ?: "wall_${UUID.randomUUID()}.jpg"
        if (stableKey != null && File(directory, name).let { it.isFile && it.length() > 0 }) return@withContext name
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val scale = minOf(1f, 1600f / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val file = File(directory, name)
        try {
            file.outputStream().use { require(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
            require(file.length() in 1..6_000_000)
            name
        } catch (error: Exception) { file.delete(); throw error }
        finally { bitmap.recycle() }
    } }
    suspend fun importRendered(key: String, render: () -> Bitmap): String = lock.withLock { withContext(Dispatchers.IO) {
        val name = stableName(key); val file = File(directory, name)
        if (file.isFile && file.length() > 0) return@withContext name
        val bitmap = render()
        try { file.outputStream().use { require(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }; name }
        catch (failure: Exception) { file.delete(); throw failure }
        finally { bitmap.recycle() }
    } }
    suspend fun cleanup(settings: AppearanceSettings) = lock.withLock { withContext(Dispatchers.IO) {
        val used = (settings.chatWallpapers.values + settings.wallpaper).mapNotNull { it.image }.toSet()
        directory.listFiles().orEmpty().filter { it.isFile && it.name.matches(Regex("wall_[a-f0-9-]+\\.jpg")) && it.name !in used &&
            System.currentTimeMillis() - it.lastModified() > 86_400_000 }.forEach { it.delete() }
        WallpaperBitmaps.trim(used)
    } }
}

/** Blurred/resized bitmaps are prepared once, not as a runtime effect on messages or controls. */
private object WallpaperBitmaps {
    private val mutex = Mutex()
    private val filename = Regex("wall_[a-f0-9-]+\\.jpg")
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount }
    fun trim(names: Set<String>) { synchronized(cache) { cache.snapshot().keys.filter { it.substringBefore(':') !in names }.forEach(cache::remove) } }
    suspend fun load(context: Context, name: String, blur: Int, sample: Int): Bitmap? = withContext(Dispatchers.Default) { mutex.withLock {
        if (!name.matches(filename)) return@withLock null
        val key = "$name:$blur:$sample"
        cache.get(key)?.let { return@withLock it }
        try {
            val file = File(context.filesDir, "appearance_wallpapers/$name")
            if (!file.isFile || file.length() > 6_000_000) return@withLock null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth !in 1..1600 || bounds.outHeight !in 1..1600) return@withLock null
            val options = BitmapFactory.Options().apply { inSampleSize = sample; inMutable = blur > 0 }
            val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return@withLock null
            if (blur > 0) {
                val width = bitmap.width; val height = bitmap.height
                val pixels = IntArray(width * height); val next = IntArray(pixels.size)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                val radius = (blur / 2).coerceIn(1, 8)
                // Sliding sums preserve the same edge-clamped filter at linear cost.
                repeat(2) {
                    blurLines(pixels, next, width, height, 1, width, radius)
                    blurLines(next, pixels, height, width, width, 1, radius)
                }
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
                cache.put(key, bitmap)
                bitmap
            } else { cache.put(key, bitmap); bitmap }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    } }

    private fun blurLines(source: IntArray, result: IntArray, length: Int, lines: Int,
        stride: Int, lineStride: Int, radius: Int) {
        val count = 2 * radius + 1
        for (line in 0 until lines) {
            val base = line * lineStride
            var red = 0
            var green = 0
            var blue = 0
            for (offset in -radius..radius) {
                val color = source[base + offset.coerceIn(0, length - 1) * stride]
                red += color shr 16 and 255
                green += color shr 8 and 255
                blue += color and 255
            }
            for (position in 0 until length) {
                result[base + position * stride] = (255 shl 24) or (red / count shl 16) or (green / count shl 8) or (blue / count)
                val removed = source[base + (position - radius).coerceAtLeast(0) * stride]
                val added = source[base + (position + radius + 1).coerceAtMost(length - 1) * stride]
                red += (added shr 16 and 255) - (removed shr 16 and 255)
                green += (added shr 8 and 255) - (removed shr 8 and 255)
                blue += (added and 255) - (removed and 255)
            }
        }
    }
}

@Composable
internal fun ChatWallpaperSurface(wallpaper: ChatWallpaper, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val reduced = useLightweightEffects()
    val sample = if (wallpaper.blur > 0) 4 else if (reduced) 2 else 1
    val bitmap by produceState<Bitmap?>(null, wallpaper.kind, wallpaper.image, wallpaper.blur, sample) {
        value = if (wallpaper.kind == WallpaperKind.Image) wallpaper.image?.let { WallpaperBitmaps.load(context, it, wallpaper.blur, sample) } else null
    }
    val colors = DefaultDesign.colors
    val kind = wallpaper.kind
    val first = Color(wallpaper.color); val second = Color(wallpaper.secondColor)
    val spacing = (32 + wallpaper.blur).dp
    Box(modifier) {
        if (kind != WallpaperKind.Default && (kind != WallpaperKind.Image || bitmap != null)) {
            if (kind != WallpaperKind.Image) Box(Modifier.matchParentSize().drawWithCache {
                val gradient = Brush.linearGradient(listOf(first, second), end = Offset(size.width, size.height))
                val pattern = colors.text.copy(alpha = .065f / (1 + wallpaper.blur / 4f))
                val step = spacing.toPx()
                onDrawBehind {
                    when (kind) {
                        WallpaperKind.Black -> drawRect(Color.Black)
                        WallpaperKind.Gradient -> drawRect(gradient)
                        else -> drawRect(first)
                    }
                    if (kind == WallpaperKind.Dots || kind == WallpaperKind.Lines || kind == WallpaperKind.Grid) {
                        var x = 0f
                        while (x <= size.width + size.height) {
                            if (kind == WallpaperKind.Lines) drawLine(pattern, Offset(x, 0f), Offset(x - size.height, size.height), 1.dp.toPx())
                            else if (kind == WallpaperKind.Grid) drawLine(pattern, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                            var y = 0f
                            while (y <= size.height && (kind == WallpaperKind.Dots || kind == WallpaperKind.Grid && x == 0f)) {
                                if (kind == WallpaperKind.Dots && x <= size.width) drawCircle(pattern, 1.2.dp.toPx(), Offset(x, y))
                                if (kind == WallpaperKind.Grid && x == 0f) drawLine(pattern, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                                y += step
                            }
                            x += step
                        }
                    }
                }
            })
            bitmap?.takeIf { kind == WallpaperKind.Image }?.let { image -> Image(remember(image) { image.asImageBitmap() }, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
            if (wallpaper.dim > 0) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = wallpaper.dim / 100f)))
        }
    }
}
