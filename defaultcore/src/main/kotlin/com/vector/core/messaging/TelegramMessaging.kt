package com.vector.core.messaging

import com.vector.core.*
import com.vector.core.profile.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class ChatPosition(val archived: Boolean, val order: Long, val pinned: Boolean)
data class TelegramChat(val chat: Chat, val positions: List<ChatPosition>, val lastMessageId: Long = 0, val lastReadOutbox: Long = 0,
    val peerId: Long = 0, val supergroup: Boolean = false, val lastRestricted: Boolean = false, val lastReadInbox: Long = 0)
sealed interface ChatUpdate {
    data class Snapshot(val value: TelegramChat) : ChatUpdate
    data class Position(val id: Long, val value: ChatPosition) : ChatUpdate
    data class Positions(val id: Long, val values: List<ChatPosition>) : ChatUpdate
    data class Draft(val id: Long, val text: String?, val positions: List<ChatPosition>) : ChatUpdate
    data class Preview(val id: Long, val text: String, val time: String, val lastId: Long, val positions: List<ChatPosition>,
        val restricted: Boolean = false, val date: Long? = null,
        val thumbnail: com.vector.core.media.TelegramMedia? = null,
        val emoji: List<com.vector.core.media.CustomEmoji> = emptyList()) : ChatUpdate
    data class Title(val id: Long, val title: String) : ChatUpdate
    data class Photo(val id: Long, val photo: ProfilePhoto?) : ChatUpdate
    data class Unread(val id: Long, val count: Int, val lastReadInbox: Long = 0) : ChatUpdate
    data class ReadOutbox(val id: Long, val lastId: Long) : ChatUpdate
    data class Permissions(val id: Long, val canSend: Boolean, val canSendPhotos: Boolean = canSend, val canSendDocuments: Boolean = canSend) : ChatUpdate
    data class Protection(val id: Long, val protected: Boolean) : ChatUpdate
    data class Upsert(val message: Message, val oldId: Long? = null, val isNew: Boolean = false) : ChatUpdate
    data class Content(val chatId: Long, val messageId: Long, val text: String, val media: com.vector.core.media.TelegramMedia? = null,
        val customEmoji: List<com.vector.core.media.CustomEmoji> = emptyList(), val providerContentType: String? = null,
        val formattedText: com.vector.core.model.CoreText? = null, val linkPreview: MessageLinkPreview? = null,
        val poll: MessagePoll? = null, val captionAboveMedia: Boolean = false) : ChatUpdate
    data class Edited(val chatId: Long, val messageId: Long, val date: Long?) : ChatUpdate
    data class Deleted(val chatId: Long, val ids: List<Long>, val preserved: List<Message> = emptyList()) : ChatUpdate
    data class LocalCopiesChanged(val chatId: Long? = null) : ChatUpdate
    data class Reactions(val chatId: Long, val messageId: Long, val reactions: List<MessageReaction>,
        val channelPost: ChannelPost? = null) : ChatUpdate
    data class PinnedMessage(val chatId: Long, val messageId: Long, val pinned: Boolean) : ChatUpdate
    data class File(val photo: ProfilePhoto) : ChatUpdate
    data class Access(val peerId: Long, val supergroup: Boolean, val restricted: Boolean, val canSendOverride: Boolean? = null, val displayName: String? = null,
        val canSendPhotosOverride: Boolean? = canSendOverride) : ChatUpdate
}
enum class MessagingFailure { Network, Unavailable, Forbidden }
class MessagingException(val failure: MessagingFailure,
    val error: com.vector.core.provider.ProviderError = when (failure) {
        MessagingFailure.Network -> com.vector.core.provider.ProviderError.NetworkUnavailable
        MessagingFailure.Forbidden -> com.vector.core.provider.ProviderError.PermissionDenied
        MessagingFailure.Unavailable -> com.vector.core.provider.ProviderError.ProviderFailure
    }, val outcomeUnknown: Boolean = failure == MessagingFailure.Network) : Exception("Telegram request failed")

