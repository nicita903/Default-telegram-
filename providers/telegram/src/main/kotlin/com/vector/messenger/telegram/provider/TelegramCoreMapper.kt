package com.vector.messenger.telegram.provider

import com.vector.core.*
import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.media.MediaKind

data class TelegramChatData(val value: Chat) : ProviderData { override fun toString() = "TelegramChatData([redacted])" }
data class TelegramMessageData(val value: Message) : ProviderData { override fun toString() = "TelegramMessageData([redacted])" }

internal fun Chat.toCore(account: AccountId) = CoreChat(
    TelegramIds.chat(account, id), title, preview, time, unread, pinned, archived, order,
    when (kind) { ChatKind.Contact -> CoreChatType.Direct; ChatKind.Group -> CoreChatType.Group; ChatKind.Channel -> CoreChatType.Channel },
    photo?.let { AvatarReference(it.fileId.toString()) }, lastActivityEpochSeconds,
    CoreChatPermissions(canSend, canSendPhotos, canSendDocuments, protectedContent), TelegramChatData(this),
)

internal fun Message.toCore(account: AccountId): CoreMessage {
    val chat = TelegramIds.chat(account, chatId)
    val text = formattedText?.takeIf { it.text == this.text } ?: CoreText(this.text, customEmoji.map { CoreTextEntity(it.offset, it.length, "customEmoji", it.id.toString()) })
    val content = when {
        restricted -> CoreMessageContent.Unsupported("restricted")
        isService -> CoreMessageContent.Service(providerContentType ?: "telegramService")
        media != null -> media!!.let { value -> CoreMessageContent.Media(CoreAttachment(
            value.file.id.toString(), when (value.kind) {
                MediaKind.Photo -> CoreMediaType.Photo; MediaKind.Video -> CoreMediaType.Video
                MediaKind.Audio -> CoreMediaType.Audio; MediaKind.Voice -> CoreMediaType.Voice
                MediaKind.VideoNote -> CoreMediaType.VideoNote; MediaKind.Sticker -> CoreMediaType.Sticker
                MediaKind.Animation -> CoreMediaType.Animation; MediaKind.Document -> CoreMediaType.File
                MediaKind.AnimatedEmoji -> CoreMediaType.AnimatedEmoji
            }, value.name, value.mime, value.width, value.height, value.duration,
        ), text) }
        attachment != null -> attachment!!.let { CoreMessageContent.Media(CoreAttachment(id.toString(), CoreMediaType.File, it.name, it.mimeType), text) }
        providerContentType != null && providerContentType != "messageText" -> CoreMessageContent.Unsupported(providerContentType!!)
        else -> CoreMessageContent.Text(text)
    }
    val actionable = !localCopy && !restricted && !isService && delivery !in listOf(Delivery.Sending, Delivery.Failed, Delivery.LocalDemo)
    val check = CorePermission.RequiresProviderCheck
    val deny = CorePermission.Denied
    return CoreMessage(
        TelegramIds.message(chat, id),
        CoreMessageSender(senderId.takeIf { it != 0L && !senderIsChat }?.let { TelegramIds.user(account, it) }, when {
            senderId == 0L -> CoreMessageSender.Kind.Unknown
            senderIsChat -> CoreMessageSender.Kind.Chat
            else -> CoreMessageSender.Kind.User
        }, senderName, senderId.takeIf { it != 0L && senderIsChat }?.let { TelegramIds.chat(account, it) }), content, outgoing, date,
        when (delivery) {
            Delivery.Received -> CoreMessageStatus.Received; Delivery.Sending -> CoreMessageStatus.Pending
            Delivery.Sent -> CoreMessageStatus.Sent; Delivery.Read -> CoreMessageStatus.Read
            Delivery.Failed -> CoreMessageStatus.Failed; Delivery.LocalDemo -> CoreMessageStatus.LocalOnly
        },
        when { localCopy -> CoreMessageOrigin.AntiDelete; delivery == Delivery.LocalDemo -> CoreMessageOrigin.LocalOnly; else -> CoreMessageOrigin.Provider },
        replyTo?.takeIf { it != 0L }?.let { TelegramIds.message(chat, it) }, mediaAlbumId.takeIf { it != 0L }?.toString(),
        reactions.map { CoreReaction(it.emoji, it.count, it.chosen) },
        CoreMessagePermissions(
            if (actionable && outgoing && media == null && attachment == null) check else deny,
            if (delivery != Delivery.LocalDemo) check else deny,
            if (actionable) check else deny, if (actionable) check else deny,
        ), editedAtEpochSeconds, forwarded, TelegramMessageData(this),
    )
}
