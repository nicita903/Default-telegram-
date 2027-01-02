package com.vector.messenger.design

import android.graphics.drawable.ColorDrawable
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.vector.messenger.R
import com.vector.messenger.feature.LocalAppearance

internal class BackdropEffectCache {
    private val effects = arrayOfNulls<BlurEffect>(13)
    private var radius = 0f
    fun at(value: Float, maxRadius: Float): BlurEffect? {
        if (maxRadius <= 0f || value <= 0f) return null
        if (radius != maxRadius) {
            effects.fill(null)
            radius = maxRadius
        }
        val step = (value / radius * effects.lastIndex + .5f).toInt().coerceIn(0, effects.lastIndex)
        if (step == 0) return null
        val stepRadius = radius * step / effects.lastIndex
        return effects[step] ?: BlurEffect(stepRadius, stepRadius, TileMode.Clamp).also { effects[step] = it }
    }
}
private class FloatingBackdrop {
    var windows by mutableIntStateOf(0)
    val strengths = mutableStateMapOf<Any, Float>()
}
private val LocalFloatingBackdrop = staticCompositionLocalOf<FloatingBackdrop?> { null }
internal val LocalFloatingContent = staticCompositionLocalOf { false }

@Composable
fun floatingInterfaceOpen(): Boolean = LocalFloatingBackdrop.current?.let { it.windows > 0 || it.strengths.isNotEmpty() } == true

/** One render effect on the actual scene, never on the separate, sharp dialog window. */
@Composable
fun FloatingBackdropHost(content: @Composable () -> Unit) {
    val backdrop = remember { FloatingBackdrop() }
    val effects = remember { BackdropEffectCache() }
    val explicitStrength by remember { derivedStateOf { backdrop.strengths.values.maxOrNull() ?: 0f } }
    val settings = LocalAppearance.current
    val radius = with(LocalDensity.current) { glassBlurRadius().toPx() }
    val available = backdropBlurAvailable()
    val animated = animateFloatAsState(if (backdrop.windows > 0 && available) radius else 0f,
        VectorMotionSpec.transition(settings), label = "Floating backdrop")
    CompositionLocalProvider(LocalFloatingBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize().then(if (available) Modifier.graphicsLayer {
            val value = maxOf(animated.value, explicitStrength * radius)
            renderEffect = effects.at(value, radius)
        } else Modifier)) { content() }
    }
}

@Composable
internal fun RegisterFloatingBackdrop(strength: Float? = null) {
    val backdrop = LocalFloatingBackdrop.current
    val token = remember { Any() }
    val explicit = strength != null
    DisposableEffect(backdrop, explicit) {
        if (backdrop != null) { if (explicit) backdrop.strengths[token] = strength ?: 0f else backdrop.windows++ }
        onDispose { if (backdrop != null) { if (explicit) backdrop.strengths.remove(token) else backdrop.windows-- } }
    }
    SideEffect { if (explicit && backdrop != null) backdrop.strengths[token] = strength!!.coerceIn(0f, 1f) }
}

/** Native window owns focus, outside taps, Back and exit animation even if the caller removes it. */
@Composable
fun DefaultFloatingDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    RegisterFloatingBackdrop()
    val settings = LocalAppearance.current
    val colors = DefaultDesign.colors
    val available = backdropBlurAvailable()
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ConfigureFloatingWindow()
        CompositionLocalProvider(LocalFloatingContent provides true) {
            // Wrap content, rather than a fullscreen hit target: outside taps still dismiss.
            Column(Modifier.safeDrawingPadding().imePadding().padding(24.dp)
                .widthIn(max = 440.dp).fillMaxWidth().heightIn(max = 580.dp)
                .semantics { paneTitle = title },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(title, color = colors.text, style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
                content()
            }
        }
    }
}

/** Borderless modal using the same scene blur, dimming, focus and window motion as dialogs. */
@Composable
fun DefaultFloatingOverlay(onDismiss: () -> Unit, transitionProgress: Float? = null, content: @Composable () -> Unit) {
    RegisterFloatingBackdrop(transitionProgress)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, securePolicy = com.vector.messenger.feature.capturePolicy())) {
        ConfigureFloatingWindow(transitionProgress)
        CompositionLocalProvider(LocalFloatingContent provides true) { content() }
    }
}

