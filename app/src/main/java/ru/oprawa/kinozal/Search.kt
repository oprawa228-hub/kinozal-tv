package ru.oprawa.kinozal

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import ru.oprawa.kinozal.SearchFocus.*

internal fun filterChannelPosts(query: String, posts: List<Film>): List<Film> {
    val words = canonicalSearch(query).split(' ').filter(String::isNotEmpty)
    return posts.filter { row ->
        val title = canonicalSearch(row.title)
        words.all { it in title }
    }
}

@Composable
fun Search(
    state: SearchState, library: Library, pinMode: Boolean,
    open: (Film) -> Unit, back: () -> Unit, hold: (Film) -> Unit = open,
    channelPosts: List<Film>? = null, channelName: String? = null
) = key(state, library, pinMode) {
    val host = androidx.activity.compose.LocalActivity.current as MainActivity
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val prefs = library.prefs
    var saving by remember { mutableStateOf(prefs.getBoolean(SAVE_KEY, true)) }
    var history by remember { mutableStateOf(readQueries(prefs.getString(HISTORY_KEY, null) ?: "[]")) }
    var editing by remember { mutableStateOf(false) }
    var voicePending by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    fun store(items: List<String>) {
        if (history == items) return
        history = items
        prefs.edit().putString(HISTORY_KEY, JSONArray(items).toString()).apply()
        state.recent = 0
    }

    fun closeEditor() {
        if (!editing) return
        editing = false
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        host.webKeys = false
    }

    fun submit(input: String) {
        closeEditor()
        // A confirmed search expands the local, on-device suggestions with real feed data.
        state.change(input, confirmed = true, expanded = true)
        store(rememberQuery(history, input, saving))
    }

    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        if (voicePending) {
            voicePending = false
            val phrases = if (answer.resultCode != Activity.RESULT_OK) null else try {
                answer.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.filterNotNull()
            } catch (_: RuntimeException) { null }
            val result = voiceResult(answer.resultCode, phrases)
            notice = result.notice
            result.query?.let(::submit)
        }
    }

    fun dictate() {
        if (voicePending) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, if (pinMode) "Название канала" else "Что найти?")
        voicePending = true
        try {
            speech.launch(intent)
        } catch (_: ActivityNotFoundException) {
            voicePending = false
            notice = "Голосовой ввод недоступен. Выберите поле справа"
        } catch (_: SecurityException) {
            voicePending = false
            notice = "Нет доступа к голосовому вводу. Выберите поле справа"
        }
    }

    LaunchedEffect(Unit) { ChannelDirectory.prepare(host.resources) }
    val request = state.pending
    LaunchedEffect(request) {
        if (request == null) return@LaunchedEffect
        if (request.delayed) delay(140)
        ChannelDirectory.prepare(host.resources)
        request.started = true
        // Capture this profile's authorization once. Only a still-current request may report a fallback.
        val access = library.access
        var fallback: String? = null
        val matches = try {
            if(channelPosts != null) filterChannelPosts(request.query, channelPosts)
            else withContext(Dispatchers.IO) {
                Catalog.search(request.query, pinMode, !request.delayed, access) { fallback = it }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (request === state.pending && fallback != null) notice = fallback
        state.complete(request, pinMode, matches)
    }

    val recent = if (saving) history else emptyList()
    fun remove() {
        val at = state.recent
        store(history.filterIndexed { index, _ -> index != at })
        state.recent = minOf(at, history.lastIndex).coerceAtLeast(0)
        state.focus = if (history.isEmpty()) MICROPHONE else QUERY
    }

    fun intoList() {
        state.focus = when {
            state.text.isBlank() && recent.isNotEmpty() -> QUERY
            state.text.isBlank() -> SAVE
            state.failed -> RETRY
            state.results.isNotEmpty() -> RESULT
            else -> state.focus
        }
    }

    fun select(key: Remote) {
        val long = key == Remote.HOLD
        if (long && (state.focus !in listOf(QUERY, RESULT) || state.focus == RESULT && pinMode)) return
        when (state.focus) {
            MICROPHONE -> dictate()
            FIELD -> {
                state.enterEditor()
                editing = true
                host.webKeys = true
            }
            ERASE -> state.change("", confirmed = false)
            QUERY -> if (long) remove() else recent.getOrNull(state.recent)?.let(::submit)
            REMOVE -> remove()
            SAVE -> {
                saving = !saving
                library.set(SAVE_KEY, saving)
                state.recent = 0
            }
            CLEAR -> state.focus = CONFIRM
            CONFIRM -> {
                store(emptyList())
                state.focus = MICROPHONE
            }
            RETRY -> submit(state.text)
            CATEGORY -> state.focus = RESULT
            RESULT -> state.selected?.let { film ->
                store(rememberQuery(history, state.text, saving))
                if (long && !pinMode) hold(film) else open(film)
            }
        }
    }

    RemoteHandler { key ->
        notice = null
        when {
            editing -> if (key == Remote.BACK) closeEditor()
            voicePending -> if (key == Remote.BACK) voicePending = false
            key == Remote.BACK -> if (state.focus == CONFIRM) state.focus = CLEAR else back()
            key == Remote.OK || key == Remote.HOLD -> select(key)
            state.focus == RESULT -> state.moveCard(key)
            key == Remote.DOWN -> when (state.focus) {
                MICROPHONE, FIELD, ERASE -> intoList()
                CATEGORY -> state.focus = RESULT
                QUERY, REMOVE -> if (state.recent < recent.lastIndex) state.recent++ else {
                    state.focus = if (state.focus == REMOVE) CLEAR else SAVE
                }
                else -> Unit
            }
            key == Remote.UP -> when (state.focus) {
                RETRY, CATEGORY -> state.focus = FIELD
                SAVE, CLEAR, CONFIRM -> {
                    state.recent = maxOf(0, recent.lastIndex)
                    state.focus = if (recent.isEmpty()) MICROPHONE else QUERY
                }
                QUERY, REMOVE -> if (state.recent > 0) state.recent-- else state.focus = MICROPHONE
                else -> Unit
            }
            key == Remote.LEFT -> when (state.focus) {
                MICROPHONE -> back()
                FIELD -> state.focus = MICROPHONE
                ERASE -> state.focus = FIELD
                REMOVE -> state.focus = QUERY
                CLEAR, CONFIRM -> state.focus = SAVE
                CATEGORY -> state.switchCategory(-1)
                else -> Unit
            }
            key == Remote.RIGHT -> when (state.focus) {
                MICROPHONE -> state.focus = FIELD
                FIELD -> if (state.text.isNotEmpty()) state.focus = ERASE
                QUERY -> state.focus = REMOVE
                SAVE -> if (history.isNotEmpty()) state.focus = CLEAR
                CATEGORY -> state.switchCategory(1)
                else -> Unit
            }
        }
    }

    SearchView(
        state, library, pinMode, editing, notice, recent, saving, history.isNotEmpty(),
        change = { state.change(it, confirmed = false) },
        commit = { if (editing) submit(it) },
        dismiss = ::closeEditor, channelName = channelName
    )
}
