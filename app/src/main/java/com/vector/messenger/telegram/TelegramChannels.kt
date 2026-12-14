package com.vector.messenger.telegram

import com.vector.core.ChannelInfo
import com.vector.core.ChannelPost
import com.vector.core.ChannelThread
import com.vector.core.Message
import com.vector.core.MessagePoll
import com.vector.core.MessagePollOption
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal fun channelCanPublish(status: JSONObject?): Boolean = when (status?.optString("@type")) {
    "chatMemberStatusCreator" -> status.optBoolean("is_member")
    "chatMemberStatusAdministrator" -> status.optJSONObject("rights")?.optBoolean("can_post_messages") == true
    else -> false
}

internal fun mapChannelInfo(chat: JSONObject, group: JSONObject, full: JSONObject?): ChannelInfo {
    val status = group.optJSONObject("status")
    val membership = status?.optString("@type")
    val subscribed = when (membership) {
        "chatMemberStatusCreator", "chatMemberStatusRestricted" -> status.optBoolean("is_member")
        "chatMemberStatusMember", "chatMemberStatusAdministrator" -> true
        else -> false
    }
    val accessible = !restricted(chat) && !restricted(group)
    val username = group.optJSONObject("usernames")?.optJSONArray("active_usernames")?.optString(0)
        ?.takeIf { accessible && it.isNotBlank() }
    return ChannelInfo(
        subscriberCount = full?.optInt("member_count")?.takeIf { it > 0 } ?: group.optInt("member_count").takeIf { it > 0 },
        description = full?.safeText("description")?.takeIf { accessible && it.isNotBlank() },
        username = username,
        publicLink = username?.let { "https://t.me/$it" },
        discussionChatId = full?.optLong("linked_chat_id")?.takeIf { accessible && it != 0L },
        subscribed = subscribed,
        canJoin = accessible && membership == "chatMemberStatusLeft" && username != null,
        canLeave = accessible && subscribed && membership != "chatMemberStatusCreator",
        canPublish = accessible && channelCanPublish(status),
    )
}

internal fun channelPostInteraction(info: JSONObject?) = ChannelPost(
    views = info?.takeIf { it.has("view_count") }?.optInt("view_count"),
    forwards = info?.takeIf { it.has("forward_count") }?.optInt("forward_count"),
    comments = info?.optJSONObject("reply_info")?.optInt("reply_count"),
)

internal fun mapChannelPoll(poll: JSONObject): MessagePoll {
    val canSee = poll.optBoolean("can_see_results")
    val options = poll.optJSONArray("options")?.objects().orEmpty().map {
        MessagePollOption(it.optJSONObject("text")?.safeText("text").orEmpty(), it.optBoolean("is_chosen"),
            if (canSee) it.optInt("vote_percentage") else 0)
    }
    return MessagePoll(poll.exactLong("id"), poll.optJSONObject("question")?.safeText("text").orEmpty(), options,
        poll.optInt("total_voter_count").takeIf { canSee }, poll.optBoolean("allows_multiple_answers"),
        !poll.optBoolean("is_closed") && poll.optJSONObject("vote_restriction_reason") == null &&
            (poll.optBoolean("allows_revoting") || options.none { it.chosen }))
}

internal data class ChannelSearchPage(val matches: List<Message>, val nextFrom: Long?)

internal suspend fun TdlibExpressionClient.channelSearch(owner: Long, chat: Long, query: String, from: Long): ChannelSearchPage {
    val result = scopedMessageRequest(owner, "searchChatMessages", "chat_id" to chat, "topic_id" to null, "query" to query,
        "sender_id" to null, "from_message_id" to from, "offset" to 0, "limit" to 50, "filter" to null)
    val posts = result.optJSONArray("messages")?.objects().orEmpty().map(::mapTelegramMessage)
        .filter { it.chatId == chat && !it.restricted }
    return ChannelSearchPage(posts, result.optLong("next_from_message_id").takeIf { it != 0L && it != from })
}

internal suspend fun TdlibExpressionClient.channelThread(owner: Long, chat: Long, post: Long, from: Long = 0): ChannelThread {
    val fields = arrayOf<Pair<String, Any?>>("chat_id" to chat, "message_id" to post)
    val properties = scopedMessageRequest(owner, "getMessageProperties", *fields)
    check(properties.optBoolean("can_get_message_thread"))
    val thread = scopedMessageRequest(owner, "getMessageThread", *fields)
    val discussion = thread.getLong("chat_id")
    val roots = thread.optJSONArray("messages")?.objects().orEmpty().map { it.optLong("id") }.toSet()
    val destination = scopedMessageRequest(owner, "getChat", "chat_id" to discussion)
    check(!restricted(destination))
    val type = destination.getJSONObject("type")
    val group = scopedMessageRequest(owner, "getSupergroup", "supergroup_id" to type.getLong("supergroup_id"))
    check(!restricted(group))
    val status = group.optJSONObject("status")
    val canReply = !restricted(destination) && !restricted(group) && group.optLong("paid_message_star_count") == 0L &&
        when (status?.optString("@type")) {
            "chatMemberStatusCreator" -> status.optBoolean("is_member")
            "chatMemberStatusAdministrator" -> true
            "chatMemberStatusMember" -> destination.optJSONObject("permissions")?.optBoolean("can_send_basic_messages") == true
            "chatMemberStatusRestricted" -> status.optBoolean("is_member") &&
                status.optJSONObject("permissions")?.optBoolean("can_send_basic_messages") == true
            else -> false
        }
    val page = scopedMessageRequest(owner, "getMessageThreadHistory", *fields, "from_message_id" to from,
        "offset" to 0, "limit" to 36).optJSONArray("messages")?.objects().orEmpty().map(::mapTelegramMessage)
    return ChannelThread(discussion, page.filter { it.chatId == discussion && it.id !in roots && it.id != from },
        canReply, page.lastOrNull()?.id?.takeIf { it != from && it !in roots })
}

internal suspend fun TdlibExpressionClient.sendChannelComment(owner: Long, chat: Long, post: Long, discussion: Long, text: String) {
    val thread = scopedMessageRequest(owner, "getMessageThread", "chat_id" to chat, "message_id" to post)
    check(thread.getLong("chat_id") == discussion)
    scopedMessageRequest(owner, "sendMessage", "chat_id" to discussion,
        "topic_id" to request("messageTopicThread", "message_thread_id" to thread.getLong("message_thread_id")),
        "reply_to" to null, "options" to null, "reply_markup" to null, "input_message_content" to request("inputMessageText",
            "text" to request("formattedText", "text" to text, "entities" to JSONArray()), "link_preview_options" to null, "clear_draft" to false))
}

internal suspend fun TdlibExpressionClient.channelPinned(owner: Long, chat: Long): Message? =
    try {
        mapTelegramMessage(scopedMessageRequest(owner, "getChatPinnedMessage", "chat_id" to chat)).takeUnless { it.restricted }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

internal suspend fun TdlibExpressionClient.voteInChannelPoll(owner: Long, chat: Long, post: Long, choices: List<Int>) {
    scopedMessageRequest(owner, "setPollAnswer", "chat_id" to chat, "message_id" to post, "option_ids" to JSONArray(choices))
}
