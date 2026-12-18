package com.vector.messenger.signal

import org.json.JSONObject

internal const val DAY = 86_400_000L
internal const val MAX_TIMER = 28 * 86400

private fun alias(peer: String, at: Long, out: Boolean) = "revision/" + token(peer) + "/" + rowId(at, out)
internal fun SignalJournal.resolve(peer: String, at: Long, out: Boolean) =
    row(peer, this[alias(peer, at, out)]?.decodeToString() ?: rowId(at, out))

// Invert deadlines so the journal's descending index yields the next expiration in one lookup.
private fun expiryKey(at: Long, row: SignalRow) = "expire/" + index(9_999_999_999_999_999L - at) + "/" + row.key

internal fun SignalJournal.startExpiry(row: SignalRow, start: Long) {
    val seconds = row.data.optInt("seconds")
    if (seconds <= 0) return
    val deadline = start.coerceIn(0, System.currentTimeMillis()) + seconds * 1000L
    val old = row.data.optLong("deadline")
    if (old in 1..deadline) return
    if (old > 0) this[expiryKey(old, row)] = null
    row.data.put("deadline", deadline)
    put(expiryKey(deadline, row), JSONObject().put("peer", row.peer).put("id", row.id).put("at", deadline))
}

internal fun SignalJournal.clearAction(peer: String, at: Long) {
    val info = info(peer)
    if (info.optLong("actionAt") == at) {
        info.remove("action")
        put(peerKey(peer), info)
    }
}

internal fun SignalJournal.erase(row: SignalRow) {
    val peer = row.peer
    val info = info(peer)
    this[row.key] = null
    this["gone/" + row.key] = byteArrayOf(1)
    if (row.data.has("deadline")) this[expiryKey(row.data.getLong("deadline"), row)] = null
    if (!row.outgoing && !row.data.optBoolean("seen")) info.put("unread", (info.optInt("unread") - 1).coerceAtLeast(0))
    if (info.optLong("last") == row.timestamp) {
        val latest = keys(messagePrefix(peer), limit = 1).firstOrNull()?.let { SignalRow(json(it)!!) }
        info.put("last", latest?.timestamp ?: 0L).put("preview", latest?.body?.take(120).orEmpty())
    }
    for (prefix in listOf("out/", "failed/", "mirror/")) {
        for (key in keys(prefix, limit = Int.MAX_VALUE)) {
            val item = json(key) ?: continue
            if (item.optString("peer") == peer && (item.optString("target") == row.id ||
                    (row.outgoing && item.optLong("time") == row.timestamp))) {
                if (info.optLong("actionAt") == item.optLong("time")) info.remove("action")
                this[key] = null
            }
        }
    }
    put(peerKey(peer), info)
}

internal fun SignalJournal.expire(now: Long, updated: MutableSet<String>): Long? {
    while (true) {
        val key = keys("expire/", limit = 1).firstOrNull() ?: return null
        val entry = json(key)!!
        val deadline = entry.getLong("at")
        if (deadline > now) return deadline
        atomic {
            val peer = entry.getString("peer")
            row(peer, entry.getString("id"))?.takeIf { it.data.optLong("deadline") == deadline }?.let {
                erase(it)
                updated.add(peer)
            }
            this[key] = null
        }
    }
}

internal fun JSONObject.applyTimer(at: Long, seconds: Long, version: Long) {
    if (seconds !in 0L..MAX_TIMER.toLong() || version !in 0L until Int.MAX_VALUE.toLong()) return
    val prior = optLong("version")
    if (version < prior || (version == prior && at < optLong("timerAt"))) return
    put("seconds", seconds).put("version", version).put("timerAt", at).put("expires", false)
}

/** Called only after authenticated decryption, or acceptance of a local encrypted packet.
 * The envelope determines the actor. A target author is only meaningful for reactions. */
internal fun SignalJournal.applyDirect(peer: String, self: String, at: Long, out: Boolean,
    data: ByteArray?, edit: ByteArray?, start: Long = at): Boolean {
    if (at <= 0 || blocked(peer) || (data == null) == (edit == null)) return false
    val change = edit?.let { Fields(it) }
    val msg = Fields(data ?: change?.blobs?.get(2) ?: return false)
    if (msg.numbers[7] != at || msg.numbers[14] == 1L || (msg.numbers[12] ?: 0) > 8 ||
        msg.blobs.keys.any { it in setOf(2, 3, 9, 11, 15, 19, 20, 21, 22, 24, 25, 26, 27, 28, 29) }) return false
    val seconds = msg.numbers[5] ?: 0L
    if (seconds !in 0L..MAX_TIMER.toLong()) return false
    val flags = msg.numbers[4] ?: 0L
    if (listOf(change != null, 16 in msg.blobs, 17 in msg.blobs, flags != 0L).count { it } > 1) return false
    if (flags != 0L) {
        if (flags != 2L) return false
        put(peerKey(peer), info(peer).apply { applyTimer(at, seconds, msg.numbers[23] ?: 0L) })
        return true
    }
    msg.blobs[16]?.let {
        val reaction = Fields(it)
        val author = reaction.aci(6, 4) ?: return false
        if (author != peer && author != self) return false
        val target = resolve(peer, reaction.numbers[5] ?: return false, author == self) ?: return false
        val emoji = reaction.text(1)?.takeIf { it.length in 1..32 && it.none(Char::isISOControl) } ?: return false
        val field = if (out) "mine" else "theirs"
        if (at <= target.data.optLong(field + "At")) return false
        target.data.put(field + "At", at)
        if (reaction.numbers[2] != 1L) target.data.put(field, emoji)
        else if (target.data.optString(field) == emoji) target.data.remove(field)
        put(target.key, target.data)
        return true
    }
    msg.blobs[17]?.let {
        val time = Fields(it).numbers[1] ?: return false
        if (time <= 0 || at - time !in 1..DAY) return false
        val target = resolve(peer, time, out)
        if (target == null) this["gone/" + messagePrefix(peer) + rowId(time, out)] = byteArrayOf(1)
        else {
            if (at - target.timestamp !in 1..DAY) return false
            erase(target)
        }
        return true
    }
    val body = msg.text(1)?.takeIf { it.isNotBlank() } ?: return false
    if (change != null) {
        val target = resolve(peer, change.numbers[1] ?: return false, out) ?: return false
        if (at <= target.revision || !target.accepted || (peer != self &&
            (at - target.timestamp > DAY || target.data.optInt("edits") >= 10))) return false
        target.data.put("revision", at).put("text", body).put("edits", target.data.optInt("edits") + 1)
        if (out) target.data.put("status", "Sent")
        this[alias(peer, at, out)] = target.id.encodeToByteArray()
        put(target.key, target.data)
        val info = info(peer)
        if (info.optLong("last") == target.timestamp) put(peerKey(peer), info.put("preview", body.take(120)))
        return true
    }
    val id = rowId(at, out)
    if (row(peer, id) != null || get("gone/" + messagePrefix(peer) + id) != null) return false
    if (5 in msg.numbers || 23 in msg.numbers) {
        put(peerKey(peer), info(peer).apply { applyTimer(at, seconds, msg.numbers[23] ?: 0L) })
    }
    val reply = msg.reply(peer, self)?.let { this["revision/" + token(peer) + "/" + it]?.decodeToString() ?: it }
    val row = SignalRow(peer, at, out, body, reply)
    row.data.put("seconds", seconds)
    if (out) {
        row.data.put("status", "Sent")
        startExpiry(row, start)
    }
    record(row)
    return true
}
