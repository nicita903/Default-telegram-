package com.vector.messenger.feature

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.FastOutSlowInEasing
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

internal val ComposerPlane by lazy {
    ImageVector.Builder(name = "ComposerPlane", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f, autoMirror = true).apply {
        addPath(pathData = PathParser().parsePathString(
            "M2 10 L20.5 2 Q23 1 22 4 L16 21 Q15 23 13.5 21 L10 15 L17 8 L8.5 13 L2 12 Q0 11 2 10 Z"
        ).toNodes(), fill = SolidColor(Color.Black))
    }.build()
}

internal val AttachmentPin by lazy {
    ImageVector.Builder(name = "AttachmentPin", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f).apply {
        addPath(pathData = PathParser().parsePathString(
            "M12 22 C10 20 4 14 4 9 A8 8 0 1 1 20 9 C20 14 14 20 12 22 Z M12 6 A3 3 0 1 0 12 12 A3 3 0 1 0 12 6 Z"
        ).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 2f)
    }.build()
}

internal class AttachmentKey(val dock: AttachmentDock, val index: Int) {
    val icon get() = when (index) {
        0 -> MaterialSymbols.PhotoLibrary
        1 -> MaterialSymbols.Description
        2 -> AttachmentPin
        3 -> MaterialSymbols.Contacts
        else -> VectorIcons.Send
    }
    val name get() = when (index) {
        0 -> "Gallery"
        1 -> "Files"
        2 -> "Location"
        3 -> "Contact"
        else -> "Send attachments"
    }
}

