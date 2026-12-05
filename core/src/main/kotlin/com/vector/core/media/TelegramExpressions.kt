package com.vector.core.media

/** Offsets and lengths are UTF-16, matching both TDLib and the Compose editor. */
data class CustomEmoji(val offset: Int, val length: Int, val id: Long)

sealed interface ExpressionMessage {
    data class Sticker(val fileId: Int, val width: Int, val height: Int, val emoji: String) : ExpressionMessage
    data class Animation(val fileId: Int, val width: Int, val height: Int, val duration: Int) : ExpressionMessage
    data class Inline(val queryId: Long, val resultId: String) : ExpressionMessage
    data class Text(val text: String, val emoji: List<CustomEmoji>, val editId: Long? = null,
        val entities: List<com.vector.core.model.CoreTextEntity> = emptyList()) : ExpressionMessage
}
