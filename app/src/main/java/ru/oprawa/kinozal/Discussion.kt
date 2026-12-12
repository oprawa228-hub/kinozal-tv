package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** One cursor per order and per thread, scoped to this playback session. */
internal class DiscussionReader(ranked: Boolean) {
    private val roots = listOf(DiscussionList(), DiscussionList())
    private val topics = mutableMapOf<Pair<Int,String>, DiscussionList>()
    var order by mutableIntStateOf(if (ranked) 1 else 0)
        private set
    var parent by mutableStateOf<Remark?>(null)
        private set
    val shown get() = parent?.let { topics.getOrPut(order to it.id) { DiscussionList() } } ?: roots[order]

    fun choose(index: Int, youtube: Boolean) {
        val chronological = roots[0]
        if (!youtube && index == 1 && chronological.complete) {
            roots[1].seed(chronological.rows.sortedByDescending { it.replies })
        }
        parent = null
        order = index
    }

    fun replies() {
        if (parent == null) parent = shown.current?.takeIf { it.canReadReplies }
    }

    fun returnToThread() { parent = null }
}

internal class DiscussionList {
    var rows by mutableStateOf(emptyList<Remark>())
        private set
    var index by mutableIntStateOf(0)
        private set
    private var next: DiscussionCursor? = null
    var request by mutableIntStateOf(0)
        private set
    private var loadedRequest = -1
    private var advance = false
    var busy by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var closed by mutableStateOf(false)
        private set
    var expanded by mutableStateOf(false)
    var offset = 0
    val current get() = rows.getOrNull(index)
    val complete get() = !busy && next == null && !closed && error == null && loadedRequest == request

    fun seed(data: List<Remark>) {
        if (loadedRequest >= 0) return
        rows = data
        error = null
        busy = false
        loadedRequest = request
    }

    fun retry() {
        if (busy) return
        busy = true
        error = null
        advance = rows.isNotEmpty()
        request++
    }

    fun prefetch() {
        if (!busy && next != null && error == null && rows.lastIndex - index <= 2) {
            busy = true
            request++
        }
    }

    private fun select(at: Int) {
        if (index != at) {
            index = at
            expanded = false
            offset = 0
        }
    }

    fun move(step: Int) {
        if (step > 0 && index == rows.lastIndex && next != null) {
            // If DOWN catches a slow prefetch, advance just once when its data arrives.
            advance = true
            if (!busy) retry()
        } else {
            advance = false
            error = null
            select((index + step).coerceIn(0,rows.lastIndex.coerceAtLeast(0)))
        }
    }

    suspend fun load(replies: Boolean, rankByReplies: Boolean, fetch: suspend (DiscussionCursor?) -> DiscussionPage) {
        if (loadedRequest == request) return
        busy = true
        error = null
        try {
            val result = readDiscussionBatch(rows,next,fetch)
            val anchor = if (advance) result.rows.firstOrNull() ?: current else current
            val merged = rows + result.rows
            rows = if (rankByReplies) merged.sortedByDescending { it.replies } else merged
            if (anchor != null) select(rows.indexOfFirst { it.id == anchor.id }.coerceAtLeast(0))
            next = result.next
            loadedRequest = request
        } catch (e: CancellationException) {
            throw e
        } catch (_: CommentsClosed) {
            closed = true
            next = null
            loadedRequest = request
        } catch (_: Exception) {
            // A failed speculative fetch must not replace the card the viewer is reading.
            if (rows.isEmpty() || advance) {
                error = if (replies) "Не удалось загрузить ответы" else "Не удалось загрузить комментарии"
            }
            loadedRequest = request
        } finally {
            busy = false
            advance = false
        }
    }
}

