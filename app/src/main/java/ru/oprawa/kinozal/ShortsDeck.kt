package ru.oprawa.kinozal

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay

internal fun shortAt(rows: List<Film>, saved: Selection?): Int =
    indexFor(rows, saved?.id, saved?.fallback ?: 0)

internal fun shortNeighbor(rows: List<Film>, current: String, delta: Int): Film? {
    if (delta != 1 && delta != -1) return null
    val index = rows.indexOfFirst { it.id == current }
    return if (index < 0) null else rows.getOrNull(index + delta)
}

internal fun previewAllowed(mode: ShortPreviewMode, settled: Boolean, foreground: Boolean, stopped: Boolean) =
    mode != ShortPreviewMode.OFF && settled && foreground && !stopped

@Composable
internal fun ShortsDeck(h: HomeState, tv: TvAccount, openChannel: (Film) -> Unit) {
    val host = LocalActivity.current as MainActivity
    val library = h.lib
    var full by remember(h) { mutableStateOf(false) }
    var stopped by remember(h) { mutableStateOf(false) }
    var settled by remember(h) { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val warm = rememberShortWarmup()
    var switchTime by remember(h) { mutableLongStateOf(0L) }
    DisposableEffect(host) {
        val observer = LifecycleEventObserver { _, event ->
            if(event == Lifecycle.Event.ON_PAUSE) { foreground = false; stopped = true }
            if(event == Lifecycle.Event.ON_RESUME) foreground = true
        }
        host.lifecycle.addObserver(observer)
        onDispose { host.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(full) {
        if(full) host.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { if(full) host.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(h) {
        delay(SHORT_PREVIEW_DELAY_MS)
        settled = true
    }
    val rows = h.fetched["SHORTS"].orEmpty()
    val at = shortAt(rows,h.selections["SHORTS"])
    val item = rows.getOrNull(at)
    val feed = h.shortFeed
    val active = foreground && (settled || full)
    ShortFeed(h,tv,active,if(full) item?.id else null)
    val mode = library.shortPreview
    val preview = previewAllowed(mode,settled,foreground,stopped)
    fun close() { full = false; stopped = true; switchTime = 0; warm.clear() }
    fun select(delta: Int): Boolean {
        val from = item ?: return false
        val next = shortNeighbor(rows,from.id,delta)
        if(next == null) {
            if(delta > 0 && feed.failed) feed.retry()
            return false
        }
        switchTime = clockMs()
        if(delta < 0) warm.clear()
        if (!library.signedIn) report("Shorts switch from=${from.id} to=${next.id} index=${at+delta} size=${rows.size}")
        h.selections["SHORTS"] = Selection(next.key,at+delta)
        return true
    }
    Box(Modifier.fillMaxSize().background(Base)) {
        Box(Modifier.fillMaxSize().padding(start=if(full) 0.dp else CatalogPaneWidth)) {
            if(item == null) {
                val failed = feed.failed
                val loading = !active || feed.loading || (!failed && feed.hasMore)
                Column(Modifier.align(Alignment.Center),horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    Label(when {
                        failed -> "Не удалось загрузить Shorts"
                        loading -> "Загружаем Shorts…"
                        else -> "В подборке пока нет Shorts"
                    },19,Muted)
                    if(full && !loading) Chip("Повторить",true)
                }
                if(full) RemoteHandler { key ->
                    when(key) {
                        Remote.OK -> if(!loading) feed.retry()
                        Remote.BACK,Remote.LEFT -> close()
                        else -> Unit
                    }
                }
            } else {
                if(full || preview) {
                    TubePlayer(item,library,::close,{},false,openChannel,{},preview=!full,
                        shortHome=h, warm=warm, nextShort=rows.getOrNull(at+1),switchTime=switchTime,
                        switchShort=::select)
                } else ShortStill(item)
                if(!full) {
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        0f to Color.Transparent,.63f to Color.Transparent,1f to Color.Black.copy(.88f))))
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(.94f).padding(28.dp),
                        verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        if(item.author.isNotBlank()) Label(item.author,15,bold=true)
                        Label(item.title,21,bold=true,lines=2)
                        Label("ОК  ·  Смотреть на весь экран",14,Muted)
                    }
                    if(preview && mode == ShortPreviewMode.MUTED) {
                        Box(Modifier.align(Alignment.TopEnd).padding(22.dp)
                            .background(Color.Black.copy(.68f),RoundedCornerShape(18.dp))
                            .padding(horizontal=14.dp,vertical=7.dp)) { Label("Без звука",13) }
                    }
                }
            }
        }
        if(!full) {
            Rail(h,true)
            RemoteHandler { key ->
                when(key) {
                    Remote.RIGHT,Remote.OK -> {
                        if(feed.failed && item == null) feed.retry()
                        full = true
                    }
                    Remote.UP,Remote.DOWN,Remote.BACK -> h.handle(key,{host.finish()},{})
                    else -> Unit
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.ShortStill(film: Film) {
    Poster(film,Modifier.matchParentSize().alpha(.2f).blur(26.dp))
    Poster(film,Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(9f/16f))
}
