package com.vector.messenger.feature

import android.content.Context
import androidx.core.content.edit
import com.vector.core.identity.AccountId
import com.vector.core.identity.CoreIdentityCodec
import com.vector.core.messaging.ConversationBookmark
import com.vector.core.messaging.decodeConversationBookmark
import com.vector.core.messaging.encodeConversationBookmark
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ConversationBookmarks @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("conversation_positions", Context.MODE_PRIVATE)

    private fun key(account: AccountId, chat: Long) = "${CoreIdentityCodec.encode(account)}:$chat"

    internal fun read(account: AccountId, chat: Long): ConversationBookmark? =
        decodeConversationBookmark(preferences.getString(key(account, chat), null))

    internal fun save(account: AccountId, chat: Long, bookmark: ConversationBookmark) {
        if (bookmark == read(account, chat)) return
        preferences.edit { putString(key(account, chat), encodeConversationBookmark(bookmark)) }
    }
}
