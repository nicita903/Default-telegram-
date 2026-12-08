package com.vector.messenger.telegram

import org.json.JSONArray
import com.vector.core.Chat

internal data class ChatContextActions(val owner: Long, val muted: Boolean, val marked: Boolean, val unread: Int,
    val user: Long?, val blocked: Boolean, val deletable: Boolean, val canLeave: Boolean, val canReport: Boolean, val last: Long)

internal suspend fun TdlibExpressionClient.chatContext(chat: Long): ChatContextActions {
    val owner = messageAccount
    val c = scopedMessageRequest(owner, "getChat", "chat_id" to chat)
    val type = c.getJSONObject("type"); val user = type.optLong("user_id").takeIf { it > 0 && it != owner }
    val n = c.getJSONObject("notification_settings")
    val muted = if (!n.optBoolean("use_default_mute_for")) n.optInt("mute_for") > 0 else {
        val scope = when (type.getString("@type")) { "chatTypePrivate", "chatTypeSecret" -> "notificationSettingsScopePrivateChats"; "chatTypeSupergroup" -> if (type.optBoolean("is_channel")) "notificationSettingsScopeChannelChats" else "notificationSettingsScopeGroupChats"; else -> "notificationSettingsScopeGroupChats" }
        scopedMessageRequest(owner, "getScopeNotificationSettings", "scope" to request(scope)).optInt("mute_for") > 0
    }
    val membership = when (type.getString("@type")) {
        "chatTypeSupergroup" -> scopedMessageRequest(owner, "getSupergroup", "supergroup_id" to type.getLong("supergroup_id")).optJSONObject("status")
        "chatTypeBasicGroup" -> scopedMessageRequest(owner, "getBasicGroup", "basic_group_id" to type.getLong("basic_group_id")).optJSONObject("status")
        else -> null
    }
    return ChatContextActions(owner, muted, c.optBoolean("is_marked_as_unread"), c.optInt("unread_count"), user,
        c.optJSONObject("block_list")?.optString("@type") == "blockListMain", c.optBoolean("can_be_deleted_only_for_self"),
        membership?.optString("@type") in listOf("chatMemberStatusMember", "chatMemberStatusAdministrator") || (membership?.optString("@type")=="chatMemberStatusRestricted" && membership.optBoolean("is_member")), c.optBoolean("can_be_reported"), c.optJSONObject("last_message")?.optLong("id") ?: 0)
}
internal suspend fun TdlibExpressionClient.chatOperation(chat: Long, owner: Long, operation: String) {
    val verified = chatContext(chat); check(verified.owner == owner)
    when (operation) {
        "unread" -> scopedMessageRequest(owner,"toggleChatIsMarkedAsUnread","chat_id" to chat,"is_marked_as_unread" to true)
        "read" -> {
            if (verified.last != 0L) scopedMessageRequest(owner,"viewMessages","chat_id" to chat,"message_ids" to JSONArray(listOf(verified.last)),"source" to request("messageSourceChatHistory"),"force_read" to true)
            scopedMessageRequest(owner,"toggleChatIsMarkedAsUnread","chat_id" to chat,"is_marked_as_unread" to false)
        }
        "clear", "delete" -> { check(verified.deletable); scopedMessageRequest(owner,"deleteChatHistory","chat_id" to chat,"remove_from_chat_list" to (operation == "delete"),"revoke" to false) }
        "leave" -> { check(verified.canLeave); scopedMessageRequest(owner,"leaveChat","chat_id" to chat) }
        "block", "unblock" -> { val user = requireNotNull(verified.user); scopedMessageRequest(owner,"setMessageSenderBlockList","sender_id" to request("messageSenderUser","user_id" to user),"block_list" to if(operation=="unblock") null else request("blockListMain")) }
        else -> error("Unsupported chat operation")
    }
}
