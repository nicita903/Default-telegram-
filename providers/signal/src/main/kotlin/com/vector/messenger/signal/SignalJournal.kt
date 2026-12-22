package com.vector.messenger.signal

import org.json.JSONObject
import java.io.Closeable
import java.security.MessageDigest
import java.util.Base64

/** Single owner on the account's IO queue. All values are encrypted before SQLite sees them. */
interface SignalJournal : Closeable {
    val mediaRoot: java.io.File? get() = null
    operator fun get(key: String): ByteArray?
    operator fun set(key: String, bytes: ByteArray?)
    fun keys(prefix: String, before: String? = null, limit: Int = 100): List<String>
    fun page(prefix: String, before: String?, limit: Int): List<ByteArray> =
        keys(prefix, before, limit).map { checkNotNull(get(it)) }
    fun <T> atomic(block: () -> T): T
}

internal fun SignalJournal.json(key: String) = get(key)?.let { JSONObject(it.decodeToString()) }
internal fun SignalJournal.put(key: String, json: JSONObject) {
    val bytes = json.toString().encodeToByteArray()
    try { set(key, bytes) } finally { bytes.fill(0) }
}
internal fun String.unbase() = Base64.getDecoder().decode(this)
internal fun token(value: String) = token(value.encodeToByteArray())
internal fun token(value: ByteArray): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(MessageDigest.getInstance("SHA-256").digest(value))
internal fun index(timestamp: Long) = timestamp.toString().padStart(16, '0')
internal fun messagePrefix(peer: String) = "m/${token(peer)}/"
internal fun rowId(timestamp: Long, outgoing: Boolean) = index(timestamp) + if (outgoing) "s" else "r"

enum class SignalStatus { Received, Sending, Sent, Delivered, Read, Failed }

class SignalRow internal constructor(internal val data: JSONObject) {
    val peer = data.getString("peer")
    val timestamp = data.getLong("time")
    val outgoing = data.getBoolean("out")
    val body = data.getString("text")
    val files by lazy(LazyThreadSafetyMode.PUBLICATION) { data.files() }
    val once get() = data.optBoolean("once")
    val viewed get() = data.optBoolean("viewed")
    val opened get() = data.optBoolean("opened")
    val preview get() = if (once) "View once" else body.ifEmpty { files.firstOrNull()?.name.orEmpty() }
    val seconds = data.optInt("seconds")
    val revision = data.optLong("revision", timestamp)
    val mine = data.optString("mine")
    val theirs = data.optString("theirs")
    internal fun canListLink(expectedPeer: String): Boolean =
        peer == expectedPeer && accepted && !once && seconds == 0 && !data.has("deadline") &&
            (body.contains("https://", ignoreCase = true) || body.contains("http://", ignoreCase = true))

    val accepted get() = status != SignalStatus.Sending && status != SignalStatus.Failed
    fun canDelete(now: Long) = outgoing && accepted && now - timestamp in 0 until DAY
    fun canEdit(now: Long, self: Boolean) = !once && !data.has("files") && outgoing && accepted && (self || (canDelete(now) && data.optInt("edits") < 10))
    val retryable get() = status == SignalStatus.Failed && failure != null
    val failure get() = data.optString("failure").takeIf { it.isNotEmpty() }
    val status get() = SignalStatus.valueOf(data.getString("status"))
    val replyId = data.optString("reply").ifEmpty { null }
    val id = rowId(timestamp, outgoing)
    internal val key = messagePrefix(peer) + id

    internal constructor(peer: String, time: Long, out: Boolean, text: String, reply: String?) :
        this(JSONObject().put("peer", peer).put("time", time).put("out", out).put("text", text)
            .put("reply", reply).put("status", if (out) "Sending" else "Received"))
}

internal fun SignalJournal.row(peer: String, id: String) = json(messagePrefix(peer) + id)?.let(::SignalRow)
internal fun SignalJournal.record(row: SignalRow) {
    if (get("gone/" + row.key) != null) return
    if (get(row.key) == null) {
        if (row.data.has("files") && !row.once) put("media/" + index(row.timestamp) + "/" + token(row.key),
            JSONObject().put("peer", row.peer).put("id", row.id))
        val info = info(row.peer)
        if (row.timestamp >= info.optLong("last")) {
            info.put("last", row.timestamp).put("preview", row.preview.take(120))
        }
        if (!row.outgoing) {
            val marker = "seen/" + token(row.peer) + "/" + row.id
            if (get(marker) != null) {
                startExpiry(row, this[marker]?.decodeToString()?.toLongOrNull() ?: row.timestamp)
                row.data.put("seen", true)
                this[marker] = null
            } else if (!row.data.optBoolean("seen")) info.put("unread", info.optInt("unread") + 1)
        }
        put(peerKey(row.peer), info)
    }
    put(row.key, row.data)
}
internal fun SignalJournal.failSend(peer: String, time: Long, reason: String) = atomic {
    val index = index(time)
    val pending = json("out/$index") ?: return@atomic
    val row = row(peer, rowId(time, true)) ?: return@atomic
    if (pending.getString("peer") != peer || row.status != SignalStatus.Sending) return@atomic
    row.data.put("failure", reason).put("status", SignalStatus.Failed.name)
    record(row)
    put("failed/$index", pending)
    this["out/$index"] = null
}

internal fun SignalJournal.retrySend(peer: String, time: Long): Boolean = atomic {
    val index = index(time)
    val pending = json("failed/$index") ?: return@atomic false
    val row = row(peer, rowId(time, true)) ?: return@atomic false
    if (pending.getString("peer") != peer || row.status != SignalStatus.Failed || get("out/$index") != null) return@atomic false
    row.data.remove("failure")
    row.data.put("status", SignalStatus.Sending.name)
    record(row)
    pending.remove("attempts")
    put("out/$index", pending)
    this["failed/$index"] = null
    true
}

internal fun SignalJournal.advance(peer: String, time: Long, status: SignalStatus) {
    val row = resolve(peer, time, true) ?: return
    if (time != row.revision) return
    if (row.status == SignalStatus.Read || (row.status == SignalStatus.Delivered && status != SignalStatus.Read)) return
    if (row.status == SignalStatus.Sent && status == SignalStatus.Failed) return
    row.data.remove("failure")
    if (row.seconds > 0 && !row.data.has("deadline") && status != SignalStatus.Failed) {
        val now = System.currentTimeMillis()
        row.data.put("started", now)
        startExpiry(row, now)
    }
    row.data.put("status", status.name)
    record(row)
    if (row.once && !row.opened && status != SignalStatus.Failed) consume(row)
    if (status in listOf(SignalStatus.Read, SignalStatus.Delivered, SignalStatus.Sent)) {
        for (prefix in listOf("out/", "failed/")) {
            val key = prefix + index(time)
            if (json(key)?.optString("peer") == peer) this[key] = null
        }
    }
}
