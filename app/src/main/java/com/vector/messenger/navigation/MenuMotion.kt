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

    fun startDrag() { dragging = true }

    fun drag(delta: Float) {
        progress = (progress + delta).coerceIn(0f, 1f)
        retraction *= (1f - kotlin.math.abs(delta)).coerceAtLeast(0f)
    }

    fun preview(fraction: Float) {
        dragging = true
        progress = fraction.coerceIn(0f, 1f)
    }

    fun finishDrag(velocity: Float): Boolean {
        dragging = false
        return shouldDismissMenu(progress, velocity)
    }

    fun cancelDrag() { dragging = false }

    suspend fun settle(open: Boolean, appearance: AppearanceSettings, switchingScope: Boolean = false) {
        if (dragging) return
        val target = if (open) 1f else 0f
        val start = progress
        val distance = kotlin.math.abs(target - start)
        if (distance == 0f) {
            retraction = 0f
            return
        }
        val initialRetraction = retraction
        moving = true
        try {
            val spec = if (switchingScope) VectorMotionSpec.searchScopeTravel(distance, appearance)
            else VectorMotionSpec.menuTravel(open, distance, appearance)
            animate(start, target, animationSpec = spec) { value, _ ->
                if (!dragging) {
                    val stage = (value - start) / (target - start)
                    progress = value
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
internal fun rememberMenuMotion(open: Boolean, switchingScope: Boolean = false): MenuMotion {
    val motion = remember { MenuMotion(open) }
    val appearance = LocalAppearance.current
    LaunchedEffect(open, motion.dragging, appearance.speed, appearance.reducedMotion, appearance.intensity, switchingScope) {
        motion.settle(open, appearance, switchingScope)
    }
    return motion
}

@Composable
internal fun Modifier.menuBackdrop(
    motion: MenuMotion,
    vertical: MenuMotion? = null,
): Modifier {
    val strength = VectorMotionSpec.strength(LocalAppearance.current)
    return graphicsLayer {
        fun phase(progress: Float) = if (strength == 0f && progress < 1f) 0f else VectorMotionSpec.menuSpatialPhase(progress)
        val horizontal = phase(motion.progress)
        val downward = vertical?.let { phase(it.progress) } ?: 0f
        val displacement = maxOf(horizontal, downward)
        scaleX = 1f - .12f * displacement * strength
        scaleY = scaleX
        transformOrigin = if (downward > horizontal) TransformOrigin(.5f, 0f) else TransformOrigin(0f, .5f)
        translationX = size.width * horizontal
        translationY = size.height * downward
        shape = RoundedCornerShape((22 * displacement * strength).dp)
        clip = displacement > 0f && strength > 0f
    }
}
