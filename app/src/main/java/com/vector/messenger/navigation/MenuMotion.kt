package com.vector.messenger.navigation

import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.feature.AppearanceSettings
import com.vector.messenger.feature.LocalAppearance
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.platform.LocalDensity
import com.vector.messenger.design.backdropBlurAvailable
import com.vector.messenger.design.glassBlurRadius
import com.vector.messenger.design.useLightweightEffects
import kotlin.math.roundToInt

@Stable
internal class MenuMotion(initiallyOpen: Boolean) {
    var progress by mutableFloatStateOf(if (initiallyOpen) 1f else 0f)
        private set
    var moving by mutableStateOf(false)
        private set
    var dragging by mutableStateOf(false)
        private set
    var retraction by mutableFloatStateOf(0f)
        private set
    val visible by derivedStateOf { progress > 0f }
    var searchActivated by mutableStateOf(initiallyOpen)
        private set
    private var releaseVelocity = 0f

    fun startDrag() { releaseVelocity = 0f; dragging = true }

    fun drag(delta: Float) {
        progress = (progress + delta).coerceIn(0f, 1f)
        retraction *= (1f - kotlin.math.abs(delta)).coerceAtLeast(0f)
    }

    fun preview(fraction: Float) {
        if (!dragging) startDrag()
        progress = fraction.coerceIn(0f, 1f)
    }

    fun finishDrag(velocity: Float): Boolean {
        releaseVelocity = velocity
        dragging = false
        return shouldDismissMenu(progress, velocity)
    }

    fun cancelDrag() { releaseVelocity = 0f; dragging = false }
    fun armSearch() { searchActivated = true }

    suspend fun settle(open: Boolean, appearance: AppearanceSettings, switchingScope: Boolean = false, verticalSearch: Boolean = false) {
        if (dragging) return
        if (verticalSearch && open) armSearch()
        val target = if (open) 1f else 0f
        val start = progress
        val distance = kotlin.math.abs(target - start)
        val velocity = releaseVelocity
        releaseVelocity = 0f
        if (distance == 0f) {
            retraction = 0f
            if (!open) searchActivated = false
            return
        }
        val initialRetraction = retraction
        moving = true
        try {
            val spec = if (verticalSearch) VectorMotionSpec.searchTravel(open, distance, velocity, appearance)
            else if (switchingScope) VectorMotionSpec.searchScopeTravel(distance, appearance)
            else VectorMotionSpec.menuTravel(open, distance, appearance)
            animate(start, target, animationSpec = spec) { value, _ ->
                if (!dragging) {
                    val stage = (value - start) / (target - start)
                    progress = value
                    if (value == 0f && !open) searchActivated = false
                    retraction = (1f - stage) * (initialRetraction + if (open) 0f else stage * 3f)
                }
            }
        } finally {
            moving = false
        }
    }
}

internal fun shouldDismissMenu(progress: Float, velocity: Float): Boolean =
    (progress + velocity * .10f).coerceIn(0f, 1f) < .50f

@Composable
internal fun rememberMenuMotion(open: Boolean, switchingScope: Boolean = false, verticalSearch: Boolean = false): MenuMotion {
    val motion = remember { MenuMotion(open) }
    val appearance = LocalAppearance.current
    LaunchedEffect(open, motion.dragging, appearance.speed, appearance.reducedMotion, appearance.intensity, switchingScope) {
        motion.settle(open, appearance, switchingScope, verticalSearch)
    }
    return motion
}

@Composable
internal fun Modifier.menuBackdrop(
    motion: MenuMotion,
    vertical: MenuMotion? = null,
): Modifier {
    val strength = VectorMotionSpec.strength(LocalAppearance.current)
    val blurEnabled = vertical != null && strength > 0f && backdropBlurAvailable() && !useLightweightEffects()
    val blurRadius = if (blurEnabled) with(LocalDensity.current) { glassBlurRadius().toPx() * strength } else 0f
    val blurLevels = remember(blurRadius) {
        if (blurRadius <= 0f) emptyList() else (1..16).map { level ->
            val radius = blurRadius * level / 16f
            BlurEffect(radius, radius, TileMode.Clamp)
        }
    }
    return graphicsLayer {
        fun phase(progress: Float) = if (strength == 0f && progress < 1f) 0f else VectorMotionSpec.menuSpatialPhase(progress)
        val horizontal = phase(motion.progress)
        val search = vertical?.progress ?: 0f
        val downward = if (strength == 0f && search < 1f) 0f else search
        val displacement = maxOf(horizontal, downward)
        scaleX = 1f - maxOf(.12f * horizontal, .10f * downward) * strength
        scaleY = scaleX
        transformOrigin = if (downward > horizontal) TransformOrigin(.5f, 0f) else TransformOrigin(0f, .5f)
        translationX = size.width * horizontal
        translationY = size.height * (.07f * downward + .93f * downward * downward * downward)
        shape = RoundedCornerShape((22 * displacement * strength).dp)
        clip = displacement > 0f && strength > 0f
        if (vertical != null) {
            val fade = if (vertical.searchActivated) VectorMotionSpec.searchCascadePhase(search, 73, 382) else 0f
            alpha = if (search == 1f) 0f else 1f - fade * strength
            val level = if (vertical.searchActivated) (VectorMotionSpec.searchCascadePhase(search, 73, 270) * blurLevels.size).roundToInt() else 0
            renderEffect = if (alpha > 0f) blurLevels.getOrNull(level - 1) else null
        }
    }
}
