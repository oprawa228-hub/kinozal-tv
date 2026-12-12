package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.Page as TubePage
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.localization.DateWrapper
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.ContentAvailability
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.time.Instant

class ChannelSourceTest {
    private val owner = nasa.channel()!!
    private val address = "https://www.youtube.com/channel/${owner.id}"
    private val picture = "https://yt3.ggpht.com/image"
    private val playlistId = "PLBCF2DAC6FFB574DE"
    private val uploaded = Instant.parse("2026-03-19T10:00:00Z")
    private val cursorUrl = "https://www.youtube.com/youtubei/v1/browse"

    private fun tab(kind: String, id: String = owner.id) =
        ListLinkHandler(address,address,id,listOf(kind),"")

    private fun info(vararg handles: ListLinkHandler) =
        ChannelInfo(0,owner.id,address,address,"NASA").apply { tabs = handles.toList() }

    private fun image(url: String, size: Int) = Image(url,size,size,Image.ResolutionLevel.HIGH)
    private fun video(film: Film, type: StreamType = StreamType.VIDEO_STREAM) =
        StreamInfoItem(0,"https://www.youtube.com/watch?v=${film.id}",film.title,type).apply {
            uploaderUrl = address
            uploadDate = DateWrapper(uploaded)
            textualUploadDate = "5 дней назад"
            duration = 654L
        }

    @Test fun onlyAvailableTabsAreExposedAndOriginalHandlersArePreserved() {
        val videos = tab(ChannelTabs.VIDEOS)
        val live = tab(ChannelTabs.LIVESTREAMS)
        val lists = tab(ChannelTabs.PLAYLISTS)
        val data = info(lists,tab(ChannelTabs.CHANNELS),live,videos,tab(ChannelTabs.VIDEOS),
            tab(ChannelTabs.SHORTS,beast.channelId))
        data.avatars = listOf(image(picture,100))
        data.banners = listOf(image("https://example.test/invalid",4000),image("$picture-small",60),
            image("$picture-wide",1200))
        data.description = "Описание"
        val catalog = data.channelCatalog(owner)
        assertEquals(listOf(ChannelSection.VIDEOS,ChannelSection.LIVE,ChannelSection.PLAYLISTS),catalog.sections)
        assertSame(videos,catalog.handler(ChannelSection.VIDEOS,null))
        assertSame(live,catalog.handler(ChannelSection.LIVE,null))
        assertEquals("$picture-wide",catalog.banner)
        assertEquals(picture,catalog.owner.thumb)
        assertEquals("Описание",catalog.owner.info)
        assertThrows(IOException::class.java) { catalog.handler(ChannelSection.SHORTS,null) }
        assertThrows(IOException::class.java) { data.channelCatalog(beast.channel()!!) }
        assertThrows(IOException::class.java) { info(tab(ChannelTabs.CHANNELS)).channelCatalog(owner) }
    }

    @Test fun videoMetadataPreservesDateAndOwnerWhileExcludingOtherChannelsAndPaidRows() {
        val catalog = info(tab(ChannelTabs.VIDEOS)).channelCatalog(owner.copy(thumb=picture))
        val clip = video(google)
        val wrongAuthor = video(beast).apply { uploaderUrl = "https://www.youtube.com/channel/${beast.channelId}" }
        val paid = video(lofi).apply { contentAvailability = ContentAvailability.PAID }
        val short = video(games).apply { isShortFormContent = true }
        val batch = catalog.batch(ChannelSection.VIDEOS,listOf(clip,wrongAuthor,paid,short,clip),
            null,listOf(IOException("partial metadata")))
        val item = batch.items.single()
        assertEquals(google.id,item.id)
        assertEquals(owner.id,item.channelId)
        assertEquals("NASA",item.author)
        assertEquals(picture,item.authorThumb)
        assertEquals(uploaded.toEpochMilli(),item.published)
        assertEquals("5 дней назад",item.publishedText)
        assertEquals(654000L,item.length)
        assertNull(batch.next)
    }