private class PlaneDeparture(val center: androidx.compose.ui.geometry.Offset, val tint: Color) {
    val progress = Animatable(0f)
}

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
    attachmentDock: AttachmentDock? = null,
    swipeKeyboard: KeyboardSwipe? = null,
    attachmentTray: (@Composable () -> Unit)? = null,
) {
    val video = if (textOnly) null else com.vector.messenger.feature.video.LocalVideoNotes.current
    val videoMode by (video?.videoMode ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsStateWithLifecycle()
    val settings = LocalAppearance.current
    val colors = DefaultDesign.colors
    val sendScope = rememberCoroutineScope()
    val adding = attachmentDock != null
    var afterAdd by rememberSaveable(chatId, session) { mutableStateOf(AddReturn.None) }
    var addWasVisible by rememberSaveable(chatId, session) { mutableStateOf(false) }
    val addProgress by animateFloatAsState(if (adding) 1f else 0f,
        tween(VectorMotionSpec.duration(265, settings), easing = FastOutSlowInEasing), label = "Attachment slots")
    val order = remember(settings.composer.messageOrder) {
        validComposerOrder(settings.composer.messageOrder, ComposerStyle.Message)
    }
    fun attachmentKey(part: ComposerPart): AttachmentKey? = attachmentDock?.let {
        val position = order.indexOf(part)
        AttachmentKey(it, if (position == 3) 4 else position)
    }
    val showSend = adding || editing || value.text.isNotEmpty() || attachmentName != null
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
        if (wasImeVisible && !imeVisible && swipeKeyboard?.tracking != true && settings.composer.style == ComposerStyle.Message) { editingRequested = false; focusManager.clearFocus(force = true) }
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
    // Wait for the attachment tray to leave before reclaiming input focus.
    LaunchedEffect(adding, addProgress == 0f, active, recording, busy, enabled) {
        if (!active || recording) {
            afterAdd = AddReturn.None
            addWasVisible = false
        } else if (adding) {
            addWasVisible = true
        } else if (addWasVisible && addProgress == 0f && !busy && enabled) {
            addWasVisible = false
            val destination = afterAdd
            afterAdd = AddReturn.None
            when (destination) {
                AddReturn.Keyboard -> openKeyboard()
                AddReturn.Emoji -> openEmoji()
                AddReturn.None -> Unit
            }
        }
    }
    val hand = rememberComposerHand(chatId)
    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
    val voice = com.vector.messenger.feature.audio.LocalVoiceViewModel.current
    val recordContext = androidx.compose.ui.platform.LocalContext.current
    var pendingVideoMode by remember(chatId, session) { mutableStateOf<Boolean?>(null) }
    val canRecord = live && showMic && (if (videoMode) video != null else voice != null)
    val canAdd = allowFiles && attachmentsEnabled && !editing
    fun openAttachments() {
        afterAdd = panelBeforeAdd(emojiOpen, imeVisible, keyboardHandoff)
        dismissAll()
        focusManager.clearFocus(force = true)
        onAttach()
    }
    val readyToRecord = active && enabled && canRecord && !busy && !recording && !adding &&
        !emojiOpen && !libraryOpen && !imeVisible && !keyboardHandoff
    fun startLockedCapture() {
        if (!readyToRecord) return
        if (videoMode) video?.start(chatId, replyTo, locked = true)
        else voice?.start(chatId, replyTo, locked = true)
    }
    val permissions = if (videoMode) arrayOf(android.Manifest.permission.CAMERA, android.Manifest.permission.RECORD_AUDIO)
        else arrayOf(android.Manifest.permission.RECORD_AUDIO)
    fun captureAllowed() = permissions.all {
        androidx.core.content.ContextCompat.checkSelfPermission(recordContext, it) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    // Register for the permission result only after an explicit recording gesture.
    if (pendingVideoMode != null) {
        val requestCapture = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
        ) { grants ->
            val requested = pendingVideoMode
            pendingVideoMode = null
            if (requested == videoMode && permissions.all { grants[it] == true } && captureAllowed()) startLockedCapture()
        }
        LaunchedEffect(readyToRecord, videoMode, pendingVideoMode) {
            if (readyToRecord && pendingVideoMode == videoMode) requestCapture.launch(permissions)
            else pendingVideoMode = null
        }
    }
    fun recordHandsFree() {
        if (!readyToRecord || pendingVideoMode != null) return
        if (captureAllowed()) startLockedCapture() else pendingVideoMode = videoMode
    }
    val controllingIme = swipeKeyboard?.tracking == true && swipeKeyboard.interactive
    if (swipeKeyboard != null) {
        val view = androidx.compose.ui.platform.LocalView.current
        val tracking = swipeKeyboard.tracking
        val available = active && enabled && !busy && !recording && pendingVideoMode == null && !adding && addProgress == 0f &&
            (!imeVisible || tracking) && !keyboardHandoff && !libraryOpen && !emojiOpen
        val latestOpen by rememberUpdatedState<() -> Unit> { openKeyboard() }
        DisposableEffect(swipeKeyboard) {
            swipeKeyboard.open = { latestOpen() }
            swipeKeyboard.cancelFocus = {
                keyboard?.hide()
                focusManager.clearFocus(force = true)
                editingRequested = false
            }
            onDispose { swipeKeyboard.dispose() }
        }
        SideEffect {
            swipeKeyboard.available = available
            swipeKeyboard.order = if (settings.composer.style == ComposerStyle.Message && !textOnly)
                order else emptyList()
            swipeKeyboard.reversed = hand.mirrored != (direction == androidx.compose.ui.unit.LayoutDirection.Rtl)
            swipeKeyboard.canAttach = canAdd
            swipeKeyboard.canRecord = canRecord
            swipeKeyboard.openPanel = { part ->
                if (available) when (part) {
                    ComposerPart.Attachment -> if (canAdd) openAttachments()
                    ComposerPart.Emoji -> openEmoji()
                    ComposerPart.Action -> recordHandsFree()
                    else -> Unit
                }
                Unit
            }
        }
        LaunchedEffect(swipeKeyboard, controllingIme) {
            if (controllingIme) {
                editingRequested = true
                withFrameNanos { }
                if (swipeKeyboard.tracking && view.hasWindowFocus()) {
                    focus.requestFocus()
                    swipeKeyboard.acquire(view)
                }
            }
        }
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
    var departure by remember(chatId, session) { mutableStateOf<PlaneDeparture?>(null) }
    val flightDuration = VectorMotionSpec.duration(210, settings)
    LaunchedEffect(departure) {
        val flight = departure ?: return@LaunchedEffect
        flight.progress.animateTo(1f, tween(flightDuration, easing = LinearEasing))
        if (departure === flight) departure = null
    }
    val planeTint = composerSendTint()
    val cameraTurn = animateFloatAsState(if (videoMode) 1f else 0f,
        VectorMotionSpec.transition(settings), label = "Mic camera turn")
    val recorderScale = animateFloatAsState(
        if (showMic) 1f else 1f - .18f * VectorMotionSpec.strength(settings),
        if (showMic) VectorMotionSpec.settle(settings) else VectorMotionSpec.transition(settings),
        label = "Recorder return")
    val actionAlpha = animateFloatAsState(if (showMic) 0f else 1f,
        VectorMotionSpec.transition(settings), label = "Composer action")
    if (!textOnly) ConversationMediaLibrary(libraryOpen, chatId, emojiTab, {
        emojiTab = it; pickerPreferences?.edit()?.putInt("tab", it)?.apply()
    }, ::closeLibrary, onInsert = { emoji, id ->
        if (enabled && !recording && !busy) updateValue(insertEmoji(latestValue, emoji, id))
    }, onSend = onSendExpression, canSend = live && enabled && !busy && !recording && !editing, onEmoji = ::openEmoji, originBounds = libraryOrigin)
    TickOnChange(hand.mirrored, hand)
    val recordingNow = rememberUpdatedState(recording || adding || addProgress > 0f)
    val returnProgress = animateFloatAsState(if (recording) 0f else 1f,
        if (recording) tween(VectorMotionSpec.duration(125, settings), easing = FastOutSlowInEasing) else VectorMotionSpec.settle(settings),
        label = "Composer return")
    val returnStrength = VectorMotionSpec.strength(settings)
    val panelVisible = imeVisible || emojiOpen || keyboardHandoff || (libraryOpen && returnToEmoji)
    val panelProgress by animateFloatAsState(if (panelVisible) 1f else 0f,
        androidx.compose.animation.core.tween(VectorMotionSpec.duration(235, settings),
            easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "Compact composer")
    // The dock reserves space below the controls even when the parent is a Box.
    Column(Modifier.fillMaxWidth()) {
    CompositionLocalProvider(LocalComposerHand provides hand, LocalPanelProgress provides panelProgress) {
    // Reserve the IME / emoji dock first, including intermediate frames of the keyboard animation.
    val chrome = if (adding || addProgress > 0f) Modifier.weight(1f, fill = false) else Modifier
    Column(chrome.fillMaxWidth().onSizeChanged { onBackdropHeight(it.height) }.excludeModuleGestures()
        .padding(horizontal = if (settings.composer.style == ComposerStyle.Message) MessageBubbleMetrics.conversationMargin else 8.dp, vertical = 6.dp)) {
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
        AnimatedVisibility(attachmentName != null && !editing && !adding,
            enter = androidx.compose.animation.fadeIn(ChatMotion.fade(settings)) + expandVertically(ChatMotion.geometry(settings), expandFrom = Alignment.Bottom),
            exit = androidx.compose.animation.fadeOut(ChatMotion.fade(settings)) + shrinkVertically(ChatMotion.geometry(settings), shrinkTowards = Alignment.Bottom)) {
            if (attachmentContent != null) attachmentContent()
            else InputContext("Local attachment", attachmentName.orEmpty(), onRemoveAttachment, !busy)
        }
        if (!adding) error?.let { Text(it, color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) }
        if (attachmentTray != null) AnimatedVisibility(
            visible = adding, modifier = Modifier.weight(1f, fill = false),
            enter = expandVertically(tween(VectorMotionSpec.duration(265, settings), easing = FastOutSlowInEasing),
                expandFrom = Alignment.Bottom) + fadeIn(tween(VectorMotionSpec.duration(180, settings))),
            exit = shrinkVertically(tween(VectorMotionSpec.duration(245, settings), easing = FastOutSlowInEasing),
                shrinkTowards = Alignment.Bottom) + fadeOut(tween(VectorMotionSpec.duration(150, settings)))
        ) { attachmentTray() }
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
            val needsExpansion = settings.composer.style == ComposerStyle.Message || (!textOnly && panelVisible) || maxWidth < 260.dp || compactText.lineCount >= 3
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
            val draftFill by animateColorAsState(if (value.text.isEmpty()) androidx.compose.ui.graphics.Color.Transparent else settings.composer.buttons?.let { androidx.compose.ui.graphics.Color(it) } ?: composerControlSurface(),
                VectorMotionSpec.feedback(settings), label = "Draft reveal")
            val frameMidpoint = with(density) { maxWidth.toPx() } / 2f
            ComposerFrame(
                swipe = swipeKeyboard,
                compactHeight = maxOf(with(density) { 52.dp.roundToPx() }, compactText.getLineBottom(minOf(compactText.lineCount, 2) - 1).roundToInt() + with(density) { 24.dp.roundToPx() }),
                expandedTextHeight = expandedText.size.height, progress = { morph.value },
                draftWidth = if (value.text.isEmpty()) with(density) { 48.dp.roundToPx() } else expandedText.size.width + with(density) { (MessageBubbleMetrics.horizontalPadding * 2).roundToPx() },
                messageEditorVisible = editorVisible, handPull = hand.pull, keyboardFold = panelProgress,
                attachmentProgress = addProgress,
                fifth = if (adding || addProgress > 0f) ({
                    Box(Modifier.fillMaxSize().clipToBounds().graphicsLayer { alpha = addProgress }) {
                        ComposerControl(MaterialSymbols.Contacts, "Contact", {}, enabled = false,
                            composerButton = true, customColor = settings.composer.buttons,
                            attachmentKey = attachmentDock?.let { AttachmentKey(it, 3) })
                    }
                }) else null,
                roll = { before, after, phase ->
                    val actionIcon = when {
                        editing -> VectorIcons.Check
                        !showMic -> ComposerPlane
                        videoMode -> VectorIcons.VideoCamera
                        else -> VectorIcons.Microphone
                    }
                    ComposerRoll(before, after, phase, actionIcon, emojiOpen, allowFiles, textOnly)
                },
                mirrored = hand.mirrored, onGeometry = { rects ->
                    hand.bounds = rects
                    swipeKeyboard?.controlsY = rects[ComposerPart.Action]?.top ?: Float.NaN
                    rects[ComposerPart.Action]?.let { rect ->
                        hand.actionOnLeft = (rect.center.x < frameMidpoint) !=
                            (direction == androidx.compose.ui.unit.LayoutDirection.Rtl)
                    }
                },
                modifier = Modifier.fillMaxWidth().onSizeChanged { onCoreHeight(it.height) }
                    .onGloballyPositioned { if (it.isAttached) swipeKeyboard?.frameY = it.positionInWindow().y }
                    .handSwipe(hand, recordingNow, direction)
                    .then(if (recording) Modifier.clearAndSetSemantics {} else Modifier)
                    .graphicsLayer {
                        val remaining = 1f - returnProgress.value
                        alpha = returnProgress.value
                        translationY = -4.dp.toPx() * remaining * returnStrength
                        scaleX = 1f - .075f * remaining * returnStrength
                        scaleY = scaleX
                    }
                    .clipToBounds().layout { child, constraints ->
                        val editor = child.measure(constraints)
                        val height = (editor.height * returnProgress.value.coerceIn(0f, 1f)).roundToInt()
                        layout(editor.width, height) { editor.place(0, height - editor.height) }
                    }, content = {
                // The editor and actions retain their composition identities throughout the morph.
                BasicTextField(value, { onValueChange(reconcileEmojiEdit(value, it)) },
                    keyboardOptions = if (controllingIme) androidx.compose.foundation.text.KeyboardOptions(showKeyboardOnFocus = false)
                        else androidx.compose.foundation.text.KeyboardOptions.Default,
                    modifier = Modifier.then(if (messageStyle) Modifier.clip(draftShape)
                        .background(draftFill)
                        .padding(horizontal = if (value.text.isEmpty()) 0.dp else MessageBubbleMetrics.horizontalPadding) else Modifier)
                        .focusProperties { canFocus = !adding && active && (editorVisible || editingRequested || imeVisible) }
                        .testTag("message_composer").focusRequester(focus).pointerInput(chatId) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (emojiOpen) { keyboardHandoff = true; emojiOpen = false; keyboard?.show() }
                        }
                    }.semantics { contentDescription = if (editing) "Edit message" else "Message" },
                    textStyle = textStyle, cursorBrush = SolidColor(colors.accent), singleLine = false, minLines = 1, maxLines = 6,
                    onTextLayout = { editorLayout = it },
                    visualTransformation = customEmojiTransformation(value, if (mediaVm != null) emojiMedia.keys else emptySet()),
                    readOnly = adding || !enabled || recording || (editing && busy),
                    decorationBox = { editor ->
                        Box(Modifier.fillMaxWidth().padding(vertical = if (messageStyle) MessageBubbleMetrics.verticalPadding else 12.dp).clipToBounds(), contentAlignment = Alignment.CenterStart) {
                            if (value.text.isEmpty() && !messageStyle) Text(if (contextTitle != null && !editing) "Write a reply…" else "Write a message…",
                                color = accentForSurface(settings.composer.placeholder?.let { androidx.compose.ui.graphics.Color(it) } ?: colors.secondary, composerInputBackground().copy(alpha = 1f)), style = textStyle, maxLines = 1, overflow = TextOverflow.Clip)
                            editor()
                            CustomEmojiEditorOverlays(value, editorLayout, emojiMedia)
                        }
                    })
                if (!allowFiles) Spacer(Modifier.size(0.dp)) else ComposerControl(VectorIcons.Plus, "Attach file", ::openAttachments,
                    attachmentKey = attachmentKey(ComposerPart.Attachment), animateIcon = true,
                    composerButton = true, enabled = attachmentsEnabled && !editing && !busy && !recording, customColor = settings.composer.attachmentColor ?: settings.composer.buttons, inset = { ComposerInset * (1f - morph.value) })
                if (textOnly) Spacer(Modifier.size(0.dp)) else ComposerControl(if (emojiOpen) VectorIcons.Keyboard else VectorIcons.Emoji,
                    if (emojiOpen) "Show keyboard" else "Choose emoji, stickers or GIFs", {
                        if (emojiOpen) openKeyboard() else openEmoji()
                    }, attachmentKey = attachmentKey(ComposerPart.Emoji), composerButton = true, enabled = enabled && !busy && !recording, customColor = settings.composer.emojiColor ?: settings.composer.buttons, animateIcon = true, inset = { ComposerInset * (1f - morph.value) }, onLongClick = {
                        if (settings.haptics) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        openLibrary(1)
                    })
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    // Do not dispose recording jobs when the send action takes over.
                    Box(Modifier.fillMaxSize().graphicsLayer {
                        val fade = actionAlpha.value
                        alpha = if (showMic && departure != null) 1f - fade * fade else 1f - fade
                        val press = fade * returnStrength
                        val turn = cameraTurn.value
                        val pivot = 4f * turn * (1f - turn) * returnStrength
                        scaleX = recorderScale.value * (1f - .075f * pivot)
                        scaleY = recorderScale.value * (1f - .16f * pivot)
                        rotationX = (if (videoMode) 22f else -22f) * pivot
                        translationY = -6.dp.toPx() * press
                    }.then(if (!showMic) Modifier.clearAndSetSemantics {} else Modifier)) {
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
                        translationY = 6.dp.toPx() * remaining
                    }) {
                        ComposerControl(if (editing) VectorIcons.Check else VectorIcons.Send,
                            if (editing) "Save message edit" else if (live) "Send message" else "Send demo message", {
                                if (!editing && flightDuration > 0) {
                                    hand.bounds[ComposerPart.Action]?.let { slot ->
                                        departure = PlaneDeparture(slot.center, planeTint)
                                    }
                                }
                                onSubmit()
                            },
                            enabled = enabled && !busy && !recording && (value.text.isNotBlank() || (!editing && attachmentName != null)), composerButton = true, emphasized = true, customColor = settings.composer.send,
                            attachmentKey = attachmentKey(ComposerPart.Action),
                            planeDeparture = if (editing) null else departure?.progress?.asState(), inset = { ComposerInset })
                    }
                }
                // The emoji slot owns the return to the IME. Keep the frame node stable as this slot folds.
                Box(Modifier.clipToBounds().graphicsLayer {
                    alpha = (1f - panelProgress * (1f - addProgress) * 2f).coerceIn(0f, 1f)
                }.then(if (!adding && (!messageStyle || panelVisible)) Modifier.clearAndSetSemantics {} else Modifier)) {
                    if (adding || (messageStyle && panelProgress < 1f)) ComposerControl(VectorIcons.Keyboard,
                        "Show keyboard", ::openKeyboard, composerButton = true, animateIcon = true, attachmentKey = attachmentKey(ComposerPart.Keyboard),
                        enabled = enabled && !panelVisible && !recording,
                        customColor = settings.composer.keyboardColor ?: settings.composer.buttons, inset = { 0.dp })
                }
            })
            // Draw outside the clipped 48dp row. Delivery never waits for the animation.
            departure?.let { flight ->
                val sign = if (direction == androidx.compose.ui.unit.LayoutDirection.Rtl) -1f else 1f
                DesignIcon(ComposerPlane, null, Modifier.align(Alignment.TopStart)
                    .size(composerActionIconSize()).graphicsLayer {
                        val t = flight.progress.value
                        val distance = t * t * returnStrength
                        translationX = sign * (flight.center.x - size.width / 2f + 14.dp.toPx() * distance)
                        translationY = flight.center.y - size.height / 2f - 46.dp.toPx() * distance
                        rotationZ = -sign * 18f * distance
                        scaleX = 1f - .45f * distance
                        scaleY = scaleX
                        alpha = 1f - FastOutSlowInEasing.transform(((t - .34f) / .66f).coerceIn(0f, 1f))
                    }, tint = flight.tint)
            }
        }
    }
    }
    // This is the second child of the owning Column, below the persistent editor.
    if (!textOnly) ComposerEmojiDock(emojiOpen, emojiFromIme, keyboardHandoff, libraryOpen && returnToEmoji, { keyboardHandoff = false },
        onTab = { if (it == 0) openEmoji() else openLibrary(it) }, chatId = chatId,
        onInsert = { emoji, id -> if (enabled && !recording && !busy) updateValue(insertEmoji(latestValue, emoji, id)) },
        mirrored = hand.mirrored,
        canErase = enabled && !busy && !recording && value.selection.max > 0,
        onErase = {
            val draft = latestValue
            if (enabled && !busy && !recording && draft.selection.max > 0) {
                updateValue(eraseComposerCharacter(draft))
            }
        },
        onBounds = { compactBounds = it })
    }
}

