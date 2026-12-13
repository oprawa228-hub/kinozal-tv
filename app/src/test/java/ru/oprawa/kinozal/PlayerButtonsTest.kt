package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.NativeAction.*

class PlayerButtonsTest {
    private val video = listOf(NIGHT,CHANNEL,DETAILS,COMMENTS,PLAY,QUALITY,SPEED,CAPTIONS,AUDIO)
    private val live = listOf(NIGHT,DIM,EDGE,CHAT,PLAY,QUALITY,CAPTIONS,AUDIO)
    private val normal = PlayerButtons.read()

    @Test fun initialOrderKeepsTheOldRemoteRoutesAndProtectsCoreControls() {
        assertEquals(video - AUDIO,normal.layout(video).actions)
        assertEquals(live - AUDIO,normal.layout(live).actions)
        assertEquals(setOf(AUDIO),normal.hidden)
        val empty = (normal.order - normal.hidden).fold(normal) { config,action -> config.toggle(action) }
        assertEquals(listOf(COMMENTS,PLAY,QUALITY),empty.layout(video).actions)
        assertEquals(listOf(CHAT,PLAY,QUALITY),empty.layout(live).actions)
        assertEquals(listOf(PLAY),empty.layout(emptyList()).actions)
        for (fixed in listOf(PLAY,COMMENTS,QUALITY,CHAT,MORE,LIKE)) {
            assertSame(normal,normal.toggle(fixed))
            assertSame(normal,normal.move(fixed,1,normal.order))
        }
    }

    @Test fun savedOrderIsStableAndInvisibleSlotsAreNotLost() {
        val edited = normal.toggle(AUDIO).toggle(CAPTIONS).move(AUDIO,-1,normal.order)
        val reloaded = PlayerButtons.read(edited.encode())
        assertEquals(edited,reloaded)
        assertEquals(listOf(QUALITY,AUDIO,SPEED),reloaded.layout(video).right)
        assertEquals(listOf(QUALITY,AUDIO,CAPTIONS,SPEED),reloaded.toggle(CAPTIONS).layout(video).right)
        assertEquals(normal,PlayerButtons.read(normal.encode()))
        assertEquals(normal.order,normal.toggle(CAPTIONS).toggle(CAPTIONS).order)
        assertEquals(CAPTIONS,reloaded.editorRows(false).last())
    }

    @Test fun previousLayoutsKeepTheirOrderAndExplicitAudioWhenTheMoonIsAdded() {
        val old = "DETAILS,-CHANNEL,SAVE,EDGE,DIM,AUDIO,SPEED,-CAPTIONS"
        val upgraded = PlayerButtons.read(old)
        assertEquals("NIGHT,$old",upgraded.encode())
        assertEquals(listOf(NIGHT,DETAILS,COMMENTS),upgraded.layout(video).left)
        assertEquals(listOf(QUALITY,AUDIO,SPEED),upgraded.layout(video).right)
        assertTrue(AUDIO in PlayerButtons.read(old.replace("AUDIO","-AUDIO")).hidden)
        val moved = upgraded.move(NIGHT,1,upgraded.editorRows(true))
        val hidden = PlayerButtons.read(moved.toggle(NIGHT).encode())
        assertFalse(NIGHT in hidden.layout(video).actions)
        assertFalse(NIGHT in hidden.layout(live).actions)
        assertEquals(listOf(DETAILS,NIGHT,COMMENTS),hidden.toggle(NIGHT).layout(video).left)
    }

    @Test fun editorPreviewMatchesTheAvailableButtonsAndEveryRowRemainsReachable() {
        assertEquals(video - AUDIO,normal.layout(editorActions(NIGHT,false)).actions)
        assertEquals(live - AUDIO,normal.layout(editorActions(DIM,false)).actions)
        assertFalse(NIGHT in editorActions(SAVE,false))
        assertEquals(listOf(NIGHT,CHANNEL,DETAILS,LIKE,COMMENTS),normal.layout(editorActions(PLAY,true)).left)
        for (signedIn in listOf(true,false)) {
            val rows = normal.editorRows(signedIn)
            assertEquals(NIGHT,rows.first())
            assertEquals(AUDIO,rows.last())
            for (i in rows.indices) {
                assertEquals(rows.indices,editorWindow(rows.size,i,true,404))
                for (height in listOf(224,314)) {
                    val range = editorWindow(rows.size,i,true,height)
                    assertTrue(i in range)
                    assertTrue(range.count() * 41 - 3 + 31 <= height)
                }
            }
        }
    }

    @Test fun cancellingADraftPreservesTheConfirmedLayoutAndNeitherSideCanCrossTheCentre() {
        val original = normal.encode()
        val reordered = normal.move(DETAILS,-1,normal.order)
        assertEquals(listOf(NIGHT,DETAILS,CHANNEL,COMMENTS),reordered.layout(video).left)
        assertEquals(original,normal.encode())
        assertSame(normal,normal.move(SPEED,-1,normal.order))
        assertSame(normal,normal.move(EDGE,1,normal.order))
        assertSame(normal,normal.move(AUDIO,-1,normal.order))
        assertEquals(normal,normal.move(NIGHT,-1,normal.editorRows(true)))
    }

    @Test fun corruptedOrStaleValuesDoNotDisableProtectedButtonsOrExposeGuestSave() {
        val edited = PlayerButtons.read("-PLAY,-SETTINGS,UNKNOWN,-CHAT,SPEED,CHANNEL,CHANNEL,-DIM,-QUALITY,-MORE")
        assertEquals(setOf(DIM,AUDIO),edited.hidden)
        assertEquals(normal.order.toSet(),edited.order.toSet())
        assertEquals(normal.order.size,edited.order.size)
        assertEquals(listOf(NIGHT,EDGE,CHAT),edited.layout(live).left)
        assertEquals(listOf(QUALITY,CAPTIONS),edited.layout(live).right)
        assertFalse(SAVE in edited.editorRows(true))
        assertTrue(SAVE in edited.editorRows(false))
    }

    @Test fun spacingShrinksBeforeOverflowAndTheOriginalFocusCanBeRecovered() {
        val wide = normal.layout(live,620)
        val closer = normal.layout(live,540)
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
        assertEquals(NIGHT,narrow.left.first())
        assertEquals(QUALITY,narrow.right.first())
    }

    @Test fun everyVisibilityCombinationFitsOnBothSidesAndLosesNoAvailableAction() {
        for (mask in 0 until (1 shl normal.order.size)) {
            var buttons = normal
            for ((bit,action) in normal.order.withIndex())
                if (mask and (1 shl bit) != 0) buttons = buttons.toggle(action)
            for (supported in listOf(video,live,video + LIKE,video - NIGHT + SAVE)) {
                for (width in listOf(324,400,507,540,564,622,884)) {
                    val strip = buttons.layout(supported,width)
                    val available = supported.filterNot { it in buttons.hidden }.toSet()
                    val placed = (strip.actions - MORE) + strip.overflow
                    assertEquals(available,placed.toSet())
                    assertEquals(available.size,placed.size)
                    assertEquals(strip.overflow.isEmpty(),MORE !in strip.actions)
                    assertEquals(QUALITY,strip.right.first())
                    assertEquals(if(CHAT in supported) CHAT else COMMENTS,strip.left.last())
                    if (NIGHT in available && (LIKE !in supported || width >= 400))
                        assertEquals(NIGHT,strip.left.first())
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
