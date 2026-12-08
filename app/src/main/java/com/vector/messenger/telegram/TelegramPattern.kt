package com.vector.messenger.telegram

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import com.caverock.androidsvg.SVG
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

/** Decode the original TDLib file, including Telegram's gzipped SVG wallpaper patterns.
 * Bounded decompression and raster dimensions; no external SVG resource resolver. */
internal fun decodeTelegramPattern(path: String, mime: String): Bitmap {
    if (mime == "image/png") {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        check(options.outWidth > 0 && options.outHeight > 0) { "Pattern image unavailable" }
        options.inSampleSize = 1
        while (options.outWidth / options.inSampleSize > 1600 || options.outHeight / options.inSampleSize > 1600) options.inSampleSize *= 2
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(path, options) ?: error("Pattern image unavailable")
    }
    val limit = 8 * 1024 * 1024
    val bytes = File(path).inputStream().buffered().use { input ->
        input.mark(2)
        val compressed = input.read() == 0x1f && input.read() == 0x8b
        input.reset()
        (if (compressed) GZIPInputStream(input) else input).use { stream ->
            val output = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (output.size() <= limit) {
                val count = stream.read(chunk, 0, minOf(chunk.size, limit + 1 - output.size()))
                if (count < 0) break
                output.write(chunk, 0, count)
            }
            output.toByteArray()
        }
    }
    check(bytes.size <= limit) { "Telegram pattern is too large." }
    val xml = bytes.toString(Charsets.UTF_8)
    check(!xml.contains("<!DOCTYPE", ignoreCase = true) && !xml.contains("<!ENTITY", ignoreCase = true)) { "Unsupported Telegram pattern." }
    val svg = SVG.getFromString(xml)
    val width = svg.documentWidth.takeIf { it.isFinite() && it > 0 } ?: svg.documentViewBox?.width() ?: 800f
    val height = svg.documentHeight.takeIf { it.isFinite() && it > 0 } ?: svg.documentViewBox?.height() ?: 1280f
    val scale = minOf(1f, 1600f / maxOf(width, height))
    val bitmap = Bitmap.createBitmap((width * scale).toInt().coerceIn(1, 1600), (height * scale).toInt().coerceIn(1, 1600), Bitmap.Config.ARGB_8888)
    svg.setDocumentWidth("100%")
    svg.setDocumentHeight("100%")
    try { svg.renderToCanvas(Canvas(bitmap)); return bitmap }
    catch (failure: Exception) { bitmap.recycle(); throw failure }
}
