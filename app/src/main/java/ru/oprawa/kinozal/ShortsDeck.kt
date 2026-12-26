package ru.oprawa.kinozal

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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

internal enum class ShortEntry { IDLE, PREVIEW, OPEN }

internal fun canStartShortPreview(mode: ShortPreviewMode, entry: ShortEntry, visit: Int, current: Int) =
    mode != ShortPreviewMode.OFF && entry == ShortEntry.IDLE && visit == current

// Keep Home (including its 4K surface, metadata and scroll state) intact while
// passing Shorts. OK/Right still open immediately, also when previews are off.
@Composable
internal fun shortScreen(h: HomeState, tv: TvAccount): Boolean {
    if (!h.shortSelected) return false
    val mode = h.lib.shortPreview
    val visit = h.menuVisit
    val resumed by (LocalActivity.current as MainActivity).lifecycle.currentStateFlow.collectAsState()
    val foreground = resumed.isAtLeast(Lifecycle.State.RESUMED)
    if (foreground && canStartShortPreview(mode,h.shortEntry,visit,h.menuVisit)) {
        LaunchedEffect(h, visit, mode) {
            delay(SHORT_PREVIEW_DELAY_MS)
            if (h.shortSelected && canStartShortPreview(h.lib.shortPreview,h.shortEntry,visit,h.menuVisit))
                h.shortEntry = ShortEntry.PREVIEW
        }
    }
    if (h.shortEntry == ShortEntry.IDLE) return false
    if (h.shortEntry == ShortEntry.PREVIEW && h.fetched["SHORTS"].isNullOrEmpty()) {
        // A slow feed never replaces a usable catalogue with a loading screen.
        ShortFeed(h,tv,foreground)
        return false
    }
    return true
}

@Composable
internal fun ShortsDeck(h: HomeState, tv: TvAccount, openChannel: (Film) -> Unit) {
    val host = LocalActivity.current as MainActivity
    val library = h.lib
    var full by remember(h,h.menuVisit) { mutableStateOf(h.shortEntry == ShortEntry.OPEN) }
    var stopped by remember(h) { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val warm = rememberShortWarmup(library)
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
    val rows = h.fetched["SHORTS"].orEmpty()
    val at = shortAt(rows,h.selections["SHORTS"])
    val item = rows.getOrNull(at)
    val feed = h.shortFeed
    val active = foreground
    ShortFeed(h,tv,active,if(full) item?.id else null)
    val mode = library.shortPreview
    val preview = previewAllowed(mode,true,foreground,stopped)
    fun close() { full = false; stopped = true; switchTime = 0; warm.clear() }
    fun select(delta: Int): Boolean {
        val from = item ?: return false
        val next = shortNeighbor(rows,from.id,delta)
        if(next == null) {
            if(delta > 0 && feed.failed) feed.retry()
            return false
        }
        switchTime = clockMs()
        warm.moving(from.id,delta)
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

internal fun shortLoadingDelay(since: Long, now: Long) = (1000L - (now-since)).coerceIn(0L,1000L)

@Composable
internal fun BoxScope.ShortLoading(since: Long, motion: Boolean) {
    // The timer spans both stream resolution and Media3 startup, including a handoff
    // while the badge is visible. No timer or input handler survives a clip change.
    var show by remember(since) { mutableStateOf(shortLoadingDelay(since,clockMs()) == 0L) }
    if (!show) {
        LaunchedEffect(since) {
            delay(shortLoadingDelay(since,clockMs()))
            show = true
        }
        return
    }
    val rotation = if (motion) rememberInfiniteTransition(label="loading").animateFloat(
        0f,360f,infiniteRepeatable(tween(1000,easing=LinearEasing)),label="rotation") else null
    Box(Modifier.align(Alignment.CenterEnd).fillMaxWidth(.32f),contentAlignment=Alignment.Center) {
        Row(Modifier.background(Color(0xe3222428),RoundedCornerShape(22.dp))
            .padding(horizontal=14.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(9.dp)) {
            Canvas(Modifier.size(14.dp)) {
                val ring = Stroke(1.7.dp.toPx(),cap=StrokeCap.Round)
                drawCircle(White.copy(.24f),style=ring)
                drawArc(White,(rotation?.value ?: 0f) - 90f,108f,false,style=ring)
            }
            Label("Загружаем видео",14)
        }
    }
}
