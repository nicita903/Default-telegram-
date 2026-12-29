package com.vector.core.media

import com.vector.core.SendResult

/** Prepared private JPEG; TDLib receives a local file, never an Android content URI. */
enum class PhotoQuality { STANDARD, HD, FILE }
data class UploadPhoto(val path: String, val width: Int, val height: Int, val document: Boolean = false, val customEmoji: List<CustomEmoji> = emptyList(),
    val captionEntities: List<com.vector.core.model.CoreTextEntity> = emptyList(), val videoSeconds: Int = 0) {
    override fun toString() = "UploadPhoto([redacted])"
}
data class PhotoSendResult(val accepted: Int = 0, val result: SendResult = SendResult.Failed)

/** Preserve selection order and prefix-based retry accounting across document boundaries. */
internal fun attachmentBatches(input: List<UploadPhoto>, album: Boolean): List<List<UploadPhoto>> = buildList {
    var start = 0
    while (start < input.size) {
        var end = start + 1
        if (album && !input[start].document) {
            while (end < input.size && end - start < 10 && !input[end].document) end++
        }
        add(input.subList(start, end))
        start = end
    }
}