fun messagingSendFailure(failure: Exception): SendResult {
    val error = failure as? MessagingException ?: return SendResult.Failed
    return when {
        error.outcomeUnknown -> SendResult.Uncertain
        error.error == com.vector.core.provider.ProviderError.PermissionDenied -> SendResult.Forbidden
        error.error == com.vector.core.provider.ProviderError.ProviderFailure -> SendResult.Failed
        else -> SendResult.Rejected(error.error)
    }
}

interface TelegramMessagingClient {
    suspend fun canForward(chatId: Long, ids: List<Long>): Boolean = throw MessagingException(MessagingFailure.Unavailable)
    suspend fun forwardMessages(chatId: Long, ids: List<Long>, destination: Long): List<Message> = throw MessagingException(MessagingFailure.Unavailable)
    suspend fun deletionPermission(chatId: Long, messageId: Long): MessageDeletePermissions = throw MessagingException(MessagingFailure.Unavailable)
    suspend fun deleteMessages(chatId: Long, ids: List<Long>, revoke: Boolean) { throw MessagingException(MessagingFailure.Unavailable) }
    suspend fun sendExpression(chatId: Long, content: com.vector.core.media.ExpressionMessage, replyTo: Long?): Message = throw MessagingException(MessagingFailure.Unavailable)
    val updates: Flow<ChatUpdate>
    val connection: StateFlow<ProfileConnection>
    suspend fun preserved(chatId: Long, low: Long, high: Long, limit: Int): List<Message> = emptyList()
    suspend fun removePreserved(chatId: Long, messageId: Long) {}
    suspend fun loadChats(archived: Boolean, limit: Int): Boolean
    suspend fun localHistory(chatId: Long, fromId: Long, limit: Int): List<Message> = emptyList()
    suspend fun chat(chatId: Long): TelegramChat? = null
    suspend fun historyAround(chatId: Long, anchor: Long, newer: Int, limit: Int): List<Message> = history(chatId, anchor, limit)
    suspend fun history(chatId: Long, fromId: Long, limit: Int): List<Message>
    suspend fun sendText(chatId: Long, text: String, replyTo: Long?): Message
    suspend fun editText(chatId: Long, messageId: Long, text: String): Message = throw MessagingException(MessagingFailure.Unavailable)
    suspend fun sendPhotos(chatId: Long, photos: List<com.vector.core.media.UploadPhoto>, caption: String, replyTo: Long?): List<Message> = throw MessagingException(MessagingFailure.Unavailable)
    suspend fun videoPermission(chatId: Long): Boolean = false
    suspend fun photoPermission(chatId: Long, document: Boolean = false): Boolean = true
    suspend fun cancelPhotoSend(chatId: Long, messageId: Long) { throw MessagingException(MessagingFailure.Unavailable) }
    suspend fun toggleReaction(chatId: Long, messageId: Long, emoji: String): List<MessageReaction> = throw MessagingException(MessagingFailure.Unavailable)
    suspend fun sendVideoNote(chatId: Long, clip: com.vector.core.media.VideoNoteClip, replyTo: Long?): Message = throw MessagingException(MessagingFailure.Unavailable)
    suspend fun sendVoice(chatId: Long, clip: com.vector.core.audio.VoiceClip, replyTo: Long?): Message = throw MessagingException(MessagingFailure.Unavailable)
    suspend fun resend(chatId: Long, messageId: Long): List<Message>
    suspend fun openChat(chatId: Long)
    suspend fun closeChat(chatId: Long)
    suspend fun view(chatId: Long, ids: List<Long>)
    suspend fun reportViewportRead(chatId: Long, ids: List<Long>): Boolean { view(chatId, ids); return true }
    val readPolicyChanges: kotlinx.coroutines.flow.Flow<Long> get() = kotlinx.coroutines.flow.emptyFlow()
    suspend fun reportReadInteraction(chatId: Long, id: Long, origin: com.vector.core.ghost.ReadReportOrigin): Boolean = false
    suspend fun pin(chatId: Long, archived: Boolean, pinned: Boolean)
    suspend fun archive(chatId: Long, archived: Boolean)
    suspend fun downloadAvatar(fileId: Int): ProfilePhoto
}
