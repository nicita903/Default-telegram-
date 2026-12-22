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
    fun destination(binary: Int, string: Int): String? {
        if (!isPni(binary, string)) return aci(binary, string)
        val id = text(string)?.takeIf { it.isNotEmpty() }?.let { ServiceId.Pni.parseFromString(it) }
        val parsed = blobs[binary]?.let { ServiceId.Pni.parseFromFixedWidthBinary(it) }
        require(parsed == null || id == null || parsed == id)
        return (parsed ?: id)?.toServiceIdString()
    }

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

    fun privateStory(text: String, file: SignalFile?, profileKey: ByteArray, replies: Boolean) = content(9) {
        require(profileKey.size == 32)
        writeByteArray(1, profileKey)
        if (file != null) {
            require(!file.local && (file.photo || file.video))
            writeByteArray(3, file.pointer)
        } else {
            require(text.isNotBlank())
            writeByteArray(4, encode {
                writeString(1, text)
                writeUInt32(2, 1)
                writeUInt32(3, 0xFFFFFFFF.toInt())
                writeUInt32(7, 0xFF30354D.toInt())
            })
        }
        writeBool(5, replies)
    }

    fun privateStoryReaction(at: Long, story: SignalRow, emoji: String) = content(1) {
        val author = ServiceId.Aci.parseFromString(story.peer).toServiceIdBinary()
        writeUInt64(7, at)
        writeByteArray(21, encode {
            writeString(1, story.peer)
            writeUInt64(2, story.timestamp)
            writeByteArray(3, author)
        })
        writeByteArray(16, encode {
            writeString(1, emoji)
            writeString(4, story.peer)
            writeUInt64(5, story.timestamp)
            writeByteArray(6, author)
        })
    }

    fun syncRequest(type: Int) = content(2) {
        require(type == 1 || type == 3)
        writeByteArray(4, encode { writeUInt32(1, type) })
        writeByteArray(8, ByteArray(32).also(java.security.SecureRandom()::nextBytes))
    }

    fun sentCopy(peer: String, timestamp: Long, paddedContent: ByteArray, started: Long = timestamp) = content(2) {
        val destination = ServiceId.parseFromString(peer).toServiceIdBinary()
        val fields = parse(paddedContent).blobs
        val edit = fields[11]
        val message = edit ?: fields.getValue(1)
        val data = Fields(if (edit != null) Fields(edit).blobs.getValue(2) else message)
        require(data.numbers[7] == timestamp)
        writeByteArray(1, encode {
            writeUInt64(2, timestamp)
            writeByteArray(if (edit != null) 10 else 3, if (data.numbers[14] == 1L) encode {
                writeUInt64(7, timestamp)
                writeBool(14, true)
                writeUInt32(12, 3)
            } else message)
            if ((data.numbers[5] ?: 0) > 0) writeUInt64(4, started)
            writeByteArray(5, encode { writeBool(2, false); writeByteArray(6, destination) })
            writeByteArray(12, destination)
        })
    }

    fun opened(peer: String, timestamp: Long) = content(2) {
        writeByteArray(11, encode {
            writeUInt64(2, timestamp)
            writeByteArray(4, ServiceId.Aci.parseFromString(peer).toServiceIdBinary())
        })
    }

    fun readCopy(peer: String, timestamps: List<Long>) = content(2) {
        val source = ServiceId.Aci.parseFromString(peer).toServiceIdBinary()
        for (at in timestamps) writeByteArray(5, encode { writeUInt64(2, at); writeByteArray(4, source) })
    }

    fun message(timestamp: Long, text: String, reply: SignalRow?, self: String,
                seconds: Int = 0, version: Int = 0, files: List<SignalFile> = emptyList(),
                once: Boolean = false, story: SignalRow? = null) = content(1) {
        for (file in files) {
            require(!file.local)
            writeByteArray(2, file.pointer)
        }
        if (once) {
            require(files.size == 1 && text.isEmpty() && reply == null)
            writeBool(14, true)
            writeUInt32(12, if (files.single().video) 3 else 2)
        }
        writeUInt32(5, seconds)
        if (version > 0) writeUInt32(23, version)
        writeString(1, text)
        writeUInt64(7, timestamp)
        if (story != null) writeByteArray(21, encode {
            writeString(1, story.peer)
            writeUInt64(2, story.timestamp)
            writeByteArray(3, ServiceId.Aci.parseFromString(story.peer).toServiceIdBinary())
        })
        if (reply != null) writeByteArray(8, encode {
            val author = if (reply.outgoing) self else reply.peer
            writeUInt64(1, reply.revision)
            if (reply.seconds == 0) writeString(3, reply.body)
            writeString(5, author)
            writeByteArray(8, ServiceId.Aci.parseFromString(author).toServiceIdBinary())
        })
    }

    fun timer(at: Long, seconds: Int, version: Int) = content(1) {
        writeUInt64(7, at)
        writeUInt32(4, 2)
        writeUInt32(5, seconds)
        writeUInt32(23, version)
    }

    fun edit(at: Long, row: SignalRow, text: String) = content(11) {
        writeUInt64(1, row.revision)
        writeByteArray(2, encode {
            writeUInt64(7, at)
            writeString(1, text)
            writeUInt32(5, row.seconds)
        })
    }

    fun delete(at: Long, row: SignalRow) = content(1) {
        writeUInt64(7, at)
        writeByteArray(17, encode { writeUInt64(1, row.revision) })
    }

    fun reaction(at: Long, row: SignalRow, self: String, emoji: String) = content(1) {
        writeUInt64(7, at)
        writeUInt32(12, 4)
        writeByteArray(16, encode {
            val author = if (row.outgoing) self else row.peer
            writeString(1, emoji)
            writeBool(2, emoji == row.mine)
            writeString(4, author)
            writeUInt64(5, row.revision)
            writeByteArray(6, ServiceId.Aci.parseFromString(author).toServiceIdBinary())
        })
    }

    fun receipt(read: Boolean, times: List<Long>, viewed: Boolean = false) = content(5) {
        writeUInt32(1, if (viewed) 2 else if (read) 1 else 0)
        times.forEach { writeUInt64(2, it) }
    }

    fun typing(now: Long, active: Boolean) = content(6) {
        writeUInt64(1, now)
        writeUInt32(2, if (active) 0 else 1)
    }
}
