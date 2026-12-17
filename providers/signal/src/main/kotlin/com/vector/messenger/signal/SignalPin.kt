// SPDX-License-Identifier: AGPL-3.0-only
// Signal-Android a012ce59, SecureValueRecoveryV2, PinHashUtil and HmacSIV (Signal Messenger, LLC).
package com.vector.messenger.signal

import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.signal.libsignal.svr2.PinHash
import org.signal.libsignal.svr2.Svr2Client
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal object SignalPin {
    private const val ENCLAVE = "fdbbacdc0c043d0d53fe1440f62728de0386f45ab0a275bd8f99e03a02af355e"
    private const val LEGACY = "ced8217b26228e4b210c985786999d095c4958a94faf37b14acaf25c4cbb02a4"

    fun normalize(input: String): ByteArray {
        val trimmed = input.trim()
        require(trimmed.isNotEmpty())
        val text = if (trimmed.all(Char::isDigit)) trimmed.map { it.digitToInt() }.joinToString("") else trimmed
        return Normalizer.normalize(text, Normalizer.Form.NFKD).encodeToByteArray()
    }

    fun restore(client: OkHttpClient, auth: JSONObject, pin: String): ByteArray {
        val normalized = normalize(pin)
        try {
            for (id in listOf(ENCLAVE, LEGACY)) {
                val measurement = id.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                val username = auth.getString("username")
                val hash = PinHash.svr2(normalized, username, measurement)
                val request = Request.Builder().url("wss://svr2.signal.org/v1/$id")
                    .header("Authorization", Credentials.basic(username, auth.getString("password")))
                    .header("User-Agent", AGENT).build()
                val messages = LinkedBlockingQueue<ByteString>(4)
                val ws = client.newWebSocket(request, object : WebSocketListener() {
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { messages.offer(ByteString.EMPTY) }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { messages.offer(ByteString.EMPTY) }
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        if (bytes.size > 1048576 || !messages.offer(bytes)) webSocket.cancel()
                    }
                })
                fun receive() = messages.poll(20, TimeUnit.SECONDS)?.takeIf { it.size > 0 }?.toByteArray() ?: throw IOException()
                try {
                    val enclave = Svr2Client(measurement, receive(), Instant.now())
                    check(ws.send(enclave.initialRequest().toByteString()))
                    enclave.completeHandshake(receive())
                    val restore = SignalWire.encode {
                        writeByteArray(3, SignalWire.encode { writeByteArray(1, hash.accessKey()) })
                    }
                    val sealed = try { enclave.establishedSend(restore) } finally { restore.fill(0) }
                    check(ws.send(sealed.toByteString()))
                    val response = Fields(Fields(enclave.establishedRecv(receive())).blobs.getValue(2))
                    when (response.numbers[1]) {
                        1L -> return decrypt(hash.encryptionKey(), response.blobs.getValue(2))
                        2L -> continue // Only a confirmed missing record permits trying the previous enclave.
                        3L -> throw LinkFailure("Incorrect PIN. Remaining attempts: " + (response.numbers[3] ?: 0))
                        else -> throw LinkFailure("Signal rejected PIN recovery.")
                    }
                } finally { ws.cancel() }
            }
            throw LinkFailure("Signal has no recoverable PIN record. Registration remains locked.")
        } finally { normalized.fill(0) }
    }

    // Decrypt-only port of Signal-Android core/util-jvm/.../crypto/HmacSIV.java.
    // Use the platform constant-time tag check. Never expose an unauthenticated master key.
    internal fun decrypt(key: ByteArray, data: ByteArray): ByteArray {
        require(key.size == 32 && data.size == 48)
        val iv = data.copyOfRange(0, 16)
        fun hmac(k: ByteArray, m: ByteArray) = try {
            Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(k, "HmacSHA256")); doFinal(m) }
        } finally { k.fill(0) }
        val pad = hmac(key.derive("enc"), iv)
        val master = ByteArray(32) { (pad[it].toInt() xor data[16 + it].toInt()).toByte() }
        pad.fill(0)
        val tag = hmac(key.derive("auth"), master).copyOf(16)
        key.fill(0)
        if (!MessageDigest.isEqual(iv, tag)) {
            master.fill(0)
            throw LinkFailure("Signal could not authenticate the recovered PIN data.")
        }
        return master
    }
}
