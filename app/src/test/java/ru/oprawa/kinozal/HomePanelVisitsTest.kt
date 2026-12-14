package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class HomePanelVisitsTest {
    @Test fun noHiddenBranchUntilItWasActuallyVisited() {
        for (wall in listOf(false, true)) {
            val visits = HomePanelVisits()
            assertEquals(!wall, visits.includeHero(wall,true))
            assertEquals(wall, visits.includeWall(wall,true))
            visits.committed(wall,true)
            assertTrue(visits.includeHero(!wall,true))
            assertTrue(visits.includeWall(!wall,true))
        }
    }

    @Test fun repeatedBoundaryCrossingsRetainBothThenReleaseDistantPage() {
        val visits = HomePanelVisits()
        visits.committed(false,true)
        repeat(14) { step ->
            val wall = step % 2 == 0
            assertTrue(visits.includeHero(wall,true))
            assertTrue(visits.includeWall(wall,true))
            visits.committed(wall,true)
        }
        assertFalse(visits.includeHero(true,false))
        visits.committed(true,false)
        assertFalse(visits.includeHero(true,true))
        assertTrue(visits.includeWall(true,true))
        visits.committed(false,false)
        assertFalse(visits.includeWall(false,true))
    }
}
