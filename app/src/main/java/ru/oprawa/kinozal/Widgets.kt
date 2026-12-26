package ru.oprawa.kinozal

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

val Base = Color(0xff0b0c0e)
val Panel = Color(0xff252729)
val Muted = Color(0xffb7bbc1)
val White = Color(0xfff8f9fa)
val Red = Color(0xffed163b)
val Corner = RoundedCornerShape(11.dp)

@Composable
fun Label(text: String, size: Int, color: Color = White, bold: Boolean = false, lines: Int = 1, modifier: Modifier = Modifier) {
    Text(text,modifier,color=color,fontSize=size.sp,lineHeight=(size * if (size >= 32) 1.06 else 1.2).sp,
        maxLines=lines,overflow=TextOverflow.Ellipsis,letterSpacing=(if(size>30) -1.2 else -0.15).sp,
        fontWeight=if(bold) FontWeight.Bold else FontWeight.Normal)
}

fun Modifier.highlight(on: Boolean) = semantics { focused = on }
@Composable
fun Option(text: String, focused: Boolean, selected: Boolean = false) {
    Row(Modifier.fillMaxWidth().height(44.dp).highlight(focused)
        .background(if(focused) White else if(selected) Panel else Color.Transparent, Corner)
        .padding(horizontal=13.dp),verticalAlignment=Alignment.CenterVertically) {
        Label(text,16,if(focused) Base else White,focused,modifier=Modifier.weight(1f))
        if(selected) Label("✓",16,if(focused) Base else White)
    }
}

@Composable
fun Chip(text: String, focused: Boolean, play: Boolean = false) {
    Row(Modifier.highlight(focused).height(39.dp)
        .background(if(focused) White else Panel.copy(.94f),CircleShape)
        .padding(horizontal=if(text=="•••") 11.dp else 17.dp),verticalAlignment=Alignment.CenterVertically) {
        if(play) Icon(Icons.Default.PlayArrow,null,Modifier.size(21.dp).padding(end=3.dp),tint=if(focused) Base else White)
        Label(text,15,if(focused) Base else White,true)
    }
}

@Composable
fun WatchClock() {
    if (!LocalHomePanelVisible.current) return
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while(true) { delay(1000L*(60-now.second)); now = LocalDateTime.now() } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(now.format(DateTimeFormatter.ofPattern("EE, d MMMM",Locale.forLanguageTag("ru"))).replaceFirstChar { it.uppercase() },14)
        Spacer(Modifier.width(10.dp))
        Label(now.format(DateTimeFormatter.ofPattern("HH:mm")),20,bold=true)
    }
}

internal suspend fun prefetchPoster(film: Film) {
    if (!film.youtube || !film.short || film.kind != Kind.VIDEO) return
    val request = posterRequest(film)?.takeIf { it.video } ?: return
    PosterStore.load(request, large = false)
}

// The sample video exists in src/debug only, so release must not link its resource ID.
@SuppressLint("DiscouragedApi")
private fun debugPoster(context: Context): Bitmap? {
    if (!BuildConfig.DEBUG) return null
    val id = context.resources.getIdentifier("iceland", "raw", context.packageName)
    if (id == 0) return null
    val decoder = MediaMetadataRetriever()
    return try {
        context.resources.openRawResourceFd(id).use {
            decoder.setDataSource(it.fileDescriptor, it.startOffset, it.length)
        }
        decoder.getFrameAtTime(2_000_000L)
    } finally { decoder.release() }
}

internal val coverGradient = Brush.linearGradient(
    listOf(Color(0xff3f5363), Color(0xff222c42), Color(0xff162127))
)

@Composable
fun Poster(film: Film, modifier: Modifier = Modifier, large: Boolean = false, backdrop: Brush = coverGradient) {
    val data = rememberPoster(film, large)
    PosterContent(data, film, modifier, large, backdrop)
}

@Immutable
internal data class PosterData(val image: Bitmap?, val request: PosterRequest?, val local: Boolean)

@Composable
internal fun rememberPoster(film: Film, large: Boolean, visible: Boolean = LocalHomePanelVisible.current): PosterData {
    val context = LocalContext.current.applicationContext
    val local = BuildConfig.DEBUG && !film.youtube && film.stream.isEmpty()
    val request = remember(film.id, film.kind, film.youtube, film.thumb, film.short, local, large) {
        if (local) PosterRequest("iceland") else posterRequest(film, large)
    }
    val fullSize = large || (request?.avatar != true && LocalDensity.current.density > 2f)
    val image = if (request == null) null else key(request, fullSize) {
        // A prefetched card can enter the viewport without starting a coroutine.
        // On a miss keep the producer alive while a better cover replaces its fallback.
        val hit = remember { PosterStore.cached(request, fullSize) }
        hit ?: run {
            val complete = remember { booleanArrayOf(false) }
            produceState<Bitmap?>(if (fullSize) PosterStore.cached(request) else null, visible) {
                if (!visible || complete[0]) return@produceState
                val debugFrame: (() -> Bitmap?)? = if (local) ({ debugPoster(context) }) else null
                val bitmap = PosterStore.cached(request, fullSize)
                    ?: PosterStore.load(request, fullSize, debugFrame) { value = it }
                if (bitmap != null) {
                    value = bitmap
                    complete[0] = true
                }
            }.value
        }
    }
    return remember(image,request,local) { PosterData(image,request,local) }
}

