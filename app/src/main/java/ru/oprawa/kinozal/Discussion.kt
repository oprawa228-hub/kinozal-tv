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

private class DiscussionList {
    var rows by mutableStateOf(emptyList<Remark>())
    var index by mutableIntStateOf(0)
    var next: DiscussionCursor? = null
    var request by mutableIntStateOf(0)
    var loadedRequest = -1
    var busy by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var closed by mutableStateOf(false)
    val current get() = rows.getOrNull(index)

    fun move(step: Int) {
        if (step > 0 && index == rows.lastIndex && next != null && !busy) {
            request++
        } else index = (index + step).coerceIn(0,rows.lastIndex.coerceAtLeast(0))
    }

    suspend fun load(film: Film, thread: Remark?, alternate: Boolean) {
        if (loadedRequest == request) return
        busy = true
        error = null
        try {
            val result = readDiscussionBatch(rows, next) { token ->
                loadDiscussion(film, thread, alternate, token)
            }
            val previousCount = rows.size
            val merged = rows + result.rows
            rows = if (!film.youtube && alternate && thread == null)
                merged.sortedByDescending { it.replies } else merged
            if (previousCount > 0 && previousCount < rows.size) index = previousCount
            next = result.next
            loadedRequest = request
        } catch (e: CancellationException) {
            throw e
        } catch (_: CommentsClosed) {
            closed = true
        } catch (_: Exception) {
            error = if (thread == null) "Не удалось загрузить комментарии" else "Не удалось загрузить ответы"
        } finally { busy = false }
    }
}

@Composable
fun Discussion(film: Film, pause: () -> Unit, back: () -> Unit) = key(film.key) {
    val scope = rememberCoroutineScope()
    val library = LocalLibrary.current
    val textSize = readingSizes[library.readingSize]
    val roots = remember { listOf(DiscussionList(), DiscussionList()) }
    val topics = remember { mutableMapOf<String, DiscussionList>() }
    val ordering = remember {
        if (film.youtube) listOf("По дате на странице", "Порядок YouTube")
        else listOf("Сначала новые", "С ответами")
    }
    var order by remember { mutableIntStateOf(if(library.flag("rankComments",false)) 1 else 0) }
    var picker by remember { mutableStateOf<Int?>(null) }
    var parent by remember { mutableStateOf<Remark?>(null) }
    val shown = parent?.let { topics.getOrPut(it.id) { DiscussionList() } } ?: roots[order]
    val current = shown.current
    var expanded by remember(current?.id) { mutableStateOf(false) }
    var moreText by remember(current?.id) { mutableStateOf(false) }
    val scroll = key(current?.id, expanded) { rememberScrollState() }
    val step = with(LocalDensity.current) { 130.dp.roundToPx() }
    val chosen = picker
    LaunchedEffect(shown, shown.request) {
        shown.load(film, parent, order == 1)
    }

    RemoteHandler(pause) { cmd ->
        when {
            cmd == Remote.BACK -> when {
                picker != null -> picker = null
                expanded -> expanded = false
                parent != null -> parent = null
                else -> back()
            }
            chosen != null -> when (cmd) {
                Remote.UP -> picker = 0
                Remote.DOWN -> picker = 1
                Remote.OK -> {
                    // PeerTube exposes reply counts with its threads. A complete feed can be sorted locally.
                    val chronological = roots[0]
                    val ranked = roots[1]
                    if (!film.youtube && chosen == 1 && ranked.loadedRequest < 0 &&
                        chronological.loadedRequest >= 0 && chronological.next == null && !chronological.closed) {
                        ranked.rows = chronological.rows.sortedByDescending { it.replies }
                        ranked.loadedRequest = ranked.request
                        ranked.error = null
                        ranked.busy = false
                    }
                    order = chosen
                    picker = null
                }
                Remote.RIGHT, Remote.LEFT -> picker = null
                else -> Unit
            }
            shown.error != null && cmd == Remote.OK -> shown.request++
            shown.error != null && cmd == Remote.UP && current != null -> shown.error = null
            expanded -> when (cmd) {
                Remote.UP, Remote.DOWN -> scope.launch {
                    scroll.scrollTo((scroll.value + if (cmd == Remote.DOWN) step else -step).coerceIn(0,scroll.maxValue))
                }
                Remote.OK -> expanded = false
                else -> Unit
            }
            cmd == Remote.LEFT -> if (parent == null) picker = order else parent = null
            shown.busy || shown.error != null -> Unit
            cmd == Remote.DOWN -> shown.move(1)
            cmd == Remote.UP -> shown.move(-1)
            current != null && cmd == Remote.OK && moreText -> expanded = true
            current != null && parent == null && current.canReadReplies &&
                (cmd == Remote.RIGHT || cmd == Remote.OK) -> parent = current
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
            shown.busy -> Label("Загрузка…",16,Muted)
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
                        Label(following.name + "   " + following.text,13,Muted,lines = 2)
                    }
                }
            }
        }
    }
}
