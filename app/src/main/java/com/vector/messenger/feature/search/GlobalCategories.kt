package com.vector.messenger.feature.search

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import kotlin.math.roundToInt

internal fun GlobalCategory.icon() = when (this) {
    GlobalCategory.All -> MaterialSymbols.Tune
    GlobalCategory.People -> MaterialSymbols.Person
    GlobalCategory.Messages -> MaterialSymbols.Chat
    GlobalCategory.Media -> MaterialSymbols.PhotoLibrary
    GlobalCategory.Files -> MaterialSymbols.Description
    GlobalCategory.Music -> MaterialSymbols.MusicNote
    GlobalCategory.Groups -> MaterialSymbols.Group
    GlobalCategory.Channels -> MaterialSymbols.Campaign
    GlobalCategory.Links -> MaterialSymbols.Link
    GlobalCategory.Voice -> MaterialSymbols.Mic
}

private data class TabBounds(val center: Float, val width: Int)

@Composable
internal fun GlobalCategories(active: GlobalCategory, choose: (GlobalCategory) -> Unit) {
    val settings = LocalAppearance.current
    val colors = DefaultDesign.colors
    val duration = VectorMotionSpec.duration(260, settings)
    val strength = VectorMotionSpec.strength(settings)
    val scroll = rememberScrollState()
    val tick = rememberLightTick()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var viewport by remember { mutableIntStateOf(0) }
    val bounds = remember(rtl) { mutableStateMapOf<GlobalCategory, TabBounds>() }
    val selectedTab = bounds[active]
    LaunchedEffect(selectedTab, viewport, rtl) {
        if (selectedTab == null || viewport == 0) return@LaunchedEffect
        val fromLeft = (selectedTab.center - viewport / 2f).roundToInt()
        val target = (if (rtl) scroll.maxValue - fromLeft else fromLeft).coerceIn(0, scroll.maxValue)
        if (duration == 0) scroll.scrollTo(target)
        else scroll.animateScrollTo(target, tween(duration, easing = TravelEase))
    }
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).onSizeChanged { viewport = it.width }
        .horizontalScroll(scroll).testTag("global_categories")) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Spacer(Modifier.width(8.dp))
            GlobalCategory.entries.forEach { tab ->
                val chosen = tab == active
                val tint by animateColorAsState(if (chosen) colors.accent else colors.secondary,
                    VectorMotionSpec.feedback(settings), label = "Category tint")
                val emphasis = animateFloatAsState(if (chosen) 1f else 0f,
                    tween(VectorMotionSpec.duration(190, settings), easing = TravelEase), label = "Tab lift")
                Column(Modifier.onPlaced { position ->
                    val width = position.size.width
                    bounds[tab] = TabBounds(position.positionInParent().x + width / 2f, width)
                }.widthIn(min = 48.dp).heightIn(min = 54.dp)
                    .clip(RoundedCornerShape(14.dp)).semantics { selected = chosen }
                    .clickable(role = Role.Tab) { if (!chosen) { tick(); choose(tab) } }
                    .testTag("global_${tab.name}").padding(horizontal = 5.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DesignIcon(tab.icon(), null, Modifier.size(18.dp).graphicsLayer {
                        translationY = -1.dp.toPx() * strength * emphasis.value
                        scaleX = 1f + .06f * strength * emphasis.value
                        scaleY = scaleX
                    }, tint = tint)
                    Text(tab.name, color = tint, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
        }
        // Keep the indicator in the row's coordinate space so it follows finger-driven scrolling.
        if (selectedTab != null) {
            val center = animateFloatAsState(selectedTab.center, tween(duration, easing = TravelEase), label = "Tab center")
            val width = animateFloatAsState(selectedTab.width / 2f, tween(duration, easing = TravelEase), label = "Tab width")
            Spacer(Modifier.align(if (rtl) Alignment.BottomEnd else Alignment.BottomStart)
                .absoluteOffset { IntOffset((center.value - 15.dp.toPx()).roundToInt(), 0) }
                .size(30.dp, 3.dp).graphicsLayer { scaleX = width.value / 30.dp.toPx() }
                .background(colors.accent, RoundedCornerShape(50)))
        }
    }
}
