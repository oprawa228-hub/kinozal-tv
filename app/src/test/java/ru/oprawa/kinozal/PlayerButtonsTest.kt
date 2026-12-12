package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.NativeAction.*

class PlayerButtonsTest {
    private val video = listOf(CHANNEL,DETAILS,COMMENTS,PLAY,QUALITY,SPEED,CAPTIONS,AUDIO)
    private val live = listOf(CHANNEL,DIM,EDGE,CHAT,PLAY,QUALITY,CAPTIONS,AUDIO)
    private val normal = PlayerButtons.read()

    @Test fun initialOrderKeepsTheOldRemoteRoutesAndProtectsCoreControls() {
        assertEquals(video + SETTINGS,normal.layout(video).actions)
        assertEquals(live + SETTINGS,normal.layout(live).actions)
        val empty = normal.order.fold(normal) { config,action -> config.toggle(action) }
        assertEquals(listOf(COMMENTS,PLAY,QUALITY,SETTINGS),empty.layout(video).actions)
        assertEquals(listOf(CHAT,PLAY,QUALITY,SETTINGS),empty.layout(live).actions)
        assertEquals(listOf(PLAY,SETTINGS),empty.layout(emptyList()).actions)
        for (fixed in listOf(PLAY,COMMENTS,QUALITY,CHAT,SETTINGS,MORE)) {
            assertSame(normal,normal.toggle(fixed))
            assertSame(normal,normal.move(fixed,1,normal.order))
        }
    }

    @Test fun savedOrderIsStableAndInvisibleSlotsAreNotLost() {
        val edited = normal.toggle(CAPTIONS).move(AUDIO,-1,normal.order)
        val reloaded = PlayerButtons.read(edited.encode())
        assertEquals(edited,reloaded)
        assertEquals(listOf(QUALITY,AUDIO,SPEED,SETTINGS),reloaded.layout(video).right)
        assertEquals(listOf(QUALITY,AUDIO,CAPTIONS,SPEED,SETTINGS),reloaded.toggle(CAPTIONS).layout(video).right)
        assertEquals(normal,PlayerButtons.read(normal.encode()))
        assertEquals(normal.order,normal.toggle(CAPTIONS).toggle(CAPTIONS).order)
        assertEquals(CAPTIONS,reloaded.editorRows(false).last())
    }

    @Test fun cancellingADraftPreservesTheConfirmedLayoutAndNeitherSideCanCrossTheCentre() {
        val original = normal.encode()
        val reordered = normal.move(DETAILS,-1,normal.order)
        assertEquals(listOf(DETAILS,CHANNEL,COMMENTS),reordered.layout(video).left)
        assertEquals(original,normal.encode())
        assertSame(normal,normal.move(SPEED,-1,normal.order))
        assertSame(normal,normal.move(EDGE,1,normal.order))
        val disabled = normal.toggle(AUDIO)
        assertSame(disabled,disabled.move(AUDIO,-1,normal.order))
        assertEquals(normal,normal.move(CHANNEL,-1,normal.editorRows(true)))
    }

    @Test fun corruptedOrStaleValuesDoNotDisableProtectedButtonsOrExposeGuestSave() {
        val edited = PlayerButtons.read("-PLAY,-SETTINGS,UNKNOWN,-CHAT,SPEED,CHANNEL,CHANNEL,-DIM,-QUALITY,-MORE")
        assertEquals(setOf(DIM),edited.hidden)
        assertEquals(normal.order.toSet(),edited.order.toSet())
        assertEquals(normal.order.size,edited.order.size)
        assertEquals(listOf(CHANNEL,EDGE,CHAT),edited.layout(live).left)
        assertEquals(listOf(QUALITY,CAPTIONS,AUDIO,SETTINGS),edited.layout(live).right)
        assertFalse(SAVE in edited.editorRows(true))
        assertTrue(SAVE in edited.editorRows(false))
    }

    @Test fun spacingShrinksBeforeOverflowAndTheOriginalFocusCanBeRecovered() {
        val wide = normal.layout(live,620)
        val closer = normal.layout(live,560)
        val narrow = normal.layout(live,507)
        assertEquals(5,wide.gap)
        assertEquals(3,closer.gap)
        assertTrue(closer.overflow.isEmpty())
        assertTrue(narrow.overflow.isNotEmpty())
        assertEquals(1,narrow.actions.count { it == MORE })
        for (action in narrow.overflow) {
            assertEquals(MORE,narrow.anchor(action))
            assertEquals(action,wide.anchor(action))
        }
        assertEquals(PLAY,narrow.anchor(SAVE))
        assertEquals(PLAY,wide.anchor(MORE))
        assertTrue(CHAT in narrow.left)
        assertTrue(QUALITY in narrow.right && SETTINGS in narrow.right)
    }

    @Test fun everyVisibilityCombinationFitsOnBothSidesAndLosesNoAvailableAction() {
        for (mask in 0 until (1 shl normal.order.size)) {
            var buttons = normal
            for ((bit,action) in normal.order.withIndex())
                if (mask and (1 shl bit) != 0) buttons = buttons.toggle(action)
            for (supported in listOf(video,live,video + SAVE)) {
                for (width in listOf(507,564,622,884)) {
                    val strip = buttons.layout(supported,width)
                    val available = supported.filterNot { it in buttons.hidden }.toSet() + SETTINGS
                    val placed = (strip.actions - MORE) + strip.overflow
                    assertEquals(available,placed.toSet())
                    assertEquals(available.size,placed.size)
                    assertEquals(strip.overflow.isEmpty(),MORE !in strip.actions)
                    for (group in listOf(strip.left,strip.right))
                        assertTrue(playerGroupWidth(group,strip.gap) <= (width - 76) / 2)
                }
            }
        }
    }

    @Test fun moreSheetNeverInterceptsMediaKeysAsASeek() {
        for (button in PlayerButton.entries)
            assertEquals(PlayerGesture.PASS,playerGesture(button,NativePanel.MORE,false,false,0))
    }
}
