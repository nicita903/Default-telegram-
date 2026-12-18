package com.vector.messenger.signal

import com.google.protobuf.CodedInputStream
import org.signal.libsignal.messagebackup.BackupKey
import org.signal.libsignal.messagebackup.MessageBackup
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.protocol.ServiceId
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Only link-and-sync archives. Never open remote backups, or write plaintext to a file. */
internal class SignalHistory(private val self: String, private val db: SignalJournal) {
    companion object {
        // Only a bounded in-memory transfer is supported. Authenticate first, then parse the same bytes.
        const val MAX_ARCHIVE = 16 * 1024 * 1024
        fun open(self: String, ephemeral: ByteArray, encrypted: ByteArray): InputStream {
            require(encrypted.size in 64..MAX_ARCHIVE)
            val backup = BackupKey(ephemeral)
            val key = MessageBackupKey(backup, backup.deriveBackupId(ServiceId.Aci.parseFromString(self)))
            MessageBackup.validate(key, MessageBackup.Purpose.DEVICE_TRANSFER,
                { ByteArrayInputStream(encrypted) }, encrypted.size.toLong())
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val material = key.aesKey
            try {
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(material, "AES"), IvParameterSpec(encrypted, 0, 16))
            } finally { material.fill(0) }
            val payload = ByteArrayInputStream(encrypted, 16, encrypted.size - 16 - 32)
            return GZIPInputStream(CipherInputStream(payload, cipher))
        }
    }

    private val recipients = mutableMapOf<Long, String>()
    private val chats = mutableMapOf<Long, Long>()
    private var selfId: Long? = null

    /** Must be called in the account transaction, after successful libsignal validation. */
    fun importFrames(input: InputStream, active: () -> Boolean): Int {
        val stream = CodedInputStream.newInstance(input)
        stream.setSizeLimit(128 * 1024 * 1024)
        fun next(): Fields {
            val size = stream.readUInt32()
            require(size in 0..1024 * 1024)
            val bytes = stream.readRawBytes(size)
            return try { Fields(bytes) } finally { bytes.fill(0) }
        }
        require(next().numbers[1] == 1L)
        var count = 0
        while (!stream.isAtEnd) {
            check(active())
            val frame = next()
            frame.blobs[2]?.let { recipient(Fields(it)) }
            frame.blobs[3]?.let { chat(Fields(it)) }
            frame.blobs[4]?.let { if (message(Fields(it))) count++ }
        }
        return count
    }

    private fun recipient(record: Fields) {
        val id = record.numbers[1] ?: return
        if (5 in record.blobs) {
            selfId = id
            recipients[id] = self
            return
        }
        val contact = Fields(record.blobs[2] ?: return)
        if ((contact.numbers[5] ?: 0L) != 0L || (contact.numbers[6] ?: 0L) != 0L || 8 in contact.blobs) return
        val peer = ServiceId.Aci.parseFromBinary(contact.blobs[1] ?: return).toServiceIdString()
        if (peer == self || db.restricted(peer)) return
        recipients[id] = peer
    }

    private fun chat(record: Fields) {
        val id = record.numbers[1] ?: return
        val destination = record.numbers[2] ?: return
        if (destination !in recipients || record.numbers[3] == 1L || (record.numbers[5] ?: 0L) != 0L) return
        chats[id] = destination
    }

    private fun message(item: Fields): Boolean {
        val destination = chats[item.numbers[1]] ?: return false
        val peer = recipients.getValue(destination)
        val time = item.numbers[3]?.takeIf { it > 0 } ?: return false
        if (4 in item.numbers || 5 in item.numbers || item.numbers[7] == 1L) return false
        val standard = Fields(item.blobs[11] ?: return false)
        if (3 in standard.blobs || 5 in standard.blobs) return false
        val text = Fields(standard.blobs[2] ?: return false).text(1)?.takeIf { it.isNotBlank() } ?: return false
        val author = item.numbers[2] ?: return false
        val outgoing = 9 in item.blobs
        if (outgoing && author != selfId) return false
        if (!outgoing && (8 !in item.blobs || author != destination || peer == self)) return false
        if (db.resolve(peer, time, outgoing) != null || db["gone/" + messagePrefix(peer) + rowId(time, outgoing)] != null) return false
        val row = SignalRow(peer, time, outgoing, text, null)
        if (outgoing) {
            val detail = Fields(item.blobs.getValue(9))
            val status = detail.blobs[1]?.let { Fields(it) }
            val state = when {
                status == null && peer == self -> SignalStatus.Sent
                status?.numbers?.get(1) != destination -> return false
                6 in status.blobs || 7 in status.blobs -> SignalStatus.Read
                5 in status.blobs -> SignalStatus.Delivered
                4 in status.blobs -> SignalStatus.Sent
                9 in status.blobs -> SignalStatus.Failed
                else -> return false
            }
            row.data.put("status", state.name)
        } else if (Fields(item.blobs.getValue(8)).numbers[3] == 1L) {
            row.data.put("seen", true)
        }
        db.record(row)
        return true
    }
}
