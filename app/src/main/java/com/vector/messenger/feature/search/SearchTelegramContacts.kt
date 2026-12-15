package com.vector.messenger.feature.search

import com.vector.core.Chat
import com.vector.core.profile.ProfilePhoto
import com.vector.messenger.telegram.TdlibAvatarClient
import com.vector.messenger.telegram.TdlibClientManager
import com.vector.messenger.telegram.mapTelegramChat
import com.vector.messenger.telegram.mapTelegramMessage
import com.vector.messenger.telegram.request
import com.vector.messenger.feature.media.PhotoUploadStore
import com.vector.messenger.feature.media.AvatarCropArea
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

internal data class SearchContact(
    val userId: Long?, val chatId: Long?, val name: String, val photo: ProfilePhoto?, val username: String? = null,
) {
    val key get() = userId?.let { "user:$it" } ?: "chat:$chatId"
}

internal enum class ContactCreation(val label: String, val title: String) {
    Contact("Contact", "New contact"), Group("Group", "New group"), Channel("Channel", "New channel"),
}
internal data class ConversationDraft(
    val name: String, val lastName: String = "", val phone: String = "", val description: String = "",
    val members: Set<Long> = emptySet(), val photoUri: String? = null, val username: String? = null,
)
internal data class CreatedConversation(val chat: Chat, val notice: String? = null)
internal class SearchContactError(message: String) : IllegalStateException(message)

