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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
) = key(state, library, pinMode, library.signedIn) {
    val host = androidx.activity.compose.LocalActivity.current as MainActivity
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val prefs = if (library.signedIn) null else library.prefs
    val account = if (library.signedIn && channelPosts == null && !pinMode) LocalTvAccount.current else null
    val session = if (account != null) library.searchSession else null
    var accountQueries by remember(account, session) { mutableStateOf<List<String>?>(null) }
    var saving by remember { mutableStateOf(prefs?.getBoolean(SAVE_KEY, true) == true) }
    var history by remember { mutableStateOf(prefs?.getString(HISTORY_KEY, null)?.let(::readQueries).orEmpty()) }
    var editing by remember { mutableStateOf(false) }
    var voicePending by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    fun store(items: List<String>) {
        if (prefs == null || library.signedIn || history == items) return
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

    fun submit(input: String, accountSearch: Boolean = false) {
        closeEditor()
        state.submit(input, session, accountSearch)
        if (prefs != null) store(rememberQuery(history, input, saving))
    }

    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        if (voicePending) {
            voicePending = false
            val phrases = if (answer.resultCode != Activity.RESULT_OK) null else try {
                answer.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.filterNotNull()
            } catch (_: RuntimeException) { null }
            val result = voiceResult(answer.resultCode, phrases)
            notice = result.notice
            result.query?.let { submit(it) }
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

    LaunchedEffect(Unit) {
        if (prefs == null) state.hideHistory()
        ChannelDirectory.prepare(host.resources)
    }
    // Keep YouTube's response only for this search screen. A late response never moves focus.
    LaunchedEffect(account, session, state.text.isBlank()) {
        if (account == null || state.text.isNotBlank() || !accountQueries.isNullOrEmpty()) return@LaunchedEffect
        val phrases = try {
            withTimeoutOrNull(12_000) { account.recentSearches() }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        ensureActive()
        accountQueries = phrases
    }
    val request = state.pending
    LaunchedEffect(request) {
        if (request == null) return@LaunchedEffect
        if (request.delayed) delay(140)
        ChannelDirectory.prepare(host.resources)
        request.started = true
        // Capture this profile's authorization once. Only a still-current request may report a fallback.
        // A replayed private phrase must not reach a third-party index, even on retry.
        val useAccount = account != null && library.flag("youtubeSearch",false) &&
            accountSearchAllowed(request.query,!request.delayed)
        val access = if (request.fromAccount || useAccount) ProviderAccess(wiki = false) else library.access
        var fallback: String? = null
        val matches = try {
            if(channelPosts != null) filterChannelPosts(request.query, channelPosts)
            else withContext(Dispatchers.IO) {
                suspend fun regular() = Catalog.search(request.query, pinMode, !request.delayed, access) { fallback = it }
                if(useAccount) searchWithAccount(request.query, account::search, ::regular) {
                    fallback = "Поиск с аккаунтом недоступен. Показаны общие результаты YouTube."
                } else regular()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (request === state.pending && fallback != null) notice = fallback
        state.complete(request, pinMode, matches)
    }

    val recent = when {
        session != null -> remember(session.phrases, accountQueries) { session.withYouTube(accountQueries.orEmpty()) }
        saving -> history
        else -> emptyList()
    }
    fun remove() {
        if (prefs == null) return
        val at = state.recent
        store(history.filterIndexed { index, _ -> index != at })
        state.recent = minOf(at, history.lastIndex).coerceAtLeast(0)
        state.focus = if (history.isEmpty()) MICROPHONE else QUERY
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
            QUERY -> if (long) remove() else recent.getOrNull(state.recent)?.let { submit(it, account != null) }
            REMOVE -> remove()
            SAVE -> if (prefs != null && !library.signedIn) {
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
                MICROPHONE, FIELD, ERASE -> state.intoList(prefs != null, recent.isNotEmpty())
                CATEGORY -> state.focus = RESULT
                QUERY, REMOVE -> state.nextRecent(recent.lastIndex, prefs != null)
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
                QUERY -> if (prefs != null) state.focus = REMOVE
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
        dismiss = ::closeEditor, channelName = channelName,
        accountSearches = account != null, loadingSearches = account != null && accountQueries == null,
        sessionCount = session?.phrases?.size ?: 0
    )
}
