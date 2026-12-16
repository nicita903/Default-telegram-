package com.vector.messenger.signal

import kotlinx.coroutines.*
import org.signal.libsignal.net.*
import org.signal.libsignal.net.ChatConnectionListener.ServerMessageAck
import org.signal.libsignal.provisioning.RecvProvisionCiphertextState
import java.net.URLEncoder
import java.util.Base64

internal interface ProvisionSocket {
    suspend fun receive(show: (String) -> Unit): ByteArray
}

/** One native socket and one ephemeral key per attempt. SignalLink opts into history separately. */
internal class NativeProvisionSocket : ProvisionSocket {
    override suspend fun receive(show: (String) -> Unit): ByteArray {
        val state = RecvProvisionCiphertextState.generate()
        val address = CompletableDeferred<String>()
        val envelope = CompletableDeferred<ByteArray>()
        fun fail() {
            address.completeExceptionally(LinkFailure.Network)
            envelope.completeExceptionally(LinkFailure.Network)
        }
        val listener = object : ProvisioningConnectionListener {
            override fun onReceivedAddress(connection: ProvisioningConnection, value: String, ack: ServerMessageAck) {
                try {
                    require(value.length in 1..1024)
                    ack.send()
                    if (!address.complete(value)) fail()
                } catch (_: Exception) { fail() }
            }
            override fun onReceivedEnvelope(connection: ProvisioningConnection, bytes: ByteArray, ack: ServerMessageAck) {
                try {
                    require(address.isCompleted && bytes.size in 1..65536)
                    ack.send()
                    envelope.complete(bytes)
                } catch (_: Exception) { fail() }
            }
            override fun onConnectionInterrupted(connection: ProvisioningConnection, cause: ChatServiceException?) = fail()
        }
        val network = Network(Network.Environment.PRODUCTION, AGENT, emptyMap(), Network.BuildVariant.PRODUCTION)
        val socket = suspendCancellableCoroutine<ProvisioningConnection> { continuation ->
            val future = network.connectProvisioning(listener)
            continuation.invokeOnCancellation { future.cancel(true) }
            future.whenComplete { value, error ->
                if (error != null) continuation.resumeWith(Result.failure(LinkFailure.Network))
                else continuation.resume(value) { _, unused, _ -> unused.disconnect() }
            }
        }
        try {
            socket.start()
            val id = withTimeoutOrNull(10_000) { address.await() } ?: throw LinkFailure.Network
            show(linkUri(id, state.publicKey.serialize()))
            return state.decryptEnvelope(envelope.await())
        } finally {
            socket.disconnect()
        }
    }
}

internal const val AGENT = "DEFAULT-Android/0.1.0"
internal fun linkUri(address: String, key: ByteArray): String {
    fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    val publicKey = Base64.getEncoder().withoutPadding().encodeToString(key)
    return "sgnl://linkdevice?uuid=${encode(address)}&pub_key=${encode(publicKey)}&capabilities=nopni,nopni2"
}
