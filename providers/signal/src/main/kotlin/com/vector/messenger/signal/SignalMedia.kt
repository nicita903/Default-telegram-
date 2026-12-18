package com.vector.messenger.signal

import java.io.*
import java.security.SecureRandom
import org.json.JSONArray
import org.json.JSONObject

internal const val MAX_MEDIA = 100L * 1024 * 1024
internal const val MAX_CIPHER = MAX_MEDIA * 11 / 10
internal const val MAX_ITEMS = 10

class SignalSource(val name: String, val mime: String, val size: Long, val open: () -> InputStream)

internal fun safeName(value: String) = value.filterNot { it.isISOControl() || it in "/\\:" ||
    Character.getType(it) == Character.FORMAT.toInt() }.trim().take(128).ifBlank { "Attachment" }

/** No local path, remote address or key in UI state or diagnostic strings. */
class SignalFile internal constructor(internal val pointer: ByteArray, internal val local: Boolean = false) {
    private val fields = Fields(pointer)
    val size = fields.numbers.getValue(4)
    val mime = fields.text(2)?.lowercase()?.takeIf { it.matches(Regex("[a-z0-9.+-]+/[a-z0-9.+-]{1,80}")) }
        ?: "application/octet-stream"
    val name = safeName(fields.text(7) ?: mime.substringAfter('/'))
    val photo = mime in setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/heic", "image/heif")
    val video = mime in setOf("video/mp4", "video/webm", "video/3gpp", "video/quicktime", "video/x-matroska")
    internal val digest = fields.blobs.getValue(6)
    internal val key = fields.blobs.getValue(3)
    internal val cdn = fields.numbers[14] ?: 0L
    internal val remote = fields.text(15) ?: fields.numbers[1]?.toULong()?.toString()
    val id = token(digest)
    init {
        require(size in 1..MAX_MEDIA && key.size == 64 && digest.size == 32)
        require(local || (cdn in listOf(0L, 2L, 3L) && remote?.matches(Regex("[a-zA-Z0-9_-]{1,256}")) == true))
        require((fields.numbers[8] ?: 0L) and 1L == 0L)
    }

    internal fun verified(file: File) = AttachmentCipherInputStream.open(file, key, digest, size)
    internal fun uploaded(number: Int, address: String) = SignalFile(pointer + SignalWire.encode {
        writeUInt32(14, number)
        writeString(15, address)
        writeUInt64(13, System.currentTimeMillis())
    })

    internal companion object {
        fun stage(source: SignalSource, temp: File, progress: (Long) -> Unit): SignalFile {
            require(source.size in 1..MAX_MEDIA)
            val key = ByteArray(64).also(SecureRandom()::nextBytes)
            val cipher = AttachmentCipherOutputStream(key, null, temp.outputStream().buffered())
            cipher.use { output ->
                source.open().use { input ->
                    val padded = PaddingInputStream(input, source.size)
                    val expected = PaddingInputStream.getPaddedSize(source.size)
                    val buffer = ByteArray(65536)
                    var total = 0L
                    try {
                        while (true) {
                            val count = padded.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= expected)
                            output.write(buffer, 0, count)
                            progress(total.coerceAtMost(source.size))
                        }
                        require(total == expected)
                    } finally { buffer.fill(0) }
                }
            }
            return SignalFile(SignalWire.encode {
                writeString(2, source.mime.take(128))
                writeByteArray(3, key)
                writeUInt32(4, source.size.toInt())
                writeByteArray(6, cipher.transmittedDigest)
                writeString(7, safeName(source.name))
                if (source.mime == "image/gif") writeUInt32(8, 8)
            }, true)
        }
    }
}

internal fun JSONObject.files() = optJSONArray("files")?.let { array ->
    List(array.length()) {
        val item = array.getJSONObject(it)
        SignalFile(item.getString("pointer").unbase(), item.optBoolean("local"))
    }
}.orEmpty()

internal fun JSONObject.files(files: List<SignalFile>): JSONObject = put("files", JSONArray().apply {
    files.forEach { put(JSONObject().put("pointer", it.pointer.base64()).put("local", it.local)) }
})

internal fun SignalJournal.mediaFile(row: SignalRow, file: SignalFile): File =
    File(checkNotNull(mediaRoot), token(row.key + "/" + file.id))

internal fun SignalJournal.dropMedia(row: SignalRow) {
    this["media/" + index(row.timestamp) + "/" + token(row.key)] = null
    if (mediaRoot != null) row.files.forEach {
        val file = mediaFile(row, it)
        file.delete()
        File(file.path + ".part").delete()
    }
}

internal fun SignalJournal.consume(row: SignalRow) {
    dropMedia(row)
    row.data.remove("files")
    row.data.put("opened", true)
    put(row.key, row.data)
}
