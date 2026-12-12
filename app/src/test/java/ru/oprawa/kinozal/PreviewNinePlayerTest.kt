package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.Page
import java.io.IOException

class PreviewNinePlayerTest {
    private val portrait = "https://yt3.ggpht.com/portrait"
    private fun remark(id: String) = Remark(id,"A","Text",0,"",1)

    @Test fun playerOwnerReusesTheKnownPortraitWithoutRequestingMetadata() = runBlocking {
        val film = beast.copy(authorThumb = portrait)
        val owner = playerChannel(playerByline(film) { throw AssertionError("Already supplied") })
        assertEquals(Kind.CHANNEL,owner?.kind)
        assertEquals(film.channelId,owner?.id)
        assertEquals(film.author,owner?.title)
        assertEquals(portrait,owner?.thumb)
        assertNull(playerChannel(film.copy(channelId="not-a-channel")))
        assertNull(playerChannel(film.copy(youtube=false)))
        assertNull(playerChannel(requireNotNull(owner)))
    }

    @Test fun aMissingOwnerCanBeResolvedWithoutChangingTheVideoOrNavigationTarget() = runBlocking {
        val owner = JSONObject("""{"title":{"simpleText":"NASA"},
            "navigationEndpoint":{"browseEndpoint":{"browseId":"${nasa.channelId}"}},
            "thumbnail":{"thumbnails":[{"url":"$portrait"}]}}""")
        val data = JSONObject("""{"results":{"results":{"contents":[{"itemSectionRenderer":{"contents":[
          {"videoMetadataRenderer":{"owner":{"videoOwnerRenderer":$owner}}}
        ]}}]}}}""")
        val missing = nasa.copy(author = "",channelId = "")
        val details = playerByline(missing) { assertEquals(nasa.id,it); data }
        assertEquals(nasa.key,details.key)
        assertEquals(nasa.channelId,playerChannel(details)?.id)
        assertEquals(portrait,playerChannel(details)?.thumb)
        assertEquals(beast,playerByline(beast) { data })
        assertEquals(nasa,playerByline(nasa) { throw IOException() })
    }

    @Test fun fallbackOwnerRequestRespectsPlaybackCancellation() {
        assertThrows(CancellationException::class.java) {
            runBlocking { playerByline(google) { throw CancellationException() } }
        }
    }

    @Test fun automaticRussianVoiceDoesNotOverrideExplicitLanguageOrEnableCaptions() {
        val values = mutableMapOf<String,String>()
        val preferences = TrackPreferences(values::get) { key,tag ->
            if (tag == null) values.remove(key) else values[key] = tag
        }
        assertEquals("ru",preferences.defaults().preferredAudio)
        assertNull(preferences.defaults().captions)
        assertTrue(values.isEmpty())
        preferences.rememberChoice(NativeAction.AUDIO,NativeOption("English",false,languageTag="en-US"))
        assertEquals("en-US",preferences.defaults().preferredAudio)
        preferences.rollback()
        assertEquals("ru",preferences.defaults().preferredAudio)
    }

    @Test fun labelOnlyDubCanBeMatchedButNeverOverrulesAnActiveLanguageOrSelectsCommentary() {
        val english = NativeLanguageTrack("en","English",selected=true)
        val russian = NativeLanguageTrack("und","Russian (auto-dubbed)")
        val comments = NativeLanguageTrack(null,"Russian (commentary)")
        fun options(vararg rows: NativeLanguageTrack) = languageOptions(NativeAction.AUDIO,rows.toList())
        val rows = options(english,comments,russian)
        assertEquals("Автодубляж",inferredVoice(rows,"ru")?.detail)
        assertNull(inferredVoice(rows,"en"))
        assertNull(inferredVoice(options(english,comments),"ru"))
        assertNull(inferredVoice(options(english.copy(selected=false),russian.copy(selected=true)),"ru"))
    }

    @Test fun readingPauseDoesNotStartStoppedVideosOrOverrideTransportAndBackground() {
        val pause = ReadingPause()
        assertFalse(pause.enter(false,true,false))
        assertFalse(pause.leave(false))
        assertFalse(pause.enter(true,false,false))
        assertFalse(pause.leave(false))
        assertFalse(pause.enter(true,true,true))
        assertFalse(pause.leave(false))
        assertTrue(pause.enter(true,true,false))
        pause.cancel()
        assertFalse(pause.leave(false))
        assertTrue(pause.enter(true,true,false))
        assertFalse(pause.leave(true))
        assertTrue(pause.enter(true,true,false))
        assertTrue(pause.leave(false))
        assertFalse(pause.leave(false))
    }

