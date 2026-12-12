package ru.oprawa.kinozal

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.HttpURLConnection
import java.net.URL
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
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while(true) { delay(1000L*(60-now.second)); now = LocalDateTime.now() } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(now.format(DateTimeFormatter.ofPattern("EE, d MMMM",Locale.forLanguageTag("ru"))).replaceFirstChar { it.uppercase() },14)
        Spacer(Modifier.width(10.dp))
        Label(now.format(DateTimeFormatter.ofPattern("HH:mm")),20,bold=true)
    }
}

private val thumbs = object: LruCache<String,Bitmap>(28*1024*1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}
private val imageLimit = Semaphore(5)
private fun fetchImage(path: String): Bitmap? {
    val url = URL(path)
    if(url.protocol != "https" || listOf("ytimg.com","ggpht.com","googleusercontent.com","tilvids.com").none {
        url.host == it || url.host.endsWith(".$it")
    }) return null
    val connection = url.openConnection() as HttpURLConnection
    return try {
        connection.connectTimeout = 5000
        connection.readTimeout = 5500
        connection.instanceFollowRedirects = false
        if(connection.responseCode == 200) connection.inputStream.use { BitmapFactory.decodeStream(it) } else null
    } finally { connection.disconnect() }
}

internal suspend fun prefetchPoster(film: Film) = withContext(Dispatchers.IO) {
    if (!film.youtube || !film.short || !film.id.matches(Regex("[a-zA-Z0-9_-]{11}"))) return@withContext
    val link = film.thumb.takeIf { it.startsWith("https://") } ?: "https://i.ytimg.com/vi/${film.id}/hqdefault.jpg"
    if(thumbs.get(link) != null) return@withContext
    imageLimit.withPermit {
        if(thumbs.get(link) == null) {
            val bitmap = runCatching { fetchImage(link) }.getOrNull()
            ensureActive()
            if(bitmap != null) thumbs.put(link,bitmap)
        }
    }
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
    val context = LocalContext.current.applicationContext
    val youtubeVideo = film.youtube && film.kind == Kind.VIDEO && film.id.matches(Regex("[a-zA-Z0-9_-]{11}"))
    val local = BuildConfig.DEBUG && !film.youtube && film.stream.isEmpty()
    val address = when {
        local -> "iceland"
        youtubeVideo && large -> "https://i.ytimg.com/vi/${film.id}/maxresdefault.jpg"
        film.thumb.startsWith("https://") -> film.thumb
        youtubeVideo -> "https://i.ytimg.com/vi/${film.id}/hqdefault.jpg"
        else -> ""
    }
    val image by key(address) {
        produceState<Bitmap?>(thumbs.get(address)) {
            if(value != null || address.isEmpty()) return@produceState
            value = withContext(Dispatchers.IO) {
                imageLimit.withPermit {
                    thumbs.get(address) ?: runCatching {
                        if(local) debugPoster(context)
                        else fetchImage(address) ?: if(youtubeVideo && large) fetchImage("https://i.ytimg.com/vi/${film.id}/hqdefault.jpg") else null
                    }.getOrNull()?.also { thumbs.put(address,it) }
                }
            }
        }
    }
    Box(modifier.background(backdrop),contentAlignment=Alignment.Center) {
        val content = image
        if(content != null) Image(content.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else if(film.kind == Kind.CHANNEL) Label(film.title.take(1).uppercase(),14,bold=true)
        else if(!film.youtube && !local && address.isEmpty()) Label("HLS",26,Muted,true)
    }
}

@Composable
fun Meter(amount: Float, modifier: Modifier) {
    Box(modifier.background(Color.White.copy(.31f),CircleShape)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(amount.coerceIn(0f,1f)).background(Red,CircleShape))
    }
}
fun ageOf(film: Film): String {
    if(film.published<=0) return ""
    val minutes = (System.currentTimeMillis()-film.published)/60000
    return when {
        minutes<1 -> "только что"
        minutes<60 -> "$minutes мин назад"
        minutes<1440 -> "${minutes/60} ч назад"
        minutes<10080 -> "${minutes/1440} дн. назад"
        else -> Instant.ofEpochMilli(film.published).atZone(ZoneId.systemDefault()).format(
            DateTimeFormatter.ofPattern("d MMM yyyy",Locale.forLanguageTag("ru")))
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

@Composable
fun Avatar(film: Film, diameter: Int = 26) {
    Poster(if(film.kind == Kind.CHANNEL || !film.youtube) film else film.channel() ?: film,
        Modifier.size(diameter.dp).clip(CircleShape))
}

@Composable
fun UpperKeys(handler: (Remote) -> Unit) {
    val activity = androidx.activity.compose.LocalActivity.current as MainActivity
    DisposableEffect(activity) { onDispose { activity.upperLayer = null } }
    SideEffect { activity.upperLayer = handler }
}
