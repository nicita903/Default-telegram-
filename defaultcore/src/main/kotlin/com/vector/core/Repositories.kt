package com.vector.core

import kotlinx.coroutines.flow.StateFlow

data class MessageDeleteTarget(val id: Long, val localCopy: Boolean = false)
data class MessageDeletePermissions(val forMe: Boolean = false, val forEveryone: Boolean = false, val error: String? = null)
data class MessageDeleteResult(val removed: Set<Long> = emptySet(), val error: String? = null)

interface ChatRepository {
    suspend fun canForward(chatId: Long, ids: List<Long>): com.vector.core.provider.CoreResult<Boolean> = com.vector.core.provider.CoreResult.Failure(com.vector.core.provider.ProviderError.UnsupportedOperation)
    suspend fun forwardMessages(from: Long, ids: List<Long>, destination: Long): SendResult = SendResult.Unsupported
    suspend fun historyOperation(chatId: Long, command: com.vector.core.provider.HistoryCommand,
        loading: suspend () -> Unit = {}): RepositoryHistoryResult = RepositoryHistoryResult(com.vector.core.provider.CoreHistoryStage.Failed, history.value,
            error = com.vector.core.provider.ProviderError.UnsupportedOperation)
    suspend fun deletionPermissions(chatId: Long, targets: List<MessageDeleteTarget>): MessageDeletePermissions = MessageDeletePermissions(error = "Deletion is unavailable in this mode.")
    suspend fun deleteMessages(chatId: Long, targets: List<MessageDeleteTarget>, forEveryone: Boolean): MessageDeleteResult = MessageDeleteResult(error = "Deletion is unavailable in this mode.")
    suspend fun sendExpression(chatId: Long, content: com.vector.core.media.ExpressionMessage, replyTo: Long?): SendResult = SendResult.Unsupported
    val chats: StateFlow<List<Chat>>
    val messages: StateFlow<List<Message>>
    suspend fun send(chatId: Long, text: String, replyTo: Long? = null, attachment: Attachment? = null): SendResult
    suspend fun editText(chatId: Long, messageId: Long, text: String): SendResult = SendResult.Unsupported
    suspend fun sendPhotos(chatId: Long, photos: List<com.vector.core.media.UploadPhoto>, caption: String, album: Boolean, replyTo: Long?): com.vector.core.media.PhotoSendResult = com.vector.core.media.PhotoSendResult(result = SendResult.Unsupported)
    fun cancelPhotoSend(chatId: Long, messageId: Long) {}
    suspend fun sendVideoNote(chatId: Long, clip: com.vector.core.media.VideoNoteClip, replyTo: Long?): com.vector.core.media.VideoNoteSubmission = com.vector.core.media.VideoNoteSubmission(SendResult.Unsupported)
    val outgoingUpdates: kotlinx.coroutines.flow.Flow<Message> get() = kotlinx.coroutines.flow.emptyFlow()
    suspend fun sendVoice(chatId: Long, clip: com.vector.core.audio.VoiceClip, replyTo: Long? = null): SendResult = SendResult.Unsupported
    fun toggleReaction(chatId: Long, messageId: Long, reaction: String)
    fun markRead(chatId: Long)
    fun toggleArchive(chatId: Long)
    fun togglePin(chatId: Long)
    val status: StateFlow<ChatStatus> get() = DefaultChatState.status
    val history: StateFlow<HistoryState> get() = DefaultChatState.history
    val conversationAccount: StateFlow<com.vector.core.identity.AccountId?> get() = DefaultChatState.account
    val feedback: kotlinx.coroutines.flow.Flow<ChatFeedback> get() = kotlinx.coroutines.flow.emptyFlow()
    val arrivals: kotlinx.coroutines.flow.Flow<MessageArrival> get() = kotlinx.coroutines.flow.emptyFlow()
    fun reportViewport(chatId: Long, nearLatest: Boolean, scrolling: Boolean) {}
    val reactionError: StateFlow<String?> get() = DefaultChatState.reactionError
    val reactingChats: StateFlow<Set<Long>> get() = DefaultChatState.reactingChats
    fun loadMoreChats(archived: Boolean = false) {}
    fun openConversation(chatId: Long) {}
    fun closeConversation(chatId: Long) {}
    fun loadOlder(chatId: Long) {}
    fun loadNewer(chatId: Long) {}
    fun loadAnchor(chatId: Long, messageId: Long) {}
    fun viewMessages(chatId: Long, messageIds: List<Long>) {}
    fun enteredText(chatId: Long) {}
    fun retry(chatId: Long, messageId: Long) {}
    fun deleteLocalCopy(chatId: Long, messageId: Long) {}
    fun avatar(chatId: Long) {}
    fun latest(chatId: Long) {}
}
data class RepositoryHistoryResult(val stage: com.vector.core.provider.CoreHistoryStage, val state: HistoryState,
    val oldest: Long? = null, val newest: Long? = null, val error: com.vector.core.provider.ProviderError? = null)

