package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import kotlinx.coroutines.launch
import ru.oprawa.kinozal.NativeAction.*

internal fun PlayerButtons.editorRows(signedIn: Boolean): List<NativeAction> {
    val items = order.filterNot { signedIn && it == SAVE }
    return items.filterNot { it in hidden } + items.filter { it in hidden }
}

internal fun editorActions(action: NativeAction, signedIn: Boolean) = when (action) {
    DIM, EDGE -> broadcastActions(chat = true, quality = true, delayed = true, captions = true, audio = true)
    SAVE -> listOf(SAVE,CHANNEL,DETAILS,COMMENTS,QUALITY,SPEED,CAPTIONS,AUDIO)
    else -> listOfNotNull(NIGHT,CHANNEL,DETAILS,if(signedIn) LIKE else null,COMMENTS,QUALITY,SPEED,CAPTIONS,AUDIO)
}

private const val RowHeight = 38
private const val RowGap = 3
private const val HiddenHeading = 28

// Keep every switch reachable on compact screens as well as a 540 dp TV.
internal fun editorWindow(count: Int, index: Int, hasHidden: Boolean, height: Int): IntRange {
    val room = height - if(hasHidden) HiddenHeading + RowGap else 0
    val capacity = ((room + RowGap) / (RowHeight + RowGap)).coerceAtLeast(1)
    return visibleTrackRange(count,index,capacity)
}

// Render the actual controls in the same proportions as a 960 dp TV. A preview
// is never an input target. A narrow live player uses the very same overflow rule.
@Composable
private fun ButtonExample(strip: PlayerStrip, focused: NativeAction, widthDp: Int, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val scale = (maxWidth.value / widthDp).coerceIn(.1f, 1f)
        CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale)) {
            TransportButtons(strip,strip.anchor(focused))
        }
    }
}

@Composable
internal fun PlayerButtonPreview(library: Library, modifier: Modifier = Modifier) {
    val buttons = remember(library,library.revision) { library.playerButtons() }
    ButtonExample(buttons.layout(editorActions(PLAY,library.signedIn)),PLAY,884,modifier)
}

