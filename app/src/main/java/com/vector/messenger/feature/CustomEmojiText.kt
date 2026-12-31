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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.vector.core.model.CoreText
import com.vector.messenger.design.DefaultDesign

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
    if (entities.isEmpty()) return emptyMap()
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
    active: Boolean = true, color: Color = MaterialTheme.colorScheme.onSurface, style: TextStyle = MaterialTheme.typography.bodyLarge,
    formatted: CoreText? = null, onLink: ((ConversationLink) -> Unit)? = null,
    onLinkHitTest: (((Offset) -> ConversationLink?)?) -> Unit = {},
    thumbnailOnly: Boolean = false, measured: ((TextLayoutResult) -> Unit)? = null,
) {
    val media = rememberCustomEmoji(entities)
    val vm = LocalMediaViewModel.current
    val links = remember(text, formatted) { messageLinks(text, formatted) }
    val currentOpen by rememberUpdatedState(onLink)
    val reportHitTest by rememberUpdatedState(onLinkHitTest)
    val accent = DefaultDesign.colors.accent
    val hitTest = onLink != null && links.isNotEmpty()
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
    if (hitTest) DisposableEffect(links) {
        reportHitTest { point ->
            val coords = coordinates[0]?.takeIf { it.isAttached }
            val result = layout[0]
            if (coords == null || result == null) null else {
                val local = coords.windowToLocal(point)
                val insertion = result.getOffsetForPosition(local)
                // Text layout reports the nearest caret. The trailing half of a glyph
                // can belong to the previous character, especially at a link boundary.
                links.firstOrNull { range ->
                    (insertion in range.start until range.end && result.getBoundingBox(insertion).contains(local)) ||
                        (insertion - 1 in range.start until range.end && result.getBoundingBox(insertion - 1).contains(local))
                }?.link
            }
        }
        onDispose { reportHitTest(null) }
    }
    val valid = remember(text, entities) { entities.sortedBy { it.offset }.filter { it.offset >= 0 && it.length > 0 && it.offset + it.length <= text.length } }
    val annotated = remember(text, valid, media, vm, formatted, links, accent, hitTest, thumbnailOnly) { buildAnnotatedString {
        var position = 0
        for (entity in valid) {
            val sticker = media[entity.id]
            if (entity.offset < position || sticker == null || vm == null || thumbnailOnly && sticker.thumbnail == null) continue
            append(text.substring(position, entity.offset))
            appendInlineContent("${entity.offset}:${entity.id}", text.substring(entity.offset, entity.offset + entity.length))
            position = entity.offset + entity.length
        }
        append(text.substring(position))
        formatted?.takeIf { it.text == text }?.entities?.forEach { entity ->
            val start = entity.offset
            if (start !in 0..text.length || entity.length !in 1..(text.length - start)) return@forEach
            val span = when (entity.type) {
                "bold" -> SpanStyle(fontWeight = FontWeight.Bold)
                "italic" -> SpanStyle(fontStyle = FontStyle.Italic)
                "underline" -> SpanStyle(textDecoration = TextDecoration.Underline)
                "strikethrough" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                "code", "pre", "preCode" -> SpanStyle(fontFamily = FontFamily.Monospace)
                else -> return@forEach
            }
            addStyle(span, start, start + entity.length)
        }
        val linkStyle = SpanStyle(color = accent, textDecoration = TextDecoration.Underline)
        for (range in links) {
            if (hitTest) addLink(LinkAnnotation.Clickable(range.start.toString(), TextLinkStyles(style = linkStyle)) {
                currentOpen?.invoke(range.link)
            }, range.start, range.end)
            else addStyle(linkStyle, range.start, range.end)
        }
    } }
    val inline = remember(valid, media, vm, active, thumbnailOnly, color, style) { valid.mapNotNull { entity -> media[entity.id]?.let { sticker ->
        "${entity.offset}:${entity.id}" to InlineTextContent(Placeholder(1.15.em, 1.15.em, PlaceholderVerticalAlign.TextCenter)) { fallback ->
            if (thumbnailOnly) {
                sticker.thumbnail?.let {
                    ChatPreviewThumbnail(sticker.copy(file = it, thumbnail = null), Modifier.fillMaxSize()) {
                        Text(fallback, style = style, color = color, maxLines = 1)
                    }
                }
            } else if (vm != null) {
                val item = MediaItem(0, 0, sticker, false)
                ExpressionMedia(item, vm, Modifier.fillMaxSize().clickable(onClickLabel = "Load custom emoji") { vm.preview(item) }, active)
            }
        }
    } }.toMap() }
    Text(annotated, if (hitTest) modifier.onGloballyPositioned { coordinates[0] = it } else modifier,
        color = color, style = style, inlineContent = inline, maxLines = if (thumbnailOnly) 1 else Int.MAX_VALUE,
        overflow = if (thumbnailOnly) androidx.compose.ui.text.style.TextOverflow.Ellipsis else androidx.compose.ui.text.style.TextOverflow.Clip,
        onTextLayout = { if (hitTest) layout[0] = it; measured?.invoke(it) })
}
