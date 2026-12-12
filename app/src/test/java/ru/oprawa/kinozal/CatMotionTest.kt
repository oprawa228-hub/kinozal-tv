package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class CatMotionTest {
    @Test fun loopClosesOnTheSamePose() {
        val first = CatMotion(0f)
        val last = CatMotion(1f)
        assertEquals(first.angle, last.angle, 0f)
        assertEquals(first.flyX, last.flyX, 0f)
        assertEquals(first.flyY, last.flyY, 0f)
        assertEquals(first.reach, last.reach, 0f)
        assertEquals(first.sleepyEyes, last.sleepyEyes, 0f)
    }

    @Test fun motionOffAndThumbnailsHaveReadableFaces() {
        val pose = CatMotion(previewPlayhead(3000))
        assertEquals(0f, pose.reach, 0f)
        assertEquals(1f, pose.brightEyes, 0f)
        assertTrue(pose.sleepyEyes > 0f)
        assertEquals(0f, pose.heart, 0f)
    }

    @Test fun pawTapsTwiceBeforeTheShortMovesOn() {
        val taps = (0..3500 step 10).map { CatMotion(previewPlayhead(it.toLong())) }
        assertEquals(2, taps.zipWithNext().count { (a,b) -> a.tap == 0f && b.tap > 0f })
        assertTrue(taps.all { it.tap == 0f || it.reach > .7f })
        assertEquals(0f, taps.last().reach, 0f)
    }

    @Test fun bothCatsAreRestingWhenTheHeartAppears() {
        val close = CatMotion(previewPlayhead(3250, 2f))
        assertEquals(1f, close.snuggle, 0f)
        assertEquals(1f, close.heart, 0f)
        assertEquals(0f, close.brightEyes, 0f)
        assertEquals(0f, close.sleepyEyes, 0f)
        for (ms in 0..10000 step 10) {
            val pose = CatMotion(previewPlayhead(ms.toLong()))
            assertTrue(pose.brightEyes in 0f..1f && pose.sleepyEyes in 0f..1f)
            assertFalse(pose.heart > 0f && pose.reach > 0f)
        }
    }
}
