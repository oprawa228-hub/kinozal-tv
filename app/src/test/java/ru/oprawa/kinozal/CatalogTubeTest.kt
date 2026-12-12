package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.localization.DateWrapper
import org.schabi.newpipe.extractor.stream.ContentAvailability
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.time.Instant

class CatalogTubeTest {
    private val id = "Lbnb_HZP9io"
    private val page = "https://www.youtube.com/watch?v=$id"
    private val owner = nasa.channel()!!
    private val row = Film(id, "Трансляция в записи", "NASA", length = 3767000, channelId = owner.id)

    private fun item(type: StreamType, link: String = page) = StreamInfoItem(0, link, row.title, type).apply {
        uploaderName = row.author
        uploaderUrl = "https://www.youtube.com/channel/${owner.id}"
        duration = 3767L
        uploadDate = DateWrapper(Instant.parse("2026-12-03T21:00:00Z"))
    }

    @Test fun channelTabUsesActualAuthorAndDurationAndRejectsMismatchedPosts() {
        val item = item(StreamType.VIDEO_STREAM)
        val result = item.catalogVideo(owner)!!
        assertEquals(id, result.id)
        assertEquals(row.length, result.length)
        assertEquals(row.channelId, result.channelId)
        assertEquals(Instant.parse("2026-12-03T21:00:00Z").toEpochMilli(), result.published)
        assertFalse(result.live)
        assertNull(item.catalogVideo(beast.channel()))
        item.uploaderUrl = ""
        assertEquals(owner.id, item.catalogVideo(owner)!!.channelId)
        assertTrue(item.catalogVideo()!!.channelId.isEmpty())
    }

    @Test fun streamTypesShortsAndRestrictedRowsAreKeptSeparate() {
        val live = item(StreamType.LIVE_STREAM)
        assertTrue(live.catalogVideo()!!.live)
        assertEquals(0L, live.catalogVideo()!!.length)
        assertFalse(item(StreamType.POST_LIVE_STREAM).catalogVideo()!!.live)
        assertTrue(item(StreamType.VIDEO_STREAM, "https://www.youtube.com/shorts/$id").catalogVideo()!!.short)
        assertNull(item(StreamType.VIDEO_STREAM, "https://other.example/watch?v=$id").catalogVideo())
        for (blocked in listOf(ContentAvailability.UPCOMING, ContentAvailability.PAID, ContentAvailability.MEMBERSHIP)) {
            live.contentAvailability = blocked
            assertNull(live.catalogVideo())
        }
    }

    @Test fun videoAddressAndBareIdResolveEvenWhenOembedIsUnavailable() = runBlocking {
        for (raw in listOf(page, id, "https://youtu.be/$id")) {
            val result = Catalog.directVideo(id, raw, { fail() }, { row }, { fail(); null })
            assertEquals(row, result)
            assertEquals(owner.id, result?.channel()?.id)
        }
        val fallback = Catalog.directVideo(id, page, { fail() }, { throw IOException() }, { row })
        assertEquals(row, fallback)
        val short = Catalog.directVideo(id, "https://youtube.com/shorts/$id", { fail() }, { row }, { null })
        assertTrue(short!!.short)
    }

    @Test fun missingMetadataOffersIdWithoutInventingAnAuthorOrLeakingProviderErrors() = runBlocking {
        val notices = mutableListOf<String>()
        val result = Catalog.directVideo(id, id, { notices += it }, { error("private URL") }, { null })!!
        assertEquals(id, result.id)
        assertTrue(result.author.isEmpty())
        assertNull(result.channel())
        assertTrue(notices.single().contains("ID"))
        assertFalse(notices.single().contains("private"))
        for (text in listOf("documentary", "Documentary")) {
            assertNull(Catalog.directVideo(text, text, { fail() }, { fail(); row }, { null }))
        }
    }

    @Test fun cancellationDoesNotStartOembedOrOfferUnverifiedId() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                Catalog.directVideo(id, page, { fail() }, { throw CancellationException() }, { fail(); null })
            }
        }
    }
}
