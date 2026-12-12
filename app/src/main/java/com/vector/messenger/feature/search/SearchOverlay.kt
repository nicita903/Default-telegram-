package com.vector.messenger.feature.search

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.design.*
import com.vector.messenger.feature.ComposerControl
import com.vector.messenger.feature.composerControlShape
import com.vector.messenger.feature.composerControlSurface
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.SettingsIcons
import com.vector.messenger.navigation.MenuMotion
import com.vector.messenger.navigation.rememberMenuMotion
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.messenger.navigation.gesture.rememberTouchExplorationEnabled
import com.vector.messenger.navigation.gesture.PullSearchState
import com.vector.messenger.navigation.gesture.SearchArmedProgress

@Composable
internal fun SearchOverlay(
    open: Boolean, inputEnabled: Boolean, viewModel: SearchViewModel,
    scope: SearchScope, onScope: (SearchScope) -> Unit, onClose: () -> Unit, onOpen: (Long) -> Unit,
    onSettings: (() -> Unit)? = null, modifier: Modifier = Modifier,
    spatial: MenuMotion = rememberMenuMotion(open, verticalSearch = true), onMusic: () -> Unit = {},
    onCreated: (com.vector.core.Chat, String?) -> Unit = { chat, _ -> onOpen(chat.id) },
    pull: PullSearchState? = null,
) {
    val chats = rememberLazyListState()
    val music = rememberLazyListState()
    val contacts = rememberLazyListState()
    val holder = rememberSaveableStateHolder()
    var creationForm by remember { mutableStateOf<ContactFormOrigin?>(null) }
    var formVisible by remember { mutableStateOf(false) }
    if (!open && (!spatial.searchActivated || !spatial.visible && !spatial.moving)) return

    val appearance = LocalAppearance.current
    val strength = VectorMotionSpec.strength(appearance)
    val modeOffset = with(LocalDensity.current) { (8.dp.toPx() * strength).toInt() }
    val query by viewModel.query(scope).collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    val status by viewModel.status.collectAsStateWithLifecycle()
    val canCreate = status.live && viewModel.telegramContacts?.available == true
    LaunchedEffect(open, scope, status.session) {
        if (!open || scope != SearchScope.Contacts) formVisible = false
    }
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
        Column(modifier.fillMaxSize().clipToBounds().designCanvas().excludeModuleGestures()
            .then(if (open) Modifier else Modifier.clearAndSetSemantics {})
            .safeDrawingPadding().imePadding().testTag("search_layer")) {
            val placeholder = when (scope) {
                SearchScope.Chats -> "Search anything…"
                SearchScope.Contacts -> "Find a contact…"
                SearchScope.Music -> "Search music"
            }
            DefaultInput(query, { viewModel.query(scope, it) }, placeholder,
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp)
                    .searchReveal(spatial, strength, 72, 196).testTag("search_input"),
                leadingContent = {
                    val handoff by remember(spatial, pull, strength) {
                        derivedStateOf { strength > 0f && pull?.sharedIcon == true && spatial.progress < SearchIconLanding }
                    }
                    Box(Modifier.fillMaxSize().onGloballyPositioned { pull?.iconTarget = it.boundsInRoot().center }) {
                        if (!handoff) DesignIcon(Icons.Default.Search, null, Modifier.fillMaxSize(), tint = DefaultDesign.colors.secondary)
                    }
                }, framed = false,
                trailing = if (query.isNotEmpty()) ({
                    DefaultIconControl(Icons.Default.Close, "Clear search", { viewModel.query(scope, "") },
                        enabled = inputEnabled, quiet = true)
                }) else null,
                surface = composerControlSurface(), shape = composerControlShape())

            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                ComposerControl(Icons.Default.Add, "New chat", { select(SearchScope.Contacts) }, inputEnabled,
                    selectedSurface = scope == SearchScope.Contacts, label = "New chat",
                    modifier = Modifier.weight(1f).height(50.dp).searchReveal(spatial, strength, 94, 240)
                        .semantics { selected = scope == SearchScope.Contacts }.testTag("search_new_chat"))
                ComposerControl(VectorIcons.Music, "Music", { select(SearchScope.Music) }, inputEnabled,
                    selectedSurface = scope == SearchScope.Music, label = "Music",
                    modifier = Modifier.weight(1f).height(50.dp).searchReveal(spatial, strength, 116, 262)
                        .semantics { selected = scope == SearchScope.Music }.testTag("search_music"))
                if (onSettings != null) {
                    DefaultIconControl(SettingsIcons.Controls, "Search settings", onSettings,
                        Modifier.searchReveal(spatial, strength, 138, 284), enabled = inputEnabled, quiet = true)
                }
            }

            ContactCreationActions(scope == SearchScope.Contacts && canCreate, inputEnabled) { origin ->
                feedback()
                creationForm = origin
                formVisible = true
            }

            AnimatedContent(scope, Modifier.weight(1f).fillMaxWidth().clipToBounds()
                .searchReveal(spatial, strength, 160, 386).testTag("search_workspace"),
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
                    }, onMusic = onMusic, onCreated = onCreated, feedback = ::feedback,
                        form = creationForm, formVisible = formVisible, onDismissForm = { formVisible = false })
                }
            }

            Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 28.dp)
                .searchExitGesture(gestureEnabled, appearance.pullDistance, spatial, onThreshold = ::feedback, onDismiss = onClose),
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(64.dp, 52.dp).testTag("search_exit").searchReveal(spatial, strength, 145, 325)) {
                    ComposerControl(Icons.Default.KeyboardArrowUp, "Close search", ::dismiss, inputEnabled)
                }
            }
        }
    }
}