data class ChatStatus(val live: Boolean = false, val session: Long = 0, val loading: Boolean = false,
    val mainMore: Boolean = false, val archiveMore: Boolean = false, val error: String? = null,
    val connection: com.vector.core.profile.ProfileConnection = com.vector.core.profile.ProfileConnection.Connecting)
data class HistoryState(val chatId: Long? = null, val loading: Boolean = false, val hasMore: Boolean = true, val error: String? = null, val atLatest: Boolean = true,
    val initializing: Boolean = false, val initialMessageId: Long? = null, val unreadMessageId: Long? = null,
    val initialUnreadCount: Int = 0, val hasNewer: Boolean = false, val errorCode: com.vector.core.provider.ProviderError? = null)
private object DefaultChatState {
    val reactionError = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val reactingChats = kotlinx.coroutines.flow.MutableStateFlow<Set<Long>>(emptySet())
    val status = kotlinx.coroutines.flow.MutableStateFlow(ChatStatus())
    val history = kotlinx.coroutines.flow.MutableStateFlow(HistoryState())
    val account = kotlinx.coroutines.flow.MutableStateFlow<com.vector.core.identity.AccountId?>(null)
}

interface GhostRepository {
    val preferences: StateFlow<Map<Long, GhostPreferences>>
    fun update(contactId: Long, preferences: GhostPreferences)
    val state: StateFlow<com.vector.core.ghost.GhostState> get() = DefaultGhostState.state
    fun enabled(value: Boolean) {}
    fun globalEnabled(value: Boolean) {}
    fun editConversation(contact: com.vector.core.identity.CoreUserId, edit: com.vector.core.ghost.ConversationGhostEdit) {}
    fun readMode(mode: com.vector.core.ghost.GhostReadMode) {}
    fun select(userId: Long) {}
    fun selectContacts(userIds: Set<Long>) {}
    fun remove(userId: Long) {}
    fun policy(userId: Long, value: com.vector.core.ghost.ContactPrivacy) {}
    fun refresh() {}
    fun applyPrivacy() {}
    fun restorePrivacy() {}
    fun onlinePolicy(scope:com.vector.core.ghost.GhostPolicyScope,value:Boolean?) {}
    fun onlineContact(userId:Long,value:Boolean?) {}
    fun localPolicy(scope: com.vector.core.ghost.GhostPolicyScope, feature: com.vector.core.ghost.PrivacyCapability, value: Boolean?) {}
    fun contactPolicy(userId: Long, feature: com.vector.core.ghost.PrivacyCapability, value: Boolean?) {}
    fun useCurrentRules() {}
    fun sendAction(chatId: Long, action: com.vector.core.ghost.GhostActivity) {}
}
private object DefaultGhostState { val state = kotlinx.coroutines.flow.MutableStateFlow(com.vector.core.ghost.GhostState()) }
