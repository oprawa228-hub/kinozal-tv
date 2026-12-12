package ru.oprawa.kinozal

import org.junit.Test
import org.junit.Assert.*
import ru.oprawa.kinozal.NativeAction.*
import java.time.Instant
import java.time.ZoneId

class BroadcastControlsTest {
    @Test fun liveRowKeepsChatAndQualityBesidePauseWithoutVodActions() {
        val buttons = PlayerButtons.read()
        assertEquals(listOf(DIM,CHAT,PLAY,QUALITY,SETTINGS),
            buttons.layout(broadcastActions(true,true,false),540).actions)
        assertEquals(listOf(DIM,EDGE,CHAT,PLAY,QUALITY,SETTINGS),
            buttons.layout(broadcastActions(true,true,true),540).actions)
        assertEquals(listOf(DIM,PLAY,SETTINGS),
            buttons.layout(broadcastActions(false,false,false)).actions)
        assertEquals(PLAY,buttons.layout(broadcastActions(true,true,false)).anchor(EDGE))
        assertEquals(CHAT,buttons.layout(broadcastActions(true,true,true)).anchor(CHAT))
    }

    @Test fun liveAccessibilityTracksAppearOnlyWhenAvailableAndRespectEditor() {
        val buttons = PlayerButtons.read()
        val withText = broadcastActions(chat = false,quality = true,delayed = false,captions = true)
        assertEquals(listOf(DIM,PLAY,QUALITY,CAPTIONS,SETTINGS),buttons.layout(withText).actions)
        val all = broadcastActions(chat = true,quality = true,delayed = true,captions = true,audio = true)
        val narrow = buttons.layout(all,507)
        assertEquals(listOf(QUALITY,MORE,SETTINGS),narrow.right)
        assertEquals(listOf(CAPTIONS,AUDIO),narrow.overflow)
        val shown = buttons.layout(all,565)
        assertEquals(listOf(QUALITY,CAPTIONS,AUDIO,SETTINGS),shown.right)
        assertEquals(listOf(QUALITY,AUDIO,SETTINGS),buttons.toggle(CAPTIONS).layout(all,507).right)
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
