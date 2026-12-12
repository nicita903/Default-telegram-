package com.vector.messenger.telegram

import com.vector.core.media.*
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onEach
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

internal data class StickerPack(val id: Long, val title: String, val name: String, val installed: Boolean,
    val size: Int, val cover: TelegramMedia?, val stickers: List<TelegramMedia> = emptyList())
internal data class GifResult(val media: TelegramMedia, val queryId: Long = 0, val resultId: String = "")
internal data class GifPage(val results: List<GifResult>, val next: String = "", val provider: String = "")

/** Metadata adapter only. All files go through MediaRepository and the existing TDLib file client. */
@Singleton
class TdlibExpressionClient @Inject constructor(private val manager: TdlibClientManager) {
    internal val messageAccount get() = manager.messagingAccount
    internal suspend fun markMessagesRead(owner: Long, chat: Long, ids: List<Long>) {
        val result = manager.markMessagesRead(owner, chat, ids)
        if (result.optString("@type") == "error") throw ExpressionFailure("Telegram could not mark the conversation as read.")
    }
    internal suspend fun scopedMessageRequest(account: Long, type: String, vararg fields: Pair<String, Any?>): JSONObject {
        if (account == 0L) throw ExpressionFailure("This Telegram session is unavailable.")
        val result = manager.messagingRequest(request(type, *fields), account)
        if (result.optString("@type") == "error") throw ExpressionFailure("Telegram could not complete this action. The message, permissions or connection may have changed.")
        return result
    }
    internal val connection = manager.connection
    private val emojiCache = android.util.LruCache<String, TelegramMedia>(256)
    private val packCache = android.util.LruCache<Long, StickerPack>(16)
    private var cacheEpoch = -1L
    private fun currentCache() { if (cacheEpoch != manager.expressionEpoch) { packCache.evictAll(); cacheEpoch = manager.expressionEpoch } }
    internal val updates = manager.expressionUpdates.onEach { currentCache(); if (it.optString("@type") in setOf("updateStickerSet", "updateInstalledStickerSets")) packCache.evictAll() }
    internal fun refreshStickers() { currentCache(); packCache.evictAll() }
    internal suspend fun rpc(type: String, vararg fields: Pair<String, Any?>): JSONObject {
        val result = manager.messagingRequest(request(type, *fields))
        if (result.optString("@type") == "error") throw ExpressionFailure(when {
            result.safeText("message").contains("PREMIUM", true) -> "This action requires Telegram Premium."
            result.optInt("code") == 403 -> "Telegram does not allow this action in this conversation."
            result.safeText("message").contains("QUERY", true) -> "This GIF search has expired. Search again."
            else -> "Telegram could not complete this request. Check your connection and try again."
        })
        return result
    }
    internal suspend fun stickers(source: String, custom: Boolean, chatId: Long, query: String = "", offset: Int = 0): List<TelegramMedia> {
        val type = request(if (custom) "stickerTypeCustomEmoji" else "stickerTypeRegular")
        val emojiQuery = query.isNotBlank() && query.codePoints().noneMatch { Character.isLetterOrDigit(it) } &&
            query.codePoints().anyMatch { android.icu.lang.UCharacter.hasBinaryProperty(it, android.icu.lang.UProperty.EMOJI) }
        val result = when {
            query.isNotBlank() -> rpc("searchStickers", "sticker_type" to type, "emojis" to if (emojiQuery) query else "", "query" to if (emojiQuery) "" else query,
                "input_language_codes" to JSONArray(listOf(java.util.Locale.getDefault().language)), "offset" to offset, "limit" to 50)
            source == "Favorites" && !custom -> rpc("getFavoriteStickers")
            source == "Recent" && !custom -> rpc("getRecentStickers", "is_attached" to false)
            else -> rpc("getStickers", "sticker_type" to type, "query" to "", "limit" to 100, "chat_id" to chatId)
        }
        return result.optJSONArray("stickers")?.objects()?.mapNotNull(::mapSticker).orEmpty()
    }
    internal suspend fun packs(custom: Boolean, query: String = ""): List<StickerPack> {
        val result = if (query.isBlank()) rpc("getInstalledStickerSets", "sticker_type" to request(if (custom) "stickerTypeCustomEmoji" else "stickerTypeRegular"))
        else rpc("searchStickerSets", "sticker_type" to request(if (custom) "stickerTypeCustomEmoji" else "stickerTypeRegular"), "query" to query)
        return result.optJSONArray("sets")?.objects()?.map { pack ->
            StickerPack(pack.exactLong("id"), pack.safeText("title"), pack.safeText("name"), pack.optBoolean("is_installed"), pack.optInt("size"),
                mapPackCover(pack))
        }.orEmpty()
    }
    internal suspend fun pack(id: Long): StickerPack {
        currentCache()
        packCache.get(id)?.let { return it }
        val pack = rpc("getStickerSet", "set_id" to id)
        val stickers = pack.optJSONArray("stickers")?.objects()?.mapNotNull(::mapSticker).orEmpty()
        return StickerPack(id, pack.safeText("title"), pack.safeText("name"), pack.optBoolean("is_installed"), stickers.size, stickers.firstOrNull(), stickers)
            .also { packCache.put(id, it) }
    }
    internal suspend fun trending(custom: Boolean): List<StickerPack> = rpc("getTrendingStickerSets",
        "sticker_type" to request(if (custom) "stickerTypeCustomEmoji" else "stickerTypeRegular"), "offset" to 0, "limit" to 30)
        .optJSONArray("sets")?.objects()?.map { pack ->
            StickerPack(pack.exactLong("id"), pack.safeText("title"), pack.safeText("name"), pack.optBoolean("is_installed"), pack.optInt("size"),
                mapPackCover(pack))
        }.orEmpty()
    internal suspend fun install(id: Long, install: Boolean) {
        rpc("changeStickerSet", "set_id" to id, "is_installed" to install, "is_archived" to false); packCache.remove(id)
    }
    internal suspend fun favorite(media: TelegramMedia, add: Boolean) { rpc(if (add) "addFavoriteSticker" else "removeFavoriteSticker", "sticker" to input(media.file.id)) }
    internal suspend fun save(media: TelegramMedia, add: Boolean) { rpc(if (add) "addSavedAnimation" else "removeSavedAnimation", "animation" to input(media.file.id)) }
    internal suspend fun custom(ids: List<Long>): List<TelegramMedia> {
        val epoch = manager.expressionEpoch
        val missing = ids.distinct().filter { emojiCache.get("$epoch:$it") == null }
        if (missing.isNotEmpty()) {
            val loaded = rpc("getCustomEmojiStickers", "custom_emoji_ids" to JSONArray(missing.map(Long::toString)))
                .optJSONArray("stickers")?.objects()?.mapNotNull(::mapSticker).orEmpty()
            if (epoch != manager.expressionEpoch) return emptyList()
            loaded.forEach { emojiCache.put("$epoch:${it.customEmojiId}", it) }
        }
        return ids.mapNotNull { emojiCache.get("$epoch:$it") }
    }
    internal suspend fun canUseCustom(chatId: Long, id: Long): Boolean {
        val me = rpc("getMe")
        if (me.optBoolean("is_premium") || chatId == me.optLong("id")) return true
        val type = rpc("getChat", "chat_id" to chatId).optJSONObject("type")
        if (type?.optString("@type") == "chatTypeSupergroup" && !type.optBoolean("is_channel")) {
            val full = rpc("getSupergroupFullInfo", "supergroup_id" to type.optLong("supergroup_id"))
            if (full.exactLong("custom_emoji_sticker_set_id") != 0L) return true
        }
        return false
    }
    internal suspend fun gifs(chatId: Long, query: String, offset: String = ""): GifPage {
        if (query.isBlank()) return GifPage(rpc("getSavedAnimations").optJSONArray("animations")?.objects()?.mapNotNull { animation ->
            mapTelegramMedia(request("messageAnimation", "animation" to animation))?.let(::GifResult)
        }.orEmpty())
        val provider = rpc("getOption", "name" to "animation_search_bot_username").safeText("value")
        if (provider.isBlank()) throw ExpressionFailure("Telegram has not configured a GIF search provider.")
        val botChat = rpc("searchPublicChat", "username" to provider)
        val bot = botChat.optJSONObject("type")?.optLong("user_id")?.takeIf { it != 0L }
            ?: throw ExpressionFailure("Telegram's GIF provider is unavailable.")
        val result = rpc("getInlineQueryResults", "bot_user_id" to bot, "chat_id" to chatId,
            "user_location" to null, "query" to query, "offset" to offset)
        val queryId = result.exactLong("inline_query_id")
        return GifPage(result.optJSONArray("results")?.objects()?.filter { it.optString("@type") == "inlineQueryResultAnimation" }?.mapNotNull { row ->
            mapTelegramMedia(request("messageAnimation", "animation" to row.optJSONObject("animation")))?.let { GifResult(it, queryId, row.safeText("id")) }
        }.orEmpty(), result.safeText("next_offset"), provider)
    }
}
internal class ExpressionFailure(message: String) : Exception(message)
internal fun input(id: Int) = request("inputFileId", "id" to id)

