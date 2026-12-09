package com.vector.messenger.feature

import com.vector.core.model.CoreText
import java.net.URI

internal data class ConversationLink(
    val target: String,
    val domain: String = "",
    val username: String? = null,
    val userId: Long? = null,
    val confirm: Boolean = false,
) {
    val email get() = target.startsWith("mailto:")
    override fun toString() = "ConversationLink([redacted])"
}

internal data class MessageLinkRange(val start: Int, val end: Int, val link: ConversationLink)

private val telegramName = Regex("[A-Za-z][A-Za-z0-9_]{2,31}")
private val telegramResolve = Regex("tg:(?://)?resolve\\?domain=([A-Za-z][A-Za-z0-9_]{2,31})")
private val address = Regex("[A-Za-z0-9.!#$&'*+/=_~+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+")
private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
private val hostWithPort = Regex("^[^/:?#]+\\.[^/:?#]+:[0-9]+(?:[/?#].*|$)")

internal fun conversationLink(raw: String): ConversationLink? {
    if (raw.isEmpty() || raw.length > 8192 || raw.any {
        it.isWhitespace() || it.isISOControl() || it == '\\' || Character.getType(it) == Character.FORMAT.toInt()
    }) return null
    telegramResolve.matchEntire(raw)?.let {
        val name = it.groupValues[1]
        return ConversationLink("https://t.me/$name", "t.me", username = name)
    }
    if (raw.startsWith("mailto:", ignoreCase = true)) {
        val email = raw.substringAfter(':')
        return if (address.matches(email)) ConversationLink(URI("mailto", email, null).toASCIIString()) else null
    }
    val normalized = if (!scheme.containsMatchIn(raw) || hostWithPort.matches(raw)) "https://$raw" else raw
    val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
    val protocol = uri.scheme?.lowercase()
    if (protocol !in setOf("http", "https") || uri.rawUserInfo != null || uri.port !in -1..65535) return null
    val host = uri.host?.lowercase() ?: return null
    if ('.' !in host && !host.startsWith("[")) return null
    val name = uri.rawPath.orEmpty().trim('/')
    val internal = protocol == "https" && host in setOf("t.me", "telegram.me") &&
        uri.port == -1 && uri.rawQuery == null && uri.rawFragment == null &&
        telegramName.matches(name) && name.lowercase() !in setOf("joinchat", "share", "proxy", "socks", "login", "addstickers", "addemoji")
    val suspicious = protocol == "http" || host.startsWith("[") || host.all { it.isDigit() || it == '.' } ||
        host.split('.').any { it.startsWith("xn--") }
    return ConversationLink(uri.toASCIIString(), host, username = name.takeIf { internal }, confirm = suspicious)
}

internal fun messageLinks(text: String, formatted: CoreText?): List<MessageLinkRange> {
    if (formatted?.text != text) return emptyList()
    val links = ArrayList<MessageLinkRange>()
    for (entity in formatted.entities.sortedBy { it.offset }) {
        val start = entity.offset
        if (start !in 0..text.length || entity.length !in 1..(text.length - start) ||
            start < (links.lastOrNull()?.end ?: 0)) continue
        val end = start + entity.length
        if (text[start].isLowSurrogate() || text[end - 1].isHighSurrogate()) continue
        val label = text.substring(start, end)
        val link = when (entity.type) {
            "url" -> conversationLink(label)
            "textUrl" -> conversationLink(entity.data.orEmpty())?.let {
                it.copy(confirm = it.confirm || conversationLink(label)?.target != it.target)
            }
            "emailAddress" -> conversationLink("mailto:$label")
            "mention" -> label.removePrefix("@").takeIf { label.startsWith("@") && telegramName.matches(it) }
                ?.let { conversationLink("https://t.me/$it") }
            "mentionName" -> entity.remoteId?.toLongOrNull()?.takeIf { it > 0 }
                ?.let { ConversationLink("tg://user?id=$it", userId = it) }
            else -> null
        }
        if (link != null) links += MessageLinkRange(start, end, link)
    }
    return links
}
