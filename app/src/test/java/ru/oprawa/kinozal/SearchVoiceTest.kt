package ru.oprawa.kinozal

import android.app.Activity
import android.speech.RecognizerIntent
import org.junit.Assert.*
import org.junit.Test

class SearchVoiceTest {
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
