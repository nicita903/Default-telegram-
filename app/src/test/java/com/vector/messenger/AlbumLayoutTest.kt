package com.vector.messenger

import com.vector.messenger.feature.albumLayout
import com.vector.messenger.feature.albumCoverRatio
import com.vector.messenger.feature.albumStripOffset
import org.junit.Test

class AlbumLayoutTest {
    @Test fun rollBoundsAndFocus() {
        check(albumCoverRatio(0, 900) == 1.25f)
        check(albumCoverRatio(500, 900) == 1f)
        check(albumCoverRatio(2000, 700) == 1.55f)
        for (count in 2..10) for (step in listOf(48, 72, 144)) for (visible in 2..8) {
            val maximum = ((count - visible) * step).coerceAtLeast(0)
            val offsets = List(count) { albumStripOffset(it, count, step, maximum) }
            check(offsets.first() == 0 && offsets.last() == maximum)
            offsets.forEachIndexed { index, x ->
                check(index * step >= x && (index + 1) * step <= x + visible * step)
            }
        }
    }

    @Test fun layoutsKeepEveryTileInsideTheMessage() {
        val formats = listOf(.5f, .8f, 1f, 1.5f, 2.5f, Float.NaN, 0f)
        for (count in 2..10) for (width in listOf(168, 239, 300, 561, 1080)) {
            for (offset in formats.indices) for (gap in listOf(2, 5, 8)) {
                val cells = albumLayout(List(count) { formats[(it + offset) % formats.size] }, width, gap)
                check(cells.size == count)
                val bottom = cells.last().let { it.y + it.height }
                for ((index, a) in cells.withIndex()) {
                    check(a.width > 0 && a.height > 0 && a.x >= 0 && a.y >= 0)
                    check(a.x + a.width <= width && a.y + a.height <= bottom)
                    for (b in cells.drop(index + 1)) {
                        check(a.x + a.width + gap <= b.x || b.x + b.width + gap <= a.x ||
                            a.y + a.height + gap <= b.y || b.y + b.height + gap <= a.y)
                    }
                }
            }
        }
    }

    @Test fun portraitAndLandscapeCovers() {
        val trip = albumLayout(listOf(.8f, 1.5f, 1.5f, 1.6f, 1f, 1f, 1f), 300, 2)
        check(trip[0].height == trip[2].y + trip[2].height)
        check(trip[3].width == 300 && trip.takeLast(3).map { it.y }.distinct().size == 1)
        check(albumLayout(listOf(1.8f, 1.8f), 300, 2).all { it.width == 300 })
        check(albumLayout(listOf(1.4f, 1f, 1f), 300, 2).first().width == 300)
    }
}
