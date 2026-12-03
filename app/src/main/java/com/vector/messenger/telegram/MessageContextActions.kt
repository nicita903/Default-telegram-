package com.vector.messenger.telegram

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

internal data class ContextReaction(val emoji: String, val customId: Long = 0, val chosen: Boolean = false) {
    val key get() = if (customId != 0L) "custom:$customId" else "emoji:$emoji"
    fun type() = if (customId != 0L) request("reactionTypeCustomEmoji", "custom_emoji_id" to customId.toString())
        else request("reactionTypeEmoji", "emoji" to emoji)
}
internal data class ContextActions(val account: Long, val reply: Boolean, val copy: Boolean, val forward: Boolean,
    val edit: Boolean, val delete: Boolean, val pin: Boolean, val pinned: Boolean, val save: Boolean, val report: Boolean)
internal data class ContextReactions(val choices: List<ContextReaction>, val custom: Boolean)
internal data class ContextReport(val done: Boolean=false,val title: String="Report message",
    val options: List<Pair<String,String>> = emptyList(),val textOption: String?=null,val optional: Boolean=false)

/** Small metadata/actions facade over the same authenticated TDLib transport; no extra client or update collector. */
internal suspend fun TdlibExpressionClient.contextActions(chat: Long, id: Long): ContextActions {
    val owner = messageAccount
    return coroutineScope {
        val properties = async { scopedMessageRequest(owner,"getMessageProperties","chat_id" to chat,"message_id" to id) }
        val message = async { scopedMessageRequest(owner,"getMessage","chat_id" to chat,"message_id" to id) }
        val p = properties.await(); val m = message.await()
        ContextActions(owner,p.optBoolean("can_be_replied"),p.optBoolean("can_be_saved"),p.optBoolean("can_be_forwarded"),
            p.optBoolean("can_be_edited"),p.optBoolean("can_be_deleted_only_for_self") || p.optBoolean("can_be_deleted_for_all_users"),
            p.optBoolean("can_be_pinned"),m.optBoolean("is_pinned"),p.optBoolean("can_be_saved"),p.optBoolean("can_report_chat") && !m.optBoolean("is_outgoing"))
    }
}
internal suspend fun TdlibExpressionClient.contextReactions(account: Long, chat: Long, id: Long): ContextReactions {
    val result = scopedMessageRequest(account,"getMessageAvailableReactions","chat_id" to chat,"message_id" to id,"row_size" to 5)
    if (result.optJSONObject("unavailability_reason") != null) return ContextReactions(emptyList(),false)
    val available = listOf("top_reactions","recent_reactions","popular_reactions").flatMap { result.optJSONArray(it)?.objects().orEmpty() }
    val premium = if (available.any { it.optBoolean("needs_premium") } || result.optBoolean("allow_custom_emoji"))
        scopedMessageRequest(account,"getMe").optBoolean("is_premium") else false
    val choices = available.filter { !it.optBoolean("needs_premium") || premium }.mapNotNull { item ->
        val type = item.optJSONObject("type") ?: return@mapNotNull null
        when (type.optString("@type")) {
            "reactionTypeEmoji" -> ContextReaction(type.safeText("emoji"))
            "reactionTypeCustomEmoji" -> ContextReaction("◈",type.exactLong("custom_emoji_id"))
            else -> null // Paid reactions require a separate purchase flow, never a surprise charge.
        }
    }.distinctBy { it.key }
    val customMedia = choices.map { it.customId }.filter { it != 0L }.distinct().chunked(200).flatMap { custom(it) }.associateBy { it.customEmojiId }
    return ContextReactions(choices.map { it.copy(emoji=customMedia[it.customId]?.fallbackEmoji?.ifBlank { "◈" } ?: it.emoji) },
        result.optBoolean("allow_custom_emoji") && premium)
}
internal suspend fun TdlibExpressionClient.contextReact(account: Long, chat: Long, id: Long, reaction: ContextReaction) {
    val message = scopedMessageRequest(account,"getMessage","chat_id" to chat,"message_id" to id)
    val raw = message.optJSONObject("interaction_info")?.opt("reactions")
    val reactions = when (raw) { is JSONArray -> raw; is JSONObject -> raw.optJSONArray("reactions"); else -> null }
    val chosen = reactions?.objects()?.any { value ->
        val type = value.optJSONObject("type")
        value.optBoolean("is_chosen") && if (reaction.customId != 0L) type?.exactLong("custom_emoji_id") == reaction.customId
            else type?.safeText("emoji")?.replace("\uFE0F", "") == reaction.emoji.replace("\uFE0F", "")
    } == true
    if(chosen)scopedMessageRequest(account,"removeMessageReaction","chat_id" to chat,"message_id" to id,"reaction_type" to reaction.type())
    else scopedMessageRequest(account,"addMessageReaction","chat_id" to chat,"message_id" to id,
        "reaction_type" to reaction.type(),"is_big" to false,"update_recent_reactions" to true)
}
internal suspend fun TdlibExpressionClient.contextForward(account: Long, from: Long, id: Long, destination: Long) {
    contextForwardSelection(account,from,listOf(id),destination)
}
internal suspend fun TdlibExpressionClient.contextCanForward(account:Long,from:Long,ids:List<Long>):Boolean {
    require(ids.isNotEmpty() && ids.size<=100 && ids.distinct().size==ids.size)
    return ids.chunked(8).all {batch -> coroutineScope {batch.map {id -> async {
        scopedMessageRequest(account,"getMessageProperties","chat_id" to from,"message_id" to id).optBoolean("can_be_forwarded")
    }}.map {it.await()}.all {it}}}
}
internal suspend fun TdlibExpressionClient.contextForwardSelection(account:Long,from:Long,ids:List<Long>,destination:Long) {
    if(!contextCanForward(account,from,ids))throw ExpressionFailure("The entire selection cannot be forwarded. Nothing was sent.")
    val result = scopedMessageRequest(account,"forwardMessages","chat_id" to destination,"topic_id" to null,"from_chat_id" to from,
        "message_ids" to JSONArray(ids.sorted()),"options" to null,"send_copy" to false,"remove_caption" to false)
    val accepted=result.optJSONArray("messages")?.objects()?.count {it.optJSONObject("sending_state")?.optString("@type")!="messageSendingStateFailed"} ?: 0
    if(accepted!=ids.size)throw ExpressionFailure("Telegram accepted $accepted of ${ids.size} messages. Check the destination before retrying; accepted messages must not be sent twice.")
}
internal suspend fun TdlibExpressionClient.contextPin(account: Long, chat: Long, id: Long, pinned: Boolean) {
    val p = scopedMessageRequest(account,"getMessageProperties","chat_id" to chat,"message_id" to id)
    if (!p.optBoolean("can_be_pinned")) throw ExpressionFailure("Pinning is no longer permitted for this message.")
    if(pinned)scopedMessageRequest(account,"unpinChatMessage","chat_id" to chat,"message_id" to id)
    else scopedMessageRequest(account,"pinChatMessage","chat_id" to chat,"message_id" to id,"disable_notification" to true,"only_for_self" to false)
}
internal suspend fun TdlibExpressionClient.contextReport(account: Long, chat: Long, id: Long, option: String="", text: String=""): ContextReport {
    val p=scopedMessageRequest(account,"getMessageProperties","chat_id" to chat,"message_id" to id)
    if(!p.optBoolean("can_report_chat"))throw ExpressionFailure("This message cannot be reported here.")
    val result=scopedMessageRequest(account,"reportChat","chat_id" to chat,"message_ids" to JSONArray(listOf(id)),"option_id" to option,"text" to text.take(512))
    return when(result.optString("@type")) {
        "reportChatResultOk" -> ContextReport(done=true)
        "reportChatResultOptionRequired" -> ContextReport(title=result.safeText("title"),options=result.optJSONArray("options")?.objects()?.map {it.safeText("id") to it.safeText("text")}.orEmpty())
        "reportChatResultTextRequired" -> ContextReport(textOption=result.safeText("option_id"),optional=result.optBoolean("is_optional"))
        else -> throw ExpressionFailure("Telegram requires a different report selection. No completed report was confirmed.")
    }
}
