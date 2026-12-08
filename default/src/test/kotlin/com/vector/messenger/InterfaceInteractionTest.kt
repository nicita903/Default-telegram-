package com.vector.messenger

import com.vector.messenger.feature.*
import com.vector.core.media.*
import org.junit.Assert.*
import org.junit.Test

class InterfaceInteractionTest {
    @Test fun fittedMediaAlwaysHasExactZeroPan() {
        listOf(1f,.5f,1.001f).forEach { z -> assertEquals(MediaPan(0f,0f),boundedMediaPan(1920f,1080f,400f,800f,z,150f,-300f)) }
    }
    @Test fun zoomedLandscapePanningCannotExposeBlankMargins() {
        val pan=boundedMediaPan(1920f,1080f,400f,800f,3f,900f,-900f)
        assertEquals(400f,pan.x,.01f);assertEquals(0f,pan.y,.01f)
    }
    @Test fun zoomedPortraitPanningIsBoundedInBothDirections() {
        val pan=boundedMediaPan(1000f,2000f,400f,800f,2f,-999f,999f)
        assertEquals(-200f,pan.x,.01f);assertEquals(400f,pan.y,.01f)
    }
    @Test fun pagingCannotWinAgainstPinchPanOrCancellation() {
        assertEquals(ViewerAction.Next,viewerRelease(-100f,0f,1f,false,false,1f))
        assertEquals(ViewerAction.Previous,viewerRelease(100f,0f,1f,false,false,1f))
        assertEquals(ViewerAction.None,viewerRelease(-100f,0f,2f,false,false,1f))
        assertEquals(ViewerAction.None,viewerRelease(-100f,0f,1f,true,false,1f))
        assertEquals(ViewerAction.None,viewerRelease(-100f,0f,1f,false,true,1f))
    }
    @Test fun reverseViewportExcludesCoveredComposerAndHeaderRows() {
        assertEquals(0,conversationVisiblePixels(-100,80,-120,680,60,100))
        assertEquals(60,conversationVisiblePixels(0,60,-120,680,60,100))
        assertEquals(0,conversationVisiblePixels(640,60,-120,680,60,100))
        assertEquals(20,conversationVisiblePixels(600,60,-120,680,60,100))
    }
    @Test fun historyPrefetchStopsForFailuresLoadingAndBeginning() {
        assertTrue(shouldPrefetchHistory(92,100,true,true,false,false))
        assertFalse(shouldPrefetchHistory(91,100,true,true,false,false))
        assertFalse(shouldPrefetchHistory(99,100,true,true,true,false))
        assertFalse(shouldPrefetchHistory(99,100,true,true,false,true))
        assertFalse(shouldPrefetchHistory(99,100,true,false,false,false))
        assertFalse(shouldPrefetchHistory(99,100,false,true,false,false))
    }
}
