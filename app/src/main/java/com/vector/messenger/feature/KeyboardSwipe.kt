package com.vector.messenger.feature

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Build
import android.os.CancellationSignal
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.compose.runtime.*
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationControlListenerCompat
import androidx.core.view.WindowInsetsAnimationControllerCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

/** Shared only by the active chat's gesture and its existing editor. */
class KeyboardSwipe internal constructor() {
    internal var available by mutableStateOf(false)
    internal var tracking by mutableStateOf(false)
        private set
    internal var open: (() -> Unit)? = null
    internal var cancelFocus: (() -> Unit)? = null
    internal var frameY = Float.NaN
    internal var controlsY = Float.NaN
    internal var sceneY = 0f
    internal var order = emptyList<ComposerPart>()
    internal var reversed = false
    internal var canAttach = false
    internal var canRecord = false
    internal var openPanel: ((ComposerPart) -> Unit)? = null
    internal var pulling by mutableStateOf<ComposerPart?>(null)
    internal var released by mutableStateOf<ComposerPart?>(null)
    internal var amount by mutableFloatStateOf(0f)
    internal var heightPx = 0
    private var distance = 0f
    private var live: WindowInsetsAnimationControllerCompat? = null
    private var request: CancellationSignal? = null
    private var settling: ValueAnimator? = null
    internal var interactive = false
        private set

    internal fun begin(view: View, animate: Boolean) {
        if (settling != null) return
        distance = 0f
        interactive = animate && Build.VERSION.SDK_INT >= 30 && view.isAttachedToWindow
        tracking = true
    }

    // Called after focus has reached the existing editor. A short flick may
    // already have finished, in which case the ordinary keyboard key takes over.
    @Suppress("DEPRECATION")
    internal fun acquire(view: View) {
        if (!tracking || !interactive || request != null) return
        val host = ViewCompat.getWindowInsetsController(view) ?: return
        val token = CancellationSignal()
        request = token
        val listener = object : WindowInsetsAnimationControlListenerCompat {
            override fun onReady(controller: WindowInsetsAnimationControllerCompat, types: Int) {
                if (request !== token || !tracking) {
                    if (controller.isReady) controller.finish(false)
                    return
                }
                live = controller
                val span = controller.shownStateInsets.bottom - controller.hiddenStateInsets.bottom
                if (span > 0) heightPx = span
                draw(distance)
            }
            override fun onCancelled(controller: WindowInsetsAnimationControllerCompat?) {
                if (request === token) { live = null; request = null }
            }
            override fun onFinished(controller: WindowInsetsAnimationControllerCompat) {
                if (request === token) { live = null; request = null }
            }
        }
        try {
            host.controlWindowInsetsAnimation(WindowInsetsCompat.Type.ime(), -1L, null, token, listener)
        } catch (_: IllegalStateException) {
            request = null
        }
    }

    internal fun move(fraction: Float) {
        if (!tracking) return
        distance = fraction.coerceIn(0f, 1f)
        draw(distance)
    }

    private fun draw(f: Float) {
        val c = live?.takeIf { it.isReady } ?: return
        val low = c.hiddenStateInsets
        val high = c.shownStateInsets
        val bottom = low.bottom + ((high.bottom - low.bottom) * f).roundToInt()
        c.setInsetsAndAlpha(Insets.of(high.left, high.top, high.right, bottom), 1f, f)
    }

    internal fun end(show: Boolean, duration: Int) {
        if (!tracking) return
        tracking = false
        val c = live
        if (c == null || !c.isReady) {
            val pending = request
            request = null
            pending?.cancel()
            if (show) open?.invoke() else if (interactive) cancelFocus?.invoke()
            return
        }
        val target = if (show) 1f else 0f
        val animation = ValueAnimator.ofFloat(distance, target)
        settling = animation
        animation.duration = duration.toLong()
        animation.interpolator = DecelerateInterpolator()
        animation.addUpdateListener { draw(it.animatedValue as Float) }
        animation.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animator: Animator) {
                if (settling !== animator) return
                settling = null
                if (c.isReady) c.finish(show)
                else if (show) open?.invoke()
                if (!show) cancelFocus?.invoke()
            }
        })
        animation.start()
    }

    internal fun dispose() {
        tracking = false
        val animation = settling
        settling = null
        animation?.cancel()
        live?.takeIf { it.isReady }?.finish(false)
        request?.cancel()
        request = null
        live = null
        openPanel = null
        released = null
        pulling = null
        amount = 0f
        open = null
        cancelFocus = null
        available = false
    }
}
