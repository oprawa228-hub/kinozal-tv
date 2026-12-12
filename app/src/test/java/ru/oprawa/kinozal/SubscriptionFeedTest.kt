package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SubscriptionFeedTest {
    private val access = ProviderAccess(wiki = true)
    private fun owner(index: Int) = Film("UC" + index.toString().padStart(22, '0'),
        "Channel $index", "", kind = Kind.CHANNEL)
    private fun post(index: Int, date: Long = index.toLong()) =
        Film(index.toString().padStart(11, '0'), "Post $index", "", published = date)

    @Test fun combinesPagesByDateKeepsInputOrderForTiesAndNewestDuplicate() {
        val first = post(1, 100)
        val old = post(2, 20)
        val incoming = post(3, 100)
        val fresh = old.copy(title = "Updated", published = 101)
        val merged = newestVideos(listOf(first, old, incoming, fresh, first.copy(title = "Duplicate"), owner(8)))
        assertEquals(listOf(fresh, first, incoming), merged)
        assertEquals((200 downTo 81).map { post(it) }, newestVideos((0..200).map { post(it) }))
    }

    @Test fun hugeImportSchedulesOnlyTwelveDistinctChannelsWithFourActiveRequests() = runBlocking {
        val calls = mutableListOf<String>()
        val firstFour = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val snapshots = mutableListOf<List<Film>>()
        var active = 0
        var peak = 0
        val owners = listOf(owner(0), owner(0)) + (1..500).map(::owner)
        val work = async {
            collectSubscriptions(owners, access, { channel, received ->
                assertSame(access, received)
                calls.add(channel.id)
                active++
                peak = maxOf(peak, active)
                if (active == 4) firstFour.complete(Unit)
                release.await()
                active--
                val index = channel.id.takeLast(4).toInt()
                List(15) { post(index * 15 + it) }
            }) { snapshots.add(it) }
        }
        withTimeout(3000) { firstFour.await() }
        assertEquals(4, calls.size)
        release.complete(Unit)
        assertTrue(work.await())
        assertEquals(4, peak)
        assertEquals((0..11).map { owner(it).id }.toSet(), calls.toSet())
        assertEquals(12, calls.size)
        assertTrue(snapshots.all { it.size <= 120 && it.distinctBy { row -> row.id } == it })
        assertEquals((179 downTo 60).map { post(it) }, snapshots.last())
    }

    @Test fun displaysFourCardsWithoutBlockingOnSlowFirstChannelAndKeepsStableFinalTies() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        val visible = CompletableDeferred<List<Film>>()
        val quick = List(4) { post(it, 42) }
        val snapshots = mutableListOf<List<Film>>()
        val work = async {
            collectSubscriptions(listOf(owner(0),owner(1)), access, { channel, _ ->
                if (channel.id == owner(0).id) {
                    slow.await()
                    listOf(post(4, 42))
                } else quick
            }) { snapshots.add(it); visible.complete(it) }
        }
        assertEquals(quick, withTimeout(3000) { visible.await() })
        assertFalse(work.isCompleted)
        slow.complete(Unit)
        assertTrue(work.await())
        assertEquals(quick, snapshots.first())
        assertEquals(listOf(post(4, 42)) + quick, snapshots.last())
    }

    @Test fun channelResultsExcludeForeignSuggestionsAndDoNotInventMissingOwners() = runBlocking {
        val selected = owner(0)
        val local = post(2).copy(channelId=selected.id)
        val unknown = post(1)
        val unrelated = post(3).copy(channelId=owner(1).id)
        val results = listOf(unknown,local,unrelated)
        var feed = emptyList<Film>()
        assertTrue(collectSubscriptions(listOf(selected),access,{ _,_ -> results }) { feed = it })
        assertEquals(listOf(local,unknown),feed)
        assertTrue(subscriptionUploads(selected.copy(id="tvtab:opaque"),results).isEmpty())
        assertTrue(subscriptionUploads(unknown,results).isEmpty())
        assertEquals(listOf(local.id),subscriptionUploads(selected,results,requireIdentity=true).map { it.id })
    }

    @Test fun oneSelectedChannelProducesAResultEvenIfItsFeedIsEmpty() = runBlocking {
        var calls = 0
        assertTrue(collectSubscriptions(listOf(owner(1)), access, { _, _ -> emptyList() }) {
            calls++
            assertTrue(it.isEmpty())
        })
        assertEquals(1, calls)
        assertFalse(collectSubscriptions(emptyList(), access, { _, _ -> error("no owners") }) { fail() })
    }

    @Test fun failedChannelsDoNotClearThePreviousPageOrHideSuccessfulOnes() = runBlocking {
        val owners = listOf(owner(1), owner(2))
        assertFalse(collectSubscriptions(owners, access, { _, _ -> throw IOException() }) { fail() })
        val previous = listOf(post(1))
        var joined = previous
        assertTrue(collectSubscriptions(owners, access, { channel, _ ->
            if (channel == owners.first()) throw IOException()
            listOf(post(2), post(1))
        }) { joined = newestVideos(previous + it) })
        assertEquals(listOf(post(2),post(1)), joined)
    }

    @Test fun cancellationDoesNotEmitResultsOrScheduleAnotherGroup() {
        var calls = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                collectSubscriptions((1..12).map(::owner), access, { _, _ ->
                    calls++
                    throw CancellationException()
                }) { fail() }
            }
        }
        assertTrue(calls in 1..4)
    }
}