@Composable
internal fun PosterContent(data: PosterData, film: Film, modifier: Modifier, large: Boolean, backdrop: Brush = coverGradient) {
    val (image,request,local) = data
    val letterbox = image != null && film.short && image.width < image.height
    val showBackdrop = image == null || image.hasAlpha() || letterbox
    Box(if (showBackdrop) modifier.background(backdrop) else modifier,contentAlignment=Alignment.Center) {
        val content = image
        if (content != null) {
            val scale = if (letterbox) ContentScale.Fit else ContentScale.Crop
            Image(remember(content) { content.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = scale,
                // UHD thumbnails are already decoded near the output size. A single
                // bilinear sample keeps the original pixels and avoids a cubic pass
                // across every moving cover. Preserve the high quality hero/avatar.
                filterQuality = if (LocalUhdCatalog.current && !large && request?.video == true)
                    FilterQuality.Low else FilterQuality.High)
        } else if (film.kind == Kind.CHANNEL) Label(film.title.take(1).uppercase(),14,bold=true)
        else if (!film.youtube && !local && request == null) Label("HLS",26,Muted,true)
    }
}

@Composable
fun Meter(amount: Float, modifier: Modifier) {
    Box(modifier.background(Color.White.copy(.31f),CircleShape)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(amount.coerceIn(0f,1f)).background(Red,CircleShape))
    }
}
private val uploadDateFormat = DateTimeFormatter.ofPattern("d MMM yyyy",Locale.forLanguageTag("ru"))

fun ageOf(film: Film): String {
    if(film.published<=0) return ""
    val minutes = (System.currentTimeMillis()-film.published)/60000
    return when {
        minutes<1 -> "только что"
        minutes<60 -> "$minutes мин назад"
        minutes<1440 -> "${minutes/60} ч назад"
        minutes<10080 -> "${minutes/1440} дн. назад"
        else -> Instant.ofEpochMilli(film.published).atZone(ZoneId.systemDefault()).format(uploadDateFormat)
    }
}

@Composable
fun VideoCard(f: Film, focus: Boolean, lib: Library, modifier: Modifier, compact: Boolean = false) {
    val duration = lib.duration(f)
    val start = lib.start(f)
    Column(modifier.highlight(focus)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f/9)) {
            Poster(f,Modifier.matchParentSize().clip(Corner))
            if(focus) {
                Box(Modifier.matchParentSize().border(3.dp,White,Corner))
                Box(Modifier.align(Alignment.TopEnd).padding(10.dp).size(28.dp).background(Base.copy(.86f),CircleShape),
                    contentAlignment=Alignment.Center) { Label("•••",12,bold=true) }
            }
            if(f.live) Label("Эфир",13,White,true,modifier=Modifier.padding(9.dp).background(Red,RoundedCornerShape(5.dp)).padding(horizontal=7.dp,vertical=3.dp))
            else if(duration>0) Label(stamp(duration),12,White,true,modifier=Modifier.align(Alignment.BottomEnd).padding(9.dp)
                .background(Base.copy(.88f),RoundedCornerShape(5.dp)).padding(horizontal=6.dp,vertical=3.dp))
            if(start > 0 && duration > 0) Meter(start.toFloat()/duration,Modifier.align(Alignment.BottomCenter).fillMaxWidth(.94f).padding(bottom=3.dp).height(3.dp))
        }
        Spacer(Modifier.height(6.dp))
        Label(f.title,if(compact) 15 else 16,bold=true)
        Label(listOf(f.author,ageOf(f)).filter { it.isNotBlank() }.joinToString("  ·  "),13,Muted)
    }
}

internal fun Film.portrait(): Film = if(kind == Kind.CHANNEL || !youtube) this
    else channel() ?: Film("",author,author,kind=Kind.CHANNEL,thumb=authorThumb)

@Composable
fun Avatar(film: Film, diameter: Int = 26) {
    Poster(film.portrait(),Modifier.size(diameter.dp).clip(CircleShape))
}

