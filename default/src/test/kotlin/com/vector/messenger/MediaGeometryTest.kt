package com.vector.messenger

import com.vector.messenger.feature.fitConversationMedia
import org.junit.Assert.*
import org.junit.Test

class MediaGeometryTest {
    @Test fun photosAndVideosKeepOriginalPortraitLandscapeAndSquareRatios() {
        for ((w, h) in listOf(1080 to 1920, 1920 to 1080, 1200 to 1200, 4000 to 1000, 1000 to 4000)) {
            for (viewport in listOf(240f to 300f, 360f to 400f, 160f to 180f)) {
                val size = fitConversationMedia(w, h, viewport.first, viewport.second)
                assertTrue(size.width <= viewport.first + .01f)
                assertTrue(size.height <= viewport.second + .01f)
                assertEquals(w.toFloat() / h, size.width / size.height, .001f)
            }
        }
    }
    @Test fun extremeRatiosCannotConsumeAnUnboundedViewport() {
        for ((w, h) in listOf(1 to 100000, 100000 to 1)) {
            val size = fitConversationMedia(w, h, 360f, 400f)
            assertTrue(size.width in 1f..360f)
            assertTrue(size.height in 1f..400f)
            assertTrue(size.width.isFinite() && size.height.isFinite())
        }
    }
    @Test fun missingMetadataHasStableDimensionsIndependentOfThumbnailDecode() {
        assertEquals(fitConversationMedia(0, 0, 300f, 400f), fitConversationMedia(-1, 200, 300f, 400f))
        assertEquals(fitConversationMedia(0, 0, 300f, 400f), fitConversationMedia(200, 0, 300f, 400f))
    }
    @Test fun tinyOrInvalidAvailableSpaceStillProducesFiniteLayoutConstraints() {
        val size = fitConversationMedia(1080, 1920, 0f, -2f)
        assertTrue(size.width >= 1 && size.height >= 1)
        assertTrue(size.width.isFinite() && size.height.isFinite())
    }
}
