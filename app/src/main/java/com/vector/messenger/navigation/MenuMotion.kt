package com.vector.messenger.navigation

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.CubicBezierEasing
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
import com.vector.messenger.navigation.gesture.SearchArmedProgress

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
    fun startDrag() { dragging = true }

    fun drag(delta: Float) {
        progress = (progress + delta).coerceIn(0f, 1f)
        retraction *= (1f - kotlin.math.abs(delta)).coerceAtLeast(0f)
    }

    fun preview(fraction: Float) {
        if (!dragging) startDrag()
        progress = fraction.coerceIn(0f, 1f)
    }

    fun finishDrag(velocity: Float): Boolean {
        dragging = false
        return shouldDismissMenu(progress, velocity)
    }

    fun cancelDrag() { dragging = false }
    fun armSearch() { searchActivated = true }

    suspend fun settle(open: Boolean, appearance: AppearanceSettings, verticalSearch: Boolean = false) {
        if (dragging) return
        if (verticalSearch && open) armSearch()
        val target = if (open) 1f else 0f
        val start = progress
        val distance = kotlin.math.abs(target - start)
        if (distance == 0f) {
            retraction = 0f
            if (!open) searchActivated = false
            return
        }
        val initialRetraction = retraction
        moving = true
        try {
            val spec = if (verticalSearch) {
                val full = if (open) 385 else 295
                val millis = (full * distance).toInt().coerceAtLeast(145)
                tween<Float>(VectorMotionSpec.duration(millis, appearance),
                    easing = CubicBezierEasing(.24f, .04f, .2f, 1f))
            } else VectorMotionSpec.menuTravel(open, distance, appearance)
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
internal fun rememberMenuMotion(open: Boolean, verticalSearch: Boolean = false): MenuMotion {
    val motion = remember { MenuMotion(open) }
    val appearance = LocalAppearance.current
    LaunchedEffect(open, motion.dragging, appearance.speed, appearance.reducedMotion, appearance.intensity, verticalSearch) {
        motion.settle(open, appearance, verticalSearch)
    }
    return motion
}

@Composable
internal fun Modifier.menuBackdrop(
    motion: MenuMotion,
    vertical: MenuMotion? = null,
    searchFromPull: () -> Boolean = { false },
): Modifier {
    val strength = VectorMotionSpec.strength(LocalAppearance.current)
    return graphicsLayer {
        fun phase(progress: Float) = if (strength == 0f && progress < 1f) 0f else VectorMotionSpec.menuSpatialPhase(progress)
        val horizontal = phase(motion.progress)
        val searchProgress = vertical?.progress ?: 0f
        val lens = searchFromPull() && searchProgress > 0f
        val downward = phase(if (lens)
            ((searchProgress - SearchArmedProgress) / (1f - SearchArmedProgress)).coerceAtLeast(0f)
        else searchProgress)
        // Keep the list close to its original position during the handoff. Move it out of
        // hit testing only after it has faded away, so the search controls own touch input.
        val displacement = maxOf(horizontal, if (lens) 0f else downward)
        alpha = if (lens) 1f - downward * downward * (3f - 2f * downward) else 1f
        scaleX = 1f - .12f * displacement * strength
        scaleY = scaleX
        transformOrigin = if (downward > horizontal) TransformOrigin(.5f, 0f) else TransformOrigin(0f, .5f)
        translationX = size.width * horizontal
        translationY = if (lens && downward < 1f) 16.dp.toPx() * downward * strength
            else size.height * downward
        shape = RoundedCornerShape((22 * displacement * strength).dp)
        clip = displacement > 0f && strength > 0f
    }
}
