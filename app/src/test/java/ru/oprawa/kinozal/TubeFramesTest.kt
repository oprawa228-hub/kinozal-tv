package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.stream.Frameset

class TubeFramesTest {
    private val video = "h0aG5Ki6tbg"
    private val host = "https://i.ytimg.com"
    private val base = "$host/sb/$video/storyboard3_L2/"
    private fun frames(width: Int = 160, height: Int = 90, count: Int = 113, step: Int = 10000,
                       columns: Int = 5, rows: Int = 5, pages: Int = 5, root: String = base) =
        Frameset(List(pages) { "$root$it.jpg" },width,height,count,step,columns,rows)
    private fun grid() = requireNotNull(tubeFrameGrid(listOf(frames()),video))

    @Test fun picksTvResolutionOnlyWhenSheetAndPageCountFit() {
        val small = frames(80,45,columns = 10,rows = 10,pages = 2)
        val large = frames(320,180)
        assertEquals(320, tubeFrameGrid(listOf(large,small,frames()),video)?.width)
        assertEquals(listOf(320,160),tubeFrameLevels(listOf(small,large,large,frames()),video).map { it.width })
        assertEquals(160, tubeFrameGrid(listOf(small,frames()),video)?.width)
        assertEquals(80, tubeFrameGrid(listOf(small),video)?.width)
        assertNull(tubeFrameGrid(emptyList(),video))
        assertNull(tubeFrameGrid(listOf(frames(pages = 4)),video))
        assertNull(tubeFrameGrid(listOf(frames(step = 0)),video))
        assertNull(tubeFrameGrid(listOf(frames(columns = 0)),video))
        assertNull(tubeFrameGrid(listOf(frames(count = 0)),video))
    }

    @Test fun highDetailSheetsRespectMemoryAndStillUseTheCorrectTile() {
        val full = frames(320,180)
        val grid = requireNotNull(tubeFrameGrid(listOf(full,frames()),video))
        assertTrue(grid.accepts(0,1600,900))
        assertTrue(grid.accepts(4,1600,540))
        assertEquals(TubeCell(0,1280,720), grid.cell(249999))
        assertEquals(TubeCell(1,0,0), grid.cell(250000))
        val oversized = frames(320,180,columns=6,rows=5)
        assertEquals(160, tubeFrameGrid(listOf(oversized,frames()),video)?.width)
        assertNull(tubeFrameGrid(listOf(frames(480,270)),video))
        assertNull(tubeFrameGrid(listOf(frames(320,180,pages=4)),video))
        assertEquals(384, tubeFrameGrid(listOf(full,frames(384,216,columns=4,rows=4,pages=8)),video)?.width)
    }

    @Test fun permitsOnlyOriginalVideoOnSecureThumbnailHost() {
        assertTrue(storyboardUrl(base + "M0.jpg?x=a%2Bb",video))
        val bad = listOf(base.replace("https:", "http:"), base.replace(video, "0e3GPea1Tyg"),
            base.replace("ytimg.com", "ytimg.com.example.org"), base.replace("i.ytimg", "user@i.ytimg"),
            base.replace(".com/", ".com:80/"), "$host/vi/$video/", base + "../", base + "%2e%2e/")
        for (root in bad) {
            assertFalse(root, storyboardUrl(root + "M0.jpg",video))
            assertNull(tubeFrameGrid(listOf(frames(root = root)),video))
        }
        assertNull(grid().url(-1))
        assertNull(grid().url(5))
    }

    @Test fun seekUsesPreviousSampleAndClampsAtRealLastTile() {
        val grid = grid()
        assertEquals(TubeCell(0,0,0),grid.cell(-1))
        assertEquals(TubeCell(0,0,0),grid.cell(9999))
        assertEquals(TubeCell(0,160,0),grid.cell(10000))
        assertEquals(TubeCell(0,640,360),grid.cell(249999))
        assertEquals(TubeCell(1,0,0),grid.cell(250000))
        assertEquals(TubeCell(4,320,180),grid.cell(Long.MAX_VALUE))
    }

    @Test fun chapterNeverShowsPreviousOrFollowingChapter() {
        val grid = grid()
        assertEquals(TubeCell(0,160,0),grid.cell(10000,10001))
        assertEquals(TubeCell(1,0,0),grid.cell(249999,259000))
        assertNull(grid.cell(235000,240000))
        assertNull(grid.cell(1120001,Long.MAX_VALUE))
        assertNull(grid.cell(0,0))
    }

    @Test fun lastSheetMayOmitUnusedRowsButNeverRequestedCells() {
        val grid = grid()
        assertTrue(grid.accepts(0,800,450))
        assertTrue(grid.accepts(4,800,270))
        assertTrue(grid.accepts(4,800,450))
        assertFalse(grid.accepts(0,800,270))
        assertFalse(grid.accepts(4,800,180))
        assertFalse(grid.accepts(4,800,269))
        assertFalse(grid.accepts(4,1600,450))
        assertFalse(grid.accepts(5,800,450))
        assertFalse(grid.accepts(-1,800,450))
    }

    @Test fun fetchesUniqueVisiblePagesAndPrioritizesFocus() {
        val chapters = listOf(0L,30000,250000,500000,750000,1000000).map { NativeChapter(it,"") }
        val grid = grid()
        assertEquals(listOf(0,1,2),grid.chapterPages(chapters,0,1118000))
        assertEquals(listOf(2,1,3,4),grid.chapterPages(chapters,3,1118000))
        assertEquals(listOf(4,1,2,3),grid.chapterPages(chapters,5,1118000))
        assertTrue(grid.chapterPages(emptyList(),0,1118000).isEmpty())
    }

    @Test fun windowAnchorsBothEndsAndKeepsShortListsCompact() {
        assertEquals(0..3,visibleChapters(0,10))
        assertEquals(4..7,visibleChapters(5,10))
        assertEquals(6..9,visibleChapters(9,10))
        assertEquals(0..1,visibleChapters(1,2))
        assertTrue(visibleChapters(0,0).isEmpty())
    }
}
