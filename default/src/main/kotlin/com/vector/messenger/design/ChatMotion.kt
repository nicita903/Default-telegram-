package com.vector.messenger.design

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import com.vector.messenger.feature.AppearanceSettings

/** Chat geometry settles without overshoot; shared timing keeps neighboring controls together. */
object ChatMotion {
    val easing = CubicBezierEasing(.2f, 0f, .2f, 1f)
    fun <T> geometry(settings: AppearanceSettings): FiniteAnimationSpec<T> =
        tween(VectorMotionSpec.duration(260, settings), easing = easing)
    fun <T> fade(settings: AppearanceSettings): FiniteAnimationSpec<T> =
        tween(VectorMotionSpec.duration(220, settings), easing = easing)
    fun <T> scroll(settings: AppearanceSettings): FiniteAnimationSpec<T> =
        tween(VectorMotionSpec.duration(320, settings), easing = easing)
}
