package com.vector.messenger.feature.search

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.design.*
import com.vector.messenger.feature.ComposerControl
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.SettingsIcons
import com.vector.messenger.navigation.MenuMotion
import com.vector.messenger.navigation.rememberMenuMotion
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.messenger.navigation.gesture.rememberTouchExplorationEnabled

@Composable
internal fun SearchOverlay(
    open: Boolean, inputEnabled: Boolean, viewModel: SearchViewModel,
    scope: SearchScope, onScope: (SearchScope) -> Unit, onClose: () -> Unit, onOpen: (Long) -> Unit,
    onSettings: (() -> Unit)? = null, modifier: Modifier = Modifier,
    spatial: MenuMotion = rememberMenuMotion(open), onMusic: () -> Unit = {},
) {
    val chats = rememberLazyListState()
    val music = rememberLazyListState()
    val contacts = rememberLazyListState()
    val holder = rememberSaveableStateHolder()
    if (!open && !spatial.visible && !spatial.moving) return

    val appearance = LocalAppearance.current
    val strength = VectorMotionSpec.strength(appearance)
    val modeOffset = with(LocalDensity.current) { (8.dp.toPx() * strength).toInt() }
    val query by viewModel.query(scope).collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    fun feedback() {
        if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    fun select(target: SearchScope) {
        feedback()
        onScope(if (target == scope) SearchScope.Chats else target)
    }
    fun dismiss() {
        feedback()
        onClose()
    }
    val touchExploration = rememberTouchExplorationEnabled()
    val gestureEnabled = inputEnabled && appearance.dismissSearch && !touchExploration

    MusicPalette {
        val colors = DefaultDesign.colors
        Column(modifier.fillMaxSize().clipToBounds().designCanvas().excludeModuleGestures()
            .safeDrawingPadding().imePadding().testTag("search_layer")) {
            Box(Modifier.fillMaxWidth().height(40.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(112.dp, 40.dp).testTag("search_handle")
                    .searchExitGesture(gestureEnabled, appearance.pullDistance, spatial, ::dismiss),
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(32.dp, 4.dp)
                        .searchReveal(spatial, strength, 10, 126)
                        .background(colors.secondary, DefaultDesign.controlShape))
                }
                if (onSettings != null) {
                    DefaultIconControl(SettingsIcons.Controls, "Search settings", onSettings,
                        Modifier.align(Alignment.CenterEnd).padding(end = 14.dp)
                            .searchReveal(spatial, strength, 88, 232), enabled = inputEnabled, quiet = true)
                }
            }

            val placeholder = when (scope) {
                SearchScope.Chats -> "Search anything…"
                SearchScope.Contacts -> "Find a contact"
                SearchScope.Music -> "Search music"
            }
            DefaultInput(query, { viewModel.query(scope, it) }, placeholder,
                Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                    .searchReveal(spatial, strength, 20, 162).testTag("search_input"),
                leadingIcon = Icons.Default.Search, framed = false,
                trailing = if (query.isNotEmpty()) ({
                    DefaultIconControl(Icons.Default.Close, "Clear search", { viewModel.query(scope, "") },
                        enabled = inputEnabled, quiet = true)
                }) else null,
                surface = colors.text.copy(alpha = if (appearance.amoledBlack) .09f else .065f))

            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ComposerControl(Icons.Default.Add, "New chat", { select(SearchScope.Contacts) }, inputEnabled,
                    emphasized = scope == SearchScope.Contacts, label = "New chat",
                    modifier = Modifier.weight(1f).height(50.dp).searchReveal(spatial, strength, 60, 206)
                        .semantics { selected = scope == SearchScope.Contacts }.testTag("search_new_chat"))
                ComposerControl(VectorIcons.Music, "Music", { select(SearchScope.Music) }, inputEnabled,
                    emphasized = scope == SearchScope.Music, label = "Music",
                    modifier = Modifier.weight(1f).height(50.dp).searchReveal(spatial, strength, 82, 226)
                        .semantics { selected = scope == SearchScope.Music }.testTag("search_music"))
            }

            AnimatedContent(scope, Modifier.weight(1f).fillMaxWidth().clipToBounds()
                .searchReveal(spatial, strength, 128, 318).testTag("search_workspace"),
                transitionSpec = {
                    val duration = VectorMotionSpec.duration(175, appearance)
                    (fadeIn(tween(duration)) + slideInVertically(tween(duration)) {
                        modeOffset
                    }) togetherWith ExitTransition.None
                }, label = "Search mode") { mode ->
                holder.SaveableStateProvider(mode.name) {
                    SearchWorkspace(viewModel, mode, onOpen, listState = when (mode) {
                        SearchScope.Chats -> chats
                        SearchScope.Music -> music
                        SearchScope.Contacts -> contacts
                    }, onMusic = onMusic)
                }
            }

            Box(Modifier.align(Alignment.CenterHorizontally).size(64.dp, 52.dp)
                .testTag("search_exit").searchExitGesture(gestureEnabled, appearance.pullDistance, spatial, ::dismiss)) {
                Box(Modifier.fillMaxSize().searchReveal(spatial, strength, 105, 270)) {
                    ComposerControl(Icons.Default.KeyboardArrowUp, "Close search", ::dismiss, inputEnabled)
                }
            }
        }
    }
}

private fun Modifier.searchReveal(motion: MenuMotion, strength: Float, start: Int, end: Int): Modifier {
    if (strength == 0f) return this
    return graphicsLayer {
        val phase = VectorMotionSpec.menuCascadePhase(motion.progress, start, end)
        val remaining = (1f - phase) * strength
        alpha = 1f - remaining
        translationY = -12.dp.toPx() * remaining
        scaleX = 1f - .04f * remaining
        scaleY = scaleX
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}
