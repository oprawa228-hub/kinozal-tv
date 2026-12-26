package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon

@Composable
internal fun Playing(film: Film, home: HomeState, library: Library, guide: Boolean, show: (Boolean) -> Unit,
            play: (Film) -> Unit, close: () -> Unit, openChannel: (Film) -> Unit, warm: ShortWarmup) {
    val related = remember(home,film.key) { RelatedState() }
    val tv = LocalTvAccount.current
    // Warm up only after sustained playback. If the panel opens earlier it joins
    // this same request. Never re-rank visible suggestions on a later response.
    if(film.youtube && !film.short) {
        val opened by rememberUpdatedState(guide)
        LaunchedEffect(related) {
            snapshotFlow { opened || related.started }.first { it }
            try { related.load(home,film,tv) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { related.failed = true }
            finally { related.initial = false }
        }
        if(!guide && related.focus.index == 0) PrefetchCards(home,related.shelf.items,0,0,ACROSS)
    }
    CompositionLocalProvider(LocalPlayerRatings provides related.ratings) {
    Box(Modifier.fillMaxSize().background(Base)) {
        Box(Modifier.fillMaxSize()) {
            if(film.youtube) {
                val shorts = remember(film.key) {
                    val current = when(home.area) {
                        Area.SEARCH -> home.search.results
                        Area.WITHIN -> home.within.results
                        else -> home.grid()
                    }
                    if(film.short) (current + film).filter { it.short && !it.live && it.kind == Kind.VIDEO }.distinctBy { it.id } else emptyList()
                }
                TubePlayer(film,library,close,{show(true)},guide,openChannel=openChannel,
                    onPlaying={ related.started = true }, shortHome=home, warm=warm,
                    nextShort=shortNeighbor(shorts,film.id,1)) { delta ->
                    val index = shorts.indexOfFirst { it.key == film.key }
                    val next = shorts.getOrNull(index + delta)
                    if (next != null) {
                        warm.moving(film.id,delta)
                        val search = when(home.area) {
                            Area.SEARCH -> home.search
                            Area.WITHIN -> home.within
                            else -> null
                        }
                        if (search == null) {
                            val grid = home.grid()
                            home.select(grid, grid.indexOfFirst { it.key == next.key })
                        } else {
                            val at = search.results.indexOfFirst { it.key == next.key }
                            if (at >= 0) search.index = at
                        }
                        play(next)
                    }
                    next != null
                }
            }
            else NativePlayer(film,library,close, recommendationsVisible=guide,openChannel=openChannel) { show(true) }
        }
        if(guide) Guide(home,film,related,{ show(false) },play)
    }
    }
}

private const val ACROSS = 4
private const val ROWS = 2

// A null gridStart is the single strip. Its leftmost card always owns focus,
// even at the end of the last real page. Do not wrap to the beginning.
internal data class SuggestionFocus(val index: Int = 0, val id: String? = null, val gridStart: Int? = null) {
    val expanded get() = gridStart != null
    val first get() = gridStart ?: index
    val visible get() = if(expanded) ACROSS * ROWS else ACROSS

    fun restore(items: List<Film>): SuggestionFocus {
        if(items.isEmpty()) return SuggestionFocus()
        val selected = indexFor(items,id,index)
        val row = selected / ACROSS * ACROSS
        val start = gridStart?.coerceIn((row - ACROSS).coerceAtLeast(0),row)
        return SuggestionFocus(selected,items[selected].key,start)
    }

    fun retryKey(size: Int): Remote? = when {
        size == 0 -> Remote.OK
        expanded && index / ACROSS == (size-1) / ACROSS -> Remote.DOWN
        !expanded && index == size-1 -> Remote.RIGHT
        else -> null
    }
}

internal fun moveInSuggestions(focus: SuggestionFocus, key: Remote, items: List<Film>): SuggestionFocus? {
    val here = focus.index
    if(key == Remote.BACK || key == Remote.UP && here < focus.first + ACROSS)
        return if(focus.expanded) focus.copy(gridStart=null) else null
    if(items.isEmpty()) return focus
    if(!focus.expanded && key == Remote.DOWN) {
        // Start on the chosen row. At the end keep a previous row on screen too.
        val lastStart = (items.lastIndex / ACROSS - 1).coerceAtLeast(0) * ACROSS
        return focus.copy(gridStart=minOf(here / ACROSS * ACROSS,lastStart))
    }
    val next = if(focus.expanded) nextIndex(here,key,items.size,ACROSS) else when(key) {
        Remote.RIGHT -> minOf(here+1,items.lastIndex)
        Remote.LEFT -> maxOf(here-1,0)
        else -> here
    }
    val start = focus.gridStart?.let { if(next >= it + ACROSS * ROWS) it + ACROSS else it }
    return SuggestionFocus(next,items[next].key,start)
}

internal fun forPlayback(current: Film, suggestions: List<Film>): List<Film> =
    suggestions.filter { it.kind == Kind.VIDEO && !it.short && it.key != current.key }
        .distinctBy { it.key }

private class RelatedState {
    val ratings = PlayerRatings()
    var shelf by mutableStateOf(RelatedShelf())
    var focus by mutableStateOf(SuggestionFocus())
    var started by mutableStateOf(false)
    var initial by mutableStateOf(true)
    var failed by mutableStateOf(false)

    suspend fun load(h: HomeState, playing: Film, tv: TvAccount) {
        val before = shelf
        val page = withTimeoutOrNull(12000) {
            withContext(Dispatchers.Default) {
                watchSuggestions(playing,before.cursor,::publicNext,
                    if(h.connected) ratings.accountReader(tv,playing.id) else null)
            }
        } ?: throw IOException()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        shelf = before.append(page,h::muted)
        focus = focus.restore(shelf.items)
        if(!h.connected) report("More videos related=${page.items.size} shown=${shelf.items.size}")
    }
}

@Composable
private fun Guide(h: HomeState, playing: Film, state: RelatedState, back: () -> Unit, play: (Film) -> Unit) {
    val tv = LocalTvAccount.current
    val shelf = state.shelf
    val items = shelf.items
    val focus = state.focus
    val failed = state.failed
    var retry by remember { mutableIntStateOf(0) }
    val motion = h.lib.flag("motion")
    val reveal = remember(focus.expanded) { Animatable(if(motion) 0f else 1f) }
    LaunchedEffect(reveal) { if(motion) reveal.animateTo(1f,tween(180)) }
    LaunchedEffect(shelf,retry,state.initial) {
        if(!playing.youtube || state.initial || !shelf.hasMore || state.failed) return@LaunchedEffect
        snapshotFlow { state.focus.first + state.focus.visible + ACROSS >= items.size }.first { it }
        try {
            state.load(h,playing,tv)
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { state.failed = true }
    }
    UpperKeys { key ->
        val current = state.focus
        val available = state.shelf.items
        if(state.failed && key == current.retryKey(available.size)) {
            state.failed = false
            retry++
            return@UpperKeys
        }
        when(key) {
            Remote.OK -> available.getOrNull(current.index)?.let { play(h.detailed(it)) }
            Remote.RIGHT,Remote.LEFT,Remote.DOWN,Remote.UP,Remote.BACK -> {
                val next = moveInSuggestions(current,key,available)
                if (next == null) back()
                else state.focus = next
            }
            else -> Unit
        }
    }
    PrefetchCards(h,items,focus.first,focus.visible,ACROSS)
    val shade = remember(focus.expanded) {
        if(focus.expanded) Brush.verticalGradient(0f to Color.Transparent,.2f to Base.copy(.82f),
            .6f to Base.copy(.96f),1f to Base)
        else Brush.verticalGradient(.30f to Color.Transparent,.5f to Base.copy(.76f),
            .86f to Base.copy(.98f),1f to Base)
    }
    Box(Modifier.fillMaxSize().background(shade),contentAlignment=Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().graphicsLayer {
            translationY = (1f - reveal.value) * 42.dp.toPx()
        }.padding(start=34.dp,bottom=14.dp)) {
            Row(Modifier.fillMaxWidth().padding(end=34.dp).height(42.dp),verticalAlignment=Alignment.CenterVertically) {
                Label("Ещё видео",21,bold=true)
                if(items.isNotEmpty()) Icon(
                    if(focus.expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    if(focus.expanded) "Свернуть" else "Развернуть",Modifier.padding(start=5.dp).size(22.dp),tint=Muted)
                Spacer(Modifier.weight(1f))
                if(failed && items.isNotEmpty()) focus.retryKey(items.size)?.let {
                    Label(if(it == Remote.DOWN) "↓ Повторить загрузку" else "→ Повторить загрузку",
                        14,Muted,modifier=Modifier.padding(end=18.dp))
                }
                if(focus.expanded && items.size>1) Label("${focus.index+1}  /  ${items.size}",14,Muted)
            }
            if(items.isEmpty()) Label(when {
                failed -> "Не удалось загрузить рекомендации. Нажмите ОК, чтобы повторить"
                playing.youtube && shelf.hasMore -> "Загружаем рекомендации…"
                else -> "Других видео пока нет"
            },16,Muted,lines=2,modifier=Modifier.height(204.dp).padding(end=34.dp))
            else Suggestions(h,items,focus,motion)
        }
    }
}

@Composable
private fun Suggestions(h: HomeState, items: List<Film>, focus: SuggestionFocus, motion: Boolean) {
    val grid = focus.expanded
    val columns = if(grid) ACROSS else 1
    val target = (focus.first / columns).toFloat()
    // Reset the axis on expand/collapse, retaining the keyed cards. Only placement
    // reads the animated position each frame, never the posters or metadata.
    val position = key(grid) {
        if(motion) animateFloatAsState(target,tween(155),label="suggestions")
        else rememberUpdatedState(target)
    }
    val direction by remember(position,target) { derivedStateOf { position.value.compareTo(target) } }
    val first = maxOf(0, focus.first - if(direction < 0) columns else 0)
    val end = minOf(items.size, focus.first + focus.visible + if(direction > 0) columns else 0)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(end=if(grid) 34.dp else 0.dp)) {
        val gap = 14.dp
        val card = (maxWidth - gap * 3) / (if(grid) 4f else 3.38f)
        val scale = LocalDensity.current.fontScale
        // Budget two lines even when an avatar or date arrives late.
        val caption = (SplitCaptionGap + 7f + ceil(16.8f * scale) * 2 + ceil(15.6f * scale)).dp
        val rowLimit = if(grid) (maxHeight - gap) / 2 else maxHeight
        val poster = minOf(card * 9 / 16,(rowLimit - caption).coerceAtLeast(0.dp))
        val row = poster + caption
        val size = SplitGridSize(row.value,poster.value,2)
        Box(Modifier.fillMaxWidth().height(if(grid) row * 2 + gap else row).clipToBounds()) {
            for(i in first until end) {
                val film = items[i]
                key(film.key) {
                    val slot = i - focus.first
                    val bounds = Modifier.offset {
                        val shift = (target - position.value).coerceIn(-1f,1f)
                        val x = if(grid) (i % ACROSS).toFloat() else slot + shift
                        val y = if(grid) i / ACROSS - focus.first / ACROSS + shift else 0f
                        IntOffset((x * (card.roundToPx()+gap.roundToPx())).roundToInt(),
                            (y * (row.roundToPx()+gap.roundToPx())).roundToInt())
                    }.width(card).height(row).highlight(i == focus.index)
                    RichCard(CardDetails(h,film),grid && i == focus.index,h.lib,bounds,overlay=true,split=size)
                }
            }
            if(!grid) {
                // The frame stays still while the strip passes underneath it.
                Box(Modifier.size(card,poster).border(3.dp,White,Corner))
                if(focus.first + 3 < items.size) Box(Modifier.align(Alignment.CenterEnd)
                    .width(card * .38f).fillMaxHeight()
                    .background(Brush.horizontalGradient(0f to Color.Transparent,1f to Base)))
            }
        }
    }
}
