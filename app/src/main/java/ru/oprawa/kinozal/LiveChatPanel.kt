package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp

private enum class LiveCommand { TOGGLE, RETRY, DETAILS, GUIDE }

internal class ChatPanelState(
    private val mode: () -> ChatDisplayMode,
    private val left: () -> Boolean,
    private val setVisible: (Boolean) -> Unit
) {
    constructor(library: Library) : this(
        library::chatMode, library::chatLeft, { library.set("chatVisible", it) }
    )

    var commands by mutableStateOf(false)
    var reading by mutableStateOf(false)
    var rows by mutableStateOf(emptyList<LiveMessage>())
    var problem by mutableStateOf<ChatProblem?>(null)
    var loaded by mutableStateOf(false)
    var attempt by mutableIntStateOf(0)
    var anchor by mutableStateOf<String?>(null)
    private var command by mutableStateOf(LiveCommand.TOGGLE)
    // Holding OK temporarily opens the reader even if this viewer normally hides chat.
    val enabled get() = reading || mode() != ChatDisplayMode.HIDDEN
    val focused get() = reading || commands
    val overlay get() = !focused && mode() == ChatDisplayMode.OVERLAY
    val hasPanel get() = focused || mode() == ChatDisplayMode.SIDE
    val status get() = when {
        problem != null -> problem?.label
        rows.isNotEmpty() -> null
        !loaded -> "Подключаемся к чату…"
        else -> "Пока нет сообщений"
    }
    val selected get() = anchor?.let { id -> rows.indexOfFirst { it.id == id }.takeIf { it >= 0 } } ?: rows.lastIndex
    var offset by mutableIntStateOf(0)
    var maxOffset = 0
    var step = 100

    private val choices get() = buildList {
        add(LiveCommand.TOGGLE)
        if (enabled && problem?.retry == true) add(LiveCommand.RETRY)
        add(LiveCommand.DETAILS)
        add(LiveCommand.GUIDE)
    }

    private fun read(id: String?) {
        anchor = id
        reading = true
        commands = false
        offset = 0
        maxOffset = 0
    }

    private fun releaseFocus() {
        commands = false
        reading = false
        anchor = null
        offset = 0
        maxOffset = 0
    }

    fun toggle(readingMode: Boolean) {
        if (readingMode) return read(rows.lastOrNull()?.id)
        setVisible(mode() == ChatDisplayMode.HIDDEN)
        releaseFocus()
    }

    fun showControls() {
        releaseFocus()
        commands = true
        command = LiveCommand.TOGGLE
    }

    fun handle(input: Remote, details: () -> Unit, guide: () -> Unit) {
        val key = chatDirection(input, left())
        if (reading) {
            when (key) {
                Remote.BACK, Remote.LEFT -> releaseFocus()
                Remote.OK -> {
                    if (mode() == ChatDisplayMode.HIDDEN) setVisible(true)
                    releaseFocus()
                }
                Remote.DOWN -> if (offset < maxOffset) offset = minOf(maxOffset,offset + step)
                    else rows.getOrNull(selected + 1)?.let { read(it.id) }
                Remote.UP -> if (offset > 0) offset = maxOf(0,offset - step)
                    else rows.getOrNull(selected - 1)?.let { read(it.id) }
                else -> Unit
            }
            return
        }
        if (!commands) return
        val index = choices.indexOf(command).coerceAtLeast(0)
        when (key) {
            Remote.BACK, Remote.LEFT -> commands = false
            Remote.UP -> command = choices[(index - 1).coerceAtLeast(0)]
            Remote.DOWN -> command = choices[(index + 1).coerceAtMost(choices.lastIndex)]
            Remote.HOLD, Remote.RIGHT, Remote.OK -> when (choices[index]) {
                LiveCommand.TOGGLE -> toggle(key != Remote.OK)
                LiveCommand.RETRY -> { attempt++; showControls(); commands = false }
                LiveCommand.DETAILS -> { commands = false; details() }
                LiveCommand.GUIDE -> { commands = false; guide() }
            }
            else -> Unit
        }
    }

    // ChatPanelState belongs to a single stream. A connection retry, background
    // round trip or token refresh must not throw away the reader's message or scroll.
    fun connecting() {
        problem = null
        loaded = false
    }

    fun accept(batch: LiveBatch) {
        val prior = selected
        if (batch.rows.isNotEmpty()) rows = mergeChat(rows,batch,anchor)
        loaded = true
        if (reading && rows.isNotEmpty() && rows.none { it.id == anchor }) {
            read(if (prior < 0) rows.lastOrNull()?.id else rows.getOrNull(prior.coerceAtMost(rows.lastIndex))?.id)
        }
        problem = null
    }

    @Composable
    fun Buttons() {
        val focus = choices.indexOf(command).coerceAtLeast(0)
        choices.forEachIndexed { index, item ->
            Option(when (item) {
                LiveCommand.TOGGLE -> if (enabled) "Скрыть чат" else "Показать чат"
                LiveCommand.DETAILS -> "Описание"
                LiveCommand.GUIDE -> "Ещё видео"
                LiveCommand.RETRY -> "Повторить подключение"
            }, index == focus)
        }
        if (focus == 0) Label("Удерживайте OK для чтения",14,Muted,lines = 2,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
internal fun ChatSubscription(chat: ChatPanelState, video: String, token: String, active: Boolean) {
    if (!active || !chat.enabled) return
    LaunchedEffect(chat,video,token,chat.attempt) {
        chat.connecting()
        watchChat(video,token,chat::accept,{ chat.problem = it })
    }
}

@Composable
internal fun ChatSide(chat: ChatPanelState, library: Library) {
    val font = chatTextSize(library.chatSize)
    Column(Modifier.chatPane(library.chatWidth),
        verticalArrangement = Arrangement.spacedBy(chatGap)) {
        if (chat.commands) chat.Buttons()
        if (!chat.enabled) return@Column
        val selected = if (chat.reading) chat.rows.getOrNull(chat.selected) else null
        if (selected != null) {
            ReadChat(chat, selected, font, library.chatAvatars)
        } else {
            chat.status?.let { Label(it,16,Muted,lines = 3,modifier = Modifier.padding(10.dp)) }
            // Newest item is always at the bottom. Only the visible avatars are loaded.
            val recent = chat.rows.asReversed().take(12)
            key(recent.firstOrNull()?.id) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f), reverseLayout = true, userScrollEnabled = false,
                    verticalArrangement = Arrangement.spacedBy(chatGap,Alignment.Bottom)) {
                    items(recent,key = { it.id }) { row ->
                        ChatBubble(row,font,library.chatAvatars,false)
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.ReadChat(chat: ChatPanelState, row: LiveMessage, font: Int, avatars: Boolean) {
    // Reserve fixed space for neighbours. Arrival of the first newer message must
    // not move the focused bubble, even when either preview takes two lines.
    ChatNeighbour("↑",chat.rows.getOrNull(chat.selected - 1))
    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.CenterStart) {
        key(row.id) {
            val scroll = rememberScrollState(chat.offset)
            LaunchedEffect(chat.offset) { scroll.scrollTo(chat.offset) }
            LaunchedEffect(scroll.maxValue) {
                if (scroll.maxValue != Int.MAX_VALUE) {
                    chat.maxOffset = scroll.maxValue
                    chat.offset = minOf(chat.offset,scroll.maxValue)
                }
            }
            Box(Modifier.fillMaxWidth().highlight(true).border(2.dp,White,Corner)
                .padding(4.dp).onSizeChanged { chat.step = (it.height * 3 / 4).coerceAtLeast(1) }
                .verticalScroll(scroll)) {
                ChatBubble(row,font,avatars,true)
            }
        }
    }
    ChatNeighbour("↓",chat.rows.getOrNull(chat.selected + 1))
    Label(chat.problem?.label ?: "OK  К свежим   ·   Назад  К эфиру",14,Muted,lines = 2,
        modifier = Modifier.fillMaxWidth().height(42.dp).padding(horizontal = 6.dp))
}

@Composable
private fun ChatNeighbour(arrow: String, row: LiveMessage?) {
    Box(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 6.dp),contentAlignment = Alignment.CenterStart) {
        if (row != null) {
            val body = remember(row.body) { liveChatText(row.body) }
            Label("$arrow   ${row.author}  $body",14,Muted,lines = 2)
        }
    }
}

private val avatarColors = listOf(Color(0xff9f5040), Color(0xff30667d), Color(0xff70578e),
    Color(0xff357362), Color(0xff805a36))

@Composable
internal fun ChatBubble(row: LiveMessage, font: Int, avatars: Boolean, full: Boolean, overlay: Boolean = false) {
    val background = if (overlay) liveOverlayColor else Panel
    Row(Modifier.fillMaxWidth().background(background,Corner)
        .padding(horizontal = 12.dp, vertical = if (overlay) 8.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (avatars && row.author.isNotBlank()) {
            if (row.avatar.isBlank()) {
                val color = avatarColors[row.author.hashCode().ushr(1) % avatarColors.size]
                Box(Modifier.size(29.dp).background(color,CircleShape), contentAlignment = Alignment.Center) {
                    Label(String(Character.toChars(row.author.codePointAt(0))).uppercase(),14,bold = true)
                }
            } else Avatar(Film(row.id,row.author,row.author,thumb=row.avatar,kind=Kind.CHANNEL),29)
        }
        Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(if (overlay) 2.dp else 4.dp)) {
            if (row.author.isNotBlank()) Label(row.author,font-2,if (overlay) Color(0xFFD4DCE4) else Muted,
                true,lines = if (full) 2 else 1)
            val body = remember(row.body) { liveChatText(row.body) }
            Label(body,font,lines = when {
                full -> Int.MAX_VALUE
                overlay -> 2
                else -> 5
            })
        }
    }
}
