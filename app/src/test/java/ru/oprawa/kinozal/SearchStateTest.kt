package ru.oprawa.kinozal

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SearchStateTest {
    @Test fun fullSearchActionOnlyFollowsUnsubmittedTextOutsideAChannel() {
        val state = SearchState()
        assertFalse(state.offerFullSearch(false))
        state.change("NASA",confirmed=false)
        assertTrue(state.offerFullSearch(false))
        assertFalse(state.offerFullSearch(true))
        state.submit("NASA",null)
        assertFalse(state.offerFullSearch(false))
        assertFalse(checkNotNull(state.pending).delayed)
        state.change("NASA live",confirmed=false)
        assertTrue(state.offerFullSearch(false))
    }
    private val video = Film("v", "Видео", "Автор")
    private val channel = Film("c", "Автор", "@author", kind = Kind.CHANNEL)
    private val playlist = Film("p", "Подборка", "Автор", kind = Kind.PLAYLIST)

    @Test fun savesOnlyConfirmedNonBlankQueriesWithoutDuplicates() {
        val history = listOf("Озёра", "Космос", "Горы")
        assertSame(history, rememberQuery(history, " ", true))
        assertSame(history, rememberQuery(history, "Пауза", false))
        val next = rememberQuery(history, "  КОСМОС  ", true)
        assertEquals(listOf("КОСМОС", "Озёра", "Горы"), next)
    }

    @Test fun historyKeepsUnicodeAndLongPhrasesOnReloadAndCapsEntryCount() {
        val input = "Города России 2026 HD \"Москва\" ".repeat(5).trim()
        val queries = rememberQuery((1..100).map(Int::toString), input, true)
        val restored = readQueries(JSONArray(queries).toString())
        assertEquals(queries, restored)
        assertEquals(30, restored.size)
        assertEquals(input, restored.first())
        assertEquals("29", restored.last())
    }

    @Test fun toleratesMalformedHistory() {
        assertTrue(readQueries("bad").isEmpty())
        assertEquals(listOf("Москва"), readQueries("""[10,null," ","Москва","москва"]"""))
    }

    @Test fun accountModeCannotFocusGuestHistoryEvenIfThereWereSavedPhrases() {
        val state = SearchState()
        for (old in listOf(SearchFocus.QUERY, SearchFocus.REMOVE, SearchFocus.SAVE,
                SearchFocus.CLEAR, SearchFocus.CONFIRM)) {
            state.focus = old
            state.recent = 4
            state.hideHistory()
            assertEquals(0, state.recent)
            assertEquals(SearchFocus.MICROPHONE, state.focus)
            state.intoList(localHistory = false, hasRecent = false)
            assertEquals(SearchFocus.MICROPHONE, state.focus)
        }
        state.enterEditor()
        state.intoList(localHistory = false, hasRecent = false)
        assertEquals(SearchFocus.FIELD, state.focus)
    }

    @Test fun accountSessionRecordsOnlySubmittedQueriesAndSurvivesReopeningSearch() {
        val session = SearchSession()
        val first = SearchState()
        first.change("набираю", confirmed = false)
        first.complete(first.pending!!, false, listOf(video))
        first.enterEditor()
        assertTrue(session.phrases.isEmpty())
        first.submit("  Леса  ", session)
        val second = SearchState()
        second.submit(spokenQuery(true, listOf("Озёра"))!!, session)
        second.submit("ЛЕСА", session)
        second.submit("   ", session)
        assertEquals(listOf("ЛЕСА", "Озёра"), session.phrases)
        assertFalse(session.toString().contains("Озёра"))
    }

    @Test fun newLoginChannelAndGuestSearchCannotInheritAccountSession() {
        val first = SearchSession()
        SearchState().submit("Старый канал", first)
        val next = SearchSession()
        assertTrue(next.withYouTube(emptyList()).isEmpty())
        SearchState().submit("Свой канал", next)
        SearchState().submit("Гость или фильтр на канале", null)
        assertEquals(listOf("Свой канал"), next.phrases)
        assertEquals(listOf("Старый канал"), first.phrases)
    }

    @Test fun lateYouTubeRowsKeepTheFocusedSessionPhraseAndOnlyAppendDistinctSearches() {
        val session = SearchSession()
        session.submitted("Планеты")
        session.submitted("Космос")
        val state = SearchState()
        state.intoList(localHistory = false, hasRecent = true)
        state.nextRecent(session.phrases.lastIndex, localHistory = false)
        val rows = session.withYouTube(listOf("Вулканы", "ПЛАНЕТЫ", "Луга"))
        assertEquals(listOf("Космос", "Планеты", "Вулканы", "Луга"), rows)
        assertEquals("Планеты", rows[state.recent])
        assertEquals(2, session.phrases.size)
        state.nextRecent(rows.lastIndex, localHistory = false)
        assertEquals("Вулканы", rows[state.recent])
        state.submit(rows[state.recent], session, accountSearch = true)
        assertTrue(state.pending!!.fromAccount)
        assertEquals(0, state.recent)
        assertEquals("Вулканы", session.phrases.first())
    }

    @Test fun sessionIsBoundedAndNeverIncludesInvalidCards() {
        val session = SearchSession()
        for (i in 1..40) session.submitted("Запрос $i")
        session.submitted("Строка\nвторая")
        session.submitted("a".repeat(513))
        assertEquals(30, session.phrases.size)
        assertEquals("Запрос 40", session.phrases.first())
        assertEquals("Запрос 11", session.phrases.last())
    }

    @Test fun guestModeKeepsRecentAndPausedHistoryControlsReachable() {
        val state = SearchState()
        state.intoList(localHistory = true, hasRecent = true)
        assertEquals(SearchFocus.QUERY, state.focus)
        state.enterEditor()
        state.intoList(localHistory = true, hasRecent = false)
        assertEquals(SearchFocus.SAVE, state.focus)
    }

    @Test fun accountRowsStayReadOnlyAtTheEndOfTheList() {
        val state = SearchState()
        state.intoList(localHistory = false, hasRecent = true)
        assertEquals(SearchFocus.QUERY, state.focus)
        state.nextRecent(1, localHistory = false)
        state.nextRecent(1, localHistory = false)
        assertEquals(1, state.recent)
        assertEquals(SearchFocus.QUERY, state.focus)
        state.nextRecent(1, localHistory = true)
        assertEquals(SearchFocus.SAVE, state.focus)
    }

    @Test fun replayedQueryKeepsItsPrivateOriginOnRetryButNotAfterEditing() {
        val state = SearchState()
        state.change("Космос", confirmed = true, expanded = true, accountSearch = true)
        assertTrue(state.pending!!.fromAccount)
        state.complete(state.pending!!, false, null)
        state.change("Космос", confirmed = true, expanded = true)
        assertTrue(state.pending!!.fromAccount)
        state.change("Другая фраза", confirmed = true, expanded = true)
        assertFalse(state.pending!!.fromAccount)
    }

    @Test fun accountModeKeepsPublicSuggestionsVoiceAndRetryReachable() {
        val state = SearchState()
        state.change("а", confirmed = false)
        state.complete(state.pending!!, true, listOf(channel))
        state.intoList(localHistory = false, hasRecent = false)
        state.hideHistory()
        assertEquals(SearchFocus.RESULT, state.focus)
        assertEquals(channel, state.selected)

        state.change(spokenQuery(true, listOf("Озёра"))!!, confirmed = true)
        state.complete(state.pending!!, false, null)
        state.enterEditor()
        state.intoList(localHistory = false, hasRecent = false)
        assertEquals(SearchFocus.RETRY, state.focus)
        assertEquals("Озёра", state.text)
    }

    @Test fun speechIgnoresCancellationAndMissingOrEmptyResult() {
        assertNull(spokenQuery(false, listOf("Игнорировать")))
        assertNull(spokenQuery(true, null))
        assertNull(spokenQuery(true, listOf("", " ")))
        assertEquals("Весна", spokenQuery(true, listOf(" ", " Весна ", "другое")))
    }

    @Test fun pinResultsPreferNameAndHandlePrefixesAndDeduplicateById() {
        val other = channel.copy(id = "2", title = "Клуб авторов", author = "@club")
        val alias = channel.copy(id = "3", title = "Школа", author = "@Авто")
        val items = listOf(video, other, alias, channel, playlist, other, channel.copy(title = "Дубль"))
        assertEquals(mapOf(Kind.CHANNEL to listOf(alias, channel, other)), groupMatches("а", true, items))
    }

    @Test fun categoriesAreStableAndDifferentKindsMayShareAnId() {
        val sameId = playlist.copy(id = video.id)
        val items = listOf(sameId, channel, video, video, video.copy(id = ""))
        val groups = groupMatches("запрос", false, items)
        assertEquals(listOf(Kind.VIDEO, Kind.CHANNEL, Kind.PLAYLIST), groups.keys.toList())
        assertEquals(listOf(video, channel, sameId), groups.values.flatten())
    }

    @Test fun ignoresStaleResponseAfterFastTypingAndRepeatingSamePrefix() {
        val state = SearchState()
        state.change("a", false)
        val first = state.pending!!
        state.change("ab", false)
        val second = state.pending!!
        state.change("a", false)
        val last = state.pending!!
        state.complete(first, true, listOf(channel.copy(id = "old")))
        state.complete(second, true, null)
        assertSame(last, state.pending)
        assertTrue(state.results.isEmpty())
        assertFalse(state.failed)
        state.complete(last, true, listOf(channel))
        assertEquals(channel, state.selected)
        assertEquals(SearchFocus.FIELD, state.focus)
    }

    @Test fun confirmationBypassesDebounceAndDoesNotRestartActiveQuery() {
        val state = SearchState()
        assertEquals(SearchFocus.MICROPHONE, state.focus)
        state.change("видео", false)
        val delayed = state.pending!!
        assertTrue(delayed.delayed)
        state.change("видео", true)
        val immediate = state.pending!!
        assertFalse(immediate.delayed)
        assertNotSame(delayed, immediate)
        immediate.started = true
        state.change("видео", true)
        assertSame(immediate, state.pending)
        state.complete(immediate, false, listOf(video))
        assertEquals(SearchFocus.RESULT, state.focus)
        state.change("видео", true)
        assertNull(state.pending)
    }

    @Test fun explicitSearchRunsExtendedIndexOnceAfterLocalPreview() {
        val state = SearchState()
        state.change("канал", false)
        state.complete(state.pending!!, false, listOf(channel))
        state.change("канал", true, expanded = true)
        val request = state.pending!!
        assertFalse(request.delayed)
        state.complete(request, false, listOf(channel, video))
        state.change("канал", true, expanded = true)
        assertNull(state.pending)
    }

    @Test fun lateAnswerDoesNotStealFocusFromEditorOrReplaceClearedQuery() {
        val state = SearchState()
        state.change("поиск", true)
        state.enterEditor()
        state.complete(state.pending!!, false, listOf(video))
        assertEquals(SearchFocus.FIELD, state.focus)
        state.change("новый", true)
        val request = state.pending!!
        state.change("", false)
        state.complete(request, false, listOf(channel))
        assertTrue(state.results.isEmpty())
        assertEquals("", state.text)
        assertNull(state.pending)
    }

    @Test fun failureAllowsRetryAndEmptyResultsRemainEditable() {
        val state = SearchState()
        state.change("запрос", true)
        state.complete(state.pending!!, false, null)
        assertTrue(state.failed)
        assertEquals(SearchFocus.RETRY, state.focus)
        state.change(state.text, true)
        state.complete(state.pending!!, false, emptyList())
        assertFalse(state.failed)
        assertEquals(SearchFocus.FIELD, state.focus)
    }

    @Test fun navigatesOddFinalRowAndChangesCategoryFromTop() {
        val state = SearchState()
        state.change("канал", true)
        state.complete(state.pending!!, false, listOf(video, video.copy(id = "2"), video.copy(id = "3"), channel))
        state.moveCard(Remote.RIGHT)
        assertEquals("2", state.selected?.id)
        state.moveCard(Remote.DOWN)
        assertEquals("3", state.selected?.id)
        state.moveCard(Remote.UP)
        assertEquals(video, state.selected)
        state.moveCard(Remote.UP)
        assertEquals(SearchFocus.CATEGORY, state.focus)
        state.switchCategory(1)
        assertEquals(channel, state.selected)
    }
}
