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
internal fun BoxScope.NativeOverlay(s: NativeSession, markers: List<Segment>, sponsorStatus: String, dockedChoices: Boolean) {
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
                TransportText(if (s.live) "Эфир завершён" else "Видео закончилось", 19, bold = true,
                    modifier = Modifier.align(Alignment.Center).background(ink, CircleShape).padding(22.dp, 12.dp))
            }
        }
        NativePanel.BAR, NativePanel.SEEK -> Transport(s, markers, sponsorStatus)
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
    val message = s.message ?: if (s.buffering) "Загрузка…" else null
    if (message != null && s.panel != NativePanel.CHOICES) {
        TransportText(message, 16, modifier = Modifier.align(Alignment.Center)
            .background(Color(0xDC131416), CircleShape).padding(20.dp, 10.dp))
    }
}

@Composable
private fun BoxScope.Transport(s: NativeSession, markers: List<Segment>, sponsorStatus: String) {
    val seeking = s.panel == NativePanel.SEEK
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
        0f to if (seeking) Color.Transparent else Color(0x99000000),
        .26f to Color.Transparent, .46f to Color.Transparent, 1f to Color(0xFA000000)
    )))
    if (!seeking) {
        if (!s.live && !s.film.short && sponsorStatus.isNotBlank()) {
            TransportText(sponsorStatus,14,foreground,bold = true,
                modifier = Modifier.align(Alignment.TopStart).padding(36.dp,27.dp).fillMaxWidth(.65f))
        }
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
    Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(if(s.live && s.chatOn) 20.dp else 38.dp, 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (seeking) {
            val frac = (s.cursor.toFloat() / s.duration.coerceAtLeast(1)).coerceIn(0f,1f)
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 55.dp)) {
                Column(Modifier.width(202.dp).offset(x = (maxWidth - 202.dp) * frac),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    s.board?.at(s.cursor)?.let {
                        ChapterPreview(it,Modifier.width(172.dp).aspectRatio(16f/9).clip(Corner))
                    }
                    TransportText(stamp(s.cursor), 18, ink, true,
                        Modifier.background(foreground, RoundedCornerShape(10.dp)).padding(13.dp,6.dp))
                    s.chapters.getOrNull(s.currentChapter(s.cursor))?.let {
                        TransportText(it.title,14,bold = true)
                    }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                if (s.live) TransportText(if(s.liveDelay == 0L) "В ЭФИРЕ" else "С ЗАДЕРЖКОЙ", 12, bold = true,
                    modifier = Modifier.background(if(s.liveDelay == 0L) Color(0xFFE8203B) else Color(0xFF534239),
                        RoundedCornerShape(6.dp)).padding(9.dp,4.dp))
                if (s.byline.youtube) Avatar(s.byline,30)
                TransportText(s.byline.author,16,bold = true,modifier = Modifier.weight(1f))
                s.chapters.getOrNull(s.currentChapter())?.let {
                    TransportText("${it.title}  ↓",14,bold = true,modifier = Modifier.widthIn(max = 346.dp)
                        .background(Color(0xD91B1D1F),CircleShape).padding(13.dp,6.dp))
                }
            }
            TransportText(s.byline.title,27,bold = true,lines = 2)
        }
        if (s.duration > 0) {
            Timeline(if (seeking) s.cursor else s.position, s.duration, markers,
                if (!s.live) stamp(s.duration) else if (s.liveDelay > 0) "−" + stamp(s.liveDelay) else "Эфир",s.chapters)
        }
        if (!seeking) {
            Spacer(Modifier.height(1.dp))
            Box(Modifier.fillMaxWidth()) {
                val center = s.actions.indexOf(PLAY)
                Group(s, s.actions.take(center), Modifier.align(Alignment.CenterStart))
                Button(s, PLAY, Modifier.align(Alignment.Center))
                Group(s, s.actions.drop(center + 1), Modifier.align(Alignment.CenterEnd))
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
internal fun Timeline(point: Long, length: Long, markers: List<Segment>, end: String,
                      chapters: List<NativeChapter> = emptyList()) {
    val parts = remember(length,chapters,markers) { timelineParts(length,chapters,markers) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TransportText(stamp(point),14,bold = true,modifier = Modifier.widthIn(min = if (length >= 3600000) 58.dp else 39.dp))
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
        TransportText(end,14,bold = true)
    }
}

@Composable
private fun Group(s: NativeSession, actions: List<NativeAction>, modifier: Modifier) {
    if (actions.isEmpty()) return
    Row(modifier.background(Color(0xE5131416),CircleShape).padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        for (action in actions) Button(s, action, Modifier)
    }
}

@Composable
private fun Button(s: NativeSession, action: NativeAction, modifier: Modifier) {
    val selected = s.command == action
    val compact = s.live && s.chatOn
    val color = if (selected) ink else foreground
    val language = s.activeLanguage(action)
    val name = if (action == PLAY) {
        if (s.playing) "Пауза" else "Воспроизвести"
    } else if (action == CHANNEL) "Открыть канал ${s.byline.author}"
    else if (language != null) "${action.title}, ${language.description}" else action.title
    val label = when (action) {
        QUALITY -> if (s.height > 0) "${s.height}p" else "Авто"
        SAVE -> if (s.saved) "Сохранено" else "Сохранить"
        CHANNEL, EDGE -> action.title
        SPEED -> if (s.speed != 1f) speedLabel(s.speed) else ""
        CHAT -> action.title
        DIM -> if (s.dim) "Светлее" else "Темнее"
        else -> ""
    }
    val diameter = if (action == PLAY) 56.dp else 44.dp
    Box(modifier.height(diameter).widthIn(min = diameter)
        .highlight(selected).semantics { contentDescription = name }
        .background(if (selected) foreground else Color(0xFF25272B), CircleShape),
        contentAlignment = Alignment.Center) {
        when {
            action == CAPTIONS || action == AUDIO -> {
                Column(Modifier.width(if(s.live && s.chatOn) 75.dp else 106.dp).padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    TransportText(action.title,13,color,true)
                    val enabled = action == CAPTIONS && language != null && !language.off
                    val state = language?.compact ?: if (action == CAPTIONS) "Выкл." else "Авто"
                    TransportText(state,12,
                        if (selected) ink else if (enabled) mint else muted, enabled)
                }
            }
            action == DIM && compact -> Canvas(Modifier.size(19.dp)) {
                drawCircle(color, style = androidx.compose.ui.graphics.drawscope.Stroke(1.7.dp.toPx()))
                drawArc(color, if (s.dim) 90f else -90f, 180f, true)
            }
            label.isNotEmpty() -> TransportText(label, if (compact) 13 else 14,
                if(action == CHAT && s.chatOn && !selected) mint else color, true,
                Modifier.padding(horizontal = if(compact) 8.dp else 13.dp))
            action == DETAILS -> {
                Canvas(Modifier.size(19.dp)) {
                    drawCircle(color, style = androidx.compose.ui.graphics.drawscope.Stroke(1.7.dp.toPx()))
                }
                TransportText("i",14,color,true)
            }
            action == COMMENTS -> Canvas(Modifier.size(19.dp)) {
                val w = size.width
                val h = size.height
                val pen = 1.65.dp.toPx()
                drawPath(Path().apply {
                    moveTo(0f,h)
                    lineTo(0f,0f)
                    lineTo(w,0f)
                    lineTo(w,.79f*h)
                    lineTo(.23f*w,.79f*h)
                    close()
                },color,style = androidx.compose.ui.graphics.drawscope.Stroke(pen,join = StrokeJoin.Round))
                drawLine(color,Offset(.21f*w,.27f*h),Offset(.79f*w,.27f*h),pen)
                drawLine(color,Offset(.21f*w,.51f*h),Offset(.58f*w,.51f*h),pen)
            }
            action == SPEED -> Canvas(Modifier.size(21.dp)) {
                drawArc(color, 145f, 250f, false, style = androidx.compose.ui.graphics.drawscope.Stroke(1.9.dp.toPx()))
                drawLine(color, Offset(size.width * .42f,size.height * .63f),
                    Offset(size.width * .72f,size.height * .34f),2.dp.toPx(),StrokeCap.Round)
            }
            else -> Canvas(Modifier.size(21.dp)) {
                if (s.playing) {
                    for (left in listOf(.11f,.58f)) drawRoundRect(color, Offset(size.width * left,0f),
                        Size(size.width * .31f,size.height),CornerRadius(1.8.dp.toPx()))
                } else drawPath(Path().apply {
                    moveTo(size.width * .18f,0f)
                    lineTo(size.width, center.y)
                    lineTo(size.width * .18f,size.height)
                    close()
                }, color)
            }
        }
    }
}

@Composable
internal fun BoxScope.SelectTrack(s: NativeSession, docked: Boolean = false) {
    val languages = s.command == AUDIO || s.command == CAPTIONS
    val enlarged = LocalDensity.current.fontScale > 1.16f
    val count = if (languages) (if(enlarged) 6 else 7) else 8
    val rows = visibleTrackRange(s.options.size,s.selection,count)
    val scrolling = languages && s.options.size > count
    val title = when (s.command) {
        AUDIO -> "Звуковая дорожка"
        CAPTIONS -> "Субтитры"
        else -> s.command.title
    }
    val pane = if (docked) Modifier.align(Alignment.Center).fillMaxWidth()
        else Modifier.align(Alignment.CenterEnd).padding(end = 36.dp)
            .width(if (languages) 336.dp else 278.dp).background(Color(0xFA121417),RoundedCornerShape(21.dp))
    Column(pane.padding(17.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth().padding(start=9.dp,end=8.dp,bottom=if(languages) 0.dp else 9.dp),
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
        if(index == 0 && s.command == QUALITY && item.active && s.height > 0) {
            TransportText("${s.height}p",14,color,modifier=Modifier.padding(end=8.dp))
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
