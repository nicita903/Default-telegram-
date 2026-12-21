package com.vector.messenger.signal

import org.json.JSONObject
import org.signal.libsignal.net.*
import java.util.concurrent.TimeUnit
import org.signal.libsignal.protocol.ServiceId

internal fun peerKey(peer: String) = "peer/" + token(peer)
internal fun SignalJournal.info(peer: String) = json(peerKey(peer))
    ?: JSONObject().put("peer", peer).put("name", "Signal · " + peer.take(8))
internal fun SignalJournal.blocked(peer: String) = get("localBlock/" + token(peer)) != null || get("blocked/" + token(peer)) != null
internal fun SignalJournal.restricted(peer: String) = blocked(peer) || info(peer).run { optBoolean("expires") || optBoolean("request") }

/** Serialized by the inbox. Message, index and session writes share a transaction. */
internal class SignalSync(private val db: SignalJournal, private val self: String, ownPni: String? = null) {
    private val selfPni = ownPni?.let { "PNI:" + it.removePrefix("PNI:") }

    internal fun recipient(aci: String?, pni: String?, phone: String, requested: Set<String>): String? {
        if (phone !in requested || aci == self || (pni != null && (pni == selfPni || db.blocked(pni)))) return null
        // Only an authenticated, signed association may promote a phone identifier.
        val verified = pni?.let { db["pniLink/" + token(it)]?.decodeToString() }
        val id = aci ?: verified ?: pni ?: return null
        return id.takeUnless { it == self || db.blocked(it) }
    }

    // Called in the receive transaction only after a valid PniSignatureMessage.
    // No identity, verified flag, session or frozen ciphertext crosses address types.
    fun promotePhone(pni: String, aci: String): Boolean {
        val old = db.json(peerKey(pni)) ?: return false
        val target = db.info(aci)
        if (db.blocked(aci) || db.blocked(pni) || old.optBoolean("declined") || target.optBoolean("declined")) return false
        val rows = db.page(messagePrefix(pni), null, Int.MAX_VALUE).map { SignalRow(JSONObject(it.decodeToString())) }
        if (rows.any { !it.outgoing || it.files.isNotEmpty() || it.seconds != 0 || it.revision != it.timestamp ||
                db.row(aci, it.id) != null }) return false
        for (field in listOf("localName", "localPhone", "manualPhone", "phone", "contactTime", "contact", "pinned")) {
            if (old.has(field) && !target.has(field)) target.put(field, old.get(field))
        }
        if (!target.has("username") && !target.has("profileAt") && !target.has("last")) target.put("name", old.getString("name"))
        db.put(peerKey(aci), target)
        for (row in rows) {
            val at = index(row.timestamp)
            for (prefix in listOf("out/", "failed/")) {
                val slot = prefix + at
                val item = db.json(slot) ?: continue
                if (item.optString("peer") != pni) continue
                if (item.has("packets")) {
                    // Delivery is ambiguous. Never re-encrypt an already submitted packet for another address.
                    db[slot] = null
                    row.data.put("status", SignalStatus.Failed.name)
                    row.data.remove("failure")
                } else db.put(slot, item.put("peer", aci))
            }
            db[row.key] = null
            db.record(SignalRow(row.data.put("peer", aci)))
        }
        val index = "phonebook/" + token(pni)
        if (db[index] != null) {
            db[index] = null
            db["phonebook/" + token(aci)] = aci.encodeToByteArray()
        }
        db["pniLink/" + token(pni)] = aci.encodeToByteArray()
        db[peerKey(pni)] = null
        return true
    }

    class DiscoveryFailure(val reason: String) : Exception()

    // CDSI supports a PNI-only result. Keep the type prefix through prekey fetch and delivery.
    fun resolveNumbers(network: Network, socket: AuthenticatedChatConnection, names: Map<String, String>): Map<String, String> {
        val found = mutableMapOf<String, String>()
        if (names.isNotEmpty()) {
            val response = socket.send(ChatConnection.Request("GET", "/v2/directory/auth", emptyMap(), null, 15000))
                .get(20, TimeUnit.SECONDS)
            when (response.status()) {
                200 -> Unit
                401, 403 -> throw DiscoveryFailure("Signal refused directory authentication. Reconnect your account.")
                429 -> throw DiscoveryFailure("Signal limited contact checks. Wait before retrying.")
                else -> throw DiscoveryFailure("Signal directory authentication is unavailable.")
            }
            val auth = JSONObject(response.body().decodeToString())
            val access = mutableMapOf<ServiceId, org.signal.libsignal.zkgroup.profiles.ProfileKey>()
            for (key in db.keys("phonebook/", limit = Int.MAX_VALUE)) {
                val peer = db[key]?.decodeToString() ?: continue
                if (peer.startsWith("PNI:") || db.blocked(peer)) continue
                val info = db.info(peer)
                if (info.optString("localPhone", info.optString("phone")) !in names || info.optBoolean("request")) continue
                val bytes = db["sharedProfile/" + token(peer)] ?: continue
                try {
                    if (bytes.size == 32) access[ServiceId.Aci.parseFromString(peer)] = org.signal.libsignal.zkgroup.profiles.ProfileKey(bytes)
                } finally { bytes.fill(0) }
            }
            val request = CdsiLookupRequest(emptySet(), names.keys, access, java.util.Optional.empty())
            val results = network.cdsiLookup(auth.getString("username"), auth.getString("password"), request) {}
                .get(40, TimeUnit.SECONDS)
            for ((number, entry) in results.entries()) {
                val phone = "+" + number.removePrefix("+")
                if (phone !in names) throw DiscoveryFailure("Signal returned an unexpected directory response.")
                val id = recipient(entry.aci?.toServiceIdString(), entry.pni?.toServiceIdString(), phone, names.keys) ?: continue
                found[id] = phone
            }
        }
        return found
    }