/** Uses the existing Telegram session. Secret chats are disabled in this client. */
class SearchTelegramContacts @Inject constructor(
    private val manager: TdlibClientManager,
    private val avatars: TdlibAvatarClient,
    private val photos: PhotoUploadStore,
) {
    private data class Session(val account: Long, val epoch: Long)
    internal val available: Boolean get() = manager.messagingAccount != 0L
    internal val ownUser: Long get() = manager.messagingAccount
    internal suspend fun previewPhoto(uri: String) = photos.preview(uri, manager.expressionEpoch, 160)
    private fun session() = Session(manager.messagingAccount, manager.expressionEpoch).also { checkCurrent(it) }
    private fun checkCurrent(s: Session) {
        if (s.account == 0L || s.account != manager.messagingAccount || s.epoch != manager.expressionEpoch) {
            throw SearchContactError("Your Telegram session changed.")
        }
    }

    private suspend fun call(s: Session, type: String, vararg fields: Pair<String, Any?>): JSONObject {
        checkCurrent(s)
        val result = avatars.call(request(type, *fields), s.account)
        checkCurrent(s)
        return result
    }

    internal suspend fun globalMessages(term: String, category: GlobalCategory, offset: String): MessagePage {
        require(term.isNotBlank() && category.searchesMessages)
        val active = session()
        val filter = category.telegramFilter?.let { request("searchMessagesFilter$it") }
        val result = call(active, "searchMessages", "chat_list" to null, "query" to term,
            "offset" to offset, "limit" to 40, "filter" to filter, "chat_type_filter" to null,
            "min_date" to 0, "max_date" to 0)
        val array = result.optJSONArray("messages")
        val rows = (0 until (array?.length() ?: 0)).mapNotNull { i ->
            array?.optJSONObject(i)?.let(::mapTelegramMessage)?.takeUnless { it.restricted || it.isService }
        }
        checkCurrent(active)
        return MessagePage(rows, result.optString("next_offset").takeUnless { it == offset }.orEmpty())
    }

    internal suspend fun searchChat(id: Long): Chat {
        val active = session()
        return mapTelegramChat(call(active, "getChat", "chat_id" to id), manager::messagingPhoto).chat
    }

    internal suspend fun find(query: String, missing: List<Long> = emptyList()): List<SearchContact> {
        val session = session()
        val digits = query.filter(Char::isDigit)
        if (digits.length >= 7 && query.all { it.isDigit() || it in "+ -()." }) {
            val user = manager.messagingRequest(request("searchUserByPhoneNumber", "phone_number" to digits,
                "only_local" to false), session.account)
            checkCurrent(session)
            return when {
                user.optString("@type") == "user" -> listOfNotNull(contact(user))
                user.optInt("code") == 404 -> emptyList()
                else -> throw SearchContactError("Telegram contact lookup is unavailable.")
            }
        }
        val users = call(session, "searchContacts", "query" to query.removePrefix("@"), "limit" to 64).optJSONArray("user_ids")
        val ids = ((0 until (users?.length() ?: 0)).map { users!!.optLong(it) } + missing)
            .filter { it > 0L && it != session.account }.distinct()
        return ids.chunked(8).flatMap { batch ->
            coroutineScope {
                batch.map { id -> async {
                    try { contact(call(session, "getUser", "user_id" to id)) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                } }.awaitAll()
            }.filterNotNull()
        }.also { checkCurrent(session) }
    }

    private fun contact(value: JSONObject): SearchContact? {
        val identity = avatars.user(value)
        val id = identity.owner.id
        val name = contactDisplayName(identity.name, identity.username) ?: return null
        if (id <= 0L || id == manager.messagingAccount) return null
        return SearchContact(id, null, name, identity.small, identity.username)
    }

    internal suspend fun open(userId: Long): CreatedConversation = open(session(), userId)
    private suspend fun open(s: Session, userId: Long) =
        CreatedConversation(mapTelegramChat(call(s, "createPrivateChat", "user_id" to userId, "force" to false), manager::messagingPhoto).chat)

    internal suspend fun create(action: ContactCreation, draft: ConversationDraft): CreatedConversation {
        val session = session()
        val photo = draft.photoUri?.let { photos.prepareAvatar(it, AvatarCropArea(0f, 0f, 1f, 1f)) }
        try {
            val created = when (action) {
                ContactCreation.Contact -> {
                    val phone = draft.phone.filter(Char::isDigit)
                    val entry = request("importedContact", "phone_number" to "+$phone", "first_name" to draft.name,
                        "last_name" to draft.lastName, "note" to request("formattedText", "text" to "", "entities" to JSONArray()))
                    val result = call(session, "importContacts", "contacts" to JSONArray().put(entry))
                    val user = result.optJSONArray("user_ids")?.optLong(0)?.takeIf { it > 0L }
                        ?: throw SearchContactError("Telegram could not match this number to an account.")
                    open(session, user)
                }
                ContactCreation.Group -> {
                    val result = call(session, "createNewBasicGroupChat", "user_ids" to JSONArray(draft.members.toList()),
                        "title" to draft.name, "message_auto_delete_time" to 0)
                    val chat = call(session, "getChat", "chat_id" to result.getLong("chat_id"))
                    val failed = result.optJSONObject("failed_to_add_members")?.optJSONArray("failed_to_add_members")?.length() ?: 0
                    CreatedConversation(mapTelegramChat(chat, manager::messagingPhoto).chat,
                        if (failed > 0) "Telegram could not add all selected members." else null)
                }
                ContactCreation.Channel -> {
                    val username = draft.username
                    if (username != null && call(session, "checkChatUsername", "chat_id" to 0, "username" to username)
                            .optString("@type") != "checkChatUsernameResultOk") {
                        throw SearchContactError("This public username is unavailable.")
                    }
                    val chat = call(session, "createNewSupergroupChat", "title" to draft.name, "is_forum" to false,
                        "is_channel" to true, "description" to draft.description, "location" to null,
                        "message_auto_delete_time" to 0, "for_import" to false)
                    val changed = username == null || finishCreation {
                        call(session, "setSupergroupUsername", "supergroup_id" to chat.getJSONObject("type").getLong("supergroup_id"),
                            "username" to username)
                    }
                    CreatedConversation(mapTelegramChat(chat, manager::messagingPhoto).chat,
                        if (changed) null else "The channel was created as private. Telegram could not set its public username.")
                }
            }
            if (photo == null) return created
            val photoSet = finishCreation {
                call(session, "setChatPhoto", "chat_id" to created.chat.id, "photo" to request("inputChatPhotoStatic",
                    "photo" to request("inputFileLocal", "path" to photo.path)))
            }
            return if (photoSet) created else created.copy(notice = listOfNotNull(created.notice,
                "The chat was created, but Telegram could not set its photo.").joinToString(" "))
        } finally {
            if (photo != null) withContext(NonCancellable) { photos.discard(listOf(photo)) }
        }
    }

    private suspend fun finishCreation(action: suspend () -> Unit): Boolean {
        return try { action(); true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }
}

internal fun contactDisplayName(name: String, username: String? = null): String? =
    name.trim().takeIf { it.isNotBlank() } ?: username?.trim()?.removePrefix("@")
        ?.takeIf { it.isNotBlank() }?.let { "@$it" }
