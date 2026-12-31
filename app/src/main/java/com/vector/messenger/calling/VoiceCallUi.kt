package com.vector.messenger.calling

import android.Manifest
import android.app.NotificationManager
import android.view.HapticFeedbackConstants
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import kotlin.math.abs
import kotlin.math.sign
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import kotlinx.coroutines.delay

@Composable
fun VoiceCallButton(user: Long) {
    VoiceCallAction(user) { click, enabled, description ->
        DefaultIconControl(CallIcons.Phone,description,click,Modifier.excludeModuleGestures(),enabled=enabled,quiet=true)
    }
}

/** Shared UI permission/active-call action; native calling ownership remains unchanged. */
@Composable internal fun VoiceCallAction(user: Long, content: @Composable (() -> Unit, Boolean, String) -> Unit) {
    val calls = LocalVoiceCalls.current ?: return
    val context = LocalContext.current
    val state by calls.state.collectAsStateWithLifecycle()
    val ongoing = state.phase !in listOf(VoiceCallPhase.Idle, VoiceCallPhase.Ended, VoiceCallPhase.Failed)
    val sameCall = ongoing && state.user == user
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { if (!calls.showCall(user)) calls.outgoing(user) } else calls.permissionDenied()
    }
    content({
        if (!calls.showCall(user)) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) calls.outgoing(user)
            else permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }, !ongoing || sameCall, if (sameCall) "Return to voice call" else "Start voice call")
}

