package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.ChatDisplayMode.*

class LiveOverlayTest {
    private class Fixture(initial: ChatDisplayMode = OVERLAY, left: Boolean = false) {
        private val flags = initial.changes.toMutableMap()
        val preferences = ChatPreferences { key, fallback -> flags[key] ?: fallback }
        val chat = ChatPanelState(preferences::mode, { left }) { flags["chatVisible"] = it }
    }

    private fun ChatPanelState.key(key: Remote) =
        handle(key, { fail("Unexpected details") }, { fail("Unexpected recommendations") })

    private fun ChatPanelState.receive(range: IntRange) {
        accept(LiveBatch(range.map { LiveMessage(it.toString(),"Оля","","Строка $it") },true))
    }

    @Test fun passiveModesNeverTakeFocusAndShortOkRestoresPlacement() {
        for (mode in listOf(SIDE,OVERLAY)) {
            val chat = Fixture(mode).chat
            assertFalse(chat.focused)
            assertEquals(mode == OVERLAY,chat.overlay)
            assertEquals(mode == SIDE,chat.hasPanel)
            chat.toggle(false)
            assertFalse(chat.enabled || chat.overlay || chat.hasPanel || chat.focused)
            chat.toggle(false)
            assertEquals(mode == OVERLAY,chat.overlay)
            assertEquals(mode == SIDE,chat.hasPanel)
            assertTrue(chat.enabled)
            assertFalse(chat.focused)
        }
    }

    @Test fun holdingOkOnHiddenChatIsTemporaryUnlessOkReturnsToNewest() {
        val fixture = Fixture()
        val chat = fixture.chat
        chat.toggle(false)
        chat.toggle(true)
        assertTrue(chat.reading && chat.hasPanel && chat.enabled)
        assertFalse(chat.overlay)
        assertEquals(HIDDEN,fixture.preferences.mode)
        chat.receive(1..10)
        assertEquals("10",chat.anchor)
        chat.key(Remote.BACK)
        assertFalse(chat.focused || chat.enabled || chat.hasPanel || chat.overlay)
        chat.toggle(true)
        chat.key(Remote.UP)
        assertEquals("9",chat.anchor)
        chat.key(Remote.OK)
        assertTrue(chat.overlay)
        assertFalse(chat.focused || chat.hasPanel)
        assertNull(chat.anchor)
        assertEquals("10",chat.rows[chat.selected].id)
    }

    @Test fun panelAndReaderUsePhysicalDirectionAndBackExitsInOnePress() {
        for (left in listOf(true,false)) {
            val chat = Fixture(left = left).chat
            chat.showControls()
            assertTrue(chat.hasPanel && chat.focused)
            assertFalse(chat.overlay)
            chat.key(Remote.HOLD)
            assertTrue(chat.reading && chat.hasPanel)
            chat.key(if (left) Remote.LEFT else Remote.RIGHT)
            assertTrue(chat.reading)
            chat.key(if (left) Remote.RIGHT else Remote.LEFT)
            assertTrue(chat.overlay)
            assertFalse(chat.focused)
            chat.toggle(true)
            chat.key(Remote.BACK)
            assertFalse(chat.focused || chat.hasPanel)
            assertTrue(chat.overlay)
        }
    }

    @Test fun reconnectAndThousandsOfNewMessagesKeepTheSameIdAndVerticalOffset() {
        val chat = Fixture().chat
        chat.receive(1..20)
        chat.toggle(true)
        chat.key(Remote.UP)
        chat.step = 60
        chat.maxOffset = 100
        chat.key(Remote.DOWN)
        chat.problem = ChatProblem.NETWORK
        chat.connecting()
        assertNull(chat.problem)
        assertNull(chat.status)
        chat.receive(20..2000)
        chat.receive(2001..4000)
        assertEquals(240,chat.rows.size)
        assertEquals("19",chat.rows[chat.selected].id)
        assertEquals(60,chat.offset)
        chat.key(Remote.DOWN)
        assertEquals(100,chat.offset)
        assertEquals("19",chat.anchor)
        chat.key(Remote.DOWN)
        assertEquals("20",chat.anchor)
        assertEquals(0,chat.offset)
        chat.key(Remote.OK)
        assertEquals("4000",chat.rows[chat.selected].id)
        assertTrue(chat.overlay)
    }

    @Test fun failedChatCanRetryWithoutReplacingTheStreamOrLosingRows() {
        val chat = Fixture().chat
        chat.receive(1..3)
        chat.problem = ChatProblem.STOPPED
        chat.showControls()
        chat.key(Remote.DOWN)
        chat.key(Remote.OK)
        assertEquals(1,chat.attempt)
        assertTrue(chat.overlay)
        chat.connecting()
        chat.receive(3..5)
        assertEquals(listOf("1","2","3","4","5"),chat.rows.map { it.id })
    }

    @Test fun longLinksCanWrapWithoutDroppingTextOrSplittingEmoji() {
        val link = "https://example.org/" + "abCD1234".repeat(90) + "?token=12345#end"
        val body = "Привет 👩🏽‍🚀 $link Привет"
        val wrapped = liveChatText(body)
        assertEquals(body,wrapped.replace("\u200B",""))
        assertTrue(wrapped.contains("👩🏽‍🚀"))
        assertTrue(liveChatText(link).split('\u200B').all { it.length <= 12 })
        val ordinary = "Сегодня мы смотрим прямой эфир вместе с семьёй"
        assertEquals(ordinary, liveChatText(ordinary))
    }

    @Test fun transportAndErrorLeaveSpaceForTheNewestMessage() {
        assertEquals(3,liveOverlayCount(controls = false,status = false))
        assertEquals(2,liveOverlayCount(controls = true,status = false))
        assertEquals(1,liveOverlayCount(controls = true,status = true))
    }
}
