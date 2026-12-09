package com.vector.messenger.feature.media

import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun copyDocumentBytes(input: InputStream, output: OutputStream, limit: Long = Long.MAX_VALUE,
    validate: () -> Unit = {}): Long {
    val context = currentCoroutineContext()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        context.ensureActive()
        validate()
        val count = input.read(buffer)
        if (count < 0) return total
        check(count.toLong() <= limit - total) { "Document exceeds the supported size" }
        output.write(buffer, 0, count)
        total += count
    }
}
