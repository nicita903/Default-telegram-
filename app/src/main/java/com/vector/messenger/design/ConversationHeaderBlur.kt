package com.vector.messenger.design

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Measured Scaffold header inset, shared only with the conversation's scroll viewport. */
val LocalConversationHeaderInset = staticCompositionLocalOf { 0.dp }

/** One local blur pass blended into the sharp messages over 55 dp.
 * These are retained drawing commands, not bitmaps or duplicate message compositions. Only the
 * narrow sampling regions are filtered. The header and composer are never part of this layer.
 */
@Composable
fun Modifier.conversationMessageDissolve(): Modifier {
    val density = LocalDensity.current
    val header = with(density) { LocalConversationHeaderInset.current.toPx() }
    val radius = with(density) { glassBlurRadius().toPx() }
    val source = rememberGraphicsLayer()
    val blurSupported = backdropBlurAvailable()
    val blurred = if (blurSupported) rememberGraphicsLayer() else null
    val parts = if (blurSupported) listOf(rememberGraphicsLayer(), rememberGraphicsLayer()) else emptyList()
    val composite = if (blurSupported) rememberGraphicsLayer() else null
    return drawWithCache {
        val top = header.coerceIn(0f, size.height)
        val span = 55.dp.toPx()
        val end = (top + span).coerceAtMost(size.height)
        val height = (end - top).coerceAtLeast(0f)
        val stripSize = IntSize(size.width.roundToInt(), ceil(height.toDouble()).toInt())
        val margin = ceil((radius * 3f).toDouble()).toFloat()
        val sampleSize = IntSize(stripSize.width, ceil((height + margin * 2).toDouble()).toInt())
        fun smooth(value: Float): Float { val x = value.coerceIn(0f, 1f); return x * x * (3f - 2f * x) }
        fun opacity(d: Float): Float = when {
            d <= 15f -> .4f * smooth(d / 15f)
            d <= 30f -> .4f + .35f * smooth((d - 15f) / 15f)
            else -> .75f + .25f * smooth((d - 30f) / 25f)
        }
        val masks = if (blurSupported) List(2) { level ->
            Brush.verticalGradient(*Array(17) { step ->
                val d = step * 55f / 16f
                val sharpness = smooth(d / 55f)
                val weight = if (level == 0) 1f - sharpness else sharpness
                (step / 16f) to Color.White.copy(alpha = opacity(d) * weight)
            }, endY = span)
        } else emptyList()
        val fade = Brush.verticalGradient(*Array(17) { step ->
            val d = step * 55f / 16f
            (step / 16f) to Color.White.copy(alpha = opacity(d))
        }, startY = top, endY = top + span)
        val fallbackBounds = Rect(0f, top, size.width, end)
        val fallbackPaint = Paint()
        if (blurred != null && Build.VERSION.SDK_INT >= 31) {
            blurred.clip = true
            val blur = radius * .75f
            blurred.renderEffect = BlurEffect(blur, blur, TileMode.Decal)
        }
        parts.forEach { layer ->
            layer.clip = true
            layer.compositingStrategy = CompositingStrategy.Offscreen
            layer.blendMode = BlendMode.Plus
        }
        composite?.clip = true
        composite?.compositingStrategy = CompositingStrategy.Offscreen
        onDrawWithContent {
            val hardware = drawContext.canvas.nativeCanvas.isHardwareAccelerated
            val realBlur = blurSupported && hardware
            if (stripSize.width <= 0 || stripSize.height <= 0) {
                // An IME-constrained viewport entirely behind the header has no visible content.
            } else if (!realBlur || composite == null || blurred == null) {
                // Android 10/11, software canvas, or Blur Off: real alpha-only dissolve, never
                // a dark scrim pretending to blur. Canvas saveLayer confines the mask locally.
                // Retain the viewport drawing once; replay it for the sharp area and local mask.
                if (hardware) source.record { this@onDrawWithContent.drawContent() }
                clipRect(top = end) { if (hardware) drawLayer(source) else this@onDrawWithContent.drawContent() }
                drawIntoCanvas { canvas ->
                    canvas.saveLayer(fallbackBounds, fallbackPaint)
                    try {
                        clipRect(top = top, bottom = end) {
                            if (hardware) drawLayer(source) else this@onDrawWithContent.drawContent()
                            drawRect(fade, blendMode = BlendMode.DstIn)
                        }
                    } finally { canvas.restore() }
                }
            } else {
                source.record { this@onDrawWithContent.drawContent() }
                clipRect(top = end) { drawLayer(source) }
                blurred.record(size = sampleSize) {
                    translate(top = margin - top) { drawLayer(source) }
                }
                parts[0].record(size = stripSize) {
                    translate(top = -margin) { drawLayer(blurred) }
                    drawRect(masks[0], blendMode = BlendMode.DstIn)
                }
                parts[1].record(size = stripSize) {
                    translate(top = -top) { drawLayer(source) }
                    drawRect(masks[1], blendMode = BlendMode.DstIn)
                }
                composite.record(size = stripSize) { parts.forEach { drawLayer(it) } }
                clipRect(top = top, bottom = end) { translate(top = top) { drawLayer(composite) } }
            }
        }
    }
}