private fun mapPackCover(pack: JSONObject): TelegramMedia? {
    pack.optJSONArray("covers")?.optJSONObject(0)?.let(::mapSticker)?.let { return it }
    val thumb = pack.optJSONObject("thumbnail") ?: return null
    val file = thumb.optJSONObject("file") ?: return null
    val mime = when (thumb.optJSONObject("format")?.optString("@type")) {
        "thumbnailFormatWebp" -> "image/webp"
        "thumbnailFormatTgs" -> "application/x-tgsticker"
        "thumbnailFormatWebm" -> "video/webm"
        "thumbnailFormatMpeg4" -> "video/mp4"
        "thumbnailFormatGif" -> "image/gif"
        "thumbnailFormatPng" -> "image/png"
        else -> "image/jpeg"
    }
    return TelegramMedia(MediaKind.Sticker, mapMediaFile(file), pack.safeText("title"), mime,
        width = thumb.optInt("width"), height = thumb.optInt("height"))
}

internal fun mapSticker(json: JSONObject): TelegramMedia? {
    val format = json.optJSONObject("format")?.optString("@type")
    val mime = when (format) { "stickerFormatWebp" -> "image/webp"; "stickerFormatTgs" -> "application/x-tgsticker"; "stickerFormatWebm" -> "video/webm"; else -> return null }
    val file = json.optJSONObject("sticker") ?: return null
    return TelegramMedia(MediaKind.Sticker, mapMediaFile(file), "Sticker", mime,
        json.optJSONObject("thumbnail")?.optJSONObject("file")?.let(::mapMediaFile), json.optInt("width"), json.optInt("height"),
        stickerSetId = json.exactLong("set_id"), customEmojiId = json.optJSONObject("full_type")?.exactLong("custom_emoji_id") ?: 0,
        fallbackEmoji = json.safeText("emoji"), needsRepainting = json.optJSONObject("full_type")?.optBoolean("needs_repainting") == true)
}

internal fun mapCustomEmoji(content: JSONObject): List<CustomEmoji> {
    if (restricted(content)) return emptyList()
    val text = content.optJSONObject(if (content.optString("@type") == "messageText") "text" else "caption") ?: return emptyList()
    val entities = text.optJSONArray("entities")?.objects().orEmpty()
    if (entities.any { it.optJSONObject("type")?.optString("@type") == "textEntityTypeSpoiler" }) return emptyList()
    return entities.mapNotNull { entity ->
        val type = entity.optJSONObject("type") ?: return@mapNotNull null
        if (type.optString("@type") != "textEntityTypeCustomEmoji") return@mapNotNull null
        val offset = entity.optInt("offset"); val length = entity.optInt("length")
        if (offset < 0 || length <= 0 || offset + length > text.safeText("text").length) return@mapNotNull null
        CustomEmoji(offset, length, type.exactLong("custom_emoji_id"))
    }
}
