package com.vector.messenger.feature.media

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Delivery
import com.vector.core.media.DownloadPhase
import com.vector.core.media.MediaItem
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance

private val documentPreviewSize = 42.dp

@Composable
internal fun DocumentBadge(format: DocumentFormat, small: Boolean = false) {
    val colors = DefaultDesign.colors
    Box(Modifier.size(if (small) 30.dp else documentPreviewSize).clip(RoundedCornerShape(8.dp))
        .background(colors.accent.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
        Text(format.badge, color = colors.accent, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun rememberDocumentTransfer(item: MediaItem, viewModel: MediaViewModel?): DocumentTransfer {
    val initial = remember(item.media.file) { documentTransfer(item.media.file) }
    if (viewModel == null) return initial
    val transfer by remember(viewModel, item) { viewModel.observeDocument(item) }.collectAsStateWithLifecycle(initial)
    return transfer
}

@Composable
internal fun DocumentMessage(item: MediaItem, viewModel: MediaViewModel?, delivery: Delivery,
    interactive: Boolean, visible: Boolean, onTransferAction: (DocumentTransfer) -> Unit, onCancelUpload: () -> Unit,
    canRetryUpload: Boolean, retryAt: Long, onRetryUpload: () -> Unit) {
    val transfer = rememberDocumentTransfer(item, viewModel)
    val colors = DefaultDesign.colors
    val format = remember(item.media.name, item.media.mime) { DocumentFormat.of(item.media.name, item.media.mime) }
    val type = remember(item.media.name, format) { DocumentFormat.extension(item.media.name).ifEmpty { format.label } }
    val percent = when {
        delivery == Delivery.Sending && transfer.uploading -> transfer.uploaded
        transfer.phase == DownloadPhase.Downloading -> transfer.percent
        else -> null
    }
    val status = when {
        delivery == Delivery.Sending -> if (percent == null) "Sending…" else "Uploading $percent%"
        delivery == Delivery.Failed -> "Upload failed"
        transfer.phase == DownloadPhase.Queued -> "Queued"
        transfer.phase == DownloadPhase.Downloading -> "Downloading ${transfer.percent}%"
        transfer.phase == DownloadPhase.Paused -> "Canceled · Resume"
        transfer.phase == DownloadPhase.Failed -> "Download failed · Retry"
        transfer.phase == DownloadPhase.Complete -> when {
            !item.exportAllowed -> "Downloaded · Restricted"
            format == DocumentFormat.Apk -> "Install"
            else -> "Downloaded"
        }
        transfer.canDownload -> "Download"
        else -> "Unavailable"
    }
    val canTap = interactive && delivery !in setOf(Delivery.Sending, Delivery.Failed) &&
        (transfer.canDownload || transfer.phase == DownloadPhase.Complete && item.exportAllowed)
    Column(Modifier.widthIn(min = 175.dp, max = 260.dp)) {
        DocumentRow(item.media.name, type, transfer.bytes.takeIf { it > 0 } ?: item.media.file.size,
            status, percent, visible, delivery == Delivery.Failed, if (canTap) ({ onTransferAction(transfer) }) else null) {
            DocumentPreview(item, viewModel, visible, format)
        }
        if (interactive && delivery in setOf(Delivery.Sending, Delivery.Failed)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (delivery == Delivery.Failed && canRetryUpload) {
                    val retryReady by produceState(retryAt <= System.currentTimeMillis(), retryAt) {
                        kotlinx.coroutines.delay((retryAt - System.currentTimeMillis()).coerceAtLeast(0))
                        value = true
                    }
                    DefaultAction("Retry", onRetryUpload, enabled = retryReady, compact = true)
                }
                DefaultAction(if (delivery == Delivery.Sending) "Cancel upload" else "Remove failed upload",
                    onCancelUpload, compact = true)
            }
        }
    }
}

@Composable
private fun DocumentPreview(item: MediaItem, model: MediaViewModel?, visible: Boolean, format: DocumentFormat) {
    val source = item.media
    val ext = DocumentFormat.extension(source.name)
    val video = source.mime.startsWith("video/") || ext in setOf("MP4", "WEBM", "MOV", "M4V", "MKV", "AVI")
    val photo = source.mime.startsWith("image/") || ext in setOf("JPG", "JPEG", "PNG", "WEBP", "GIF", "HEIC", "AVIF")
    if (!visible || model == null || source.spoiler || (!video && !photo && source.thumbnail == null)) {
        DocumentBadge(format)
        return
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val state by remember(model, item) { model.observe(item) }.collectAsStateWithLifecycle(MediaPresentation())
    val thumb = state.thumbnail ?: source.thumbnail
    val full = (state.file ?: source.file).takeIf { it.complete }?.path
    LaunchedEffect(model, source.thumbnail?.id, state.session) {
        source.thumbnail?.takeIf { it.id != source.file.id && !it.complete }?.let {
            model.preview(item.copy(media = source.copy(file = it, thumbnail = null)))
        }
    }
    key(state.session, source.file.id) {
        val image by produceState<DecodedMediaImage?>(null, thumb?.path, full) {
            value = thumb?.path?.let { MediaImages.load(it, 144, state.session) }
                ?: full?.let { path ->
                    when {
                        video -> MediaImages.loadVideoUri(context, android.net.Uri.fromFile(java.io.File(path)).toString(), state.session, 144)
                        photo -> MediaImages.load(path, 144, state.session)
                        else -> null
                    }
                }
        }
        val bitmap = image?.bitmap
        if (bitmap == null) DocumentBadge(format)
        else Box(Modifier.size(documentPreviewSize).clip(RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            val fade = remember { androidx.compose.animation.core.Animatable(0f) }
            val duration = VectorMotionSpec.duration(140, LocalAppearance.current)
            LaunchedEffect(duration) { fade.animateTo(1f, tween(duration)) }
            androidx.compose.foundation.Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(),
                alpha = fade.value, contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            if (video) DesignIcon(VectorIcons.Play, "Video file", Modifier.size(22.dp)
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .46f), androidx.compose.foundation.shape.CircleShape),
                tint = androidx.compose.ui.graphics.Color.White)
        }
    }
}

@Composable
internal fun DocumentRow(name: String, type: String, size: Long, status: String, percent: Int?,
    visible: Boolean, failed: Boolean, tap: (() -> Unit)?, preview: @Composable () -> Unit) {
    val colors = DefaultDesign.colors
        Box(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .then(if (tap != null) Modifier.clickable(onClickLabel = status, onClick = tap) else Modifier)
            .padding(top = 3.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            preview()
            Column(Modifier.weight(1f, fill = false)) {
                Text(name.ifBlank { "Document" }, color = colors.text, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Text("$type · ${fileSize(size)}", color = colors.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                Text(status, color = if (failed) MaterialTheme.colorScheme.error else colors.accent,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (percent != null) {
            val progress by animateFloatAsState(percent / 100f,
                tween(if (visible) VectorMotionSpec.duration(110, LocalAppearance.current) else 0),
                label = "File transfer")
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                color = colors.accent)
        }
        }
}
