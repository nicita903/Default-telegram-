package com.vector.messenger.telegram

import com.vector.core.model.*
import com.vector.core.messaging.*
import com.vector.core.provider.ProviderError
import org.json.JSONArray
import org.json.JSONObject

/** Unknown native entity fields are retained for round-trip without logging their values. */
internal data class TelegramEntityData(val typeJson: String) : ProviderData {
    override fun toString() = "TelegramEntityData([redacted])"
}
internal fun mapFormattedText(content: JSONObject): CoreText? {
    val formatted = content.optJSONObject("text")?.takeIf { content.optString("@type") == "messageText" }
        ?: content.optJSONObject("caption") ?: return null
    val text = formatted.safeText("text")
    val entities = formatted.optJSONArray("entities")?.objects()?.mapNotNull { entity ->
        val type = entity.optJSONObject("type") ?: return@mapNotNull null
        val nativeType = type.optString("@type")
        if (!nativeType.startsWith("textEntityType")) return@mapNotNull null
        CoreTextEntity(entity.optInt("offset"), entity.optInt("length"), nativeType.removePrefix("textEntityType").replaceFirstChar { it.lowercase() },
            when (nativeType) { "textEntityTypeCustomEmoji" -> type.exactLong("custom_emoji_id").toString()
                "textEntityTypeMentionName" -> type.exactLong("user_id").toString(); else -> null },
            when (nativeType) { "textEntityTypeTextUrl" -> type.safeText("url"); "textEntityTypePreCode" -> type.safeText("language")
                "textEntityTypeMediaTimestamp" -> type.optInt("media_timestamp").toString(); else -> null }, TelegramEntityData(type.toString()))
    }.orEmpty()
    return CoreText(text, entities)
}
internal fun nativeFormattedText(value: CoreText): JSONObject {
    if (!value.hasValidEntities()) throw MessagingException(MessagingFailure.Unavailable, ProviderError.InvalidFormatting, false)
    val simple = setOf("mention", "hashtag", "cashtag", "botCommand", "url", "emailAddress", "phoneNumber", "bankCardNumber", "tonAddress",
        "bold", "italic", "underline", "strikethrough", "spoiler", "code", "pre", "blockQuote", "expandableBlockQuote")
    val entities = value.entities.map { entity ->
        val type = when {
            entity.type in simple -> request("textEntityType" + entity.type.replaceFirstChar { it.uppercase() })
            entity.type == "customEmoji" -> request("textEntityTypeCustomEmoji", "custom_emoji_id" to
                (entity.remoteId?.toLongOrNull()?.takeIf { it > 0 }?.toString() ?: throw MessagingException(MessagingFailure.Unavailable, ProviderError.InvalidFormatting, false)))
            entity.type == "mentionName" -> request("textEntityTypeMentionName", "user_id" to
                (entity.remoteId?.toLongOrNull()?.takeIf { it > 0 } ?: throw MessagingException(MessagingFailure.Unavailable, ProviderError.InvalidFormatting, false)))
            entity.type == "textUrl" -> request("textEntityTypeTextUrl", "url" to entity.data.orEmpty())
            entity.type == "preCode" -> request("textEntityTypePreCode", "language" to entity.data.orEmpty())
            entity.type == "mediaTimestamp" -> request("textEntityTypeMediaTimestamp", "media_timestamp" to
                (entity.data?.toIntOrNull()?.takeIf { it >= 0 } ?: throw MessagingException(MessagingFailure.Unavailable, ProviderError.InvalidFormatting, false)))
            entity.providerData is TelegramEntityData -> JSONObject((entity.providerData as TelegramEntityData).typeJson).also {
                if (!it.optString("@type").startsWith("textEntityType")) throw MessagingException(MessagingFailure.Unavailable, ProviderError.InvalidFormatting, false)
            }
            else -> throw MessagingException(MessagingFailure.Unavailable, ProviderError.InvalidFormatting, false)
        }
        request("textEntity", "offset" to entity.offset, "length" to entity.length, "type" to type)
    }
    return request("formattedText", "text" to value.text, "entities" to JSONArray(entities))
}
internal fun expressionText(value: com.vector.core.media.ExpressionMessage.Text) = CoreText(value.text,
    (value.entities + value.emoji.map { CoreTextEntity(it.offset, it.length, "customEmoji", it.id.toString()) }).distinct())

/** Only fixed categories escape this boundary. Raw TDLib errors never leave this function. */
internal fun messagingError(result: JSONObject): MessagingException {
    val message = result.safeText("message")
    val code = when {
        result.optInt("code") == 429 -> ProviderError.RateLimited
        result.optInt("code") == 401 -> ProviderError.AuthenticationRequired
        result.optInt("code") == 403 || message.contains("PREMIUM", true) -> ProviderError.PermissionDenied
        message.contains("MESSAGE_NOT_FOUND") || message.contains("MESSAGE_ID_INVALID") -> ProviderError.MessageNotFound
        message.contains("CHAT_NOT_FOUND") || message.contains("CHAT_ID_INVALID") -> ProviderError.ChatNotFound
        message.contains("FILE") && (message.contains("NOT_FOUND") || message.contains("INVALID") || message.contains("EMPTY")) -> ProviderError.FileUnavailable
        message.contains("MEDIA") && message.contains("UNSUPPORTED") -> ProviderError.UnsupportedMedia
        message.contains("UPLOAD") -> ProviderError.UploadFailed
        result.optInt("code") in 500..599 || result.optInt("code") == 0 -> ProviderError.NetworkUnavailable
        else -> ProviderError.ProviderFailure
    }
    return MessagingException(when (code) { ProviderError.PermissionDenied -> MessagingFailure.Forbidden
        ProviderError.NetworkUnavailable -> MessagingFailure.Network; else -> MessagingFailure.Unavailable }, code, false)
}
