package ru.oprawa.kinozal

import android.app.Activity
import android.speech.RecognizerIntent
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle.Event
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SearchInputTest {
    @Test fun recognizerResponsesAcceptTextOnlyAndPreserveRussianWording() {
        val query = "Ёлки на Байкале 2026  4K"
        for (extra in listOf(query, arrayOf(" ", query), arrayListOf(null, 4, "a\u0000b", query))) {
            val phrases = speechPhrases(extra)
            assertEquals(query, voiceResult(Activity.RESULT_OK, phrases).query)
            assertNull(voiceResult(Activity.RESULT_CANCELED, phrases).query)
        }
        assertNull(speechPhrases(Any()))
        assertNull(speechPhrases(null))
        assertNull(spokenQuery(true, listOf(" ", "\t", "abc\tdef")))
    }

    @Test fun watchdogRequiresActualDepartureAndIgnoresLateResults() {
        val voice = VoiceInput()
        voice.begin()
        val request = checkNotNull(voice.pending)
        request.lifecycle(Event.ON_RESUME)
        assertTrue(voice.claim(request))
        request.lifecycle(Event.ON_RESUME)
        assertFalse(request.awaitingCallback)
        request.lifecycle(Event.ON_PAUSE)
        assertFalse(request.awaitingCallback)
        request.lifecycle(Event.ON_RESUME)
        assertTrue(request.awaitingCallback)
        request.lifecycle(Event.ON_PAUSE)
        assertFalse(request.awaitingCallback)
        request.lifecycle(Event.ON_RESUME)
        assertTrue(voice.finish(request, 1900))
        assertFalse(voice.finish(request, 2000))
    }

    @Test fun cancellationAndEmptySpeechKeepFocusWhileUnavailableServiceSelectsTyping() {
        val state = SearchState()
        state.submit("Канал", null)
        state.complete(state.pending!!, false, listOf(nasa))
        for (code in listOf(Activity.RESULT_CANCELED, Activity.RESULT_OK,
                RecognizerIntent.RESULT_NO_MATCH, RecognizerIntent.RESULT_AUDIO_ERROR,
                RecognizerIntent.RESULT_CLIENT_ERROR, RecognizerIntent.RESULT_NETWORK_ERROR)) {
            state.focus = SearchFocus.MICROPHONE
            state.recognition(voiceResult(code, listOf(" "))) { error("Unexpected submission") }
            if (code in setOf(Activity.RESULT_CANCELED, Activity.RESULT_OK, RecognizerIntent.RESULT_NO_MATCH))
                assertEquals(SearchFocus.MICROPHONE, state.focus)
            else assertEquals(SearchFocus.FIELD, state.focus)
            assertEquals("Канал", state.text)
            assertEquals(nasa, state.selected)
            assertNull(state.pending)
        }
    }

    @Test fun newDictationRunsAgainAfterCompletionButSharesTheSameInflightSearch() {
        for (pins in listOf(false, true)) {
            val state = SearchState()
            val response = voiceResult(Activity.RESULT_OK, listOf(" Арктика "))
            fun dictate() = state.recognition(response) { state.submit(it, null, dictated = true) }
            dictate()
            val first = checkNotNull(state.pending)
            dictate()
            assertSame(first, state.pending)
            state.complete(first, pins, listOf(nasa, nasa.channel()!!))
            assertEquals(SearchFocus.RESULT, state.focus)
            if (pins) assertEquals(Kind.CHANNEL, state.selected!!.kind)
            dictate()
            assertNotNull(state.pending)
            assertNotSame(first, state.pending)
            assertFalse(state.pending!!.delayed)
            assertEquals(TextRange(state.text.length), state.selection)
        }
    }

    @Test fun correctingSpeechPreservesSelectionAcrossSubmitAndReopenWithoutResubmitting() {
        val state = SearchState()
        val original = "Мой длинный запрос 2026 4K ".repeat(6).trim()
        state.submit(original, null, dictated = true)
        state.enterEditor()
        val replacement = "  " + original.replaceFirst("Мой", "Ваш") + " "
        state.edit(TextFieldValue(replacement, TextRange(9, 3)))
        val preview = checkNotNull(state.pending)
        state.edit(TextFieldValue(replacement, TextRange(12, 4)))
        assertSame(preview, state.pending)
        state.submit(state.text, null)
        state.complete(state.pending!!, false, listOf(nasa))
        state.enterEditor()
        assertEquals(replacement.trim(), state.text)
        assertEquals(TextRange(10, 2), state.selection)
        state.edit(TextFieldValue(state.text, TextRange(0)))
        assertNull(state.pending)
        assertEquals(TextRange(0), state.selection)
    }

    @Test fun keyboardTimeoutDoesNotCloseWorkingPhysicalOrOnscreenInput() {
        assertTrue(missingTvKeyboard(false,false,false,false))
        assertFalse(missingTvKeyboard(false,true,false,false))
        assertFalse(missingTvKeyboard(true,false,false,false))
        assertFalse(missingTvKeyboard(false,false,true,false))
        assertFalse(missingTvKeyboard(false,false,false,true))
    }

    @Test fun expiredProviderLeavesRetryInsteadOfPermanentSpinner() = runBlocking {
        val state = SearchState()
        state.submit("Поиск", null)
        val request = checkNotNull(state.pending)
        val response = request.once(this) { throw CancellationException() }
        state.receive(request, false, response, null)
        assertNull(state.pending)
        assertEquals(SearchFocus.RETRY, state.focus)
    }

    @Test fun replacedSearchCancelsProviderAndCannotMarkPreviousPhraseAsConfirmed() = runBlocking {
        val state = SearchState()
        val session = SearchSession()
        state.submit("Первая", session)
        val first = checkNotNull(state.pending)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val waiter = launch {
            first.once(this@runBlocking) {
                started.complete(Unit)
                try { kotlinx.coroutines.awaitCancellation() }
                finally { stopped.complete(Unit) }
            }
        }
        started.await()
        state.submit("Вторая", session)
        waiter.join()
        assertTrue(stopped.isCompleted)
        val response = SearchResponse(listOf(nasa), null, personal = true)
        state.receive(first, false, response, session)
        assertNull(session.lastConfirmedQuery())
        state.receive(state.pending!!, false, response, session)
        assertEquals("Вторая", session.lastConfirmedQuery())
    }

    @Test fun onlySuccessfulSignedRepliesCanBeUsedToCompareHistory() {
        val session = SearchSession()
        val state = SearchState()
        val rows = SearchResponse(listOf(nasa), null, personal = true)
        for (phrase in listOf(nasa.id, "@NASA", "https://example.com", "Без ответа", "Общая выдача")) {
            state.submit(phrase, session)
            val response = when (phrase) {
                "Без ответа" -> SearchResponse(null, null)
                "Общая выдача" -> SearchResponse(listOf(nasa), "Показаны общие результаты")
                else -> rows
            }
            state.receive(state.pending!!, false, response, session)
            assertNull(session.lastConfirmedQuery())
        }
        state.submit("Ледники", session)
        state.receive(state.pending!!, false, rows, session)
        assertEquals("Ледники", session.lastConfirmedQuery())
        val restored = SearchSession().apply { restore(session) }
        assertEquals("Ледники", restored.lastConfirmedQuery())
        restored.clear()
        assertNull(restored.lastConfirmedQuery())
        assertTrue(restored.phrases.isEmpty())
        state.submit("Туман", session)
        session.clear()
        state.receive(state.pending!!, false, rows, session)
        assertNull(session.lastConfirmedQuery())
    }

    @Test fun pinnedChannelPrefixUsesSameRussianSpellingRulesAsDirectory() {
        val earlier = Film("1", "Дом у ели", "", kind = Kind.CHANNEL)
        val prefix = Film("2", "Ёж в тумане", "", kind = Kind.CHANNEL)
        val rows = groupMatches("@е", true, listOf(earlier, prefix, prefix))
        assertEquals(listOf(prefix, earlier), rows[Kind.CHANNEL])
    }
}