@Composable
internal fun PlayerButtonEditor(library: Library, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var saved by remember(library) { mutableStateOf(library.playerButtons()) }
    var draft by remember(library) { mutableStateOf<PlayerButtons?>(null) }
    var focus by remember(library) { mutableStateOf(saved.editorRows(library.signedIn).first()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val buttons = draft ?: saved
    val moving = draft != null
    val rows = buttons.editorRows(library.signedIn)
    val enabled = focus !in buttons.hidden
    val canMove = enabled && buttons.peers(focus,rows).size > 1

    fun commit(value: PlayerButtons) {
        draft = null
        if (value == saved) return
        saving = true
        scope.launch {
            if (persist(library.prefs,PLAYER_BUTTONS_KEY,value.encode())) {
                saved = value
                library.refreshSettings()
            } else error = true
            saving = false
        }
    }
    RemoteHandler { key ->
        if (!saving) {
            error = false
            when (key) {
                Remote.BACK -> if (moving) draft = null else back()
                Remote.LEFT, Remote.RIGHT, Remote.DOWN, Remote.UP -> {
                    val delta = if (key == Remote.UP || key == Remote.LEFT) -1 else 1
                    if (moving) draft = buttons.move(focus,delta,rows)
                    else if (key == Remote.LEFT) back()
                    else if (key != Remote.RIGHT) focus = rows.getOrNull(rows.indexOf(focus)+delta) ?: focus
                }
                Remote.HOLD -> if (canMove && !moving) draft = saved
                Remote.OK -> commit(if (moving) buttons else buttons.toggle(focus))
                else -> Unit
            }
        }
    }

    val live = focus == DIM || focus == EDGE
    val width = if (!moving && live && library.chatMode == ChatDisplayMode.SIDE)
        (960 * (1f - chatPaneFraction(library.chatWidth))).toInt() - 40 else 884
    val strip = buttons.layout(if (moving) rows + COMMENTS + QUALITY else editorActions(focus,library.signedIn),width)
    Column(Modifier.fillMaxSize().background(Base).padding(28.dp,20.dp)) {
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).background(Color(0xff222427),CircleShape),contentAlignment=Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack,null,Modifier.size(18.dp),tint=White)
            }
            Spacer(Modifier.width(13.dp))
            Label("Кнопки плеера",25,bold=true,modifier=Modifier.weight(1f))
            Label(when {
                moving -> "Порядок кнопок"
                live -> "Пример эфира"
                focus == SAVE -> "Пример Shorts"
                else -> "Пример видео"
            },14,Muted)
        }
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth().weight(1f),horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            BoxWithConstraints(Modifier.weight(.43f).fillMaxHeight()) {
                val hiddenStart = rows.indexOfFirst { it in buttons.hidden }
                val window = editorWindow(rows.size,rows.indexOf(focus),hiddenStart >= 0,maxHeight.value.toInt())
                val compact = maxWidth < 300.dp
                Column(verticalArrangement=Arrangement.spacedBy(RowGap.dp)) {
                for (i in window) {
                    val action = rows[i]
                    if (hiddenStart >= 0 && i == maxOf(window.first,hiddenStart)) Label("Скрытые",13,Muted,true,
                        modifier=Modifier.height(HiddenHeading.dp).padding(start=12.dp,top=6.dp))
                    val active = action == focus
                    val visible = action !in buttons.hidden
                    val tint = if (active) Base else if (visible) White else Muted
                    Row(Modifier.fillMaxWidth().height(RowHeight.dp).highlight(active)
                        .semantics(mergeDescendants=true) {
                            stateDescription = if (visible) "Включено" else "Выключено"
                        }
                        .background(if (active) White else Color.Transparent, Corner).padding(horizontal=if(compact) 8.dp else 14.dp),
                        horizontalArrangement=Arrangement.spacedBy(if(compact) 7.dp else 12.dp),verticalAlignment=Alignment.CenterVertically) {
                        PlayerGlyph(action,tint,Modifier.size(21.dp))
                        Label(action.title,if(compact) 14 else 16,tint,active,modifier=Modifier.weight(1f))
                        if (action == SAVE || action == DIM || action == EDGE)
                            Label(if (action == SAVE) "Shorts" else "Эфир",12,if(active) Base else Muted)
                        if (moving && active) Label("↑  ↓",17,Base,true)
                        else SettingSwitch(visible,active)
                    }
                }
                }
            }
            Column(Modifier.weight(.57f)) {
                Box(Modifier.weight(1f,fill=false).aspectRatio(16f/9).align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(18.dp))) {
                    EditorScene(library)
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        .42f to Color.Transparent,1f to Color(0xF3000000))))
                    Column(Modifier.align(Alignment.BottomCenter).padding(18.dp),
                        verticalArrangement=Arrangement.spacedBy(13.dp)) {
                        Meter(.4f,Modifier.fillMaxWidth().height(3.dp))
                        ButtonExample(strip,focus,width,Modifier)
                    }
                }
                Spacer(Modifier.height(18.dp))
                Label(focus.title + if (enabled) "" else " · Выкл.",19,bold=true)
                Spacer(Modifier.height(7.dp))
                val description = when {
                    error -> "Не удалось сохранить изменение. Проверьте свободное место."
                    moving -> "Перемещайте кнопку стрелками. Она останется на своей стороне от паузы."
                    focus == NIGHT -> "Слушайте видео или эфир с чёрным экраном. Чтобы вернуть изображение, нажмите ОК или Назад."
                    focus == AUDIO && !enabled -> "Нажмите ОК, чтобы выбирать звуковую дорожку в плеере, если у видео есть несколько озвучек."
                    !enabled -> "Нажмите ОК, чтобы вернуть кнопку на её место."
                    focus in strip.overflow -> "На панели с чатом мало места. Эта кнопка будет в меню «Ещё»."
                    focus == CHANNEL -> "Откройте страницу автора. «Назад» вернёт к тому же кадру на паузе."
                    focus == DETAILS -> "Описание и главы откроются рядом с видео."
                    focus == SAVE -> "Сохраняйте Shorts в библиотеке на этом устройстве."
                    focus == DIM -> "Приглушите яркость видео, чтобы читать чат эфира. Изображение останется видимым."
                    focus == EDGE -> "Возвращайтесь к прямому эфиру после перемотки, если она доступна."
                    focus == SPEED -> "Выбирайте скорость для текущего видео."
                    focus == CAPTIONS -> "Включайте и меняйте субтитры, если они есть у видео."
                    else -> "Выбирайте язык или озвучку у видео с несколькими звуковыми дорожками."
                }
                Label(description,15,Muted,lines=3,modifier=Modifier.height((54f * LocalDensity.current.fontScale + 4f).dp))
            }
        }
        Row(Modifier.height(28.dp).padding(start=5.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            EditorKey("ОК")
            Label(when { moving -> "Готово"; enabled -> "Скрыть"; else -> "Показать" },13,Muted)
            if (moving || canMove) Spacer(Modifier.width(12.dp))
            if (moving) {
                EditorKey("Назад")
                Label("Отмена",13,Muted)
            } else if (canMove) {
                EditorKey("Удержание ОК")
                Label("Переместить",13,Muted)
            }
        }
    }
}

@Composable
private fun EditorKey(text: String) {
    Label(text,11,White,true,modifier=Modifier.border(1.dp,Muted.copy(.55f),RoundedCornerShape(5.dp))
        .padding(horizontal=5.dp,vertical=2.dp))
}

@Composable
private fun EditorScene(library: Library) {
    PreviewScene(previewPlayhead(previewElapsed(library.flag("motion"))),0,Modifier.fillMaxSize())
}
