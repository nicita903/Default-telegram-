package com.vector.messenger.signal

import org.json.JSONObject
import org.signal.libsignal.net.*
import java.util.concurrent.TimeUnit
import org.signal.libsignal.protocol.ServiceId

internal fun peerKey(peer: String) = "peer/" + token(peer)
internal fun SignalJournal.info(peer: String) = json(peerKey(peer))
    ?: JSONObject().put("peer", peer).put("name", "Signal · " + peer.take(8))
internal fun SignalJournal.blocked(peer: String) = get("blocked/" + token(peer)) != null
internal fun SignalJournal.restricted(peer: String) = blocked(peer) || info(peer).optBoolean("expires")

/** Serialized by the inbox. Message, index and session writes share a transaction. */
internal class SignalSync(private val db: SignalJournal, private val self: String) {
    // Only explicit phonebook opt-in. Names stay local. PNI-only results cannot start ACI conversations.
    fun discover(network: Network, socket: AuthenticatedChatConnection, names: Map<String, String>, now: Long): Int {
        val found = mutableMapOf<String, String>()
        if (names.isNotEmpty()) {
            val response = socket.send(ChatConnection.Request("GET", "/v2/directory/auth", emptyMap(), null, 15000))
                .get(20, TimeUnit.SECONDS)
            check(response.status() == 200)
            val auth = JSONObject(response.body().decodeToString())
            val request = CdsiLookupRequest(emptySet(), names.keys, emptyMap(), java.util.Optional.empty())
            val results = network.cdsiLookup(auth.getString("username"), auth.getString("password"), request) {}
                .get(40, TimeUnit.SECONDS)
            for ((number, entry) in results.entries()) {
                val id = entry.aci?.toServiceIdString() ?: continue
                if (id == self || db.blocked(id)) continue
                val name = names[number] ?: names["+$number"] ?: continue
                found[id] = name
            }
        }
        db.atomic {
            val missing = db.keys("phonebook/", limit = Int.MAX_VALUE).toMutableSet()
            for ((peer, name) in found) {
                val index = "phonebook/" + token(peer)
                missing.remove(index)
                val info = db.info(peer)
                if (info.optString("name") != name || !info.optBoolean("contact")) {
                    db.put(peerKey(peer), info.put("name", name).put("contact", true).put("contactTime", now))
                }
                if (db[index] == null) db[index] = peer.encodeToByteArray()
            }
            for (key in missing) {
                val peer = db[key]?.decodeToString() ?: continue
                val info = db.info(peer)
                db.put(peerKey(peer), info.put("contact", false).put("contactTime", now)
                    .put("name", info.optString("username", "Signal · " + peer.take(8))))
                db[key] = null
            }
            db["snapshot"] = now.toString().encodeToByteArray()
        }
        return found.size
    }

    fun contacts(bytes: ByteArray, complete: Boolean, timestamp: Long, changed: MutableSet<String> = mutableSetOf()) {
        val missing = if (complete) db.keys("contact/", limit = Int.MAX_VALUE).toMutableSet() else mutableSetOf()
        SignalContacts.parse(bytes) { peer, name, avatar, timer ->
            if (peer == self) return@parse
            val hash = token(peer)
            val index = "contact/$hash"
            missing.remove(index)
            val info = db.info(peer)
            if (timestamp <= info.optLong("contactTime")) return@parse
            changed.add(peer)
            info.put("contactTime", timestamp).put("contact", true).put("expires", timer > 0)
                .put("name", name ?: info.optString("username", "Signal · " + peer.take(8)))
            val avatarKey = "avatar/$hash"
            if (avatar != null || complete) {
                val digest = avatar?.let { token(it) }.orEmpty()
                if (digest != info.optString("photo")) {
                    db[avatarKey] = avatar
                    info.put("photo", digest)
                }
            }
            if (db[index] == null) db[index] = peer.encodeToByteArray()
            db.put(peerKey(peer), info)
        }
        for (index in missing) {
            val peer = db[index]!!.decodeToString()
            val info = db.info(peer)
            if (info.optLong("contactTime") > timestamp) continue
            db[index] = null
            db["avatar/" + token(peer)] = null
            info.put("contact", false).put("photo", "").put("contactTime", timestamp)
                .put("name", info.optString("username", "Signal · " + peer.take(8)))
            db.put(peerKey(peer), info)
        }
    }

