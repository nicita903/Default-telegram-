package com.vector.core

/** Membership and permissions describe the active account in this channel. */
data class ChannelInfo(
    val subscriberCount: Int?,
    val description: String?,
    val username: String?,
    val publicLink: String?,
    val discussionChatId: Long?,
    val subscribed: Boolean,
    val canJoin: Boolean,
    val canLeave: Boolean,
    val canPublish: Boolean,
)

data class ChannelPost(
    val views: Int? = null,
    val forwards: Int? = null,
    val comments: Int? = null,
    val pinned: Boolean = false,
)

data class ChannelThread(
    val discussionChatId: Long,
    val messages: List<Message>,
    val canReply: Boolean,
    val nextFromMessageId: Long?,
)

data class MessagePollOption(val text: String, val chosen: Boolean, val percentage: Int)

data class MessagePoll(
    val id: Long,
    val question: String,
    val options: List<MessagePollOption>,
    val voters: Int?,
    val multiple: Boolean,
    val canVote: Boolean,
)
