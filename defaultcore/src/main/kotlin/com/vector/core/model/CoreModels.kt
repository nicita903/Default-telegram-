package com.vector.core.model

import com.vector.core.identity.*

/** Typed adapter extension; never interpreted by provider-neutral routing. */
interface ProviderData
data class AvatarReference(val remoteId: String)
enum class CoreChatType { Direct, Group, Channel, Unknown }
data class CoreChatPermissions(val sendText: Boolean, val sendPhotos: Boolean, val sendFiles: Boolean, val protectedContent: Boolean)
data class CoreChat(
    val id: CoreChatId, val title: String, val preview: String, val displayTime: String,
    val unread: Int, val pinned: Boolean, val archived: Boolean, val providerOrder: Long,
    val type: CoreChatType, val avatar: AvatarReference?, val lastActivityEpochSeconds: Long?,
    val permissions: CoreChatPermissions, val providerData: ProviderData? = null,
) { val accountId get() = id.accountId; override fun toString() = "CoreChat([redacted])" }

data class CoreTextEntity(val offset: Int, val length: Int, val type: String, val remoteId: String? = null,
    val data: String? = null, val providerData: ProviderData? = null)
data class CoreText(val text: String, val entities: List<CoreTextEntity> = emptyList()) {
    override fun toString() = "CoreText([redacted])"
}
/** Kotlin string indexes are UTF-16. Never permit a span boundary inside a surrogate pair. */
fun CoreText.hasValidEntities(): Boolean {
    fun boundary(index: Int) = index == 0 || index == text.length || !(text[index].isLowSurrogate() && text[index - 1].isHighSurrogate())
    return entities.size <= 100 && entities.all { it.offset >= 0 && it.length > 0 && it.offset <= text.length &&
        it.length <= text.length - it.offset && boundary(it.offset) && boundary(it.offset + it.length) }
}
enum class CoreMediaType { Photo, Video, Audio, Voice, VideoNote, Sticker, Animation, File, AnimatedEmoji }
data class CoreAttachment(
    val remoteId: String, val type: CoreMediaType, val name: String, val mimeType: String,
    val width: Int = 0, val height: Int = 0, val durationSeconds: Int = 0,
) { override fun toString() = "CoreAttachment([redacted])" }
sealed interface CoreMessageContent {
    data class Text(val value: CoreText) : CoreMessageContent
    data class Media(val attachment: CoreAttachment, val caption: CoreText) : CoreMessageContent
    data class Service(val providerType: String) : CoreMessageContent
    data class Unsupported(val providerType: String) : CoreMessageContent
}
data class CoreMessageSender(val id: CoreUserId?, val kind: Kind, val displayName: String? = null, val chatId: CoreChatId? = null) {
    enum class Kind { User, Chat, Unknown }
    override fun toString() = "CoreMessageSender([redacted])"
}
enum class CoreMessageStatus { Received, Pending, Sent, Read, Failed, LocalOnly, Delivered }
enum class CoreMessageOrigin { Provider, LocalOnly, AntiDelete }
enum class CorePermission { Denied, RequiresProviderCheck }
data class CoreMessagePermissions(
    val edit: CorePermission, val delete: CorePermission, val react: CorePermission, val forward: CorePermission,
)
data class CoreReaction(val value: String, val count: Int, val chosen: Boolean)
data class CoreMessageRef(val id: CoreMessageId, val origin: CoreMessageOrigin = CoreMessageOrigin.Provider)
data class CoreMessage(
    val id: CoreMessageId, val sender: CoreMessageSender, val content: CoreMessageContent,
    val outgoing: Boolean, val timestampEpochSeconds: Long, val status: CoreMessageStatus,
    val origin: CoreMessageOrigin, val replyTo: CoreMessageId?, val groupingKey: String?,
    val reactions: List<CoreReaction>, val permissions: CoreMessagePermissions,
    val editedAtEpochSeconds: Long? = null, val forwarded: Boolean = false,
    val providerData: ProviderData? = null,
) { override fun toString() = "CoreMessage([redacted])" }
