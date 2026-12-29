package com.vector.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentBatchesTest {
    @Test fun orderedMixedAlbumsRespectFileBoundaries() {
        for (count in 0..100) for (interval in 0..12) for (album in listOf(false, true)) {
            val input = List(count) { index ->
                val file = interval > 0 && index % interval == 0
                UploadPhoto("item$index", 1280, 720, document = file,
                    videoSeconds = if (!file && index % 2 == 0) 4 else 0)
            }
            val batches = attachmentBatches(input, album)
            assertEquals(input, batches.flatten())
            assertTrue(batches.all { batch ->
                batch.size in 1..10 && (batch.size == 1 || album && batch.none { it.document })
            })
            assertTrue(batches.zipWithNext().none { (a, b) ->
                album && a.size < 10 && !a.last().document && !b.first().document
            })
        }
    }
}
