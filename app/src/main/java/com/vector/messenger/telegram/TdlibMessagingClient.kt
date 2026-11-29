package com.vector.messenger.telegram

import com.vector.core.messaging.*
import com.vector.core.profile.ProfilePhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

/** Typed adapter over the original manager. No JNI client or receive coroutine is created here. */
class TdlibMessagingClient(private val manager: TdlibClientManager, private val expectedAccount: Long? = null) : TelegramMessagingClient {
    override val connection = manager.connection
    override val updates = manager.messagingUpdates.mapNotNull { update ->
        try { mapChatUpdate(update, manager::messagingPhoto) } catch (_: Exception) { null }
    }.flowOn(Dispatchers.IO)
    private suspend fun call(payload: JSONObject): JSONObject {
        val result = manager.messagingRequest(payload, expectedAccount)
        if (result.optString("@type") == "error" && result.safeText("message").contains("PREMIUM", true)) throw MessagingException(MessagingFailure.Forbidden)
        if (result.optString("@type") == "error") throw MessagingException(when (result.optInt("code")) {
            403 -> MessagingFailure.Forbidden
            in 500..599, 0 -> MessagingFailure.Network
            else -> MessagingFailure.Unavailable
        })
        return result
    }
    private fun list(archived: Boolean) = request(if (archived) "chatListArchive" else "chatListMain")
    override suspend fun sendExpression(chatId: Long, content: com.vector.core.media.ExpressionMessage, replyTo: Long?): com.vector.core.Message {
        val reply = replyTo?.let { request("inputMessageReplyToMessage", "message_id" to it, "quote" to null, "checklist_task_id" to 0, "poll_option_id" to "") }
        if (content is com.vector.core.media.ExpressionMessage.Text) {
            val adapter = TdlibExpressionClient(manager)
            for (emoji in content.emoji) if (!adapter.canUseCustom(chatId, emoji.id)) throw MessagingException(MessagingFailure.Forbidden)
        }
        val inputContent = when (content) {
            is com.vector.core.media.ExpressionMessage.Sticker -> request("inputMessageSticker", "sticker" to request("inputSticker",
                "sticker" to input(content.fileId), "thumbnail" to null, "width" to content.width, "height" to content.height), "emoji" to content.emoji)
            is com.vector.core.media.ExpressionMessage.Animation -> request("inputMessageAnimation", "animation" to request("inputAnimation",
                "animation" to input(content.fileId), "thumbnail" to null, "added_sticker_file_ids" to JSONArray(), "duration" to content.duration,
                "width" to content.width, "height" to content.height), "caption" to request("formattedText", "text" to "", "entities" to JSONArray()),
                "show_caption_above_media" to false, "has_spoiler" to false)
            is com.vector.core.media.ExpressionMessage.Text -> request("inputMessageText", "text" to request("formattedText", "text" to content.text,
                "entities" to JSONArray(content.emoji.map { emoji ->
                    require(emoji.offset >= 0 && emoji.length > 0 && emoji.offset + emoji.length <= content.text.length)
                    request("textEntity", "offset" to emoji.offset, "length" to emoji.length,
                        "type" to request("textEntityTypeCustomEmoji", "custom_emoji_id" to emoji.id.toString()))
                })), "link_preview_options" to null, "clear_draft" to false)
            is com.vector.core.media.ExpressionMessage.Inline -> null
        }
        val payload = when {
            content is com.vector.core.media.ExpressionMessage.Inline -> request("sendInlineQueryResultMessage", "chat_id" to chatId, "topic_id" to null,
                "reply_to" to reply, "options" to null, "query_id" to content.queryId.toString(), "result_id" to content.resultId, "hide_via_bot" to true)
            content is com.vector.core.media.ExpressionMessage.Text && content.editId != null -> {
                if (!call(request("getMessageProperties", "chat_id" to chatId, "message_id" to content.editId)).optBoolean("can_be_edited"))
                    throw MessagingException(MessagingFailure.Forbidden)
                request("editMessageText", "chat_id" to chatId, "message_id" to content.editId, "reply_markup" to null, "input_message_content" to inputContent)
            }
            else -> request("sendMessage", "chat_id" to chatId, "topic_id" to null, "reply_to" to reply,
                "options" to null, "reply_markup" to null, "input_message_content" to inputContent)
        }
        val sent = mapTelegramMessage(call(payload))
        if (content is com.vector.core.media.ExpressionMessage.Sticker) {
            try { call(request("addRecentSticker", "is_attached" to false, "sticker" to input(content.fileId))) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Sending already succeeded; recents must never trigger a retry. */ }
        }
        return sent
    }
    override suspend fun loadChats(archived: Boolean, limit: Int): Boolean {
        val result = manager.messagingRequest(request("loadChats", "chat_list" to list(archived), "limit" to limit))
        if (result.optString("@type") == "error") {
            if (result.optInt("code") == 404) return false
            throw MessagingException(MessagingFailure.Unavailable)
        }
        return true
    }
    override suspend fun chat(chatId: Long) = mapTelegramChat(call(request("getChat", "chat_id" to chatId)), manager::messagingPhoto)
    override suspend fun historyAround(chatId: Long, anchor: Long, newer: Int, limit: Int) =
        call(request("getChatHistory", "chat_id" to chatId, "from_message_id" to anchor, "offset" to -newer.coerceIn(1, 99),
            "limit" to limit.coerceIn(newer.coerceIn(1, 99) + 1, 100), "only_local" to false))
            .optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty()
    override suspend fun localHistory(chatId: Long, fromId: Long, limit: Int) =
        call(request("getChatHistory", "chat_id" to chatId, "from_message_id" to fromId, "offset" to 0,
            "limit" to limit.coerceIn(1, 100), "only_local" to true)).optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty()
    override suspend fun history(chatId: Long, fromId: Long, limit: Int) =
        call(request("getChatHistory", "chat_id" to chatId, "from_message_id" to fromId, "offset" to 0,
            "limit" to limit.coerceIn(1, 100), "only_local" to false)).optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty()
    override suspend fun sendText(chatId: Long, text: String, replyTo: Long?) = mapTelegramMessage(call(
        request("sendMessage", "chat_id" to chatId, "topic_id" to null, "reply_to" to replyTo?.let {
            request("inputMessageReplyToMessage", "message_id" to it, "quote" to null, "checklist_task_id" to 0, "poll_option_id" to "") },
            "options" to null, "reply_markup" to null, "input_message_content" to request("inputMessageText",
                "text" to request("formattedText", "text" to text, "entities" to JSONArray()), "link_preview_options" to null, "clear_draft" to false))))
    override suspend fun toggleReaction(chatId: Long, messageId: Long, emoji: String): List<com.vector.core.MessageReaction> {
        fun sameEmoji(value: String) = value.replace("\uFE0F", "") == emoji.replace("\uFE0F", "")
        suspend fun current() = call(request("getMessage", "chat_id" to chatId, "message_id" to messageId))
        val chosen = mapMessageReactions(current().optJSONObject("interaction_info")).firstOrNull { sameEmoji(it.emoji) && it.chosen }
        var selectedEmoji = chosen?.emoji ?: emoji
        if (chosen == null) {
            val available = call(request("getMessageAvailableReactions", "chat_id" to chatId, "message_id" to messageId, "row_size" to 8))
            val allowed = listOf("top_reactions", "recent_reactions", "popular_reactions").any { key ->
                available.optJSONArray(key)?.objects()?.any { reaction ->
                    val type = reaction.optJSONObject("type")
                    val matches = type?.optString("@type") == "reactionTypeEmoji" && sameEmoji(type.safeText("emoji"))
                    if (matches) selectedEmoji = type!!.safeText("emoji")
                    matches
                } == true
            }
            if (!allowed || available.optJSONObject("unavailability_reason") != null) throw MessagingException(MessagingFailure.Forbidden)
        }
        val type = request("reactionTypeEmoji", "emoji" to selectedEmoji)
        call(if (chosen != null) request("removeMessageReaction", "chat_id" to chatId, "message_id" to messageId, "reaction_type" to type)
            else request("addMessageReaction", "chat_id" to chatId, "message_id" to messageId, "reaction_type" to type,
                "is_big" to false, "update_recent_reactions" to true))
        return mapMessageReactions(current().optJSONObject("interaction_info"))
    }
    override suspend fun editText(chatId: Long, messageId: Long, text: String): com.vector.core.Message {
        val properties = call(request("getMessageProperties", "chat_id" to chatId, "message_id" to messageId))
        if (!properties.optBoolean("can_be_edited")) throw MessagingException(MessagingFailure.Forbidden)
        return mapTelegramMessage(call(request("editMessageText", "chat_id" to chatId, "message_id" to messageId,
            "reply_markup" to null, "input_message_content" to request("inputMessageText",
                "text" to request("formattedText", "text" to text, "entities" to JSONArray()),
                "link_preview_options" to null, "clear_draft" to false))))
    }
    override suspend fun photoPermission(chatId: Long, document: Boolean): Boolean {
        val chat = call(request("getChat", "chat_id" to chatId))
        val type = chat.optJSONObject("type") ?: return false
        val permission = if (document) "can_send_documents" else "can_send_photos"
        val allowed = chat.optJSONObject("permissions")?.optBoolean(permission) == true
        val group = when (type.optString("@type")) {
            "chatTypeBasicGroup" -> call(request("getBasicGroup", "basic_group_id" to type.optLong("basic_group_id")))
            "chatTypeSupergroup" -> call(request("getSupergroup", "supergroup_id" to type.optLong("supergroup_id")))
            "chatTypePrivate" -> return allowed
            else -> return false
        }
        val status = group.optJSONObject("status") ?: return false
        return when (status.optString("@type")) {
            "chatMemberStatusCreator" -> true
            "chatMemberStatusAdministrator" -> !group.optBoolean("is_channel") || status.optJSONObject("rights")?.optBoolean("can_post_messages") == true
            "chatMemberStatusRestricted" -> status.optBoolean("is_member") && status.optJSONObject("permissions")?.optBoolean(permission) == true
            "chatMemberStatusMember" -> allowed
            else -> false
        }
    }
    override suspend fun sendPhotos(chatId: Long, photos: List<com.vector.core.media.UploadPhoto>, caption: String, replyTo: Long?): List<com.vector.core.Message> {
        require(photos.size in 1..10)
        require(photos.none { it.document } || (photos.size == 1 && photos.single().document))
        for (emoji in photos.first().customEmoji) if (!TdlibExpressionClient(manager).canUseCustom(chatId, emoji.id)) throw MessagingException(MessagingFailure.Forbidden)
        fun captionText(text: String, entities: List<com.vector.core.media.CustomEmoji>) = request("formattedText", "text" to text,
            "entities" to JSONArray(entities.map { request("textEntity", "offset" to it.offset, "length" to it.length,
                "type" to request("textEntityTypeCustomEmoji", "custom_emoji_id" to it.id.toString())) }))
        val contents = photos.mapIndexed { index, photo -> if (photo.document) request("inputMessageDocument",
            "document" to request("inputDocument", "document" to request("inputFileLocal", "path" to photo.path),
                "thumbnail" to null, "disable_content_type_detection" to true),
            "caption" to captionText(caption, photo.customEmoji)) else request("inputMessagePhoto",
            "photo" to request("inputPhoto", "photo" to request("inputFileLocal", "path" to photo.path),
                "thumbnail" to null, "video" to null, "added_sticker_file_ids" to JSONArray(), "width" to photo.width, "height" to photo.height),
            "caption" to captionText(if (index == 0) caption else "", if (index == 0) photo.customEmoji else emptyList()),
            "show_caption_above_media" to false, "self_destruct_type" to null, "has_spoiler" to false) }
        val payload = request(if (photos.size == 1) "sendMessage" else "sendMessageAlbum",
            "chat_id" to chatId, "topic_id" to null, "options" to null,
            "reply_to" to replyTo?.let { request("inputMessageReplyToMessage", "message_id" to it, "quote" to null, "checklist_task_id" to 0, "poll_option_id" to "") })
        if (photos.size == 1) payload.put("reply_markup", JSONObject.NULL).put("input_message_content", contents.single())
        else payload.put("input_message_contents", JSONArray(contents))
        val result = call(payload)
        val messages = if (photos.size == 1) listOf(mapTelegramMessage(result))
            else result.optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty()
        if (messages.size != photos.size) throw MessagingException(MessagingFailure.Network)
        return messages
    }
    override suspend fun cancelPhotoSend(chatId: Long, messageId: Long) {
        val message = call(request("getMessage", "chat_id" to chatId, "message_id" to messageId))
        if (message.optJSONObject("content")?.optString("@type") !in setOf("messagePhoto", "messageDocument", "messageVideoNote", "messageSticker", "messageAnimation") ||
            message.optJSONObject("sending_state")?.optString("@type") !in setOf("messageSendingStatePending", "messageSendingStateFailed"))
            throw MessagingException(MessagingFailure.Forbidden)
        // Only the temporary sending ID is deleted. Never resolve it to a delivered replacement.
        call(request("deleteMessages", "chat_id" to chatId, "message_ids" to JSONArray().put(messageId), "revoke" to false))
    }
    override suspend fun sendVideoNote(chatId: Long, clip: com.vector.core.media.VideoNoteClip, replyTo: Long?): com.vector.core.Message {
        require(clip.duration in 1..60 && clip.length in 1..640)
        val chat = call(request("getChat", "chat_id" to chatId))
        val type = chat.optJSONObject("type")
        val group = when (type?.optString("@type")) {
            "chatTypeBasicGroup" -> call(request("getBasicGroup", "basic_group_id" to type.optLong("basic_group_id")))
            "chatTypeSupergroup" -> call(request("getSupergroup", "supergroup_id" to type.optLong("supergroup_id")))
            else -> null
        }
        val status = group?.optJSONObject("status")
        val allowed = when (status?.optString("@type")) {
            "chatMemberStatusCreator" -> true
            "chatMemberStatusAdministrator" -> group?.optBoolean("is_channel") != true || status.optJSONObject("rights")?.optBoolean("can_post_messages") == true
            "chatMemberStatusRestricted" -> status.optBoolean("is_member") && status.optJSONObject("permissions")?.optBoolean("can_send_video_notes") == true
            "chatMemberStatusBanned", "chatMemberStatusLeft" -> false
            else -> chat.optJSONObject("permissions")?.optBoolean("can_send_video_notes") == true
        }
        if (!allowed) throw MessagingException(MessagingFailure.Forbidden)
        val thumbnail = clip.thumbnail?.let { request("inputThumbnail", "thumbnail" to request("inputFileLocal", "path" to it), "width" to 160, "height" to 160) }
        return mapTelegramMessage(call(request("sendMessage", "chat_id" to chatId, "topic_id" to null,
            "reply_to" to replyTo?.let { request("inputMessageReplyToMessage", "message_id" to it, "quote" to null, "checklist_task_id" to 0, "poll_option_id" to "") },
            "options" to null, "reply_markup" to null, "input_message_content" to request("inputMessageVideoNote",
                "video_note" to request("inputVideoNote", "video_note" to request("inputFileLocal", "path" to clip.path), "thumbnail" to thumbnail, "duration" to clip.duration, "length" to clip.length),
                "self_destruct_type" to null))))
    }
    override suspend fun sendVoice(chatId: Long, clip: com.vector.core.audio.VoiceClip, replyTo: Long?) = mapTelegramMessage(call(
        voiceMessageRequest(chatId, clip, replyTo)))
    override suspend fun resend(chatId: Long, messageId: Long) = call(request("resendMessages", "chat_id" to chatId,
        "message_ids" to JSONArray().put(messageId), "quote" to null, "paid_message_star_count" to 0)).optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty()
    override suspend fun openChat(chatId: Long) { call(request("openChat", "chat_id" to chatId)) }
    override suspend fun closeChat(chatId: Long) { call(request("closeChat", "chat_id" to chatId)) }
    override suspend fun view(chatId: Long, ids: List<Long>) { call(request("viewMessages", "chat_id" to chatId, "message_ids" to JSONArray(ids),
        "source" to request("messageSourceChatHistory"), "force_read" to false)) }
    override suspend fun pin(chatId: Long, archived: Boolean, pinned: Boolean) { call(request("toggleChatIsPinned", "chat_list" to list(archived), "chat_id" to chatId, "is_pinned" to pinned)) }
    override suspend fun archive(chatId: Long, archived: Boolean) { call(request("addChatToList", "chat_id" to chatId, "chat_list" to list(archived))) }
    override suspend fun downloadAvatar(fileId: Int): ProfilePhoto = manager.messagingPhoto(call(request("downloadFile", "file_id" to fileId,
        "priority" to 1, "offset" to 0, "limit" to 0, "synchronous" to false))) ?: ProfilePhoto(fileId)
}