@Composable
internal fun RichCard(
    film: Film, focused: Boolean, lib: Library, modifier: Modifier,
    compact: Boolean = false, overlay: Boolean = false, split: SplitGridSize? = null,
    readTitle: Boolean = false
) {
    val channel = film.kind == Kind.CHANNEL
    val playlist = film.kind == Kind.PLAYLIST
    val length = lib.duration(film)
    val pos = lib.start(film)
    val date = if (film.live || film.scheduledAt > 0 || film.kind != Kind.VIDEO) "" else if(split != null && film.publishedText.isNotBlank())
        relativeUploadLabel(film.publishedText) else ageOf(film).ifEmpty { film.publishedText }
    // On the split screen the row already budgets the thumbnail and caption. Imposing
    // a second aspect ratio with a smaller max height lets Compose draw over the avatar.
    val cover = if(split != null) Modifier.fillMaxWidth().height(split.poster.dp)
        else Modifier.fillMaxWidth().heightIn(max=if(compact) 159.dp else 156.dp).aspectRatio(16f/9)
    val bounds = if(split != null) Modifier.clipToBounds() else Modifier
    Column(modifier.highlight(focused).then(bounds)) {
        Box(cover
            .clip(Corner).then(if(focused) Modifier.border(3.dp,White,Corner) else Modifier)) {
            if (channel) {
                Box(Modifier.fillMaxSize().background(coverGradient),contentAlignment=Alignment.Center) {
                    Avatar(film,86)
                }
            } else Poster(film,Modifier.matchParentSize())
            val badge = broadcastBadge(film) ?: when {
                playlist -> "Плейлист"
                channel -> "Канал"
                length > 0 -> stamp(length)
                else -> ""
            }
            if(badge.isNotEmpty()) Label(badge,12,White,true,modifier=Modifier
                .align(if(channel) Alignment.TopStart else Alignment.BottomEnd).padding(9.dp)
                .background(if(film.live) Red else Base.copy(.9f),RoundedCornerShape(5.dp))
                .padding(horizontal=6.dp,vertical=3.dp))
            if(pos > 0 && length > 0) Meter(pos.toFloat()/length,
                Modifier.align(Alignment.BottomCenter).fillMaxWidth(.94f).padding(bottom=4.dp).height(3.dp))
        }
        Spacer(Modifier.height(if(split != null) SplitCaptionGap.dp else 8.dp))
        val reading = readTitle && focused && film.kind == Kind.VIDEO && LocalHomePanelVisible.current
        var full by remember(reading,film.key,film.title) { mutableStateOf(false) }
        var clipped by remember(film.title,split,LocalDensity.current) { mutableStateOf(false) }
        if (reading && clipped && !full) {
            LaunchedEffect(film.key,film.title) {
                delay(700)
                full = true
            }
        }
        val expanded = full && clipped && reading
        Row(Modifier.fillMaxWidth().then(bounds),horizontalArrangement=Arrangement.spacedBy(8.dp),
            verticalAlignment=Alignment.Top) {
            if(!expanded && !channel && (film.author.isNotBlank() || split != null && film.authorThumb.isNotBlank()))
                Avatar(film, if(overlay) 25 else 30)
            Column(Modifier.weight(1f)) {
                if (expanded) {
                    // Measure only the settled selection. The row and poster are fixed even at 115%.
                    // Font scaling may be nonlinear. Scale a single line first, then reserve
                    // all three lines and room for rounding on odd display densities.
                    val titleHeight = with(LocalDensity.current) { 14.sp.toDp() * 3 + 3.dp }
                    BasicText(film.title,Modifier.fillMaxWidth().heightIn(max=titleHeight),
                        style = TextStyle(color=White, fontWeight=FontWeight.Bold,
                            letterSpacing=(-.15).sp,lineHeight=14.sp),
                        autoSize=TextAutoSize.StepBased(12.sp,14.sp,.5.sp),
                        maxLines=3,overflow=TextOverflow.Ellipsis)
                } else if (readTitle && film.kind == Kind.VIDEO) {
                    Text(film.title,color=White,fontSize=15.sp,lineHeight=18.sp,
                        maxLines=2,overflow=TextOverflow.Ellipsis,letterSpacing=(-.15).sp,
                        fontWeight=FontWeight.Bold,onTextLayout={ clipped = it.hasVisualOverflow })
                } else Label(film.title,if(overlay) 14 else 15, White, true, split?.titleLines ?: 2)
                if(expanded) {
                    Text(listOf(film.author,date).filter(String::isNotBlank).joinToString("  ·  "),
                        color=Muted,fontSize=12.sp,lineHeight=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                } else if(!channel) Row(Modifier.fillMaxWidth().padding(top=3.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    if(film.author.isNotBlank()) Label(film.author,13,if(focused) White else Muted,
                        modifier=Modifier.weight(1f,fill=false))
                    if(date.isNotBlank() && film.author.isNotBlank()) Label("·",12,Muted)
                    if(date.isNotBlank()) Label(date,12,Muted,modifier=Modifier.widthIn(max=if(overlay) 84.dp else 112.dp))
                }
            }
        }
    }
}

@Composable
fun UpperKeys(handler: (Remote) -> Unit) {
    val activity = androidx.activity.compose.LocalActivity.current as MainActivity
    DisposableEffect(activity) { onDispose { activity.upperLayer = null } }
    SideEffect { activity.upperLayer = handler }
}
