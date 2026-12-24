package com.vector.messenger.feature

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

/** One inset owner below the editor; subtracts any IME/navigation space consumed by the parent. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComposerEmojiDock(open: Boolean, replacingKeyboard: Boolean, replacingEmoji: Boolean, behindLibrary: Boolean,
    onKeyboardReady: () -> Unit, onTab: (Int) -> Unit,
    chatId: Long, onInsert: (String, Long) -> Unit, onBounds: (Rect) -> Unit = {}) {
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val settings = LocalAppearance.current
    val savedPicker = rememberSaveableStateHolder()
    val ime = WindowInsets.ime.getBottom(density)
    val destination = WindowInsets.imeAnimationTarget.getBottom(density)
    val navigation = WindowInsets.navigationBars.getBottom(density)
    val source = WindowInsets.imeAnimationSource.getBottom(density)
    var lastIme by rememberSaveable(configuration.orientation, configuration.screenWidthDp, configuration.densityDpi) { mutableIntStateOf(0) }
    val measured = if (destination > navigation) destination else source
    SideEffect {
        if (measured > navigation) lastIme = measured
    }
    val fallback = with(density) { (configuration.screenHeightDp * .4f).coerceIn(220f, 320f).dp.toPx() } + navigation
    val target = when {
        measured > navigation -> measured.toFloat()
        lastIme > navigation -> lastIme.toFloat()
        ime > navigation -> ime.toFloat()
        else -> fallback
    }
    val keepPanel = open || replacingEmoji || behindLibrary
    val height by animateFloatAsState(if (keepPanel) target else 0f,
        ChatMotion.geometry(settings), label = "Emoji dock height")
    val alpha by animateFloatAsState(if (keepPanel && ime <= navigation) 1f else 0f,
        ChatMotion.fade(settings), label = "Emoji dock visibility")
    val ready by rememberUpdatedState(onKeyboardReady)
    LaunchedEffect(replacingEmoji, ime, destination) {
        if (replacingEmoji && destination > navigation && ime >= destination) ready()
    }
    LaunchedEffect(replacingEmoji) {
        // A dismissed/failed keyboard request must not leave an empty permanent dock.
        if (replacingEmoji) { delay(1200); ready() }
    }
    val reserved = if ((open && replacingKeyboard) || replacingEmoji || behindLibrary) target else height
    // Resolve the system keyboard in the layout pass, including intermediate IME frames.
    val inset = WindowInsets.ime.union(WindowInsets(bottom = reserved.roundToInt().coerceAtLeast(0)))
    val visibleHeight = with(density) { (reserved - max(ime, navigation)).coerceAtLeast(0f).toDp() }
    Box(Modifier.fillMaxWidth().windowInsetsBottomHeight(inset).clipToBounds().excludeModuleGestures()
        .onGloballyPositioned { if (open && ime <= navigation && it.size.height > 0) onBounds(it.boundsInWindow()) }
        .testTag("composer_emoji_dock")) {
        if (keepPanel || height > 1f) {
            val panelColor = if (settings.amoledBlack) DefaultDesign.colors.base else DefaultDesign.colors.panel
            Box(Modifier.fillMaxWidth().height(visibleHeight).clipToBounds().background(panelColor)) {
            Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                .height(with(density) { (target - navigation).coerceAtLeast(0f).toDp() })
                .graphicsLayer { this.alpha = if (ime <= navigation) alpha else 0f }
                .then(if (!open || ime > navigation) Modifier.clearAndSetSemantics {} else Modifier)
                .testTag("compact_emoji_panel")) {
                Box(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    savedPicker.SaveableStateProvider("emoji:$chatId") {
                        ConversationEmojiPicker(compact = true) { emoji -> if (open && ime <= navigation) onInsert(emoji, 0) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EmojiLibraryButton("Stickers", Modifier.weight(1f)) { if (open && ime <= navigation) onTab(1) }
                    EmojiLibraryButton("GIFs", Modifier.weight(1f)) { if (open && ime <= navigation) onTab(2) }
                }
            }
            }
        }
    }
}

@Composable private fun EmojiLibraryButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.98f, settings) else 1f, VectorMotionSpec.transition(settings), label = "Media button press")
    val fill by animateColorAsState(if (pressed) colors.raised else colors.raised.copy(alpha = .62f), VectorMotionSpec.transition(settings), label = "Media button tone")
    Box(modifier.heightIn(min = 48.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(RoundedCornerShape(14.dp)).background(fill)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
            if (settings.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }.padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = colors.text)
    }
}

/** Compact search uses a focused dialog so an IME never covers a second visible emoji panel. */
@Composable
internal fun ConversationPickerSearch(query: String, onQuery: (String) -> Unit, label: String, compact: Boolean) {
    var searching by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    if (!compact) DefaultInput(query, onQuery, label, Modifier.fillMaxWidth())
    else DefaultAction(if (query.isBlank()) label else "Search: $query", { searching = true }, compact = true)
    if (searching) DefaultDialog(label, { searching = false; keyboard?.hide() }) {
        DefaultInput(query, onQuery, label, Modifier.fillMaxWidth())
        DefaultAction("Done", { searching = false; keyboard?.hide() })
    }
}