@Composable
fun VoiceCallHost() {
    val calls = LocalVoiceCalls.current ?: return
    val state by calls.state.collectAsStateWithLifecycle()
    var minimized by rememberSaveable { mutableStateOf(false) }
    val uiRequest by calls.callUiRequests.collectAsStateWithLifecycle()
    LaunchedEffect(uiRequest) { if (uiRequest > 0) minimized = false }
    var options by remember { mutableStateOf(false) }
    var securityInfo by remember(state.id, state.security?.verificationEmojis) { mutableStateOf(false) }
    val security = state.security?.takeIf { it.callId == state.id && it.available &&
        state.phase in listOf(VoiceCallPhase.Active, VoiceCallPhase.Reconnecting) }
    var foreground by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { foreground = true }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { foreground = false }
    val terminal = state.phase in listOf(VoiceCallPhase.Ended, VoiceCallPhase.Failed)
    LaunchedEffect(state.phase) {
        if (state.phase == VoiceCallPhase.Idle || state.phase == VoiceCallPhase.Incoming || state.phase == VoiceCallPhase.Requesting && state.id == 0) minimized = false
        if (terminal) { options = false; if (minimized) calls.dismiss() }
    }
    if (state.phase == VoiceCallPhase.Idle) return
    val context = LocalContext.current
    val settings = LocalAppearance.current
    var permissionFor by rememberSaveable { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val current = calls.state.value
        val expected = permissionFor
        permissionFor = null
        if (expected == "${current.id}:${current.user}" && current.phase == VoiceCallPhase.Incoming && !current.video) {
            if (granted) calls.answer() else calls.end("Microphone permission was denied.")
        }
    }
    val bluetoothPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) calls.bluetooth() }
    val running = foreground && state.phase in listOf(VoiceCallPhase.Active, VoiceCallPhase.Reconnecting)
    val seconds by produceState(0L, state.connectedAt, running) {
        if (state.connectedAt <= 0) value = 0
        else if (running) while (true) { value = (SystemClock.elapsedRealtime() - state.connectedAt) / 1000; delay(1000) }
    }
    val avatarPulse = remember { Animatable(1f) }
    var confirmedConnection by rememberSaveable { mutableStateOf<String?>(null) }
    val connectionKey = "${state.id}:${state.user}:${state.connectedAt}"
    LaunchedEffect(connectionKey, foreground, minimized, settings.reducedMotion) {
        avatarPulse.snapTo(1f)
        if (state.connectedAt > 0 && !terminal && confirmedConnection != connectionKey) {
            confirmedConnection = connectionKey
            if (foreground && !minimized && state.phase == VoiceCallPhase.Active && VectorMotionSpec.strength(settings) > 0) {
                avatarPulse.animateTo(1f + .015f * VectorMotionSpec.strength(settings), tween(VectorMotionSpec.duration(100, settings)))
                avatarPulse.animateTo(1f, tween(VectorMotionSpec.duration(180, settings), easing = FastOutSlowInEasing))
            }
        }
    }
    val breathing: State<Float> = if (foreground && !minimized && state.phase == VoiceCallPhase.Incoming && VectorMotionSpec.strength(settings) > 0) {
        rememberInfiniteTransition(label = "Incoming avatar").animateFloat(1f, 1f + .018f * VectorMotionSpec.strength(settings),
            infiniteRepeatable(tween(VectorMotionSpec.duration(1800, settings), easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Avatar breathing")
    } else rememberUpdatedState(1f)
    val status = if (state.phase == VoiceCallPhase.Active) callTime(seconds) else callStatus(state.phase)
    if (minimized) {
        if (!terminal) FloatingCallIndicator(state, if (state.connectedAt > 0) callTime(seconds) else status) { minimized = false }
        return
    }
    val output = state.audioOutput
    val speaker = output == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    val route = when (output) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker on"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth headset"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headset"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
        else -> "System audio output"
    }
    val controllable = state.phase in listOf(VoiceCallPhase.Requesting, VoiceCallPhase.Waiting, VoiceCallPhase.Ringing,
        VoiceCallPhase.Connecting, VoiceCallPhase.Active, VoiceCallPhase.Reconnecting)
    fun incoming(id: Int): Boolean {
        val current = calls.state.value
        return current.id == id && current.phase == VoiceCallPhase.Incoming
    }
    fun answer(id: Int) {
        if (!incoming(id) || calls.state.value.video || permissionFor != null) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) calls.answer()
        else {
            permissionFor = "$id:${calls.state.value.user}"
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun bluetooth() {
        if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        else calls.bluetooth()
    }
    DefaultFloatingOverlay(onDismiss = { if (terminal) calls.dismiss() else minimized = true }) {
        FloatingBackdropHost {
            BoxWithConstraints(Modifier.fillMaxSize().designCanvas(DefaultDesign.colors.canvas).safeDrawingPadding().excludeModuleGestures()) {
                val short = maxHeight < 500.dp
                val incomingVoice = state.phase == VoiceCallPhase.Incoming && !state.video
                val hideAvatar = incomingVoice && maxHeight < 390.dp
                val compact = maxHeight < 650.dp
                val lane = if (compact) 170.dp else 240.dp
                // Place the pill just below center, leaving room for the caller on short screens.
                val bottomSpace = ((maxHeight - lane) / 2 - 32.dp).coerceAtMost(
                    (maxHeight - lane - 238.dp).coerceAtLeast(8.dp)).coerceAtLeast(8.dp)
                val bottom by animateDpAsState(if (incomingVoice) bottomSpace else 24.dp,
                    VectorMotionSpec.transition(settings), label = "Call controls position")
                val avatarSize = if (incomingVoice) (maxHeight - bottomSpace - lane - 176.dp).coerceIn(64.dp, 136.dp)
                    else minOf(160.dp, (maxHeight * .34f).coerceAtLeast(80.dp))
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    CallControl(MaterialSymbols.ArrowBack, if (terminal) "Close call" else "Minimize call",
                        { if (terminal) calls.dismiss() else minimized = true }, diameter = 48.dp, quiet = true)
                    if (controllable) CallControl(MaterialSymbols.MoreVert, "Call audio options", { options = true }, diameter = 48.dp, quiet = true)
                }
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp).padding(top = if (short) 48.dp else 64.dp, bottom = bottom),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Box(Modifier.graphicsLayer { scaleX = breathing.value * avatarPulse.value; scaleY = scaleX }) {
                            if (!hideAvatar && state.user > 0) TelegramAvatar(state.name, null, avatarSize, state.user, true)
                        }
                        Spacer(Modifier.height(if (short || incomingVoice) 10.dp else 22.dp))
                        Text(state.name.ifBlank { "Telegram voice call" }, color = DefaultDesign.colors.text,
                            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(6.dp))
                        Crossfade(state.phase,
                            Modifier.heightIn(min = 24.dp).then(if (state.phase == VoiceCallPhase.Active) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }),
                            animationSpec = tween(VectorMotionSpec.duration(180, settings)), label = "Call status") { phase ->
                            Text(if (phase == VoiceCallPhase.Active) callTime(seconds) else callStatus(phase),
                                color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                        }
                        if (!incomingVoice) CallActivityDots(foreground && state.phase in listOf(VoiceCallPhase.Requesting, VoiceCallPhase.Waiting,
                            VoiceCallPhase.Ringing, VoiceCallPhase.Connecting))
                        if (security != null) Row(Modifier.padding(top = 12.dp).heightIn(min = 48.dp)
                            .clickable(onClickLabel = "Compare call encryption emojis") { securityInfo = true }
                            .padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            security.verificationEmojis.forEach { Text(it, fontSize = 26.sp) }
                        }
                        state.error?.let { Text(it, Modifier.padding(top = 10.dp), color = DefaultDesign.colors.secondary,
                            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
                        Spacer(Modifier.height(if (incomingVoice) 4.dp else 20.dp))
                    }
                    }
                    Spacer(Modifier.height(if (incomingVoice) 0.dp else if (short) 8.dp else 24.dp))
                    val actionStage = when {
                        state.phase == VoiceCallPhase.Incoming -> CallActionStage.Incoming
                        terminal -> CallActionStage.Terminal
                        else -> CallActionStage.Calling
                    }
                    AnimatedContent(actionStage, transitionSpec = {
                        (fadeIn(tween(VectorMotionSpec.duration(220, settings))) togetherWith fadeOut(tween(VectorMotionSpec.duration(180, settings))))
                            .using(SizeTransform(clip = false) { _, _ -> tween(VectorMotionSpec.duration(220, settings), easing = FastOutSlowInEasing) })
                    }, contentAlignment = Alignment.Center, label = "Call actions") { stage ->
                        when (stage) {
                            CallActionStage.Incoming -> {
                                val id = state.id
                                if (state.video) {
                                    CallControl(CallIcons.HangUp, "Decline call", { if (incoming(id)) calls.end() },
                                        diameter = 64.dp, destructive = true, enabled = incoming(id), feedback = CallFeedback.Tick)
                                } else key(id) {
                                    IncomingSwipe(id, enabled = state.phase == VoiceCallPhase.Incoming && permissionFor == null,
                                        compact = compact, foreground = foreground,
                                        onAnswer = { answer(id) }, onDecline = { if (incoming(id)) calls.end() })
                                }
                            }
                            CallActionStage.Terminal -> CallControl(MaterialSymbols.Check, "Close call", calls::dismiss, diameter = 56.dp, quiet = true)
                            CallActionStage.Calling -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    CallControl(if (state.muted) CallIcons.MicrophoneOff else VectorIcons.Microphone,
                                        if (state.muted) "Unmute microphone" else "Mute microphone", calls::mute,
                                        active = state.muted, enabled = controllable, feedback = CallFeedback.Tick,
                                        value = if (state.muted) "Microphone muted" else "Microphone on")
                                    CallControl(if (speaker) CallIcons.Speaker else CallIcons.SpeakerOff,
                                        if (speaker) "Switch to private audio" else "Switch to speaker", calls::speaker,
                                        active = speaker, enabled = controllable, feedback = CallFeedback.Tick, value = route)
                                }
                                Spacer(Modifier.height(if (short) 12.dp else 24.dp))
                                CallControl(CallIcons.HangUp, "End call", { calls.end() }, diameter = 64.dp,
                                    destructive = true, enabled = controllable, feedback = CallFeedback.Tick)
                            }
                        }
                    }
                }
            }
            if (securityInfo && security != null) DefaultDialog("ENCRYPTED CALL", { securityInfo = false }) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)) {
                    security.verificationEmojis.forEach { Text(it, fontSize = 26.sp) }
                }
                Text("Compare these four emojis with the person you're calling. If they match, it helps confirm that your call uses the same encryption key on both devices.",
                    color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodyMedium)
                DefaultIconControl(MaterialSymbols.Close, "Close security information", { securityInfo = false }, quiet = true)
            }
            if (options && controllable) DefaultDialog("Audio output", { options = false }) {
                Text(route, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    CallControl(CallIcons.Speaker, if (speaker) "Switch to earpiece" else "Switch to speaker",
                        { calls.speaker(); options = false }, active = speaker, value = route, feedback = CallFeedback.Tick)
                    CallControl(CallIcons.Bluetooth, "Use Bluetooth headset", { bluetooth(); options = false },
                        active = output in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET), enabled = state.audioReady, feedback = CallFeedback.Tick)
                }
            }
        }
    }
}

