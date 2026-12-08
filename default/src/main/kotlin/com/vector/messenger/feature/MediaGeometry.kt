package com.vector.messenger.feature

data class MediaDimensions(val width: Float, val height: Float)
/** Fit the original aspect ratio inside a bounded viewport. Unknown dimensions are stable;
 * decoding a thumbnail does not resize a row or change its scroll anchor. */
fun fitConversationMedia(width: Int, height: Int, availableWidth: Float, availableHeight: Float): MediaDimensions {
    val w = if (width > 0 && height > 0) width.toFloat() else 4f
    val h = if (width > 0 && height > 0) height.toFloat() else 3f
    val maxWidth = availableWidth.coerceAtLeast(1f); val maxHeight = availableHeight.coerceAtLeast(1f)
    val scale = minOf(maxWidth / w, maxHeight / h)
    return MediaDimensions((w * scale).coerceIn(1f, maxWidth), (h * scale).coerceIn(1f, maxHeight))
}
