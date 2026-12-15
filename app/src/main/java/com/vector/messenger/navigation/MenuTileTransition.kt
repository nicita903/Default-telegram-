package com.vector.messenger.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.DesignIcon
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.SettingsIcons
import kotlin.math.roundToInt

internal data class MenuTileOrigin(val section: String, val bounds: Rect, val viewport: IntSize)

/** Draw the moving surface and icon over the real destination, with no second page composition. */
@Composable
internal fun MenuTileTransition(origin: MenuTileOrigin, toPage: Boolean, viewport: IntSize) {
    val appearance = LocalAppearance.current
    if (origin.viewport != viewport || VectorMotionSpec.strength(appearance) == 0f) return
    val progress = remember(origin) { Animatable(0f) }
    val fullyShown = if (toPage) 1f else 0f
    LaunchedEffect(origin, toPage, appearance.speed) {
        progress.animateTo(fullyShown, VectorMotionSpec.menuSettings(toPage, appearance))
    }
    if (!progress.isRunning && progress.value == fullyShown) return

    val colors = DefaultDesign.colors
    val density = LocalDensity.current
    val statusBar = WindowInsets.statusBars.getTop(density)
    val bounds = origin.bounds
    val iconStartY = bounds.center.y - with(density) { 11.dp.toPx() }
    val iconEndY = statusBar + with(density) { 28.dp.toPx() }
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val fraction = progress.value
            val left = lerp(bounds.left, 0f, fraction)
            val top = lerp(bounds.top, 0f, fraction)
            val right = lerp(bounds.right, size.width, fraction)
            val bottom = lerp(bounds.bottom, size.height, fraction)
            drawRoundRect(
                color = lerp(colors.panel, colors.base, fraction).copy(alpha = .92f * (1f - fraction * fraction)),
                topLeft = Offset(left, top),
                size = Size((right - left).coerceAtLeast(0f), (bottom - top).coerceAtLeast(0f)),
                cornerRadius = CornerRadius(18.dp.toPx() * (1f - fraction)),
            )
        }
        DesignIcon(SettingsIcons.route(origin.section), null, Modifier.size(24.dp).offset {
            val fraction = progress.value
            val half = 12.dp.toPx()
            IntOffset((lerp(bounds.center.x, viewport.width / 2f, fraction) - half).roundToInt(),
                (lerp(iconStartY, iconEndY, fraction) - half).roundToInt())
        }.graphicsLayer {
            alpha = 1f - progress.value
            scaleX = 1f - progress.value * .18f
            scaleY = scaleX
        }, tint = SettingsIcons.tint(SettingsIcons.route(origin.section)))
    }
}
