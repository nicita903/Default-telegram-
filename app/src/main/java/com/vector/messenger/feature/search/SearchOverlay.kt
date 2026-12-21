package com.vector.messenger.feature.search

import com.vector.messenger.signal.*
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
    newSignalChat: Boolean = false,
    onMessage: (com.vector.core.Chat, Long) -> Unit = { chat, _ -> onOpen(chat.id) },
) {
    val chats = rememberLazyListState()
    var creationForm by remember { mutableStateOf<ContactFormOrigin?>(null) }
    var formVisible by remember { mutableStateOf(false) }
    if (!open && (!spatial.searchActivated || !spatial.visible && !spatial.moving)) return

    val appearance = LocalAppearance.current
    val strength = VectorMotionSpec.strength(appearance)
    val density = LocalDensity.current
    val keyboard = WindowInsets.ime.getBottom(density) > WindowInsets.navigationBars.getBottom(density)
    val query by viewModel.chatQuery.collectAsStateWithLifecycle()
    val compact = keyboard || query.isNotBlank()
    val haptic = LocalHapticFeedback.current
    val status by viewModel.status.collectAsStateWithLifecycle()
    var category by rememberSaveable(status.session, scope, newSignalChat) {
        mutableStateOf(if (scope == SearchScope.Music) GlobalCategory.Music else GlobalCategory.All)
    }
    val canCreate = status.live && viewModel.telegramContacts?.available == true
    LaunchedEffect(open, scope, status.session) {
        if (!open) formVisible = false
    }
    fun feedback() {
        if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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

            val entries = signalListings()
            var provider by rememberSaveable(entries != null, scope, newSignalChat) {
                mutableStateOf(if (newSignalChat && entries != null) AccountFilter.Signal else AccountFilter.All)
            }
            ContactCreationActions(!compact && canCreate && provider != AccountFilter.Signal, inputEnabled, spatial, pull?.sharedIcon == true) { origin ->
                feedback()
                creationForm = origin
                formVisible = true
            }
            Column(Modifier.weight(1f).fillMaxWidth().clipToBounds()
                .menuItemReveal(spatial, strength, 100, 260, horizontal = 0, vertical = 12).testTag("search_workspace")) {
                if (entries != null && scope == SearchScope.Chats) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        AccountFilter.entries.forEach { option ->
                            androidx.compose.material3.TextButton(onClick = {
                                feedback()
                                provider = option
                                category = GlobalCategory.All
                            }) {
                                androidx.compose.material3.Text(option.name, color = if (provider == option) DefaultDesign.colors.accent else DefaultDesign.colors.secondary)
                            }
                        }
                    }
                }
                if (provider != AccountFilter.Signal) GlobalCategories(category) { category = it }
                // Keep the layer stable across keystrokes, even when the network is slow.
                val reveal = remember { Animatable(1f) }
                val resultsMode = category.takeIf { query.isNotBlank() }
                var previousMode by remember { mutableStateOf(resultsMode) }
                LaunchedEffect(resultsMode, strength) {
                    if (previousMode != resultsMode && strength > 0f) {
                        previousMode = resultsMode
                        reveal.snapTo(0f)
                        reveal.animateTo(1f, tween(VectorMotionSpec.duration(220, appearance), easing = TravelEase))
                    } else {
                        previousMode = resultsMode
                        reveal.snapTo(1f)
                    }
                }
                Box(Modifier.fillMaxSize().graphicsLayer {
                    alpha = .55f + .45f * reveal.value
                    translationY = 9.dp.toPx() * strength * (1f - reveal.value)
                }) {
                    key(provider) {
                        SearchWorkspace(viewModel, query.trim(), category, chats, open && inputEnabled,
                            onOpen, onMusic, { onCreated(it, null) }, onMessage, provider, entries.orEmpty(), ::dismiss)
                    }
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

            if (!keyboard) Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 28.dp)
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
    val query by viewModel.chatQuery.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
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
            DefaultInput(query, { viewModel.query(SearchScope.Chats, it) },
                "Search everything",
                field.height(DefaultDesign.inputHeight).clip(DefaultDesign.controlShape).testTag(if (enabled) "search_input" else "search_pull_icon"),
                enabled = enabled, framed = false,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    viewModel.rememberQuery(query)
                    keyboard?.hide()
                    focus.clearFocus()
                }),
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
                    DefaultIconControl(MaterialSymbols.Close, "Clear search", { viewModel.query(SearchScope.Chats, "") },
                        Modifier.graphicsLayer { alpha = ((expansion() - .68f) / .32f).coerceIn(0f, 1f) }, quiet = true)
                }) else null,
                surface = composerControlSurface(), shape = DefaultDesign.controlShape,
                textOpacity = { ((expansion() - .62f) / .38f).coerceIn(0f, 1f) })
        }
    }
}
