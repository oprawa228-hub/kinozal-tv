package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class ReleaseContentTest {
    @Test fun restoredOrderDropsDebugPageAndPreservesCustomOrder() {
        val saved = "TEST,SHORTS,TEST,LIBRARY,UNKNOWN,SHORTS,HOME"
        val release = listOf(Page.SHORTS, Page.LIBRARY, Page.SUBS)
        assertEquals(release, restoreSectionOrder(saved, editableSections(false)))
        assertEquals(listOf(Page.TEST) + release, restoreSectionOrder(saved, editableSections(true)))
        assertEquals(BuildConfig.DEBUG && BuildConfig.LOCAL_SAMPLES, Page.TEST in editable)
        assertEquals(BuildConfig.DEBUG && BuildConfig.LOCAL_SAMPLES, Page.TEST in restoreSectionOrder(saved))
    }

    @Test fun releaseRestoresOnlyYouTubeEvenIfMediaAndVideoShareAnId() {
        val mirror = controls.first { !it.youtube && it.stream.isNotEmpty() && it.id.length == 11 }
        val video = beast.copy(id = mirror.id)
        val channel = nasa.channel()!!
        val saved = listOf(iceland, mirror, video, channel, games)
        val raw = encodeFilms(saved)
        val release = listOf(video, channel, games)
        assertEquals(release, decodeFilms(raw, emptyList()))
        assertEquals(saved, decodeFilms(raw, controls))
        assertEquals(if (BuildConfig.DEBUG && BuildConfig.LOCAL_SAMPLES) saved else release, decodeFilms(raw, playerChecks))
    }

    @Test fun previewUsesSelectedVideoOrPreferredChannelAndKeepsLiveSpecificCovers() {
        val feed = listOf(nasa, games, beast)
        assertEquals(beast, previewCover(Setting.CLOCK, feed, null, beast.channelId))
        assertEquals(google, previewCover(Setting.RESUME, feed, google, beast.channelId))
        assertEquals(nasa, previewCover(Setting.CHAT, feed, null, games.channelId))
        assertEquals(games, previewCover(Setting.TIMEOUT, feed, null, nasa.channelId))
        assertNull(previewCover(Setting.CLOCK, emptyList(), null, null))
        assertNull(previewCover(Setting.RECORD, feed, null, games.channelId))
    }

    @Test fun profileSwitchAndSyntheticMarkersNeverUseRealHistoryCovers() {
        listOf(Setting.PROFILE, Setting.SKIP, Setting.MARKS, Setting.CLEAR_VIEWS).forEach {
            assertNull(previewCover(it, featured, beast, nasa.channelId))
        }
    }
}
