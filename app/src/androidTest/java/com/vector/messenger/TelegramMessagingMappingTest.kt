package com.vector.messenger

import com.vector.core.*
import com.vector.core.messaging.*
import com.vector.messenger.telegram.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TelegramMessagingMappingTest {
    private fun message() = JSONObject("""{"@type":"message","id":1234567890123,"chat_id":-1001234567,"date":1700000000,"is_outgoing":true,"can_be_saved":true,"content":{"@type":"messageText","text":{"text":"Synthetic fixture","entities":[]}}}""")

    @Test fun channelRolesFailClosedAndUseServerMetadata() {
        val chat = JSONObject("""{"id":-1001,"type":{"@type":"chatTypeSupergroup","is_channel":true},"permissions":{"can_send_basic_messages":true}}""")
        val group = JSONObject("""{"is_channel":true,"member_count":18,"usernames":{"active_usernames":["fixture"]}}""")
        val full = JSONObject("""{"member_count":25,"description":"Channel description","linked_chat_id":-1002}""")
        fun status(value: String) = mapChannelInfo(chat, group.put("status", JSONObject(value)), full)
        val visitor = status("""{"@type":"chatMemberStatusLeft"}""")
        assertTrue(visitor.canJoin)
        assertFalse(visitor.subscribed)
        assertFalse(visitor.canPublish)
        assertEquals(25, visitor.subscriberCount)
        assertEquals("Channel description", visitor.description)
        assertEquals("https://t.me/fixture", visitor.publicLink)
        assertEquals(-1002L, visitor.discussionChatId)
        val subscriber = status("""{"@type":"chatMemberStatusMember"}""")
        assertTrue(subscriber.canLeave)
        assertFalse(subscriber.canPublish)
        assertFalse(status("""{"@type":"chatMemberStatusAdministrator","rights":{"can_edit_messages":true}}""").canPublish)
        assertTrue(status("""{"@type":"chatMemberStatusAdministrator","rights":{"can_post_messages":true}}""").canPublish)
        assertFalse(status("""{"@type":"chatMemberStatusCreator","is_member":false}""").canPublish)
        assertFalse(mapTelegramChat(chat) { null }.chat.canSend)
    }

    @Test fun channelPostMappingKeepsNativeCountsAndHidesRestrictedMetadata() {
        val interaction = JSONObject("""{"view_count":530,"forward_count":16,"reply_info":{"reply_count":0}}""")
        val raw = message().put("is_channel_post", true).put("is_pinned", true).put("interaction_info", interaction)
        assertEquals(ChannelPost(530, 16, 0, true), mapTelegramMessage(raw).channelPost)
        assertNull(mapTelegramMessage(raw.put("is_channel_post", false)).channelPost)
        assertNull(mapTelegramMessage(raw.put("is_channel_post", true).put("restriction_info", JSONObject().put("restriction_reason", "Restricted"))).channelPost)
        val update = JSONObject().put("@type", "updateMessageInteractionInfo").put("chat_id", -1001)
            .put("message_id", 9).put("interaction_info", interaction)
        assertEquals(ChannelPost(530, 16, 0), (mapChatUpdate(update) { null } as ChatUpdate.Reactions).channelPost)
    }

    @Test fun pollDoesNotExposeHiddenResultsOrAllowRestrictedVoting() {
        val poll = JSONObject("""{"id":"9007199254740993","question":{"text":"Pick an option"},
            "options":[{"text":{"text":"One"},"vote_percentage":100}],"total_voter_count":3,
            "can_see_results":false,"vote_restriction_reason":{"@type":"pollVoteRestrictionReasonNotMember"}}""")
        val mapped = mapChannelPoll(poll)
        assertEquals(9007199254740993L, mapped.id)
        assertNull(mapped.voters)
        assertEquals(0, mapped.options.single().percentage)
        assertFalse(mapped.canVote)
    }

    @Test fun chatPreviewsKeepSymbolsAndLabelTypedMedia() {
        val chat = JSONObject().put("id", 1).put("title", "Fixture")
        fun preview(content: String): Chat = mapTelegramChat(chat.put("last_message", message().put("content", JSONObject(content)))) { null }.chat
        assertEquals("·", preview("""{"@type":"messageText","text":{"text":"·"}}""").preview)
        assertEquals("GIF", preview("""{"@type":"messageAnimation","caption":{"text":""}}""").preview)
        assertEquals("Video message", preview("""{"@type":"messageVideoNote"}""").preview)
        assertEquals("notes.pdf", preview("""{"@type":"messageDocument","document":{"file_name":"notes.pdf"}}""").preview)
        assertEquals("Artist · Song", preview("""{"@type":"messageAudio","audio":{"title":"Song","performer":"Artist"}}""").preview)
        assertEquals("Group created", preview("""{"@type":"messageBasicGroupChatCreate"}""").preview)
        assertEquals("Outgoing voice call · Unanswered",
            preview("""{"@type":"messageCall","discard_reason":{"@type":"callDiscardReasonMissed"}}""").preview)

        val sticker = """{"@type":"messageSticker","sticker":{"emoji":"🌟","format":{"@type":"stickerFormatTgs"},"sticker":{"id":4},"thumbnail":{"file":{"id":5}}}}"""
        assertEquals("🌟 Sticker", preview(sticker).preview)
        assertEquals(5, preview(sticker).previewThumbnail?.file?.id)
        assertNull(preview(sticker.replace("\"sticker\":{", "\"has_spoiler\":true,\"sticker\":{")).previewThumbnail)
    }

    @Test fun chatDraftUpdatesAndClearsIndependentlyOfLastMessage() {
        val draft = JSONObject("""{"input_message_text":{"text":{"text":"Working draft"}}}""")
        val chat = JSONObject().put("id", 1).put("title", "Fixture").put("draft_message", draft).put("last_message", message())
        val snapshot = mapTelegramChat(chat) { null }.chat
        assertEquals("Working draft", snapshot.draft)
        assertEquals("Synthetic fixture", snapshot.preview)
        val update = JSONObject().put("@type", "updateChatDraftMessage").put("chat_id", 1).put("draft_message", draft)
        assertEquals("Working draft", (mapChatUpdate(update) { null } as ChatUpdate.Draft).text)
        update.remove("draft_message")
        assertNull((mapChatUpdate(update) { null } as ChatUpdate.Draft).text)
    }
    @Test fun negativeChatIdsAnd64BitOrdersRemainExactAndGroupsChannelsAreDistinct() {
        val json = JSONObject("""{"id":-1001234567,"title":"Synthetic","type":{"@type":"chatTypeSupergroup","supergroup_id":42,"is_channel":true},"permissions":{"can_send_basic_messages":false},"positions":[{"list":{"@type":"chatListMain"},"order":"9223372036854775806","is_pinned":true}],"unread_count":7}""")
        val mapped = mapTelegramChat(json) { null }
        assertEquals(-1001234567L, mapped.chat.id); assertEquals(ChatKind.Channel, mapped.chat.kind)
        assertEquals(9223372036854775806L, mapped.positions.single().order)
        assertTrue(mapped.positions.single().pinned); assertEquals(7, mapped.chat.unread)
        assertFalse(mapped.chat.canSend)
        json.getJSONObject("type").put("is_channel", false)
        assertEquals(ChatKind.Group, mapTelegramChat(json) { null }.chat.kind)
    }
    @Test fun sendingFailedAndServerAcceptedMessagesHaveDistinctStates() {
        val json = message()
        assertEquals(Delivery.Sent, mapTelegramMessage(json).delivery)
        json.put("sending_state", JSONObject().put("@type", "messageSendingStatePending"))
        assertEquals(Delivery.Sending, mapTelegramMessage(json).delivery)
        json.put("sending_state", JSONObject().put("@type", "messageSendingStateFailed").put("can_retry", true).put("retry_after", 20))
        val failed = mapTelegramMessage(json)
        assertEquals(Delivery.Failed, failed.delivery); assertTrue(failed.canRetry)
        assertTrue(failed.retryAt > System.currentTimeMillis())
        json.getJSONObject("sending_state").put("required_paid_message_star_count", 10)
        assertFalse(mapTelegramMessage(json).canRetry)
        json.put("sending_state", JSONObject.NULL).put("is_outgoing", false)
        assertEquals(Delivery.Received, mapTelegramMessage(json).delivery)
    }
    @Test fun updatesCarryReplacementIdsUnreadValuesAndPhotoRemoval() {
        val update = JSONObject().put("@type", "updateMessageSendSucceeded").put("old_message_id", 99).put("message", message())
        val sent = mapChatUpdate(update) { null } as ChatUpdate.Upsert
        assertEquals(99L, sent.oldId); assertEquals(1234567890123L, sent.message.id)
        val unread = mapChatUpdate(JSONObject().put("@type", "updateChatReadInbox").put("chat_id", -100).put("unread_count", 4)) { null } as ChatUpdate.Unread
        assertEquals(4, unread.count)
        val photo = mapChatUpdate(JSONObject().put("@type", "updateChatPhoto").put("chat_id", -100).put("photo", JSONObject.NULL)) { null } as ChatUpdate.Photo
        assertNull(photo.photo)
    }
    @Test fun restrictedSelfDestructingAndSpoilerMessagesNeverExposeTheirPlaintext() {
        val json = message().put("restriction_info", JSONObject().put("restriction_reason", "Synthetic restriction"))
        val blocked = mapTelegramMessage(json)
        assertTrue(blocked.restricted); assertFalse(blocked.canSave); assertFalse(blocked.text.contains("Synthetic fixture"))
        json.remove("restriction_info"); json.put("self_destruct_type", JSONObject().put("@type", "messageSelfDestructTypeImmediately"))
        assertTrue(mapTelegramMessage(json).restricted)
        json.remove("self_destruct_type")
        json.getJSONObject("content").getJSONObject("text").put("entities", org.json.JSONArray().put(JSONObject().put("type", JSONObject().put("@type", "textEntityTypeSpoiler"))))
        assertEquals("Spoiler message", mapTelegramMessage(json).text)
    }
    @Test fun permanentDeletesAreAppliedButCacheEvictionsAreNotConversationDeletes() {
        val json = JSONObject().put("@type", "updateDeleteMessages").put("chat_id", -100).put("message_ids", org.json.JSONArray().put(7)).put("is_permanent", false)
        assertNull(mapChatUpdate(json) { null })
        json.put("is_permanent", true)
        assertEquals(listOf(7L), (mapChatUpdate(json) { null } as ChatUpdate.Deleted).ids)
    }
}
