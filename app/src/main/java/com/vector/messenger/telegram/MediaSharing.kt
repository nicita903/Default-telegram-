package com.vector.messenger.telegram

import com.vector.core.media.MediaItem
import kotlinx.coroutines.*
import javax.inject.Inject
import javax.inject.Singleton

data class MediaShareSession(val account: Long, val epoch: Long)
data class MediaRecipient(val key: String, val title: String, val chat: Long? = null, val user: Long? = null)

/** Forwarding delegates to the existing typed adapter, retaining original media/type/quality. */
@Singleton class MediaSharing @Inject constructor(private val manager: TdlibClientManager) {
    fun session() = MediaShareSession(manager.messagingAccount,manager.expressionEpoch)
    private fun checkSession(s: MediaShareSession) { check(s.account!=0L && manager.messagingAccount==s.account && manager.expressionEpoch==s.epoch) {"Telegram session changed. Reopen sharing."} }
    private suspend fun call(s: MediaShareSession,type: String,vararg fields: Pair<String,Any?>) =
        manager.messagingRequest(request(type,*fields),s.account).also {checkSession(s);check(it.optString("@type")!="error") {"Telegram could not load recipients."} }
    suspend fun saved(s: MediaShareSession): MediaRecipient {
        checkSession(s)
        val chat=call(s,"createPrivateChat","user_id" to s.account,"force" to false)
        return MediaRecipient("u:${s.account}","Saved Messages",chat.getLong("id"),s.account)
    }
    suspend fun search(s: MediaShareSession,query: String): List<MediaRecipient> = coroutineScope {
        checkSession(s);if(query.isBlank())return@coroutineScope emptyList()
        val chats=async {call(s,"searchChatsOnServer","query" to query,"limit" to 30).optJSONArray("chat_ids")}
        val contacts=async {call(s,"searchContacts","query" to query,"limit" to 30).optJSONArray("user_ids")}
        val chatIds=chats.await();val users=contacts.await()
        val rows=(0 until (chatIds?.length() ?: 0)).map {i ->async {
            val c=call(s,"getChat","chat_id" to chatIds!!.getLong(i));val user=c.optJSONObject("type")?.optLong("user_id")?.takeIf {it>0}
            MediaRecipient(if(user!=null)"u:$user" else "c:${c.getLong("id")}",c.optString("title"),c.getLong("id"),user)
        }}.awaitAll()
        val people=(0 until (users?.length() ?: 0)).map {i ->async {
            val u=call(s,"getUser","user_id" to users!!.getLong(i));val id=u.getLong("id")
            MediaRecipient("u:$id",listOf(u.optString("first_name"),u.optString("last_name")).filter {it.isNotBlank()}.joinToString(" "),user=id)
        }}.awaitAll()
        (rows+people).distinctBy {it.key}
    }
    suspend fun canForward(s: MediaShareSession,item: MediaItem): Boolean {
        checkSession(s);val result=TdlibMessagingClient(manager,s.account).canForward(item.chatId,listOf(item.messageId));checkSession(s);return result
    }
    suspend fun forward(s: MediaShareSession,item: MediaItem,target: MediaRecipient) {
        checkSession(s)
        val destination=target.chat ?: call(s,"createPrivateChat","user_id" to requireNotNull(target.user),"force" to false).getLong("id")
        val sent=TdlibMessagingClient(manager,s.account).forwardMessages(item.chatId,listOf(item.messageId),destination)
        checkSession(s);check(sent.size==1 && sent.none {it.delivery==com.vector.core.Delivery.Failed}) {"Forwarding was not confirmed. Check the destination before retrying."}
    }
    internal suspend fun sendProfileLink(s: MediaShareSession, username: String, target: MediaRecipient) {
        val own = call(s, "getMe")
        val active = own.optJSONObject("usernames")?.optJSONArray("active_usernames")
        check(own.optLong("id") == s.account && (0 until (active?.length() ?: 0)).any {
            active?.optString(it).equals(username, ignoreCase = true)
        })
        val destination = target.chat ?: call(s, "createPrivateChat", "user_id" to requireNotNull(target.user),
            "force" to false).getLong("id")
        val sent = TdlibMessagingClient(manager, s.account).sendText(destination, "https://t.me/$username", null)
        checkSession(s)
        check(sent.delivery != com.vector.core.Delivery.Failed)
    }
}
