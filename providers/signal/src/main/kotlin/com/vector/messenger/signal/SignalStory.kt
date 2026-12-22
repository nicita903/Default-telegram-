package com.vector.messenger.signal

import com.vector.core.identity.CoreMessageId
import com.vector.core.identity.AccountId
import com.vector.core.identity.CoreChatId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class SignalStory internal constructor(val id: CoreMessageId, val publishedAt: Long, val expiresAt: Long,
    val text: String, val file: SignalFile?, val allowsReplies: Boolean) {
    override fun toString() = "SignalStory([redacted])"
}

private const val STORY_LIFETIME = 86_400_000L
internal fun storyKey(peer: String, id: String) = "story/" + id + "/" + token(peer)

internal fun parsePrivateStory(peer: String, timestamp: Long, bytes: ByteArray, now: Long): SignalRow? {
    if (timestamp !in (now - STORY_LIFETIME + 1)..(now + 300_000L)) return null
    val story = Fields(bytes)
    val pointer = story.blobs[3]
    val text = story.blobs[4]
    if (2 in story.blobs || (pointer == null) == (text == null)) return null
    val file = pointer?.let(::SignalFile)?.takeIf { it.photo || it.video }
    if (pointer != null && file == null) return null
    val body = text?.let { Fields(it).text(1)?.take(4096) }.orEmpty()
    if (file == null && body.isBlank()) return null
    return SignalRow(peer, timestamp, false, body, null).apply {
        if (file != null) data.files(listOf(file))
        data.put("deadline", minOf(timestamp, now) + STORY_LIFETIME)
        data.put("allowsReplies", story.numbers[5] == 1L)
    }
}

internal fun SignalJournal.story(peer: String, id: String): SignalRow? =
    json(storyKey(peer, id.removePrefix("story/")))?.let(::SignalRow)

internal fun SignalJournal.storyMedia(row: SignalRow, file: SignalFile): File =
    mediaFile(row, file).let { File(it.parentFile, "story-" + it.name) }

internal class SignalStoryStore(private val db: SignalJournal, private val account: AccountId,
    private val scope: CoroutineScope) {
    private val feed = MutableStateFlow<List<SignalStory>>(emptyList())
    val stories = feed.asStateFlow()
    private var expiry: Job? = null

    fun accept(peer: String, timestamp: Long, content: ByteArray): Boolean {
        val info = db.info(peer)
        if (db.restricted(peer) || (!info.optBoolean("contact") && !info.has("localPhone"))) return false
        val row = runCatching { parsePrivateStory(peer, timestamp, content, System.currentTimeMillis()) }.getOrNull() ?: return false
        val key = storyKey(peer, row.id)
        if (db[key] != null) return false
        db.put(key, row.data)
        return true
    }

    fun refresh() {
        val now = System.currentTimeMillis()
        val entries = ArrayList<SignalStory>()
        var nextExpiry = Long.MAX_VALUE
        var before: String? = null
        do {
            val keys = db.keys("story/", before, 128)
            for (key in keys) {
                val row = db.json(key)?.let(::SignalRow) ?: continue
                val expires = row.data.getLong("deadline")
                if (expires <= now) {
                    row.files.forEach { db.storyMedia(row, it).delete() }
                    db[key] = null
                } else {
                    nextExpiry = minOf(nextExpiry, expires)
                    if (!db.restricted(row.peer) && entries.size < 200) {
                        val id = CoreMessageId(CoreChatId(account, row.peer), "story/" + row.id)
                        entries += SignalStory(id, row.timestamp, expires, row.body, row.files.singleOrNull(), row.data.optBoolean("allowsReplies"))
                    }
                }
            }
            before = keys.lastOrNull()
        } while (keys.size == 128)
        feed.value = entries
        expiry?.cancel()
        expiry = nextExpiry.takeUnless { it == Long.MAX_VALUE }?.let { due ->
            scope.launch {
                delay((due - System.currentTimeMillis()).coerceAtLeast(1))
                refresh()
            }
        }
    }
    fun close() {
        expiry?.cancel()
        feed.value = emptyList()
    }
}
