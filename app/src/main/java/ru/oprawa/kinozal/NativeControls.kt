package ru.oprawa.kinozal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import ru.oprawa.kinozal.NativeAction.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val foreground = Color(0xFFF7F8F9)
private val ink = Color(0xFF101214)
private val muted = Color(0xFFB7BABD)
private val progress = Color(0xFFFF3347)
private val mint = Color(0xFF85E7C3)

@Composable
private fun TransportText(value: String, size: Int = 15, color: Color = foreground, bold: Boolean = false,
                  modifier: Modifier = Modifier, lines: Int = 1) {
    Text(value, modifier, color = color, fontSize = size.sp, lineHeight = (size * 1.24f).sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun BoxScope.NativeOverlay(s: NativeSession, markers: List<Segment>, dockedChoices: Boolean) {
    val error = s.error
    if (error != null) {
        Column(Modifier.align(Alignment.Center).background(ink,RoundedCornerShape(20.dp)).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            TransportText(error, 21, bold = true)
            Spacer(Modifier.height(20.dp))
            TransportText("Повторить", 16, ink, true, Modifier.background(foreground, CircleShape).padding(24.dp, 10.dp))
        }
        return
    }
    when (s.panel) {
        NativePanel.HIDDEN -> {
            val duration = s.noticeDuration
            if (s.notice != null && duration != null) {
                Row(Modifier.align(Alignment.TopCenter).padding(top = 28.dp)
                    .background(Color(0xEB17191D), RoundedCornerShape(13.dp)).padding(15.dp, 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val seconds = if (duration < 1000) "< 1" else ((duration + 500) / 1000).toString()
                    TransportText(if (s.canUndo) "Интеграция пропущена · $seconds с" else "Интеграция · $seconds с", 15, bold = true)
                    TransportText(if (s.canUndo) "Вернуть" else "Пропустить", 14, ink, true,
                        Modifier.background(foreground, CircleShape).padding(13.dp, 6.dp))
                }
            } else if (s.ended) {
                Column(Modifier.align(Alignment.Center).background(ink, RoundedCornerShape(20.dp)).padding(24.dp,16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    TransportText(if (s.live) "Эфир завершён" else "Видео закончилось", 19, bold = true)
                    if (s.live && s.film.youtube) {
                        Spacer(Modifier.height(16.dp))
                        Chip("Проверить запись",true)
                    }
                }
            } else if (s.shortBoost > 1f) {
                TransportText(speedLabel(s.shortBoost),16,bold=true,
                    modifier=Modifier.align(Alignment.TopCenter).padding(top=28.dp)
                        .background(Color(0xE617191D),CircleShape).padding(15.dp,7.dp))
            }
        }
        NativePanel.BAR -> if (s.film.short) ShortTransport(s,markers) else Transport(s,markers)
        NativePanel.SEEK -> Transport(s, markers)
        NativePanel.MORE -> MoreButtons(s)
        NativePanel.CHAPTERS -> ChapterRibbon(s)
        NativePanel.CHOICES -> if (!dockedChoices) SelectTrack(s)
        NativePanel.INFO -> Details(s)
        NativePanel.DISCUSSION -> {
            Box(Modifier.align(Alignment.CenterEnd).fillMaxWidth(.41f).fillMaxHeight().background(Base),
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(350.dp,490.dp)) {
                    Discussion(s.film,s.discussion,s::suspendPlayback,s::transportKey,s::finishReading)
                }
            }
        }
    }
    if (s.reading && s.duration > 0) {
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(.59f).padding(24.dp,42.dp)) {
            Timeline(s.position,s.duration,markers,stamp(s.duration),s.chapters)
        }
    }
    val message = s.message ?: if (s.buffering && (!s.film.short || s.firstFrame)) "Загрузка…" else null
    if (message != null && s.panel != NativePanel.CHOICES) {
        TransportText(message, 16, modifier = Modifier.align(Alignment.Center)
            .background(Color(0xDC131416), CircleShape).padding(20.dp, 10.dp))
    }
}

@Composable
private fun BoxScope.PlayerClock() {
    var time by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60000 - System.currentTimeMillis() % 60000)
            time = LocalTime.now()
        }
    }
    TransportText(time.format(remember { DateTimeFormatter.ofPattern("HH:mm") }), 19,
        bold = true, modifier = Modifier.align(Alignment.TopEnd).padding(36.dp, 24.dp))
}

