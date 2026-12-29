package com.vector.messenger.telegram

import com.vector.core.messaging.*
import com.vector.core.profile.ProfilePhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import com.vector.core.model.*
import com.vector.core.provider.ProviderError

/** Typed adapter over the original manager. No JNI client or receive coroutine is created here. */
class TdlibMessagingClient(private val manager: TdlibClientManager, private val expectedAccount: Long? = null, private val archive: com.vector.messenger.feature.antidelete.AntiDeleteStore? = null) : TelegramMessagingClient {
    override val connection = manager.connection
    private val nativeDialogs = Mutex()
    private val openedChats = mutableSetOf<Long>()
    private var dialogEpoch = -1L
    private var dialogOwner = 0L
    private fun account() = expectedAccount ?: manager.messagingAccount
    private val liveUpdates = manager.messagingUpdates.mapNotNull { update ->
        val copies = try {
            val owner = archive?.processingAccount(account()) ?: account()
            if (archive != null && update.optString("@type") == "updateNewMessage") {
                val chat = update.optJSONObject("message")?.optLong("chat_id") ?: 0L
                if (owner != 0L && archive.needsChat(owner,chat)) {
                    val raw = manager.messagingRequest(request("getChat","chat_id" to chat),owner)
                    if (raw.optString("@type") == "chat") archive.rememberChat(owner,raw)
                }
            }
            archive?.process(owner, update).orEmpty()
        }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { archive?.captureFailed(account()); android.util.Log.w("DefaultAntiDelete", "Archive operation unavailable; Telegram update continues"); emptyList() }
        try { mapChatUpdate(update, manager::messagingPhoto)?.let { mapped ->
            if (mapped is ChatUpdate.Deleted) mapped.copy(preserved = copies) else mapped
        } } catch (_: Exception) { null }
    }.flowOn(Dispatchers.IO)
    override val updates: Flow<ChatUpdate> = if (archive == null) liveUpdates else merge(liveUpdates,
        archive.updates.filter { it.account == account() }.map { ChatUpdate.LocalCopiesChanged(it.chat) })
    override suspend fun preserved(chatId: Long, low: Long, high: Long, limit: Int) =
        archive?.history(account(),chatId,low,high,limit).orEmpty()
    override suspend fun removePreserved(chatId: Long, messageId: Long) { archive?.remove(account(),chatId,messageId) }
    private suspend fun call(payload: JSONObject, requiredAccount: Long? = expectedAccount): JSONObject {
        val deletion = payload.optString("@type") == "deleteMessages"
        val ids = payload.optJSONArray("message_ids")?.let { a -> (0 until a.length()).map { a.optLong(it) } }.orEmpty()
        val owner = requiredAccount ?: account(); val chat = payload.optLong("chat_id")
        if (deletion) try { archive?.localRequest(owner,chat,ids,null) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { android.util.Log.w("DefaultAntiDelete","Local deletion tracking unavailable") }
        val result = try { manager.messagingRequest(payload, owner.takeIf { it > 0 }) }
        catch (failure: Exception) {
            // The request may have reached Telegram before a timeout/cancellation. Keep the
            // local intent until its update or bounded expiry; an explicit TDLib error clears it.
            throw failure
        }
        if (deletion && result.optString("@type") in setOf("ok", "error")) try { archive?.localRequest(owner,chat,ids,true,result.optString("@type") == "ok") }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { android.util.Log.w("DefaultAntiDelete","Local deletion tracking cleanup unavailable") }
        if (result.optString("@type") == "error") throw messagingError(result)
        return result
    }
    private fun list(archived: Boolean) = request(if (archived) "chatListArchive" else "chatListMain")
    override suspend fun canForward(chatId: Long, ids: List<Long>): Boolean {
        require(ids.size in 1..100 && ids.distinct().size == ids.size)
        val owner = account().takeIf { it > 0 } ?: throw MessagingException(MessagingFailure.Unavailable, ProviderError.AuthenticationRequired, false)
        for (batch in ids.chunked(8)) {
            val allowed = kotlinx.coroutines.coroutineScope { batch.map { id -> async {
                call(request("getMessageProperties", "chat_id" to chatId, "message_id" to id), owner).optBoolean("can_be_forwarded")
            } }.map { it.await() } }
            if (allowed.any { !it }) return false
        }
        return true
    }
    override suspend fun forwardMessages(chatId: Long, ids: List<Long>, destination: Long): List<com.vector.core.Message> {
        val owner = account().takeIf { it > 0 } ?: throw MessagingException(MessagingFailure.Unavailable, ProviderError.AuthenticationRequired, false)
        if (!canForward(chatId, ids)) throw MessagingException(MessagingFailure.Forbidden)
        val permissions = linkedSetOf<String>()
        for (id in ids) {
            val message = call(request("getMessage", "chat_id" to chatId, "message_id" to id), owner)
            if (message.optBoolean("has_protected_content") || restricted(message)) throw MessagingException(MessagingFailure.Forbidden)
            permissions += when (message.optJSONObject("content")?.optString("@type")) {
                "messagePhoto" -> "can_send_photos"; "messageVideo" -> "can_send_videos"
                "messageVideoNote" -> "can_send_video_notes"; "messageVoiceNote" -> "can_send_voice_notes"
                "messageDocument" -> "can_send_documents"; "messageAudio" -> "can_send_audios"
                "messageSticker", "messageAnimation", "messageAnimatedEmoji", "messageDice" -> "can_send_other_messages"
                "messagePoll" -> "can_send_polls"; else -> "can_send_basic_messages"
            }
        }
        for (permission in permissions) if (!sendingPermission(destination, permission, owner)) throw MessagingException(MessagingFailure.Forbidden)
        return call(request("forwardMessages", "chat_id" to destination, "topic_id" to null, "from_chat_id" to chatId,
            "message_ids" to JSONArray(ids.sorted()), "options" to null, "send_copy" to false, "remove_caption" to false), owner)
            .optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty()
    }
    override suspend fun deletionPermission(chatId: Long, messageId: Long): com.vector.core.MessageDeletePermissions {
        val owner = account().takeIf { it != 0L } ?: throw MessagingException(MessagingFailure.Unavailable)
        val properties = call(request("getMessageProperties", "chat_id" to chatId, "message_id" to messageId), owner)
        if (properties.optString("@type") != "messageProperties") throw MessagingException(MessagingFailure.Unavailable)
        return com.vector.core.MessageDeletePermissions(properties.optBoolean("can_be_deleted_only_for_self"), properties.optBoolean("can_be_deleted_for_all_users"))
    }
    override suspend fun deleteMessages(chatId: Long, ids: List<Long>, revoke: Boolean) {
        require(ids.isNotEmpty() && ids.size <= 100 && ids.distinct().size == ids.size)
        val owner = account().takeIf { it != 0L } ?: throw MessagingException(MessagingFailure.Unavailable)
        val result = call(request("deleteMessages", "chat_id" to chatId, "message_ids" to JSONArray(ids), "revoke" to revoke), owner)
        if (result.optString("@type") != "ok") throw MessagingException(MessagingFailure.Unavailable)
    }
    override suspend fun sendExpression(chatId: Long, content: com.vector.core.media.ExpressionMessage, replyTo: Long?): com.vector.core.Message {
        val owner = account()
        val reply = replyTo?.let { request("inputMessageReplyToMessage", "message_id" to it, "quote" to null, "checklist_task_id" to 0, "poll_option_id" to "") }
        if (content is com.vector.core.media.ExpressionMessage.Text) {
            val adapter = TdlibExpressionClient(manager)
            for (emoji in expressionText(content).entities.filter { it.type == "customEmoji" })
                if (!adapter.canUseCustom(chatId, emoji.remoteId?.toLongOrNull() ?: throw MessagingException(MessagingFailure.Unavailable, ProviderError.InvalidFormatting, false))) throw MessagingException(MessagingFailure.Forbidden)
        }
        val inputContent = when (content) {
            is com.vector.core.media.ExpressionMessage.Sticker -> request("inputMessageSticker", "sticker" to request("inputSticker",
                "sticker" to input(content.fileId), "thumbnail" to null, "width" to content.width, "height" to content.height), "emoji" to content.emoji)
            is com.vector.core.media.ExpressionMessage.Animation -> request("inputMessageAnimation", "animation" to request("inputAnimation",
                "animation" to input(content.fileId), "thumbnail" to null, "added_sticker_file_ids" to JSONArray(), "duration" to content.duration,
                "width" to content.width, "height" to content.height), "caption" to request("formattedText", "text" to "", "entities" to JSONArray()),
                "show_caption_above_media" to false, "has_spoiler" to false)
            is com.vector.core.media.ExpressionMessage.Text -> request("inputMessageText", "text" to nativeFormattedText(expressionText(content)), "link_preview_options" to null, "clear_draft" to false)
            is com.vector.core.media.ExpressionMessage.Inline -> null
        }
        val payload = when {
            content is com.vector.core.media.ExpressionMessage.Inline -> request("sendInlineQueryResultMessage", "chat_id" to chatId, "topic_id" to null,
                "reply_to" to reply, "options" to null, "query_id" to content.queryId.toString(), "result_id" to content.resultId, "hide_via_bot" to true)
            content is com.vector.core.media.ExpressionMessage.Text && content.editId != null -> {
                if (!call(request("getMessageProperties", "chat_id" to chatId, "message_id" to content.editId), owner).optBoolean("can_be_edited"))
                    throw MessagingException(MessagingFailure.Forbidden)
                request("editMessageText", "chat_id" to chatId, "message_id" to content.editId, "reply_markup" to null, "input_message_content" to inputContent)
            }
            else -> request("sendMessage", "chat_id" to chatId, "topic_id" to null, "reply_to" to reply,
                "options" to null, "reply_markup" to null, "input_message_content" to inputContent)
        }
        val sent = mapTelegramMessage(call(payload, owner))
        if (content is com.vector.core.media.ExpressionMessage.Sticker) {
            try { call(request("addRecentSticker", "is_attached" to false, "sticker" to input(content.fileId)), owner) }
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
    override suspend fun chat(chatId: Long): TelegramChat {
        val owner = account()
        val raw = call(request("getChat", "chat_id" to chatId), owner); archive?.rememberChat(owner,raw)
        val mapped = mapTelegramChat(raw, manager::messagingPhoto)
        if (mapped.chat.kind != com.vector.core.ChatKind.Channel) return mapped
        val publish = try {
            val group = call(request("getSupergroup", "supergroup_id" to mapped.peerId), owner)
            !restricted(raw) && !restricted(group) && channelCanPublish(group.optJSONObject("status"))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        return mapped.copy(chat = mapped.chat.copy(canSend = publish, canSendPhotos = publish, canSendDocuments = publish))
    }
    override suspend fun historyAround(chatId: Long, anchor: Long, newer: Int, limit: Int) =
        call(request("getChatHistory", "chat_id" to chatId, "from_message_id" to anchor, "offset" to -newer.coerceIn(1, 99),
            "limit" to limit.coerceIn(newer.coerceIn(1, 99) + 1, 100), "only_local" to false))
            .optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty().let { mergeLocal(chatId,it,anchor,limit,newer=true) }
    override suspend fun localHistory(chatId: Long, fromId: Long, limit: Int) =
        call(request("getChatHistory", "chat_id" to chatId, "from_message_id" to fromId, "offset" to 0,
            "limit" to limit.coerceIn(1, 100), "only_local" to true)).optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty().let { mergeLocal(chatId,it,fromId,limit) }
    override suspend fun history(chatId: Long, fromId: Long, limit: Int) =
        call(request("getChatHistory", "chat_id" to chatId, "from_message_id" to fromId, "offset" to 0,
            "limit" to limit.coerceIn(1, 100), "only_local" to false)).optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty().let { mergeLocal(chatId,it,fromId,limit) }
    private suspend fun mergeLocal(chat: Long, live: List<com.vector.core.Message>, anchor: Long, limit: Int, newer: Boolean = false): List<com.vector.core.Message> {
        if (archive == null || account() == 0L) return live
        if(newer && anchor==Long.MAX_VALUE)return emptyList()
        val applicable=if(newer)live.filter {it.id>anchor} else if(anchor>0)live.filter {it.id<anchor} else live
        // A page containing only its inclusive anchor must not hide archive-only history.
        val low = if (newer) anchor+1 else applicable.minOfOrNull { it.id } ?: 0L
        val high = if (newer) applicable.maxOfOrNull { it.id } ?: Long.MAX_VALUE else if(anchor>0)anchor-1 else Long.MAX_VALUE
        val local = try { archive.history(account(),chat,low,high,limit,ascending=newer) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return live }
        val merged = (applicable + local).associateBy { it.id }.values
        return if (newer) merged.sortedBy { it.id }.take(limit).asReversed() else merged.sortedByDescending { it.id }.take(limit)
    }
    override suspend fun sendText(chatId: Long, text: String, replyTo: Long?) = mapTelegramMessage(call(
        request("sendMessage", "chat_id" to chatId, "topic_id" to null, "reply_to" to replyTo?.let {
            request("inputMessageReplyToMessage", "message_id" to it, "quote" to null, "checklist_task_id" to 0, "poll_option_id" to "") },
            "options" to null, "reply_markup" to null, "input_message_content" to request("inputMessageText",
                "text" to request("formattedText", "text" to text, "entities" to JSONArray()), "link_preview_options" to null, "clear_draft" to false))))
    override suspend fun toggleReaction(chatId: Long, messageId: Long, emoji: String): List<com.vector.core.MessageReaction> {
        val owner = account()
        suspend fun scopedCall(payload: JSONObject) = call(payload, owner)
        fun sameEmoji(value: String) = value.replace("\uFE0F", "") == emoji.replace("\uFE0F", "")
        suspend fun current() = scopedCall(request("getMessage", "chat_id" to chatId, "message_id" to messageId))
        val chosen = mapMessageReactions(current().optJSONObject("interaction_info")).firstOrNull { sameEmoji(it.emoji) && it.chosen }
        var selectedEmoji = chosen?.emoji ?: emoji
        if (chosen == null) {
            val available = scopedCall(request("getMessageAvailableReactions", "chat_id" to chatId, "message_id" to messageId, "row_size" to 8))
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
        scopedCall(if (chosen != null) request("removeMessageReaction", "chat_id" to chatId, "message_id" to messageId, "reaction_type" to type)
            else request("addMessageReaction", "chat_id" to chatId, "message_id" to messageId, "reaction_type" to type,
                "is_big" to false, "update_recent_reactions" to true))
        return mapMessageReactions(current().optJSONObject("interaction_info"))
    }
    override suspend fun editText(chatId: Long, messageId: Long, text: String): com.vector.core.Message {
        val owner = account()
        suspend fun scopedCall(payload: JSONObject) = call(payload, owner)
        val properties = scopedCall(request("getMessageProperties", "chat_id" to chatId, "message_id" to messageId))
        if (!properties.optBoolean("can_be_edited")) throw MessagingException(MessagingFailure.Forbidden)
        return mapTelegramMessage(scopedCall(request("editMessageText", "chat_id" to chatId, "message_id" to messageId,
            "reply_markup" to null, "input_message_content" to request("inputMessageText",
                "text" to request("formattedText", "text" to text, "entities" to JSONArray()),
                "link_preview_options" to null, "clear_draft" to false))))
    }
    override suspend fun videoPermission(chatId: Long) = sendingPermission(chatId, "can_send_videos", expectedAccount)
    override suspend fun photoPermission(chatId: Long, document: Boolean): Boolean {
        return sendingPermission(chatId, if (document) "can_send_documents" else "can_send_photos", expectedAccount)
    }
    private suspend fun sendingPermission(chatId: Long, permission: String, owner: Long?): Boolean {
        val chat = call(request("getChat", "chat_id" to chatId), owner)
        val type = chat.optJSONObject("type") ?: return false
        val allowed = chat.optJSONObject("permissions")?.optBoolean(permission) == true
        val group = when (type.optString("@type")) {
            "chatTypeBasicGroup" -> call(request("getBasicGroup", "basic_group_id" to type.optLong("basic_group_id")), owner)
            "chatTypeSupergroup" -> call(request("getSupergroup", "supergroup_id" to type.optLong("supergroup_id")), owner)
            "chatTypePrivate" -> return allowed
            else -> return false
        }
        if (group.optBoolean("is_channel")) return !restricted(group) && channelCanPublish(group.optJSONObject("status"))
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
        val owner = account()
        require(photos.size in 1..10)
        require(photos.none { it.document } || (photos.size == 1 && photos.single().document))
        val formatted = CoreText(caption, (photos.first().captionEntities + photos.first().customEmoji.map { CoreTextEntity(it.offset, it.length, "customEmoji", it.id.toString()) }).distinct())
        for (emoji in formatted.entities.filter { it.type == "customEmoji" }) if (!TdlibExpressionClient(manager).canUseCustom(chatId,
            emoji.remoteId?.toLongOrNull() ?: throw MessagingException(MessagingFailure.Unavailable, ProviderError.InvalidFormatting, false))) throw MessagingException(MessagingFailure.Forbidden)
        fun captionText(text: String, entities: List<com.vector.core.media.CustomEmoji>) = nativeFormattedText(
            if (text == caption) formatted else CoreText(text, entities.map { CoreTextEntity(it.offset, it.length, "customEmoji", it.id.toString()) }))
        val contents = photos.mapIndexed { index, photo -> if (photo.document) request("inputMessageDocument",
            "document" to request("inputDocument", "document" to request("inputFileLocal", "path" to photo.path),
                "thumbnail" to null, "disable_content_type_detection" to true),
            "caption" to captionText(caption, photo.customEmoji)) else if (photo.videoSeconds > 0) request("inputMessageVideo",
            "video" to request("inputVideo", "video" to request("inputFileLocal", "path" to photo.path),
                "thumbnail" to null, "cover" to null, "start_timestamp" to 0, "added_sticker_file_ids" to JSONArray(),
                "duration" to photo.videoSeconds, "width" to photo.width, "height" to photo.height, "supports_streaming" to false),
            "caption" to if (index == 0) captionText(caption, photo.customEmoji) else nativeFormattedText(CoreText("")),
            "show_caption_above_media" to false, "self_destruct_type" to null, "has_spoiler" to false)
            else request("inputMessagePhoto",
            "photo" to request("inputPhoto", "photo" to request("inputFileLocal", "path" to photo.path),
                "thumbnail" to null, "video" to null, "added_sticker_file_ids" to JSONArray(), "width" to photo.width, "height" to photo.height),
            "caption" to captionText(if (index == 0) caption else "", if (index == 0) photo.customEmoji else emptyList()),
            "show_caption_above_media" to false, "self_destruct_type" to null, "has_spoiler" to false) }
        val payload = request(if (photos.size == 1) "sendMessage" else "sendMessageAlbum",
            "chat_id" to chatId, "topic_id" to null, "options" to null,
            "reply_to" to replyTo?.let { request("inputMessageReplyToMessage", "message_id" to it, "quote" to null, "checklist_task_id" to 0, "poll_option_id" to "") })
        if (photos.size == 1) payload.put("reply_markup", JSONObject.NULL).put("input_message_content", contents.single())
        else payload.put("input_message_contents", JSONArray(contents))
        val result = call(payload, owner)
        val messages = if (photos.size == 1) listOf(mapTelegramMessage(result))
            else result.optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty()
        if (messages.size != photos.size) throw MessagingException(MessagingFailure.Network)
        return messages
    }
    override suspend fun cancelPhotoSend(chatId: Long, messageId: Long) {
        val owner = account()
        suspend fun scopedCall(payload: JSONObject) = call(payload, owner)
        val message = scopedCall(request("getMessage", "chat_id" to chatId, "message_id" to messageId))
        if (message.optJSONObject("content")?.optString("@type") !in setOf("messagePhoto", "messageVideo", "messageDocument", "messageVideoNote", "messageSticker", "messageAnimation") ||
            message.optJSONObject("sending_state")?.optString("@type") !in setOf("messageSendingStatePending", "messageSendingStateFailed"))
            throw MessagingException(MessagingFailure.Forbidden)
        // Only the temporary sending ID is deleted. Never resolve it to a delivered replacement.
        scopedCall(request("deleteMessages", "chat_id" to chatId, "message_ids" to JSONArray().put(messageId), "revoke" to false))
    }
    override suspend fun sendVideoNote(chatId: Long, clip: com.vector.core.media.VideoNoteClip, replyTo: Long?): com.vector.core.Message {
        val owner = account()
        require(clip.duration in 1..60 && clip.length in 1..640)
        val chat = call(request("getChat", "chat_id" to chatId), owner)
        val type = chat.optJSONObject("type")
        val group = when (type?.optString("@type")) {
            "chatTypeBasicGroup" -> call(request("getBasicGroup", "basic_group_id" to type.optLong("basic_group_id")), owner)
            "chatTypeSupergroup" -> call(request("getSupergroup", "supergroup_id" to type.optLong("supergroup_id")), owner)
            else -> null
        }
        val status = group?.optJSONObject("status")
        val allowed = if (group?.optBoolean("is_channel") == true) !restricted(group) && channelCanPublish(status)
        else when (status?.optString("@type")) {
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
                "self_destruct_type" to null)), owner))
    }
    override suspend fun sendVoice(chatId: Long, clip: com.vector.core.audio.VoiceClip, replyTo: Long?) = mapTelegramMessage(call(
        voiceMessageRequest(chatId, clip, replyTo)))
    override suspend fun resend(chatId: Long, messageId: Long) = call(request("resendMessages", "chat_id" to chatId,
        "message_ids" to JSONArray().put(messageId), "quote" to null, "paid_message_star_count" to 0)).optJSONArray("messages")?.objects()?.map(::mapTelegramMessage).orEmpty()
    private fun synchronizeNativeDialogs(owner: Long, epoch: Long) {
        if (dialogOwner == owner && dialogEpoch == epoch) return
        openedChats.clear()
        dialogOwner = owner
        dialogEpoch = epoch
    }

    private suspend fun ensureNativeChatOpen(chatId: Long, owner: Long): Boolean {
        if (chatId in openedChats) return true
        if (!manager.hasActionTarget(chatId)) call(request("getChat", "chat_id" to chatId), owner)
        val result = call(request("openChat", "chat_id" to chatId), owner)
        return !result.optBoolean("@default_read_suppressed") && openedChats.add(chatId)
    }

    override suspend fun openChat(chatId: Long) {
        val owner = account()
        val epoch = manager.expressionEpoch
        nativeDialogs.withLock {
            if (owner == 0L || owner != manager.messagingAccount || epoch != manager.expressionEpoch) return@withLock
            synchronizeNativeDialogs(owner, epoch)
            ensureNativeChatOpen(chatId, owner)
        }
    }

    override suspend fun closeChat(chatId: Long) {
        val owner = account()
        val epoch = manager.expressionEpoch
        try {
            nativeDialogs.withLock {
                if (owner == 0L || owner != manager.messagingAccount || epoch != manager.expressionEpoch) return@withLock
                synchronizeNativeDialogs(owner, epoch)
                // TDLib can flush earlier accepted reads on close. A private visit has no native open to balance.
                if (openedChats.remove(chatId)) call(request("closeChat", "chat_id" to chatId), owner)
            }
        } finally {
            if (owner > 0 && epoch == manager.expressionEpoch) manager.conversationExited(owner, chatId)
        }
    }

    override val readPolicyChanges = manager.readPolicyRevision.asStateFlow()
    override suspend fun view(chatId: Long, ids: List<Long>) { reportViewportRead(chatId, ids) }

    override suspend fun reportViewportRead(chatId: Long, ids: List<Long>): Boolean {
        val owner = account()
        val epoch = manager.expressionEpoch
        val opened = nativeDialogs.withLock {
            if (owner == 0L || owner != manager.messagingAccount || epoch != manager.expressionEpoch) return@withLock false
            synchronizeNativeDialogs(owner, epoch)
            ensureNativeChatOpen(chatId, owner)
        }
        if (!opened || epoch != manager.expressionEpoch) return false
        val result = call(request("viewMessages", "chat_id" to chatId,
            "message_ids" to JSONArray(ids), "source" to request("messageSourceChatHistory"), "force_read" to false), owner)
        return !result.optBoolean("@default_read_suppressed")
    }
    override suspend fun reportReadInteraction(chatId: Long, id: Long, origin: com.vector.core.ghost.ReadReportOrigin): Boolean {
        val owner = account()
        return owner > 0L && manager.reportReadInteraction(owner, chatId, id, origin)
    }
    override suspend fun pin(chatId: Long, archived: Boolean, pinned: Boolean) { call(request("toggleChatIsPinned", "chat_list" to list(archived), "chat_id" to chatId, "is_pinned" to pinned)) }
    override suspend fun archive(chatId: Long, archived: Boolean) { call(request("addChatToList", "chat_id" to chatId, "chat_list" to list(archived))) }
    override suspend fun downloadAvatar(fileId: Int): ProfilePhoto = manager.messagingPhoto(call(request("downloadFile", "file_id" to fileId,
        "priority" to 1, "offset" to 0, "limit" to 0, "synchronous" to false))) ?: ProfilePhoto(fileId)
}
