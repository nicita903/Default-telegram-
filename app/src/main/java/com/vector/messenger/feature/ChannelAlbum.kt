package com.vector.messenger.feature

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.vector.messenger.design.DefaultDesign
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import com.vector.messenger.design.VectorMotionSpec
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import com.vector.messenger.design.MediaOverlayPalette
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.vector.core.ConversationRow
import com.vector.core.Message
import com.vector.core.media.MediaItem
import com.vector.core.media.MediaKind
import com.vector.messenger.design.MessageBubbleMetrics
import com.vector.messenger.feature.media.MediaAttachmentView
import com.vector.messenger.feature.media.MediaViewModel

@Composable
internal fun ChannelAlbum(
    row: ConversationRow,
    media: Map<Long, MediaItem>,
    viewModel: MediaViewModel,
    selection: MessageSelection,
    liftedMessage: Long?,
    onOpen: (Long) -> Unit,
    onSelect: (Long) -> Boolean,
    onControl: (Long, () -> Rect?) -> Unit,
    metadata: @Composable (Message, (@Composable ((@Composable () -> Unit)?) -> Unit)?) -> Unit,
) {
    val outgoing = row.newest.outgoing
    val details = row.messages.filter {
        it.text.isNotBlank() || it.reactions.isNotEmpty() || it.reaction != null ||
            it.forwarded || it.channelPost?.pinned == true
    }
    val primary = details.firstOrNull { it.text.isNotBlank() } ?: details.firstOrNull()
        ?: row.messages.firstOrNull { it.replyTo != null } ?: row.newest
    val extra = details.filterNot { it.id == primary.id }
    Row(Modifier.fillMaxWidth(),
        horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start) {
        Column(horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start) {
            extra.filter { it.captionAboveMedia }.forEach { post -> key(post.id) { metadata(post, null) } }
            metadata(primary) { timestamp ->
                AlbumRoll(row, media, viewModel, selection, liftedMessage, onOpen, onSelect, onControl, timestamp)
            }
            extra.filterNot { it.captionAboveMedia }.forEach { post -> key(post.id) { metadata(post, null) } }
        }
    }
}

@Composable
private fun AlbumMosaic(
    row: ConversationRow, media: Map<Long, MediaItem>, viewModel: MediaViewModel,
    selection: MessageSelection, liftedMessage: Long?, onOpen: (Long) -> Unit,
    onSelect: (Long) -> Boolean, onControl: (Long, () -> Rect?) -> Unit,
) {
    val ratios = remember(row.messages) {
        row.messages.map { post ->
            post.media?.let { if (it.height > 0) it.width.toFloat() / it.height else 1f } ?: 1f
        }
    }
    Layout(modifier = Modifier.fillMaxWidth(), content = {
        row.messages.forEach { post ->
            key(post.id) {
                AlbumTile(post, media[post.id], viewModel, selection, liftedMessage, onOpen, onSelect, onControl)
            }
        }
    }) { children, constraints ->
        val cells = albumLayout(ratios, constraints.maxWidth, 2.dp.roundToPx())
        val tiles = children.mapIndexed { i, child ->
            val cell = cells[i]
            child.measure(Constraints.fixed(cell.width, cell.height))
        }
        layout(constraints.maxWidth, cells.last().let { it.y + it.height }) {
            tiles.forEachIndexed { i, tile -> tile.placeRelative(cells[i].x, cells[i].y) }
        }
    }
}

@Composable
private fun AlbumTile(
    post: Message, item: MediaItem?, viewModel: MediaViewModel, selection: MessageSelection,
    liftedMessage: Long?, onOpen: (Long) -> Unit, onSelect: (Long) -> Boolean,
    onControl: (Long, () -> Rect?) -> Unit,
) {
    if (item == null) Spacer(Modifier.fillMaxSize()) else {
        val pressure = rememberMessagePressure(post.id)
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val appearance = LocalAppearance.current
        val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.97f, appearance) else 1f,
            VectorMotionSpec.press(pressed, appearance), label = "Album tile press")
        val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
        DisposableEffect(coordinates) { onDispose { coordinates[0] = null } }
        Box(Modifier.fillMaxSize()
            .onGloballyPositioned { coordinates[0] = it }
            .graphicsLayer {
                alpha = if (liftedMessage == post.id) 0f else 1f
                scaleX = scale.value
                scaleY = scaleX
            }
            .messagePressGestures(post.id, selection, pressure,
                positionInWindow = { point -> coordinates[0]?.takeIf { it.isAttached }?.localToWindow(point) ?: point },
                onControl = { onControl(post.id) { coordinates[0]?.takeIf { it.isAttached }?.boundsInWindow() } },
                onSelect = { onSelect(post.id) })
            .messagePressureVisual(pressure, RectangleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = !selection.active, onClickLabel =
                if (item.media.kind == MediaKind.Video) "Play video" else "View photo") { onOpen(post.id) }
            .testTag("channel_album_item_${post.id}")) {
            MediaAttachmentView(item, viewModel, { if (!selection.active) onOpen(post.id) },
                post.delivery, {}, {}, false, albumTile = Modifier.fillMaxSize())
            if (selection.active) Box(Modifier.matchParentSize()) {
                MessageSelectionHighlight(post.id, selection)
            }
        }
    }
}