@Composable
private fun ShortTransport(s: NativeSession, markers: List<Segment>) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = shortControlLayout(maxWidth.value.toInt(),maxHeight.value.toInt())
        val shortScreen = maxHeight < 420.dp
        if (s.clockVisible) PlayerClock()
        ShortCard(layout,shortScreen,s.strip,s)
        if (s.shortHint) {
            TransportText("Следующий ролик  ↓",14,bold=true,
                modifier=Modifier.align(Alignment.BottomEnd).widthIn(max=layout.gutter.dp)
                    .padding(end=if(shortScreen) 12.dp else 26.dp,bottom=if(shortScreen) 10.dp else 26.dp)
                    .background(Color(0xE6131519),CircleShape).padding(13.dp,6.dp))
        }
        if (s.duration > 0) {
            Box(Modifier.align(Alignment.BottomCenter).width(layout.frame.dp)) {
                Timeline(s.position,s.duration,markers,null)
            }
        }
    }
}

@Composable
internal fun BoxScope.ShortPlayerButtonPreview(library: Library) {
    val strip = remember(library,library.revision,library.signedIn) {
        val commands = listOf(if (library.signedIn) LIKE else SAVE, CHANNEL, DETAILS, COMMENTS, QUALITY, SPEED)
        library.playerButtons().layout(commands)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val scale = (maxWidth.value / 960f).coerceIn(.1f, 1f)
        CompositionLocalProvider(LocalDensity provides Density(density.density * scale,density.fontScale)) {
            ShortCard(shortControlLayout(960,540),false,strip,null)
        }
    }
}

@Composable
private fun BoxScope.ShortCard(layout: ShortControlLayout, shortScreen: Boolean, strip: PlayerStrip, s: NativeSession?) {
    val film = s?.byline
    val author = film?.author ?: "Лесные истории"
    val selected = strip.anchor(s?.command ?: PLAY)
    val actions = strip.actions
    val range = visibleTrackRange(actions.size,actions.indexOf(selected),layout.capacity)
    Column(Modifier.align(Alignment.CenterEnd).padding(end=((layout.gutter-layout.card)/2).dp)
        .width(layout.card.dp).background(Color(0xF6131519),RoundedCornerShape(19.dp))
        .padding(vertical=if (shortScreen) 12.dp else 19.dp),
        verticalArrangement = Arrangement.spacedBy(if (shortScreen) 8.dp else 12.dp)) {
        if (author.isNotBlank()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                if (film != null && film.youtube) Avatar(film,26)
                TransportText(author,14,modifier=Modifier.weight(1f))
            }
        }
        TransportText(film?.title ?: "Котики у озера",if(shortScreen) 17 else 20,bold=true,
            modifier=Modifier.padding(horizontal=18.dp),lines=if (shortScreen) 3 else 4)
        Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) {
            if (range.first > 0) ShortChevron(false,Modifier.align(Alignment.CenterStart))
            Row(horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                for (i in range) TransportButton(s,actions[i],selected == actions[i],
                    Modifier.size(layout.diameter.dp),compact=true)
            }
            if (range.last < actions.lastIndex) ShortChevron(true,Modifier.align(Alignment.CenterEnd))
        }
        val label = when (selected) {
            PLAY -> if (s?.playing != false) "Пауза" else "Воспроизвести"
            LIKE -> if (s?.shortLiked == true) "Убрать отметку" else selected.title
            SAVE -> if (s?.saved == true) "Убрать закладку" else selected.title
            QUALITY -> s?.videoQuality?.buttonLabel ?: "Авто"
            SPEED -> "Скорость · ${speedLabel(s?.speed ?: 1f)}"
            else -> selected.title
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TransportText(label,14,modifier=Modifier.weight(1f))
            if (s != null && s.duration > 0 && layout.card >= 260) {
                TransportText("${stamp(s.position)} / ${stamp(s.duration)}",13,muted)
            }
        }
    }
}

