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
import com.vector.messenger.design.sheetRemaining

internal val LocalProfileEntrance = compositionLocalOf<ProfileEntrance?> { null }

internal class ProfileEntrance(val source: AvatarFrame?, val progress: () -> Float) {
    var initials by mutableStateOf<Rect?>(null)
    private var banner by mutableStateOf<Rect?>(null)

    // Interpolate the crop independently from the image scale to keep faces proportional.
    fun portrait(): Modifier {
        val start = source?.bounds ?: return Modifier
        return Modifier.onGloballyPositioned { banner = it.nameScreenBounds() }.drawWithCache {
            val mask = Path()
            onDrawWithContent {
                val end = banner
                if (end == null || size.width == 0f || size.height == 0f) {
                    drawContent()
                } else {
                    val t = progress()
                    val center = (start.center - end.topLeft) * (1f - t) + size.center * t
                    val width = start.width + (size.width - start.width) * t
                    val height = start.height + (size.height - start.height) * t
                    val factor = maxOf(width / size.width, height / size.height)
                    val radius = minOf(width, height) * .5f * (1f - flightPhase(t, 0f, .91f))
                    mask.reset()
                    mask.addRoundRect(RoundRect(Rect(center - Offset(width / 2f, height / 2f),
                        Size(width, height)), CornerRadius(radius)))
                    clipPath(mask) {
                        withTransform({
                            translate(center.x - size.width * factor / 2f, center.y - size.height * factor / 2f)
                            scale(factor, factor, Offset.Zero)
                        }) { this@onDrawWithContent.drawContent() }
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

    // Draw the sheet from below the viewport without moving the measured name destination.
    fun sheet(photoSpace: androidx.compose.ui.unit.Dp): Modifier = Modifier.drawWithContent {
        val remaining = sheetRemaining(progress())
        translate(top = (size.height - photoSpace.toPx()).coerceAtLeast(0f) * remaining) { this@drawWithContent.drawContent() }
    }

    fun rise(): Modifier = Modifier.graphicsLayer {
        val t = flightPhase(progress(), .32f, .98f)
        translationY = 12.dp.toPx() * (1f - t)
        alpha = t
    }

    fun controls(): Modifier = Modifier.graphicsLayer {
        alpha = flightPhase(progress(), .34f, .91f)
    }
}
