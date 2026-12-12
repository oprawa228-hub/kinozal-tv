package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// The persisted order stays untouched until OK. Undo moves the same item to its old position.
internal data class EditorOrder<T>(val items: List<T>, val at: Int, val origin: Int? = null) {
    fun lift() = copy(origin = at)
    fun drop() = copy(origin = null)
    fun cancel() = if (origin != null) move(origin).drop() else this
    fun move(index: Int): EditorOrder<T> {
        val target = index.coerceIn(0, items.lastIndex)
        if (origin == null || at == target) return copy(at = target)
        val moved = items.toMutableList()
        moved.add(target, moved.removeAt(at))
        return copy(items = moved, at = target)
    }
}

// On failure restore the original row and focus, including when a draft was
// already visible during a long-OK move. Never retry a toggle automatically.
internal suspend fun <T> commitEditorChange(
    previous: T, proposed: T, write: suspend (T) -> Boolean, display: (T) -> Unit
): Boolean {
    val saved = try { write(proposed) }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { false }
    display(if (saved) proposed else previous)
    return saved
}

private data class EditRow(val page: Page? = null, val pin: Film? = null) {
    val title get() = page?.title ?: pin?.title ?: "Найти канал"
}

@Composable
fun Editor(state: HomeState, sections: Boolean, back: () -> Unit) {
    val lib = state.lib
    val scope = rememberCoroutineScope()
    var saving by remember(state,sections) { mutableStateOf(false) }
    var message by remember(state,sections) {
        mutableStateOf(state.message.takeIf { !sections && state.fromSettings && it.isNotBlank() })
    }
    LaunchedEffect(state,sections) {
        if (!sections && state.fromSettings) {
            if (state.message == message) state.message = ""
            state.fromSettings = false
        }
    }
    var draft by remember(state, sections) {
        val items = if (sections) lib.order().map { EditRow(page = it) }
            else listOf(EditRow()) + state.pins.map { EditRow(pin = it) }
        mutableStateOf(EditorOrder(items, if (sections) 0 else state.pinIndex.coerceIn(items.indices)))
    }
    var removed by remember(state, sections) { mutableStateOf(emptySet<String>()) }
    val active = draft.items[draft.at]
    val lifted = draft.origin != null
    val isSearch = !sections && active.pin == null
    fun canMove(row: EditRow) = sections || (row.pin != null && row.pin.id !in removed && state.pins.size > 1)
    fun visible(row: EditRow) = row.page?.let { lib.flag(it.name) } ?: (row.pin?.id.orEmpty() !in removed)
    fun visiblePins(order: EditorOrder<EditRow> = draft, hidden: Set<String> = removed) =
        order.items.mapNotNull { it.pin }.filterNot { it.id in hidden }

    fun <T> save(previous: T, proposed: T, write: suspend (T) -> Boolean, display: (T) -> Unit) {
        saving = true
        scope.launch {
            try {
                if (!commitEditorChange(previous,proposed,write,display))
                    message = "Не удалось сохранить изменения. Проверьте свободное место."
            } finally { saving = false }
        }
    }

    fun saveOrder() {
        save(draft.cancel(),draft.drop(), { order ->
            if (sections) {
                val names = order.items.mapNotNull { it.page?.name }.joinToString(",")
                persist(lib.prefs,"order",names)
            } else lib.putPins(visiblePins(order))
        }) {
            draft = it
            if (sections) lib.refreshSettings()
        }
    }

    RemoteHandler { key ->
        if (saving) return@RemoteHandler
        message = null
        val current = draft.items[draft.at]
        when (key) {
            Remote.BACK, Remote.LEFT -> when {
                draft.origin != null -> draft = draft.cancel()
                else -> {
                    if (!sections) state.pinIndex = state.pins.indexOfFirst { it.id == current.pin?.id } + 1
                    back()
                }
            }
            Remote.UP, Remote.DOWN -> {
                val next = draft.at + if (key == Remote.UP) -1 else 1
                val first = if (!sections && draft.origin != null) 1 else 0
                draft = draft.move(next.coerceAtLeast(first))
            }
            Remote.HOLD -> if (canMove(current) && draft.origin == null) {
                draft = draft.lift()
            }
            Remote.OK -> when {
                draft.origin != null -> saveOrder()
                current.page != null -> {
                    val enabled = visible(current)
                    save(enabled,!enabled,{ persist(lib.prefs,current.page.name,it) }) { lib.refreshSettings() }
                }
                current.pin != null -> {
                    val id = current.pin.id
                    val hidden = if (id in removed) removed - id else removed + id
                    save(removed,hidden,{ lib.putPins(visiblePins(hidden = it)) }) { removed = it }
                }
                else -> {
                    state.pinIndex = 0
                    state.message = ""
                    state.findPin(true)
                }
            }
            else -> Unit
        }
    }

    val pages = if (sections) listOf(Page.SEARCH, Page.HOME) +
        draft.items.filter(::visible).mapNotNull { it.page } else state.menu
    val pins = if (sections) state.pins else visiblePins()
    val previewIndex = when {
        active.page != null -> pages.indexOf(active.page)
        active.pin != null && visible(active) -> pages.size + pins.indexOf(active.pin)
        else -> -1
    }
    Column(Modifier.fillMaxSize().background(Base).padding(38.dp, 30.dp)) {
        Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(29.dp).background(Panel, CircleShape), contentAlignment = Alignment.Center) {
                Label("←", 20)
            }
            Spacer(Modifier.width(12.dp))
            Label(if (sections) "Разделы меню" else "Закреплённые каналы", 24, bold = true, modifier = Modifier.weight(1f))
            Label("Предпросмотр", 13, Muted)
        }
        Spacer(Modifier.height(20.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(37.dp)) {
            Column(Modifier.width(336.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                val start = (draft.at - 5).coerceIn(0, (draft.items.size - 7).coerceAtLeast(0))
                draft.items.drop(start).take(7).forEachIndexed { index, row ->
                    val focused = index + start == draft.at
                    EditOption(row, focused, focused && lifted, visible(row))
                }
            }
            MenuPreview(state, pages, pins, previewIndex)
        }
        val action = when {
            lifted -> "↑ ↓  Переместить     OK  Готово     Назад  Отмена"
            isSearch -> "OK  Найти канал"
            !visible(active) -> "OK  Вернуть"
            sections -> "OK  Скрыть"
            else -> "OK  Открепить"
        }
        val hint = if (canMove(active) && !lifted) "     Долгое OK  Переместить" else ""
        Label(if (saving) "Сохраняем…" else message ?: (action + hint),13,
            if (message == null) Muted else Color(0xffffb1a2))
    }
}

