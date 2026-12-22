package com.vector.messenger.feature

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.design.rememberLightTick
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.messenger.signal.AccountFilter

internal val LocalProviderFilter = compositionLocalOf { AccountFilter.All }

@Composable
internal fun ProviderCarousel(selected: AccountFilter, onSelected: (AccountFilter) -> Unit) {
    val options = AccountFilter.entries
    val settings = LocalAppearance.current
    val colors = DefaultDesign.colors
    val tick = rememberLightTick()
    val threshold = with(LocalDensity.current) { 20.dp.toPx() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val drag = remember { FloatArray(1) }
    val dragState = rememberDraggableState { drag[0] += it }

    fun select(option: AccountFilter) {
        if (option == selected) return
        tick()
        onSelected(option)
    }

    Row(Modifier.width(172.dp).height(34.dp).excludeModuleGestures().selectableGroup()
        .draggable(dragState, Orientation.Horizontal, reverseDirection = rtl,
            onDragStarted = { drag[0] = 0f },
            onDragStopped = {
                val direction = when {
                    drag[0] < -threshold -> 1
                    drag[0] > threshold -> -1
                    else -> 0
                }
                select(options[(selected.ordinal + direction).coerceIn(options.indices)])
            }),
        verticalAlignment = Alignment.CenterVertically) {
        options.forEach { option ->
            val active = option == selected
            val tint by animateColorAsState(if (active) colors.accent else colors.secondary,
                VectorMotionSpec.feedback(settings), label = "Provider label")
            val indicator by animateDpAsState(if (active) 12.dp else 3.dp,
                VectorMotionSpec.feedback(settings), label = "Provider indicator")
            Column(Modifier.weight(1f).fillMaxHeight().selectable(active, role = Role.Tab) { select(option) },
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(option.name, color = tint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                Spacer(Modifier.height(3.dp))
                Box(Modifier.size(indicator, 2.dp)
                    .background(tint.copy(alpha = if (active) 1f else .45f), DefaultDesign.controlShape))
            }
        }
    }
}
