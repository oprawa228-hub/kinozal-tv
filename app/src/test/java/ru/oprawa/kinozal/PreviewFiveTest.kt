package ru.oprawa.kinozal

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PreviewFiveTest {
    @Test fun bearerTargetsRemainFirstPartyAndReadOnly() {
        for (path in listOf("browse","account/account_menu","account/accounts_list","guide")) {
            assertEquals("https://www.youtube.com/youtubei/v1/$path",accountTarget(path))
        }
        for (path in listOf("next","player","subscription/subscribe","search","browse?x","../browse",
            "account/account_menu#","//example.org","https://www.youtube.com/youtubei/v1/browse")) {
            assertThrows(IllegalArgumentException::class.java) { accountTarget(path) }
        }
        val body = accountBody(JSONObject().put("browseId","FEsubscriptions"),web=true)
        assertEquals("MY_SUBS_SETTINGS_STATE_LAYOUT_FORMAT_LIST",body.getString("subscriptionSettingsState"))
        assertEquals("WEB",body.getJSONObject("context").getJSONObject("client").getString("clientName"))
        assertFalse(accountBody(JSONObject().put("continuation","x")).has("subscriptionSettingsState"))
    }

    @Test fun mixedHomeKeepsChannelsAndPlaylistsWithoutTurningThemIntoTheHero() = runBlocking {
        val playlist = Film("PLBCF2DAC6FFB574DE","Истории","Google",kind=Kind.PLAYLIST)
        val rows = listOf(nasa.channel()!!,playlist,google,beast)
        val p = nextAccountPage(null,home=true) { cursor ->
            if(cursor==null) AccountPage(rows.take(2),"more") else AccountPage(rows.drop(2))
        }
        assertEquals(rows,p.items)
        assertEquals(google,accountHero(p.items))
        assertEquals(listOf(beast),forPlayback(google,p.items))
    }

    @Test fun publicOwnerDataCannotReplaceAnUnrelatedChannel() {
        val owner = JSONObject("""{"title":{"runs":[{"text":"NASA"}]},
            "navigationEndpoint":{"browseEndpoint":{"browseId":"${nasa.channelId}"}},
            "thumbnail":{"thumbnails":[{"url":"https://yt3.ggpht.com/example"}]}}""")
        val response = JSONObject("""{"results":{"results":{"contents":[{"itemSectionRenderer":{"contents":[
          {"videoMetadataRenderer":{"dateText":{"simpleText":"2 дн. назад"},"owner":{"videoOwnerRenderer":$owner}}}
        ]}}]}}}""")
        val video = nasa.copy(author="",channelId="")
        val updated = completeByline(video,response)
        assertEquals(nasa.channelId,updated.channelId)
        assertEquals("NASA",updated.author)
        assertEquals("https://yt3.ggpht.com/example",updated.channel()?.thumb)
        assertEquals("2 дн. назад",updated.publishedText)
        assertEquals(beast,completeByline(beast,response))
        assertEquals(updated,decodeFilms(encodeFilms(listOf(updated))).single())
    }

    @Test fun watchPivotExcludesCurrentAndMalformedItems() {
        val data = JSONObject("""{"pivot":{"sectionListRenderer":{"contents":[{"shelfRenderer":{
            "content":{"horizontalListRenderer":{"items":[
                {"videoRenderer":{"videoId":"${beast.id}","title":{"simpleText":"Текущее"}}},
                {"videoRenderer":{"videoId":"${google.id}","title":{"simpleText":"Следующее"}}},
                {"videoRenderer":{"videoId":"invalid","title":{"simpleText":"Ошибка"}}}
            ]}}
        }}]}}}""")
        assertEquals(google.id,forPlayback(beast,relatedCards(data)).single().id)
        assertTrue(relatedCards(JSONObject()).isEmpty())
    }
    @Test fun suggestionsRespectServerCardsAndKeepTheFirstScreenStable() {
        val rows = (1..18).map { google.copy(id = "video-$it") }
        val channel = nasa.channel()!!
        val list = Film("PLBCF2DAC6FFB574DE","Истории","Google",kind=Kind.PLAYLIST)
        val mixed = withDiscovery(rows,listOf(channel,list))
        assertEquals(rows.take(6),mixed.take(6))
        assertEquals(channel,mixed[7])
        assertEquals(list,mixed[13])
        assertEquals(mixed,withDiscovery(mixed,listOf(channel,list)))
        assertEquals(emptyList<Film>(),withDiscovery(emptyList(),listOf(channel,list)))
    }
}
