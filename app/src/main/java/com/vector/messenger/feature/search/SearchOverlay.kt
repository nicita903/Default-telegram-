package com.vector.messenger.feature.search

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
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
import com.vector.messenger.feature.composerControlSurface
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.navigation.MenuMotion
import com.vector.messenger.navigation.menuItemReveal
import com.vector.messenger.navigation.rememberMenuMotion
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.messenger.navigation.gesture.rememberTouchExplorationEnabled
import com.vector.messenger.navigation.gesture.PullSearchState
import com.vector.messenger.navigation.gesture.lensReveal
import com.vector.messenger.navigation.gesture.searchFieldTravel

@Composable
internal fun SearchOverlay(
    open: Boolean, inputEnabled: Boolean, viewModel: SearchViewModel,
    scope: SearchScope, onScope: (SearchScope) -> Unit, onClose: () -> Unit, onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    spatial: MenuMotion = rememberMenuMotion(open, verticalSearch = true), onMusic: () -> Unit = {},
    onCreated: (com.vector.core.Chat, String?) -> Unit = { chat, _ -> onOpen(chat.id) },
    pull: PullSearchState? = null,
) {
    val chats = rememberLazyListState()
    val music = rememberLazyListState()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val holder = rememberSaveableStateHolder()
    var creationForm by remember { mutableStateOf<ContactFormOrigin?>(null) }
    var formVisible by remember { mutableStateOf(false) }
    if (!open && (!spatial.searchActivated || !spatial.visible && !spatial.moving)) return

    val appearance = LocalAppearance.current
    val strength = VectorMotionSpec.strength(appearance)
    val modeOffset = with(LocalDensity.current) { (8.dp.toPx() * strength).toInt() }
    val haptic = LocalHapticFeedback.current
    val status by viewModel.status.collectAsStateWithLifecycle()
    val canCreate = status.live && viewModel.telegramContacts?.available == true
    LaunchedEffect(open, scope, status.session) {
        if (!open) { formVisible = false; expanded = false }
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
            .safeDrawingPadding().imePadding().padding(top = 8.dp).testTag("search_layer")) {
            if (pull == null) {
                SearchField(viewModel, scope, inputEnabled, spatial, null, Modifier.fillMaxWidth().padding(horizontal = 20.dp))
            } else Spacer(Modifier.height(52.dp))

            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                ComposerControl(MaterialSymbols.Add, "New chat", { feedback(); expanded = !expanded }, inputEnabled,
                    selectedSurface = expanded, label = "New chat", shape = DefaultDesign.controlShape,
                    modifier = Modifier.weight(1f).height(50.dp)
                        .menuItemReveal(spatial, strength, 50, 184, horizontal = 0, vertical = 7, scaleFrom = .96f)
                        .semantics { selected = expanded }.testTag("search_new_chat"))
                ComposerControl(VectorIcons.Music, "Music", { select(SearchScope.Music) }, inputEnabled,
                    selectedSurface = scope == SearchScope.Music, label = "Music", shape = DefaultDesign.controlShape,
                    modifier = Modifier.weight(1f).height(50.dp)
                        .menuItemReveal(spatial, strength, 62, 196, horizontal = 0, vertical = 7, scaleFrom = .96f)
                        .semantics { selected = scope == SearchScope.Music }.testTag("search_music"))
            }

            ContactCreationActions(expanded && canCreate, inputEnabled) { origin ->
                feedback()
                creationForm = origin
                formVisible = true
            }

            AnimatedContent(scope, Modifier.weight(1f).fillMaxWidth().clipToBounds()
                .menuItemReveal(spatial, strength, 100, 260, horizontal = 0, vertical = 12).testTag("search_workspace"),
                transitionSpec = {
                    (fadeIn(VectorMotionSpec.transition(appearance)) + slideInVertically(VectorMotionSpec.transition(appearance)) {
                        modeOffset
                    }) togetherWith ExitTransition.None
                }, label = "Search mode") { mode ->
                holder.SaveableStateProvider(mode.name) {
                    SearchWorkspace(viewModel, mode, onOpen, listState = when (mode) {
                        SearchScope.Chats -> chats
                        SearchScope.Music -> music
                    }, onMusic = onMusic, publicEnabled = open && mode == scope,
                        onDiscovered = { onCreated(it, null) })
                }
            }

            val form = creationForm
            val telegram = viewModel.telegramContacts
            if (form != null && telegram != null && canCreate) {
                val chatRows by viewModel.chats.collectAsStateWithLifecycle()
                val suggestions = remember(chatRows) {
                    chatRows.filter { it.isContact }.mapNotNull { chat ->
                        contactDisplayName(chat.title)?.let { SearchContact(chat.userId, chat.id, it, chat.photo) }
                    }
                }
                key(status.session, form.action) {
                    ContactCreationForm(form, formVisible, telegram, suggestions, ::feedback,
                        onDismiss = { formVisible = false }, onCreated = {
                            formVisible = false
                            onCreated(it.chat, it.notice)
                        })
                }
            }

            Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 28.dp)
                .searchExitGesture(gestureEnabled, appearance.pullDistance, spatial, onThreshold = ::feedback, onDismiss = onClose),
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(52.dp).testTag("search_exit")
                    .menuItemReveal(spatial, strength, 100, 260, horizontal = 0, vertical = 7, scaleFrom = .96f)) {
                    ComposerControl(MaterialSymbols.KeyboardArrowUp, "Close search", ::dismiss, inputEnabled,
                        shape = DefaultDesign.controlShape)
                }
            }
        }
    }
}