    fun read(peer: String, time: Long) {
        val id = rowId(time, false)
        val row = db.row(peer, id)
        if (row == null) {
            db["seen/" + token(peer) + "/" + id] = byteArrayOf(1)
            return
        }
        if (row.data.optBoolean("seen") || row.data.optBoolean("read")) return
        db.put(row.key, row.data.put("seen", true))
        val info = db.info(peer)
        db.put(peerKey(peer), info.put("unread", (info.optInt("unread") - 1).coerceAtLeast(0)))
    }

    private fun blocks(bytes: ByteArray, time: Long) {
        if (time <= (db["blockTime"]?.decodeToString()?.toLong() ?: 0L)) return
        val list = Fields(bytes, setOf(3, 4, 6)).lists
        val blocked = mutableSetOf<String>()
        list[3]?.forEach { blocked.add(ServiceId.Aci.parseFromString(it.decodeToString()).toServiceIdString()) }
        list[4]?.forEach { blocked.add(ServiceId.Aci.parseFromBinary(it).toServiceIdString()) }
        list[6]?.forEach { blocked.add(ServiceId.Aci.parseFromBinary(Fields(it).blobs.getValue(1)).toServiceIdString()) }
        val fresh = blocked.mapTo(mutableSetOf()) { "blocked/" + token(it) }
        val previous = db.keys("blocked/", limit = Int.MAX_VALUE).toSet()
        (previous - fresh).forEach { db[it] = null }
        (fresh - previous).forEach { db[it] = byteArrayOf(1) }
        for (key in listOf("out/", "failed/").flatMap { db.keys(it, limit = Int.MAX_VALUE) }) {
            val out = db.json(key)!!
            val peer = out.getString("peer")
            if (peer in blocked) {
                db.advance(peer, out.getLong("time"), SignalStatus.Failed)
                db[key] = null
            }
        }
        db["blockTime"] = time.toString().encodeToByteArray()
    }

    /** Caller has verified both the sender ACI and the local identity key via libsignal. */
    fun apply(bytes: ByteArray, time: Long, updates: MutableSet<String> = mutableSetOf(), reload: () -> Unit = {}) {
        val sync = Fields(bytes, setOf(5))
        sync.blobs[6]?.let { blocks(it, time); reload() }
        sync.blobs[2]?.let { contacts ->
            val update = Fields(contacts)
            if (update.blobs.containsKey(1) && time > (db["snapshot"]?.decodeToString()?.toLong() ?: 0L)) {
                val key = "sync/" + index(time)
                if (update.numbers[2] == 1L) {
                    // A fresh complete snapshot supersedes older/expired undownloaded pointers.
                    db.keys("sync/", before = key, limit = Int.MAX_VALUE).forEach { db[it] = null }
                }
                db[key] = contacts
            }
        }
        sync.lists[5]?.forEach {
            val event = Fields(it)
            val peer = event.aci(4, 3) ?: return@forEach
            val at = event.numbers[2] ?: return@forEach
            if (at > 0 && !db.blocked(peer)) {
                read(peer, at)
                if (db[peerKey(peer)] != null) updates.add(peer)
            }
        }
        val sent = Fields(sync.blobs[1] ?: return)
        if (sent.isPni(12, 7) || sent.numbers[6] == 1L || 8 in sent.blobs || 10 in sent.blobs) return
        val peer = sent.aci(12, 7) ?: return
        val at = sent.numbers[2] ?: return
        if (at <= 0 || db.restricted(peer) || db.row(peer, rowId(at, true)) != null) return
        val message = Fields(sent.blobs[3] ?: return)
        val text = message.directText(at) ?: return
        val row = SignalRow(peer, at, true, text, message.reply(peer, self))
        row.data.put("status", SignalStatus.Sent.name)
        db.record(row)
        updates.add(peer)
    }
}

internal fun Fields.directText(time: Long): String? {
    if (numbers[7] != time || 15 in blobs || 2 in blobs || 21 in blobs || (numbers[5] ?: 0L) != 0L ||
        numbers[14] == 1L || (numbers[4] ?: 0L) != 0L) return null
    return text(1)?.takeIf { it.isNotBlank() }
}

internal fun Fields.reply(peer: String, self: String): String? {
    val quote = Fields(blobs[8] ?: return null)
    val author = quote.aci(8, 5)
    return quote.numbers[1]?.takeIf { author == peer || author == self }?.let { rowId(it, author == self) }
}
