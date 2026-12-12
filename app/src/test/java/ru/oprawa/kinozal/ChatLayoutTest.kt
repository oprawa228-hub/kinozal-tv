package ru.oprawa.kinozal

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class ChatLayoutTest {
    private fun place(left: Boolean, direction: LayoutDirection, vararg widths: Int): List<Int> {
        val positions = IntArray(widths.size)
        with(chatDockOrder(left)) {
            with(Density(2f,1.15f)) { arrange(widths.sum(),widths,direction,positions) }
        }
        return positions.toList()
    }

    @Test fun physicalSideSurvivesFontScaleAndLocaleWithoutOverlappingPlayer() {
        val widths = (0..2).map { (960 * chatPaneFraction(it)).roundToInt() }
        assertEquals(listOf(298,355,413),widths)
        for (locale in LayoutDirection.entries) {
            for (chat in widths) {
                val player = 960 - chat
                assertEquals(listOf(0,player),place(false,locale,player,chat))
                assertEquals(listOf(chat,0),place(true,locale,player,chat))
            }
            assertEquals(listOf(0),place(true,locale,960))
            assertEquals(listOf(0),place(false,locale,960))
        }
    }

    @Test fun widthAndTextHaveIndependentDefaults() {
        assertEquals(.37f,chatPaneFraction(1),0f)
        assertEquals(.37f,chatPaneFraction(-1),0f)
        assertEquals(listOf(14,16,19),(0..2).map(::chatTextSize))
        assertEquals(16,chatTextSize(999))
    }

    @Test fun directionTowardVideoClosesPanelWithoutChangingOkBackOrHold() {
        assertEquals(Remote.LEFT,chatDirection(Remote.RIGHT,true))
        assertEquals(Remote.RIGHT,chatDirection(Remote.LEFT,true))
        for (key in Remote.entries) {
            assertEquals(key,chatDirection(key,false))
            assertEquals(key,chatDirection(chatDirection(key,true),true))
            if (key != Remote.LEFT && key != Remote.RIGHT) assertEquals(key,chatDirection(key,true))
        }
    }

    @Test fun sampleStartsWithACompleteMessageAndLoopsWithoutJumping() {
        val start = chatFrame(0f,true)
        assertEquals(ChatFrame(0,1f),start)
        assertEquals(start,chatFrame(1f,true))
        assertEquals(ChatFrame(1,0f),chatFrame(.0625f,true))
        assertEquals(ChatFrame(1,.5f),chatFrame(.078125f,true))
        assertEquals(ChatFrame(1,1f),chatFrame(.125f,true))
        for (tick in 0..100) assertEquals(start,chatFrame(tick / 100f,false))
    }
}
