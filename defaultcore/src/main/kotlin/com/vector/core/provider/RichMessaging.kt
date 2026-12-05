package com.vector.core.provider

import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.media.UploadPhoto
import com.vector.core.media.VideoNoteClip
import com.vector.core.audio.VoiceClip
import kotlinx.coroutines.flow.Flow

/** Prepared descriptors are existing pure-Kotlin types. Core never opens/encodes their files. */
data class CoreMediaSubmission(val accepted: Int, val receipt: CommandReceipt = CommandReceipt.Submitted,
    val error: ProviderError? = null, val messageId: CoreMessageId? = null, val remoteFileId: String? = null)
enum class CoreTransferStage { Accepted, Uploading, Sending, Sent, Failed }
data class CoreTransferUpdate(val messageId: CoreMessageId, val stage: CoreTransferStage, val uploadedBytes: Long,
    val totalBytes: Long)
sealed interface CoreExpression {
    data class Sticker(val remoteFileId: String, val width: Int, val height: Int, val emoji: String) : CoreExpression
    data class Animation(val remoteFileId: String, val width: Int, val height: Int, val duration: Int) : CoreExpression
    data class Inline(val queryId: String, val resultId: String) : CoreExpression
    data class Text(val content: CoreText, val editId: CoreMessageId? = null) : CoreExpression
}
interface PhotoMessaging {
    suspend fun sendPhotos(chat: CoreChatId, photos: List<UploadPhoto>, caption: CoreText, album: Boolean, replyTo: CoreMessageId?): CoreResult<CoreMediaSubmission>
}
interface ExpressionMessaging {
    suspend fun sendExpression(chat: CoreChatId, expression: CoreExpression, replyTo: CoreMessageId?): CoreResult<CommandReceipt>
}
interface VoiceMessaging {
    suspend fun sendVoice(chat: CoreChatId, clip: VoiceClip, replyTo: CoreMessageId?): CoreResult<CommandReceipt>
}
interface VideoNoteMessaging {
    suspend fun sendVideoNote(chat: CoreChatId, clip: VideoNoteClip, replyTo: CoreMessageId?): CoreResult<CoreMediaSubmission>
}
interface UploadOperations {
    suspend fun cancelUpload(message: CoreMessageRef): CoreResult<CommandReceipt>
    fun observeTransfers(chat: CoreChatId): Flow<CoreTransferUpdate>
}
enum class CoreHistoryStage { Accepted, Loading, PageLoaded, Boundary, Failed, Canceled }
data class CoreHistoryEvent(val chat: CoreChatId, val command: HistoryCommand, val stage: CoreHistoryStage,
    val oldest: CoreMessageId? = null, val newest: CoreMessageId? = null, val unreadAnchor: CoreMessageId? = null,
    val hasOlder: Boolean = false, val hasNewer: Boolean = false, val error: ProviderError? = null)
interface HistoryOperations { fun loadHistory(chat: CoreChatId, command: HistoryCommand): Flow<CoreHistoryEvent> }