@Composable
internal fun Discussion(film: Film, reader: DiscussionReader, pause: () -> Unit,
                        transport: (Remote) -> Boolean, back: () -> Unit) = key(film.key) {
    val scope = rememberCoroutineScope()
    val library = LocalLibrary.current
    val textSize = readingSizes[library.readingSize]
    val ordering = remember {
        if (film.youtube) listOf("По дате на странице", "Порядок YouTube")
        else listOf("Сначала новые", "С ответами")
    }
    val order = reader.order
    var picker by remember { mutableStateOf<Int?>(null) }
    val parent = reader.parent
    val shown = reader.shown
    val current = shown.current
    val expanded = shown.expanded
    var moreText by remember(shown, current?.id) { mutableStateOf(false) }
    val scroll = key(shown, current?.id, expanded) { rememberScrollState(shown.offset) }
    val step = with(LocalDensity.current) { 130.dp.roundToPx() }
    val chosen = picker
    LaunchedEffect(shown, shown.request) {
        shown.load(parent != null,!film.youtube && parent == null && order == 1) {
            loadDiscussion(film,parent,order == 1,it)
        }
    }
    LaunchedEffect(shown,shown.index,shown.rows.size) {
        if (shown.current != null) shown.prefetch()
    }

    RemoteHandler(pause) { cmd ->
        when {
            transport(cmd) -> Unit
            cmd == Remote.BACK -> when {
                picker != null -> picker = null
                expanded -> shown.expanded = false
                parent != null -> reader.returnToThread()
                else -> back()
            }
            chosen != null -> when (cmd) {
                Remote.UP -> picker = 0
                Remote.DOWN -> picker = 1
                Remote.OK -> {
                    reader.choose(chosen,film.youtube)
                    picker = null
                }
                Remote.RIGHT, Remote.LEFT -> picker = null
                else -> Unit
            }
            shown.error != null && cmd == Remote.OK -> shown.retry()
            shown.error != null && cmd == Remote.UP && current != null -> shown.move(-1)
            cmd == Remote.RIGHT && current != null && parent == null && current.canReadReplies ->
                reader.replies()
            expanded -> when (cmd) {
                Remote.UP, Remote.DOWN -> {
                    shown.offset = (scroll.value + if (cmd == Remote.DOWN) step else -step).coerceIn(0,scroll.maxValue)
                    scope.launch { scroll.scrollTo(shown.offset) }
                }
                Remote.OK -> shown.expanded = false
                else -> Unit
            }
            cmd == Remote.LEFT -> if (parent == null) picker = order else reader.returnToThread()
            current == null || shown.error != null -> Unit
            cmd == Remote.DOWN -> shown.move(1)
            cmd == Remote.UP -> shown.move(-1)
            cmd == Remote.OK && moreText -> shown.expanded = true
            cmd == Remote.OK && parent == null -> reader.replies()
        }
    }

    Column(Modifier.fillMaxSize().background(Base).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Label(when {
            chosen != null -> "Порядок комментариев"
            parent != null -> "Ответы"
            else -> "Комментарии"
        }, 21, bold = true)
        val quote = parent
        if (quote != null) {
            Label(quote.name + "   " + quote.text, 13, Muted, lines = 2,
                modifier = Modifier.fillMaxWidth().background(Panel,Corner).padding(10.dp))
        }
        when {
            chosen != null -> ordering.forEachIndexed { index, text -> Option(text, index == chosen, index == order) }
            shown.closed -> Label("Комментарии отключены",16,Muted,lines = 2)
            shown.error != null -> {
                Label(shown.error.orEmpty(),16,Muted,lines = 2)
                Chip("Повторить",true)
            }
            shown.busy && current == null -> Label("Загрузка…",16,Muted)
            current == null -> Label(if (quote == null) "Комментариев пока нет" else "Нет доступных ответов",16,Muted,lines = 2)
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if(library.flag("discussionAvatars")) Avatar(Film(current.id, current.name, current.name, kind = Kind.CHANNEL, thumb = current.avatar), 35)
                    Column(Modifier.weight(1f)) {
                        Label(current.name,16,bold = true)
                        if (current.date > 0) Label(ageOf(film.copy(published = current.date)),13,Muted)
                    }
                }
                if (expanded) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
                        Text(current.text, color = White, fontSize = textSize.sp, lineHeight = (textSize*1.3f).sp)
                    }
                } else {
                    BasicText(current.text, modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                        style = TextStyle(color = White, fontSize = textSize.sp, lineHeight = (textSize*1.3f).sp), maxLines = (150 / textSize).coerceIn(5,10),
                        overflow = TextOverflow.Ellipsis, onTextLayout = { moreText = it.hasVisualOverflow })
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (current.likes >= 0) Label("Нравится  ${current.likes}",13,Muted)
                        if (current.canReadReplies) {
                            val count = if (current.replies > 0) "  ${current.replies}" else ""
                            Label("Ответы$count  →",14,bold = true)
                        }
                    }
                    val following = shown.rows.getOrNull(shown.index + 1)
                    if (following != null) {
                        Spacer(Modifier.fillMaxWidth().height(1.dp).background(Panel))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            if (library.flag("discussionAvatars")) Avatar(Film(following.id,following.name,following.name,
                                kind=Kind.CHANNEL,thumb=following.avatar),24)
                            Label(following.name + "   " + following.text,13,Muted,lines = 2,
                                modifier = Modifier.weight(1f))
                            Label("↓",14,Muted)
                        }
                    }
                }
            }
        }
    }
}