internal fun channelCommentLabel(count: Int): String = when (count) {
    0 -> "Comments"
    1 -> "1 comment"
    else -> "$count comments"
}

@Composable
private fun AlbumRoll(
    row: ConversationRow, media: Map<Long, MediaItem>, viewModel: MediaViewModel,
    selection: MessageSelection, liftedMessage: Long?, onOpen: (Long) -> Unit,
    onSelect: (Long) -> Boolean, onControl: (Long, () -> Rect?) -> Unit,
    timestamp: (@Composable () -> Unit)?,
) {
    val posts = row.messages
    val pager = rememberPagerState { posts.size }
    var expanded by rememberSaveable(row.newest.mediaAlbumId) { mutableStateOf(false) }
    val grid = expanded || (selection.active && posts.any { selection.contains(it.id) })
    val appearance = LocalAppearance.current
    val motion = VectorMotionSpec.strength(appearance)
    val scope = rememberCoroutineScope()
    val index = pager.currentPage.coerceIn(posts.indices)
    val cover = posts.first().media
    val ratio = albumCoverRatio(cover?.width ?: 0, cover?.height ?: 0)
    Column(Modifier.widthIn(max = MessageBubbleMetrics.mediaMaxWidth).fillMaxWidth()
        .animateContentSize(VectorMotionSpec.transition(appearance))
        .testTag("channel_album_${row.newest.id}")) {
        Box(Modifier.fillMaxWidth()) {
            if (grid) {
                AlbumMosaic(row, media, viewModel, selection, liftedMessage, onOpen, onSelect, onControl)
            } else {
                HorizontalPager(pager, Modifier.fillMaxWidth().aspectRatio(ratio),
                    key = { posts[it].id }, pageSpacing = 2.dp) { page ->
                    val post = posts[page]
                    Box(Modifier.fillMaxSize().graphicsLayer {
                        val offset = abs(pager.currentPage - page + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                        alpha = 1f - .22f * offset * motion
                        scaleX = 1f - .035f * offset * motion
                        scaleY = scaleX
                    }) {
                        AlbumTile(post, media[post.id], viewModel, selection, liftedMessage, onOpen, onSelect, onControl)
                    }
                }
            }
            if (!selection.active) Box(Modifier.align(Alignment.TopEnd)
                .clickable(onClickLabel = if (grid) "Show photo roll" else "Show all photos") { expanded = !expanded }
                .padding(9.dp).heightIn(min = 30.dp)
                .background(Color.Black.copy(alpha = .58f), RoundedCornerShape(50))
                .padding(horizontal = 11.dp), contentAlignment = Alignment.Center) {
                Text(if (grid) "Roll" else "${index + 1} / ${posts.size}", color = Color.White,
                    style = MaterialTheme.typography.labelMedium)
            }
            if (timestamp != null) Box(Modifier.align(Alignment.BottomEnd).padding(6.dp)
                .background(Color.Black.copy(alpha = .56f), RoundedCornerShape(50))
                .padding(horizontal = 7.dp, vertical = 2.dp)) {
                MediaOverlayPalette { timestamp() }
            }
        }
        if (!grid) {
            val scroll = rememberScrollState()
            val step = with(LocalDensity.current) { 48.dp.roundToPx() }
            LaunchedEffect(index, scroll.maxValue, step, posts.size) {
                if (scroll.maxValue != Int.MAX_VALUE) {
                    val target = albumStripOffset(index, posts.size, step, scroll.maxValue)
                    if (motion == 0f) scroll.scrollTo(target) else scroll.animateScrollTo(target, VectorMotionSpec.transition(appearance))
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 6.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.Center) {
                posts.forEachIndexed { i, post -> key(post.id) {
                    val selectedPage = index == i
                    val shape = RoundedCornerShape(10.dp)
                    val stroke = DefaultDesign.colors.accent
                    Box(Modifier.size(48.dp).semantics { selected = selectedPage }
                        .clickable(onClickLabel = "Show item ${i + 1} of ${posts.size}") {
                            scope.launch {
                                if (motion == 0f) pager.scrollToPage(i)
                                else pager.animateScrollToPage(i, animationSpec = VectorMotionSpec.transition(appearance))
                            }
                        }.padding(2.dp)
                        .then(if (selectedPage) Modifier.border(2.dp, stroke, shape) else Modifier)
                        .padding(3.dp).graphicsLayer {
                            val distance = abs(pager.currentPage - i + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                            alpha = 1f - .32f * distance
                            scaleX = 1f - .08f * distance * motion
                            scaleY = scaleX
                        }.clip(RoundedCornerShape(7.dp)).background(DefaultDesign.colors.raised)) {
                        media[post.id]?.let { item ->
                            MediaAttachmentView(item, viewModel, {}, post.delivery, {}, {}, false,
                                albumTile = Modifier.fillMaxSize(), stripPreview = true)
                        }
                    }
                } }
            }
        }
    }
}
