package com.vector.messenger.feature

/** LazyList reverse-layout offsets are measured from the bottom content origin. */
fun conversationVisiblePixels(offset: Int, size: Int, viewportStart: Int, viewportEnd: Int, topInset: Int, bottomInset: Int): Int {
    val start = viewportStart + bottomInset
    val end = viewportEnd - topInset
    return (minOf(offset + size, end) - maxOf(offset, start)).coerceAtLeast(0)
}
fun shouldPrefetchHistory(oldestVisible: Int, count: Int, ready: Boolean, hasMore: Boolean, loading: Boolean, failed: Boolean) =
    ready && count > 0 && oldestVisible >= (count - 8).coerceAtLeast(0) && hasMore && !loading && !failed
