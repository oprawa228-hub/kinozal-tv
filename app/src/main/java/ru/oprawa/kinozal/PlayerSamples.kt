package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import ru.oprawa.kinozal.Setting.*

private val sampleMarks = listOf(Segment(2300,5400))

@Composable
internal fun BoxScope.PlayerSample(lib: Library,item: Setting,option: Int,tick: Long,motion: Boolean,value: String) {
    val mode = if(item == SKIP) SkipMode.entries[option] else lib.mode
    val timer = panelFrame(tick,if(item==TIMEOUT) timeouts[option] else 0,motion)
    val sponsor = item==SKIP || item==MARKS
    val segment = integrationFrame(tick,mode,motion)
    val speed = if(item==SPEED) speedOptions[option] else 1f
    val start = if(item==RESUME && lib.resume && (lib.signedIn || lib.flag("record"))) 192000L else 0L
    val position = when {
        sponsor -> segment.position
        item==RESUME -> start + tick % 12000
        else -> (speed * (tick % 120000)).toLong()
    }
    PreviewScene(previewPlayhead(position),0,Modifier.fillMaxSize())
    if(item==CAPTION_SIZE) {
        CaptionExample(option)
        return
    }
    if(item==SUBTITLES || item==SOUND) {
        if(item==SUBTITLES && option > 1) {
            val tag = remember(option,value) { languageChoices(true,item.language(lib)).getOrNull(option)?.tag }
            val line = when(tag?.substringBefore('-')) {
                "ru" -> "Солнце уже садится."
                "en" -> "The sun is setting."
                "uk" -> "Сонце вже сідає."
                "fr" -> "Le soleil se couche."
                "de" -> "Die Sonne geht unter."
                "es" -> "El sol se está poniendo."
                else -> value
            }
            CaptionExample(lib.captionSize,line)
        }
        Row(Modifier.align(Alignment.TopEnd).padding(17.dp).background(Base.copy(.87f),CircleShape).padding(14.dp,8.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
            SettingGlyph(item,null,White,Modifier.size(21.dp))
            Label(value,16,bold=true)
        }
        return
    }
    if(sponsor && segment.notice) {
        Row(Modifier.align(Alignment.TopCenter).padding(top=15.dp).background(Base.copy(.92f),Corner).padding(11.dp,7.dp),
            horizontalArrangement=Arrangement.spacedBy(11.dp),verticalAlignment=Alignment.CenterVertically) {
            Label(if(mode==SkipMode.AUTO) "Интеграция пропущена" else "Интеграция",14,bold=true)
            Label(if(mode==SkipMode.AUTO) "Вернуть" else "Пропустить",13,Base,true,
                modifier=Modifier.background(White,CircleShape).padding(10.dp,5.dp))
        }
    }
    if(!timer.showPanel) return
    if(timer.remaining>0) Label("${timer.remaining} с",16,bold=true,modifier=Modifier.align(Alignment.TopEnd).padding(16.dp)
        .background(Base.copy(.79f),CircleShape).padding(12.dp,7.dp))
    Box(Modifier.fillMaxSize().background(exampleShade))
    Column(Modifier.align(Alignment.BottomCenter).padding(20.dp,16.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            val label = when {
                item==RESUME -> if(start>0) "Продолжить с "+stamp(start) else "С начала"
                sponsor -> "Пример разметки"
                else -> "Закат у озера"
            }
            Label(label,19,bold=true,modifier=Modifier.weight(1f))
            if(item == QUALITY || item == SPEED && speed!=1f)
                Label(value,14,Base,true,modifier=Modifier.background(White,CircleShape).padding(12.dp,6.dp))
        }
        val len = if(sponsor) 10500L else 480000L
        Timeline(if(sponsor || item==RESUME) position else position+86000,len,
            if(sponsor && lib.marks) sampleMarks else emptyList(),stamp(len))
        if(item==TIMEOUT || item==BUTTONS) PlayerButtonPreview(lib)
    }
}

@Composable
internal fun BoxScope.ShortsSample(lib: Library,item: Setting,option: Int,tick: Long,motion: Boolean) {
    val repeat = if(item==REPEAT) option==1 else lib.flag("shortRepeat",false)
    val rate = if(item==BOOST) boostOptions[option] else 1f
    val held = item==BOOST && (!motion || tick%4400 in 1000..3200)
    val fast = held && rate!=1f
    val current = if(item==BOOST) {
        val window = tick%4400
        val extra = (window-1000).coerceIn(0,2200) + (tick/4400)*2200
        tick+((rate-1)*extra).toLong()
    } else tick
    val frame = shortsFrame(current,repeat && item==REPEAT,motion)
    PreviewScene(.3f,1,Modifier.fillMaxSize())
    Box(Modifier.fillMaxSize().background(Base.copy(.85f)))
    Box(Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(9f/16).clipToBounds()) {
        PreviewScene(previewPlayhead(current%4000),frame.current,
            Modifier.fillMaxSize().graphicsLayer { translationY = -frame.slide*size.height })
        if(frame.slide>0) PreviewScene(0f,frame.next,
            Modifier.fillMaxSize().graphicsLayer { translationY = (1-frame.slide)*size.height })
        if(fast) Label(speedLabel(rate),15,bold=true,modifier=Modifier.align(Alignment.TopCenter).padding(top=12.dp)
            .background(Base.copy(.85f),CircleShape).padding(12.dp,5.dp))
        if(item==HINT && lib.shortHint) Label("Следующий ролик  ↓",11,bold=true,
            modifier=Modifier.align(Alignment.BottomCenter).padding(bottom=12.dp).background(Base.copy(.85f),CircleShape).padding(9.dp,5.dp))
        Meter(frame.progress,Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp))
    }
    if(item==AHEAD && lib.flag("shortAhead")) {
        PreviewScene(.3f,frame.next,Modifier.align(Alignment.CenterEnd).padding(end=37.dp).size(73.dp,130.dp).clip(Corner))
    }
    if(item==BOOST || item==HINT && lib.shortHint) {
        val pressed = held || item==HINT && frame.slide>0
        Label(if(item==HINT) "↓" else "→",24,if(pressed) Base else White,true,
            modifier=Modifier.align(Alignment.CenterEnd).padding(end=48.dp)
                .background(if(pressed) White else Panel,CircleShape).padding(13.dp,9.dp))
    }
}
