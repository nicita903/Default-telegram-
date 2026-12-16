package com.vector.messenger.signal

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import org.signal.libsignal.protocol.ServiceId
import java.io.ByteArrayOutputStream

/** Field numbers from SignalService.proto. Do not retain unsupported payloads or log protobufs. */
internal class Fields(bytes: ByteArray) {
    val numbers = mutableMapOf<Int, Long>()
    val blobs = mutableMapOf<Int, ByteArray>()
    val repeated = mutableListOf<Long>()
    init {
        require(bytes.size <= 1024 * 1024)
        val input = CodedInputStream.newInstance(bytes)
        while (!input.isAtEnd) {
            val tag = input.readTag()
            val field = tag ushr 3
            when (tag and 7) {
                0 -> {
                    val value = input.readUInt64()
                    numbers[field] = value
                    if (field == 2) repeated.add(value)
                }
                2 -> blobs[field] = input.readByteArray()
                else -> require(input.skipField(tag))
            }
        }
    }
    fun text(field: Int) = blobs[field]?.decodeToString(throwOnInvalidSequence = true)
    fun isPni(binary: Int, string: Int) =
        blobs[binary]?.let { it.size == 17 && it[0] == 1.toByte() } == true || text(string)?.startsWith("PNI:") == true
    fun aci(binary: Int, string: Int): String? {
        val bytes = blobs[binary]?.takeIf { it.isNotEmpty() }
        val id = text(string)?.takeIf { it.isNotEmpty() }?.let { ServiceId.Aci.parseFromString(it) }
        val parsed = bytes?.let {
            if (it.size == 17) ServiceId.Aci.parseFromFixedWidthBinary(it) else ServiceId.Aci.parseFromBinary(it)
        }
        require(parsed == null || id == null || parsed == id)
        return (parsed ?: id)?.toServiceIdString()
    }
}

internal object SignalWire {
    private fun encode(write: CodedOutputStream.() -> Unit): ByteArray {
        val output = ByteArrayOutputStream()
        CodedOutputStream.newInstance(output).apply { write(); flush() }
        return output.toByteArray()
    }

    private fun content(field: Int, write: CodedOutputStream.() -> Unit): ByteArray {
        val body = encode { writeByteArray(field, encode(write)) }
        return body.copyOf(((body.size + 81) / 80) * 80 - 1).also { it[body.size] = 0x80.toByte() }
    }

    fun parse(bytes: ByteArray): Fields {
        val end = bytes.indexOfLast { it != 0.toByte() }
        require(end >= 0 && bytes[end] == 0x80.toByte())
        return Fields(bytes.copyOf(end))
    }

    fun message(timestamp: Long, text: String, reply: SignalRow?, self: String) = content(1) {
        writeString(1, text)
        writeUInt64(7, timestamp)
        if (reply != null) writeByteArray(8, encode {
            val author = if (reply.outgoing) self else reply.peer
            writeUInt64(1, reply.timestamp)
            writeString(3, reply.body)
            writeString(5, author)
            writeByteArray(8, ServiceId.Aci.parseFromString(author).toServiceIdBinary())
        })
    }

    fun receipt(read: Boolean, times: List<Long>) = content(5) {
        writeUInt32(1, if (read) 1 else 0)
        times.forEach { writeUInt64(2, it) }
    }

    fun typing(now: Long, active: Boolean) = content(6) {
        writeUInt64(1, now)
        writeUInt32(2, if (active) 0 else 1)
    }
}
