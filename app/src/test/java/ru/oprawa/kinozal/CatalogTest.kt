package ru.oprawa.kinozal

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant

class CatalogTest {
    private val channel = Resource(Kind.CHANNEL, "UCLA_DiR1FfKNvjuUpBHmylQ")
    private val list = Resource(Kind.PLAYLIST, "PLBCF2DAC6FFB574DE")
    private val movie = Resource(Kind.VIDEO, "0e3GPea1Tyg")

    @Test fun directLinksAreParsedAsIdentifiersOnly() {
        assertEquals(movie, resource(movie.id))
        assertEquals(movie, resource("https://www.youtube.com/watch?x=1&v=${movie.id}&t=20"))
        assertEquals(movie, resource("youtu.be/${movie.id}?si=xyz"))
        assertEquals(movie, resource("https://m.youtube.com/shorts/${movie.id}"))
        assertEquals(channel, resource("https://youtube.com/channel/${channel.id}/videos"))
        assertEquals(list, resource("https://youtube.com/playlist?list=${list.id}"))
        assertNull(resource("https://example.org/watch?v=${movie.id}"))
        assertNull(resource("https://youtube.com/watch?v=wrong"))
        assertNull(resource("https://youtube.com.bad.example.org/watch?v=${movie.id}"))
        assertNull(resource("file:///youtube.com/watch?v=${movie.id}"))
        assertNull(resource("https://youtu.be/%2F${movie.id}"))
    }

    @Test fun firstLetterRanksNamesBeforeSubstringsWithoutDuplicates() {
        assertEquals("ПостНаука", Catalog.matchingChannels("п").first().title)
        assertEquals("NASA", Catalog.matchingChannels(" @NaSa ").first().title)
        assertEquals("Антон Птушкін", Catalog.matchingChannels("Птушкин").first().title)
        assertEquals("MrBeast", Catalog.matchingChannels("мистер бист").first().title)
        val results = Catalog.matchingChannels("а")
        assertTrue(results.isNotEmpty())
        assertEquals(results.size, results.distinctBy { it.id }.size)
        assertTrue(Catalog.channels.all { it.kind == Kind.CHANNEL && resource(it.id)?.valid == true })
        assertTrue(Catalog.matchingChannels("").isEmpty())
    }

    @Test fun emptyAndPartialQueriesDoNotNeedNetworkForPinning() = runBlocking {
        assertEquals(emptyList<Film>(), Catalog.search("  "))
        val pins = Catalog.search("стоп", channelsOnly = true, confirmed = false)
        assertEquals("StopGame", pins.single().title)
        assertTrue(Catalog.search("https://example.org", channelsOnly = true).isEmpty())
    }

    private fun entry(id: String, date: String, owner: String = channel.id, type: String = "watch") =
        """<entry><yt:videoId>$id</yt:videoId><yt:channelId>$owner</yt:channelId>
           <title>Видео &amp; наука</title><link href="https://youtube.com/$type/$id"/>
           <author><name>NASA</name></author><published>$date</published>
           <media:group><media:description>Строка один
Строка два</media:description></media:group></entry>"""

    private fun feed(entries: String) =
        """<feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns:media="http://search.yahoo.com/mrss/"
            xmlns="http://www.w3.org/2005/Atom"><title>NASA</title><author><name>NASA</name></author>
            $entries</feed>"""

    @Test fun channelFeedValidatesOwnerAndOrdersByActualTimestamp() {
        val earlier = entry("1NnJYU17ulc", "2026-12-10T00:00:00+01:00")
        val later = entry("sdqmf-ZuWJ4", "2026-12-10T00:00:00Z", type = "shorts")
        val unrelated = entry("0e3GPea1Tyg", "2026-12-11T00:00:00Z", "UCX6OQ3DkcsbYNE6H8uQQuVA")
        val result = parseFeed(channel, feed(earlier + later + earlier + unrelated + entry("bad", "")))
        assertEquals(channel.id, result.owner.id)
        assertEquals(Kind.CHANNEL, result.owner.kind)
        assertEquals(listOf("sdqmf-ZuWJ4", "1NnJYU17ulc"), result.entries.map { it.id })
        val first = result.entries.first()
        assertTrue(first.short)
        assertFalse(first.live)
        // A feed's old ID is not a live-status signal. The player resolves the
        // actual stream type even if a legacy feed has no status information.
        assertFalse(result.entries.last().live)
        assertEquals(Instant.parse("2026-12-10T00:00:00Z").toEpochMilli(), first.published)
        assertEquals("Видео & наука", first.title)
        assertEquals("Строка один\nСтрока два", first.info)
        assertEquals("https://i.ytimg.com/vi/sdqmf-ZuWJ4/hqdefault.jpg", first.thumb)
    }

    @Test fun playlistKeepsOriginalOrderAndMultipleAuthors() {
        val first = entry("1NnJYU17ulc", "invalid")
        val second = entry(movie.id, "2026-12-10T00:00:00Z", "UCX6OQ3DkcsbYNE6H8uQQuVA")
        val result = parseFeed(list, feed(first + second))
        assertEquals(Kind.PLAYLIST, result.owner.kind)
        assertEquals(listOf("1NnJYU17ulc", movie.id), result.entries.map { it.id })
        assertEquals(0L, result.entries.first().published)
        assertEquals(result.entries.first().thumb, result.owner.thumb)
    }

    @Test fun emptyFeedIsDifferentFromMalformedOrUnsafeContent() {
        assertTrue(parseFeed(channel, feed("")).entries.isEmpty())
        assertThrows(IOException::class.java) { parseFeed(channel, "<html><title>Error</title></html>") }
        assertThrows(IOException::class.java) { parseFeed(channel, "<!DOCTYPE feed>" + feed("")) }
    }

    @Test fun embedRequiresActualTitleAndDoesNotInventChannelId() {
        assertFalse(checkNotNull(parseEmbed("1NnJYU17ulc", """{"title":"Recording"}""")).live)
        assertNull(parseEmbed(movie.id, """{"type":"video"}"""))
        val row = parseEmbed("3EuPOpmeric", """{"title":"Test","author_name":"NASA"}""")!!
        assertEquals("NASA", row.author)
        assertTrue(row.channelId.isEmpty())
        assertFalse(row.live)
    }

    @Test fun typingDoesNotAdvertiseExpiredBroadcasts() = runBlocking {
        val suggestions = Catalog.search("NASA",confirmed=false)
        assertTrue(suggestions.any { it.kind == Kind.CHANNEL && it.id == nasa.channelId })
        assertFalse(suggestions.any { it.live || it.id == nasa.id })
        assertFalse(featured.any { it.live })
    }

    @Test fun sharedLinksRejectUserInfoAndSupportLiveShortsAndWatch() {
        assertEquals(movie, resource("https://youtube.com/live/${movie.id}?si=xyz"))
        assertEquals(movie, resource("https://www.youtube.com/shorts/${movie.id}?feature=share"))
        assertEquals(movie, resource("https://music.youtube.com/watch?v=${movie.id}&list=${list.id}"))
        assertNull(resource("https://example.org@www.youtube.com/watch?v=${movie.id}"))
    }
}
