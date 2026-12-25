package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class HomeSceneTest {
    @Test fun sharingAnAvatarNeverReplacesTheLeadCardsOwnTranslation() {
        val film = beast.copy(title = "Spacewalk", published = 125)
        val withAvatar = film.copy(authorThumb = "channel")
        assertTrue(film.needsBylineLookup(withAvatar,lead=true))
        assertFalse(film.needsBylineLookup(withAvatar,lead=false))
        assertFalse(film.needsBylineLookup(withAvatar.copy(title="Выход в космос"),lead=true))
        assertFalse(film.copy(live=true).needsBylineLookup(withAvatar,lead=true))
        assertFalse(film.copy(short=true).needsBylineLookup(withAvatar,lead=true))
        assertFalse(withAvatar.needsBylineLookup(withAvatar,lead=true))
        assertTrue(film.needsBylineLookup(film,lead=false))
    }

    @Test fun revisitingTwoRowsDoesNotRebuildShelvesOrExpandTheInitialWindow() {
        val v = HomePanelVisits()
        fun place(visible: IntRange) = v.includeRows(visible).also { v.committed(true,true,it) }
        assertEquals(0..0,place(0..0))
        assertEquals(0..2,place(0..2))
        assertEquals(0..3,place(1..3))
        assertEquals(0..3,place(2..3))
        assertEquals(0..3,place(1..3))
        assertEquals(0..3,place(0..2))
        assertEquals(0..2,place(0..0))
    }

    @Test fun retainedRowsAreBoundedOnLongFeedsAndNeverFillInUnvisitedGaps() {
        val visits = HomePanelVisits()
        val everSeen = mutableSetOf<Int>()
        for (top in (0..1000) + (1000 downTo 500) + listOf(42,0,100)) {
            val visible = top..top+2
            everSeen.addAll(visible)
            val retained = visits.includeRows(visible)
            assertTrue(visible.all { it in retained })
            assertTrue(retained.all { it in everSeen })
            assertTrue(retained.count() <= visible.count() + 2)
            if (top == 42 && 500 in everSeen) assertEquals(visible,retained)
            visits.committed(true,top == 0,retained)
        }
        assertTrue(visits.includeRows(IntRange.EMPTY).isEmpty())
    }

    @Test fun recentlyReturnedGuestFeedRequiresSameSourcesAndHonoursRetry() {
        val access = ProviderAccess()
        val stamp = GuestFeedStamp(listOf("a"),access,4,50)
        assertTrue(stamp.current(listOf("a"),access,4,1350))
        assertFalse(stamp.current(listOf("b"),access,4,1350))
        assertFalse(stamp.current(listOf("a"),ProviderAccess(true),4,1350))
        assertFalse(stamp.current(listOf("a"),access,5,1350))
        assertFalse(stamp.current(listOf("a"),access,4,90_050))
    }

    @Test fun previewsFollowTheWideChannelStripAndKeepEnteringSlots() {
        val videos = (0..9).map { beast.copy(id="v$it") }
        val owners = (0..10).map { checkNotNull(beast.channel()).copy(id="owner$it") }
        val model = HomeShelves(listOf(HomeShelf("picks","A",videos),HomeShelf("channels","B",owners)))
        assertEquals(owners.take(6),model.previews(null,6,emptyMap()))
        assertEquals(owners.drop(7),model.previews(HomePosition(1,0),6,emptyMap()))
        val first = model.visibleCards(null,0,emptyMap())
        assertEquals(videos.take(4),first)
        val at = HomePosition(1,6)
        val entered = model.visibleCards(at,0,emptyMap())
        assertEquals(videos.take(4)+owners.subList(3,10),entered)
        assertEquals(listOf(owners.last()),model.previews(at,3,emptyMap()))
        assertEquals(11,previewSlots(entered,0,entered.size,6).size)
    }
    private val feed = HomeTrack(540f,listOf(false,true,false,false,false,false))

    @Test fun carouselFadeNeverPaintsOverTheHeroTitleDuringMenuMotion() {
        assertEquals(257f,feed.shadeTop(0f),0f)
        assertEquals(150f,feed.shadeTop(107f),0f)
        assertEquals(14f,feed.shadeTop(feed.anchor(0)),0f)
        assertEquals(0f,feed.shadeTop(feed.anchor(1)),0f)
    }

    @Test fun samePosterAndTitleTravelBetweenHeroAndFirstShelf() {
        assertEquals(257f,feed.top(0),0f)
        assertEquals(0..0,feed.visible(-1,0f))
        assertEquals(14f,feed.top(0)-feed.anchor(0),0f)
        assertEquals(0..2,feed.visible(0,feed.anchor(0)))
        for (dp in 0..243) {
            assertTrue(0 in feed.visible(-1,dp.toFloat()))
            assertTrue(0 in feed.visible(0,dp.toFloat()))
            assertTrue(1 in feed.visible(0,dp.toFloat()))
        }
    }

    @Test fun compactChannelStepAndReverseUseActualHeights() {
        assertEquals(263f,feed.anchor(1)-feed.anchor(0),0f)
        assertEquals(166f,feed.anchor(2)-feed.anchor(1),0f)
        assertEquals(166f,feed.size(1),0f)
        assertEquals(1..3,feed.visible(1,feed.anchor(2)))
        assertEquals(1..3,feed.visible(2,feed.anchor(1)))
        assertEquals(2..3,feed.visible(2,feed.anchor(2)))
        assertFalse(feed.adjacent(feed.anchor(4),feed.anchor(-1)))
        assertTrue(feed.adjacent(feed.anchor(1),feed.anchor(0)))
    }

    @Test fun shortAndEmptyCataloguesNeverCreatePhantomCards() {
        val empty = HomeTrack(540f,emptyList())
        assertTrue(empty.visible(-1,0f).isEmpty())
        assertEquals(-1,HomeShelves(emptyList()).firstVisibleRow(0,null))
        val one = HomeTrack(540f,listOf(false))
        assertEquals(0..0,one.visible(0,one.anchor(0)))
        val row = HomeShelf("a","A",listOf(beast))
        val second = HomeShelf("b","B",listOf(nasa))
        val third = HomeShelf("c","C",listOf(lofi))
        assertEquals(0,HomeShelves(listOf(row)).firstVisibleRow(0,null))
        assertEquals(0,HomeShelves(listOf(row,second)).firstVisibleRow(1,null))
        val appended = HomeShelves(listOf(row,second,third))
        assertEquals(0,appended.firstVisibleRow(1,"a"))
        assertEquals(1,appended.firstVisibleRow(1,"b"))
    }

    @Test fun shortsRequireSameVisitAndOptInAtEndOfDelay() {
        assertTrue(canStartShortPreview(ShortPreviewMode.MUTED,ShortEntry.IDLE,9,9))
        assertFalse(canStartShortPreview(ShortPreviewMode.SOUND,ShortEntry.IDLE,9,10))
        assertFalse(canStartShortPreview(ShortPreviewMode.MUTED,ShortEntry.OPEN,9,9))
        assertFalse(canStartShortPreview(ShortPreviewMode.OFF,ShortEntry.IDLE,9,9))
    }
}
