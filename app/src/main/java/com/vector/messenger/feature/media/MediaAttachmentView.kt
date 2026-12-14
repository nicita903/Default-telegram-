package com.vector.messenger.feature.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import com.vector.core.Delivery
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.media.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.fitConversationMedia
import com.vector.messenger.feature.LocalAppearance
import androidx.compose.ui.platform.LocalConfiguration

internal fun fileSize(bytes: Long): String = when {
    bytes <= 0 -> "Size unknown"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024))
}

@Composable
fun MediaAttachmentView(item: MediaItem, viewModel: MediaViewModel, onOpen: () -> Unit) {
    MediaAttachmentView(item, viewModel, onOpen, null, {}, {}, false)
}

@Composable
fun MediaAttachmentView(item: MediaItem, viewModel: MediaViewModel, onOpen: () -> Unit,
    delivery: Delivery?, onCancelUpload: () -> Unit, onRetryUpload: () -> Unit, canRetryUpload: Boolean, retryAt: Long = 0,
    statusOverlay: (@Composable () -> Unit)? = null, albumTile: Modifier? = null) {
    val state by remember(viewModel, item.media.file.id, item.media.thumbnail?.id) { viewModel.observe(item) }
        .collectAsStateWithLifecycle(initialValue = MediaPresentation())
    val file = state.file
    val thumb = item.media.thumbnail
    val preview = file?.takeIf { item.media.kind == MediaKind.Photo && it.complete && it.path != null }
        ?: state.thumbnail?.takeIf { it.complete && it.path != null }
    LaunchedEffect(state.session, item.media.file.id, thumb?.id, item.media.file.complete) {
        if (thumb != null) viewModel.preview(item.copy(media = item.media.copy(file = thumb, thumbnail = null)))
        // Completed originals are validated/reused without triggering full-size auto-downloads.
        if (item.media.file.complete) viewModel.preview(item)
        else if ((albumTile == null || thumb == null && item.media.kind == MediaKind.Photo) &&
            delivery !in listOf(Delivery.Sending, Delivery.Failed)) viewModel.automatic(item)
    }
    val image by produceState<DecodedMediaImage?>(null, preview?.path, state.session) {
        value = preview?.path?.let { MediaImages.load(it, if (albumTile == null) 512 else 320, state.session) }
    }
    if (item.media.kind in listOf(MediaKind.Photo, MediaKind.Video)) {
        val maxHeight = (LocalConfiguration.current.screenHeightDp * .55f).coerceIn(160f, 400f)
        val corners = when (LocalAppearance.current.bubbleCorners) { 0 -> 6.dp; 3 -> 8.dp; 4 -> 12.dp; else -> 10.dp }
        val transfer = file ?: item.media.file.copy(path = null)
        Column {
        BoxWithConstraints(Modifier.widthIn(max = MessageBubbleMetrics.mediaMaxWidth)) {
            val fitted = fitConversationMedia(item.media.width, item.media.height, maxWidth.value, maxHeight)
            Box((albumTile ?: Modifier.size(fitted.width.dp, fitted.height.dp)).clip(RoundedCornerShape(corners)).background(DefaultDesign.colors.raised)
                .then(if (albumTile != null) Modifier else Modifier.clickable(
                    onClickLabel = if (item.media.kind == MediaKind.Video) "Play video" else "View photo", onClick = onOpen)),
                contentAlignment = Alignment.Center) {
                image?.let { Image(it.bitmap.asImageBitmap(), item.media.name, Modifier.fillMaxSize(), contentScale = if (albumTile == null) ContentScale.Fit else ContentScale.Crop) }
                if (item.media.kind == MediaKind.Video) {
                    DesignIcon(VectorIcons.Play, "Play video", Modifier.size(40.dp).background(Color.Black.copy(alpha = .4f), androidx.compose.foundation.shape.CircleShape).padding(10.dp), tint = Color.White)
                    Text("${item.media.duration / 60}:${(item.media.duration % 60).toString().padStart(2, '0')}", Modifier.align(Alignment.TopStart).padding(6.dp).background(Color.Black.copy(alpha = .5f), RoundedCornerShape(4.dp)).padding(4.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
                } else if (image == null) Text("Photo · tap to view", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
                if (statusOverlay != null) Box(Modifier.align(Alignment.BottomEnd).padding(5.dp).background(Color.Black.copy(alpha = .55f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 2.dp)) {
                    MediaOverlayPalette { statusOverlay() }
                }
                if (delivery == Delivery.Sending || delivery == Delivery.Failed) {
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = .72f)).padding(6.dp)) {
                        if (delivery == Delivery.Sending) {
                            val progress = if (transfer.size > 0) (transfer.uploaded.toDouble() / transfer.size).coerceIn(0.0, 1.0).toFloat() else 0f
                            LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth(), color = DefaultDesign.colors.accent)
                            Text(if (transfer.uploading) "Uploading ${(progress * 100).toInt()}%" else "Sending…",
                                color = DefaultDesign.colors.text, style = MaterialTheme.typography.labelSmall)
                        } else {
                            val retryReady by produceState(canRetryUpload && retryAt <= System.currentTimeMillis(), item.messageId, canRetryUpload, retryAt) {
                                if (canRetryUpload) {
                                    kotlinx.coroutines.delay((retryAt - System.currentTimeMillis()).coerceAtLeast(0))
                                    value = true
                                } else value = false
                            }
                            Text("Upload failed", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                            DefaultAction(if (retryReady) "Retry upload" else if (canRetryUpload) "Retry later" else "Retry unavailable", onRetryUpload, enabled = retryReady, compact = true)
                        }
                    }
                    DefaultIconControl(Icons.Default.Close, if (delivery == Delivery.Failed) "Remove failed photo" else "Cancel photo upload",
                        onCancelUpload, Modifier.align(Alignment.TopEnd), quiet = true)
                } else if (file?.active == true) {
                    LinearProgressIndicator(progress = { file.progress }, Modifier.align(Alignment.BottomCenter).fillMaxWidth(), color = DefaultDesign.colors.accent)
                }
            }
        }
        }
        return
    }
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "View ${item.media.kind.name.lowercase()}", onClick = onOpen)) {
        if (item.media.kind != MediaKind.Document) {
            Box(Modifier.fillMaxWidth().height(170.dp)
                .background(DefaultDesign.colors.raised), contentAlignment = androidx.compose.ui.Alignment.Center) {
                image?.let { Image(it.bitmap.asImageBitmap(), item.media.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                if (image == null || item.media.kind != MediaKind.Photo) Text(when (item.media.kind) {
                    MediaKind.Video -> "▶  Video"
                    MediaKind.Animation -> "▶  Animation"
                    else -> "Photo"
                }, color = DefaultDesign.colors.text)
            }
        }
        Text(item.media.name, maxLines = 2, color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium)
        Text("${fileSize(file?.size ?: item.media.file.size)} · ${item.media.mime}", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val downloading = file?.active == true
            Text(if (downloading) "${(file.progress * 100).toInt()}%" else if (file?.complete == true) "View" else "Tap to view / download",
                color = if (downloading) DefaultDesign.colors.secondary else DefaultDesign.colors.accent,
                style = MaterialTheme.typography.labelSmall, maxLines = 1)
            if (downloading) LinearProgressIndicator(progress = { file.progress }, Modifier.weight(1f), color = DefaultDesign.colors.accent)
        }
    }
}


