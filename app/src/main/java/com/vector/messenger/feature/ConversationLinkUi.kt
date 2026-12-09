package com.vector.messenger.feature

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Message
import com.vector.core.media.MediaItem
import com.vector.core.media.MediaKind
import com.vector.core.media.TelegramMedia
import com.vector.messenger.design.*
import com.vector.messenger.feature.media.*

internal data class LinkActions(val link: ConversationLink, val canExport: Boolean, val confirmation: Boolean = false)

internal fun Context.launchConversationLink(link: ConversationLink) {
    val intent = if (link.email) Intent(Intent.ACTION_SENDTO, link.target.toUri())
    else Intent(Intent.ACTION_VIEW, link.target.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    startActivity(intent)
}

@Composable
internal fun ConversationLinkDialog(actions: LinkActions, dismiss: () -> Unit, open: () -> Unit,
    copy: () -> Unit, share: () -> Unit) {
    DefaultDialog(if (actions.confirmation) "Open this link?" else "Link", dismiss) {
        Text(actions.link.target, color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium)
        if (actions.confirmation) Text("Check the destination before continuing.",
            color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
        DefaultAction("Open", open)
        if (actions.canExport && !actions.confirmation) {
            DefaultAction("Copy Link", copy)
            DefaultAction("Share", share)
        }
        DefaultAction("Cancel", dismiss)
    }
}

@Composable
internal fun ConversationLinkPreview(message: Message, viewModel: MediaViewModel?,
    visible: Boolean, onLink: ((ConversationLink) -> Unit)?) {
    val preview = message.linkPreview ?: return
    val link = remember(preview.url) { conversationLink(preview.url)?.takeUnless { it.email } } ?: return
    val thumbnail = preview.thumbnail
    val colors = DefaultDesign.colors
    Row(Modifier.widthIn(max = 260.dp).padding(top = 5.dp).clip(RoundedCornerShape(8.dp))
        .background(colors.accent.copy(alpha = .09f))
        .then(if (onLink != null) Modifier.clickable(onClickLabel = "Open link preview") { onLink(link) } else Modifier)
        .padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f, fill = false)) {
            Text(link.domain, color = colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall)
            if (preview.title.isNotBlank()) Text(preview.title, color = colors.text, maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            if (preview.description.isNotBlank()) Text(preview.description, color = colors.secondary,
                maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
        if (thumbnail != null && viewModel != null && visible) {
            val item = remember(message.id, message.chatId, thumbnail) {
                MediaItem(message.chatId, message.id, TelegramMedia(MediaKind.Photo, thumbnail, "", "image/jpeg"), false)
            }
            val state by remember(item, viewModel) { viewModel.observe(item) }
                .collectAsStateWithLifecycle(initialValue = MediaPresentation())
            LaunchedEffect(item, state.session) { viewModel.preview(item) }
            val path = state.file?.takeIf { it.complete }?.path
            val image by produceState<DecodedMediaImage?>(null, path, state.session) {
                value = path?.let { MediaImages.load(it, 128, state.session) }
            }
            Box(Modifier.size(46.dp).clip(RoundedCornerShape(5.dp))) {
                image?.let { Image(it.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
    }
}
