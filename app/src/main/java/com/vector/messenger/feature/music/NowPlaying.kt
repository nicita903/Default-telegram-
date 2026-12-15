package com.vector.messenger.feature.music

import android.os.SystemClock
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import com.vector.messenger.navigation.MenuMotion
import com.vector.messenger.navigation.rememberMenuMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.audio.AudioPhase
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.core.music.MusicTrack
import com.vector.messenger.feature.LocalAppearance
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState

private fun clock(ms: Long) = "%d:%02d".format(java.util.Locale.ROOT, ms.coerceAtLeast(0) / 60000, ms.coerceAtLeast(0) / 1000 % 60)

@Composable
fun MusicMiniPlayer() {
    val vm = LocalMusicViewModel.current ?: return
    val playback = vm.playback.collectAsStateWithLifecycle()
    val current by remember(playback) { derivedStateOf { playback.value.current } }
    val playing by remember(playback) { derivedStateOf { playback.value.phase == AudioPhase.Playing } }
    var retained by remember { mutableStateOf<MusicTrack?>(null) }
    LaunchedEffect(current) { current?.let { retained = it } }
    val visible = remember { MutableTransitionState(false) }.apply { targetState = current != null }
    val settings = LocalAppearance.current
    val track = current ?: retained ?: return
    AnimatedVisibility(visible, enter = VectorMotionSpec.menuEnter(settings), exit = VectorMotionSpec.menuExit(settings)) {
    Row(Modifier.fillMaxWidth().excludeModuleGestures().padding(horizontal = 12.dp, vertical = 4.dp).background(DefaultDesign.colors.raised, androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AlbumArtwork(track, 34.dp)
        Column(Modifier.weight(1f).clickable(onClickLabel = "Open Now Playing") { vm.openPlayer() }) {
            Text(track.title, color = DefaultDesign.colors.text, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            Text(track.artist.ifBlank { "Artist unavailable" }, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            LinearProgressIndicator(progress = {
                val latest = playback.value
                if (latest.duration > 0) latest.queue.position.toFloat() / latest.duration else 0f
            }, Modifier.fillMaxWidth(), color = DefaultDesign.colors.accent)
        }
        DefaultIconControl(if (playing) VectorIcons.Pause else VectorIcons.Play, if (playing) "Pause" else "Play", vm.player::toggle, emphasized = true)
        DefaultIconControl(MaterialSymbols.Close, "Stop music", vm.player::stop, quiet = true)
    }
    }
}

@Composable
fun NowPlayingHost() {
    val vm = LocalMusicViewModel.current ?: return
    val open by vm.nowPlaying.collectAsStateWithLifecycle()
    val motion = rememberMenuMotion(open)
    if (!open && !motion.visible && !motion.moving) return
    val playback = vm.playback.collectAsStateWithLifecycle()
    val track = playerTrack(vm, playback)
    val feedback = musicFeedback()
    val close = {
        if (open) { feedback(HapticFeedbackType.TextHandleMove); vm.closePlayer() }
    }
    var queue by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(open) { if (open) queue = vm.opensQueue }
    val appearance = LocalAppearance.current
    val strength = VectorMotionSpec.strength(appearance)
    val origin = vm.artworkOrigin
    DefaultFloatingOverlay(onDismiss = { if (queue) queue = false else close() }, transitionProgress = 1f) {
        MusicPalette {
            BoxWithConstraints(Modifier.fillMaxSize().workspaceCanvas().safeDrawingPadding()
                .then(if (open) Modifier else Modifier.clearAndSetSemantics {})
                .pointerInput(open) {
                    if (open) return@pointerInput
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }) {
                val artSize = minOf(maxWidth - 40.dp, maxHeight * .48f, 340.dp).coerceAtLeast(100.dp)
                Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).testTag("expanded_music_player")) {
                    Row(
                        Modifier.fillMaxWidth().playerCollapseGesture(open && !queue, motion, close),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DefaultIconControl(MaterialSymbols.KeyboardArrowDown, "Close player", close, quiet = true)
                        Text(if (queue) "Playback queue" else "Now Playing", Modifier.weight(1f),
                            color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleMedium)
                        DefaultIconControl(if (queue) MaterialSymbols.MusicNote else MaterialSymbols.QueueMusic, if (queue) "Return to player" else "Playback queue",
                            { feedback(HapticFeedbackType.TextHandleMove); queue = !queue }, quiet = true)
                    }
                    if (queue) {
                        PlayerQueue(vm, playback)
                    } else {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            var destination by remember { mutableStateOf<Rect?>(null) }
                            Box(Modifier.size(artSize).onGloballyPositioned { destination = it.boundsInWindow() }
                                .playerCollapseGesture(open, motion, close)) {
                                AlbumArtwork(track, artSize, Modifier.graphicsLayer {
                                    val remaining = (1f - motion.progress) * strength
                                    val target = destination
                                    if (target != null && origin != null) {
                                        transformOrigin = TransformOrigin(0f, 0f)
                                        scaleX = 1f + (origin.width / target.width - 1f) * remaining
                                        scaleY = scaleX
                                        translationX = (origin.left - target.left) * remaining
                                        translationY = (origin.top - target.top) * remaining
                                    } else {
                                        scaleX = 1f - .08f * remaining
                                        scaleY = scaleX
                                        translationY = 18.dp.toPx() * remaining
                                    }
                                }, shape = DefaultDesign.panelShape)
                            }
                            TrackText(track, Modifier.fillMaxWidth().playerReveal(motion, strength, 42))
                            Box(Modifier.playerReveal(motion, strength, 60)) { PlayerSeek(vm, playback) }
                            Box(Modifier.playerReveal(motion, strength, 74)) { PlayerButtons(vm, playback, track != null) }
                            QueueActions(vm, playback, { queue = true }, Modifier.playerReveal(motion, strength, 98))
                            val issue by remember(playback) { derivedStateOf { playback.value.error to playback.value.interrupted } }
                            val actionError by vm.error.collectAsStateWithLifecycle()
                            (actionError ?: issue.first ?: if (issue.second) "Music paused for another audio activity." else null)?.let {
                                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun playerTrack(vm: MusicViewModel, playback: State<MusicPlaybackState>): MusicTrack? {
    val restored by vm.restoredQueueTracks.collectAsStateWithLifecycle()
    val index by vm.repository.settings.map { it.queue.index }.distinctUntilChanged()
        .let { flow -> remember(vm) { flow } }.collectAsStateWithLifecycle(vm.repository.settings.value.queue.index)
    val current by remember(playback) { derivedStateOf { playback.value.current } }
    return current ?: restored.getOrNull(index)
}

@Composable
private fun TrackText(track: MusicTrack?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(track?.title ?: "Choose a track from Music", maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleMedium)
        if (track != null) Text(track.artist.ifBlank { "Artist unavailable" }, maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PlayerSeek(vm: MusicViewModel, playback: State<MusicPlaybackState>) {
    val state = playback.value
    val track = state.current
    val duration = state.duration.takeIf { it > 0 } ?: track?.duration ?: 0L
    key(track?.key) {
        PlayerSeekControl(state.queue.position, duration, duration > 0 && track != null && vm.player.engine.musicActive, vm.player::seek)
    }
}

@Composable
internal fun PlayerSeekControl(position: Long, duration: Long, enabled: Boolean, onSeek: (Float) -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    var pending by remember { mutableStateOf<Float?>(null) }
    var lastTick by remember { mutableLongStateOf(0L) }
    var lastStep by remember { mutableIntStateOf(-1) }
    val feedback = musicFeedback()
    LaunchedEffect(pending) {
        if (pending != null) { delay(850); pending = null }
    }
    LaunchedEffect(position, pending) {
        pending?.let { if (kotlin.math.abs(position - (it * duration).toLong()) < 750) pending = null }
    }
    val shown = drag ?: pending ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Column(Modifier.fillMaxWidth().excludeModuleGestures().testTag("music_seek")) {
        Slider(value = shown, onValueChange = { fraction ->
            drag = fraction
            val step = (fraction * 20).toInt()
            val now = SystemClock.uptimeMillis()
            if (step != lastStep && now - lastTick >= 120) {
                lastTick = now
                lastStep = step
                feedback(HapticFeedbackType.TextHandleMove)
            }
        }, onValueChangeFinished = {
            drag?.let { fraction -> pending = fraction; onSeek(fraction) }
            drag = null
        }, enabled = enabled,
            colors = SliderDefaults.colors(thumbColor = DefaultDesign.colors.accent, activeTrackColor = DefaultDesign.colors.accent))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clock((shown * duration).toLong()), color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
            Text(clock(duration), color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun PlayerButtons(vm: MusicViewModel, playback: State<MusicPlaybackState>, hasTrack: Boolean) {
    val queue = playerQueueSettings(vm, playback)
    val playing by remember(playback) { derivedStateOf { playback.value.phase == AudioPhase.Playing } }
    val active by remember(playback) { derivedStateOf { playback.value.current != null } }
    val feedback = musicFeedback()
    val region = Modifier
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        DefaultIconControl(VectorIcons.Shuffle, "Shuffle", { feedback(HapticFeedbackType.TextHandleMove); vm.player.shuffle() },
            region, enabled = hasTrack, emphasized = queue.first)
        DefaultIconControl(VectorIcons.Previous, "Previous", { feedback(HapticFeedbackType.TextHandleMove); vm.player.next(true) }, region, enabled = active)
        DefaultIconControl(if (playing) VectorIcons.Pause else VectorIcons.Play,
            if (playing) "Pause" else "Play", { feedback(HapticFeedbackType.TextHandleMove); vm.player.toggle() },
            region, enabled = hasTrack, emphasized = true)
        DefaultIconControl(VectorIcons.Next, "Next", { feedback(HapticFeedbackType.TextHandleMove); vm.player.next() }, region, enabled = active)
        DefaultIconControl(if (queue.second == com.vector.core.music.MusicRepeat.One) MaterialSymbols.RepeatOne else MaterialSymbols.Repeat, "Repeat ${queue.second.name.lowercase()}", {
            feedback(HapticFeedbackType.TextHandleMove); vm.player.repeat()
        }, region, enabled = hasTrack, emphasized = queue.second.ordinal != 0)
    }
}

@Composable
private fun QueueActions(vm: MusicViewModel, playback: State<MusicPlaybackState>, openQueue: () -> Unit, modifier: Modifier = Modifier) {
    val speed = playerQueueSettings(vm, playback).third
    val feedback = musicFeedback()
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DefaultAction("Speed ${speed}×", {
            feedback(HapticFeedbackType.TextHandleMove)
            val speeds = listOf(.75f, 1f, 1.25f, 1.5f, 2f)
            vm.player.speed(speeds[(speeds.indexOf(speed) + 1) % speeds.size])
        }, Modifier.weight(1f), animateTone = true)
        DefaultAction("Queue", { feedback(HapticFeedbackType.TextHandleMove); openQueue() },
            Modifier.weight(1f), animateTone = true)
    }
}

@Composable
private fun playerQueueSettings(vm: MusicViewModel, playback: State<MusicPlaybackState>): Triple<Boolean, com.vector.core.music.MusicRepeat, Float> {
    val active by remember(playback) { derivedStateOf { playback.value.tracks.isNotEmpty() } }
    if (active) {
        val values by remember(playback) { derivedStateOf { playback.value.queue.let { Triple(it.shuffle, it.repeat, it.speed) } } }
        return values
    }
    val settings = remember(vm) { vm.repository.settings.map { it.queue.let { queue -> Triple(queue.shuffle, queue.repeat, queue.speed) } }.distinctUntilChanged() }
    val values by settings.collectAsStateWithLifecycle(vm.repository.settings.value.queue.let { Triple(it.shuffle, it.repeat, it.speed) })
    return values
}

@Composable
private fun ColumnScope.PlayerQueue(vm: MusicViewModel, playback: State<MusicPlaybackState>) {
    val restored by vm.restoredQueueTracks.collectAsStateWithLifecycle()
    val tracks by remember(playback) { derivedStateOf { playback.value.tracks } }
    val active by remember(playback) { derivedStateOf { playback.value.current?.key } }
    val items = tracks.ifEmpty { restored }
    val feedback = musicFeedback()
    LazyColumn(Modifier.weight(1f).testTag("player_queue")) {
        itemsIndexed(items, key = { _, item -> item.key }) { index, item ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TrackText(item, Modifier.weight(1f).clickable { if (active != item.key) vm.player.select(item.key, items) })
                DefaultAction("↑", {
                    feedback(HapticFeedbackType.TextHandleMove); vm.player.moveByKey(item.key, items[index - 1].key)
                }, enabled = index > 0, compact = true)
                DefaultAction("↓", {
                    feedback(HapticFeedbackType.TextHandleMove); vm.player.moveByKey(item.key, items[index + 1].key)
                }, enabled = index < items.lastIndex, compact = true)
            }
        }
    }
}

@Composable
private fun musicFeedback(): (HapticFeedbackType) -> Unit {
    val enabled = LocalAppearance.current.haptics
    val haptic = LocalHapticFeedback.current
    return { if (enabled) haptic.performHapticFeedback(it) }
}

private fun Modifier.playerReveal(motion: MenuMotion, strength: Float, start: Int): Modifier = graphicsLayer {
    val remaining = (1f - VectorMotionSpec.menuCascadePhase(motion.progress, start, 320)) * strength
    alpha = 1f - remaining
    translationY = 18.dp.toPx() * remaining
    compositingStrategy = CompositingStrategy.ModulateAlpha
}

private fun Modifier.playerCollapseGesture(enabled: Boolean, motion: MenuMotion, close: () -> Unit): Modifier = composed {
    val latest by rememberUpdatedState(close)
    pointerInput(enabled, motion) {
        if (!enabled) return@pointerInput
        val tracker = VelocityTracker()
        detectVerticalDragGestures(
            onDragStart = { tracker.resetTracking(); motion.startDrag() },
            onVerticalDrag = { change, amount ->
                tracker.addPosition(change.uptimeMillis, change.position)
                motion.drag(-amount / (size.height * 1.3f).coerceAtLeast(100f))
            },
            onDragCancel = motion::cancelDrag,
            onDragEnd = {
                if (motion.finishDrag(-tracker.calculateVelocity().y / (size.height * 1.3f).coerceAtLeast(100f))) latest()
            },
        )
    }
}

