package com.vector.messenger.telegram.provider

import com.vector.core.identity.*

object TelegramIds {
    val provider = ProviderId("telegram")
    fun account(userId: Long): AccountId { require(userId > 0); return AccountId(provider, userId.toString()) }
    fun chat(account: AccountId, id: Long): CoreChatId {
        require(account.providerId == provider && id != 0L)
        return CoreChatId(account, id.toString())
    }
    fun message(chat: CoreChatId, id: Long): CoreMessageId {
        require(remoteChat(chat) != null && id != 0L)
        return CoreMessageId(chat, id.toString())
    }
    fun user(account: AccountId, id: Long): CoreUserId { require(account.providerId == provider && id != 0L); return CoreUserId(account, id.toString()) }
    fun remoteChat(id: CoreChatId): Long? = if (id.accountId.providerId == provider) remote(id.remoteId) else null
    fun remoteMessage(id: CoreMessageId): Long? = if (remoteChat(id.chatId) != null) remote(id.remoteId) else null
    private fun remote(value: String): Long? = value.toLongOrNull()?.takeIf { it != 0L && it.toString() == value }
}