private fun Modifier.searchReveal(motion: MenuMotion, strength: Float, start: Int, end: Int): Modifier {
    if (strength == 0f) return this
    return graphicsLayer {
        val phase = VectorMotionSpec.searchCascadePhase(motion.progress, start, end)
        val remaining = (1f - phase) * strength
        alpha = 1f - remaining
        translationY = -12.dp.toPx() * remaining
        scaleX = 1f - .04f * remaining
        scaleY = scaleX
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}

private const val SearchIconLanding = .78f

@Composable
internal fun SearchPullIcon(pull: PullSearchState, motion: MenuMotion, modifier: Modifier = Modifier) {
    val visible by remember(pull, motion) {
        derivedStateOf { pull.sharedIcon && (pull.tracking || motion.visible) && motion.progress < SearchIconLanding }
    }
    if (!visible) return
    val appearance = LocalAppearance.current
    val strength = VectorMotionSpec.strength(appearance)
    if (strength == 0f && !pull.tracking) return
    val pulse = remember { Animatable(1f) }
    val armsAtEntry = remember { pull.armCount }
    LaunchedEffect(pull.armCount) {
        if (pull.armCount != armsAtEntry && strength > 0f) {
            pulse.animateTo(VectorMotionSpec.pressScale(.86f, appearance), VectorMotionSpec.press(true, appearance))
            pulse.animateTo(1f, VectorMotionSpec.press(false, appearance))
        }
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    MusicPalette {
        Box(modifier.fillMaxSize().safeDrawingPadding().padding(top = 8.dp), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.size(38.dp).onGloballyPositioned { origin = it.boundsInRoot().center }
                .testTag("search_pull_icon").graphicsLayer {
                    val approach = (motion.progress / SearchArmedProgress).coerceIn(0f, 1f)
                    val flight = VectorMotionSpec.searchCascadePhase(motion.progress, 83, (410 * SearchIconLanding).toInt())
                    val destination = pull.iconTarget ?: origin
                    translationX = (destination.x - origin.x) * flight
                    translationY = (destination.y - origin.y) * flight
                    alpha = approach
                    val size = 1f - .35f * (1f - approach) * strength
                    scaleX = size * pulse.value
                    scaleY = scaleX
                }, contentAlignment = Alignment.Center) {
                val fill = composerControlSurface()
                Box(Modifier.fillMaxSize().graphicsLayer {
                    alpha = 1f - VectorMotionSpec.searchCascadePhase(motion.progress, 84, 260)
                }.background(fill, composerControlShape()))
                DesignIcon(Icons.Default.Search, null, Modifier.size(18.dp), tint = DefaultDesign.colors.secondary)
            }
        }
    }
}