// Keep the window transparent and stable. Only the drawing layers track the animation.
@Composable
private fun OptionBackdrop(progress: State<Float>, messages: MutableFloatState?) {
    val value = progress.value.coerceIn(0f, 1f)
    // Blur the entire rendered scene, including overlays and newly decoded media.
    // The options dialog lives in a separate window and stays sharp.
    RegisterFloatingBackdrop(value)
    if (messages != null) {
        DisposableEffect(messages) { onDispose { messages.floatValue = 0f } }
        SideEffect { messages.floatValue = value }
    }
}

@Composable
internal fun OptionWindow(onDismiss: () -> Unit, progress: State<Float>,
    messages: MutableFloatState?, content: @Composable () -> Unit) {
    OptionBackdrop(progress, messages)
    val white = DefaultDesign.colors.isWhite
    val blur = backdropBlurAvailable()
    val profile = messages == null
    val shade = if (white) androidx.compose.ui.graphics.Color.White.copy(alpha = if (blur) .86f else .97f)
        else androidx.compose.ui.graphics.Color.Black.copy(alpha = if (profile) { if (blur) .68f else .82f } else if (blur) .5f else .73f)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, securePolicy = com.vector.messenger.feature.capturePolicy())) {
        ConfigureFloatingWindow(0f)
        CompositionLocalProvider(LocalFloatingContent provides true) {
            Box(Modifier.fillMaxSize().drawBehind {
                val t = progress.value.coerceIn(0f, 1f)
                drawRect(shade.copy(alpha = shade.alpha * t))
                if (white && profile) drawRect(androidx.compose.ui.graphics.Color.Black.copy(alpha = .12f * t))
            }) { content() }
        }
    }
}

@Composable
private fun ConfigureFloatingWindow(progress: Float? = null) {
    val settings = LocalAppearance.current
    val available = backdropBlurAvailable()
    val colors = DefaultDesign.colors
    val white = colors.isWhite
    val windowTint = remember { ColorDrawable(android.graphics.Color.WHITE) }
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            val frames = window?.let { com.vector.messenger.performance.WindowFrameMetrics.attach(it, "floating") }
            onDispose { frames?.close() }
        }
        DisposableEffect(window, settings.reducedMotion, settings.intensity, available, progress != null, white) {
            window?.apply {
                setBackgroundDrawable(if (white) windowTint else ColorDrawable(android.graphics.Color.TRANSPARENT))
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                attributes = attributes.apply {
                    dimAmount = if (white) .06f else if (available) .48f else .78f
                    windowAnimations = if (progress != null || VectorMotionSpec.strength(settings) == 0f) 0 else R.style.DefaultFloatingWindowAnimation
                }
                if (progress != null) setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            onDispose { /* The window is dismissed by Compose; no retained overlay or job. */ }
        }
        DisposableEffect(window, white) {
            val controller = window?.takeIf { white }?.let { WindowCompat.getInsetsController(it, it.decorView) }
            val status = controller?.isAppearanceLightStatusBars
            val navigation = controller?.isAppearanceLightNavigationBars
            controller?.isAppearanceLightStatusBars = true
            controller?.isAppearanceLightNavigationBars = true
            onDispose {
                if (controller != null && status != null && navigation != null) {
                    controller.isAppearanceLightStatusBars = status
                    controller.isAppearanceLightNavigationBars = navigation
                }
            }
        }
        SideEffect {
            if (white) windowTint.alpha = (255 * (if (available) .86f else .97f) * (progress ?: 1f)).toInt()
            if (progress != null && window != null) window.attributes = window.attributes.apply {
                dimAmount = (if (white) .06f else if (available) .40f else .68f) * progress
            }
        }
 }

