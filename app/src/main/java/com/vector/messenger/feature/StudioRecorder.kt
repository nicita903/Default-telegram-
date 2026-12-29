package com.vector.messenger.feature

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vector.core.audio.voiceWaveform
import com.vector.messenger.design.*
import kotlin.math.sqrt

@Composable
internal fun StudioRecorder(
    millis: Long, samples: List<Int>, locked: Boolean, paused: Boolean,
    previewMs: Long?, changing: Boolean, video: Boolean,
    cancel: () -> Unit, pause: () -> Unit, preview: () -> Unit, send: () -> Unit,
    flip: (() -> Unit)? = null,
) {
    val hand = LocalComposerHand.current
    val left = hand?.actionOnLeft == true
    val start = left != (LocalLayoutDirection.current == LayoutDirection.Rtl)
    val discard = hand?.discard ?: 0f
    val lock = hand?.lock ?: 0f
    val armed = !locked && discard >= 1f
    val settings = LocalAppearance.current
    val colors = DefaultDesign.colors
    val tick = rememberLightTick()
    val strength = VectorMotionSpec.strength(settings)
    val red = if (colors.isWhite) Color(0xFFB6223D) else Color(0xFFFF8998)
    val tint by animateColorAsState(if (armed) red else colors.accent,
        VectorMotionSpec.feedback(settings), label = "Recorder intent")
    val entrance = remember { Animatable(if (strength > 0f) 0f else 1f) }
    LaunchedEffect(Unit) {
        entrance.animateTo(1f, tween(VectorMotionSpec.duration(385, settings), easing = CubicBezierEasing(.19f, .79f, .23f, 1f)))
    }
    LaunchedEffect(armed, locked) {
        if (armed || locked) tick()
    }
    val level = if (paused) 0f else sqrt((samples.lastOrNull() ?: 0).coerceIn(0,32767) / 32767f)
    val energy = animateFloatAsState(level, VectorMotionSpec.feedback(settings), label = "Mic response")
    val bars = remember(samples, paused) { if (paused) samples else voiceWaveform(samples) }
    val position = previewMs ?: millis
    val lift = animateFloatAsState(if (armed) 1f else 0f, VectorMotionSpec.settle(settings), label = "Discard tension")
    val shape = RoundedCornerShape(settings.composer.radius?.dp ?: 27.dp)
    val matte = matteComposerBrush()
    val key = composerButtonBrush()
    val buttonShape = composerControlShape()
    val planeTint = composerPlaneTint()
    val backdrop = colors.panel.copy(alpha = if (colors.isWhite) .62f else .46f)
    val history = remember { arrayOf(bars, bars) }
    val waveformMix = remember { Animatable(1f) }
    LaunchedEffect(bars, paused, strength) {
        // Advance the sample pair before suspending, even if another reading interrupts this tween.
        history[0] = history[1]
        history[1] = bars
        if (!paused && !video && strength > 0 && history[0] != bars) {
            waveformMix.snapTo(0f)
            waveformMix.animateTo(1f, tween(72, easing = LinearEasing))
        } else waveformMix.snapTo(1f)
    }
    val hands = animateFloatAsState(if (locked) 1f else 0f,
        tween(VectorMotionSpec.duration(310, settings), easing = LinearOutSlowInEasing), label = "Lock settle")
    Column(Modifier.fillMaxWidth().graphicsLayer {
        transformOrigin = TransformOrigin(if (left) 0f else 1f, 1f)
        val pending = 1f - entrance.value
        translationX = (if (left) 1f else -1f) * discard * 6.dp.toPx() * strength
        scaleX = 1f - pending * .48f * strength - lift.value * .035f * strength
        translationY = pending * 14.dp.toPx() * strength
        scaleY = 1f - pending * .38f * strength
        alpha = (entrance.value * 3).coerceAtMost(1f)
    }.background(backdrop, shape)
        .background(matte, shape)
        .background(red.copy(alpha = discard * .13f), shape)
        .border(1.dp, (if (armed) red else colors.text).copy(alpha = .095f + discard * .38f), shape)
        .padding(horizontal = 9.dp, vertical = 7.dp)) {
        Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 6.dp).graphicsLayer {
            val reveal = ((entrance.value - .16f) / .84f).coerceIn(0f, 1f)
            alpha = reveal
            translationY = 10.dp.toPx() * strength * (1f - reveal)
        },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (start && !locked) LockHint(lock, tint)
            Box(Modifier.size(8.dp).graphicsLayer {
                scaleX = 1f + energy.value * .38f * strength
                scaleY = scaleX
            }.background(if (paused) colors.secondary else red, CircleShape))
            AnimatedContent(position / 1000, transitionSpec = {
                (slideInVertically(VectorMotionSpec.transition(settings)) { (it * .32f * strength).toInt() } +
                    fadeIn(VectorMotionSpec.transition(settings))) togetherWith
                    (slideOutVertically(VectorMotionSpec.exit(settings)) { (-it * .32f * strength).toInt() } +
                        fadeOut(VectorMotionSpec.exit(settings)))
            }, label = "Recorder seconds") { seconds ->
                Text("%d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60),
                    color = colors.text, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
            Canvas(Modifier.weight(1f).height(38.dp)) {
                if (video) {
                    val y = size.height / 2
                    drawLine(colors.secondary.copy(alpha = .25f), Offset(0f,y), Offset(size.width,y), 4.dp.toPx(), StrokeCap.Round)
                    drawLine(tint, Offset(0f,y), Offset(size.width * (millis / 60000f).coerceIn(0f,1f),y), 4.dp.toPx(), StrokeCap.Round)
                } else {
                    val count = (size.width / 4.dp.toPx()).toInt().coerceIn(1,48)
                    val step = size.width / count
                    repeat(count) { i ->
                        val index = if (paused) i * bars.size / count else bars.size - count + i
                        val current = bars.getOrNull(index) ?: 0
                        val before = history[0]
                        val prior = before.getOrNull(before.size - count + i) ?: 0
                        val mix = if (paused || strength == 0f) 1f else waveformMix.value
                        val fraction = (prior + (current - prior) * mix) / 31f
                        val height = 1.dp.toPx() + fraction * size.height * .42f
                        val x = (i + .5f) * step
                        val dim = index < 0 || (previewMs != null && i.toFloat() / count > previewMs.toFloat() / millis.coerceAtLeast(1))
                        drawLine(if (dim) colors.secondary.copy(alpha = .42f) else tint,
                            Offset(x, size.height / 2 - height), Offset(x, size.height / 2 + height),
                            2.4.dp.toPx(), StrokeCap.Round)
                    }
                }
            }
            if (locked) {
                DesignIcon(MaterialSymbols.Lock, "Recording locked", Modifier.size(16.dp), tint = tint)
                if (paused) Text(if (previewMs == null) "Paused" else "Preview", color = colors.secondary,
                    style = MaterialTheme.typography.labelSmall)
            } else if (!start) {
                LockHint(lock, tint)
            }
        }
        AnimatedContent(locked, transitionSpec = {
            (fadeIn(VectorMotionSpec.transition(settings)) +
                slideInVertically(VectorMotionSpec.transition(settings)) { (it * .28f * strength).toInt() }) togetherWith
                fadeOut(VectorMotionSpec.exit(settings))
        }, label = "Hands free") { handsFree ->
            if (!handsFree) Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) {
                Text(if (armed) "Release to delete" else if (left) "Slide right to delete" else "Slide left to delete",
                    Modifier.padding(horizontal = 52.dp).graphicsLayer {
                        alpha = if (armed) 1f else 1f - .65f * discard
                        translationX = (if (left) 1f else -1f) * 18.dp.toPx() * discard
                    },
                    style = MaterialTheme.typography.bodySmall, color = if (armed) red else colors.secondary)
                Box(Modifier.align(if (start) Alignment.CenterStart else Alignment.CenterEnd).size(48.dp)
                    .graphicsLayer {
                        translationX = (if (left) 1 else -1) * 33.dp.toPx() * discard
                        rotationZ = (if (left) 1f else -1f) * 10f * lift.value * strength
                        translationY = -18.dp.toPx() * lock
                        scaleX = 1f + energy.value * .09f * strength
                        scaleY = scaleX
                    }.padding(3.dp).clip(buttonShape).background(key)
                    .background(tint.copy(alpha = if (armed) .28f else .12f))
                    .border(1.dp, tint.copy(alpha = .35f), buttonShape), contentAlignment = Alignment.Center) {
                    Crossfade(if (armed) MaterialSymbols.Delete else if (video) VectorIcons.VideoCamera else VectorIcons.Microphone,
                        animationSpec = VectorMotionSpec.feedback(settings), label = "Discard icon") {
                        DesignIcon(it, null, Modifier.size(23.dp), tint = if (armed) red else colors.text)
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().height(56.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val keySlot = Modifier.weight(1f)
                    val previewWeight by animateFloatAsState(if (video || paused) 1f else 0f,
                        VectorMotionSpec.transition(settings), label = "Preview width")
                    @Composable fun control(icon: ImageVector, label: String, action: () -> Unit,
                        foreground: Color = colors.text, slot: Modifier = keySlot, available: Boolean = true) {
                        val source = remember(icon) { MutableInteractionSource() }
                        val pressed by source.collectIsPressedAsState()
                        val push = animateFloatAsState(
                            if (pressed) VectorMotionSpec.pressScale(.91f, settings) else 1f,
                            VectorMotionSpec.press(pressed, settings), label = "Recorder control")
                        val delay = when (icon) {
                            ComposerPlane -> 0f
                            MaterialSymbols.Delete -> .24f
                            else -> .12f
                        }
                        Box(slot.height(48.dp)
                            .clickable(interactionSource = source, indication = null, enabled = available && !changing,
                                role = Role.Button, onClickLabel = label) { tick(); action() }
                            .padding(ComposerInset)
                            .graphicsLayer {
                                val shown = ((hands.value - delay) / (1f - delay)).coerceIn(0f, 1f)
                                alpha = shown
                                translationY = (1f - shown) * 12.dp.toPx() * strength
                                scaleX = push.value * (1f - .24f * (1f - shown) * strength)
                                scaleY = scaleX
                            }.clip(buttonShape).background(key)
                            .border(1.dp, if (icon == ComposerPlane) planeTint.copy(alpha = .32f)
                                else colors.text.copy(alpha = .095f), buttonShape),
                            contentAlignment = Alignment.Center) {
                            Crossfade(icon, animationSpec = VectorMotionSpec.feedback(settings), label = "Recorder icon") {
                                DesignIcon(it, label, Modifier.size(22.dp), tint = foreground)
                            }
                        }
                    }
                    @Composable fun submit() = control(ComposerPlane, if (video) "Send video note" else "Send voice message",
                        send, foreground = planeTint)
                    @Composable fun remove() = control(MaterialSymbols.Delete, "Cancel recording", cancel, foreground = red)
                    if (start) submit() else remove()
                    if (flip != null) control(VectorIcons.Refresh, "Switch camera", flip)
                    if (previewWeight > 0f) {
                        control(if (previewMs == null) VectorIcons.Play else VectorIcons.Pause,
                            if (video) "Stop and preview" else if (previewMs == null) "Preview recording" else "Stop preview",
                            preview, slot = Modifier.weight(previewWeight).clipToBounds().graphicsLayer { alpha = previewWeight },
                            available = (video || paused) && previewWeight >= .9f)
                    }
                    control(if (!paused) VectorIcons.Pause else if (video) VectorIcons.VideoCamera else VectorIcons.Microphone,
                        if (paused) "Resume" else "Pause", pause)
                    if (start) remove() else submit()
                }
            }
        }
    }
}

@Composable
private fun LockHint(lock: Float, tint: Color) {
    Row(Modifier.graphicsLayer {
        translationY = -lock * 5.dp.toPx()
        scaleX = 1f + lock * .2f
        scaleY = scaleX
    }) {
        DesignIcon(MaterialSymbols.KeyboardArrowUp, "Slide up to lock", Modifier.size(18.dp), tint = tint)
        DesignIcon(MaterialSymbols.Lock, null, Modifier.size(18.dp), tint = tint)
    }
}
