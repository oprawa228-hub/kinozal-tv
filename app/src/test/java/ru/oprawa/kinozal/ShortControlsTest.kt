package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.NativeAction.*

class ShortControlsTest {
    @Test fun rightCardLeavesPortraitIntactAtCommonTvSizes() {
        for ((width,height) in listOf(640 to 360, 800 to 450, 960 to 540, 1280 to 720, 1920 to 1080)) {
            val layout = shortControlLayout(width,height)
            assertTrue(layout.gutter * 2 + layout.frame <= width)
            assertTrue(layout.card <= layout.gutter)
            assertTrue(layout.diameter in 38..44)
            val row = layout.capacity * layout.diameter + (layout.capacity - 1) * 7
            assertTrue(row + 36 <= layout.card)
        }
        assertEquals(5,shortControlLayout(960,540).capacity)
        assertEquals(3,shortControlLayout(640,360).capacity)
    }

    @Test fun focusAndButtonSizeSurviveMoreAvailableActions() {
        val buttons = PlayerButtons.read()
        val basic = listOf(PLAY,COMMENTS,SPEED)
        for (layout in listOf(shortControlLayout(640,360),shortControlLayout(960,540))) {
            val available = basic + listOf(CHANNEL,DETAILS,LIKE,QUALITY,CAPTIONS,AUDIO)
            for (strip in listOf(buttons.layout(basic), buttons.layout(available))) {
                for (focus in strip.actions.indices) {
                    val range = visibleTrackRange(strip.actions.size,focus,layout.capacity)
                    assertTrue(focus in range)
                    assertEquals(minOf(layout.capacity,strip.actions.size),range.count())
                }
            }
            val actions = buttons.layout(available).actions
            val index = actions.indexOf(PLAY)
            val visible = visibleTrackRange(actions.size,index,layout.capacity)
            assertEquals(PLAY,actions[visible.first + layout.capacity/2])
            assertTrue(LIKE in actions)
            assertFalse(NIGHT in actions)
            assertFalse(AUDIO in actions)
            assertTrue(AUDIO in buttons.toggle(AUDIO).layout(available).actions)
        }
    }
}
