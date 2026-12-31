package com.vector.messenger.feature

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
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
    chatId: Long, onInsert: (String, Long) -> Unit,
    mirrored: Boolean = false, canErase: Boolean = false, onErase: () -> Unit = {}, onBounds: (Rect) -> Unit = {}) {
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
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
                    val readyForTap = open && ime <= navigation
                    @Composable fun EraseKey() {
                        ComposerControl(EmojiBackspace, "Backspace", onErase, readyForTap && canErase,
                            composerButton = true, customColor = settings.composer.buttons, modifier = Modifier.size(48.dp))
                    }
                    if (mirrored) EraseKey()
                    ComposerControl(VectorIcons.Emoji, "Stickers", { onTab(1) }, readyForTap,
                        label = "Stickers", composerButton = true, customColor = settings.composer.buttons,
                        modifier = Modifier.weight(1f).height(48.dp))
                    ComposerControl(VectorIcons.VideoCamera, "GIFs", { onTab(2) }, readyForTap,
                        label = "GIFs", composerButton = true, customColor = settings.composer.buttons,
                        modifier = Modifier.weight(1f).height(48.dp))
                    if (!mirrored) EraseKey()
                }
            }
            }
        }
    }
}

private val EmojiBackspace by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder(
        name = "EmojiBackspace", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f, autoMirror = true
    ).apply {
        addPath(pathData = androidx.compose.ui.graphics.vector.PathParser().parsePathString(
            "M9 4 H20 Q22 4 22 6 V18 Q22 20 20 20 H9 Q8 20 7 19 L2 12 L7 5 Q8 4 9 4 Z M11 9 L17 15 M17 9 L11 15"
        ).toNodes(), stroke = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black),
            strokeLineWidth = 1.8f)
    }.build()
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
