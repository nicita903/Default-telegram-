package com.vector.messenger.signal

import com.google.protobuf.CodedInputStream
import java.net.URI
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection

/** Only accepts pointers delivered through authenticated Signal control traffic. */
internal object SignalContacts {
    private const val MAX = 16 * 1024 * 1024
    private val service by lazy { SignalService() }

    fun download(pointer: ByteArray): ByteArray {
        val fields = Fields(pointer)
        val id = fields.text(15) ?: fields.numbers.getValue(1).toULong().toString()
        require(fields.numbers.getValue(4) in 0L..MAX.toLong())
        return verify(fields, fetch(fields.numbers[14] ?: 0L, id, MAX + 1024 * 1024))
    }

    fun fetch(cdn: Long, id: String, limit: Int): ByteArray {
        val host = when (cdn) {
            0L -> "cdn.signal.org"
            2L -> "cdn2.signal.org"
            3L -> "cdn3.signal.org"
            else -> error("Unsupported contact storage")
        }
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,256}")))
        val connection = URI("https://$host/attachments/$id").toURL().openConnection() as HttpsURLConnection
        try {
            connection.sslSocketFactory = service.sockets
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 15000
            connection.readTimeout = 25000
            require(connection.responseCode == 200)
            require(connection.contentLengthLong <= limit)
            val encrypted = connection.inputStream.use { stream ->
                val output = java.io.ByteArrayOutputStream()
                val block = ByteArray(16384)
                while (true) {
                    val count = stream.read(block)
                    if (count < 0) break
                    require(output.size() + count <= limit)
                    output.write(block, 0, count)
                }
                output.toByteArray()
            }
            return encrypted
        } finally { connection.disconnect() }
    }

    // Signal Android AttachmentCipherInputStream. Authenticate the entire file before parsing.
    internal fun verify(pointer: Fields, data: ByteArray): ByteArray {
        val key = pointer.blobs.getValue(3)
        val size = pointer.numbers.getValue(4)
        require(key.size == 64 && data.size >= 64 && size in 0L..MAX.toLong())
        require(MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(data), pointer.blobs.getValue(6)))
        val end = data.size - 32
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, 32, 32, "HmacSHA256"))
        mac.update(data, 0, end)
        require(MessageDigest.isEqual(mac.doFinal(), data.copyOfRange(end, data.size)))
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, 0, 32, "AES"), IvParameterSpec(data, 0, 16))
        val clear = cipher.doFinal(data, 16, end - 16)
        return try {
            require(size <= clear.size)
            clear.copyOf(size.toInt())
        } finally { clear.fill(0); key.fill(0) }
    }

    fun parse(bytes: ByteArray, accept: (String, String?, ByteArray?, Long, Long, String?) -> Unit) {
        val stream = CodedInputStream.newInstance(bytes)
        while (!stream.isAtEnd) {
            val length = stream.readUInt32()
            require(length in 1..65536)
            val details = Fields(stream.readRawBytes(length))
            val count = details.blobs[3]?.let { Fields(it).numbers[2] } ?: 0L
            require(count in 0L..MAX.toLong())
            val avatar = if (count in 1L..524288L) stream.readRawBytes(count.toInt())
                else { stream.skipRawBytes(count.toInt()); null }
            val peer = details.aci(13, 9) ?: continue
            accept(peer, details.text(2)?.trim()?.take(160)?.ifBlank { null }, avatar, details.numbers[8] ?: 0L, details.numbers[12] ?: 0L, details.text(1)?.takeIf { it.matches(Regex("[+][0-9]{6,15}")) })
        }
    }
}
