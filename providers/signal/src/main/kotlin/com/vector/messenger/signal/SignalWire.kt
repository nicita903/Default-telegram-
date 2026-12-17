package com.vector.messenger.signal

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import org.signal.libsignal.protocol.ServiceId
import java.io.ByteArrayOutputStream

/** Field numbers from SignalService.proto. Do not retain unsupported payloads or log protobufs. */
internal class Fields(bytes: ByteArray, collect: Set<Int> = emptySet()) {
    val lists = mutableMapOf<Int, MutableList<ByteArray>>()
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
                1 -> numbers[field] = input.readFixed64()
                2 -> {
                    val value = input.readByteArray()
                    if (field in collect) lists.getOrPut(field) { mutableListOf() }.add(value)
                    blobs[field] = value
                }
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
    internal fun encode(write: CodedOutputStream.() -> Unit): ByteArray {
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

    fun syncRequest(type: Int) = content(2) {
        require(type == 1 || type == 3)
        writeByteArray(4, encode { writeUInt32(1, type) })
        writeByteArray(8, ByteArray(32).also(java.security.SecureRandom()::nextBytes))
    }

    fun sentCopy(peer: String, timestamp: Long, paddedContent: ByteArray) = content(2) {
        val destination = ServiceId.Aci.parseFromString(peer).toServiceIdBinary()
        val message = parse(paddedContent).blobs.getValue(1)
        require(Fields(message).directText(timestamp) != null)
        writeByteArray(1, encode {
            writeUInt64(2, timestamp)
            writeByteArray(3, message)
            writeByteArray(5, encode { writeBool(2, false); writeByteArray(6, destination) })
            writeByteArray(12, destination)
        })
    }

    fun readCopy(peer: String, timestamps: List<Long>) = content(2) {
        val source = ServiceId.Aci.parseFromString(peer).toServiceIdBinary()
        for (at in timestamps) writeByteArray(5, encode { writeUInt64(2, at); writeByteArray(4, source) })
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
