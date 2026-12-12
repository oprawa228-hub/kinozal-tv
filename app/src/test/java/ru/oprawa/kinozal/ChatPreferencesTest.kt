package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.ChatDisplayMode.*

class ChatPreferencesTest {
    private fun read(flags: Map<String,Boolean>) = ChatPreferences { key, fallback -> flags[key] ?: fallback }

    @Test fun missingFlagsUseSideAndExistingVisibilityIsRespectedWithoutWriting() {
        val flags = mutableMapOf<String,Boolean>()
        val chat = read(flags)
        assertEquals(SIDE,chat.mode)
        assertTrue(flags.isEmpty())
        flags["chatVisible"] = false
        assertEquals(HIDDEN,chat.mode)
        assertFalse(chat.overlay)
        flags["chatVisible"] = true
        assertEquals(SIDE,chat.mode)
        assertEquals(mapOf("chatVisible" to true),flags)
    }

    @Test fun hidingAndReopeningFromThePlayerKeepsTheLastPlacement() {
        val flags = mutableMapOf("chatLeft" to true)
        val chat = read(flags)
        for (mode in listOf(OVERLAY,SIDE)) {
            flags.putAll(mode.changes)
            assertEquals(mode,chat.mode)
            flags.putAll(HIDDEN.changes)
            assertEquals(HIDDEN,chat.mode)
            assertEquals(mode == OVERLAY,chat.overlay)
            flags["chatVisible"] = !chat.visible
            assertEquals(mode,chat.mode)
            assertEquals(true,flags["chatLeft"])
        }
    }

    @Test fun pickerPreviewsEachChoiceAndStyleExamplesUseTheSavedPlacement() {
        assertNull(Setting.CHAT.toggle)
        assertEquals(listOf("Сбоку","Поверх","Скрыт"),Setting.CHAT.options())
        for (overlay in listOf(true,false)) {
            for (mode in ChatDisplayMode.entries) {
                assertEquals(mode,chatPreviewMode(Setting.CHAT,mode.ordinal,overlay))
            }
            for (item in listOf(Setting.CHAT_SIDE,Setting.CHAT_WIDTH,Setting.CHAT_SIZE,Setting.CHAT_ICONS)) {
                assertEquals(if(overlay) OVERLAY else SIDE,chatPreviewMode(item,0,overlay))
            }
        }
    }

    @Test fun failedOverlaySaveRestoresExplicitHiddenAndRemovesTheNewKey() {
        val before = mapOf("chatVisible" to false)
        var rollback = emptyMap<String,Any?>()
        val saved = commitChecked(OVERLAY.changes,before,{
            assertEquals(mapOf("chatVisible" to true,"chatOverlay" to true),it)
            false
        },{ rollback = it })
        assertFalse(saved)
        assertEquals(mapOf("chatVisible" to false,"chatOverlay" to null),rollback)
    }
}