@Composable
private fun ShortChevron(next: Boolean, modifier: Modifier) {
    Canvas(modifier.width(18.dp).height(16.dp)) {
        val dx = if (next) 2.dp.toPx() else -2.dp.toPx()
        val mid = Offset(center.x + dx,center.y)
        for (dy in listOf(-4.dp.toPx(),4.dp.toPx())) {
            drawLine(muted,Offset(center.x - dx,center.y + dy),mid,1.8.dp.toPx(),StrokeCap.Round)
        }
    }
}

@Composable
private fun BoxScope.Transport(s: NativeSession, markers: List<Segment>) {
    val seeking = s.panel == NativePanel.SEEK
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
        0f to if (seeking) Color.Transparent else Color(0x99000000),
        .26f to Color.Transparent, .46f to Color.Transparent, 1f to Color(0xFA000000)
    )))
    if (!seeking && s.clockVisible) PlayerClock()
    if (!seeking && !s.live && s.buttonTarget == NIGHT)
        TransportText(NIGHT.title,14,bold = true,modifier = Modifier.align(Alignment.TopStart)
            .padding(start=24.dp,top=21.dp).background(ink,CircleShape).padding(12.dp,5.dp))
    if (s.live && !seeking) {
        Row(Modifier.align(Alignment.TopStart).padding(start = 24.dp, top = 21.dp,
            end = if (s.clockVisible) 115.dp else 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            TransportText(if(s.liveDelay == 0L) "В ЭФИРЕ" else "С ЗАДЕРЖКОЙ", 12, bold = true,
                modifier = Modifier.background(if(s.liveDelay == 0L) Color(0xFFE8203B) else Color(0xFF77411F),
                    RoundedCornerShape(6.dp)).padding(9.dp,4.dp))
            if (s.byline.youtube) Avatar(s.byline,32)
            Column(Modifier.weight(1f)) {
                TransportText(s.byline.title,18,bold = true,lines = 2)
                if (s.byline.author.isNotBlank()) TransportText(s.byline.author,13,muted)
            }
        }
    }
    val length = if (s.live) s.liveEdge else s.duration
    Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(if(s.live && s.chatOn) 20.dp else 38.dp, 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (seeking) {
            val frac = (s.cursor.toFloat() / length.coerceAtLeast(1)).coerceIn(0f,1f)
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 55.dp)) {
                Column(Modifier.width(202.dp).offset(x = (maxWidth - 202.dp) * frac),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    s.board?.at(s.cursor)?.let {
                        ChapterPreview(it,Modifier.width(172.dp).aspectRatio(16f/9).clip(Corner))
                    }
                    val target = when {
                        !s.live -> stamp(s.cursor)
                        s.cursor >= length -> "К эфиру"
                        else -> "−" + stamp(length - s.cursor)
                    }
                    TransportText(target, 18, ink, true,
                        Modifier.background(foreground, RoundedCornerShape(10.dp)).padding(13.dp,6.dp))
                    s.chapters.getOrNull(s.currentChapter(s.cursor))?.let {
                        TransportText(it.title,14,bold = true)
                    }
                }
            }
        } else if (!s.live) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                if (s.film.replay) TransportText("ЗАПИСЬ", 12, bold = true,
                    modifier = Modifier.background(Color(0xDB2D383F),RoundedCornerShape(6.dp)).padding(9.dp,4.dp))
                if (s.byline.youtube) Avatar(s.byline,30)
                TransportText(s.byline.author,16,bold = true,modifier = Modifier.weight(1f))
                s.chapters.getOrNull(s.currentChapter())?.let {
                    TransportText("${it.title}  ↓",14,bold = true,modifier = Modifier.widthIn(max = 346.dp)
                        .background(Color(0xD91B1D1F),CircleShape).padding(13.dp,6.dp))
                }
            }
            TransportText(s.byline.title,27,bold = true,lines = 2)
        }
        if (s.live) {
            if (length > 0 && (seeking || s.liveDelay > 0)) {
                val point = if (seeking) s.cursor else length - s.liveDelay
                Timeline(point,length,emptyList(),"Эфир",startLabel = if (seeking) "−" + stamp(length)
                    else "−" + stamp(s.liveDelay))
            }
            val hint = when (s.buttonTarget) {
                NIGHT -> NIGHT.title
                DIM -> if (s.dim) "Снять затемнение" else "Затемнить экран"
                else -> null
            }
            if (!seeking && hint != null) TransportText(hint,14,bold = true,
                modifier = Modifier.background(ink,CircleShape).padding(12.dp,5.dp))
        } else if (length > 0) {
            Timeline(if (seeking) s.cursor else s.position,length,markers,stamp(length),s.chapters)
        }
        if (!seeking) {
            Spacer(Modifier.height(1.dp))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val width = maxWidth.value.toInt()
                val strip = s.displayStrip(width)
                SideEffect { s.fitButtons(width) }
                TransportButtons(strip,strip.anchor(s.command),s)
            }
        }
    }
}

