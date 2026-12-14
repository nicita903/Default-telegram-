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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Delivery
import com.vector.core.media.DownloadPhase
import com.vector.core.media.MediaItem
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance

@Composable
internal fun DocumentBadge(format: DocumentFormat, small: Boolean = false) {
    val colors = DefaultDesign.colors
    Box(Modifier.size(if (small) 30.dp else 42.dp).clip(RoundedCornerShape(8.dp))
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
        Box(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .then(if (canTap) Modifier.clickable(onClickLabel = status) { onTransferAction(transfer) } else Modifier)
            .padding(top = 3.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            DocumentBadge(format)
            Column(Modifier.weight(1f, fill = false)) {
                Text(item.media.name.ifBlank { "Document" }, color = colors.text, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Text("$type · ${fileSize(transfer.bytes.takeIf { it > 0 } ?: item.media.file.size)}", color = colors.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                Text(status, color = if (delivery == Delivery.Failed) MaterialTheme.colorScheme.error else colors.accent,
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
