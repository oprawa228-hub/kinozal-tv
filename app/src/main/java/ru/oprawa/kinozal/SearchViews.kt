package ru.oprawa.kinozal

import android.content.res.Configuration
import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import ru.oprawa.kinozal.SearchFocus.*

private val ink = Color(0xFF0B0C0D)
private val surface = Color(0xFF222426)
private val light = Color(0xFFF7F8F9)
private val soft = Color(0xFFB7BBC0)

@Composable
internal fun SearchView(
    state: SearchState, library: Library, pinMode: Boolean, editing: Boolean,
    notice: String?, recent: List<String>, saving: Boolean, hasHistory: Boolean,
    change: (TextFieldValue) -> Unit, commit: (String) -> Unit, dismiss: () -> Unit,
    keyboardUnavailable: () -> Unit, channelName: String? = null,
    accountSearches: Boolean = false, loadingSearches: Boolean = false, sessionCount: Int = 0
) {
    val focus = state.focus
    Column(Modifier.fillMaxSize().background(ink).padding(horizontal = 24.dp, vertical = 23.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(channelName?.let { "Поиск  ·  $it" } ?: if (pinMode) "Найти канал" else "Поиск",
                modifier = Modifier.weight(1f, fill = false), maxLines=1, overflow=TextOverflow.Ellipsis, color = light, fontSize = 25.sp,
                fontWeight = FontWeight.Bold, lineHeight = 32.sp)
            if (notice != null) Text(notice, Modifier.widthIn(max = 570.dp).padding(start = 24.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }, color = soft, fontSize = 15.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(17.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Microphone(focus == MICROPHONE)
            val active = focus == FIELD
            Row(
                Modifier.weight(1f).height(50.dp).highlight(active).background(if (active) light else surface, CircleShape)
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Search, null, Modifier.size(22.dp), tint = if (active) ink else soft)
                val hint = if(channelName != null) "Поиск в последних публикациях" else if (pinMode) "Название канала" else "Видео, канал, плейлист или ссылка YouTube"
                if (editing) Editor(state.text, state.selection, hint, change, commit, dismiss, keyboardUnavailable)
                else Text(state.text.ifEmpty { hint }, color = when {
                    active -> ink
                    state.text.isEmpty() -> soft
                    else -> light
                }, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!editing && state.offerFullSearch(channelName != null))
                SearchChip("Искать на YouTube",focus == SUBMIT)
            if (state.text.isNotEmpty()) CloseButton("Очистить запрос", focus == ERASE)
        }
        Spacer(Modifier.height(22.dp))
        when {
            state.text.isBlank() -> when {
                !library.signedIn -> History(state, recent, saving, hasHistory, profiles[library.profile])
                accountSearches && recent.isNotEmpty() -> History(state, recent, false, false, null, sessionCount)
                accountSearches -> Text(if (loadingSearches) "Получаем недавние запросы YouTube…"
                    else "YouTube не передал историю поиска. Здесь появятся запросы этого сеанса.",
                    color = soft, fontSize = 17.sp)
                else -> Unit
            }
            state.pending != null -> Text("Ищем…", color = soft, fontSize = 17.sp)
            state.failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Не удалось загрузить результаты", Modifier.padding(end = 16.dp), color = soft, fontSize = 17.sp)
                SearchChip("Повторить", focus == RETRY)
            }
            state.groups.isEmpty() -> Text(when {
                channelName != null -> "В последних публикациях ничего не найдено"
                state.offerFullSearch(false) -> "Нет быстрых подсказок"
                else -> "Ничего не найдено"
            }, color = soft, fontSize = 17.sp)
            else -> Results(state, library, pinMode)
        }
    }
}

@Composable
private fun Microphone(active: Boolean) {
    val color = if (active) ink else light
    Box(Modifier.size(50.dp).background(if (active) light else surface, CircleShape)
        .semantics { contentDescription = "Голосовой поиск"; role = Role.Button; focused = active },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(26.dp)) {
            val u = size.width / 24f
            val stroke = Stroke(width = 1.8f * u, cap = StrokeCap.Round)
            drawRoundRect(color, Offset(8.7f * u, 2 * u), Size(6.6f * u, 12 * u), CornerRadius(3.3f * u), stroke)
            drawArc(color, 0f, 180f, false, Offset(5 * u, 3 * u), Size(14 * u, 14 * u), style = stroke)
            drawLine(color, Offset(12 * u, 17 * u), Offset(12 * u, 21 * u), stroke.width, StrokeCap.Round)
            drawLine(color, Offset(9 * u, 21 * u), Offset(15 * u, 21 * u), stroke.width, StrokeCap.Round)
        }
    }
}

internal fun missingTvKeyboard(opened: Boolean, visible: Boolean, typed: Boolean, hardware: Boolean) =
    !opened && !visible && !typed && !hardware

// The TV IME can briefly report the previous window's visibility when focus changes.
// Only a settled opening arms Back. Once armed, never request the keyboard again.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvInputSession(requester: FocusRequester, typed: Boolean, onClose: () -> Unit,
                           onUnavailable: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val config = LocalConfiguration.current
    val hardware = config.keyboard == Configuration.KEYBOARD_QWERTY &&
        config.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
    val visible = WindowInsets.isImeVisible
    val latestVisibility by rememberUpdatedState(visible)
    val hasInput by rememberUpdatedState(typed)
    val dismiss by rememberUpdatedState(onClose)
    val unavailable by rememberUpdatedState(onUnavailable)
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(requester) {
        requester.requestFocus()
        withFrameNanos { }
        if (!latestVisibility) keyboard?.show()
        kotlinx.coroutines.delay(430)
        if (!opened && !latestVisibility) keyboard?.show()
        kotlinx.coroutines.delay(2000)
        if (missingTvKeyboard(opened, latestVisibility, hasInput, hardware)) unavailable()
    }
    LaunchedEffect(visible) {
        if (visible) {
            kotlinx.coroutines.delay(110)
            opened = true
        } else if (opened) dismiss()
    }
}

