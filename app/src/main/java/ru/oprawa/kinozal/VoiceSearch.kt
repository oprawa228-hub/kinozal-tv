package ru.oprawa.kinozal

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.LocalActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.delay
import java.util.UUID

// Activity results are routed by launch ID, not by whatever search happens to be open.
// The ID contains no channel or query. A replacement activity registers it without
// launching the recognizer again.
internal class VoiceRequest {
    val key = "voice-" + UUID.randomUUID()
    var launched = false
    private var left = false
    var awaitingCallback by mutableStateOf(false)
        private set

    fun lifecycle(event: Lifecycle.Event) {
        if (!launched) return
        when (event) {
            Lifecycle.Event.ON_PAUSE -> {
                left = true
                awaitingCallback = false
            }
            Lifecycle.Event.ON_RESUME -> awaitingCallback = left
            else -> Unit
        }
    }
}

internal class VoiceInput {
    var pending by mutableStateOf<VoiceRequest?>(null)
        private set
    private var ignoreOkUntil = 0L

    fun begin() {
        if (pending == null) pending = VoiceRequest()
    }

    fun claim(request: VoiceRequest): Boolean {
        if (pending !== request || request.launched) return false
        request.launched = true
        return true
    }

    fun finish(request: VoiceRequest, now: Long): Boolean {
        if (pending !== request || !request.launched) return false
        pending = null
        // Some TV launchers forward another centre press as their window closes.
        ignoreOkUntil = now + 280
        return true
    }

    fun consumes(key: Remote, now: Long): Boolean {
        if (key == Remote.OK || key == Remote.HOLD) return pending != null || now < ignoreOkUntil
        if (key == Remote.PLAY || key == Remote.PAUSE || key == Remote.TOGGLE) return pending != null
        ignoreOkUntil = 0
        if (pending == null) return false
        // A recognizer that returns without a result must never lock out typing.
        pending = null
        return key == Remote.BACK
    }
}

// Standard recognizers return ArrayList<String>. Some TV providers use a
// single string or a string array in the same slot. Never stringify other extras.
internal fun speechPhrases(results: Any?): List<String>? = when (results) {
    is String -> listOf(results)
    is Array<*> -> results.filterIsInstance<String>()
    is List<*> -> results.filterIsInstance<String>()
    else -> null
}

@Suppress("DEPRECATION")
private fun Intent.speechPhrases() = try {
    speechPhrases(extras?.get(RecognizerIntent.EXTRA_RESULTS))
} catch (_: RuntimeException) { null }

@Composable
internal fun VoiceLauncher(input: VoiceInput, pinMode: Boolean, onResult: (Recognition) -> Unit) {
    val request = input.pending ?: return
    val host = LocalActivity.current as MainActivity
    val deliver by rememberUpdatedState(onResult)
    // Do not limit dictation length. Only watch a host that has actually
    // returned from the external UI without an ActivityResult callback.
    LaunchedEffect(request, request.awaitingCallback) {
        if (!request.awaitingCallback) return@LaunchedEffect
        delay(1500)
        if (request.awaitingCallback && input.finish(request, clockMs()))
            deliver(Recognition(notice = "Нет ответа от микрофона. Нажмите OK для ввода текста"))
    }
    DisposableEffect(host, request) {
        val observer = LifecycleEventObserver { _, event -> request.lifecycle(event) }
        host.lifecycle.addObserver(observer)
        val launcher = host.activityResultRegistry.register(
            request.key, ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (input.finish(request, clockMs())) {
                val phrases = if (result.resultCode == Activity.RESULT_OK) result.data?.speechPhrases() else null
                deliver(voiceResult(result.resultCode, phrases))
            }
        }
        if (input.claim(request)) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, if (pinMode) "Название канала" else "Что найти?")
            try {
                launcher.launch(intent)
            } catch (error: RuntimeException) {
                val notice = when (error) {
                    is SecurityException -> "Нет доступа к микрофону. Нажмите OK для ввода текста"
                    is ActivityNotFoundException -> "Голосовой ввод недоступен. Нажмите OK для ввода текста"
                    else -> "Не удалось открыть голосовой ввод. Нажмите OK для ввода текста"
                }
                if (input.finish(request, clockMs())) deliver(Recognition(notice = notice))
            }
        }
        onDispose {
            host.lifecycle.removeObserver(observer)
            launcher.unregister()
        }
    }
}

// No Bundle or SavedStateHandle. Carry the search across configuration changes only,
// never across a process restart or a different login.
internal class SearchKeeper : ViewModel() {
    var previous: HomeState? = null
    var visible = false
}

@Composable
internal fun searchKeeper(): SearchKeeper {
    val host = LocalActivity.current as MainActivity
    return remember(host) { ViewModelProvider(host)[SearchKeeper::class.java] }
}

@Composable
internal fun rememberSearchHome(library: Library): HomeState {
    val host = LocalActivity.current as MainActivity
    val keeper = searchKeeper()
    val home = remember(library) {
        val old = keeper.previous
        keeper.previous = null
        HomeState(library).apply {
            if (old != null && old.lib.profile == library.profile && old.connected == library.signedIn) {
                page = old.page
                area = old.area
                cursor = old.cursor
                origin = old.origin
                search = old.search
                find = old.find
                fromSettings = old.fromSettings
                pinIndex = old.pinIndex
                channel = old.channel
                within = old.within
                collection = old.collection
                previous = old.previous
                collectionAction = old.collectionAction
                channelScreen = old.channelScreen
                oldest = old.oldest
                selections.putAll(old.selections)
                if (connected) library.searchSession.restore(old.lib.searchSession)
            }
        }
    }
    DisposableEffect(host, home) {
        onDispose {
            if (host.isChangingConfigurations && keeper.visible &&
                home.area in listOf(Area.SEARCH, Area.FIND, Area.WITHIN)) {
                keeper.previous = home
            }
            keeper.visible = false
        }
    }
    return home
}
