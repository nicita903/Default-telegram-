package com.vector.messenger.telegram

import com.vector.core.messaging.MessagingException
import com.vector.core.provider.CoreResult
import com.vector.core.provider.ProviderError
import com.vector.messenger.telegram.provider.TelegramPublicMatch
import com.vector.messenger.telegram.provider.TelegramPublicQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import javax.inject.Inject

internal class TdlibPublicDiscovery @Inject constructor(private val manager: TdlibClientManager) {
    suspend fun search(owner: Long, input: String): CoreResult<List<TelegramPublicMatch>> = coroutineScope {
        val query = TelegramPublicQuery.parse(input) ?: return@coroutineScope CoreResult.Failure(ProviderError.InvalidIdentity)
        val epoch = manager.expressionEpoch
        suspend fun call(type: String, vararg fields: Pair<String, Any?>): JSONObject {
            if (manager.expressionEpoch != epoch) throw MessagingException(com.vector.core.messaging.MessagingFailure.Unavailable,
                ProviderError.AccountUnavailable, false)
            return manager.messagingRequest(request(type, *fields), owner)
        }
        suspend fun lookup(type: String, vararg fields: Pair<String, Any?>): CoreResult<JSONObject> = try {
            val result = call(type, *fields)
            if (result.optString("@type") != "error") CoreResult.Success(result) else CoreResult.Failure(publicSearchError(result))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: MessagingException) {
            CoreResult.Failure(failure.error)
        }
        val exactJob = query.exact?.let { name -> async { lookup("searchPublicChat", "username" to name) } }
        val broadJob = query.broad?.let { term -> async { lookup("searchPublicChats", "query" to term, "type_filter" to null) } }
        // Public search excludes chats already in the chat list. Match their handles locally, too.
        val knownJob = query.broad?.takeIf { input.trimStart().startsWith('@') }?.let { term ->
            async { lookup("searchChats", "query" to term, "type_filter" to null, "limit" to 24) }
        }
        val exact = exactJob?.await()
        val broad = broadJob?.await()
        val known = knownJob?.await()
        val first = (exact as? CoreResult.Success)?.value?.takeIf { it.optString("@type") == "chat" }
        fun ids(result: CoreResult<JSONObject>?) = (result as? CoreResult.Success)?.value?.optJSONArray("chat_ids")
            ?.let { array -> (0 until array.length()).asSequence().map(array::optLong) } ?: emptySequence()
        val others = (ids(known) + ids(broad)).filter { it != 0L && it != first?.optLong("id") }.distinct().take(32)
            .toList().chunked(4).flatMap { batch ->
                batch.map { id -> async { lookup("getChat", "chat_id" to id) } }.awaitAll()
            }
        val chats = listOfNotNull(first) + others.mapNotNull { (it as? CoreResult.Success)?.value?.takeIf { raw -> raw.optString("@type") == "chat" } }
        val matches = chats.chunked(4).flatMap { batch -> batch.map { raw -> async {
            val type = raw.optJSONObject("type") ?: return@async null
            val username = when (type.optString("@type")) {
                "chatTypePrivate" -> lookup("getUser", "user_id" to type.optLong("user_id"))
                "chatTypeSupergroup" -> lookup("getSupergroup", "supergroup_id" to type.optLong("supergroup_id"))
                else -> return@async null
            }
            val handle = (username as? CoreResult.Success)?.value?.optJSONObject("usernames")?.optJSONArray("active_usernames")
                ?.optString(0)?.takeIf(String::isNotBlank)
            TelegramPublicMatch(mapTelegramChat(raw, manager::messagingPhoto).chat, if (raw === first) query.exact ?: handle else handle)
        } }.awaitAll().filterNotNull() }

        if (manager.expressionEpoch != epoch || manager.messagingAccount != owner)
            return@coroutineScope CoreResult.Failure(ProviderError.AccountUnavailable)
        if (matches.isNotEmpty()) return@coroutineScope CoreResult.Success(matches)
        val issue = (broad as? CoreResult.Failure) ?: if (broad == null || input.trimStart().startsWith('@')) exact as? CoreResult.Failure else null
        val metadataIssue = if (others.isNotEmpty()) others.filterIsInstance<CoreResult.Failure>().firstOrNull() else null
        (issue ?: metadataIssue)?.takeUnless { it.error == ProviderError.ChatNotFound }
            ?: CoreResult.Success(emptyList())
    }
}

private fun publicSearchError(raw: JSONObject): ProviderError = when {
    raw.optString("message").startsWith("USERNAME_INVALID") -> ProviderError.InvalidIdentity
    raw.optString("message").startsWith("USERNAME_NOT_OCCUPIED") || raw.optInt("code") == 404 -> ProviderError.ChatNotFound
    raw.optInt("code") == 429 -> ProviderError.RateLimited
    raw.optInt("code") == 401 -> ProviderError.AuthenticationRequired
    raw.optInt("code") >= 500 -> ProviderError.NetworkUnavailable
    else -> ProviderError.ProviderFailure
}