    @Test fun readingOmitsDuplicateTitleAndShowsChaptersOnlyOnce() {
        val chapters = listOf(NativeChapter(0,"Начало"),NativeChapter(61000,"Дальше"))
        val body = "Описание\n\n0:00 Начало\n1:01 Дальше"
        assertEquals(body,descriptionForReading("Видео","Видео\n\n$body",chapters))
        val added = descriptionForReading("Видео","Описание",chapters)
        assertEquals(chapters,parseChapters(added,120000))
        assertEquals("Видеоролик",descriptionForReading("Видео","Видеоролик",emptyList()))
    }

    @Test fun returningFromRepliesRestoresExpandedTextAndEachOrderHasItsOwnPosition() {
        val reader = DiscussionReader(false)
        reader.shown.seed(listOf(remark("1"),remark("2")))
        reader.shown.move(1)
        reader.shown.expanded = true
        reader.shown.offset = 218
        reader.replies()
        assertEquals("2",reader.parent?.id)
        reader.shown.seed(listOf(remark("A"),remark("B")))
        reader.shown.move(1)
        reader.returnToThread()
        assertEquals("2",reader.shown.current?.id)
        assertTrue(reader.shown.expanded)
        assertEquals(218,reader.shown.offset)
        reader.choose(1,true)
        reader.shown.seed(listOf(remark("2"),remark("1")))
        reader.replies()
        assertNull(reader.shown.current)
        reader.choose(0,true)
        assertEquals("2",reader.shown.current?.id)
        reader.replies()
        assertEquals("B",reader.shown.current?.id)
        assertNull(DiscussionReader(false).shown.current)
    }

    @Test fun prefetchDoesNotStealFocusAndRapidDownMovesExactlyOnceAcrossPageBoundaries() = runBlocking {
        val list = DiscussionList()
        list.load(true,false) { DiscussionPage(listOf(remark("A"),remark("B")),PeerOffset(2)) }
        list.prefetch()
        assertTrue(list.busy)
        assertEquals("A",list.current?.id)
        list.load(true,false) { DiscussionPage(listOf(remark("B"),remark("C")),PeerOffset(3)) }
        assertEquals("A",list.current?.id)
        list.move(1)
        list.move(1)
        list.prefetch()
        list.move(1)
        list.move(1)
        assertEquals("C",list.current?.id)
        list.load(true,false) { DiscussionPage(listOf(remark("C"),remark("D"),remark("E"))) }
        assertEquals("D",list.current?.id)
        assertEquals(listOf("A","B","C","D","E"),list.rows.map { it.id })
        assertTrue(list.complete)
    }

    @Test fun failingPrefetchLeavesTextVisibleAndRetryKeepsOriginalCursor() = runBlocking {
        val list = DiscussionList()
        list.load(true,false) { DiscussionPage(listOf(remark("A")),PeerOffset(1)) }
        list.prefetch()
        list.load(true,false) { throw IOException() }
        assertNull(list.error)
        assertEquals("A",list.current?.id)
        list.move(1)
        list.load(true,false) { throw IOException() }
        assertNotNull(list.error)
        list.retry()
        list.load(true,false) { token ->
            assertEquals(PeerOffset(1),token)
            DiscussionPage(listOf(remark("B")))
        }
        assertEquals("B",list.current?.id)
        assertNull(list.error)
    }

    @Test fun emptyClosedAndFailedThreadsAreDifferent() = runBlocking {
        val empty = DiscussionList()
        empty.load(true,false) { DiscussionPage(emptyList()) }
        assertTrue(empty.complete)
        assertNull(empty.current)
        val disabled = DiscussionList()
        disabled.load(false,false) { throw CommentsClosed() }
        assertTrue(disabled.closed)
        assertNull(disabled.error)
        val failed = DiscussionList()
        failed.load(false,false) { throw IOException() }
        assertFalse(failed.closed)
        assertNotNull(failed.error)
    }

    @Test fun continuationLoopStopsEvenWhenExtractorRecreatesTokens() = runBlocking {
        fun cursor(id: String) = PublicDiscussionCursor(Page("https://example.org/$id"))
        var calls = 0
        val page = readDiscussionBatch(emptyList(),cursor("a")) {
            calls++
            DiscussionPage(emptyList(),cursor(if (calls == 1) "b" else "a"))
        }
        assertEquals(2,calls)
        assertNull(page.next)
    }
}