internal enum class AddReturn { None, Keyboard, Emoji }

internal fun panelBeforeAdd(emoji: Boolean, ime: Boolean, handoff: Boolean) = when {
    emoji -> AddReturn.Emoji
    ime || handoff -> AddReturn.Keyboard
    else -> AddReturn.None
}

internal fun eraseComposerCharacter(value: TextFieldValue): TextFieldValue {
    val end = value.selection.max
    if (end == 0) return value
    val start = if (!value.selection.collapsed) value.selection.min else {
        android.icu.text.BreakIterator.getCharacterInstance().apply { setText(value.text) }
            .preceding(end).coerceAtLeast(0)
    }
    return insertEmoji(value.copy(selection = androidx.compose.ui.text.TextRange(start, end)), "")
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
    composerButton: Boolean = false, planeDeparture: State<Float>? = null,
    attachmentKey: AttachmentKey? = null,
) {
    val icon = attachmentKey?.icon ?: icon
    val description = attachmentKey?.name ?: description
    val enabled = attachmentKey?.let { if (it.index == 4) it.dock.ready else it.dock.enabled } ?: enabled
    val emphasized = attachmentKey?.let { it.index == 4 } ?: emphasized
    val selectedKey = attachmentKey != null && attachmentKey.index == attachmentKey.dock.category
    val rollIcon = animateIcon && icon != VectorIcons.Send
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val action = composerButton && (emphasized || icon == VectorIcons.Microphone)
    val plane = composerButton && icon == VectorIcons.Send
    val blue = composerPlaneTint()
    val matte = if (composerButton && customColor == null && !selectedSurface) composerButtonBrush() else null
    val tick = if (composerButton) rememberLightTick() else null
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(if (composerButton) .945f else .96f, settings) else 1f,
        VectorMotionSpec.press(pressed, settings), label = "Composer press")
    val fill = animateColorAsState(when {
        emphasized && enabled && matte == null -> customColor?.let { androidx.compose.ui.graphics.Color(it) } ?: if (pressed) colors.pressedAccent else colors.accent
        selectedSurface -> colors.accent.copy(alpha = if (pressed) .27f else .18f)
        matte != null -> colors.text.copy(alpha = if (pressed) .065f else 0f)
        composerButton && customColor != null -> androidx.compose.ui.graphics.Color(customColor)
        pressed -> colors.text.copy(alpha = .14f)
        else -> customColor?.let { androidx.compose.ui.graphics.Color(it) } ?: composerControlSurface()
    }, VectorMotionSpec.feedback(settings), label = "Composer surface")
    val depth = when {
        action -> composerActionInset()
        composerButton -> composerVisualInset()
        else -> 6.dp
    }
    val side = if (composerButton) depth else inset()
    val edge = if (selectedKey) blue.copy(alpha = .46f) else if (action && emphasized && enabled && customColor == null) blue.copy(alpha = .32f) else colors.text.copy(alpha = .095f)
    val rim = if (composerButton) Modifier.border(1.dp, edge, shape) else Modifier
    Box(modifier.fillMaxSize().combinedClickable(interactionSource = interaction, indication = null,
        enabled = enabled, role = Role.Button, onClick = {
            tick?.invoke()
            if (attachmentKey != null) attachmentKey.dock.press(attachmentKey.index) else onClick()
        }, onLongClick = if (attachmentKey == null) onLongClick else null, hapticFeedbackEnabled = false), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().padding(horizontal = side, vertical = depth)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(shape).then(if (matte != null) Modifier.background(matte) else Modifier).background(fill.value).then(rim), contentAlignment = Alignment.Center) {
            val iconSize = if (action) composerActionIconSize() else if (composerButton) composerRecordingIconSize() else when (settings.composer.buttonSize) { 0 -> DefaultDesign.secondaryIcon; 2 -> DefaultDesign.iconSize; else -> 20.dp }
            val tint = when {
                !enabled -> colors.secondary.copy(alpha = .5f)
                selectedKey && customColor == null -> blue
                action && emphasized && customColor == null -> blue
                action && customColor == null -> colors.text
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
            } else if (rollIcon) AnimatedContent(icon,
                modifier = Modifier.size(iconSize).clipToBounds().semantics { contentDescription = description },
                contentAlignment = Alignment.Center, transitionSpec = {
                    val direction = if (targetState == VectorIcons.Keyboard) 1 else -1
                    (slideInVertically(VectorMotionSpec.transition(settings)) { it * direction } +
                        fadeIn(VectorMotionSpec.transition(settings))) togetherWith
                        (slideOutVertically(VectorMotionSpec.transition(settings)) { -it * direction } +
                            fadeOut(VectorMotionSpec.transition(settings)))
                }, label = "Keyboard emoji roll") { current ->
                DesignIcon(current, null, Modifier.size(iconSize), tint = tint)
            } else if (plane) {
                DesignIcon(ComposerPlane, description, Modifier.size(iconSize).graphicsLayer {
                    // Text-only conversations retain the send control after the draft clears.
                    alpha = planeDeparture?.let { ((it.value - .64f) / .36f).coerceIn(0f, 1f) } ?: 1f
                }, tint = tint)
            } else DesignIcon(icon, description, Modifier.size(iconSize), tint = tint)
        }
    }
}

