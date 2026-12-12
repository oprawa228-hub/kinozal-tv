package ru.oprawa.kinozal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorOrderTest {
    private val source = listOf("Подписки", "Библиотека", "Shorts", "Проверка плеера")

    @Test fun changingFocusDoesNotChangeOrderAndStopsAtEdges() {
        val first = EditorOrder(source, 0)
        assertEquals(first, first.move(-1))
        assertEquals(EditorOrder(source, 3), first.move(20))
    }

    @Test fun movingAcrossRowsThenBackRestoresOrderAndFocus() {
        val initial = EditorOrder(source, 1)
        val moved = initial.lift().move(2).move(3).move(0)
        assertEquals("Библиотека", moved.items.first())
        assertEquals(initial, moved.cancel())
        assertEquals("Библиотека", source[1])
    }

    @Test fun dropCommitsAndLaterCancelUsesTheNewOrder() {
        val changed = EditorOrder(source, 0).lift().move(2).drop()
        assertNull(changed.origin)
        assertEquals(listOf("Библиотека", "Shorts", "Подписки", "Проверка плеера"), changed.items)
        assertEquals(changed, changed.lift().move(1).cancel())
    }

    @Test fun hiddenSectionKeepsItsOwnSlot() {
        val draft = EditorOrder(source, 3).lift().move(1).drop()
        val visible = draft.items.filterNot { it == "Библиотека" }
        assertEquals(listOf("Подписки", "Проверка плеера", "Shorts"), visible)
        assertEquals("Библиотека", draft.items[2])
    }
}