internal data class TimelinePart(val start: Long, val end: Long, val marks: List<Segment>) {
    fun active(time: Long, duration: Long) = time >= start && (time < end || end == duration)
}

internal fun timelineParts(duration: Long, chapters: List<NativeChapter>, marks: List<Segment>): List<TimelinePart> {
    if (duration <= 0) return emptyList()
    val points = (listOf(0L,duration) + chapters.map { it.start }.filter { it in 1L until duration })
        .distinct().sorted()
    return points.zipWithNext { start, end ->
        TimelinePart(start,end,marks.mapNotNull { m ->
            val left = maxOf(start,m.start)
            val right = minOf(end,m.end)
            if (left < right) Segment(left,right) else null
        })
    }
}

@Composable
internal fun Timeline(point: Long, length: Long, markers: List<Segment>, end: String?,
                      chapters: List<NativeChapter> = emptyList(), startLabel: String? = null) {
    val parts = remember(length,chapters,markers) { timelineParts(length,chapters,markers) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (end != null) TransportText(startLabel ?: stamp(point),14,bold = true,modifier = Modifier.widthIn(min = if (length >= 3600000) 58.dp else 39.dp))
        Canvas(Modifier.weight(1f).height(18.dp)) {
            fun x(time: Long) = (time.toFloat() / length.coerceAtLeast(1)).coerceIn(0f,1f) * size.width
            val y = center.y
            val cursor = point.coerceIn(0L,length.coerceAtLeast(0))
            for (part in parts) {
                // Inset the painted edges only. The cursor and markers always use absolute time.
                val a = x(part.start)
                val b = x(part.end)
                val gap = minOf(2.4.dp.toPx(), (b - a) * .22f)
                val left = if (part.start == 0L) a else a + gap
                val right = if (part.end == length) b else b - gap
                val current = parts.size > 1 && part.active(cursor,length)
                val h = if (current) 7.dp.toPx() else 4.dp.toPx()
                drawLine(if (current) Color(0xCAE4E4E7) else Color(0x88E4E4E7), Offset(left,y),Offset(right,y),h)
                val played = minOf(right,x(cursor))
                if (played > left) drawLine(progress,Offset(left,y),Offset(played,y),h)
                for (m in part.marks) {
                    val minWidth = minOf(1.5.dp.toPx(), right - left)
                    val from = x(m.start).coerceIn(left,maxOf(left,right-minWidth))
                    val to = minOf(right,maxOf(x(m.end),from + minWidth))
                    drawLine(mint,Offset(from,y),Offset(to,y),h)
                }
            }
            drawCircle(progress,6.dp.toPx(),Offset(x(point),y))
        }
        if (end != null) TransportText(end,14,bold = true)
    }
}

