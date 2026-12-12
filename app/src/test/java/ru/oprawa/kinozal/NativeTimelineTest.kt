package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class NativeTimelineTest {
    private fun chapters(vararg starts: Long) = starts.map { NativeChapter(it, "Глава") }

    @Test fun noChaptersOrOneChapterKeepTheOriginalTimeline() {
        val marks = listOf(Segment(1,8))
        val expected = listOf(TimelinePart(0,30,marks))
        assertEquals(expected,timelineParts(30,emptyList(),marks))
        assertEquals(expected,timelineParts(30,chapters(0),marks))
        assertTrue(timelineParts(0,chapters(0,30),marks).isEmpty())
    }

    @Test fun missingIntroDuplicatesAndOutOfRangeValuesCannotShiftTheDuration() {
        val parts = timelineParts(100,chapters(60,-5,20,20,100,150),emptyList())
        assertEquals(listOf(0L,20L,60L),parts.map { it.start })
        assertEquals(listOf(20L,60L,100L),parts.map { it.end })
        assertEquals(100L,parts.sumOf { it.end - it.start })
    }

    @Test fun exactBoundaryAndEndPointHaveOneCurrentChapter() {
        val parts = timelineParts(100,chapters(0,25,70),emptyList())
        for ((time,active) in listOf(0L to 0L,24L to 0L,25L to 25L,70L to 70L,100L to 70L)) {
            assertEquals(active,parts.single { it.active(time,100) }.start)
        }
    }

    @Test fun shortChapterAndSponsorCrossingBoundariesKeepPreciseTimes() {
        val parts = timelineParts(1000,chapters(0,200,201,700),listOf(Segment(180,420),Segment(700,810)))
        assertEquals(listOf(Segment(180,200),Segment(200,201),Segment(201,420),Segment(700,810)),
            parts.flatMap { it.marks })
        assertEquals(350L,parts.flatMap { it.marks }.sumOf { it.end - it.start })
    }
}