    fun discover(network: Network, socket: AuthenticatedChatConnection, names: Map<String, String>, now: Long,
                 linked: Boolean = false): Int {
        val found = resolveNumbers(network, socket, names)
        applyPhonebook(found, names, now, linked)
        return found.size
    }

    // Linked-device snapshots belong to the primary. Local discovery must not advance their cursor.
    internal fun applyPhonebook(found: Map<String, String>, names: Map<String, String>, now: Long, linked: Boolean) {
        db.atomic {
            val missing = db.keys("phonebook/", limit = Int.MAX_VALUE).toMutableSet()
            for ((peer, phone) in found) {
                val name = names.getValue(phone)
                val index = "phonebook/" + token(peer)
                missing.remove(index)
                val info = db.info(peer)
                if (linked) {
                    db.put(peerKey(peer), info.put("localRemoved", false).put("localPhone", phone).put("localName", name))
                } else if (info.optString("phone") != phone || info.optString("name") != name || !info.optBoolean("contact")) {
                    db.put(peerKey(peer), info.put("phone", phone).put("name", name).put("contact", true).put("contactTime", now))
                }
                if (db[index] == null) db[index] = peer.encodeToByteArray()
            }
            for (key in missing) {
                val peer = db[key]?.decodeToString() ?: continue
                val info = db.info(peer)
                if (linked) {
                    info.remove("localName")
                    info.remove("localPhone")
                    info.put("localRemoved", true)
                    db.put(peerKey(peer), info)
                } else db.put(peerKey(peer), info.put("phone", "").put("contact", false).put("contactTime", now)
                    .put("name", info.optString("username", "Signal · " + peer.take(8))))
                db[key] = null
            }
            if (!linked) db["snapshot"] = now.toString().encodeToByteArray()
        }
    }

    fun contacts(bytes: ByteArray, complete: Boolean, timestamp: Long, changed: MutableSet<String> = mutableSetOf()) {
        val missing = if (complete) db.keys("contact/", limit = Int.MAX_VALUE).toMutableSet() else mutableSetOf()
        SignalContacts.parse(bytes) { peer, name, avatar, timer, version, phone ->
            if (peer == self) return@parse
            val hash = token(peer)
            val index = "contact/$hash"
            missing.remove(index)
            val info = db.info(peer)
            if (timestamp <= info.optLong("contactTime")) return@parse
            changed.add(peer)
            info.put("phone", phone.orEmpty()).put("contactTime", timestamp).put("contact", true).apply { applyTimer(timestamp, timer, version) }
                .put("name", name ?: info.optString("username", "Signal · " + peer.take(8)))
            val avatarKey = "avatar/$hash"
            if (avatar != null || (complete && !info.optBoolean("profilePhoto"))) {
                info.put("profilePhoto", false)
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
            info.remove("profileAt")
            info.put("phone", "").put("contact", false).put("photo", "").put("contactTime", timestamp)
                .put("name", info.optString("username", "Signal · " + peer.take(8)))
            db.put(peerKey(peer), info)
        }
    }

    fun read(peer: String, time: Long, started: Long = System.currentTimeMillis()) {
        val id = rowId(time, false)
        val row = db.resolve(peer, time, false)
        if (row == null) {
            db["seen/" + token(peer) + "/" + id] = started.toString().encodeToByteArray()
            return
        }
        if (row.data.optBoolean("seen") || row.data.optBoolean("read")) return
        db.startExpiry(row, started)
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
                db.clearAction(peer, out.getLong("time"))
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
                read(peer, at, time)
                if (db[peerKey(peer)] != null) updates.add(peer)
            }
        }
        sync.blobs[11]?.let {
            val opened = Fields(it)
            val peer = opened.aci(4, 3) ?: return
            val id = rowId(opened.numbers[2] ?: return, false)
            db["opened/" + messagePrefix(peer) + id] = byteArrayOf(1)
            db.row(peer, id)?.takeIf { row -> row.once }?.let { row ->
                db.consume(row)
                updates.add(peer)
            }
        }
        val sent = Fields(sync.blobs[1] ?: return)
        if (sent.numbers[6] == 1L || 8 in sent.blobs) return
        val destination = sent.destination(12, 7) ?: return
        val peer = db["pniLink/" + token(destination)]?.decodeToString() ?: destination
        if (peer.startsWith("PNI:") && db[peerKey(peer)] == null) return
        val at = sent.numbers[2] ?: return
        if (db.applyDirect(peer, self, at, true, sent.blobs[3], sent.blobs[10], sent.numbers[4] ?: at)) updates.add(peer)
    }
}

internal fun Fields.reply(peer: String, self: String): String? {
    val quote = Fields(blobs[8] ?: return null)
    if (9 in quote.blobs) return null
    val author = quote.aci(8, 5)
    return quote.numbers[1]?.takeIf { author == peer || author == self }?.let { rowId(it, author == self) }
}

internal fun phonebookFingerprint(numbers: Map<String, String>) = token(
    numbers.toSortedMap().entries.joinToString("") { (number, name) -> "${number.length}:$number${name.length}:$name" }
)
