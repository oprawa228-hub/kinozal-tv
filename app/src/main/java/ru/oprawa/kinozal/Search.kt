package ru.oprawa.kinozal

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.viewModelScope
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
    val keeper = searchKeeper()
    DisposableEffect(host, state) {
        keeper.visible = true
        onDispose { if (!host.isChangingConfigurations) keeper.visible = false }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val prefs = if (library.signedIn) null else library.prefs
    val account = if (library.signedIn && channelPosts == null && !pinMode) LocalTvAccount.current else null
    val session = if (account != null) library.searchSession else null
    var accountQueries by remember(account, session) { mutableStateOf<List<String>?>(null) }
    var saving by remember { mutableStateOf(prefs?.getBoolean(SAVE_KEY, true) == true) }
    var history by remember { mutableStateOf(prefs?.getString(HISTORY_KEY, null)?.let(::readQueries).orEmpty()) }
    var editing by remember { mutableStateOf(false) }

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

    fun submit(input: String, accountSearch: Boolean = false, dictated: Boolean = false) {
        closeEditor()
        state.submit(input, session, accountSearch, dictated)
        if (prefs != null) store(rememberQuery(history, input, saving))
    }

    VoiceLauncher(state.voice, pinMode) { result ->
        state.recognition(result) { submit(it, dictated = true) }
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
    DisposableEffect(request, host) {
        onDispose { if (!host.isChangingConfigurations) request?.cancel() }
    }
    LaunchedEffect(request) {
        if (request == null) return@LaunchedEffect
        if (request.delayed && !request.started) delay(140)
        ChannelDirectory.prepare(host.resources)
        ensureActive()
        if (state.pending !== request) return@LaunchedEffect
        val result = request.once(keeper.viewModelScope) {
            // A replayed private phrase must not reach a third-party index, even on retry.
            val useAccount = account != null && library.flag("youtubeSearch",false) &&
                accountSearchAllowed(request.query,!request.delayed)
            val access = if (request.fromAccount || useAccount) ProviderAccess(wiki = false) else library.access
            var fallback: String? = null
            var personal = useAccount
            val matches = try {
                if(channelPosts != null) withContext(Dispatchers.Default) {
                    filterChannelPosts(request.query, channelPosts)
                }
                else withContext(Dispatchers.IO) {
                    suspend fun regular() = Catalog.search(request.query, pinMode, !request.delayed, access) { fallback = it }
                    if(useAccount) searchWithAccount(request.query, account::search, ::regular) {
                        personal = false
                        fallback = "Поиск с аккаунтом недоступен. Показаны общие результаты YouTube."
                    } else regular()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            SearchResponse(matches, fallback, personal && !matches.isNullOrEmpty())
        }
        if (request === state.pending && result.personal) accountQueries = null
        state.receive(request, pinMode, result, session)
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
            MICROPHONE -> state.voice.begin()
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
                if (prefs != null && !library.signedIn) {
                    store(emptyList())
                    library.clearedSearch()
                }
                state.focus = MICROPHONE
            }
            RETRY, SUBMIT -> submit(state.text)
            CATEGORY -> state.focus = RESULT
            RESULT -> state.selected?.let { film ->
                store(rememberQuery(history, state.text, saving))
                if (long && !pinMode) hold(film) else open(film)
            }
        }
    }

    RemoteHandler { key ->
        if (state.voice.consumes(key, clockMs())) return@RemoteHandler
        state.notice = null
        when {
            editing -> if (key == Remote.BACK) closeEditor()
            key == Remote.BACK -> if (state.focus == CONFIRM) state.focus = CLEAR else back()
            key == Remote.OK || key == Remote.HOLD -> select(key)
            state.focus == RESULT -> state.moveCard(key)
            key == Remote.DOWN -> when (state.focus) {
                MICROPHONE, FIELD, SUBMIT, ERASE -> state.intoList(prefs != null, recent.isNotEmpty())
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
                SUBMIT -> state.focus = FIELD
                ERASE -> state.focus = if (state.offerFullSearch(channelPosts != null)) SUBMIT else FIELD
                REMOVE -> state.focus = QUERY
                CLEAR, CONFIRM -> state.focus = SAVE
                CATEGORY -> state.switchCategory(-1)
                else -> Unit
            }
            key == Remote.RIGHT -> when (state.focus) {
                MICROPHONE -> state.focus = FIELD
                FIELD -> if (state.offerFullSearch(channelPosts != null)) state.focus = SUBMIT
                    else if (state.text.isNotEmpty()) state.focus = ERASE
                SUBMIT -> state.focus = ERASE
                QUERY -> if (prefs != null) state.focus = REMOVE
                SAVE -> if (history.isNotEmpty()) state.focus = CLEAR
                CATEGORY -> state.switchCategory(1)
                else -> Unit
            }
        }
    }

    SearchView(
        state, library, pinMode, editing, state.notice, recent, saving, history.isNotEmpty(),
        change = { if (editing) state.edit(it) },
        commit = { if (editing) submit(it) },
        keyboardUnavailable = {
            if (editing) {
                closeEditor()
                state.notice = "Клавиатура не открылась. Повторите ввод или выберите микрофон"
            }
        },
        dismiss = ::closeEditor, channelName = channelName,
        accountSearches = account != null, loadingSearches = account != null && accountQueries == null,
        sessionCount = session?.phrases?.size ?: 0
    )
}
