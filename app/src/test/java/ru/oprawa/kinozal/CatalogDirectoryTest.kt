package ru.oprawa.kinozal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogDirectoryTest {
    @Test fun bilingualLookupChecksIdsAndPreservesPrefixPriority() {
        val source = ChannelDirectory.read(sequenceOf(
            "UCdKuE7a2QZeHPhDntXVZ91w\tДмитрий Куплинов\tDmitry Kuplinov",
            "UCdKuE7a2QZeHPhDntXVZ91w\tДубль",
            "UC4tlrTXCBw6NPZ9nCA3_s9w\tКинопоиск\tKinopoisk",
            "incorrect\tКанал"))
        assertEquals(2, source.size)
        assertEquals("Кинопоиск", ChannelDirectory.ranked("к",source).first().title)
        assertEquals("Дмитрий Куплинов", ChannelDirectory.ranked("kuplinov",source).single().title)
        assertEquals("Кинопоиск", ChannelDirectory.ranked("kino",source).single().title)
        assertTrue(ChannelDirectory.ranked("несуществующий", source).isEmpty())
    }

    @Test fun channelLinksAcceptValidHandlesAndRejectForeignHosts() {
        assertEquals("@NASA", channelHandle("https://www.youtube.com/@NASA/videos?ref=123"))
        assertEquals("@YouTube", channelHandle("@YouTube"))
        assertEquals("@Наука", channelHandle("youtube.com/@Наука"))
        assertNull(channelHandle("https://not-youtube.com/@NASA"))
        assertNull(channelHandle("https://example.com@youtube.com/@NASA"))
        assertNull(channelHandle("https://youtube.com/@NASA%2Fhome"))
    }

    @Test fun articleLinksResolveOnlyValidatedIdentifiersInArticleOrder() {
        val data = JSONObject("""{"query":{"pages":[
          {"index":2,"pageprops":{"wikibase_item":"Q1"},"extlinks":[
              {"url":"https://www.youtube.com/watch?v=0e3GPea1Tyg"},{"url":"https://example.net/watch?v=0e3GPea1Tyg"}]},
          {"index":1,"pageprops":{"wikibase_item":"Q23548"},"extlinks":[
              {"url":"https://www.youtube.com/channel/UCLA_DiR1FfKNvjuUpBHmylQ"},
              {"url":"https://www.youtube.com/playlist?list=PLBCF2DAC6FFB574DE"}]},
          {"index":3,"pageprops":{"wikibase_item":"invalid"}}]}}""")
        val results = wikipediaHits(data, false)
        assertEquals(listOf("Q23548","Q1"), results.ids)
        assertEquals(listOf(Kind.CHANNEL,Kind.PLAYLIST,Kind.VIDEO), results.links.map { it.kind })
        assertEquals(Kind.CHANNEL, wikipediaHits(data,true).links.single().kind)
    }

    @Test fun onlyClaimsForRequestedEntitiesAndKindsAreUsed() {
        fun row(q: String, p: String, id: String) = JSONObject(
            """{"item":{"value":"http://www.wikidata.org/entity/$q"},"prop":{"value":"http://www.wikidata.org/prop/direct/$p"},"id":{"value":"$id"}}""")
        val claims = listOf(row("Q1","P2397",nasa.channelId), row("Q2","P1651",beast.id),
            row("Q3","P2397",lofi.channelId), row("Q1","P2397","invalid"), row("Q1","P2397",nasa.channelId))
        assertEquals(listOf(beast.id,nasa.channelId), parseClaims(listOf("Q2","Q1"),claims,false).map { it.id })
        assertEquals(nasa.channelId, parseClaims(listOf("Q2","Q1"),claims,true).single().id)
    }

    @Test fun onlyCanonicalUploaderLinksEstablishChannelOwnershipInEmbed() {
        val id = "Lbnb_HZP9io"
        fun parse(url: String) = parseEmbed(id, """{"title":"Test","author_name":"NASA","author_url":"$url"}""")!!
        assertEquals(nasa.channelId, parse("https://www.youtube.com/channel/${nasa.channelId}").channelId)
        assertTrue(parse("https://www.youtube.com/@NASA").channelId.isEmpty())
        assertTrue(parse("https://example.net/channel/${nasa.channelId}").channelId.isEmpty())
    }
}
