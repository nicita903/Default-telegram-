package com.vector.messenger.design

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Same retained-command sampling used by ConversationHeaderBlur, scoped to the composer
 * strip. Controls are a separate sibling. No bitmap capture or timer-driven recording. */
@Composable fun Modifier.conversationComposerBlur(totalHeight: () -> Float, chromeHeight: () -> Float): Modifier {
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
    val mix = rememberGraphicsLayer(); val sharp = rememberGraphicsLayer(); val soft = rememberGraphicsLayer()
    val radius = with(androidx.compose.ui.platform.LocalDensity.current) { glassBlurRadius().toPx() }
    return drawWithCache {
        val transition = 12.dp.toPx()
        val margin = ceil(radius * 3f)
        val fade = Brush.verticalGradient(listOf(Color.Transparent, Color.White), endY = transition)
        val inverse = Brush.verticalGradient(listOf(Color.White, Color.Transparent), endY = transition)
        sampled.renderEffect = if (Build.VERSION.SDK_INT >= 31 && radius > 0) BlurEffect(radius, radius, TileMode.Clamp) else null
        sampled.clip = true
        listOf(sharp, soft).forEach { it.clip = true; it.compositingStrategy = CompositingStrategy.Offscreen; it.blendMode = BlendMode.Plus }
        mix.clip = true; mix.compositingStrategy = CompositingStrategy.Offscreen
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
                clipRect(bottom = top) { drawLayer(source) }
                clipRect(top = end) { drawLayer(source) }
                sampled.record(size = sample) { translate(top = -sampleTop) { drawLayer(source) } }
                sharp.record(size = strip) { translate(top = -top) { drawLayer(source) }; drawRect(inverse, blendMode = BlendMode.DstIn) }
                soft.record(size = strip) { translate(top = sampleTop - top) { drawLayer(sampled) }; drawRect(fade, blendMode = BlendMode.DstIn) }
                mix.record(size = strip) { drawLayer(sharp); drawLayer(soft) }
                clipRect(top = top, bottom = end) { translate(top = top) { drawLayer(mix) } }
            }
        }
    }
}
