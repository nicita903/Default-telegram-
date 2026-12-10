package com.vector.messenger.design

import android.app.ActivityManager
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.State
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

internal val LocalGraphicsBudget = staticCompositionLocalOf<State<Boolean>?> { null }

/** Leave more frame time for input and scrolling on devices with fewer resources. */
@Composable
internal fun useLightweightEffects(): Boolean {
    val context = LocalContext.current.applicationContext
    val display = LocalView.current.display
    val mode = display?.mode
    val constrained = remember(context, mode) {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        val pixelsPerSecond = mode?.let { it.physicalWidth.toDouble() * it.physicalHeight * it.refreshRate } ?: 0.0
        // Full-resolution offscreen passes are particularly costly on large high-refresh surfaces.
        activityManager?.isLowRamDevice == true || Runtime.getRuntime().availableProcessors() <= 4 ||
            pixelsPerSecond >= 350_000_000.0
    }
    return constrained || LocalGraphicsBudget.current?.value == true
}

@Composable
internal fun GraphicsBudgetHost(enableSampling: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val window = remember(context) { activityWindow(context) }
    val constrained = useLightweightEffects()
    val reduced = remember(window) { mutableStateOf(false) }
    val observe = enableSampling && !constrained && !reduced.value && Build.VERSION.SDK_INT >= 31
    DisposableEffect(window, observe) {
        if (window == null || !observe) return@DisposableEffect onDispose { }
        val worker = HandlerThread("DefaultGraphicsBudget").apply { start() }
        val main = Handler(Looper.getMainLooper())
        val reduceEffects = Runnable { reduced.value = true }
        var frames = 0
        var lateGpuFrames = 0
        var signaled = false
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            if (!signaled && metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
                val deadline = metrics.getMetric(FrameMetrics.DEADLINE)
                val gpu = metrics.getMetric(FrameMetrics.GPU_DURATION)
                if (deadline > 0 && gpu > 0) {
                    frames++
                    if (gpu >= deadline * .8 && metrics.getMetric(FrameMetrics.TOTAL_DURATION) > deadline) lateGpuFrames++
                    if (frames == 60) {
                        // Require sustained GPU pressure. Once lowered, keep the same quality for this window.
                        if (lateGpuFrames >= 15) {
                            signaled = true
                            main.post(reduceEffects)
                        }
                        frames = 0
                        lateGpuFrames = 0
                    }
                }
            }
        }
        window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper))
        onDispose {
            window.removeOnFrameMetricsAvailableListener(listener)
            worker.quitSafely()
            main.removeCallbacks(reduceEffects)
        }
    }
    CompositionLocalProvider(LocalGraphicsBudget provides reduced, content = content)
}

private tailrec fun activityWindow(context: Context): Window? = when (context) {
    is Activity -> context.window
    is ContextWrapper -> if (context.baseContext !== context) activityWindow(context.baseContext) else null
    else -> null
}
