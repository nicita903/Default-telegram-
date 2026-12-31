package com.vector.messenger.feature.profile

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.AvatarFrame
import com.vector.messenger.design.flightPhase

internal val LocalProfileEntrance = compositionLocalOf<ProfileEntrance?> { null }

internal class ProfileEntrance(val source: AvatarFrame?, val progress: () -> Float) {
    var initials by mutableStateOf<Rect?>(null)
    private var banner by mutableStateOf<Rect?>(null)

    // Interpolate the crop independently from the image scale to keep faces proportional.
    fun portrait(): Modifier {
        val start = source?.bounds ?: return Modifier.graphicsLayer {
            val t = flightPhase(progress(), 0f, .92f)
            alpha = flightPhase(progress(), 0f, .55f)
            scaleX = 1f + .045f * (1f - t)
            scaleY = scaleX
        }
        return Modifier.onGloballyPositioned { banner = it.nameScreenBounds() }.drawWithCache {
            val mask = Path()
            onDrawWithContent {
                val end = banner
                if (end != null && size.width > 0f && size.height > 0f) {
                    val t = progress()
                    val center = (start.center - end.topLeft) * (1f - t) + size.center * t
                    val width = start.width + (size.width - start.width) * t
                    val height = start.height + (size.height - start.height) * t
                    val factor = maxOf(width / size.width, height / size.height)
                    val radius = minOf(start.width, start.height) * .5f * (1f - t)
                    mask.reset()
                    mask.addRoundRect(RoundRect(Rect(center - Offset(width / 2f, height / 2f),
                        Size(width, height)), CornerRadius(radius)))
                    clipPath(mask) {
                        // The dialog starts with the exact center crop visible in the header.
                        // Reuse the already decoded bitmap until the destination crop takes over.
                        val photo = source?.image
                        val blend = flightPhase(t, .34f, .90f)
                        if (photo == null || blend > 0f) {
                            withTransform({
                                translate(center.x - size.width * factor / 2f, center.y - size.height * factor / 2f)
                                scale(factor, factor, Offset.Zero)
                            }) { this@onDrawWithContent.drawContent() }
                        }
                        if (photo != null && blend < 1f) {
                            // Match the destination's aspect-fill transform before blending.
                            val aligned = flightPhase(t, 0f, .34f)
                            val zoom = maxOf(width / photo.width, height / photo.height) * (1f - aligned) +
                                factor * maxOf(size.width / photo.width, size.height / photo.height) * aligned
                            val bias = .17f * (photo.height * zoom - size.height * factor).coerceAtLeast(0f) * aligned
                            withTransform({
                                translate(center.x - photo.width * zoom * .5f, center.y - photo.height * zoom * .5f + bias)
                                scale(zoom, zoom, Offset.Zero)
                            }) { drawImage(photo, alpha = 1f - blend) }
                        }
                    }
                }
            }
        }
    }

    fun initialsTarget(): Modifier = if (source == null) Modifier else Modifier
        .onGloballyPositioned { initials = it.nameScreenBounds() }
        .graphicsLayer { alpha = if (progress() >= 1f) 1f else 0f }

    fun backdrop(canvas: Color): Modifier = Modifier.drawBehind {
        drawRect(canvas, alpha = flightPhase(progress(), 0f, .76f))
    }

    // Draw only, keeping the measured identity position fixed during the entrance.
    fun sheet(photoSpace: androidx.compose.ui.unit.Dp): Modifier = Modifier.graphicsLayer {
        // Keep recording the name layer even at the very start of the flight.
        alpha = .001f + .999f * flightPhase(progress(), .22f, .96f)
    }.drawWithContent {
        val remaining = 1f - flightPhase(progress(), .06f, 1f)
        translate(top = minOf(46.dp.toPx(), (size.height - photoSpace.toPx()).coerceAtLeast(0f)) * remaining) { this@drawWithContent.drawContent() }
    }

    fun rise(): Modifier = Modifier.graphicsLayer {
        val t = flightPhase(progress(), .32f, .98f)
        translationY = 12.dp.toPx() * (1f - t)
        alpha = t
    }

    fun action(index: Int): Modifier = Modifier.graphicsLayer {
        val delay = index.coerceIn(0, 4) * .038f
        val phase = flightPhase(progress(), .17f + delay, .81f + delay)
        alpha = phase
        translationY = 13.dp.toPx() * (1f - phase)
        val sizeFactor = 1f - .095f * (1f - phase) + .020f * 4f * phase * (1f - phase)
        scaleX = sizeFactor
        scaleY = sizeFactor
    }

    fun controls(): Modifier = Modifier.graphicsLayer {
        alpha = flightPhase(progress(), .34f, .91f)
    }
}
