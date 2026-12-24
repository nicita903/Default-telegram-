package com.vector.messenger.feature

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vector.core.MessageReaction
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.VectorMotionSpec

/** Measured separately so the strip never changes line breaks or the timestamp position. */
@Composable
internal fun FloatingReactions(
    reactions: List<MessageReaction>,
    outgoing: Boolean,
    enabled: Boolean,
    onReaction: (String) -> Unit,
) {
    val appearance = LocalAppearance.current
    val colors = DefaultDesign.colors
    val edge = if (outgoing) Alignment.End else Alignment.Start
    val shape = RoundedCornerShape(19.dp)
    // Retain the last chips only while the final reaction fades away.
    var previous by remember { mutableStateOf(reactions) }
    if (reactions.isNotEmpty() && previous != reactions) SideEffect { previous = reactions }
    val shown = reactions.ifEmpty { previous }
    AnimatedVisibility(
        visible = reactions.isNotEmpty(),
        enter = expandVertically(VectorMotionSpec.transition(appearance), expandFrom = Alignment.Top) +
            fadeIn(VectorMotionSpec.transition(appearance)) +
            scaleIn(VectorMotionSpec.transition(appearance), initialScale = VectorMotionSpec.pressScale(.9f, appearance)),
        exit = shrinkVertically(VectorMotionSpec.exit(appearance), shrinkTowards = Alignment.Top) +
            fadeOut(VectorMotionSpec.exit(appearance)),
    ) {
        FlowRow(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 0.dp)
                .shadow(3.dp, shape, clip = false)
                .background(colors.raised, shape)
                .border(1.dp, colors.text.copy(alpha = .09f), shape)
                .animateContentSize(VectorMotionSpec.transition(appearance))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp, edge),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            shown.forEach { reaction ->
                key(reaction.emoji) {
                    FloatingReactionChip(reaction, enabled && reactions.isNotEmpty(), onReaction)
                }
            }
        }
    }
}

@Composable
private fun FloatingReactionChip(
    reaction: MessageReaction, enabled: Boolean, onReaction: (String) -> Unit,
) {
    val appearance = LocalAppearance.current
    val colors = DefaultDesign.colors
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill by animateColorAsState(
        if (reaction.chosen) colors.accent.copy(alpha = if (colors.isWhite) .17f else .34f)
        else Color.Transparent, VectorMotionSpec.transition(appearance), label = "Reaction tint",
    )
    val press = androidx.compose.animation.core.animateFloatAsState(
        if (pressed) VectorMotionSpec.pressScale(.92f, appearance) else 1f,
        VectorMotionSpec.press(pressed, appearance), label = "Reaction press",
    )
    val bounce = remember { Animatable(1f) }
    var wasChosen by remember { mutableStateOf(reaction.chosen) }
    LaunchedEffect(reaction.chosen) {
        val added = !wasChosen && reaction.chosen
        wasChosen = reaction.chosen
        if (added) bounce.animateTo(1f + .18f * VectorMotionSpec.strength(appearance),
            tween(VectorMotionSpec.duration(100, appearance)))
        if (bounce.value != 1f) bounce.animateTo(1f, VectorMotionSpec.settle(appearance))
    }
    Row(
        Modifier.heightIn(min = 30.dp).graphicsLayer { scaleX = press.value; scaleY = scaleX }
            .background(fill, RoundedCornerShape(50))
            .clickable(
                interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button,
                onClickLabel = if (reaction.chosen) "Remove ${reaction.emoji} reaction" else "React ${reaction.emoji}",
            ) {
                if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onReaction(reaction.emoji)
            }
            .semantics { selected = reaction.chosen }
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(reaction.emoji, Modifier.graphicsLayer {
            scaleX = bounce.value
            scaleY = scaleX
            translationY = -8.dp.toPx() * (scaleX - 1f)
        }, fontSize = 17.sp, lineHeight = 21.sp, color = colors.text)
        AnimatedContent(
            targetState = reaction.count,
            transitionSpec = {
                val direction = if (targetState > initialState) 1 else -1
                val strength = VectorMotionSpec.strength(appearance)
                (slideInVertically(VectorMotionSpec.transition(appearance)) { (it * .55f * direction * strength).toInt() } +
                    fadeIn(VectorMotionSpec.transition(appearance))) togetherWith
                    (slideOutVertically(VectorMotionSpec.exit(appearance)) { (-it * .55f * direction * strength).toInt() } +
                        fadeOut(VectorMotionSpec.exit(appearance)))
            },
            label = "Reaction count",
        ) { count ->
            Text(count.toString(), color = if (reaction.chosen) colors.text else colors.secondary,
                fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}
