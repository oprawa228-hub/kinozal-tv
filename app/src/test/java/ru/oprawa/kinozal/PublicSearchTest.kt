package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.URI

class PublicSearchTest {
    private val video = """{"videoRenderer":{"videoId":"lo9V3gkyyj4","title":{"runs":[{"text":"Мосты "},{"text":"края"}]},
        "lengthText":{"simpleText":"49:58"},"ownerText":{"runs":[{"text":"Пример",
        "navigationEndpoint":{"browseEndpoint":{"browseId":"UC_FsCSoE2yKF7rdQKq9dEIQ"}}}]}}}"""
    private val live = """{"videoRenderer":{"videoId":"zY-ep8L9KGQ","title":{"simpleText":"NASA"},
        "badges":[{"metadataBadgeRenderer":{"style":"BADGE_STYLE_TYPE_LIVE_NOW"}}],
        "lengthText":{"simpleText":"01:12:34"}}}"""
    private val channel = """{"channelRenderer":{"channelId":"UCLA_DiR1FfKNvjuUpBHmylQ",
        "title":{"simpleText":"NASA"},"thumbnail":{"thumbnails":[{"url":"//yt3.ggpht.com/image"}]},
        "subscriberCountText":{"simpleText":"@NASA"}}}"""
    private val clip = """{"gridShelfViewModel":{"contents":[{"shortsLockupViewModel":{
        "onTap":{"innertubeCommand":{"reelWatchEndpoint":{"videoId":"WjtwBazTEw0"}}},
        "overlayMetadata":{"primaryText":{"content":"Короткий ролик"}}}}]}}"""
    private val playlist = """{"lockupViewModel":{"contentId":"PLCRqj4jDCIYlaZBTUCrK2xq65quwfPEXE",
        "contentType":"LOCKUP_CONTENT_TYPE_COURSE","metadata":{"lockupMetadataViewModel":{
        "title":{"content":"Математика"},"metadata":{"contentMetadataViewModel":{"metadataRows":[
        {"metadataParts":[{"text":{"content":"Учитель","commandRuns":[{"onTap":{
        "innertubeCommand":{"browseEndpoint":{"browseId":"UC_FsCSoE2yKF7rdQKq9dEIQ"}}}}]}}]}]}}}}}}"""

    private fun page(items: String) = initialResults(
        """{"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{
        "contents":[{"itemSectionRenderer":{"contents":[$items]}}]}}}}};""")

    @Test fun normalizedQueryIsEncodedAndCannotChangeTheDestination() {
        val link = URI(publicSearchAddress(" Приморье & sp=? ", false, null))
        assertEquals("www.youtube.com",link.host)
        assertEquals("/results",link.path)
        assertEquals(2,link.rawQuery.split('&').size)
        assertTrue(link.rawQuery.contains("%26"))
        assertTrue(publicSearchAddress("NASA",true,null).contains("&sp="))
        assertThrows(IllegalArgumentException::class.java) {
            publicSearchAddress("NASA",false,"https://invalid.example/path")
        }
    }

    @Test fun publicPageReadsOnlySupportedResultsAndKeepsChannelIds() {
        val ad = """{"adSlotRenderer":{"contents":[$live]}}"""
        val all = parsePublicSearch(page("$ad,$clip,$video,$channel,$playlist,$video"),false)
        assertEquals(listOf(Kind.VIDEO,Kind.CHANNEL,Kind.PLAYLIST,Kind.VIDEO),all.map { it.kind })
        assertEquals("Мосты края",all[0].title)
        assertEquals(2998000L,all.first().length)
        assertEquals("UC_FsCSoE2yKF7rdQKq9dEIQ",all.first().channelId)
        assertEquals("https://yt3.ggpht.com/image",all[1].thumb)
        assertEquals("Учитель",all[2].author)
        assertEquals(all.first().channelId,all[2].channelId)
        assertTrue(all.last().short)
        assertEquals("WjtwBazTEw0",all.last().id)
        assertTrue(all.none { it.live })
    }

    @Test fun liveUsesBadgeRatherThanTitleOrUnknownDuration() {
        val normal = video.replace("Мосты ","LIVE ").replace("49:58","")
        val list = parsePublicSearch(page("$live,$normal"),false)
        assertTrue(list.first().live)
        assertEquals(0L,list.first().length)
        assertFalse(list.last().live)
        assertEquals(0L,list.last().length)
    }

    @Test fun channelsOnlyRemovesVideosAndDuplicateIds() {
        val list = parsePublicSearch(page("$clip,$video,$channel,$playlist,$channel"),true)
        assertEquals("@NASA",list.single().author)
        assertEquals(Kind.CHANNEL,list.single().kind)
    }

    @Test fun validEmptyResultIsDifferentFromConsentOrFormatFailure() {
        val empty = page("""{"messageRenderer":{"text":{"simpleText":"Пусто"}}}""")
        assertTrue(parsePublicSearch(empty,false).isEmpty())
        assertThrows(IOException::class.java) { initialResults("<html>Проверка</html>") }
        assertThrows(IOException::class.java) { parsePublicSearch(JSONObject(),false) }
        assertThrows(IOException::class.java) { parsePublicSearch(page("""{"newFormat":{}}"""),false) }
    }

    @Test fun invalidDurationAndBadIdsAreNeverInterpretedAsValidResults() {
        assertEquals(3723000L,publicDuration("1:02:03"))
        assertEquals(0L,publicDuration("9:68"))
        assertEquals(0L,publicDuration("2h 4m"))
        assertEquals(0L,publicDuration("-1:15"))
        val invalid = video.replace("lo9V3gkyyj4","not-an-id")
        assertEquals(1,parsePublicSearch(page("$invalid,$live"),false).size)
    }

    @Test fun scopedQueryExcludesOtherAuthors() {
        val contents = JSONObject("""{"twoColumnBrowseResultsRenderer":{"tabs":[
          {"expandableTabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"itemSectionRenderer":{"contents":[$video,$live,$playlist]}}]}}}}]}}""")
        val rows = parsePublicSearch(contents,false,nasa.channelId)
        assertEquals(nasa.id,rows.single().id)
        assertEquals(nasa.channelId,rows.single().channelId)
    }

    @Test fun publicFailureShowsOneNoticeAndNeverExposesPayload() = runBlocking {
        val notices = mutableListOf<String>()
        val failed = publicOrLimited({ notices += it }) { throw IOException("private details") }
        assertNull(failed)
        assertTrue(notices.single().contains("ограниченный каталог"))
        assertFalse(notices.single().contains("private details"))
        assertEquals(emptyList<Film>(),publicOrLimited({ fail() }) { emptyList() })
    }

    @Test fun canceledSearchDoesNotNotifyOrSwitchProviders() {
        assertThrows(CancellationException::class.java) {
            runBlocking { publicOrLimited({ fail() }) { throw CancellationException() } }
        }
    }
}
