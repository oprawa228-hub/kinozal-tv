package ru.oprawa.kinozal

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogMotionTest {
    @Test fun horizontalHoldNeverCatchesUpOrLeaksAcrossPresses() {
        val hold = ShelfHold()
        hold.begin(Remote.RIGHT,500)
        assertFalse(hold.step(Remote.RIGHT,500,810))
        assertTrue(hold.step(Remote.RIGHT,500,910))
        assertFalse(hold.step(Remote.RIGHT,500,950))
        assertTrue(hold.step(Remote.RIGHT,500,2300))
        assertFalse(hold.step(Remote.RIGHT,500,2301))
        assertFalse(hold.step(Remote.LEFT,500,2800))
        assertFalse(hold.step(Remote.RIGHT,1200,2800))
        hold.cancel()
        assertFalse(hold.step(Remote.RIGHT,500,3200))
    }
    @Test fun listAndMenuShareOneEdge() {
        assertEquals(67.dp, CatalogRailWidth)
        assertEquals(265.dp, CatalogPaneWidth)
        assertEquals(0f, railExpansion(CatalogRailWidth), 0f)
        assertEquals(.5f, railExpansion(166.dp), .0001f)
        assertEquals(1f, railExpansion(CatalogPaneWidth), 0f)
    }

    @Test fun previewOpensAndClosesWithoutJumpsAtTheLoopBoundary() {
        assertEquals(0f, sampleRailExpansion(450), 0f)
        assertEquals(1f, sampleRailExpansion(450L + RailDurationMs), 0f)
        assertEquals(1f, sampleRailExpansion(3150), 0f)
        assertEquals(0f, sampleRailExpansion(3150L + RailDurationMs), 0f)
        assertEquals(sampleRailExpansion(3999), sampleRailExpansion(4000), 0f)
        for (ms in 1L..RailDurationMs.toLong()) {
            val opening = sampleRailExpansion(450 + ms)
            assertTrue(opening >= sampleRailExpansion(449 + ms))
            assertEquals(1f - opening, sampleRailExpansion(3150 + ms), .0001f)
        }
    }

    @Test fun labelsFollowTheVisibleWidthEvenWhenDirectionChanges() {
        val edges = listOf(67.dp, 80.dp, 160.dp, 245.dp, 160.dp, 80.dp, 67.dp)
        val alpha = edges.map { railLabelAlpha(railExpansion(it)) }
        assertEquals(0f, alpha[1], 0f)
        assertTrue(alpha[2] > 0f && alpha[2] < 1f)
        assertEquals(1f, alpha[3], 0f)
        assertEquals(alpha, alpha.reversed())
    }
}