    @Test fun broadcastsRemainDistinctFromRecordingsAndShortsUseTheTabType() {
        val catalog = info(tab(ChannelTabs.LIVESTREAMS),tab(ChannelTabs.SHORTS)).channelCatalog(owner)
        val active = video(lofi,StreamType.LIVE_STREAM)
        val archive = video(games,StreamType.POST_LIVE_STREAM)
        val next = video(nasa).apply { contentAvailability = ContentAvailability.UPCOMING }
        val live = catalog.batch(ChannelSection.LIVE,listOf(active,archive,next),null,emptyList())
        assertEquals(listOf(lofi.id,games.id,nasa.id),live.items.map { it.id })
        assertTrue(live.items.first().live)
        assertEquals(0L,live.items.first().length)
        val recording = live.items[1]
        assertFalse(recording.live)
        assertTrue(recording.replay)
        assertEquals(654000L,recording.length)
        val scheduled = live.items.last()
        assertFalse(scheduled.live || scheduled.replay)
        assertEquals(0L,scheduled.length)
        assertEquals(uploaded.toEpochMilli(),scheduled.scheduledAt)
        val shorts = catalog.batch(ChannelSection.SHORTS,listOf(video(beast),active,archive,next),null,emptyList())
        assertTrue(shorts.items.single().short)
        assertEquals(beast.id,shorts.items.single().id)
    }

    @Test fun playlistTabRejectsMixesOtherCreatorsAndVideoResults() {
        val catalog = info(tab(ChannelTabs.PLAYLISTS)).channelCatalog(owner)
        fun playlist(id: String) = PlaylistInfoItem(0,"https://www.youtube.com/playlist?list=$id","Космос").apply {
            playlistType = PlaylistInfo.PlaylistType.NORMAL
            thumbnails = listOf(image(picture,320))
        }
        val valid = playlist(playlistId)
        val mix = playlist(playlistId + "a").apply { playlistType = PlaylistInfo.PlaylistType.MIX_CHANNEL }
        val other = playlist(playlistId + "b").apply { uploaderUrl = "https://www.youtube.com/channel/${lofi.channelId}" }
        val result = catalog.batch(ChannelSection.PLAYLISTS,listOf(valid,mix,other,video(nasa),valid),
            null,emptyList()).items.single()
        assertEquals(playlistId,result.id)
        assertEquals(Kind.PLAYLIST,result.kind)
        assertEquals(owner.id,result.channelId)
        assertEquals(picture,result.thumb)
    }

    @Test fun paginationIsBoundToOneDirectoryAndOnlyActualRepeatsAreStopped() {
        val handle = tab(ChannelTabs.VIDEOS)
        val source = info(handle,tab(ChannelTabs.SHORTS))
        val catalog = source.channelCatalog(owner)
        val first = TubePage(cursorUrl,byteArrayOf(1))
        val second = TubePage(cursorUrl,byteArrayOf(2))
        val page = catalog.batch(ChannelSection.VIDEOS,emptyList(),first,emptyList())
        assertSame(first,page.next)
        assertSame(handle,catalog.handler(ChannelSection.VIDEOS,page.next))
        assertThrows(IOException::class.java) { catalog.handler(ChannelSection.SHORTS,first) }
        assertThrows(IOException::class.java) { source.channelCatalog(owner).handler(ChannelSection.VIDEOS,first) }
        assertSame(second,catalog.batch(ChannelSection.VIDEOS,emptyList(),second,emptyList(),first).next)
        assertNull(catalog.batch(ChannelSection.VIDEOS,emptyList(),TubePage(cursorUrl,byteArrayOf(2)),
            emptyList(),second).next)
    }

    @Test fun emptyResponseIsNotAProviderFailureOrCancellation() {
        val catalog = info(tab(ChannelTabs.VIDEOS)).channelCatalog(owner)
        assertTrue(catalog.batch(ChannelSection.VIDEOS,emptyList(),null,emptyList()).items.isEmpty())
        val failure = assertThrows(IOException::class.java) {
            catalog.batch(ChannelSection.VIDEOS,emptyList(),null,listOf(IOException("private details")))
        }
        assertFalse(failure.message.orEmpty().contains("private"))
        assertThrows(CancellationException::class.java) {
            catalog.batch(ChannelSection.VIDEOS,listOf(video(beast)),null,listOf(CancellationException()))
        }
    }
}
