package com.vector.messenger.feature.search

import com.vector.core.ChatKind
import com.vector.core.Message
import com.vector.core.media.MediaKind

internal enum class GlobalCategory(val telegramFilter: String? = null) {
    All, People, Messages, Media("PhotoAndVideo"), Files("Document"),
    Music("Audio"), Groups, Channels, Links("Url"), Voice("VoiceNote");

    fun accepts(kind: ChatKind) = when (this) {
        All -> true
        People -> kind == ChatKind.Contact
        Groups -> kind == ChatKind.Group
        Channels -> kind == ChatKind.Channel
        else -> false
    }

    val searchesChats get() = this == All || this == People || this == Groups || this == Channels
    val searchesMessages get() = this == All || this == Messages || telegramFilter != null

    fun includes(message: Message): Boolean {
        if (message.restricted || message.isService) return false
        val kind = message.media?.kind
        return when (this) {
            All, Messages -> true
            Media -> kind == MediaKind.Photo || kind == MediaKind.Video || kind == MediaKind.Animation || kind == MediaKind.VideoNote
            Files -> kind == MediaKind.Document || (kind == null && message.attachment != null)
            Music -> kind == MediaKind.Audio || message.attachment?.mimeType?.startsWith("audio/") == true
            Voice -> kind == MediaKind.Voice
            Links -> message.linkPreview != null || link.containsMatchIn(message.text)
            else -> false
        }
    }
}

private val link = Regex("""(?:https?://|www\.|t\.me/)""", RegexOption.IGNORE_CASE)

internal fun matchesSearchMessage(message: Message, query: String): Boolean {
    val term = query.trim()
    if (term.isEmpty() || message.restricted || message.isService) return false
    val media = message.media
    val preview = message.linkPreview
    return message.text.contains(term, true) || media?.name?.contains(term, true) == true ||
        media?.artist?.contains(term, true) == true || media?.album?.contains(term, true) == true ||
        message.attachment?.name?.contains(term, true) == true || preview?.url?.contains(term, true) == true ||
        preview?.title?.contains(term, true) == true || preview?.description?.contains(term, true) == true
}

internal fun recentQueries(old: List<String>, raw: String): List<String> {
    val term = raw.trim()
    return if (term.isBlank()) old else (listOf(term) + old.filterNot { it.equals(term, true) }).take(24)
}

internal data class MessagePage(val rows: List<Message>, val next: String)
