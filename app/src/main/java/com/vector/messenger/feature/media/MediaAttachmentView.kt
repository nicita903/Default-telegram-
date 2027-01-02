package com.vector.messenger.feature.media

import androidx.compose.foundation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.RectangleShape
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
    statusOverlay: (@Composable () -> Unit)? = null, albumTile: Modifier? = null, stripPreview: Boolean = false) {
    val state by remember(viewModel, item.media.file.id, item.media.thumbnail?.id) { viewModel.observe(item) }
        .collectAsStateWithLifecycle(initialValue = MediaPresentation())
    val file = state.file
    val thumb = item.media.thumbnail
    val thumbnail = state.thumbnail?.takeIf { it.complete && it.path != null }
    val original = file?.takeIf { item.media.kind == MediaKind.Photo && it.complete && it.path != null }
    val preview = if (stripPreview) thumbnail ?: original else original ?: thumbnail
    LaunchedEffect(state.session, item.media.file.id, thumb?.id, item.media.file.complete, stripPreview, albumTile != null, delivery) {
        if (thumb != null) viewModel.preview(item.copy(media = item.media.copy(file = thumb, thumbnail = null)))
        // Completed originals are validated/reused without triggering full-size auto-downloads.
        if (item.media.file.complete) viewModel.preview(item)
        else if (!stripPreview && (albumTile == null || item.media.kind == MediaKind.Photo) &&
            delivery !in listOf(Delivery.Sending, Delivery.Failed)) viewModel.automatic(item)
    }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val screen = LocalConfiguration.current
    val target = if (stripPreview) 144 else if (original == null) 640 else {
        val width = minOf(screen.screenWidthDp.toFloat(), MessageBubbleMetrics.mediaMaxWidth.value)
        val height = minOf(screen.screenHeightDp * .55f, 400f)
        val pixels = maxOf(width, height) * density
        val cap = if (useLightweightEffects()) 1080 else 1600
        (kotlin.math.ceil(pixels / 128f).toInt() * 128).coerceIn(640, cap)
    }
    val image by key(state.session, item.media.file.id) {
        produceState<DecodedMediaImage?>(null, preview?.path, target) {
            // Keep the thumbnail visible while the original decodes.
            val path = preview?.path
            if (path == null) value = null
            else MediaImages.load(path, target, state.session)?.let { value = it }
        }
    }
    if (stripPreview) {
        image?.bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (item.media.kind == MediaKind.Video) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                DesignIcon(VectorIcons.Play, "Video", Modifier.size(18.dp)
                    .background(Color.Black.copy(alpha = .42f), androidx.compose.foundation.shape.CircleShape)
                    .padding(4.dp), tint = Color.White)
            }
        } else if (image == null) {
            DesignIcon(MaterialSymbols.PhotoLibrary, "Photo", Modifier.fillMaxSize().padding(9.dp), tint = DefaultDesign.colors.secondary)
        }
        return
    }
    if (item.media.kind in listOf(MediaKind.Photo, MediaKind.Video)) {
        val transfer = file ?: item.media.file.copy(path = null)
        Column {
            ConversationMediaTile(item.media.width, item.media.height, image?.bitmap, item.media.name,
                item.media.kind == MediaKind.Video, item.media.duration.toInt(), onOpen, statusOverlay, albumTile) {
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
                    DefaultIconControl(MaterialSymbols.Close, if (delivery == Delivery.Failed) "Remove failed photo" else "Cancel photo upload",
                        onCancelUpload, Modifier.align(Alignment.TopEnd), quiet = true)
                } else if (file?.active == true) {
                    LinearProgressIndicator(progress = { file.progress }, Modifier.align(Alignment.BottomCenter).fillMaxWidth(), color = DefaultDesign.colors.accent)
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



@Composable
internal fun ConversationMediaTile(width: Int, height: Int, bitmap: android.graphics.Bitmap?, name: String,
    video: Boolean, duration: Int?, onOpen: () -> Unit, statusOverlay: (@Composable () -> Unit)? = null,
    albumTile: Modifier? = null, controls: @Composable BoxScope.() -> Unit = {}) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * .55f).coerceIn(160f, 400f)
    val corners = when (LocalAppearance.current.bubbleCorners) { 0 -> 6.dp; 3 -> 8.dp; 4 -> 12.dp; else -> 10.dp }
    BoxWithConstraints(Modifier.widthIn(max = MessageBubbleMetrics.mediaMaxWidth)) {
        val fitted = fitConversationMedia(width, height, maxWidth.value, maxHeight)
        Box((albumTile ?: Modifier.size(fitted.width.dp, fitted.height.dp)).clip(if (albumTile == null) RoundedCornerShape(corners) else RectangleShape).background(DefaultDesign.colors.raised)
            .then(if (albumTile != null) Modifier else Modifier.clickable(
                onClickLabel = if (video) "Play video" else "View photo", onClick = onOpen)),
            contentAlignment = Alignment.Center) {
            if (albumTile == null) {
                bitmap?.let { Image(it.asImageBitmap(), name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium) }
            } else {
                val appearance = LocalAppearance.current
                val strength = VectorMotionSpec.strength(appearance)
                val reveal = animateFloatAsState(if (bitmap == null) 0f else 1f,
                    VectorMotionSpec.transition(appearance), label = "Album preview")
                if (bitmap != null) Image(bitmap.asImageBitmap(), name, Modifier.fillMaxSize().graphicsLayer {
                    alpha = reveal.value
                    scaleX = 1f + .035f * strength * (1f - reveal.value)
                    scaleY = scaleX
                }, contentScale = ContentScale.Crop, filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium)
            }
            if (video) {
                DesignIcon(VectorIcons.Play, "Play video", Modifier.size(40.dp).background(Color.Black.copy(alpha = .4f), androidx.compose.foundation.shape.CircleShape).padding(10.dp), tint = Color.White)
                if (duration != null) Text("${duration / 60}:${(duration % 60).toString().padStart(2, '0')}", Modifier.align(Alignment.TopStart).padding(6.dp).background(Color.Black.copy(alpha = .5f), RoundedCornerShape(4.dp)).padding(4.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
            } else if (bitmap == null && albumTile != null) {
                DesignIcon(MaterialSymbols.PhotoLibrary, "Photo", Modifier.size(20.dp), tint = DefaultDesign.colors.secondary)
            } else if (bitmap == null) Text("Photo · tap to view", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
            if (statusOverlay != null) Box(Modifier.align(Alignment.BottomEnd).padding(5.dp).background(Color.Black.copy(alpha = .55f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 2.dp)) {
                MediaOverlayPalette { statusOverlay() }
            }
            controls()
        }
    }
}