private enum class CallActionStage { Incoming, Calling, Terminal }
private enum class CallFeedback { Tick, Confirm }

/** Control feedback. No force flags or independent vibrator; Android's touch preference wins. */
private fun performCallHaptic(view: android.view.View, context: android.content.Context, feedback: CallFeedback) {
    try {
        val audio = context.getSystemService(AudioManager::class.java)
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL || notifications.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) return
        val effect = if (feedback == CallFeedback.Confirm) {
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
        } else HapticFeedbackConstants.CLOCK_TICK
        view.performHapticFeedback(effect)
    } catch (_: RuntimeException) { /* Feedback must never prevent the actual call action. */ }
}

@Composable
private fun CallActivityDots(waiting: Boolean) {
    val settings = LocalAppearance.current
    val color = DefaultDesign.colors.secondary
    val animated = waiting && VectorMotionSpec.strength(settings) > 0
    val phase: State<Float> = if (animated) rememberInfiniteTransition(label = "Call activity").animateFloat(0f, 1f,
        infiniteRepeatable(tween(VectorMotionSpec.duration(1200, settings), easing = LinearEasing)), label = "Calling dots")
        else rememberUpdatedState(0f)
    Box(Modifier.height(20.dp), contentAlignment = Alignment.Center) {
        if (waiting) Canvas(Modifier.size(24.dp, 4.dp).clearAndSetSemantics {}) {
            val radius = 1.5.dp.toPx()
            repeat(3) { index ->
                val alpha = if (animated) .55f + .25f * kotlin.math.cos((phase.value - index * .18f) * 2f * kotlin.math.PI.toFloat()) else .65f
                drawCircle(color, radius, Offset(4.dp.toPx() + index * 8.dp.toPx(), size.height / 2), alpha = alpha)
            }
        }
    }
}

