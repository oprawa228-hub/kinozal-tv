package ru.oprawa.kinozal

import org.junit.Test
import org.junit.Assert.*
import ru.oprawa.kinozal.NativeAction.*
import java.time.Instant
import java.time.ZoneId

class BroadcastControlsTest {
    @Test fun liveRowKeepsChatAndQualityBesidePauseWithoutVodActions() {
        val buttons = PlayerButtons.read()
        assertEquals(listOf(NIGHT,DIM,CHAT,PLAY,QUALITY),
            buttons.layout(broadcastActions(true,true,false),540).actions)
        assertEquals(listOf(NIGHT,DIM,EDGE,CHAT,PLAY,QUALITY),
            buttons.layout(broadcastActions(true,true,true),540).actions)
        assertEquals(listOf(NIGHT,PLAY),
            buttons.layout(broadcastActions(false,false,false)).actions)
        assertEquals(PLAY,buttons.layout(broadcastActions(true,true,false)).anchor(EDGE))
        assertEquals(CHAT,buttons.layout(broadcastActions(true,true,true)).anchor(CHAT))
    }

    @Test fun liveAccessibilityTracksAppearOnlyWhenAvailableAndRespectEditor() {
        val buttons = PlayerButtons.read()
        val withText = broadcastActions(chat = false,quality = true,delayed = false,captions = true)
        assertEquals(listOf(NIGHT,PLAY,QUALITY,CAPTIONS),buttons.layout(withText).actions)
        val all = broadcastActions(chat = true,quality = true,delayed = true,captions = true,audio = true)
        val narrow = buttons.layout(all,507)
        assertEquals(listOf(NIGHT,EDGE,CHAT),narrow.left)
        assertEquals(listOf(QUALITY,CAPTIONS,MORE),narrow.right)
        assertEquals(listOf(DIM),narrow.overflow)
        val shown = buttons.layout(all,565)
        assertEquals(listOf(QUALITY,CAPTIONS),shown.right)
        assertEquals(listOf(QUALITY,CAPTIONS,AUDIO),buttons.toggle(AUDIO).layout(all,565).right)
        assertEquals(listOf(QUALITY,AUDIO,MORE),buttons.toggle(AUDIO).toggle(CAPTIONS).layout(all,507).right)
        assertEquals(listOf(DIM,EDGE,CHAT),buttons.toggle(NIGHT).layout(all,507).left)
        assertFalse(shown.actions.any { it in listOf(SPEED,COMMENTS,SAVE,DETAILS,CHANNEL) })
    }

    @Test fun seekOnlyWhenTheSourceGivesAWindowWithAPlayableEdge() {
        assertEquals(0L,broadcastEdge(false,50_000,60_000))
        assertEquals(0L,broadcastEdge(true,-1,60_000))
        assertEquals(0L,broadcastEdge(true,50_000,-1))
        assertEquals(50_000L,broadcastEdge(true,50_000,60_000))
        assertEquals(60_000L,broadcastEdge(true,71_000,60_000))
    }

    @Test fun liveDpadDoesNotStealActionOrMenuKeys() {
        fun action(panel: NativePanel, key: PlayerButton = PlayerButton.LEFT, edge: Long = 60_000) =
            liveGesture(key,panel,edge,0)
        assertEquals(PlayerGesture.PASS,action(NativePanel.HIDDEN,edge = 0))
        assertEquals(PlayerGesture.PASS,action(NativePanel.BAR))
        assertEquals(PlayerGesture.PASS,action(NativePanel.HIDDEN,PlayerButton.NEXT))
        assertEquals(PlayerGesture.SCRUB,action(NativePanel.HIDDEN))
        assertEquals(PlayerGesture.SCRUB,action(NativePanel.BAR,PlayerButton.FORWARD))
        assertEquals(PlayerGesture.SCRUB,action(NativePanel.SEEK))
        for (panel in listOf(NativePanel.CHOICES,NativePanel.MORE,NativePanel.INFO,NativePanel.DISCUSSION))
            PlayerButton.entries.forEach { assertEquals(PlayerGesture.PASS,action(panel,it)) }
    }

    @Test fun movingWindowPreservesLagAndClampsAfterArchiveShrinks() {
        val cursor = LiveCursor()
        cursor.start(85_000,88_000)
        assertEquals(0L,cursor.behind)
        assertTrue(cursor.move(85_000,-1,0))
        assertEquals(10_000L,cursor.behind)
        assertEquals(81_000L,cursor.target(91_000))
        assertTrue(cursor.move(91_000,-1,1500))
        assertEquals(30_000L,cursor.behind)
        assertTrue(cursor.move(91_000,-1,4100))
        assertEquals(90_000L,cursor.behind)
        assertEquals(0L,cursor.target(45_000))
        assertTrue(cursor.move(45_000,1,0))
        assertEquals(10_000L,cursor.target(45_000))
        assertTrue(cursor.move(45_000,1,4100))
        assertEquals(0L,cursor.behind)
        assertFalse(cursor.move(45_000,1,0))
        cursor.start(45_000,25_000)
        assertEquals(20_000L,cursor.behind)
    }

    @Test fun scheduleFollowsTvClockAndAvoidsRepeatedRapidChecks() {
        val at = Instant.parse("2026-12-12T23:15:00Z").toEpochMilli()
        assertTrue(broadcastDate(at,ZoneId.of("Europe/Moscow")).endsWith("02:15"))
        assertTrue(broadcastDate(at,ZoneId.of("UTC")).endsWith("23:15"))
        assertTrue(broadcastStart(at,at-360_001).endsWith("6:01"))
        assertTrue(broadcastStart(at,at-1).endsWith("0:01"))
        assertEquals(broadcastStart(0,at),broadcastStart(at,at+1))
        assertEquals(120_000L,recheckBroadcast(at,at-86_400_000))
        assertEquals(5_000L,recheckBroadcast(at,at-1))
        assertEquals(30_000L,recheckBroadcast(at,at+1))
        assertEquals(30_000L,recheckBroadcast(0,at))
    }

    @Test fun guestCardsPersistBroadcastMetadataWithoutInventingItForOldEntries() {
        val video = Film("abcdefghijk","Событие","Автор")
        assertNull(broadcastBadge(video))
        assertEquals("В эфире",broadcastBadge(video.copy(live = true)))
        val scheduled = video.copy(scheduledAt = 1_800_000_000_000L)
        val replay = video.copy(replay = true,length = 62_000)
        assertEquals("Запись · 1:02",broadcastBadge(replay))
        for (item in listOf(video,scheduled,replay)) {
            assertEquals(item,decodeFilms(encodeFilms(listOf(item)),emptyList()).single())
        }
    }
}
