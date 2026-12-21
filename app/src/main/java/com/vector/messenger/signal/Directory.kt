package com.vector.messenger.signal

import com.vector.core.Chat
import com.vector.core.ChatFilter
import com.vector.core.identity.CoreChatId
import com.vector.core.identity.CoreUserId

internal data class SignalListing(val id: CoreChatId, val key: String, val title: String, val preview: String,
    val time: Long, val pinned: Boolean, val unread: Int, val contact: Boolean, val photo: String, val phone: String = "", val username: String = "") {
    val userId get() = CoreUserId(id.accountId, id.remoteId)
    override fun toString() = "SignalListing([redacted])"
}

internal enum class ContactAccess { Sync, Ask, Denied }

internal fun contactAccess(readsPhonebook: Boolean, granted: Boolean, requested: Boolean): ContactAccess = when {
    !readsPhonebook || granted -> ContactAccess.Sync
    requested -> ContactAccess.Denied
    else -> ContactAccess.Ask
}

internal enum class AccountFilter { All, Telegram, Signal }

internal sealed interface DirectoryRow {
    val pinned: Boolean
    val time: Long
    class Telegram(val chat: Chat) : DirectoryRow {
        override val pinned get() = chat.pinned
        override val time get() = (chat.lastActivityEpochSeconds ?: 0L) * 1000
    }
    class Signal(val entry: SignalListing) : DirectoryRow {
        override val pinned get() = entry.pinned
        override val time get() = entry.time
    }
}

internal fun directoryRows(chats: List<Chat>, signal: List<SignalListing>, source: AccountFilter, folder: ChatFilter): List<DirectoryRow> {
    val rows = ArrayList<DirectoryRow>()
    if (source != AccountFilter.Signal) chats.mapTo(rows) { DirectoryRow.Telegram(it) }
    val count = rows.size
    if (source != AccountFilter.Telegram && (folder == ChatFilter.All || folder == ChatFilter.Unread)) {
        signal.filterToRows(rows, folder)
    }
    // Preserve Telegram's own ordering in Telegram-only views and the existing order of its pins.
    rows.sortWith(compareByDescending<DirectoryRow> { it.pinned }
        .thenByDescending { if (it.pinned || rows.size == count) 0L else it.time })
    return rows
}

private fun List<SignalListing>.filterToRows(rows: MutableList<DirectoryRow>, folder: ChatFilter) {
    for (entry in this) if (entry.time > 0 && (folder != ChatFilter.Unread || entry.unread > 0))
        rows.add(DirectoryRow.Signal(entry))
}

internal fun List<SignalListing>.signalContacts() = filter { it.contact }
    .distinctBy { it.id }
    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })

internal fun SignalListing.matchesSignal(term: String): Boolean {
    val query = term.trim().removePrefix("@")
    if (query.isEmpty()) return term.isBlank()
    val digits = query.filterNot { it in "+ ()-" }
    return title.contains(query, true) || username.contains(query, true) ||
        (digits.isNotEmpty() && digits.all(Char::isDigit) && phone.filter(Char::isDigit).contains(digits))
}