private enum class SwipeChoice { Answer, Decline }

// The direction must still be intentional on release. Hysteresis prevents chatter at the detent.
private fun swipeChoice(dx: Float, dy: Float, distance: Float, previous: SwipeChoice?): SwipeChoice? {
    if (!dx.isFinite() || !dy.isFinite() || distance <= 0f || abs(dy) <= abs(dx)) return null
    val choice = if (dy < 0f) SwipeChoice.Answer else SwipeChoice.Decline
    return choice.takeIf { abs(dy) >= distance * (if (choice == previous) .83f else 1f) }
}

private fun swipeOffset(dy: Float, distance: Float): Float {
    val amount = abs(dy) / distance
    return dy.sign * distance * (if (amount < 1f) amount else 1f + .18f * (1f - 1f / (1f + 4f * (amount - 1f))))
}

@Composable
private fun IncomingSwipe(callId: Int, enabled: Boolean, compact: Boolean, foreground: Boolean,
    onAnswer: () -> Unit, onDecline: () -> Unit) {
    val settings = LocalAppearance.current
    val colors = DefaultDesign.colors
    val view = LocalView.current
    val context = LocalContext.current
    val motion = VectorMotionSpec.strength(settings)
    val green = if (colors.isWhite) Color(0xFF53D895) else Color(0xFF159963)
    val red = if (colors.isWhite) Color(0xFFFF8186) else Color(0xFFE14356)
    val height = if (compact) 62.dp else 76.dp
    val travel = if (compact) 40.dp else 60.dp
    val distance = with(androidx.compose.ui.platform.LocalDensity.current) { travel.toPx() }
    var offset by remember(callId) { mutableFloatStateOf(0f) }
    var dragging by remember(callId) { mutableStateOf(false) }
    var armed by remember(callId) { mutableStateOf<SwipeChoice?>(null) }
    var submitted by remember(callId) { mutableStateOf<SwipeChoice?>(null) }
    val canAct = enabled && submitted == null
    val haptics by rememberUpdatedState(settings.haptics)
    val answer by rememberUpdatedState(onAnswer)
    val decline by rememberUpdatedState(onDecline)
    fun submit(choice: SwipeChoice): Boolean {
        if (!enabled || submitted != null) return false
        submitted = choice
        if (haptics) performCallHaptic(view, context, CallFeedback.Confirm)
        if (choice == SwipeChoice.Answer) answer() else decline()
        return true
    }
    // Telecom may leave the call ringing if it cannot connect. Allow a deliberate retry.
    LaunchedEffect(submitted, enabled) {
        if (submitted != null && enabled) { delay(2400); submitted = null }
    }
    val idle = if (foreground && canAct && !dragging && motion > 0f)
        rememberInfiniteTransition(label = "Incoming gesture").animateFloat(0f, 1f,
            infiniteRepeatable(tween(VectorMotionSpec.duration(1200, settings), easing = FastOutSlowInEasing),
                RepeatMode.Reverse), label = "Direction hint")
        else rememberUpdatedState(0f)
    val choice = submitted ?: armed
    val down = submitted == SwipeChoice.Decline || (submitted == null && offset > distance * .08f)
    val tone by animateColorAsState(if (down) red else green, VectorMotionSpec.feedback(settings), label = "Call direction")
    val settled = animateFloatAsState(when (submitted) {
        SwipeChoice.Answer -> -distance
        SwipeChoice.Decline -> distance
        null -> offset
    }, if (dragging || motion == 0f) snap() else VectorMotionSpec.settle(settings), label = "Swipe settle")
    val movement = remember(callId) { derivedStateOf { if (dragging) offset else settled.value } }
    val ready = animateFloatAsState(if (choice == null) 0f else 1f, VectorMotionSpec.feedback(settings), label = "Swipe threshold")
    val reach = if (compact) 54.dp else 82.dp
    Box(Modifier.fillMaxWidth().height(height + reach * 2), contentAlignment = Alignment.Center) {
        // Blur only the light behind the pill. Keep the phone icon and gesture hints sharp.
        Canvas(Modifier.fillMaxWidth(.92f).height(height).graphicsLayer {
            translationY = movement.value
            alpha = .65f + .25f * ready.value
        }.backdropBlur(true)) {
            drawRect(Brush.radialGradient(listOf(tone.copy(alpha = .24f), Color.Transparent),
                center = center, radius = size.width * .46f))
        }
        for (up in listOf(true, false)) {
            val direction = if (up) -1f else 1f
            val text = if (up) "Swipe up to answer" else "Swipe down to decline"
            Column(Modifier.offset(y = (height / 2 + reach / 2) * direction).graphicsLayer {
                val fraction = (movement.value / distance * direction).coerceIn(-1f, 1f)
                alpha = (1f - abs(fraction) * if (fraction > 0f) 1.65f else .82f).coerceIn(0f, 1f)
                translationY = direction * idle.value * 3.dp.toPx() * motion
            }.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
                if (!up) Text(text, color = colors.secondary, style = MaterialTheme.typography.labelLarge)
                Canvas(Modifier.size(22.dp, 17.dp)) {
                    val tip = Offset(center.x, center.y + direction * 3.dp.toPx())
                    for (side in listOf(-1f, 1f)) drawLine(if (up) colors.online else colors.secondary,
                        tip, Offset(center.x + side * 6.dp.toPx(), center.y - direction * 2.dp.toPx()),
                        2.dp.toPx(), StrokeCap.Round)
                }
                if (up) Text(text, color = colors.secondary, style = MaterialTheme.typography.labelLarge)
            }
        }
        Box(Modifier.widthIn(max = 332.dp).fillMaxWidth(.88f).height(height)
            .excludeModuleGestures().semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Incoming voice call"
                stateDescription = "Swipe up to answer or down to decline"
                if (canAct) {
                    onClick("Answer call") { submit(SwipeChoice.Answer) }
                    customActions = listOf(CustomAccessibilityAction("Decline call") { submit(SwipeChoice.Decline) })
                } else disabled()
            }.pointerInput(callId, canAct, foreground, distance) {
                if (!canAct || !foreground) return@pointerInput
                awaitEachGesture {
                    val start = awaitFirstDown()
                    start.consume()
                    var previous: SwipeChoice? = null
                    dragging = true
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.singleOrNull() ?: break
                            if (change.id != start.id || change.isConsumed) break
                            val delta = change.position - start.position
                            change.consume()
                            if (abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)) break
                            offset = swipeOffset(delta.y, distance)
                            val next = swipeChoice(delta.x, delta.y, distance, previous)
                            if (next != null && next != previous && haptics && change.pressed)
                                performCallHaptic(view, context, CallFeedback.Tick)
                            previous = next
                            armed = next
                            if (!change.pressed) {
                                if (next != null) submit(next)
                                break
                            }
                        }
                    } finally {
                        dragging = false
                        offset = 0f
                        armed = null
                    }
                }
            }, contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxSize().padding(composerActionInset()).graphicsLayer {
                translationY = movement.value
                scaleX = 1f + .035f * ready.value * motion
                scaleY = scaleX
            }.defaultButtonSurface(dragging, tone), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clearAndSetSemantics {}) {
                    Crossfade(down, animationSpec = tween(VectorMotionSpec.duration(125, settings)), label = "Handset") { declining ->
                        DesignIcon(if (declining) CallIcons.HangUp else CallIcons.Phone, null,
                            Modifier.size(composerActionIconSize() + 4.dp).graphicsLayer {
                                rotationZ = (movement.value / distance).coerceIn(-1f, 1f) * 12f * motion
                            }, tint = colors.text)
                    }
                    AnimatedVisibility(visible = choice != null,
                        enter = expandHorizontally(VectorMotionSpec.transition(settings), expandFrom = Alignment.Start) +
                            fadeIn(VectorMotionSpec.feedback(settings)),
                        exit = shrinkHorizontally(VectorMotionSpec.exit(settings), shrinkTowards = Alignment.Start) +
                            fadeOut(VectorMotionSpec.feedback(settings))) {
                        Text(when {
                            submitted != null -> if (down) "Declining…" else "Answering…"
                            down -> "Release to decline"
                            else -> "Release to answer"
                        }, Modifier.padding(start = 10.dp), color = colors.text,
                            style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun CallControl(icon: ImageVector, description: String, action: () -> Unit, diameter: Dp = 56.dp,
    active: Boolean = false, destructive: Boolean = false, quiet: Boolean = false, enabled: Boolean = true, value: String? = null,
    feedback: CallFeedback? = null) {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val view = LocalView.current
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val tint = when {
        destructive -> if (colors.isWhite) Color(0xFFFF8186) else Color(0xFFE14356)
        active -> colors.accent
        else -> null
    }
    val width = when {
        quiet -> diameter
        destructive -> 196.dp
        else -> 96.dp
    }
    Box(Modifier.width(width).height(diameter.coerceAtLeast(48.dp)).excludeModuleGestures()
        .semantics { contentDescription = description; if (value != null) { stateDescription = value; selected = active } }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClickLabel = description, onClick = {
            if (feedback != null && settings.haptics) performCallHaptic(view, context, feedback)
            action()
        }),
        contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().padding(composerVisualInset()).defaultButtonSurface(pressed, tint, enabled = enabled),
            contentAlignment = Alignment.Center) {
            Crossfade(icon, animationSpec = tween(VectorMotionSpec.duration(150, settings)), label = "Call control icon") { glyph ->
                DesignIcon(glyph, null, Modifier.size(if (destructive) composerActionIconSize() else composerRecordingIconSize()),
                    tint = colors.text)
            }
        }
    }
}

@Composable
private fun FloatingCallIndicator(state: VoiceCallState, time: String, onOpen: () -> Unit) {
    var dx by rememberSaveable { mutableFloatStateOf(0f) }
    var dy by rememberSaveable { mutableFloatStateOf(0f) }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val maxX = with(androidx.compose.ui.platform.LocalDensity.current) { (maxWidth - 80.dp).coerceAtLeast(0.dp).toPx() }
        val maxY = with(androidx.compose.ui.platform.LocalDensity.current) { (maxHeight - 100.dp).coerceAtLeast(0.dp).toPx() }
        Column(Modifier.align(Alignment.TopEnd).padding(top = 64.dp, end = 12.dp)
            .graphicsLayer { translationX = dx.coerceIn(-maxX, 0f); translationY = dy.coerceIn(-64.dp.toPx(), (maxY - 64.dp.toPx()).coerceAtLeast(0f)) }
            .excludeModuleGestures().pointerInput(maxX, maxY) {
                detectDragGestures { change, amount -> change.consume(); dx = (dx + amount.x).coerceIn(-maxX, 0f); dy = (dy + amount.y).coerceIn(-64.dp.toPx(), (maxY - 64.dp.toPx()).coerceAtLeast(0f)) }
            }.semantics(mergeDescendants = true) { contentDescription = "Return to voice call"; stateDescription = time }
            .clickable(role = Role.Button, onClick = onOpen).padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            TelegramAvatar(state.name, null, 52.dp, state.user, true, onClick = onOpen)
            Text(time, Modifier.padding(top = 4.dp), color = DefaultDesign.colors.accent, style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Observation only: routing commands remain exclusively in the existing call controller. */
@Suppress("DEPRECATION")
private fun callTime(seconds: Long) = "%02d:%02d".format(java.util.Locale.ROOT, seconds.coerceAtLeast(0) / 60, seconds.coerceAtLeast(0) % 60)
private fun callStatus(phase: VoiceCallPhase) = when (phase) {
    VoiceCallPhase.Incoming -> "Incoming call"; VoiceCallPhase.Requesting -> "Calling…"; VoiceCallPhase.Waiting -> "Waiting…"; VoiceCallPhase.Ringing -> "Ringing…"
    VoiceCallPhase.Connecting -> "Connecting…"; VoiceCallPhase.Reconnecting -> "Reconnecting…"; VoiceCallPhase.Ending -> "Ending…"
    VoiceCallPhase.Ended -> "Call ended"; VoiceCallPhase.Failed -> "Call failed"; else -> ""
}
