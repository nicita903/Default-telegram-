package com.vector.core.identity

@JvmInline
value class ProviderId(val value: String) { init { require(value.isNotBlank()) } }
data class AccountId(val providerId: ProviderId, val accountKey: String) { init { require(accountKey.isNotEmpty()) } }
data class CoreChatId(val accountId: AccountId, val remoteId: String) { init { require(remoteId.isNotEmpty()) } }
data class CoreMessageId(val chatId: CoreChatId, val remoteId: String) { init { require(remoteId.isNotEmpty()) } }
data class CoreUserId(val accountId: AccountId, val remoteId: String) { init { require(remoteId.isNotEmpty()) } }

/** Versioned, typed, length-prefixed UTF-16 encoding. Not encryption. No delimiter collisions. */
object CoreIdentityCodec {
    private fun encode(kind: String, parts: List<String>) = "dc1:$kind:" + parts.joinToString("") { "${it.length}:$it" }
    private fun parts(id: AccountId) = listOf(id.providerId.value, id.accountKey)
    private fun parts(id: CoreChatId) = parts(id.accountId) + id.remoteId
    fun encode(id: AccountId) = encode("a", parts(id))
    fun encode(id: CoreChatId) = encode("c", parts(id))
    fun encode(id: CoreMessageId) = encode("m", parts(id.chatId) + id.remoteId)
    fun encode(id: CoreUserId) = encode("u", parts(id.accountId) + id.remoteId)
    private fun decode(key: String, kind: String, count: Int): List<String> {
        val prefix = "dc1:$kind:"
        require(key.startsWith(prefix))
        var offset = prefix.length
        val result = List(count) {
            val colon = key.indexOf(':', offset)
            require(colon >= offset)
            val number = key.substring(offset, colon)
            val size = number.toIntOrNull()
            require(size != null && size > 0 && size.toString() == number && size <= key.length - colon - 1)
            offset = colon + 1
            key.substring(offset, offset + size).also { offset += size }
        }
        require(offset == key.length)
        return result
    }
    private fun account(parts: List<String>) = AccountId(ProviderId(parts[0]), parts[1])
    fun account(key: String): AccountId = account(decode(key, "a", 2))
    fun chat(key: String): CoreChatId = decode(key, "c", 3).let { CoreChatId(account(it), it[2]) }
    fun message(key: String): CoreMessageId = decode(key, "m", 4).let { CoreMessageId(CoreChatId(account(it), it[2]), it[3]) }
    fun user(key: String): CoreUserId = decode(key, "u", 3).let { CoreUserId(account(it), it[2]) }
}