@Composable
private fun Editor(
    initial: String, selection: TextRange, hint: String, change: (TextFieldValue) -> Unit,
    commit: (String) -> Unit, dismiss: () -> Unit, unavailable: () -> Unit
) {
    var value by remember { mutableStateOf(TextFieldValue(initial, selection)) }
    var typed by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    TvInputSession(requester, typed, dismiss, unavailable)
    BasicTextField(
        value = value,
        onValueChange = {
            if (value.text != it.text) typed = true
            value = it
            change(it)
        },
        modifier = Modifier.fillMaxWidth().focusRequester(requester).onPreviewKeyEvent {
            val event = it.nativeKeyEvent
            if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) commit(value.text)
                true
            } else false
        },
        textStyle = TextStyle(color = ink, fontSize = 18.sp), cursorBrush = SolidColor(ink),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions { commit(value.text) },
        decorationBox = { input ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.text.isEmpty()) Text(hint, fontSize = 18.sp, color = Color.DarkGray)
                input()
            }
        }
    )
}

@Composable
private fun CloseButton(label: String, active: Boolean) {
    Box(Modifier.size(42.dp).highlight(active).background(if (active) light else surface, CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Close, label, Modifier.size(21.dp), tint = if (active) ink else soft)
    }
}

@Composable
private fun SearchChip(label: String, active: Boolean, selected: Boolean = false) {
    val shape = CircleShape
    Box(
        Modifier.height(38.dp).highlight(active).background(if (active) light else surface, shape)
            .then(if (selected && !active) Modifier.border(1.dp, soft, shape) else Modifier)
            .padding(horizontal = 17.dp), contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (active) ink else light, fontWeight = FontWeight.Medium, fontSize = 15.sp)
    }
}

@Composable
private fun History(
    state: SearchState, recent: List<String>, saving: Boolean, hasHistory: Boolean, profile: String?,
    sessionCount: Int = 0
) {
    val focus = state.focus
    if (recent.isNotEmpty()) {
        val first = (state.recent - 4).coerceAtLeast(0)
        recent.drop(first).take(5).forEachIndexed { index, phrase ->
            if (index == 0 || first + index == sessionCount) {
                if (index > 0) Spacer(Modifier.height(10.dp))
                val heading = when {
                    profile != null -> "Недавние запросы"
                    first + index < sessionCount -> "Искали в этом сеансе"
                    else -> "Недавние запросы YouTube"
                }
                Text(heading, color = light, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
            }
            val current = first + index == state.recent
            val active = current && focus == QUERY
            val tint = if (active) ink else light
            Row(Modifier.height(49.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).height(43.dp).highlight(active)
                    .background(if (active) light else Color.Transparent, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, null, Modifier.size(18.dp), tint = if (active) ink else soft)
                    Text(phrase, Modifier.padding(start = 12.dp), color = tint,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
                }
                if (profile != null) {
                    Spacer(Modifier.width(10.dp))
                    CloseButton("Удалить запрос", current && focus == REMOVE)
                }
            }
        }
        Spacer(Modifier.height(15.dp))
    }
    if (profile == null) return
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SearchChip(if (saving) "Приостановить историю поиска" else "Сохранять историю поиска", focus == SAVE)
        if (hasHistory) SearchChip(if (focus == CONFIRM) "Удалить запросы профиля «$profile»?" else "Очистить историю",
            focus == CLEAR || focus == CONFIRM)
    }
}

@Composable
private fun Results(state: SearchState, library: Library, pinMode: Boolean) {
    val items = state.results
    val first = (state.index / 2 - 2).coerceAtLeast(0) * 2
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!pinMode) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            state.groups.keys.forEachIndexed { i, kind ->
                val label = when (kind) {
                    Kind.CHANNEL -> "Каналы"
                    Kind.PLAYLIST -> "Плейлисты"
                    else -> "Видео"
                }
                if (state.groups.size == 1) Text(label, color = light, fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold)
                else SearchChip(label, state.focus == CATEGORY && i == state.category, i == state.category)
            }
        }
        val shape = RoundedCornerShape(12.dp)
        for (row in 0..2) {
            if (first + row * 2 >= items.size) break
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(2) { column ->
                    val idx = first + row * 2 + column
                    val film = items.getOrNull(idx)
                    if (film == null) Spacer(Modifier.weight(1f)) else key(film.kind, film.id) {
                        val active = state.focus == RESULT && state.index == idx
                        val channel = film.kind == Kind.CHANNEL
                        Row(
                            Modifier.weight(1f).height(92.dp).highlight(active).then(if (active)
                                Modifier.background(surface, shape).border(2.dp, light, shape) else Modifier)
                                .padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Poster(film, if (channel) Modifier.size(70.dp).clip(CircleShape)
                                else Modifier.size(132.dp, 74.dp).clip(RoundedCornerShape(8.dp)))
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(film.title, color = light, fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val details = listOfNotNull(
                                    film.author.takeIf { it.isNotBlank() && it != film.title },
                                    broadcastBadge(film) ?: when {
                                        channel && library.isPinned(film.id) -> "Закреплён"
                                        film.length > 0 -> stamp(film.length)
                                        else -> null
                                    }
                                ).joinToString(" · ")
                                if (details.isNotEmpty()) Text(details, Modifier.padding(top = 5.dp),
                                    color = soft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}