@Composable
internal fun TransportButtons(strip: PlayerStrip, selected: NativeAction, s: NativeSession? = null) {
    Box(Modifier.fillMaxWidth()) {
        for ((buttons,side) in listOf(strip.left to Alignment.CenterStart,strip.right to Alignment.CenterEnd)) {
            if (buttons.isEmpty()) continue
            Row(Modifier.align(side).background(Color(0xE5131416),CircleShape).padding(strip.gap.dp),
                horizontalArrangement = Arrangement.spacedBy(strip.gap.dp)) {
                for (action in buttons) TransportButton(s, action, selected == action)
            }
        }
        TransportButton(s, PLAY, selected == PLAY, Modifier.align(Alignment.Center))
    }
}

@Composable
private fun TransportButton(s: NativeSession?, action: NativeAction, selected: Boolean,
                            modifier: Modifier = Modifier, compact: Boolean = false) {
    val color = if (selected) ink else foreground
    val playing = s?.playing != false
    val language = s?.activeLanguage(action)
    val quality = if (action == QUALITY) s?.videoQuality else null
    val enabled = when (action) {
        CAPTIONS -> language != null && !language.off
        DIM -> s?.dim == true
        SAVE -> s?.saved == true
        LIKE -> s?.shortLiked == true
        CHAT -> s?.chatOn == true
        else -> false
    }
    val name = when (action) {
        PLAY -> if (playing) "Пауза" else "Воспроизвести"
        CHANNEL -> "Открыть канал " + s?.byline?.author.orEmpty()
        SAVE -> if (enabled) "Убрать из сохранённых" else action.title
        LIKE -> if (enabled) "Убрать отметку «Нравится»" else action.title
        DIM -> if (enabled) "Светлее" else "Темнее"
        CHAT -> if (enabled) "Скрыть чат" else "Показать чат"
        QUALITY -> quality?.let { "${action.title}, ${it.status}" } ?: action.title
        else -> if (language != null) "${action.title}, ${language.description}" else action.title
    }
    val label = when (action) {
        QUALITY -> quality?.buttonLabel ?: "Авто"
        EDGE -> action.title
        SPEED -> {
            val speed = s?.speed ?: LocalLibrary.current.defaultSpeed
            if (speed != 1f) speedLabel(speed) else ""
        }
        else -> ""
    }
    val accessible = if (s == null) Modifier else Modifier.highlight(selected).semantics { contentDescription = name }
    Box(modifier.height(if (action == PLAY) 56.dp else 44.dp).width(playerButtonWidth(action).dp)
        .then(accessible).background(if (selected) foreground else Color(0xFF25272B), CircleShape),
        contentAlignment = Alignment.Center) {
        when {
            !compact && label.isNotEmpty() -> TransportText(label, if(action == SPEED) 12 else 14,color,true)
            action == PLAY && !playing -> Canvas(Modifier.size(21.dp)) {
                drawPath(Path().apply {
                    moveTo(size.width * .18f,0f)
                    lineTo(size.width, center.y)
                    lineTo(size.width * .18f,size.height)
                    close()
                }, color)
            }
            else -> PlayerGlyph(action,if(enabled && !selected) mint else color,
                Modifier.size(if(action == PLAY) 29.dp else 24.dp))
        }
        if (enabled) Box(Modifier.align(Alignment.BottomCenter).padding(bottom=6.dp).size(12.dp,2.dp)
            .background(if (selected) ink else mint,CircleShape))
    }
}

