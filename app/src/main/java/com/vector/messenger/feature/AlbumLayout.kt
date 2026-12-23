package com.vector.messenger.feature

import kotlin.math.roundToInt

internal data class AlbumCell(val x: Int, val y: Int, val width: Int, val height: Int)

/** Sizes in pixels. Reserve space from metadata before thumbnails arrive. */
internal fun albumLayout(ratios: List<Float>, width: Int, spacing: Int): List<AlbumCell> {
    if (ratios.isEmpty()) return emptyList()
    val gap = spacing.coerceIn(0, width / 8)
    val cells = ArrayList<AlbumCell>(ratios.size)
    var y = 0
    fun ratio(i: Int) = ratios[i].takeIf { it.isFinite() && it > 0f }?.coerceIn(.55f, 2.4f) ?: 1f
    fun row(count: Int, height: Int) {
        val usable = width - gap * (count - 1)
        val first = cells.size
        val split = if (count == 2) (ratio(first) / (ratio(first) + ratio(first + 1))).coerceIn(.39f, .61f) else 0f
        var left = 0
        repeat(count) { i ->
            val right = if (i == 0 && count == 2) (usable * split).roundToInt() else usable * (i + 1) / count
            cells.add(AlbumCell(left + gap * i, y, right - left, height))
            left = right
        }
        y += height + gap
    }
    fun panorama() = row(1, (width / ratio(cells.size)).coerceIn(width * .38f, width * .55f).roundToInt())
    fun pair() = row(2, (width / (ratio(cells.size) + ratio(cells.size + 1))).coerceIn(width * .33f, width * .71f).roundToInt())
    if (ratios.size == 2 && minOf(ratio(0), ratio(1)) > 1.55f) {
        panorama()
        panorama()
    } else if (ratios.size >= 3 && ratio(0) < 1.18f) {
        val left = ((width - gap) * (.44f + .12f * (ratio(0) - .8f))).roundToInt()
        val h = (left / ratio(0)).coerceIn(width * .54f, width * .81f).roundToInt()
        val upper = ((h - gap) * (ratio(2) / (ratio(1) + ratio(2))).coerceIn(.4f, .6f)).roundToInt()
        cells.add(AlbumCell(0, 0, left, h))
        cells.add(AlbumCell(left + gap, 0, width - left - gap, upper))
        cells.add(AlbumCell(left + gap, upper + gap, width - left - gap, h - gap - upper))
        y = h + gap
    } else if (ratios.size == 3 || ratios.size == 7) panorama()
    while (cells.size < ratios.size) {
        when (ratios.size - cells.size) {
            1 -> panorama()
            4 -> if (cells.isNotEmpty()) panorama() else pair()
            2, 5 -> pair()
            else -> row(3, (width * .29f).roundToInt())
        }
    }
    return cells
}

// Keep a stable viewport for the whole roll, even with mixed orientations.
internal fun albumCoverRatio(width: Int, height: Int): Float =
    if (width <= 0 || height <= 0) 1.25f else (width.toFloat() / height).coerceIn(1f, 1.55f)

internal fun albumStripOffset(index: Int, count: Int, step: Int, maximum: Int): Int =
    ((maximum + (2 * index + 1 - count) * step) / 2).coerceIn(0, maximum)