@Composable
private fun EditOption(row: EditRow, focused: Boolean, lifted: Boolean, visible: Boolean) {
    val color = when { focused -> Base; visible -> White; else -> Muted }
    Row(Modifier.fillMaxWidth().height(44.dp).highlight(focused)
        .background(if (focused) White else Color.Transparent, Corner)
        .padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        if (row.pin != null) Avatar(row.pin)
        else if (row.page == null) Icon(Icons.Default.Search, null, Modifier.size(21.dp), tint = color)
        Label(row.title, 16, color, focused, modifier = Modifier.weight(1f))
        when {
            lifted -> Label("↑ ↓", 18, color, bold = true)
            !visible -> Label(if (row.pin != null) "Вернуть" else "Скрыт", 13, color)
            row.pin != null || row.page != null -> Icon(Icons.Default.Check, null, Modifier.size(20.dp), tint = color)
        }
    }
}

@Composable
private fun MenuPreview(state: HomeState, pages: List<Page>, pins: List<Film>, cursor: Int) {
    // Render the catalogue rail at its normal TV density, then fit that exact layout in the sample.
    Layout(modifier = Modifier.fillMaxWidth().fillMaxHeight(.95f).clip(Corner).clearAndSetSemantics {},
        content = {
            Box(Modifier.fillMaxSize().background(Base)) {
                Box(Modifier.fillMaxSize().padding(start = CatalogPaneWidth)) {
                    PreviewScene(.3f,0,Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Base.copy(.65f),Base.copy(.2f)))))
                }
                Rail(state, true, pages, pins, cursor)
            }
        }
    ) { children, constraints ->
        val designHeight = 540.dp.roundToPx()
        val scale = constraints.maxHeight.toFloat() / designHeight
        val width = (constraints.maxWidth / scale).roundToInt()
        val item = children.single().measure(Constraints.fixed(width, designHeight))
        layout(constraints.maxWidth, constraints.maxHeight) {
            item.placeWithLayer(0, 0) {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = scale
                scaleY = scale
            }
        }
    }
}