/** Retains the modal through its exit transition; the shared backdrop follows the same clock. */
@Composable
fun DefaultFloatingWorkspace(visible: Boolean, title: String, onDismiss: () -> Unit, originBounds: Rect? = null,
    onBack: (() -> Unit)? = null, borderlessForm: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val settings = LocalAppearance.current
    val lightweightEffects = useLightweightEffects()
    val state = remember { MutableTransitionState(false) }
    state.targetState = visible
    val transition = updateTransition(state, label = "Floating workspace")
    val progress by transition.animateFloat(transitionSpec = {
        if (borderlessForm) VectorMotionSpec.menuTravel(targetState, 1f, settings)
        else tween(VectorMotionSpec.duration(240, settings), easing = FastOutSlowInEasing)
    }, label = "Workspace visibility") { if (it) 1f else 0f }
    if (state.currentState || state.targetState) {
        DefaultFloatingOverlay(onDismiss = { if (visible) (onBack ?: onDismiss)() }, transitionProgress = progress) {
            val density = LocalDensity.current
            val colors = DefaultDesign.colors
            val dismiss by rememberUpdatedState(onDismiss)
            val interaction = remember { MutableInteractionSource() }
            var containerBounds by remember { mutableStateOf<Rect?>(null) }
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                .onGloballyPositioned { containerBounds = it.boundsInWindow() }, contentAlignment = Alignment.Center) {
                Box(Modifier.matchParentSize().clickable(interactionSource = interaction, indication = null) { dismiss() })
                val expandedHeight = maxHeight * .92f
                val expandedWidth = (maxWidth - 24.dp).coerceAtLeast(1.dp)
                // Keep media grids at their final size on the lighter rendering path.
                val origin = originBounds?.takeIf { !lightweightEffects && it.height > 0f && it.width > 0f }
                val minimumScale = if (borderlessForm) .08f else .35f
                val originScaleY = origin?.let { with(density) { it.height / expandedHeight.toPx().coerceAtLeast(1f) } }?.coerceIn(minimumScale, 1f)
                val originScaleX = origin?.let { with(density) { it.width / expandedWidth.toPx().coerceAtLeast(1f) } }?.coerceIn(minimumScale, 1f)
                val originOffset = if (origin != null && containerBounds != null) origin.center - containerBounds!!.center
                    else androidx.compose.ui.geometry.Offset.Zero
                // Preview dialogs register with this scoped host, blurring the workspace once.
                Box(Modifier.width(expandedWidth).height(expandedHeight).graphicsLayer {
                    if (borderlessForm) translationX = originOffset.x * (1f - progress)
                    translationY = originOffset.y * (1f - progress)
                }) { FloatingBackdropHost {
                    Box(Modifier.fillMaxSize()
                        .graphicsLayer {
                            alpha = progress
                            val startScaleX = originScaleX ?: if (lightweightEffects) 1f else .97f
                            val startScaleY = originScaleY ?: startScaleX
                            scaleX = startScaleX + (1f - startScaleX) * progress
                            scaleY = startScaleY + (1f - startScaleY) * progress
                            translationY = if (origin == null) with(density) { 12.dp.toPx() } * (1f - progress) else 0f
                        }.clip(RoundedCornerShape(24.dp))
                        .background(if (borderlessForm) androidx.compose.ui.graphics.Color.Transparent
                            else if (!colors.isWhite && settings.amoledBlack) colors.panel else colors.panel.copy(alpha = if (LocalFlatSurfaces.current) 1f else .94f))) {
                        Box(Modifier.matchParentSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { })
                        Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
                        if (!borderlessForm) Box(Modifier.fillMaxWidth().height(24.dp).pointerInput(Unit) {
                            var distance = 0f
                            detectVerticalDragGestures(onDragStart = { distance = 0f }, onDragEnd = { if (distance > 48.dp.toPx()) dismiss() }, onDragCancel = { distance = 0f }) { change, amount ->
                                distance += amount; change.consume()
                            }
                        }, contentAlignment = Alignment.Center) {
                            Box(Modifier.width(32.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(colors.secondary.copy(alpha = .35f)))
                        }
                        content()
                        }
                    }
                } }
            }
        }
    }
}
