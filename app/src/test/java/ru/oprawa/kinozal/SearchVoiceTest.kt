package ru.oprawa.kinozal

import android.app.Activity
import android.speech.RecognizerIntent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SearchVoiceTest {
    @Test fun rapidOkReattachmentAndDuplicateResultsCannotStartOrSubmitTwice() {
        val state = SearchState()
        val voice = state.voice
        voice.begin()
        val original = checkNotNull(voice.pending)
        assertTrue(voice.claim(original))
        repeat(3) {
            assertTrue(voice.consumes(Remote.OK, 100))
            voice.begin()
            assertSame(original, voice.pending)
            assertFalse(voice.claim(original))
        }
        assertTrue(voice.consumes(Remote.PAUSE, 101))
        var submissions = 0
        repeat(2) {
            if (voice.finish(original, 120)) {
                submissions++
                state.submit("Океан", null)
            }
        }
        assertEquals(1, submissions)
        assertEquals("Океан", state.pending!!.query)
        assertNull(voice.pending)
        assertTrue(voice.consumes(Remote.OK, 130))
        assertTrue(voice.consumes(Remote.HOLD, 140))
        assertFalse(voice.consumes(Remote.OK, 500))
    }

    @Test fun rejectionAllowsImmediateNavigationToKeyboardAndAnotherAttempt() {
        val voice = VoiceInput()
        voice.begin()
        val first = checkNotNull(voice.pending)
        assertTrue(voice.claim(first))
        assertTrue(voice.finish(first, 200))
        assertFalse(voice.consumes(Remote.RIGHT, 205))
        assertFalse(voice.consumes(Remote.OK, 210))
        voice.begin()
        val second = checkNotNull(voice.pending)
        assertNotEquals(first.key, second.key)
        assertTrue(voice.claim(second))
        assertFalse(voice.finish(first, 220))
        assertSame(second, voice.pending)
        assertTrue(voice.finish(second, 225))
    }

    @Test fun backOrTypingDetachesDelayedRecognizer() {
        val state = SearchState()
        val voice = state.voice
        for (key in listOf(Remote.BACK, Remote.RIGHT)) {
            voice.begin()
            val pending = checkNotNull(voice.pending)
            assertTrue(voice.claim(pending))
            assertEquals(key == Remote.BACK, voice.consumes(key, 150))
            assertNull(voice.pending)
            state.enterEditor()
            state.change("Ручная правка", false)
            if (voice.finish(pending, 175)) state.submit("Лишняя диктовка", null)
            assertEquals("Ручная правка", state.text)
            assertEquals(SearchFocus.FIELD, state.focus)
        }
    }

    @Test fun recreatedScreenAwaitsTheOriginalSearchWithoutResubmission() = runBlocking {
        val state = SearchState()
        state.submit("Луна", null)
        val request = checkNotNull(state.pending)
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val original = launch(start = CoroutineStart.UNDISPATCHED) {
            request.once(this@runBlocking) {
                calls++
                gate.await()
                SearchResponse(listOf(nasa), null)
            }
        }
        original.cancelAndJoin()
        assertTrue(request.started)
        gate.complete(Unit)
        val answer = request.once(this) { error("Repeated search") }
        state.complete(request, false, answer.matches)
        assertEquals(1, calls)
        assertEquals(nasa, state.selected)
        assertEquals(SearchFocus.RESULT, state.focus)
    }

    @Test fun dictatedPinKeepsChannelsOnlyAndLetsTheUserCorrectIt() {
        val state = SearchState()
        val author = Film("author", "Автор", "", kind = Kind.CHANNEL)
        val answer = voiceResult(Activity.RESULT_OK, listOf(" ", " Автор "))
        assertFalse(answer.toString().contains("Автор"))
        state.submit(checkNotNull(answer.query), null)
        state.complete(state.pending!!, true, listOf(beast, author, author))
        assertEquals(listOf(author), state.results)
        state.moveCard(Remote.UP)
        assertEquals(SearchFocus.FIELD, state.focus)
        state.enterEditor()
        assertEquals("Автор", state.text)
        state.change("Автор 2", confirmed = false)
        assertEquals("Автор 2", state.text)
    }

    @Test fun cancelKeepsPreviousQueryResultsAndMicrophone() {
        val state = SearchState()
        state.change("ПостНаука", true)
        state.complete(state.pending!!, false, listOf(beast))
        state.focus = SearchFocus.MICROPHONE
        val answer = voiceResult(Activity.RESULT_CANCELED, listOf("Игнорировать"))
        answer.query?.let { state.change(it, true, true) }
        assertNull(answer.notice)
        assertNull(state.pending)
        assertEquals("ПостНаука", state.text)
        assertEquals(beast, state.selected)
        assertEquals(SearchFocus.MICROPHONE, state.focus)
    }

    @Test fun deniedAudioFailureAndEmptySpeechAllowTyping() {
        val state = SearchState()
        for (error in listOf(RecognizerIntent.RESULT_AUDIO_ERROR, RecognizerIntent.RESULT_CLIENT_ERROR,
            RecognizerIntent.RESULT_NO_MATCH, RecognizerIntent.RESULT_NETWORK_ERROR, RecognizerIntent.RESULT_SERVER_ERROR)) {
            val result = voiceResult(error, listOf("Ложная фраза"))
            assertNull(result.query)
            assertFalse(result.notice.isNullOrBlank())
        }
        assertNull(voiceResult(Activity.RESULT_OK, listOf(" ", "")).query)
        state.enterEditor()
        state.change("Космос 4K", false)
        state.change(state.text, true, expanded = true)
        assertEquals("Космос 4K", state.pending!!.query)
        assertFalse(state.pending!!.delayed)
    }

    @Test fun dictatedQueryIsEditableAndLateSpeechResultsCannotReplaceCorrection() {
        val state = SearchState()
        val phrase = voiceResult(Activity.RESULT_OK, listOf("", "  Наука   100  ", "другое")).query!!
        state.change(phrase, true, true)
        val old = state.pending!!
        assertFalse(old.delayed)
        assertEquals("Наука   100", state.text)
        state.enterEditor()
        state.change("Наука   101", false)
        val preview = state.pending!!
        state.complete(old, false, listOf(nasa))
        assertSame(preview, state.pending)
        state.change(state.text, true, true)
        val corrected = state.pending!!
        assertNotSame(preview, corrected)
        state.complete(corrected, false, listOf(google))
        assertEquals(google, state.selected)
        assertEquals("Наука   101", state.text)
        assertEquals(SearchFocus.RESULT, state.focus)
    }
}
