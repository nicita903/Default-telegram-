package com.vector.messenger.design

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Allows a profileable fixture to isolate just this effect. */
internal val LocalComposerBackdropEnabled = staticCompositionLocalOf { true }

/** Same retained-command sampling used by ConversationHeaderBlur, scoped to the composer
 * strip. Controls are a separate sibling. No bitmap capture or timer-driven recording. */
@Composable fun Modifier.conversationComposerBlur(totalHeight: () -> Float, chromeHeight: () -> Float): Modifier {
    if (!LocalComposerBackdropEnabled.current) return this
    val color = DefaultDesign.colors.base
    if (!backdropBlurAvailable()) return drawWithCache {
        val tint = Brush.verticalGradient(listOf(Color.Transparent, color.copy(alpha = .14f)), endY = 48.dp.toPx())
        onDrawWithContent {
            drawContent()
            val top = (size.height - totalHeight()).coerceIn(0f, size.height)
            val height = chromeHeight().coerceIn(0f, size.height - top)
            if (height > 0f) translate(top = top) {
                drawRect(tint, size = androidx.compose.ui.geometry.Size(size.width, height))
            }
        }
    }
    val source = rememberGraphicsLayer(); val sampled = rememberGraphicsLayer()
    val soft = rememberGraphicsLayer()
    val radius = with(androidx.compose.ui.platform.LocalDensity.current) { glassBlurRadius().toPx() }
    return drawWithCache {
        val transition = 12.dp.toPx()
        val margin = ceil(radius * 3f)
        val fade = Brush.verticalGradient(listOf(Color.Transparent, Color.White), endY = transition)
        val inverse = Brush.verticalGradient(listOf(Color.White, Color.Transparent), endY = transition)
        sampled.renderEffect = if (Build.VERSION.SDK_INT >= 31 && radius > 0) BlurEffect(radius, radius, TileMode.Clamp) else null
        sampled.clip = true
        soft.clip = true
        soft.compositingStrategy = CompositingStrategy.Offscreen
        soft.blendMode = BlendMode.Plus
        val blendPaint = Paint()
        onDrawWithContent {
            // Read animated geometry in the draw phase. Keep shaders and the effect cached.
            val top = (size.height - totalHeight()).coerceIn(0f, size.height)
            val end = (top + chromeHeight()).coerceIn(top, size.height)
            val h = end - top
            val sampleTop = (top - margin).coerceAtLeast(0f)
            val sampleBottom = (end + margin).coerceAtMost(size.height)
            val strip = IntSize(size.width.roundToInt(), ceil(h).toInt())
            val sample = IntSize(strip.width, ceil(sampleBottom - sampleTop).toInt())
            if (strip.width <= 0 || strip.height <= 0 || totalHeight() <= 0) { drawContent(); return@onDrawWithContent }
            if (Build.VERSION.SDK_INT < 31 || radius <= 0 || !drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                drawContent()
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, color.copy(alpha = .14f)), startY = top, endY = end), topLeft = Offset(0f, top), size = androidx.compose.ui.geometry.Size(size.width, h))
            } else {
                source.record { this@onDrawWithContent.drawContent() }
                clipRect(top = top, bottom = end, clipOp = ClipOp.Difference) { drawLayer(source) }
                sampled.record(size = sample) { translate(top = -sampleTop) { drawLayer(source) } }
                soft.record(size = strip) { translate(top = sampleTop - top) { drawLayer(sampled) }; drawRect(fade, blendMode = BlendMode.DstIn) }
                // Mask sharp pixels directly in the final strip buffer, then add the
                // complementary blur. Keeping the same weights preserves translucent wallpaper.
                clipRect(top = top, bottom = end) {
                    translate(top = top) {
                        drawIntoCanvas { canvas ->
                            canvas.saveLayer(Rect(0f, 0f, size.width, h), blendPaint)
                            try {
                                translate(top = -top) { drawLayer(source) }
                                drawRect(inverse, size = androidx.compose.ui.geometry.Size(size.width, h), blendMode = BlendMode.DstIn)
                                drawLayer(soft)
                            } finally { canvas.restore() }
                        }
                    }
                }
            }
        }
    }
}
