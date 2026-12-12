package com.vector.messenger.design

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Allows a profileable fixture to isolate just this effect. */
internal val LocalComposerBackdropEnabled = staticCompositionLocalOf { true }

/** Samples only the area beneath the input and the keyboard space owned by this window.
 * The composer controls are drawn separately. */
@Composable fun Modifier.conversationComposerBlur(totalHeight: () -> Float, blurHeight: () -> Float): Modifier {
    if (!LocalComposerBackdropEnabled.current) return this
    val color = DefaultDesign.colors.base
    if (!backdropBlurAvailable()) return drawWithCache {
        val tint = Brush.verticalGradient(listOf(Color.Transparent, color.copy(alpha = .14f)), endY = 48.dp.toPx())
        onDrawWithContent {
            drawContent()
            val top = (size.height - totalHeight()).coerceIn(0f, size.height)
            val height = blurHeight().coerceIn(0f, size.height - top)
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
        sampled.configureBackdropSample(radius)
        soft.configureBackdropBlend()
        val blendPaint = Paint()
        onDrawWithContent {
            // Read animated geometry in the draw phase. Keep shaders and the effect cached.
            val top = (size.height - totalHeight()).coerceIn(0f, size.height)
            val end = (top + blurHeight()).coerceIn(top, size.height)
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
                recordBackdropSample(sampled, source, sample, sampleTop)
                soft.record(size = strip) { translate(top = sampleTop - top) { drawLayer(sampled) }; drawRect(fade, blendMode = BlendMode.DstIn) }
                // Mask sharp pixels directly in the final strip buffer, then add the
                // complementary blur. Keeping the same weights preserves translucent wallpaper.
                clipRect(top = top, bottom = end) {
                    translate(top = top) {
                        blendBackdrop(Rect(0f, 0f, size.width, h), blendPaint, soft) {
                            translate(top = -top) { drawLayer(source) }
                            drawRect(inverse, size = androidx.compose.ui.geometry.Size(size.width, h), blendMode = BlendMode.DstIn)
                        }
                    }
                }
            }
        }
    }
}

/** Filters the outgoing viewport with the same radius and edge sampling as the composer. */
@Composable
internal fun Modifier.spatialBackdropBlur(reveal: () -> Float): Modifier {
    if (!backdropBlurAvailable()) return this
    val radius = with(androidx.compose.ui.platform.LocalDensity.current) { glassBlurRadius().toPx() }
    val levels = remember(radius) { arrayOfNulls<RenderEffect>(65) }
    return graphicsLayer {
        val level = (reveal().coerceIn(0f, 1f) * levels.lastIndex).roundToInt()
        renderEffect = levels[level] ?: backdropSampleEffect(radius * level / levels.lastIndex)
            .also { levels[level] = it }
    }
}

private fun GraphicsLayer.configureBackdropSample(radius: Float) {
    renderEffect = backdropSampleEffect(radius)
    clip = true
}

private fun backdropSampleEffect(radius: Float): RenderEffect? =
    if (Build.VERSION.SDK_INT >= 31 && radius > 0f) BlurEffect(radius, radius, TileMode.Clamp) else null

private fun GraphicsLayer.configureBackdropBlend() {
    clip = true
    compositingStrategy = CompositingStrategy.Offscreen
    blendMode = BlendMode.Plus
}

private fun DrawScope.recordBackdropSample(target: GraphicsLayer, source: GraphicsLayer, size: IntSize, sampleTop: Float) {
    target.record(density = this, layoutDirection = layoutDirection, size = size) {
        translate(top = -sampleTop) { drawLayer(source) }
    }
}

private inline fun DrawScope.blendBackdrop(bounds: Rect, paint: Paint, blurred: GraphicsLayer, sharp: DrawScope.() -> Unit) {
    drawIntoCanvas { canvas ->
        canvas.saveLayer(bounds, paint)
        try {
            sharp()
            drawLayer(blurred)
        } finally { canvas.restore() }
    }
}
