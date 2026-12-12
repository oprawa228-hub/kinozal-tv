package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PreviewNineCatalogTest {
    private val feed = List(24) { beast.copy(id = "row" + it.toString().padStart(8,'0')) }

    @Test fun heroAndVideoWallEachLookAheadByTwoRows() {
        fun ahead(index: Int, visible: Int) = previewSlots(feed,firstGridItem(index,3),visible,6)
            .filter { it.ahead }.map { it.film }
        assertEquals(feed.subList(3,9),ahead(0,3))
        assertEquals(feed.subList(6,12),ahead(0,6))
        assertEquals(feed.subList(6,12),ahead(5,6))
        assertEquals(feed.subList(9,15),ahead(6,6))
        assertEquals(feed.subList(21,24),ahead(18,6))
        assertTrue(ahead(23,6).isEmpty())
    }

    @Test fun videoSuggestionsHaveOneRowAheadAndKeepInFlightWorkOnScroll() {
        val old = previewSlots(feed,0,4,4).filter { it.ahead }
        val next = previewSlots(feed,4,4,4).filterNot { it.ahead }
        assertEquals(old.map { it.film.key },next.map { it.film.key })
        assertEquals(6,previewSlots(feed,0,4,100).count { it.ahead })
        assertTrue(previewSlots(feed,25,4,4).isEmpty())
        assertTrue(previewSlots(feed,-1,4,4).isEmpty())
    }

    @Test fun previewWindowSkipsDuplicatesAndNonYoutubeSources() {
        val channel = nasa.channel()!!.copy(thumb="https://yt3.ggpht.com/a")
        val queue = previewSlots(listOf(beast,iceland,channel,channel,beast),0,1,6)
        assertEquals(listOf(channel),queue.filter { it.ahead }.map { it.film })
        assertEquals(channel,channel.portrait())
        val card = nasa.copy(authorThumb=channel.thumb)
        assertEquals(channel,card.portrait())
        assertEquals(channel.thumb,card.copy(channelId="").portrait().thumb)
    }

    @Test fun latestLocalizedMetadataAndAuthorIdentityWinOverAnOldByline() {
        val current = beast.copy(title="Название по-русски",author="Канал",publishedText="сегодня")
        val older = beast.copy(title="Old name",authorThumb="https://yt3.ggpht.com/a",publishedText="yesterday")
        assertEquals(current.copy(authorThumb=older.authorThumb),current.withCardDetails(older))
        assertSame(current,current.withCardDetails(older.copy(channelId=nasa.channelId)))
        assertSame(current,current.withCardDetails(older.copy(id=nasa.id)))
    }

    @Test fun personalHomePrefetchStartsBeforeVisibleRowsRunOut() {
        assertTrue(needNextPage(Area.HERO,true,9,0))
        assertTrue(needNextPage(Area.MORE,true,5,0))
        assertFalse(needNextPage(Area.HERO,true,10,0))
        assertFalse(needNextPage(Area.WALL,true,15,2))
        assertTrue(needNextPage(Area.WALL,true,15,6))
        assertFalse(needNextPage(Area.MENU,true,2,0))
        assertFalse(needNextPage(Area.GRID,false,15,8))
        assertTrue(needNextPage(Area.GRID,false,15,9))
    }

    @Test fun duplicateContinuationCanLeadToNewItems() = runBlocking {
        val seen = mutableListOf<String?>()
        val page = nextAccountPage("a",existing=setOf(beast.key,nasa.key)) {
            seen += it
            when(it) {
                "a" -> AccountPage(listOf(beast,nasa),"b")
                "b" -> AccountPage(listOf(nasa,google,google),"c")
                else -> throw AssertionError()
            }
        }
        assertEquals(listOf("a","b"),seen)
        assertEquals(AccountPage(listOf(google),"c"),page)
    }

    @Test fun repeatedContinuationAndCancelledSubscriptionHaveNoLateResult() {
        val loop = runBlocking {
            nextAccountPage("a",existing=setOf(nasa.key)) {
                AccountPage(listOf(nasa),if(it == "a") "b" else "a")
            }
        }
        assertEquals(AccountPage(emptyList()),loop)
        var delivered = false
        assertThrows(CancellationException::class.java) {
            runBlocking {
                nextAccountPage("late") {
                    cancel()
                    AccountPage(listOf(nasa))
                }
                delivered = true
            }
        }
        assertFalse(delivered)
    }

    @Test fun oldPageFocusNeverMasksTheNewHistoryHead() {
        val page = AccountPage(listOf(nasa),"more")
        assertTrue(keepAccountPage(AccountFeed.LATER,feed.last().key,feed,page))
        assertFalse(keepAccountPage(AccountFeed.HISTORY,feed.last().key,feed,page))
        assertFalse(keepAccountPage(AccountFeed.HISTORY,feed.last().key,feed,AccountPage(emptyList())))
    }

    @Test fun subscriptionArchiveRejectsForeignAuthorsAndDeduplicatesByVideo() {
        val channel = beast.channel()!!.copy(thumb="https://yt3.ggpht.com/b")
        val missing = google.copy(channelId="",author="")
        val data = listOf(nasa,beast,channel,missing,beast)
        val rows = subscriptionUploads(channel,data)
        assertEquals(listOf(beast.id,google.id),rows.map { it.id })
        assertTrue(rows.all { it.channelId==channel.id && it.authorThumb==channel.thumb && it.author==channel.title })
        assertEquals(listOf(rows.first()),subscriptionUploads(channel,data,requireIdentity=true))
    }

    @Test fun selectionKeepsTheChannelIdAcrossDirectoryReordering() {
        val rows = listOf("",nasa.channelId,beast.channelId,google.channelId)
        assertEquals(nasa.channelId,moveSubscription(rows,"",1))
        assertEquals(beast.channelId,moveSubscription(rows,google.channelId,-1))
        assertEquals(google.channelId,moveSubscription(rows,google.channelId,1))
        assertEquals("",moveSubscription(rows,"removed",-1))
        assertEquals(nasa.channelId,moveSubscription(rows,"removed",1))
        assertEquals("",moveSubscription(emptyList(),"removed",1))
    }

    @Test fun actionsRemainFocusedWhenSubscriptionAndChannelArriveInEitherOrder() {
        val section = ChannelSection.VIDEOS
        val early = channelActions(true,section,false,true)
        val ready = channelActions(true,section,true,false)
        val unavailable = channelActions(true,section,true,null)
        assertEquals(listOf(ChannelAction.SECTION,ChannelAction.FOLLOW),early)
        assertEquals(ChannelAction.FOLLOW,ready.last())
        assertEquals(ready.lastIndex,updatedActionIndex(early,ready,1))
        assertEquals(0,updatedActionIndex(ready,unavailable,ready.lastIndex))
        assertEquals(1,updatedActionIndex(unavailable,ready,1))
        assertEquals(ChannelAction.FOLLOW,channelActions(false,section,true).first())
    }
}
