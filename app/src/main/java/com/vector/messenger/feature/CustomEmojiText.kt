package com.vector.messenger.feature

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.*
import com.vector.core.media.*
import com.vector.messenger.feature.media.*
import kotlinx.coroutines.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal fun customEmojiTransformation(value: androidx.compose.ui.text.input.TextFieldValue, visibleIds: Set<Long>) =
    androidx.compose.ui.text.input.VisualTransformation { original ->
        androidx.compose.ui.text.input.TransformedText(buildAnnotatedString {
            append(original)
            value.customEmoji().filter { it.id in visibleIds }.forEach {
                addStyle(SpanStyle(color = Color.Transparent), it.offset, it.offset + it.length)
            }
        }, androidx.compose.ui.text.input.OffsetMapping.Identity)
    }

@Composable
internal fun BoxScope.CustomEmojiEditorOverlays(value: androidx.compose.ui.text.input.TextFieldValue, layout: TextLayoutResult?, media: Map<Long, TelegramMedia>) {
    val vm = LocalMediaViewModel.current ?: return
    val density = LocalDensity.current
    if (layout == null || layout.layoutInput.text.text != value.text) return
    value.customEmoji().forEach { entity ->
        val sticker = media[entity.id]
        if (sticker != null && entity.offset < value.text.length) {
            val rect = layout.getBoundingBox(entity.offset)
            Box(Modifier.offset { IntOffset(rect.left.toInt(), rect.top.toInt()) }
                .size(with(density) { rect.width.coerceAtLeast(rect.height).toDp() }, with(density) { rect.height.toDp() })) {
                ExpressionMedia(MediaItem(0, 0, sticker, false), vm, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
internal fun rememberCustomEmoji(entities: List<CustomEmoji>): Map<Long, TelegramMedia> {
    val client = LocalExpressions.current
    val connection by (client?.connection ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(com.vector.core.profile.ProfileConnection.Ready)
    }).collectAsStateWithLifecycle()
    val ids = remember(entities) { entities.map { it.id }.distinct() }
    val media by produceState<Map<Long, TelegramMedia>>(emptyMap(), client, ids, connection == com.vector.core.profile.ProfileConnection.Ready) {
        value = emptyMap()
        if (client != null && ids.isNotEmpty()) try {
            value = ids.chunked(200).flatMap { client.custom(it) }.associateBy { it.customEmojiId }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Underlying Unicode text remains visible. */ }
    }
    return media
}

@Composable
internal fun CustomEmojiText(text: String, entities: List<CustomEmoji>, modifier: Modifier = Modifier,
    active: Boolean = true, color: Color = MaterialTheme.colorScheme.onSurface, style: TextStyle = MaterialTheme.typography.bodyLarge) {
    val media = rememberCustomEmoji(entities)
    val vm = LocalMediaViewModel.current
    val valid = remember(text, entities) { entities.sortedBy { it.offset }.filter { it.offset >= 0 && it.length > 0 && it.offset + it.length <= text.length } }
    val annotated = remember(text, valid, media, vm) { buildAnnotatedString {
        var position = 0
        for (entity in valid) {
            if (entity.offset < position || media[entity.id] == null || vm == null) continue
            append(text.substring(position, entity.offset))
            appendInlineContent("${entity.offset}:${entity.id}", text.substring(entity.offset, entity.offset + entity.length))
            position = entity.offset + entity.length
        }
        append(text.substring(position))
    } }
    val inline = remember(valid, media, vm, active) { valid.mapNotNull { entity -> media[entity.id]?.let { sticker ->
        "${entity.offset}:${entity.id}" to InlineTextContent(Placeholder(1.15.em, 1.15.em, PlaceholderVerticalAlign.TextCenter)) {
            if (vm != null) {
                val item = MediaItem(0, 0, sticker, false)
                ExpressionMedia(item, vm, Modifier.fillMaxSize().clickable(onClickLabel = "Load custom emoji") { vm.preview(item) }, active)
            }
        }
    } }.toMap() }
    Text(annotated, modifier, color = color, style = style, inlineContent = inline)
}
