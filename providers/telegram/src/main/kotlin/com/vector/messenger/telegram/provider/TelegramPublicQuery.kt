package com.vector.messenger.telegram.provider

import com.vector.core.Chat
import java.net.URI

data class TelegramPublicMatch(val chat: Chat, val username: String? = null)

data class TelegramPublicQuery(val broad: String?, val exact: String?) {
    companion object {
        private val username = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
        private val telegramLink = Regex("^(?:https?://)?(?:www\\.)?(?:t\\.me|telegram\\.me)(?:[/:?#]|$)", RegexOption.IGNORE_CASE)
        private val reserved = setOf("joinchat", "addstickers", "addemoji", "share", "proxy", "socks", "login", "boost", "invoice", "giftcode", "addlist", "c")

        fun parse(input: String): TelegramPublicQuery? {
            val query = input.trim()
            if (query.isEmpty() || query.length > 256) return null
            if (telegramLink.containsMatchIn(query)) {
                val uri = runCatching { URI(if ("://" in query) query else "https://$query") }.getOrNull() ?: return null
                if (uri.host?.lowercase()?.removePrefix("www.") !in setOf("t.me", "telegram.me") || uri.userInfo != null || uri.port != -1) return null
                val path = uri.path.trim('/').split('/').let { if (it.firstOrNull() == "s") it.drop(1) else it }
                val name = path.firstOrNull()?.takeIf { username.matches(it) && it.length >= 4 && it.lowercase() !in reserved } ?: return null
                if (path.size > 2 || path.getOrNull(1)?.all(Char::isDigit) == false) return null
                return TelegramPublicQuery(null, name)
            }
            if (query.startsWith('@')) {
                val name = query.drop(1).takeIf(username::matches) ?: return null
                return TelegramPublicQuery(name.takeIf { it.length >= 2 }, name.takeIf { it.length >= 4 })
            }
            if ("://" in query) return null
            return TelegramPublicQuery(query.takeIf { it.length >= 2 }, query.takeIf { it.length >= 4 && username.matches(it) })
        }
    }
}
