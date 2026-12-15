package com.vector.messenger.design

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import com.vector.messenger.feature.LocalAppearance

/** Borderless action surface with the same retained blur/window ownership as Message Control. */
@Composable fun DefaultActionOverlay(visible: Boolean, title: String, onDismiss: () -> Unit,
    preview: (@Composable () -> Unit)? = null, previewOrigin: Rect? = null, onClosed: () -> Unit = {},
    conversationPanel: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val state = remember { MutableTransitionState(false) }; state.targetState = visible
    val a = LocalAppearance.current
    val transition = updateTransition(state, label = "Action overlay")
    val closed by rememberUpdatedState(onClosed)
    LaunchedEffect(state.currentState,state.targetState,state.isIdle) {if(state.isIdle && !state.currentState && !state.targetState)closed()}
    val p by transition.animateFloat(transitionSpec = { tween(VectorMotionSpec.duration(210, a), easing = FastOutSlowInEasing) }, label = "Action reveal") { if (it) 1f else 0f }
    if (state.currentState || state.targetState) DefaultFloatingOverlay(onDismiss, transitionProgress = p) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
            Box(Modifier.matchParentSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() })
            Column(Modifier.widthIn(max = 380.dp).fillMaxWidth(.9f).heightIn(max = 640.dp)
                .graphicsLayer { alpha = if(preview==null)p else 1f; scaleX = 1f - .035f * (1f - p); scaleY = scaleX }
                .then(if (conversationPanel) Modifier.clip(DefaultDesign.panelShape)
                    .background(DefaultDesign.colors.panel.copy(alpha = .92f)).padding(vertical = 8.dp) else Modifier)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .semantics { paneTitle = title }) {
                if (preview != null) {
                    var target by remember { mutableStateOf<Rect?>(null) }
                    Box(Modifier.onGloballyPositioned { if(target==null)target = it.boundsInWindow() }.graphicsLayer {
                        if(previewOrigin!=null && target!=null) {translationX=(previewOrigin.center.x-target!!.center.x)*(1f-p);translationY=(previewOrigin.center.y-target!!.center.y)*(1f-p)}
                    }) { preview() }
                }
                if (!conversationPanel) Text(title, Modifier.graphicsLayer {if(preview!=null)alpha=p}.padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() }, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelLarge)
                Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()).graphicsLayer {if(preview!=null)alpha=p},content=content)
            }
        }
    }
}
