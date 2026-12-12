package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class CatalogAccessTest {
    private val author = nasa.channel()!!
    private val channel = Resource(Kind.CHANNEL, author.id)
    private val playlist = Film("PLBCF2DAC6FFB574DE", "Google Search Stories", "Google", kind = Kind.PLAYLIST)

    @Test fun noProfileAccessByDefaultAndNoLeakWhenPreviousProfileIsAuthorized() = runBlocking {
        val active = ProviderAccess(wiki = true)
        val guest = ProviderAccess()
        assertTrue(active.wiki)
        assertFalse(guest.wiki)
        assertTrue(wikidata("Veritasium", false, guest).isEmpty())
        assertTrue(wikidata("Канал", true, ProviderAccess(wiki = false)).isEmpty())
    }

    @Test fun unconfirmedQueryDoesNotUseAuthorizedProvider() = runBlocking {
        val notices = mutableListOf<String>()
        val rows = Catalog.search("NASA", channelsOnly = true, confirmed = false,
            access = ProviderAccess(wiki = true)) { notices.add(it) }
        assertTrue(notices.isEmpty())
        assertTrue(rows.isNotEmpty())
        assertEquals(nasa.channelId, rows.first().id)
        assertTrue(rows.all { it.kind == Kind.CHANNEL })
    }

    @Test fun validAtomIsUsedWithoutAdditionalLookupsAndFallbackCoversMissingPosts() = runBlocking {
        val populated = Feed(author, listOf(nasa))
        val empty = Feed(author, emptyList())
        assertSame(populated, Catalog.loadFeed(channel, { populated }, { fail(); populated }))
        assertSame(populated, Catalog.loadFeed(channel, { empty }, { populated }))
        assertSame(empty, Catalog.loadFeed(channel, { empty }, { throw IOException() }))
        var calls = 0
        val rows = Catalog.loadFeed(channel, { throw CatalogHttpError(503) }, { ref ->
            calls++
            assertEquals(channel, ref)
            populated
        })
        assertEquals(1, calls)
        assertSame(populated, rows)
        assertEquals(author.id, rows.entries.single().channel()?.id)
    }

    @Test fun errorsAreSanitizedAndCancellationPreventsFurtherLookup() {
        val failure = assertThrows(IOException::class.java) {
            runBlocking {
                Catalog.loadFeed(channel, { throw IOException("private response") }, { error("private url") })
            }
        }
        assertFalse(failure.message.orEmpty().contains("private"))
        assertNull(failure.cause)
        var attempted = false
        assertThrows(CancellationException::class.java) {
            runBlocking {
                Catalog.loadFeed(channel, { throw CancellationException() }, { attempted = true; error("unexpected") })
            }
        }
        assertFalse(attempted)
    }

    @Test fun exactHandleSurvivesFeedOutage() = runBlocking {
        val notes = mutableListOf<String>()
        val rows = Catalog.channelResult(author, false, { notes.add(it) }) { throw CatalogHttpError(503) }
        assertEquals(listOf(author), rows)
        assertTrue(notes.single().contains("Канал найден"))
        assertEquals(rows, Catalog.channelResult(author, true, { fail() }) { fail(); emptyList() })
    }

    @Test fun videosFirstThenDistinctAuthorsAndRealPlaylistsOnly() = runBlocking {
        val rows = Catalog.searchGroups(listOf(nasa, nasa, beast)) { listOf(playlist) }
        assertEquals(listOf(Kind.VIDEO, Kind.VIDEO, Kind.CHANNEL, Kind.CHANNEL, Kind.PLAYLIST), rows.map { it.kind })
        assertEquals(nasa.channelId, rows[2].id)
        assertEquals(beast.channelId, rows[3].id)
        val supplied = listOf(playlist, author, nasa)
        val ready = Catalog.searchGroups(supplied) { fail(); emptyList() }
        assertEquals(supplied.reversed(), ready)
        assertTrue(Catalog.searchGroups(emptyList()) { fail(); emptyList() }.isEmpty())
        val partial = Catalog.searchGroups(listOf(nasa)) { throw IOException() }
        assertEquals(listOf(Kind.VIDEO, Kind.CHANNEL), partial.map { it.kind })
    }
}
