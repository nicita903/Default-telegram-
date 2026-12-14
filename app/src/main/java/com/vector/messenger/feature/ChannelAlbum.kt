package com.vector.messenger.feature

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.MessageBubbleMetrics
import com.vector.messenger.design.MessageGroupPosition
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
    metadata: @Composable (Message) -> Unit,
) {
    val outgoing = row.newest.outgoing
    val shape = DefaultDesign.messageShape(MessageGroupPosition.SINGLE, outgoing)
    val postsWithDetails = row.messages.filter {
        it.text.isNotBlank() || it.reactions.isNotEmpty() || it.forwarded || it.channelPost?.pinned == true
    }.ifEmpty { listOf(row.newest) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start) {
        Column(horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start) {
            postsWithDetails.filter { it.captionAboveMedia }.forEach { post ->
                key(post.id) { metadata(post) }
            }
            Column(Modifier.widthIn(max = MessageBubbleMetrics.mediaMaxWidth).fillMaxWidth()
                .clip(shape).testTag("channel_album_${row.newest.id}"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                row.messages.chunked(2).forEach { pair ->
                    key(pair.first().id) {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            pair.forEach { post ->
                                key(post.id) {
                                    val item = media[post.id]
                                    if (item != null) {
                                        val ratio = (item.media.width.toFloat() / item.media.height.coerceAtLeast(1)).coerceIn(.7f, 1.65f)
                                        val pressure = rememberMessagePressure(post.id)
                                        val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
                                        DisposableEffect(coordinates) { onDispose { coordinates[0] = null } }
                                        Box(Modifier.weight(ratio).height(if (pair.size == 1) 146.dp else 126.dp)
                                            .onGloballyPositioned { coordinates[0] = it }
                                            .graphicsLayer { alpha = if (liftedMessage == post.id) 0f else 1f }
                                            .messagePressGestures(post.id, selection, pressure,
                                                positionInWindow = { point -> coordinates[0]?.takeIf { it.isAttached }?.localToWindow(point) ?: point },
                                                onControl = { onControl(post.id) { coordinates[0]?.takeIf { it.isAttached }?.boundsInWindow() } },
                                                onSelect = { onSelect(post.id) })
                                            .messagePressureVisual(pressure, shape)
                                            .clickable(enabled = !selection.active, onClickLabel =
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
                            }
                        }
                    }
                }
            }
            postsWithDetails.filterNot { it.captionAboveMedia }.forEach { post ->
                key(post.id) { metadata(post) }
            }
        }
    }
}

internal fun channelCommentLabel(count: Int): String = when (count) {
    0 -> "Comments"
    1 -> "1 comment"
    else -> "$count comments"
}