@Composable internal fun composerControlShape() =
    LocalAppearance.current.composer.radius?.let { RoundedCornerShape(it.dp) } ?: RoundedCornerShape(50)

@Composable internal fun composerControlSurface() =
    if (DefaultDesign.colors.isWhite) DefaultDesign.colors.incoming.copy(alpha = .82f)
    else DefaultDesign.colors.text.copy(alpha = if (LocalAppearance.current.amoledBlack) .09f else .065f)

/** Non-interactive artwork only. The voice and video recognisers stay on the live row. */
@Composable
private fun ComposerRoll(before: ComposerPart, after: ComposerPart, phase: () -> Float,
    actionIcon: ImageVector, emojiOpen: Boolean, allowFiles: Boolean, textOnly: Boolean) {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val shape = composerControlShape()
    val blue = composerPlaneTint()
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val strength = VectorMotionSpec.strength(settings).coerceIn(0f, 1f)
    val contrast = colors.text
    val spec = settings.composer
    fun custom(part: ComposerPart) = when (part) {
        ComposerPart.Attachment -> spec.attachmentColor ?: spec.buttons
        ComposerPart.Emoji -> spec.emojiColor ?: spec.buttons
        ComposerPart.Keyboard -> spec.keyboardColor ?: spec.buttons
        ComposerPart.Action -> spec.send
        else -> null
    }?.let { Color(it) }
    fun icon(part: ComposerPart) = when (part) {
        ComposerPart.Attachment -> if (allowFiles) VectorIcons.Plus else null
        ComposerPart.Keyboard -> if (textOnly) null else VectorIcons.Keyboard
        ComposerPart.Emoji -> if (textOnly) null else if (emojiOpen) VectorIcons.Keyboard else VectorIcons.Emoji
        ComposerPart.Action -> actionIcon
        else -> null
    }
    val from = icon(before)
    val to = icon(after)
    val first = custom(before)
    val last = custom(after)
    val rim = contrast.copy(alpha = .095f)
    val outline = blue.copy(alpha = .32f)
    val startEdge = if (before == ComposerPart.Action &&  first == null) outline else rim
    val endEdge = if (after == ComposerPart.Action &&  last == null) outline else rim
    val material = composerButtonBrush()
    Box(Modifier.fillMaxSize().clearAndSetSemantics {}.padding(composerVisualInset())
        .graphicsLayer {
            val u = phase()
            scaleX = 1f - .044f * 4f * u * (1f - u) * strength
            scaleY = scaleX
            alpha = when {
                from == null && to == null -> 0f
                from == null -> u
                to == null -> 1f - u
                else -> 1f
            }
        }.clip(shape).drawBehind {
            val u = phase()
            val weight = (if (first == null) 1f - u else 0f) + (if (last == null) u else 0f)
            if (weight > 0f) drawRect(material, alpha = weight)
            if (first != null || last != null) {
                drawRect(androidx.compose.ui.graphics.lerp(first ?: Color.Transparent, last ?: Color.Transparent, u))
            }
            val stroke = 1.dp.toPx()
            if (size.minDimension > stroke) {
                val radius = (spec.radius?.dp?.toPx() ?: size.minDimension / 2f).coerceAtMost(size.minDimension / 2f)
                drawRoundRect(androidx.compose.ui.graphics.lerp(startEdge, endEdge, u),
                    androidx.compose.ui.geometry.Offset(stroke / 2f, stroke / 2f),
                    androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                    androidx.compose.ui.geometry.CornerRadius((radius - stroke / 2f).coerceAtLeast(0f)),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
            }
        }, contentAlignment = Alignment.Center) {
        @Composable fun glyph(part: ComposerPart, image: ImageVector, incoming: Boolean) {
            val tint = if (part == ComposerPart.Action) composerSendTint()
                else custom(part)?.let { accentForSurface(contrast, it) } ?: contrast
            DesignIcon(image, null, Modifier.size(if (part == ComposerPart.Action) composerActionIconSize() else composerRecordingIconSize())
                .graphicsLayer {
                    val q = if (before == after) 0f else phase() - if (incoming) 1f else 0f
                    val side = if (rtl) -1f else 1f
                    translationY = -42.dp.toPx() * q * strength
                    translationX = 9.dp.toPx() * q * strength * side
                    rotationZ = 16f * q * strength * side
                    alpha = (1f - q * q).coerceIn(0f, 1f)
                }, tint = tint)
        }
        if (from != null) glyph(before, from, false)
        if (before != after && to != null) glyph(after, to, true)
    }
}
