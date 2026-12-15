package com.vector.messenger.feature.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt

internal class ContactHeaderScroll(initialHidden: Float = 0f) {
    var height by mutableIntStateOf(0)
        private set
    var hidden by mutableFloatStateOf(initialHidden)
        private set

    var expansion by mutableFloatStateOf(0f)
        private set

    fun allowExpansion(pixels: Float) {
        expansion = pixels.coerceAtLeast(0f)
        hidden = hidden.coerceAtLeast(-expansion)
    }

    fun resize(height: Int) {
        this.height = height
        hidden = hidden.coerceIn(-expansion, height.toFloat())
    }

    fun consume(delta: Float): Float {
        val next = (hidden - delta).coerceIn(-expansion, height.toFloat())
        val consumed = hidden - next
        hidden = next
        return consumed
    }
}

/**
 * The header and tabs are siblings of the pager. A bounded viewport grows as the single
 * shared header scrolls out; each pager child still owns its own vertical list position.
 */
@Composable
internal fun ContactProfileLayout(modifier: Modifier, headerScroll: ContactHeaderScroll, hasPages: Boolean, header: @Composable () -> Unit,
    categories: @Composable () -> Unit, pages: @Composable () -> Unit) {
    var viewport by remember { mutableIntStateOf(0) }
    var measured by remember { mutableIntStateOf(0) }
    if (measured > 0 && viewport > 0) {
        val limit = if (hasPages) measured else (measured - viewport).coerceAtLeast(0)
        SideEffect { headerScroll.resize(limit) }
    }
    val scrollable = rememberScrollableState(headerScroll::consume)
    val nested = remember(headerScroll) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (available.y < 0f) Offset(0f, headerScroll.consume(available.y)) else Offset.Zero

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                Offset(0f, headerScroll.consume(available.y))
        }
    }
    Layout(
        modifier = modifier.fillMaxSize().onSizeChanged { viewport = it.height }.clipToBounds().nestedScroll(nested)
            .scrollable(scrollable, Orientation.Vertical),
        content = {
            Box(Modifier.fillMaxWidth().onSizeChanged { measured = it.height }
                .testTag("contact_profile_header")) { header() }
            Box(Modifier.fillMaxWidth()) { categories() }
            Box(Modifier.fillMaxSize().background(profileCanvas())) { pages() }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val header = measurables[0].measure(Constraints(minWidth = width, maxWidth = width))
        val tabs = measurables[1].measure(Constraints(minWidth = width, maxWidth = width, maxHeight = height))
        val hidden = headerScroll.hidden.roundToInt().coerceIn(-headerScroll.expansion.roundToInt(), header.height)
        val tabsTop = header.height - hidden
        val pagesTop = tabsTop + tabs.height
        val pager = measurables[2].measure(Constraints.fixed(width, (height - pagesTop).coerceAtLeast(0)))
        layout(width, height) {
            header.placeRelative(0, -hidden)
            tabs.placeRelative(0, tabsTop, zIndex = 1f)
            pager.placeRelative(0, pagesTop)
        }
    }
}