@Composable
internal fun SearchField(
    viewModel: SearchViewModel, scope: SearchScope, enabled: Boolean, motion: MenuMotion,
    pull: PullSearchState?, modifier: Modifier = Modifier,
) {
    val query by viewModel.query(scope).collectAsStateWithLifecycle()
    val appearance = LocalAppearance.current
    val pulse = remember { Animatable(1f) }
    val startCount = remember { pull?.armCount }
    LaunchedEffect(pull?.armCount) {
        if (pull?.armCount != startCount && VectorMotionSpec.strength(appearance) > 0f) {
            pulse.animateTo(VectorMotionSpec.pressScale(.968f, appearance), VectorMotionSpec.press(true, appearance))
            pulse.animateTo(1f, VectorMotionSpec.press(false, appearance))
        }
    }
    val floating = pull?.sharedIcon == true
    val reduced = VectorMotionSpec.strength(appearance) == 0f
    fun expansion() = if (floating) searchFieldTravel(motion.progress) else 1f
    MusicPalette {
        BoxWithConstraints(modifier, contentAlignment = Alignment.TopCenter) {
            val width = maxWidth
            val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
            val topInset = WindowInsets.safeDrawing.getTop(LocalDensity.current)
            val field = (if (pull?.sharedIcon == true) Modifier else Modifier.menuItemReveal(
                motion, VectorMotionSpec.strength(appearance), 30, 165, horizontal = 0, vertical = 7, scaleFrom = .96f
            )).layout { measurable, constraints ->
                val min = DefaultDesign.inputHeight.roundToPx()
                val available = width.roundToPx()
                val current = (min + (available - min) * expansion()).toInt().coerceIn(0, available)
                val placeable = measurable.measure(constraints.copy(minWidth = current, maxWidth = current))
                layout(current, placeable.height) { placeable.place(0, 0) }
            }.graphicsLayer {
                val p = motion.progress
                if (floating && pull != null) {
                    val reveal = lensReveal(p)
                    val shift = searchFieldTravel(p)
                    val finalTop = 8.dp.toPx() + topInset
                    // A round lens follows the gap. It widens only after the armed pull releases.
                    val center = pull.headerBottom + 30.dp.toPx() * reveal
                    val travel = (center - size.height / 2f - finalTop) * (1f - shift)
                    translationY = if (reduced) (pull.headerBottom + 4.dp.toPx() - finalTop) * (1f - shift) else travel
                    alpha = (reveal * 1.65f).coerceIn(0f, 1f)
                    val lensScale = if (reduced) 1f else reveal * (.84f + .16f * shift)
                    scaleX = pulse.value * lensScale
                    scaleY = scaleX
                }
            }
            DefaultInput(query, { viewModel.query(scope, it) },
                if (scope == SearchScope.Music) "Search music" else "Search anything…",
                field.height(DefaultDesign.inputHeight).clip(DefaultDesign.controlShape).testTag(if (enabled) "search_input" else "search_pull_icon"),
                enabled = enabled, framed = false,
                leadingContent = {
                    DesignIcon(MaterialSymbols.Search, null, Modifier.fillMaxSize().graphicsLayer {
                        val collapsed = 1f - expansion()
                        val sign = if (direction == androidx.compose.ui.unit.LayoutDirection.Ltr) 1f else -1f
                        translationX = sign * 3.dp.toPx() * collapsed
                        scaleX = 1f + .24f * collapsed
                        scaleY = scaleX
                    }, tint = DefaultDesign.colors.secondary)
                },
                trailing = if (enabled && query.isNotEmpty()) ({
                    DefaultIconControl(MaterialSymbols.Close, "Clear search", { viewModel.query(scope, "") },
                        Modifier.graphicsLayer { alpha = ((expansion() - .68f) / .32f).coerceIn(0f, 1f) }, quiet = true)
                }) else null,
                surface = composerControlSurface(), shape = DefaultDesign.controlShape,
                textOpacity = { ((expansion() - .62f) / .38f).coerceIn(0f, 1f) })
        }
    }
}