@Composable
private fun BoxScope.MoreButtons(s: NativeSession) {
    Column(Modifier.align(Alignment.CenterEnd).padding(end = 22.dp).width(264.dp)
        .background(Color(0xF8121417), RoundedCornerShape(21.dp)).padding(17.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        TransportText("Ещё",21,bold = true,modifier = Modifier.padding(start=9.dp,bottom=9.dp))
        for ((index,action) in s.strip.overflow.withIndex()) {
            val text = when (action) {
                SAVE -> if (s.saved) "Убрать из сохранённых" else action.title
                LIKE -> if (s.shortLiked) "Убрать отметку" else action.title
                QUALITY -> "${action.title} · ${s.videoQuality.buttonLabel}"
                DIM -> if (s.dim) "Светлее" else "Темнее"
                else -> action.title
            }
            Option(text,index == s.moreIndex)
        }
    }
}

@Composable
internal fun BoxScope.SelectTrack(s: NativeSession, docked: Boolean = false) {
    val languages = s.command == AUDIO || s.command == CAPTIONS
    val showStatus = languages || s.command == QUALITY
    val enlarged = LocalDensity.current.fontScale > 1.16f
    val count = if (showStatus) (if(enlarged) 6 else 7) else 8
    val rows = visibleTrackRange(s.options.size,s.selection,count)
    val scrolling = showStatus && s.options.size > count
    val title = when (s.command) {
        AUDIO -> "Звуковая дорожка"
        CAPTIONS -> "Субтитры"
        else -> s.command.title
    }
    val pane = if (docked) Modifier.align(Alignment.Center).fillMaxWidth()
        else Modifier.align(Alignment.CenterEnd).padding(end = 36.dp)
            .width(if (showStatus) 336.dp else 278.dp).background(Color(0xFA121417),RoundedCornerShape(21.dp))
    Column(pane.padding(17.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth().padding(start=9.dp,end=8.dp,bottom=if(showStatus) 0.dp else 9.dp),
            verticalAlignment=Alignment.CenterVertically) {
            TransportText(title,if(languages && enlarged) 18 else 21,bold=true,modifier=Modifier.weight(1f))
            if(scrolling) TransportText("${s.selection+1} / ${s.options.size}",12,muted,
                modifier=Modifier.padding(start=5.dp))
        }
        if (languages) {
            val current = s.activeLanguage(s.command)
            val status = when {
                s.options.isEmpty() -> "Нет доступных дорожек"
                current?.off == true -> "Сейчас выключены"
                current != null -> "Сейчас · ${current.description}"
                else -> "Автоматический выбор"
            }
            TransportText(status,13,muted,modifier=Modifier.padding(start=9.dp,end=6.dp,bottom=8.dp),lines=2)
        } else if (s.command == QUALITY) {
            TransportText(s.videoQuality.status,13,muted,modifier=Modifier.padding(start=9.dp,end=6.dp,bottom=8.dp),lines=2)
        }
        Box(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(end=if(scrolling) 10.dp else 0.dp),
                verticalArrangement=Arrangement.spacedBy(3.dp)) {
                for (index in rows) TrackChoiceRow(s,index,languages,enlarged)
            }
            val total = s.options.size
            if(scrolling) {
                Canvas(Modifier.matchParentSize().padding(vertical=6.dp)) {
                    val x = size.width - 1.5.dp.toPx()
                    val thickness = 3.dp.toPx()
                    val thumb = (size.height * rows.count() / total).coerceAtLeast(18.dp.toPx())
                    val top = (size.height - thumb) * rows.first / (total - rows.count())
                    drawLine(Color(0xFF34373C),Offset(x,0f),Offset(x,size.height),thickness,StrokeCap.Round)
                    drawLine(muted,Offset(x,top),Offset(x,top+thumb),thickness,StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun TrackChoiceRow(s: NativeSession, index: Int, languages: Boolean, enlarged: Boolean) {
    val item = s.options.getOrNull(index) ?: return
    val focus = s.selection == index
    val color = if (focus) ink else foreground
    val rowHeight = if(!languages) 43.dp else if(enlarged) 55.dp else 51.dp
    val background = when {
        focus -> foreground
        languages && item.active -> Color(0xFF243331)
        else -> Color.Transparent
    }
    Row(Modifier.fillMaxWidth().height(rowHeight).highlight(focus)
        .background(background,RoundedCornerShape(11.dp)).padding(horizontal=12.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            TransportText(item.label,15,color,true)
            if(item.detail.isNotBlank()) TransportText(item.detail,13,if(focus) ink else muted)
        }
        if(s.command == QUALITY && !item.active && item.label == s.videoQuality.currentLabel) {
            TransportText("Сейчас",13,if (focus) ink else mint,modifier=Modifier.padding(end=8.dp))
        }
        if(item.active) TransportText("✓",18,if(languages && !focus) mint else color,true,Modifier.padding(start=6.dp))
    }
}

@Composable
private fun BoxScope.Details(s: NativeSession) {
    val scroll = rememberScrollState(s.infoScroll)
    val font = readingSizes[LocalLibrary.current.readingSize]
    val film = s.byline
    val description = remember(s.description, s.chapters, film.title) {
        descriptionForReading(film.title,s.description,s.chapters)
    }
    LaunchedEffect(s.infoScroll) { scroll.scrollTo(s.infoScroll) }
    val limit = scroll.maxValue
    SideEffect { s.infoMax = limit.takeUnless { it == Int.MAX_VALUE } ?: 0 }
    Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(.41f)
        .background(ink).padding(30.dp, 40.dp).onSizeChanged { s.infoStep = it.height * 3 / 4 }
        .verticalScroll(scroll),verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (film.youtube) Avatar(film,38)
            Column(Modifier.weight(1f)) {
                TransportText(film.author, 16, bold = true)
                val metadata = listOf(film.publishedText.ifBlank { ageOf(film) },
                    if (s.duration > 0 && !s.live) stamp(s.duration) else "").filter { it.isNotBlank() }
                if (metadata.isNotEmpty()) TransportText(metadata.joinToString("  ·  "),13,muted)
            }
        }
        TransportText(film.title, 22, bold = true,lines = Int.MAX_VALUE)
        if (description.isNotBlank()) TransportText(description,font,lines = Int.MAX_VALUE)
    }
}

@Composable
private fun BoxScope.ChapterRibbon(s: NativeSession) {
    val indices = visibleChapters(s.chapter, s.chapters.size)
    val current = s.currentChapter()
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
        0f to Color.Transparent, .44f to Color.Transparent, .78f to Color(0xE70B0C0D), 1f to Base)))
    Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(38.dp,30.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
            TransportText("Главы",17,bold = true)
            TransportText("Ещё видео  ↓",15,bold = true)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(13.dp),
            verticalAlignment = Alignment.Bottom) {
            for (index in indices) {
                val item = s.chapters[index]
                val focused = index == s.chapter
                val end = s.chapters.getOrNull(index + 1)?.start ?: s.duration
                val frame = s.board?.at(item.start, end)
                if (frame == null) {
                    val text = if (focused) ink else foreground
                    Column(Modifier.weight(1f).highlight(focused).height(84.dp)
                        .background(if (focused) foreground else Color(0xE42C3037), Corner)
                        .padding(13.dp,10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            TransportText(stamp(item.start),15,text,true)
                            if (current == index) TransportText("Сейчас",12,if (focused) ink else mint,true)
                        }
                        TransportText(item.title,15,text,focused,lines = 2)
                    }
                    continue
                }
                Column(Modifier.weight(1f).highlight(focused),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f/9).border(2.dp,
                        if (focused) foreground else Color.Transparent, Corner).padding(4.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Panel)) {
                        ChapterPreview(frame, Modifier.fillMaxSize())
                        if (current == index) TransportText("Сейчас",12,ink,true,
                            Modifier.align(Alignment.TopStart).padding(7.dp)
                                .background(foreground,CircleShape).padding(8.dp,3.dp))
                        TransportText(stamp(item.start),13,bold = true,modifier = Modifier.align(Alignment.BottomEnd)
                            .padding(6.dp).background(Color(0xDA000000),RoundedCornerShape(4.dp)).padding(5.dp,2.dp))
                    }
                    TransportText(item.title,15,if (focused) foreground else muted,focused,
                        modifier = Modifier.height(39.dp),lines = 2)
                }
            }
            repeat((4 - s.chapters.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
        }
    }
}
