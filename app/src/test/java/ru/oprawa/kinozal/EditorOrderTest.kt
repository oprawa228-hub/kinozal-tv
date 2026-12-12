package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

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

    @Test fun failedOrderWriteRestoresBothListAndFocusAndAllowsRetry() = runBlocking {
        val original = EditorOrder(source,1)
        var editor = original.lift().move(3)
        val proposed = editor.drop()
        var writes = 0
        assertFalse(commitEditorChange(editor.cancel(),proposed,{
            writes++
            assertEquals(proposed,it)
            false
        }) { editor = it })
        assertEquals(original,editor)
        assertTrue(commitEditorChange(editor,proposed,{ writes++; true }) { editor = it })
        assertEquals(proposed,editor)
        assertEquals(2,writes)
    }

    @Test fun pinRemovalAndUndoAreVisibleOnlyAfterCommit() = runBlocking {
        val previous = setOf("first")
        val hidden = previous + "second"
        var current = previous
        assertFalse(commitEditorChange(current,hidden,{ throw IOException() }) { current = it })
        assertEquals(previous,current)
        assertTrue(commitEditorChange(current,hidden,{
            assertEquals(previous,current)
            true
        }) { current = it })
        assertEquals(hidden,current)
        assertFalse(commitEditorChange(current,previous,{ false }) { current = it })
        assertEquals(hidden,current)
    }

    @Test fun cancellationDoesNotReportAnErrorToAClosedEditor() = runBlocking {
        var rendered = false
        val result = runCatching {
            commitEditorChange(true,false,{ throw CancellationException() }) { rendered = true }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertFalse(rendered)
    }
}
