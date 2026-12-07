package com.vector.messenger.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

fun appearanceContrast(first: Color, second: Color): Float = (maxOf(first.luminance(), second.luminance()) + .05f) / (minOf(first.luminance(), second.luminance()) + .05f)

/** Preserve the requested hue; lift/darken only when a control needs readable contrast. */
fun accentForSurface(color: Color, surface: Color): Color {
    if (appearanceContrast(color, surface) >= 4.5f) return color
    val end = if (appearanceContrast(Color.White, surface) >= appearanceContrast(Color.Black, surface)) Color.White else Color.Black
    return (1..20).map { lerp(color, end, it / 20f) }.firstOrNull { appearanceContrast(it, surface) >= 4.5f } ?: end
}
