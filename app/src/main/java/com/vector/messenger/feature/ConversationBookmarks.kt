package com.vector.messenger.feature

import android.content.Context
import androidx.core.content.edit
import com.vector.core.identity.AccountId
import com.vector.core.identity.CoreIdentityCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ConversationBookmarks @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("conversation_positions", Context.MODE_PRIVATE)

    private fun key(account: AccountId, chat: Long) = "${CoreIdentityCodec.encode(account)}:$chat"

    internal fun read(account: AccountId, chat: Long): ConversationBookmark? {
        val saved = preferences.getString(key(account, chat), null)?.split(':') ?: return null
        if (saved.size != 3) return null
        val anchor = saved[0].toLongOrNull()?.takeIf { it != 0L } ?: return null
        val offset = saved[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val latest = saved[2].toBooleanStrictOrNull() ?: return null
        return ConversationBookmark(anchor, offset, latest)
    }

    internal fun save(account: AccountId, chat: Long, bookmark: ConversationBookmark) {
        if (bookmark == read(account, chat)) return
        preferences.edit { putString(key(account, chat), "${bookmark.anchor}:${bookmark.offset}:${bookmark.nearLatest}") }
    }
}
