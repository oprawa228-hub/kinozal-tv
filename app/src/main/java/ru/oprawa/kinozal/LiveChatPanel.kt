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

internal class ChatPanelState(private val library: Library) {
    var commands by mutableStateOf(false)
    var reading by mutableStateOf(false)
    var rows by mutableStateOf(emptyList<LiveMessage>())
    var problem by mutableStateOf<ChatProblem?>(null)
    var loaded by mutableStateOf(false)
    var attempt by mutableIntStateOf(0)
    var anchor by mutableStateOf<String?>(null)
    private var command by mutableStateOf(LiveCommand.TOGGLE)
    val enabled get() = library.chatVisible
    val hasPanel get() = enabled || commands
    val focused get() = reading || commands
    val selected get() = rows.indexOfFirst { it.id == anchor }.takeIf { it >= 0 } ?: rows.lastIndex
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

    fun toggle(readingMode: Boolean) {
        if (readingMode) {
            if (!enabled) library.set("chatVisible",true)
            read(rows.lastOrNull()?.id)
        } else {
            library.set("chatVisible",!enabled)
            commands = false
            reading = false
            anchor = null
        }
    }

    fun showControls() {
        commands = true
        reading = false
        anchor = null
        command = LiveCommand.TOGGLE
    }

    fun handle(input: Remote, details: () -> Unit, guide: () -> Unit) {
        val key = chatDirection(input, library.chatLeft)
        if (reading) {
            when (key) {
                Remote.BACK, Remote.LEFT -> showControls()
                Remote.OK -> { reading = false; anchor = null }
                Remote.DOWN -> if (offset < maxOffset) offset = minOf(maxOffset,offset + step)
                    else rows.getOrNull(selected + 1)?.let { read(it.id) }
                Remote.UP -> if (offset > 0) offset = maxOf(0,offset - step)
                    else rows.getOrNull(selected - 1)?.let { read(it.id) }
                else -> Unit
            }
            return
        }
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

    fun connecting() {
        problem = null
        loaded = false
        rows = emptyList()
        anchor = null
        offset = 0
        maxOffset = 0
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
        val error = chat.problem
        val label = when {
            error != null -> error.label
            chat.rows.isNotEmpty() -> null
            !chat.loaded -> "Подключаемся к чату…"
            else -> "Пока нет сообщений"
        }
        if (label != null) Label(label,16,Muted,lines = 3,modifier = Modifier.padding(10.dp))
        if (chat.reading) {
            val row = chat.rows.getOrNull(chat.selected)
            if (row != null) key(row.id) {
                val scroll = rememberScrollState()
                LaunchedEffect(chat.offset) { scroll.scrollTo(chat.offset) }
                LaunchedEffect(scroll.maxValue) { chat.maxOffset = scroll.maxValue }
                Spacer(Modifier.weight(1f))
                Box(Modifier.fillMaxWidth().heightIn(max = 374.dp).border(2.dp,White,Corner)
                    .padding(4.dp).onSizeChanged { chat.step = it.height * 3 / 4 }.verticalScroll(scroll)) {
                    ChatBubble(row,font,library.chatAvatars,true)
                }
                chat.rows.getOrNull(chat.selected + 1)?.let {
                    Label("↓   ${it.author}  ${it.body}",14,Muted,lines=2,modifier = Modifier.padding(6.dp))
                }
            }
        } else {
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

private val avatarColors = listOf(Color(0xff9f5040), Color(0xff30667d), Color(0xff70578e),
    Color(0xff357362), Color(0xff805a36))

@Composable
internal fun ChatBubble(row: LiveMessage, font: Int, avatars: Boolean, full: Boolean) {
    Row(Modifier.fillMaxWidth().background(Panel,Corner).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (avatars && row.author.isNotBlank()) {
            if (row.avatar.isBlank()) {
                val color = avatarColors[row.author.hashCode().ushr(1) % avatarColors.size]
                Box(Modifier.size(29.dp).background(color,CircleShape), contentAlignment = Alignment.Center) {
                    Label(String(Character.toChars(row.author.codePointAt(0))).uppercase(),14,bold = true)
                }
            } else Avatar(Film(row.id,row.author,row.author,thumb=row.avatar,kind=Kind.CHANNEL),29)
        }
        Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (row.author.isNotBlank()) Label(row.author,font-2,Muted,true,lines=if (full) 2 else 1)
            Label(row.body,font,lines=if (full) Int.MAX_VALUE else 5)
        }
    }
}
