package com.vector.messenger.feature

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.feature.audio.VoiceMicrophone
import com.vector.messenger.feature.audio.VoiceRecordingPanel
import com.vector.messenger.navigation.gesture.excludeModuleGestures

/** One editor stays at the same composition position through every composer state. */
@Composable
fun AdaptiveMessageInput(
    chatId: Long, replyTo: Long?, value: TextFieldValue, onValueChange: (TextFieldValue) -> Unit,
    live: Boolean, enabled: Boolean, busy: Boolean, recording: Boolean, editing: Boolean,
    contextTitle: String?, contextText: String, onCancelContext: () -> Unit,
    attachmentName: String?, onRemoveAttachment: () -> Unit, error: String?,
    onAttach: () -> Unit, onSubmit: () -> Unit,
    attachmentsEnabled: Boolean = enabled,
    session: Long = 0,
    dismissPicker: Int = 0,
    onSendExpression: (com.vector.core.media.ExpressionMessage) -> Unit = {},
    active: Boolean = true,
    onCoreHeight: (Int) -> Unit = {},
    onBackdropHeight: (Int) -> Unit = {},
    attachmentContent: (@Composable () -> Unit)? = null,
    textOnly: Boolean = false,
    allowFiles: Boolean = !textOnly,
) {
    val video = if (textOnly) null else com.vector.messenger.feature.video.LocalVideoNotes.current
    val videoMode by (video?.videoMode ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsStateWithLifecycle()
    val settings = LocalAppearance.current
    val colors = DefaultDesign.colors
    val sendScope = rememberCoroutineScope()
    val showSend = editing || value.text.isNotEmpty() || attachmentName != null
    val showMic = !textOnly && (!showSend || recording)
    var emojiOpen by rememberSaveable(chatId, session) { mutableStateOf(false) }
    var libraryOpen by rememberSaveable(chatId, session) { mutableStateOf(false) }
    var returnToEmoji by rememberSaveable(chatId, session) { mutableStateOf(false) }
    var returnToKeyboard by remember(chatId, session) { mutableStateOf(false) }
    var emojiFromIme by remember(chatId, session) { mutableStateOf(false) }
    var keyboardHandoff by remember(chatId, session) { mutableStateOf(false) }
    var compactBounds by remember(chatId, session) { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var libraryOrigin by remember(chatId, session) { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val pickerPreferences = if (textOnly) null else androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("telegram_media_library", android.content.Context.MODE_PRIVATE)
    var emojiTab by rememberSaveable(session) { mutableIntStateOf(pickerPreferences?.getInt("tab", 1)?.coerceIn(0, 2) ?: 1) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val focus = remember { FocusRequester() }
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > WindowInsets.navigationBars.getBottom(density)
    var editingRequested by remember(chatId, session) { mutableStateOf(false) }
    var keyboardRequest by remember(chatId, session) { mutableIntStateOf(0) }
    var wasImeVisible by remember(chatId, session) { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        if (wasImeVisible && !imeVisible && settings.composer.style == ComposerStyle.Message) { editingRequested = false; focusManager.clearFocus(force = true) }
        wasImeVisible = imeVisible
    }
    LaunchedEffect(keyboardRequest) {
        if (keyboardRequest > 0 && active && !recording) {
            // Focus the persistent editor; its empty draft does not reserve a visible row.
            withFrameNanos { }; focus.requestFocus(); keyboard?.show()
        }
    }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val latestValue by rememberUpdatedState(value)
    val updateValue by rememberUpdatedState(onValueChange)
    val emojiMedia = rememberCustomEmoji(value.customEmoji())
    var editorLayout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val mediaVm = com.vector.messenger.feature.media.LocalMediaViewModel.current
    fun dismissAll() { emojiOpen = false; libraryOpen = false; keyboardHandoff = false }
    LaunchedEffect(active) {if(!active){dismissAll();returnToEmoji=false;returnToKeyboard=false;keyboard?.hide();focusManager.clearFocus(force=true)}}
    fun openEmoji() {
        emojiFromIme = imeVisible
        keyboardHandoff = false; libraryOpen = false; emojiOpen = true
        keyboard?.hide()
    }
    fun openKeyboard() {
        val fromLibrary = libraryOpen
        keyboardHandoff = emojiOpen || (fromLibrary && returnToEmoji)
        emojiOpen = false; libraryOpen = false
        if (settings.composer.style == ComposerStyle.Message) editingRequested = true
        if (fromLibrary) sendScope.launch {
            delay(260) // Let the floating window relinquish focus.
            if (active && !emojiOpen && !libraryOpen) keyboardRequest++
        } else keyboardRequest++
    }
    fun openLibrary(tab: Int) {
        libraryOrigin = if (emojiOpen) compactBounds else null
        returnToEmoji = emojiOpen
        returnToKeyboard = imeVisible && !emojiOpen
        keyboardHandoff = false; emojiOpen = false
        emojiTab = tab; pickerPreferences?.edit()?.putInt("tab", tab)?.apply()
        keyboard?.hide(); libraryOpen = true
    }
    fun closeLibrary() {
        if (returnToEmoji) openEmoji() else if (returnToKeyboard) openKeyboard()
        libraryOpen = false
    }
    LaunchedEffect(dismissPicker) { dismissAll() }
    LaunchedEffect(recording) { if (recording) dismissAll() }
    BackHandler(emojiOpen && !libraryOpen) { emojiOpen = false; keyboardHandoff = false; keyboard?.hide() }
    val actionAlpha = animateFloatAsState(if (showMic) 0f else 1f,
        VectorMotionSpec.transition(settings), label = "Composer action")
    if (!textOnly) ConversationMediaLibrary(libraryOpen, chatId, emojiTab, {
        emojiTab = it; pickerPreferences?.edit()?.putInt("tab", it)?.apply()
    }, ::closeLibrary, onInsert = { emoji, id ->
        if (enabled && !recording && !busy) updateValue(insertEmoji(latestValue, emoji, id))
    }, onSend = onSendExpression, canSend = live && enabled && !busy && !recording && !editing, onEmoji = ::openEmoji, originBounds = libraryOrigin)
    val hand = rememberComposerHand(chatId)
    TickOnChange(hand.mirrored, hand)
    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
    val recordingNow = rememberUpdatedState(recording)
    val returnProgress = animateFloatAsState(if (recording) 0f else 1f,
        if (recording) androidx.compose.animation.core.snap() else VectorMotionSpec.settle(settings),
        label = "Composer return")
    val returnStrength = VectorMotionSpec.strength(settings)
    // The dock reserves space below the controls even when the parent is a Box.
    Column(Modifier.fillMaxWidth()) {
    CompositionLocalProvider(LocalComposerHand provides hand) {
    Column(Modifier.fillMaxWidth().onSizeChanged { onBackdropHeight(it.height) }.excludeModuleGestures().padding(horizontal = if (settings.composer.style == ComposerStyle.Message) MessageBubbleMetrics.conversationMargin else 8.dp, vertical = 6.dp)) {
        // Never put recording UI in an animated/disposable branch of the text editor.
        if (!textOnly) {
            VoiceRecordingPanel(chatId)
            com.vector.messenger.feature.video.VideoNoteRecorderPanel(chatId)
        }
        AnimatedContent(contextTitle?.let { it to contextText }, transitionSpec = {
            (androidx.compose.animation.fadeIn(ChatMotion.fade(settings)) togetherWith androidx.compose.animation.fadeOut(ChatMotion.fade(settings)))
                .using(SizeTransform { _, _ -> ChatMotion.geometry(settings) })
        }, label = "Composer context") { context ->
            if (context != null) InputContext(context.first, context.second, onCancelContext, !busy)
        }
        AnimatedVisibility(attachmentName != null && !editing,
            enter = androidx.compose.animation.fadeIn(ChatMotion.fade(settings)) + expandVertically(ChatMotion.geometry(settings), expandFrom = Alignment.Bottom),
            exit = androidx.compose.animation.fadeOut(ChatMotion.fade(settings)) + shrinkVertically(ChatMotion.geometry(settings), shrinkTowards = Alignment.Bottom)) {
            if (attachmentContent != null) attachmentContent()
            else InputContext("Local attachment", attachmentName.orEmpty(), onRemoveAttachment, !busy)
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val textStyle = composerTextStyle()
            val measurer = rememberTextMeasurer(cacheSize = 4)
            // Decide against the compact width even while expanded to avoid wrapping feedback.
            val compactWidth = with(density) { composerEditorWidth(maxWidth.roundToPx(), settings.composer.buttonSize) }
            val expandedWidth = with(density) { (if (settings.composer.style == ComposerStyle.Message) minOf(maxWidth, MessageBubbleMetrics.maxWidth) - MessageBubbleMetrics.horizontalPadding * 2 else maxWidth - 24.dp).roundToPx().coerceAtLeast(1) }
            val compactText = remember(value.text, compactWidth, textStyle, measurer) {
                measurer.measure(AnnotatedString(value.text), textStyle,
                    constraints = Constraints(maxWidth = compactWidth), maxLines = 3)
            }
            val expandedText = remember(value.text, expandedWidth, textStyle, measurer) {
                measurer.measure(AnnotatedString(value.text), textStyle,
                    constraints = Constraints(maxWidth = expandedWidth), maxLines = 6)
            }
            val needsExpansion = settings.composer.style == ComposerStyle.Message || maxWidth < 260.dp || compactText.lineCount >= 3
            var expanded by remember(chatId) { mutableStateOf(needsExpansion) }
            LaunchedEffect(needsExpansion, chatId) {
                if (!needsExpansion) delay(250)
                expanded = needsExpansion
            }
            val morph = animateFloatAsState(if (expanded || settings.composer.style == ComposerStyle.Message) 1f else 0f,
                ChatMotion.geometry(settings), label = "Composer morph")
            val draftShape = settings.composer.radius?.let { RoundedCornerShape(it.dp) } ?: DefaultDesign.messageShape(MessageGroupPosition.SINGLE, true)
            val messageStyle = settings.composer.style == ComposerStyle.Message
            val editorVisible = !messageStyle || value.text.isNotEmpty() ||
                (textOnly && (editingRequested || imeVisible))
            val dismissKey = imeVisible || emojiOpen || keyboardHandoff
            val draftFill by animateColorAsState(if (value.text.isEmpty()) androidx.compose.ui.graphics.Color.Transparent else settings.composer.buttons?.let { androidx.compose.ui.graphics.Color(it) } ?: composerControlSurface(),
                VectorMotionSpec.feedback(settings), label = "Draft reveal")
            val frameMidpoint = with(density) { maxWidth.toPx() } / 2f
            ComposerFrame(
                compactHeight = maxOf(with(density) { 52.dp.roundToPx() }, compactText.getLineBottom(minOf(compactText.lineCount, 2) - 1).roundToInt() + with(density) { 24.dp.roundToPx() }),
                expandedTextHeight = expandedText.size.height, progress = { morph.value },
                draftWidth = if (value.text.isEmpty()) with(density) { 48.dp.roundToPx() } else expandedText.size.width + with(density) { (MessageBubbleMetrics.horizontalPadding * 2).roundToPx() },
                messageEditorVisible = editorVisible, handPull = hand.pull,
                mirrored = hand.mirrored, onGeometry = { rects ->
                    hand.bounds = rects
                    rects[ComposerPart.Action]?.let { rect ->
                        hand.actionOnLeft = (rect.center.x < frameMidpoint) !=
                            (direction == androidx.compose.ui.unit.LayoutDirection.Rtl)
                    }
                },
                modifier = Modifier.fillMaxWidth().onSizeChanged { onCoreHeight(it.height) }
                    .handSwipe(hand, recordingNow, direction)
                    .then(if (recording) Modifier.clearAndSetSemantics {} else Modifier)
                    .graphicsLayer {
                        val remaining = 1f - returnProgress.value
                        alpha = returnProgress.value
                        translationY = 12.dp.toPx() * remaining * returnStrength
                        scaleX = 1f - .075f * remaining * returnStrength
                        scaleY = scaleX
                    }
                    .clipToBounds().layout { child, constraints ->
                        val editor = child.measure(constraints)
                        val height = if (recording) 0 else editor.height
                        layout(editor.width, height) { editor.place(0, height - editor.height) }
                    }, content = {
                // The editor and actions retain their composition identities throughout the morph.
                BasicTextField(value, { onValueChange(reconcileEmojiEdit(value, it)) },
                    modifier = Modifier.then(if (messageStyle) Modifier.clip(draftShape)
                        .background(draftFill)
                        .padding(horizontal = if (value.text.isEmpty()) 0.dp else MessageBubbleMetrics.horizontalPadding) else Modifier)
                        .focusProperties { canFocus = active && (editorVisible || editingRequested || imeVisible) }
                        .testTag("message_composer").focusRequester(focus).pointerInput(chatId) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (emojiOpen) { keyboardHandoff = true; emojiOpen = false; keyboard?.show() }
                        }
                    }.semantics { contentDescription = if (editing) "Edit message" else "Message" },
                    textStyle = textStyle, cursorBrush = SolidColor(colors.accent), singleLine = false, minLines = 1, maxLines = 6,
                    onTextLayout = { editorLayout = it },
                    visualTransformation = customEmojiTransformation(value, if (mediaVm != null) emojiMedia.keys else emptySet()),
                    readOnly = !enabled || recording || (editing && busy),
                    decorationBox = { editor ->
                        Box(Modifier.fillMaxWidth().padding(vertical = if (messageStyle) MessageBubbleMetrics.verticalPadding else 12.dp).clipToBounds(), contentAlignment = Alignment.CenterStart) {
                            if (value.text.isEmpty() && !messageStyle) Text(if (contextTitle != null && !editing) "Write a reply…" else "Write a message…",
                                color = accentForSurface(settings.composer.placeholder?.let { androidx.compose.ui.graphics.Color(it) } ?: colors.secondary, composerInputBackground().copy(alpha = 1f)), style = textStyle, maxLines = 1, overflow = TextOverflow.Clip)
                            editor()
                            CustomEmojiEditorOverlays(value, editorLayout, emojiMedia)
                        }
                    })
                if (!allowFiles) Spacer(Modifier.size(0.dp)) else ComposerControl(VectorIcons.Plus, "Attach file", { dismissAll(); onAttach() },
                    composerButton = true, enabled = attachmentsEnabled && !editing && !busy && !recording, customColor = settings.composer.attachmentColor ?: settings.composer.buttons, inset = { ComposerInset * (1f - morph.value) })
                if (textOnly) Spacer(Modifier.size(0.dp)) else ComposerControl(if (emojiOpen) VectorIcons.Keyboard else VectorIcons.Emoji,
                    if (emojiOpen) "Show keyboard" else "Choose emoji, stickers or GIFs", {
                        if (emojiOpen) openKeyboard() else openEmoji()
                    }, composerButton = true, enabled = enabled && !busy && !recording, customColor = settings.composer.emojiColor ?: settings.composer.buttons, animateIcon = true, inset = { ComposerInset * (1f - morph.value) }, onLongClick = {
                        if (settings.haptics) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        openLibrary(1)
                    })
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    // Do not dispose recording jobs when the send action takes over.
                    Box(Modifier.size(if (showMic) 48.dp else 0.dp).graphicsLayer { alpha = 1f - actionAlpha.value }
                        .then(if (!showMic) Modifier.clearAndSetSemantics {} else Modifier)) {
                        if (textOnly) Unit
                        else if (live && videoMode) com.vector.messenger.feature.video.VideoNoteButton(chatId, replyTo, enabled && showMic && !busy, composerStyle = true)
                        else if (live) VoiceMicrophone(chatId, replyTo, enabled && showMic && !busy,
                            onTap = { if (!recording) video?.mode(true) }, composerStyle = true)
                        else ComposerControl(VectorIcons.Microphone, "Voice messages require Telegram", {}, enabled = false, composerButton = true, inset = { ComposerInset })
                    }
                    if (!showMic) Box(Modifier.fillMaxSize().graphicsLayer {
                        alpha = actionAlpha.value
                        val remaining = (1f - actionAlpha.value) * VectorMotionSpec.strength(settings)
                        scaleX = 1f - .18f * remaining
                        scaleY = scaleX
                        rotationZ = -12f * remaining
                    }) {
                        ComposerControl(if (editing) VectorIcons.Check else VectorIcons.Send,
                            if (editing) "Save message edit" else if (live) "Send message" else "Send demo message", {
                                onSubmit()
                            },
                            enabled = enabled && !busy && !recording && (value.text.isNotBlank() || (!editing && attachmentName != null)), composerButton = true, emphasized = true, customColor = settings.composer.send, inset = { ComposerInset })
                    }
                }
                // Keep one stable slot across keyboard, emoji and hardware-keyboard handoffs.
                Box(if (messageStyle) Modifier else Modifier.clearAndSetSemantics {}) {
                    if (messageStyle) ComposerControl(
                        if (dismissKey) MaterialSymbols.KeyboardArrowDown else VectorIcons.Keyboard,
                        if (dismissKey) "Hide keyboard" else "Show keyboard",
                        {
                            if (dismissKey) {
                                dismissAll()
                                editingRequested = false
                                keyboard?.hide()
                                focusManager.clearFocus(force = true)
                            } else openKeyboard()
                        },
                        composerButton = true, animateIcon = true, enabled = enabled && !recording,
                        customColor = settings.composer.keyboardColor ?: settings.composer.buttons, inset = { 0.dp })
                }
            })
        }
    }
    }
    // This is the second child of the owning Column, below the persistent editor.
    if (!textOnly) ComposerEmojiDock(emojiOpen, emojiFromIme, keyboardHandoff, libraryOpen && returnToEmoji, { keyboardHandoff = false },
        onTab = { if (it == 0) openEmoji() else openLibrary(it) }, chatId = chatId,
        onInsert = { emoji, id -> if (enabled && !recording && !busy) updateValue(insertEmoji(latestValue, emoji, id)) },
        onBounds = { compactBounds = it })
    }
}

@Composable
private fun InputContext(title: String, preview: String, onCancel: () -> Unit, enabled: Boolean) {
    val colors = DefaultDesign.colors
    Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = colors.accent, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (preview.isNotEmpty()) Text(preview, color = colors.secondary, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DefaultIconControl(MaterialSymbols.Close, "Cancel $title", onCancel, enabled = enabled, quiet = true)
    }
}

/** Only message inputs opt in to the larger matte surface. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun ComposerControl(
    icon: ImageVector, description: String, onClick: () -> Unit, enabled: Boolean,
    emphasized: Boolean = false, inset: () -> androidx.compose.ui.unit.Dp = { 6.dp },
    onLongClick: (() -> Unit)? = null, customColor: Long? = null, animateIcon: Boolean = false,
    label: String? = null, modifier: Modifier = Modifier, selectedSurface: Boolean = false, stackedLabel: Boolean = false,
    shape: androidx.compose.ui.graphics.Shape = composerControlShape(),
    composerButton: Boolean = false,
) {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val matte = if (composerButton && customColor == null && !emphasized && !selectedSurface) matteComposerBrush() else null
    val tick = if (composerButton) rememberLightTick() else null
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(if (composerButton) .945f else .96f, settings) else 1f,
        VectorMotionSpec.press(pressed, settings), label = "Composer press")
    val fill = animateColorAsState(when {
        emphasized && enabled -> customColor?.let { androidx.compose.ui.graphics.Color(it) } ?: if (pressed) colors.pressedAccent else colors.accent
        selectedSurface -> colors.accent.copy(alpha = if (pressed) .27f else .18f)
        matte != null -> colors.text.copy(alpha = if (pressed) .065f else 0f)
        composerButton && customColor != null -> androidx.compose.ui.graphics.Color(customColor)
        pressed -> colors.text.copy(alpha = .14f)
        else -> customColor?.let { androidx.compose.ui.graphics.Color(it) } ?: composerControlSurface()
    }, VectorMotionSpec.feedback(settings), label = "Composer surface")
    Box(modifier.fillMaxSize().combinedClickable(interactionSource = interaction, indication = null,
        enabled = enabled, role = Role.Button, onClick = { tick?.invoke(); onClick() }, onLongClick = onLongClick, hapticFeedbackEnabled = false), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().padding(horizontal = inset(), vertical = if (composerButton) ComposerInset else 6.dp)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(shape).then(if (matte != null) Modifier.background(matte) else Modifier).background(fill.value), contentAlignment = Alignment.Center) {
            val iconSize = if (composerButton) composerRecordingIconSize() else when (settings.composer.buttonSize) { 0 -> DefaultDesign.secondaryIcon; 2 -> DefaultDesign.iconSize; else -> 20.dp }
            val tint = when {
                !enabled -> colors.secondary.copy(alpha = .5f)
                emphasized -> if (customColor == null) colors.onAccent else accentForSurface(colors.onAccent, fill.value)
                else -> if (customColor == null) colors.text else accentForSurface(colors.text, fill.value)
            }
            if (label != null && stackedLabel) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    DesignIcon(icon, null, Modifier.size(iconSize), tint = tint)
                    Text(label, color = tint, style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (label != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesignIcon(icon, null, Modifier.size(iconSize), tint = tint)
                    Text(label, color = tint, style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (animateIcon) Crossfade(icon, Modifier.size(iconSize).semantics { contentDescription = description },
                animationSpec = ChatMotion.fade(settings), label = "Composer icon") { current ->
                DesignIcon(current, null, Modifier.fillMaxSize(), tint = tint)
            } else DesignIcon(icon, description, Modifier.size(iconSize), tint = tint)
        }
    }
}

@Composable internal fun composerControlShape() =
    LocalAppearance.current.composer.radius?.let { RoundedCornerShape(it.dp) } ?: RoundedCornerShape(50)

@Composable internal fun composerControlSurface() =
    if (DefaultDesign.colors.isWhite) DefaultDesign.colors.incoming.copy(alpha = .82f)
    else DefaultDesign.colors.text.copy(alpha = if (LocalAppearance.current.amoledBlack) .09f else .065f)
